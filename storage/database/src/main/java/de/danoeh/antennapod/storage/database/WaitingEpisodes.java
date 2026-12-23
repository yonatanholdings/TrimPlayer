package de.danoeh.antennapod.storage.database;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;

import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedItemFilter;
import de.danoeh.antennapod.model.feed.SortOrder;

/**
 * The episodes waiting in "New episodes" (published since the last-seen mark, unplayed, in no
 * playlist), moved into Up Next when a listener switches on "add all my shows to Up Next".
 * Only these: the unplayed back catalogue of every show can be tens of thousands of episodes.
 */
public final class WaitingEpisodes {

    private WaitingEpisodes() {
    }

    /** Reads the database. */
    public static int count() {
        return DBReader.getTotalEpisodeCount(new FeedItemFilter(FeedItemFilter.NEW_ARRIVALS));
    }

    /**
     * Append every waiting episode to Up Next, in {@link #order}. Returns how many were added.
     * Blocks on the database write: call off the main thread.
     */
    public static int addAllToQueue() throws ExecutionException, InterruptedException {
        List<FeedItem> waiting = DBReader.getEpisodes(0, Integer.MAX_VALUE,
                new FeedItemFilter(FeedItemFilter.NEW_ARRIVALS), SortOrder.DATE_NEW_OLD);
        List<FeedItem> ordered = order(waiting);
        if (!ordered.isEmpty()) {
            DBWriter.addPlaylistItems(DBReader.getDefaultPlaylistId(),
                    ordered.toArray(new FeedItem[0])).get();
        }
        return ordered.size();
    }

    /**
     * Show by show, each show in the order its own page uses (its sort setting, newest first by
     * default). Shows come in the order of their newest waiting episode, so the most recently
     * active show is first.
     *
     * @param newestFirst the waiting episodes, newest first
     */
    @VisibleForTesting
    @NonNull
    static List<FeedItem> order(@NonNull List<FeedItem> newestFirst) {
        Map<Long, List<FeedItem>> byShow = new LinkedHashMap<>();
        for (FeedItem item : newestFirst) {
            if (item.getMedia() == null) {
                continue;
            }
            List<FeedItem> show = byShow.get(item.getFeedId());
            if (show == null) {
                show = new ArrayList<>();
                byShow.put(item.getFeedId(), show);
            }
            show.add(item);
        }
        List<FeedItem> out = new ArrayList<>();
        for (List<FeedItem> show : byShow.values()) {
            SortOrder sort = show.get(0).getFeed() != null ? show.get(0).getFeed().getSortOrder() : null;
            FeedItemPermutors.getPermutor(sort != null ? sort : SortOrder.DATE_NEW_OLD).reorder(show);
            out.addAll(show);
        }
        return out;
    }
}
