package de.danoeh.antennapod.storage.database;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.net.download.serviceinterface.AutoDownloadManager;
import de.danoeh.antennapod.net.download.serviceinterface.DownloadServiceInterface;
import de.danoeh.antennapod.net.download.serviceinterface.DownloadServiceInterfaceStub;
import de.danoeh.antennapod.net.sync.serviceinterface.SynchronizationQueue;
import de.danoeh.antennapod.net.sync.serviceinterface.SynchronizationQueueStub;
import de.danoeh.antennapod.storage.preferences.PlaybackPreferences;
import de.danoeh.antennapod.storage.preferences.UserPreferences;

/**
 * "Add all my shows to Up Next": a listener with one queue whose shows came from the Inbox had
 * no auto-add rules, so new episodes never reached Up Next (2026-12-23). With the switch on,
 * every subscribed show feeds Up Next as if it had a rule from when the switch went on.
 */
@RunWith(RobolectricTestRunner.class)
public class AutoAddAllShowsTest {
    private static final long DAY = 86_400_000L;
    private Context context;
    private long now;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        UserPreferences.init(context);
        PlaybackPreferences.init(context);
        AutoDownloadManager.setInstance(new AutoDownloadManager() {
            @Override
            public java.util.concurrent.Future<?> autodownloadUndownloadedItems(Context ctx) {
                return java.util.concurrent.CompletableFuture.completedFuture(null);
            }

            @Override
            public void performAutoCleanup(Context ctx) {
            }
        });
        DownloadServiceInterface.setImpl(new DownloadServiceInterfaceStub());
        SynchronizationQueue.setInstance(new SynchronizationQueueStub());
        PodDBAdapter.init(context);
        PodDBAdapter.deleteDatabase();
        PodDBAdapter adapter = PodDBAdapter.getInstance();
        adapter.open();
        adapter.close();
        now = System.currentTimeMillis();
    }

    @After
    public void tearDown() {
        context.getSharedPreferences(context.getPackageName() + "_preferences", Context.MODE_PRIVATE).edit()
                .putBoolean(UserPreferences.PREF_AUTO_ADD_ALL_SHOWS_TO_QUEUE, false).commit();
        PodDBAdapter.tearDownTests();
    }

    private static FeedItem item(String id, long pubDate, Feed feed) {
        FeedItem item = new FeedItem();
        item.setItemIdentifier(id);
        item.setTitle(id);
        item.setPubDate(new Date(pubDate));
        item.setMedia(new FeedMedia(item, "https://example.com/" + id + ".mp3", 2, "audio/mpeg"));
        item.setFeed(feed);
        return item;
    }

    /**
     * A subscribed show with one episode, then a refresh that brings {@code newItems}.
     */
    private void refreshWith(FeedItem... newItems) {
        Feed feed = new Feed("https://example.com/show.xml", null, "show");
        feed.setItems(new ArrayList<>());
        feed.getItems().add(item("old", now - 30 * DAY, feed));
        feed = FeedDatabaseWriter.updateFeed(context, feed, false);

        Feed refreshed = new Feed("https://example.com/show.xml", null, "show");
        refreshed.setId(feed.getId());
        refreshed.setItems(new ArrayList<>());
        refreshed.getItems().add(item("old", now - 30 * DAY, refreshed));
        for (FeedItem newItem : newItems) {
            newItem.setFeed(refreshed);
            refreshed.getItems().add(newItem);
        }
        FeedDatabaseWriter.updateFeed(context, refreshed, false);
    }

    private static List<String> upNext() throws Exception {
        // Auto-add writes on the database's single background thread; an empty write queued
        // behind it returns once it has landed.
        DBWriter.addPlaylistItems(DBReader.getDefaultPlaylistId()).get();
        List<String> ids = new ArrayList<>();
        for (FeedItem item : DBReader.getPlaylistItems(DBReader.getDefaultPlaylistId())) {
            ids.add(item.getItemIdentifier());
        }
        return ids;
    }

    private void switchOn(long since) {
        context.getSharedPreferences(context.getPackageName() + "_preferences", Context.MODE_PRIVATE).edit()
                .putBoolean(UserPreferences.PREF_AUTO_ADD_ALL_SHOWS_TO_QUEUE, true).commit();
        UserPreferences.setAutoAddAllShowsSince(since);
    }

    @Test
    public void newEpisodeOfAShowWithoutARuleGoesToUpNext() throws Exception {
        switchOn(now - DAY);

        refreshWith(item("new", now, null));

        assertEquals(Collections.singletonList("new"), upNext());
    }

    @Test
    public void episodePublishedBeforeTheSwitchWentOnIsNotAdded() throws Exception {
        switchOn(now - DAY);

        refreshWith(item("before", now - 2 * DAY, null), item("after", now, null));

        assertEquals(Collections.singletonList("after"), upNext());
    }

    @Test
    public void withTheSwitchOffNothingIsAdded() throws Exception {
        refreshWith(item("new", now, null));

        assertTrue(upNext().isEmpty());
    }
}
