package de.danoeh.antennapod.playback.service.internal;

import androidx.annotation.NonNull;

/**
 * What auto-advance does when the current episode ends: the {@link NextEpisodePicker.Pick} plus
 * the rules that can stop playback before it. PlaybackService acts on this, and the player
 * screen's "Next:" line previews the same decision, so the two cannot disagree.
 */
public final class NextEpisodeDecision {

    /**
     * Why playback stops after the current episode, or {@link #NONE} when it goes on.
     */
    public enum Stop {
        NONE,
        /** Nothing queued, nothing in the playlist, and the show doesn't continue. */
        NOTHING_NEXT,
        /** Continuous playback is off in the settings. */
        CONTINUOUS_OFF,
        /** The listener asked to stop after this episode. */
        STOP_AFTER_THIS,
        /** An episode sleep timer ends with this episode. */
        SLEEP_TIMER,
        /** The next episode would stream, and streaming isn't allowed on this network. */
        STREAMING_NOT_ALLOWED
    }

    @NonNull
    public final NextEpisodePicker.Pick pick;
    @NonNull
    public final Stop stop;

    private NextEpisodeDecision(@NonNull NextEpisodePicker.Pick pick, @NonNull Stop stop) {
        this.pick = pick;
        this.stop = stop;
    }

    /**
     * @param followQueue        Continuous playback setting
     * @param sleepTimerAllows   false when an episode sleep timer ends with this episode
     * @param stopAfterThis      the listener asked to stop after this episode
     * @param nextStreamBlocked  the next episode isn't on the device and streaming isn't allowed
     */
    public static NextEpisodeDecision decide(@NonNull NextEpisodePicker.Pick pick, boolean followQueue,
                                             boolean sleepTimerAllows, boolean stopAfterThis,
                                             boolean nextStreamBlocked) {
        Stop stop;
        if (pick.item == null) {
            stop = Stop.NOTHING_NEXT;
        } else if (!followQueue) {
            stop = Stop.CONTINUOUS_OFF;
        } else if (stopAfterThis) {
            stop = Stop.STOP_AFTER_THIS;
        } else if (!sleepTimerAllows) {
            stop = Stop.SLEEP_TIMER;
        } else if (nextStreamBlocked) {
            stop = Stop.STREAMING_NOT_ALLOWED;
        } else {
            stop = Stop.NONE;
        }
        return new NextEpisodeDecision(pick, stop);
    }

    /** True when the next episode is loaded but not started (the player shows it paused). */
    public boolean loadsNextPaused() {
        return stop == Stop.CONTINUOUS_OFF || stop == Stop.STOP_AFTER_THIS || stop == Stop.SLEEP_TIMER;
    }
}
