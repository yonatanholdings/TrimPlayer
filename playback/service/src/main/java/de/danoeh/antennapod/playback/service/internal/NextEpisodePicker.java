package de.danoeh.antennapod.playback.service.internal;

import androidx.annotation.Nullable;

import de.danoeh.antennapod.model.feed.FeedItem;

/**
 * Chooses the episode that auto-advance plays when the current one finishes.
 *
 * <p>Order: the active named playlist, then the queue, then the next unplayed episode of the
 * same show (unless the listener turned that off), then back to the top of the playlist (or
 * queue). An episode the player reached through the show step is part of a run through
 * one show (a back catalogue played in order), so its own successor comes from the show
 * first. Without that, an episode auto-added to the end of the queue while the run was going
 * cut in, and since it was the newest of its show and the last in the queue, playback
 * stopped: How To Do Things, 2026-11-05, after a daily-news episode joined the queue behind
 * the playing episode (playing always appends it to the queue).
 *
 * <p>An episode the player streamed while running through a show is not in the queue, so "the
 * next one in the queue" never matches it and everything the user queued was passed over for
 * the show: a listener added an episode to Up Next and the show kept playing (feedback #22,
 * 2026-11-05). Adding an episode by hand ends the run, and an episode outside both the queue
 * and the playlist being followed continues with the top of the queue before its show.
 */
public final class NextEpisodePicker {

    /** Database lookups the choice depends on. */
    public interface Lookup {
        boolean isInPlaylist(long playlistId, long itemId);

        boolean isInQueue(long itemId);

        @Nullable
        FeedItem nextInPlaylist(long playlistId, FeedItem item);

        @Nullable
        FeedItem nextInQueue(FeedItem item);

        @Nullable
        FeedItem nextInFeed(FeedItem item);

        /** Top of the playlist, or of the queue when playlistId is the no-playlist value. */
        @Nullable
        FeedItem firstInPlaylist(long playlistId, long excludeItemId);

        /**
         * Whether the episode can start right now: its file is on the device, or the network
         * is up and streaming is allowed on it. Only asked about the show's next episode, which
         * the listener never picked: one that can't play is passed over instead of stopping
         * playback with a "streaming not allowed" notice about an episode they didn't choose.
         */
        default boolean canPlayNow(FeedItem item) {
            return true;
        }
    }

    /** Where the next episode came from. */
    public enum Source {
        /** The next episode of the playlist being followed. */
        PLAYLIST,
        /** The next episode in the queue (Up Next). */
        QUEUE,
        /** The top of the queue, because the current episode is in neither queue nor playlist. */
        QUEUE_TOP,
        /** The next unplayed episode of the same show. */
        SHOW,
        /** Back to the top of the playlist or queue: nothing followed. */
        WRAP,
        /** Nothing to play. */
        NONE
    }

    /** Whether auto-advance may go on to the show's next episode when nothing is queued. */
    public enum ContinueWithShow {
        ALWAYS,
        /** Only when that episode is downloaded (feedback #21: it streamed one that wasn't). */
        DOWNLOADED,
        NEVER
    }

    /** What to play next and how it was found. */
    public static final class Pick {
        @Nullable
        public final FeedItem item;
        public final Source source;
        /** True when the item continues a run through one show. */
        public final boolean fromFeed;
        /** True when the current episode left the active playlist, ending that context. */
        public final boolean leftPlaylist;

        Pick(@Nullable FeedItem item, Source source, boolean leftPlaylist) {
            this.item = item;
            this.source = item == null ? Source.NONE : source;
            this.fromFeed = item != null && source == Source.SHOW;
            this.leftPlaylist = leftPlaylist;
        }
    }

    private NextEpisodePicker() {
    }

    /**
     * {@link #pick(FeedItem, long, long, long, ContinueWithShow, Lookup)}, always continuing the show.
     */
    public static Pick pick(FeedItem current, long activePlaylistId, long noPlaylist,
                            long feedRunItemId, Lookup lookup) {
        return pick(current, activePlaylistId, noPlaylist, feedRunItemId, ContinueWithShow.ALWAYS, lookup);
    }

    /**
     * {@link #pick(FeedItem, long, long, long, ContinueWithShow, Lookup)} with the show always or never.
     */
    public static Pick pick(FeedItem current, long activePlaylistId, long noPlaylist,
                            long feedRunItemId, boolean continueWithShow, Lookup lookup) {
        return pick(current, activePlaylistId, noPlaylist, feedRunItemId,
                continueWithShow ? ContinueWithShow.ALWAYS : ContinueWithShow.NEVER, lookup);
    }

    /**
     * @param activePlaylistId   playlist playback is following, or {@code noPlaylist}
     * @param feedRunItemId      id of the episode last reached by continuing through its show
     * @param continueWithShow   whether the show's next episode may follow when nothing is queued.
     *                           NEVER stops when the queue and playlist are done; a listener whose
     *                           queue ran out got the show's next, undownloaded episode (feedback
     *                           #21, 2026-11-05).
     */
    public static Pick pick(FeedItem current, long activePlaylistId, long noPlaylist,
                            long feedRunItemId, ContinueWithShow continueWithShow, Lookup lookup) {
        if (current.getId() == feedRunItemId) {
            FeedItem next = showEpisode(lookup.nextInFeed(current), continueWithShow, lookup);
            if (next != null) {
                return new Pick(next, Source.SHOW, false);
            }
        }
        FeedItem next = null;
        Source source = Source.NONE;
        boolean leftPlaylist = false;
        boolean inPlaylist = false;
        if (activePlaylistId != noPlaylist) {
            inPlaylist = lookup.isInPlaylist(activePlaylistId, current.getId());
            if (inPlaylist) {
                next = playable(lookup.nextInPlaylist(activePlaylistId, current));
                source = Source.PLAYLIST;
            } else {
                leftPlaylist = true;
            }
        }
        if (next == null) {
            next = playable(lookup.nextInQueue(current));
            source = Source.QUEUE;
        }
        if (next == null && !inPlaylist && !lookup.isInQueue(current.getId())) {
            next = playable(lookup.firstInPlaylist(noPlaylist, current.getId()));
            source = Source.QUEUE_TOP;
        }
        if (next != null) {
            return new Pick(next, source, leftPlaylist);
        }
        next = showEpisode(lookup.nextInFeed(current), continueWithShow, lookup);
        if (next != null) {
            return new Pick(next, Source.SHOW, leftPlaylist);
        }
        // Nothing follows: wrap to the top rather than stop with episodes still waiting above
        // (2026-11-05: an auto-added daily episode was the last in the queue and the newest
        // of its show, and playback stopped with 95 episodes queued).
        next = playable(lookup.firstInPlaylist(inPlaylist ? activePlaylistId : noPlaylist, current.getId()));
        return new Pick(next, Source.WRAP, leftPlaylist);
    }

    /** The show's next episode if the setting and the network let it play, else null. */
    @Nullable
    private static FeedItem showEpisode(@Nullable FeedItem item, ContinueWithShow mode, Lookup lookup) {
        FeedItem next = playable(item);
        if (next == null || mode == ContinueWithShow.NEVER) {
            return null;
        }
        if (mode == ContinueWithShow.DOWNLOADED) {
            return next.getMedia().localFileAvailable() ? next : null;
        }
        return lookup.canPlayNow(next) ? next : null;
    }

    @Nullable
    private static FeedItem playable(@Nullable FeedItem item) {
        return item == null || item.getMedia() == null ? null : item;
    }
}
