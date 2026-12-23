package de.danoeh.antennapod.playback.service.internal;

import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.net.common.NetworkUtils;
import de.danoeh.antennapod.storage.database.DBReader;

/**
 * {@link NextEpisodePicker.Lookup} on the database, shared by auto-advance and its preview.
 */
public final class DbNextEpisodeLookup implements NextEpisodePicker.Lookup {
    public static final DbNextEpisodeLookup INSTANCE = new DbNextEpisodeLookup();

    private DbNextEpisodeLookup() {
    }

    @Override
    public boolean isInPlaylist(long playlistId, long itemId) {
        return DBReader.isItemInPlaylist(playlistId, itemId);
    }

    @Override
    public boolean isInQueue(long itemId) {
        return DBReader.isItemInPlaylist(DBReader.getDefaultPlaylistId(), itemId);
    }

    @Override
    public FeedItem nextInPlaylist(long playlistId, FeedItem item) {
        return DBReader.getNextInPlaylist(playlistId, item);
    }

    @Override
    public FeedItem nextInQueue(FeedItem item) {
        return DBReader.getNextInQueue(item);
    }

    @Override
    public FeedItem nextInFeed(FeedItem item) {
        return DBReader.getNextInFeed(item);
    }

    @Override
    public FeedItem firstInPlaylist(long playlistId, long excludeItemId) {
        return DBReader.getFirstInPlaylist(playlistId, excludeItemId);
    }

    @Override
    public boolean canPlayNow(FeedItem item) {
        return !streamBlocked(item) && (isOnDevice(item) || NetworkUtils.networkAvailable());
    }

    /** The episode isn't on the device and streaming isn't allowed on this network. */
    public static boolean streamBlocked(FeedItem item) {
        return !isOnDevice(item) && !NetworkUtils.isStreamingAllowed();
    }

    private static boolean isOnDevice(FeedItem item) {
        FeedMedia media = item.getMedia();
        return (media != null && media.localFileAvailable())
                || (item.getFeed() != null && item.getFeed().isLocalFeed());
    }
}
