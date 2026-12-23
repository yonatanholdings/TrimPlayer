package de.danoeh.antennapod.playback.service;

import androidx.annotation.NonNull;
import androidx.annotation.WorkerThread;

import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.playback.service.internal.DbNextEpisodeLookup;
import de.danoeh.antennapod.playback.service.internal.NextEpisodeDecision;
import de.danoeh.antennapod.playback.service.internal.NextEpisodePicker;
import de.danoeh.antennapod.storage.preferences.PlaybackPreferences;
import de.danoeh.antennapod.storage.preferences.UserPreferences;

/**
 * What plays after the current episode, and why: the decision auto-advance will make, computed
 * the same way but without its side effects. Feeds the player screen's "Next:" line.
 */
public final class NextEpisodePreview {

    private NextEpisodePreview() {
    }

    /** Reads the database: call off the main thread. */
    @WorkerThread
    @NonNull
    public static NextEpisodeDecision compute(@NonNull FeedItem current) {
        return decide(current, true, PlaybackPreferences.getStopAfterItemId() == current.getId());
    }

    /**
     * The decision for {@code current} under the live settings. Auto-advance passes the sleep
     * timer's answer and whether this advance honours "stop after this episode" (a skip doesn't).
     */
    @WorkerThread
    @NonNull
    static NextEpisodeDecision decide(@NonNull FeedItem current, boolean sleepTimerAllows,
                                      boolean stopAfterThis) {
        NextEpisodePicker.Pick pick = NextEpisodePicker.pick(current,
                PlaybackPreferences.getActivePlaylistId(), PlaybackPreferences.NO_ACTIVE_PLAYLIST,
                PlaybackPreferences.getFeedRunItemId(), continueWithShow(), DbNextEpisodeLookup.INSTANCE);
        boolean blocked = pick.item != null && DbNextEpisodeLookup.streamBlocked(pick.item);
        return NextEpisodeDecision.decide(pick, UserPreferences.isFollowQueue(), sleepTimerAllows,
                stopAfterThis, blocked);
    }

    @NonNull
    public static NextEpisodePicker.ContinueWithShow continueWithShow() {
        String mode = UserPreferences.getContinueWithShowMode();
        if (UserPreferences.CONTINUE_WITH_SHOW_NEVER.equals(mode)) {
            return NextEpisodePicker.ContinueWithShow.NEVER;
        } else if (UserPreferences.CONTINUE_WITH_SHOW_DOWNLOADED.equals(mode)) {
            return NextEpisodePicker.ContinueWithShow.DOWNLOADED;
        }
        return NextEpisodePicker.ContinueWithShow.ALWAYS;
    }

    /**
     * Toggle "stop after this episode" for {@code itemId}; returns the new state.
     */
    public static boolean toggleStopAfter(long itemId) {
        boolean on = PlaybackPreferences.getStopAfterItemId() != itemId;
        PlaybackPreferences.setStopAfterItemId(on ? itemId : PlaybackPreferences.NO_STOP_AFTER);
        return on;
    }
}
