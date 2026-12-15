package de.danoeh.antennapod.net.download.service.episode.autodownload;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.util.Log;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import de.danoeh.antennapod.model.feed.FeedItemFilter;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedPreferences;
import de.danoeh.antennapod.model.feed.SortOrder;
import de.danoeh.antennapod.net.download.serviceinterface.DownloadServiceInterface;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import de.danoeh.antennapod.net.common.NetworkUtils;

/**
 * Implements the automatic download algorithm used by AntennaPod. This class assumes that
 * the client uses the {@link EpisodeCleanupAlgorithm}.
 */
public class AutomaticDownloadAlgorithm {
    private static final String TAG = "DownloadAlgorithm";
    /**
     * Bounds the arrivals read per run. The episode cache size caps what is
     * actually downloaded; this only keeps a long-unvisited watermark from
     * loading thousands of rows (most of them filtered out per feed).
     */
    static final int MAX_ARRIVAL_CANDIDATES = 500;

    /**
     * Looks for undownloaded episodes in the queue or list of new items and request a download if
     * 1. Network is available
     * 2. The device is charging or the user allows auto download on battery
     * 3. There is free space in the episode cache
     * This method is executed on an internal single thread executor.
     *
     * @param context  Used for accessing the DB.
     * @return A Runnable that will be submitted to an ExecutorService.
     */
    public Runnable autoDownloadUndownloadedItems(final Context context) {
        return () -> {

            // true if we should auto download based on network status
            boolean networkShouldAutoDl = NetworkUtils.isAutoDownloadAllowed();

            // true if we should auto download based on power status
            boolean powerShouldAutoDl = deviceCharging(context) || UserPreferences.isEnableAutodownloadOnBattery();

            // we should only auto download if both network AND power are happy
            if (networkShouldAutoDl && powerShouldAutoDl) {

                Log.d(TAG, "Performing auto-dl of undownloaded episodes");

                final List<FeedItem> candidates = selectCandidates(
                        UserPreferences.isEnableAutodownloadQueue());

                int autoDownloadableEpisodes = candidates.size();
                int downloadedEpisodes = DBReader.getTotalEpisodeCount(new FeedItemFilter(FeedItemFilter.DOWNLOADED));
                downloadedEpisodes += DownloadServiceInterface.get().getNumberOfActiveDownloads(context);
                int deletedEpisodes = EpisodeCleanupAlgorithmFactory.build()
                        .makeRoomForEpisodes(context, autoDownloadableEpisodes);
                boolean cacheIsUnlimited =
                        UserPreferences.getEpisodeCacheSize() == UserPreferences.EPISODE_CACHE_SIZE_UNLIMITED;
                int episodeCacheSize = UserPreferences.getEpisodeCacheSize();

                int episodeSpaceLeft;
                if (cacheIsUnlimited || episodeCacheSize >= downloadedEpisodes + autoDownloadableEpisodes) {
                    episodeSpaceLeft = autoDownloadableEpisodes;
                } else {
                    episodeSpaceLeft = episodeCacheSize - (downloadedEpisodes - deletedEpisodes);
                }

                List<FeedItem> itemsToDownload = candidates.subList(0, episodeSpaceLeft);
                if (!itemsToDownload.isEmpty()) {
                    Log.d(TAG, "Enqueueing " + itemsToDownload.size() + " items for download");

                    for (FeedItem episode : itemsToDownload) {
                        DownloadServiceInterface.get().download(context, episode);
                    }
                }
            }
        };
    }

    /**
     * Inbox-deprecation policy: auto-download candidates come from PLAYLIST
     * membership and from NEW ARRIVALS, not the removed NEW flag. Order =
     * download priority: the queue / Up Next first (it is what plays next),
     * then every other playlist in listing order, items in play order, then
     * new arrivals newest first. Per-feed auto-download settings and episode
     * filters still apply; already-downloaded, media-less, and local-feed
     * items are skipped. Package-visible for unit tests.
     *
     * <p>New arrivals (published after the "seen" watermark, unplayed, in no
     * playlist) are what the Inbox used to hold, and the Inbox was what
     * upstream auto-download fetched. Drawing only on playlists meant a show
     * with auto-download switched on but no auto-add rule -- every show
     * imported from another app, and every "Library only" subscription --
     * never downloaded anything (feedback #33, 2026-12-12: "I can't get any
     * of my podcasts to download automatically when a new release is
     * present", a listener who switched from Podcast Addict).
     *
     * @param includeQueue honor the "include queue in auto download" setting
     */
    static List<FeedItem> selectCandidates(boolean includeQueue) {
        List<FeedItem> candidates = new ArrayList<>();
        long defaultPlaylistId = DBReader.getDefaultPlaylistId();
        if (includeQueue) {
            candidates.addAll(DBReader.getPlaylistItems(defaultPlaylistId));
        }
        for (de.danoeh.antennapod.model.feed.Playlist playlist : DBReader.getPlaylists()) {
            if (playlist.isDefault()) {
                continue; // handled above (and only when enabled)
            }
            for (FeedItem item : DBReader.getPlaylistItems(playlist.getId())) {
                if (!candidates.contains(item)) {
                    candidates.add(item);
                }
            }
        }
        List<FeedItem> arrivals = DBReader.getEpisodes(0, MAX_ARRIVAL_CANDIDATES,
                new FeedItemFilter(FeedItemFilter.NEW_ARRIVALS, FeedItemFilter.NOT_DOWNLOADED),
                SortOrder.DATE_NEW_OLD);
        for (FeedItem item : arrivals) {
            if (!candidates.contains(item)) {
                candidates.add(item);
            }
        }
        Iterator<FeedItem> it = candidates.iterator();
        while (it.hasNext()) {
            FeedItem item = it.next();
            FeedPreferences feedPrefs = item.getFeed() != null
                    ? item.getFeed().getPreferences() : null;
            boolean feedAllows = feedPrefs == null
                    || (feedPrefs.isAutoDownload(UserPreferences.isEnableAutodownloadGlobal())
                        && feedPrefs.getFilter().shouldAutoDownload(item));
            if (!feedAllows
                    || !item.isAutoDownloadEnabled()
                    || item.isDownloaded()
                    || !item.hasMedia()
                    || (item.getFeed() != null && item.getFeed().isLocalFeed())) {
                it.remove();
            }
        }
        return candidates;
    }

    /**
     * @return true if the device is charging
     */
    public static boolean deviceCharging(Context context) {
        // from http://developer.android.com/training/monitoring-device-state/battery-monitoring.html
        IntentFilter intentFilter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        Intent batteryStatus = context.registerReceiver(null, intentFilter);

        int status = batteryStatus.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        return (status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL);

    }
}
