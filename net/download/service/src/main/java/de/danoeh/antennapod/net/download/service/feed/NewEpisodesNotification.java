package de.danoeh.antennapod.net.download.service.feed;

import android.Manifest;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Resources;

import android.graphics.Bitmap;
import android.os.Build;
import android.util.Log;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import com.bumptech.glide.Glide;
import com.bumptech.glide.request.RequestOptions;
import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedCounter;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedItemFilter;
import de.danoeh.antennapod.model.feed.FeedPreferences;
import de.danoeh.antennapod.model.feed.SortOrder;
import de.danoeh.antennapod.net.download.service.R;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.storage.database.PodDBAdapter;

import de.danoeh.antennapod.ui.notifications.NotificationUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class NewEpisodesNotification {
    private static final String TAG = "NewEpisodesNotification";
    private static final String GROUP_KEY = "de.danoeh.antennapod.EPISODES";
    /**
     * Counter used to spot episodes that arrived during a refresh.
     *
     * <p>This was SHOW_NEW, which counts {@code FeedItem.NEW}. Retiring the Inbox
     * stopped anything from setting that flag and cleared the existing ones, so
     * both the before and after counts were permanently 0 and the
     * {@code after > before} test below could never fire — per-feed episode
     * notifications went silent. Unplayed is the flag a newly fetched episode
     * actually carries now. Playback during the refresh window can only lower
     * the after-count, so the comparison still never fires spuriously.
     */
    private static final FeedCounter COUNTER = FeedCounter.SHOW_UNPLAYED;
    /** Lines an expanded InboxStyle notification shows comfortably. */
    static final int MAX_LISTED_TITLES = 5;

    private Map<Long, Integer> countersBefore;

    public NewEpisodesNotification() {
    }

    public void loadCountersBeforeRefresh() {
        PodDBAdapter adapter = PodDBAdapter.getInstance();
        adapter.open();
        countersBefore = adapter.getFeedCounters(COUNTER);
        adapter.close();
    }

    public void showIfNeeded(Context context, Feed feed) {
        FeedPreferences prefs = feed.getPreferences();
        if (!prefs.getKeepUpdated() || !prefs.getShowEpisodeNotification()) {
            return;
        }

        int newEpisodesBefore = countersBefore.containsKey(feed.getId()) ? countersBefore.get(feed.getId()) : 0;
        int newEpisodesAfter = getNewEpisodeCount(feed.getId());

        Log.d(TAG, "New episodes before: " + newEpisodesBefore + ", after: " + newEpisodesAfter);
        if (newEpisodesAfter > newEpisodesBefore) {
            // The counter is the feed's whole unplayed backlog, so only the increase arrived in
            // this refresh. Reporting the backlog read "Show has 214 new episodes" for one release.
            int arrived = newEpisodesAfter - newEpisodesBefore;
            List<String> titles = getNewestUnplayedTitles(feed, Math.min(arrived, MAX_LISTED_TITLES));
            NotificationManagerCompat notificationManager = NotificationManagerCompat.from(context);
            showNotification(arrived, titles, feed, context, notificationManager);
        }
    }

    private static void showNotification(int newEpisodes, List<String> titles, Feed feed, Context context,
                                         NotificationManagerCompat notificationManager) {
        Intent intent = new Intent();
        intent.setAction("NewEpisodes" + feed.getId());
        intent.setComponent(new ComponentName(context, "de.danoeh.antennapod.activity.MainActivity"));
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.putExtra("fragment_feed_id", feed.getId());
        PendingIntent pendingIntent = PendingIntent.getActivity(context, 0, intent,
                (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));

        Notification notification = buildNotification(context, feed.getTitle(), newEpisodes, titles)
                .setLargeIcon(loadIcon(context, feed))
                .setContentIntent(pendingIntent)
                .build();
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) {
            notificationManager.notify(NotificationUtils.CHANNEL_ID_EPISODE_NOTIFICATIONS,
                    feed.hashCode(), notification);
        }
        showGroupSummaryNotification(context, notificationManager);
    }

    /**
     * Names the episodes, not just the show (feedback #32, 2026-12-10: "Is there any way to have
     * notifications show the name of the episode, as opposed to '[podcast] has xxx new
     * episodes'?"). One episode: the show is the title and the episode is the text. Several: the
     * count is the text, and the expanded notification lists the newest episode titles.
     * Falls back to the old count-only wording when no title could be read.
     * Package-visible for unit tests.
     */
    static NotificationCompat.Builder buildNotification(Context context, String feedTitle,
                                                        int newEpisodes, List<String> titles) {
        Resources res = context.getResources();
        String countText = res.getQuantityString(
                R.plurals.new_episode_notification_message, newEpisodes, newEpisodes, feedTitle);
        NotificationCompat.Builder builder = new NotificationCompat.Builder(
                context, NotificationUtils.CHANNEL_ID_EPISODE_NOTIFICATIONS)
                .setSmallIcon(R.drawable.ic_notification_new)
                .setGroup(GROUP_KEY)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true);
        if (titles.isEmpty() || feedTitle == null) {
            return builder
                    .setContentTitle(res.getQuantityString(R.plurals.new_episode_notification_title, newEpisodes))
                    .setContentText(countText);
        }
        builder.setContentTitle(feedTitle);
        if (newEpisodes == 1) {
            return builder
                    .setContentText(titles.get(0))
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(titles.get(0)));
        }
        String shortCount = res.getQuantityString(
                R.plurals.new_episodes_count_short, newEpisodes, newEpisodes);
        NotificationCompat.InboxStyle style = new NotificationCompat.InboxStyle()
                .setBigContentTitle(feedTitle);
        for (String title : titles) {
            style.addLine(title);
        }
        if (newEpisodes > titles.size()) {
            style.setSummaryText(shortCount);
        }
        return builder.setContentText(shortCount).setStyle(style);
    }

    private static void showGroupSummaryNotification(Context context, NotificationManagerCompat notificationManager) {
        Intent intent = new Intent();
        intent.setAction("NewEpisodes");
        intent.setComponent(new ComponentName(context, "de.danoeh.antennapod.activity.MainActivity"));
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.putExtra("fragment_tag", "NewEpisodesFragment");
        PendingIntent pendingIntent = PendingIntent.getActivity(context, 0, intent,
                (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));

        Notification notificationGroupSummary = new NotificationCompat.Builder(
                context, NotificationUtils.CHANNEL_ID_EPISODE_NOTIFICATIONS)
                .setSmallIcon(R.drawable.ic_notification_new)
                .setContentTitle(context.getString(R.string.new_episode_notification_group_text))
                .setContentIntent(pendingIntent)
                .setGroup(GROUP_KEY)
                .setGroupSummary(true)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .build();
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) {
            notificationManager.notify(NotificationUtils.CHANNEL_ID_EPISODE_NOTIFICATIONS,
                    0, notificationGroupSummary);
        }
    }

    private static Bitmap loadIcon(Context context, Feed feed) {
        int iconSize = (int) (128 * context.getResources().getDisplayMetrics().density);
        try {
            return Glide.with(context)
                    .asBitmap()
                    .load(feed.getImageUrl())
                    .apply(new RequestOptions().centerCrop())
                    .submit(iconSize, iconSize)
                    .get();
        } catch (Throwable tr) {
            return null;
        }
    }

    private static List<String> getNewestUnplayedTitles(Feed feed, int limit) {
        List<String> titles = new ArrayList<>();
        if (limit <= 0) {
            return titles;
        }
        try {
            // A probe Feed: getFeedItemList replaces the items of the Feed it is given, and the
            // refreshed feed passed in here is still in use by the update worker.
            Feed probe = new Feed(feed.getDownloadUrl(), null, feed.getTitle());
            probe.setId(feed.getId());
            for (FeedItem item : DBReader.getFeedItemList(probe,
                    new FeedItemFilter(FeedItemFilter.UNPLAYED), SortOrder.DATE_NEW_OLD, 0, limit)) {
                if (item.getTitle() != null && !item.getTitle().trim().isEmpty()) {
                    titles.add(item.getTitle().trim());
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not read new episode titles", e);
        }
        return titles;
    }

    private static int getNewEpisodeCount(long feedId) {
        PodDBAdapter adapter = PodDBAdapter.getInstance();
        adapter.open();
        Map<Long, Integer> counters = adapter.getFeedCounters(COUNTER, feedId);
        int episodeCount = counters.containsKey(feedId) ? counters.get(feedId) : 0;
        adapter.close();
        return episodeCount;
    }
}
