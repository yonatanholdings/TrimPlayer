package de.danoeh.antennapod.storage.database;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.SortOrder;

public class WaitingEpisodesTest {

    private static Feed show(long id, SortOrder sort) {
        Feed feed = new Feed("https://example.com/" + id + ".xml", null, "show " + id);
        feed.setId(id);
        feed.setSortOrder(sort);
        return feed;
    }

    private static FeedItem episode(long id, Feed feed, long day) {
        FeedItem item = new FeedItem();
        item.setId(id);
        item.setFeed(feed);
        item.setFeedId(feed.getId());
        item.setPubDate(new Date(day * 86_400_000L));
        item.setMedia(new FeedMedia(item, "https://example.com/" + id + ".mp3", 0, "audio/mpeg"));
        return item;
    }

    private static List<Long> ids(List<FeedItem> items) {
        List<Long> out = new ArrayList<>();
        for (FeedItem item : items) {
            out.add(item.getId());
        }
        return out;
    }

    @Test
    public void eachShowKeepsItsOwnSortOrder() {
        Feed news = show(1, null);                        // default: newest first
        Feed serial = show(2, SortOrder.DATE_OLD_NEW);    // a serial, oldest first
        // The New episodes list, newest first across shows.
        List<FeedItem> waiting = Arrays.asList(
                episode(13, news, 30), episode(22, serial, 29), episode(12, news, 20),
                episode(21, serial, 10), episode(11, news, 5));

        List<FeedItem> ordered = WaitingEpisodes.order(waiting);

        // News first (its newest episode is the newest overall), newest first; then the serial
        // oldest first.
        assertEquals(Arrays.asList(13L, 12L, 11L, 21L, 22L), ids(ordered));
    }

    @Test
    public void episodesWithoutMediaAreLeftOut() {
        Feed news = show(1, null);
        FeedItem noMedia = episode(14, news, 31);
        noMedia.setMedia(null);

        List<FeedItem> ordered = WaitingEpisodes.order(Arrays.asList(noMedia, episode(13, news, 30)));

        assertEquals(Arrays.asList(13L), ids(ordered));
    }

    @Test
    public void nothingWaitingAddsNothing() {
        assertEquals(0, WaitingEpisodes.order(new ArrayList<>()).size());
    }
}
