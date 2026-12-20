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
    }

    /** What to play next and how it was found. */
    public static final class Pick {
        @Nullable
        public final FeedItem item;
        /** True when the item continues a run through one show. */
        public final boolean fromFeed;
        /** True when the current episode left the active playlist, ending that context. */
        public final boolean leftPlaylist;

        Pick(@Nullable FeedItem item, boolean fromFeed, boolean leftPlaylist) {
            this.item = item;
            this.fromFeed = fromFeed;
            this.leftPlaylist = leftPlaylist;
        }
    }

    private NextEpisodePicker() {
    }

    /**
     * {@link #pick(FeedItem, long, long, long, boolean, Lookup)} with continuing the show on.
     */
    public static Pick pick(FeedItem current, long activePlaylistId, long noPlaylist,
                            long feedRunItemId, Lookup lookup) {
        return pick(current, activePlaylistId, noPlaylist, feedRunItemId, true, lookup);
    }

    /**
     * @param activePlaylistId   playlist playback is following, or {@code noPlaylist}
     * @param feedRunItemId      id of the episode last reached by continuing through its show
     * @param continueWithShow   false: never fall through to the show's next episode, so playback
     *                           stops when the queue and playlist are done. A listener whose
     *                           queue ran out got the show's next, undownloaded episode
     *                           (feedback #21, 2026-11-05).
     */
    public static Pick pick(FeedItem current, long activePlaylistId, long noPlaylist,
                            long feedRunItemId, boolean continueWithShow, Lookup lookup) {
        if (continueWithShow && current.getId() == feedRunItemId) {
            FeedItem next = playable(lookup.nextInFeed(current));
            if (next != null) {
                return new Pick(next, true, false);
            }
        }
        FeedItem next = null;
        boolean leftPlaylist = false;
        boolean inPlaylist = false;
        if (activePlaylistId != noPlaylist) {
            inPlaylist = lookup.isInPlaylist(activePlaylistId, current.getId());
            if (inPlaylist) {
                next = playable(lookup.nextInPlaylist(activePlaylistId, current));
            } else {
                leftPlaylist = true;
            }
        }
        if (next == null) {
            next = playable(lookup.nextInQueue(current));
        }
        if (next == null && !inPlaylist && !lookup.isInQueue(current.getId())) {
            next = playable(lookup.firstInPlaylist(noPlaylist, current.getId()));
        }
        if (next != null) {
            return new Pick(next, false, leftPlaylist);
        }
        next = continueWithShow ? playable(lookup.nextInFeed(current)) : null;
        if (next != null) {
            return new Pick(next, true, leftPlaylist);
        }
        // Nothing follows: wrap to the top rather than stop with episodes still waiting above
        // (2026-11-05: an auto-added daily episode was the last in the queue and the newest
        // of its show, and playback stopped with 95 episodes queued).
        next = playable(lookup.firstInPlaylist(inPlaylist ? activePlaylistId : noPlaylist, current.getId()));
        return new Pick(next, false, leftPlaylist);
    }

    @Nullable
    private static FeedItem playable(@Nullable FeedItem item) {
        return item == null || item.getMedia() == null ? null : item;
    }
}
