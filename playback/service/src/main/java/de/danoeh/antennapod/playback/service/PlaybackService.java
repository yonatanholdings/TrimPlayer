package de.danoeh.antennapod.playback.service;

import static de.danoeh.antennapod.model.feed.FeedPreferences.SPEED_USE_GLOBAL;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothA2dp;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.SoundPool;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.service.quicksettings.TileService;
import android.support.v4.media.MediaBrowserCompat;
import android.support.v4.media.MediaDescriptionCompat;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.text.TextUtils;
import android.util.Log;
import android.util.Pair;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.ViewConfiguration;
import android.webkit.URLUtil;
import android.widget.Toast;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.car.app.connection.CarConnection;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.media.MediaBrowserServiceCompat;
import androidx.media.utils.MediaConstants;

import de.danoeh.antennapod.event.AnalyticsEvent;
import de.danoeh.antennapod.event.PlayerStatusEvent;
import de.danoeh.antennapod.event.StatisticsEvent;
import de.danoeh.antennapod.net.sync.serviceinterface.SynchronizationQueue;
import de.danoeh.antennapod.playback.service.internal.AutoMediaSessionUtils;
import de.danoeh.antennapod.playback.service.internal.ClockSleepTimer;
import de.danoeh.antennapod.playback.service.internal.DbNextEpisodeLookup;
import de.danoeh.antennapod.playback.service.internal.EpisodeSleepTimer;
import de.danoeh.antennapod.playback.service.internal.LocalPSMP;
import de.danoeh.antennapod.playback.service.internal.NextEpisodeDecision;
import de.danoeh.antennapod.playback.service.internal.PlayableUtils;
import de.danoeh.antennapod.playback.service.internal.PlaybackServiceNotificationBuilder;
import de.danoeh.antennapod.playback.service.internal.PlaybackServiceStateManager;
import de.danoeh.antennapod.playback.service.internal.PlaybackServiceTaskManager;
import de.danoeh.antennapod.playback.service.internal.PlaybackVolumeUpdater;
import de.danoeh.antennapod.model.playback.TimerValue;
import de.danoeh.antennapod.playback.service.internal.WearMediaSession;
import de.danoeh.antennapod.playback.service.trim.EpisodePrefetcher;
import de.danoeh.antennapod.playback.service.trim.NextPickLog;
import de.danoeh.antennapod.storage.preferences.SleepTimerType;
import de.danoeh.antennapod.ui.notifications.NotificationUtils;
import de.danoeh.antennapod.ui.widget.WidgetUpdater;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Set;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.concurrent.TimeUnit;

import de.danoeh.antennapod.storage.preferences.PlaybackPreferences;
import de.danoeh.antennapod.storage.preferences.SleepTimerPreferences;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.storage.database.DBWriter;
import de.danoeh.antennapod.playback.service.internal.SleepTimer;
import de.danoeh.antennapod.ui.common.IntentUtils;
import de.danoeh.antennapod.net.common.NetworkUtils;
import de.danoeh.antennapod.event.MessageEvent;
import de.danoeh.antennapod.event.PlayerErrorEvent;
import de.danoeh.antennapod.event.playback.BufferUpdateEvent;
import de.danoeh.antennapod.event.playback.PlaybackPositionEvent;
import de.danoeh.antennapod.event.playback.PlaybackServiceEvent;
import de.danoeh.antennapod.event.playback.SleepTimerUpdatedEvent;
import de.danoeh.antennapod.event.settings.SkipIntroEndingChangedEvent;
import de.danoeh.antennapod.event.settings.SpeedPresetChangedEvent;
import de.danoeh.antennapod.event.settings.VolumeAdaptionChangedEvent;
import de.danoeh.antennapod.model.feed.Chapter;
import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedItemFilter;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.FeedPreferences;
import de.danoeh.antennapod.model.playback.MediaType;
import de.danoeh.antennapod.model.playback.Playable;
import de.danoeh.antennapod.playback.base.PlaybackServiceMediaPlayer;
import de.danoeh.antennapod.playback.base.PlayerStatus;
import de.danoeh.antennapod.playback.cast.CastPsmp;
import de.danoeh.antennapod.playback.cast.CastStateListener;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import de.danoeh.antennapod.ui.appstartintent.MainActivityStarter;
import de.danoeh.antennapod.ui.appstartintent.VideoPlayerActivityStarter;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/**
 * Controls the MediaPlayer that plays a FeedMedia-file
 */
public class PlaybackService extends MediaBrowserServiceCompat {
    /**
     * Logging tag
     */
    private static final String TAG = "PlaybackService";

    public static final String ACTION_PLAYER_STATUS_CHANGED = "action.de.danoeh.antennapod.core.service.playerStatusChanged";
    private static final String AVRCP_ACTION_PLAYER_STATUS_CHANGED = "com.android.music.playstatechanged";
    private static final String AVRCP_ACTION_META_CHANGED = "com.android.music.metachanged";

    // Stable browse-tree IDs for Android Auto — must never be localized strings
    public static final String AUTO_ROOT_ID          = "auto_media_root";
    public static final String AUTO_RECENT_ID        = "auto_recent";
    public static final String AUTO_QUEUE_ID         = "auto_queue";
    /** Shared prefs for trim-activation analytics. {@link #KEY_ENTRY_SOURCE} is written by
     *  onboarding (import source vs "start_fresh") and read here to stamp first_trim_observed. */
    public static final String PREF_TRIM_ANALYTICS    = "TrimAnalytics";
    public static final String KEY_FIRST_TRIM_OBSERVED = "firstTrimObserved";
    public static final String KEY_ENTRY_SOURCE       = "entrySource";
    /** Count of auto-skips this install has performed. Read by the review prompt,
     *  which only asks after the user has actually felt the feature work. */
    public static final String KEY_TRIM_SKIP_COUNT    = "trimSkipCount";
    public static final String AUTO_DOWNLOADS_ID     = "auto_downloads";
    public static final String AUTO_EPISODES_ID      = "auto_episodes";
    public static final String AUTO_SUBSCRIPTIONS_ID = "auto_subscriptions";
    public static final String AUTO_FEED_ID_PREFIX   = "auto_feed:";

    /**
     * Custom actions used by Android Wear, Android Auto, and Android (API 33+ only)
     */
    private static final String CUSTOM_ACTION_SKIP_TO_NEXT = "action.de.danoeh.antennapod.core.service.skipToNext";
    private static final String CUSTOM_ACTION_FAST_FORWARD = "action.de.danoeh.antennapod.core.service.fastForward";
    private static final String CUSTOM_ACTION_REWIND = "action.de.danoeh.antennapod.core.service.rewind";
    private static final String CUSTOM_ACTION_CHANGE_PLAYBACK_SPEED =
            "action.de.danoeh.antennapod.core.service.changePlaybackSpeed";
    private static final String CUSTOM_ACTION_TOGGLE_SLEEP_TIMER =
            "action.de.danoeh.antennapod.core.service.toggleSleepTimer";
    public static final String CUSTOM_ACTION_NEXT_CHAPTER = "action.de.danoeh.antennapod.core.service.next_chapter";

    /**
     * Set a max number of episodes to load for Android Auto, otherwise there could be performance issues
     */
    public static final int MAX_ANDROID_AUTO_EPISODES_PER_FEED = 100;

    /**
     * Is true if service is running.
     */
    public static boolean isRunning = false;
    /**
     * Is true if the service was running, but paused due to headphone disconnect
     */
    private static boolean transientPause = false;
    /**
     * Is true if the service was paused due to device mute.
     */
    private boolean mutePause = false;
    /**
     * Is true if a Cast Device is connected to the service.
     */
    private static volatile boolean isCasting = false;

    private PlaybackServiceMediaPlayer mediaPlayer;
    private PlaybackServiceTaskManager taskManager;
    private SleepTimer sleepTimer;
    private PlaybackServiceStateManager stateManager;
    private Disposable positionEventTimer;
    private PlaybackServiceNotificationBuilder notificationBuilder;
    private CastStateListener castStateListener;
    private final CompositeDisposable singleShotDisposables = new CompositeDisposable();

    private String autoSkippedFeedMediaId = null;
    private String positionJustResetAfterPlayback = null;
    private int clickCount = 0;
    // Silence-skip tracking: compare actual vs. expected position advance each tick.
    private int silenceTrackLastPos = -1;
    private long silenceTrackLastTime = -1;
    private BroadcastReceiver volumeReceiver = null;
    // Per-podcast auto-boost: track the previous STREAM_MUSIC volume so we can
    // detect a redundant volume-up press at the ceiling (or volume-down well
    // below ceiling) and step the current feed's volumeAdaptionSetting up/down
    // the ladder. Cooldown prevents one rocker hold from skipping multiple
    // levels.
    private int autoBoostLastVolume = -1;
    private int autoBoostMaxVolume = -1;
    private long autoBoostLastChangeMs = 0;
    private static final long AUTO_BOOST_COOLDOWN_MS = 2000L;
    private final Handler clickHandler = new Handler(Looper.getMainLooper());

    private volatile List<de.danoeh.antennapod.playback.service.trim.TrimClient.Segment> currentSegments = Collections.emptyList();
    private final Handler trimPollHandler = new Handler(Looper.getMainLooper());
    private String activePollingJobId = null;

    /** Debug-only: last segments received from backend, readable by the debug preference dialog. */
    public static volatile List<de.danoeh.antennapod.playback.service.trim.TrimClient.Segment> debugLastSegments = Collections.emptyList();
    public static volatile String debugLastSegmentsEpisode = null;

    /**
     * True only when the installed app is actually debuggable.
     *
     * Prefer this over {@code BuildConfig.DEBUG} for anything a user could see or feel. There is
     * no import of BuildConfig in this file, so it resolves to this LIBRARY module's BuildConfig,
     * and a library's DEBUG flag is not a dependable statement about the build type of the app
     * that ships it. The application's own debuggable flag is what we actually mean, and it comes
     * from the manifest that shipped rather than from which module a constant was compiled into.
     *
     * Prompted by an observation on 2026-09-03: a toast reading "[TrimBrain] 4 segments received"
     * appeared over the mini-player with the release package com.trimplayer (versionCode 5000713,
     * not debuggable) in the foreground, having just fetched exactly 4 segments. The debug package
     * com.trimplayer.debug was also running at the time and was not ruled out as the source, and
     * a string scan of the release APK was inconclusive — "[TrimBrain] " is present in
     * classes.dex, but "[Stub] " from the sibling debug branch a few lines above is not, which
     * one value of the same constant cannot explain. So: not proven, but the gate below is the
     * one we want in either case.
     */
    private boolean isDebuggableBuild() {
        return (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    }

    /** Set by the segment-edit sheet while it auditions a region. When true the
     *  auto-skip loop stands down so the listener can actually hear the segment
     *  they're tuning instead of having it skipped out from under the preview. */
    public static volatile boolean trimSegmentEditPreviewActive = false;

    /** Tracks which indices in currentSegments were auto-skipped during this episode.
     *  This is the auto-skip de-dup: a segment index is skipped at most once, then
     *  suppressed until the user manually seeks back into it (see recordSeekTelemetry,
     *  which re-arms it). The de-dup must be index-based, not positional or time-based:
     *  on a streaming episode start the post-skip seekTo() frequently does NOT escape
     *  the segment (the skip-silence/speed "dance" in ExoPlayerWrapper issues its own
     *  seekTo(pos+1) that clobbers ours, landing playback back inside the segment), so
     *  a purely positional check re-fires every 1s tick forever. Cleared only when the
     *  segment set changes / the episode ends — NOT in setupPositionObserver(), which
     *  re-runs on every play/resume/seek and would otherwise wipe the de-dup mid-loop. */
    private final Set<Integer> skippedSegmentIndices = new java.util.HashSet<>();

    /** Set true when an auto-skip seekTo() failed to hold — the playhead regressed
     *  to before the segment instead of landing at its end. That is the signature of
     *  a non-seekable streaming source (the host ignores HTTP Range, or the target is
     *  past the downloaded frontier): ExoPlayer reports the seek complete, then
     *  restarts the progressive stream at position 0. Left unguarded, the index-based
     *  de-dup walks the playhead forward to the next segment and bounces again,
     *  restarting the episode from the beginning forever. Once detected we stop
     *  auto-skipping THIS episode (so it plays linearly instead of looping) and request
     *  a download so seeks work on replay. Reset per new episode (INITIALIZED). */
    private boolean trimSeekUnreliable = false;

    /** Length in seconds of the audio copy the backend measured currentSegments on — exact and a
     *  proven lower bound, either may be null (old backend, unknown, or the listener's own marks,
     *  which were made on this very file). On a dynamic-ad-insertion feed the server's copy can
     *  carry a different ad load than ours, shifting every timestamp onto the wrong audio; when
     *  the lengths provably differ, {@link #trimCopyMismatch} stands the auto-skip loop down for
     *  the episode. See {@link de.danoeh.antennapod.playback.service.trim.TrimCopyCheck}. */
    private volatile Double trimServerDurationSec = null;
    private volatile Double trimServerMinDurationSec = null;
    private boolean trimCopyMismatch = false;

    /** Pending verification of the most recent auto-skip seek: {@code {startMs, endMs,
     *  earliestCheckMs, deadlineMs}}. Evaluated on later position ticks once past
     *  {@code earliestCheckMs} — playhead below {@code startMs} means the seek regressed
     *  (→ {@link #trimSeekUnreliable}); still forward past {@code deadlineMs} means it
     *  held. Null when there is nothing to verify. */
    private long[] pendingSkipVerify = null;

    /** Protects the saved listening position while a resume-time restore seek has not landed; see
     *  {@link de.danoeh.antennapod.playback.service.internal.PositionRestoreGuard}. Without it, a streamed
     *  episode whose restore seek silently restarted the stream at the top had its real position
     *  overwritten by the automatic saver (2026-10-04: 43:00 -> 4113ms, then marked played). */
    private final de.danoeh.antennapod.playback.service.internal.PositionRestoreGuard restoreGuard =
            new de.danoeh.antennapod.playback.service.internal.PositionRestoreGuard();
    private boolean restoreGuardVetoLogged = false;

    /** Wait this long after a skip before judging the result, so a transient post-seek
     *  position read of 0 (the buffering/idle window right after a seekTo) isn't mistaken
     *  for a regression. The seek itself completes in well under this. */
    private static final long SKIP_VERIFY_SETTLE_MS = 1500L;

    /** Total window after a skip to watch for a regression before treating the seek as
     *  held. Spans the observed restart-to-0 (~1–5 s out) at the 1 s observer cadence. */
    private static final long SKIP_VERIFY_WINDOW_MS = 4000L;

    /** How far short of the seek target the playhead may legitimately sit when the skip is judged
     *  (position sampling plus the speed/skip-silence dance jitter) before we call the seek
     *  failed. */
    private static final long SKIP_VERIFY_TOLERANCE_MS = 3000L;

    /** One-shot guard so the phantom-tail end (see {@link PlaybackEndGuard}) fires at most once per
     *  episode. Reset per new episode at INITIALIZED. */
    private boolean phantomTailHandled = false;

    /** One-shot per episode: the playhead ran past the player's own duration while PLAYING. The
     *  end-of-file is behind us, so playback should have ended -- logged to catch the silent
     *  "played past the end, never advanced" stall (feedback #20). Reset with phantomTailHandled. */
    private boolean pastEndLogged = false;

    private static final int PAST_END_LOG_MARGIN_MS = 3000;

    /** How far the player's duration estimate must exceed the feed duration before we end the
     *  episode at the feed duration. Large enough that only a genuine headerless/VBR over-estimate
     *  triggers it — a few-second rounding difference (or a slightly under-stated feed) does not. */
    private static final long PHANTOM_TAIL_MARGIN_MS = 10_000L;

    /** A segment whose (duration-capped) end lands this close to the episode end is
     *  treated as running to the end: we end the episode rather than seek to the
     *  duration, which on streaming media clamps a hair short and lands back inside
     *  the segment — re-skipping every tick in an endless loop. Seen with a backend
     *  outro that extended past the real episode end. */
    private static final int SEGMENT_RUNS_TO_END_GUARD_MS = 2000;

    private SoundPool skipCueSoundPool;
    private int skipCueSoundId = 0;
    private volatile boolean skipCueLoaded = false;
    /** Debounce so the cue doesn't double-fire when the position checker ticks
     *  twice during the seek-completion window of an auto-skip. */
    private long lastSkipCueTimeMs = 0;

    // Hit/miss telemetry: rolling window of recent auto-skipped ranges and a
    // one-shot flag that lets internal callers (auto-skip, sleep timer) ask
    // seekTo() to skip telemetry attribution for the next seek.
    // Each entry is [startMs, endMs, systemTimeMs].
    private final java.util.Deque<long[]> recentAutoSkips = new java.util.ArrayDeque<>();
    private static final long REVERT_WINDOW_MS = 30_000L;
    private static final int  MIN_MISS_FORWARD_MS = 15_000;


    /**
     * Used for Lollipop notifications, Android Wear, and Android Auto.
     */
    private MediaSessionCompat mediaSession;

    private static volatile MediaType currentMediaType = MediaType.UNKNOWN;
    private LiveData<Integer> androidAutoConnectionState;
    private boolean androidAutoConnected = false;
    private Observer<Integer> androidAutoConnectionObserver;

    private final IBinder mBinder = new LocalBinder();

    public class LocalBinder extends Binder {
        public PlaybackService getService() {
            return PlaybackService.this;
        }
    }

    @Override
    public boolean onUnbind(Intent intent) {
        Log.d(TAG, "Received onUnbind event");
        return super.onUnbind(intent);
    }

    /**
     * Returns an intent which starts an audio- or videoplayer, depending on the
     * type of media that is being played. If the playbackservice is not
     * running, the type of the last played media will be looked up.
     */
    public static Intent getPlayerActivityIntent(Context context) {
        boolean showVideoPlayer;

        if (isRunning) {
            showVideoPlayer = currentMediaType == MediaType.VIDEO && !isCasting;
        } else {
            showVideoPlayer = PlaybackPreferences.getCurrentEpisodeIsVideo();
        }

        if (showVideoPlayer) {
            return new VideoPlayerActivityStarter(context).getIntent();
        } else {
            return new MainActivityStarter(context).withClearBackStack().withOpenPlayer().getIntent();
        }
    }

    /**
     * Same as {@link #getPlayerActivityIntent(Context)}, but here the type of activity
     * depends on the FeedMedia that is provided as an argument.
     */
    public static Intent getPlayerActivityIntent(Context context, Playable media) {
        if (media.getMediaType() == MediaType.VIDEO && !isCasting) {
            return new VideoPlayerActivityStarter(context).getIntent();
        } else {
            return new MainActivityStarter(context).withClearBackStack().withOpenPlayer().getIntent();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Log.d(TAG, "Service created.");
        isRunning = true;

        stateManager = new PlaybackServiceStateManager(this);
        notificationBuilder = new PlaybackServiceNotificationBuilder(this);
        androidAutoConnectionState = new CarConnection(this).getType();
        androidAutoConnectionObserver = connectionState -> {
            boolean wasConnected = androidAutoConnected;
            androidAutoConnected = connectionState == CarConnection.CONNECTION_TYPE_PROJECTION;
            if (androidAutoConnected != wasConnected) {
                // Brackets car sessions in the trim log, so "were ads skipped in the car" is
                // answerable from the log alone instead of correlating with usagestats.
                de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(PlaybackService.this,
                        androidAutoConnected ? "car connected" : "car disconnected");
            }
            if (androidAutoConnected && !wasConnected) {
                EventBus.getDefault().post(AnalyticsEvent.androidAutoConnected());
                mutePause = false; // phone mute state is irrelevant when audio routes to the car
                // Auto-start playback when the phone connects to Android Auto (intentionally
                // not behind a setting). Reuse the session play callback rather than
                // mediaPlayer.resume(): on a cold connect the service is freshly created with
                // no media loaded, so resume() would no-op. onPlay() handles every state —
                // resume when paused/prepared, prepare when initialized, and load the last
                // episode from preferences when nothing is loaded at all.
                if (mediaPlayer != null) {
                    Log.d(TAG, "Android Auto connected, auto-starting playback");
                    sessionCallback.onPlay();
                }
            } else if (!androidAutoConnected && wasConnected && mediaPlayer != null) {
                // Pause when Android Auto disconnects, gated by the same (default-on)
                // "pause on disconnect" preference used for headset/Bluetooth disconnects.
                pauseIfPauseOnDisconnect();
            }
            if (mediaPlayer != null) {
                updateMediaSession(mediaPlayer.getPlayerStatus());
            }
        };

        ContextCompat.registerReceiver(this, shutdownReceiver,
                new IntentFilter(PlaybackServiceInterface.ACTION_SHUTDOWN_PLAYBACK_SERVICE),
                ContextCompat.RECEIVER_NOT_EXPORTED);
        registerReceiver(headsetDisconnected, new IntentFilter(Intent.ACTION_HEADSET_PLUG));
        registerReceiver(bluetoothStateUpdated, new IntentFilter(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED));
        registerReceiver(audioBecomingNoisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        registerVolumeObserver();
        EventBus.getDefault().register(this);
        taskManager = new PlaybackServiceTaskManager(this, taskManagerCallback);

        // Skip-cue sound: short bell-chord that plays when a trim segment is auto-skipped.
        AudioAttributes skipCueAttrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        skipCueSoundPool = new SoundPool.Builder()
                .setMaxStreams(2)
                .setAudioAttributes(skipCueAttrs)
                .build();
        skipCueSoundPool.setOnLoadCompleteListener((pool, sampleId, status) -> {
            if (status == 0 && sampleId == skipCueSoundId) {
                skipCueLoaded = true;
            }
        });
        skipCueSoundId = skipCueSoundPool.load(this, R.raw.skip_cue, 1);

        recreateMediaSessionIfNeeded();
        // Observe Android Auto connection only after the media player exists, so the
        // synchronous initial emission (which fires when the app is opened in the car
        // while already connected) can auto-start playback instead of no-oping on a
        // null mediaPlayer.
        androidAutoConnectionState.observeForever(androidAutoConnectionObserver);
        castStateListener = new CastStateListener(this) {
            @Override
            public void onSessionStartedOrEnded() {
                recreateMediaPlayer();
            }
        };
        EventBus.getDefault().post(new PlaybackServiceEvent(PlaybackServiceEvent.Action.SERVICE_STARTED));
    }

    void recreateMediaSessionIfNeeded() {
        if (mediaSession != null) {
            // Media session was not destroyed, so we can re-use it.
            if (!mediaSession.isActive()) {
                mediaSession.setActive(true);
            }
            return;
        }
        ComponentName eventReceiver = new ComponentName(getApplicationContext(), MediaButtonReceiver.class);
        Intent mediaButtonIntent = new Intent(Intent.ACTION_MEDIA_BUTTON);
        mediaButtonIntent.setComponent(eventReceiver);
        PendingIntent buttonReceiverIntent = PendingIntent.getBroadcast(this, 0, mediaButtonIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0));

        mediaSession = new MediaSessionCompat(getApplicationContext(), TAG, eventReceiver, buttonReceiverIntent);
        mediaSession.setCallback(sessionCallback);
        recreateMediaPlayer();
        mediaSession.setActive(true);
        setSessionToken(mediaSession.getSessionToken());
    }

    void recreateMediaPlayer() {
        Playable media = null;
        boolean wasPlaying = false;
        if (mediaPlayer != null) {
            media = mediaPlayer.getPlayable();
            wasPlaying = mediaPlayer.getPlayerStatus() == PlayerStatus.PLAYING;
            mediaPlayer.pause(true, false);
            mediaPlayer.shutdown();
        }
        mediaPlayer = CastPsmp.getInstanceIfConnected(this, mediaPlayerCallback);
        if (mediaPlayer == null) {
            mediaPlayer = new LocalPSMP(this, mediaPlayerCallback); // Cast not supported or not connected
        }
        if (media != null) {
            mediaPlayer.playMediaObject(media, !media.localFileAvailable(), wasPlaying, true);
        }
        isCasting = mediaPlayer.isCasting();
        updateMediaSession(mediaPlayer.getPlayerStatus());
    }

    // -------------------------------------------------------------------------
    // Trim Player helpers
    // -------------------------------------------------------------------------

    /**
     * Per-episode Trim Player setup: drop the previous episode's segments and skip-guard state,
     * then fetch this episode's segments and warm its streaming cache.
     *
     * <p>Driven by {@code onMediaChanged}, which {@code playMediaObject} calls exactly once per
     * load. This used to hang off {@code statusChanged}'s {@code case INITIALIZED} — the same
     * once-per-load cadence, but {@code LocalPSMP.playMediaObject} skips
     * {@code setPlayerStatus(INITIALIZED)} whenever Android Auto is connected (upstream commit
     * 51f92e94e, car-mode skip-to-next fix). That made INITIALIZED unreachable in the car, so
     * {@link #trimFetchSegments} — whose only other caller is the re-fetch inside its own
     * analysis poll loop — never ran and no ads were skipped while driving. Proven on
     * 2026-09-01: the same episode played on Auto produced no auto-skip, and off Auto
     * auto-skipped its intro within two seconds.
     *
     * <p>Hanging this off onMediaChanged instead of removing the upstream guard keeps whatever
     * that guard fixes for car skip-to-next intact.
     */
    private void trimOnEpisodeLoaded(Playable playable) {
        trimPollHandler.removeCallbacksAndMessages(null);
        currentSegments = Collections.emptyList();
        // New episode: re-arm auto-skip and drop any pending seek verification from the previous one.
        trimSeekUnreliable = false;
        restoreGuard.disarm();
        trimServerDurationSec = null;
        trimServerMinDurationSec = null;
        trimCopyMismatch = false;
        pendingSkipVerify = null;
        phantomTailHandled = false;
        pastEndLogged = false;
        if (playable instanceof FeedMedia) {
            FeedMedia fm = (FeedMedia) playable;
            trimFetchSegments(fm);
            // Warm the streaming cache for the episode that just started, regardless of
            // whether it sits at the top of the queue. QueuePrefetchManager only covers the
            // top-of-queue items, so an episode played straight from a feed/home/history
            // (not via the queue) would otherwise stream with no cached fallback — a forward
            // seek/skip into an un-fetched region plus a brief network dip then strands
            // playback in a long silent buffer. This closes that hole.
            prefetchPlayingEpisode(fm);
        }
    }

    private void trimFetchSegments(FeedMedia media) {
        trimFetchSegments(media, null);
    }

    /** Fetch segments. When announceUnlockTitle is non-null AND the response
     *  contains at least one segment, posts {@link de.danoeh.antennapod.event.TrimSegmentsUnlockedEvent}
     *  so the UI can tell the user that their analyze just paid off. */
    private void trimFetchSegments(FeedMedia media, String announceUnlockTitle) {
        String episodeUrl = media.getStreamUrl();
        String episodeGuid = media.getItem() != null ? media.getItem().getItemIdentifier() : null;

        // Capture RSS URL and podcast title synchronously now — item.getFeed() may
        // return null inside async callbacks, and we need the title for the
        // TrimAnalyzeQueuedEvent / TrimSegmentsUnlockedEvent payloads.
        String rssUrlSync = null;
        String podcastTitleSync = null;
        if (media.getItem() != null && media.getItem().getFeed() != null) {
            rssUrlSync = media.getItem().getFeed().getDownloadUrl();
            podcastTitleSync = media.getItem().getFeed().getTitle();
        }
        final String capturedRssUrl = rssUrlSync;
        final String capturedGuid = episodeGuid;
        final String capturedPodcastTitle = podcastTitleSync;

        // Stub segments are a debug-only testing aid (offline, no backend). The whole lookup is
        // gated so the shipped stub_segments.json asset can never override real backend segments
        // in release — isTrimStubEnabled() defaults to true, and assets/stub_segments.json is
        // 439 KB of real data for 48 episode URLs that IS packaged into the release APK
        // (verified 2026-09-03). If this gate ever opened, those 48 episodes would silently serve
        // canned segments and return before the backend was ever called.
        //
        // Gated on the app's own debuggable flag rather than this library module's
        // BuildConfig.DEBUG — see isDebuggableBuild().
        java.util.List<de.danoeh.antennapod.playback.service.trim.TrimClient.Segment> stub =
                isDebuggableBuild()
                        ? de.danoeh.antennapod.playback.service.trim.TrimStub.getSegments(this, episodeUrl)
                        : null;
        if (stub != null) {
            currentSegments = stub;
            trimServerDurationSec = null;
            trimServerMinDurationSec = null;
            skippedSegmentIndices.clear();
            Log.d(TAG, "Trim Player: Loaded " + currentSegments.size() + " stub segments");
            android.widget.Toast.makeText(this,
                    "[Stub] " + currentSegments.size() + " segments loaded",
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }

        // Warm path: cached segments for this GUID skip the network round trip entirely.
        java.util.List<de.danoeh.antennapod.playback.service.trim.TrimClient.Segment> cached =
                de.danoeh.antennapod.playback.service.trim.TrimSegmentCache.get(this, episodeGuid);
        // The listener's own marks are authoritative: adopt them as-is (even an
        // empty "nothing to skip here" set) and don't re-query or re-analyze, so
        // the backend can't override a segment the user set for themselves.
        boolean userOwned = de.danoeh.antennapod.playback.service.trim.TrimSegmentCache
                .isUserOwned(this, episodeGuid);
        if (userOwned) {
            currentSegments = cached != null ? cached : Collections.emptyList();
            // The listener's own marks were made on this very file — nothing to check them against.
            trimServerDurationSec = null;
            trimServerMinDurationSec = null;
            trimCopyMismatch = false;
            skippedSegmentIndices.clear();
            debugLastSegments = currentSegments;
            debugLastSegmentsEpisode = episodeUrl;
            Log.d(TAG, "Trim Player: Loaded " + currentSegments.size() + " user-owned segments");
            return;
        }
        // Only take the warm path when the entry remembers the length of the server copy its times
        // were measured on; entries written by older app versions re-fetch once so TrimCopyCheck can
        // still run (see the copy-mismatch check in the position observer).
        Double[] cachedCopy = de.danoeh.antennapod.playback.service.trim.TrimSegmentCache.getCopyInfo(this, episodeGuid);
        if (cached != null && !cached.isEmpty() && cachedCopy != null) {
            currentSegments = cached;
            trimServerDurationSec = cachedCopy[0];
            trimServerMinDurationSec = cachedCopy[1];
            trimCopyMismatch = false;
            skippedSegmentIndices.clear();
            debugLastSegments = currentSegments;
            debugLastSegmentsEpisode = episodeUrl;
            Log.d(TAG, "Trim Player: Loaded " + cached.size() + " cached segments");
            return;
        }

        // Pull credentials at request-time (token refresh between calls is
        // picked up automatically). Only attach the JWT if it isn't already
        // past its exp — server would 401 anyway, and sending stale tokens
        // makes server-side debugging harder.
        String clientIdHeader = de.danoeh.antennapod.storage.preferences.UserPreferences.getOrCreateTrimClientId();
        String proTokenHeader = de.danoeh.antennapod.storage.preferences.UserPreferences.getTrimProToken();
        long proTokenExpiresMs = de.danoeh.antennapod.storage.preferences.UserPreferences.getTrimProTokenExpiresMs();
        if (proTokenHeader != null && proTokenExpiresMs > 0
                && proTokenExpiresMs <= System.currentTimeMillis()) {
            proTokenHeader = null;
        }

        de.danoeh.antennapod.playback.service.trim.TrimClient.getInstance()
                .getSegments(episodeUrl, episodeGuid, clientIdHeader, proTokenHeader)
                .enqueue(new retrofit2.Callback<de.danoeh.antennapod.playback.service.trim.TrimClient.EpisodeSegmentsResponse>() {
                    @Override
                    public void onResponse(
                            retrofit2.Call<de.danoeh.antennapod.playback.service.trim.TrimClient.EpisodeSegmentsResponse> call,
                            retrofit2.Response<de.danoeh.antennapod.playback.service.trim.TrimClient.EpisodeSegmentsResponse> response) {
                        // Update entitlement snapshot regardless of segment count so
                        // the UI sees quota-exceeded / pro-confirmed transitions
                        // immediately (even when segments are empty).
                        if (response.isSuccessful() && response.body() != null) {
                            de.danoeh.antennapod.playback.service.trim.EntitlementStore.get()
                                    .updateFromServer(response.body().entitlement);
                        }
                        if (response.isSuccessful() && response.body() != null
                                && response.body().segments != null
                                && !response.body().segments.isEmpty()) {
                            currentSegments = response.body().segments;
                            trimServerDurationSec = response.body().duration;
                            trimServerMinDurationSec = response.body().min_duration;
                            trimCopyMismatch = false;
                            skippedSegmentIndices.clear();
                            debugLastSegments = currentSegments;
                            debugLastSegmentsEpisode = episodeUrl;
                            de.danoeh.antennapod.playback.service.trim.TrimSegmentCache.put(
                                    getApplicationContext(), capturedGuid, currentSegments,
                                    trimServerDurationSec, trimServerMinDurationSec);
                            Log.d(TAG, "Trim Player: Loaded " + currentSegments.size() + " segments");
                            if (announceUnlockTitle != null) {
                                EventBus.getDefault().post(
                                        new de.danoeh.antennapod.event.TrimSegmentsUnlockedEvent(announceUnlockTitle));
                            }
                            if (isDebuggableBuild()) {
                                new Handler(Looper.getMainLooper()).post(() ->
                                        Toast.makeText(getApplicationContext(),
                                                "[TrimBrain] " + currentSegments.size() + " segments received",
                                                Toast.LENGTH_SHORT).show());
                            }
                        } else if (capturedRssUrl != null && !capturedRssUrl.isEmpty()) {
                            if (trimAnalyzeOnCooldown(capturedGuid, episodeUrl)) {
                                Log.d(TAG, "Trim Player: No segments, analyze cooldown active — not re-triggering");
                            } else {
                                Log.d(TAG, "Trim Player: No segments found, triggering analysis");
                                trimRecordAnalyzeAttempt(capturedGuid, episodeUrl);
                                EventBus.getDefault().post(
                                        new de.danoeh.antennapod.event.TrimAnalyzeQueuedEvent(capturedPodcastTitle));
                                trimTriggerAnalysis(capturedRssUrl, episodeUrl, capturedGuid, capturedPodcastTitle);
                            }
                        } else {
                            Log.w(TAG, "Trim Player: No segments and no RSS URL available, cannot trigger analysis");
                        }
                    }

                    @Override
                    public void onFailure(
                            retrofit2.Call<de.danoeh.antennapod.playback.service.trim.TrimClient.EpisodeSegmentsResponse> call,
                            Throwable t) {
                        Log.e(TAG, "Trim Player: Failed to fetch segments", t);
                        // Server unreachable or returned an error. The empty-segments path also
                        // kicks /analyze in this case; do the same here so a backend outage
                        // doesn't leave new episodes permanently unanalyzed on the client.
                        if (capturedRssUrl != null && !capturedRssUrl.isEmpty()) {
                            if (trimAnalyzeOnCooldown(capturedGuid, episodeUrl)) {
                                Log.d(TAG, "Trim Player: segments fetch failed, analyze cooldown active — not re-triggering");
                            } else {
                                Log.d(TAG, "Trim Player: segments fetch failed, triggering analysis as fallback");
                                trimRecordAnalyzeAttempt(capturedGuid, episodeUrl);
                                EventBus.getDefault().post(
                                        new de.danoeh.antennapod.event.TrimAnalyzeQueuedEvent(capturedPodcastTitle));
                                trimTriggerAnalysis(capturedRssUrl, episodeUrl, capturedGuid, capturedPodcastTitle);
                            }
                        }
                    }
                });
    }

    // An alignment usually lands within a minute, but can wait behind a busy fleet: ep 12528
    // (How To Do Things, 2026-11-04) took 148 s and the old 8 x 20 s budget gave up 6 s before
    // it, so that episode's mid-roll, outro and closing ad all played. A late map still skips
    // everything after it, so keep asking -- every 20 s at first, then every minute (~35 min).
    private static final int COPY_MAP_MAX_POLLS = 40;
    private static final int COPY_MAP_FAST_POLLS = 8;
    private static final long COPY_MAP_POLL_MS = 20_000L;
    private static final long COPY_MAP_SLOW_POLL_MS = 60_000L;

    private static long copyMapPollDelayMs(int attempt) {
        return attempt < COPY_MAP_FAST_POLLS ? COPY_MAP_POLL_MS : COPY_MAP_SLOW_POLL_MS;
    }

    /**
     * Our copy differs from the server's (TrimCopyCheck) -- on a dynamic-ad-insertion host
     * that is a different ad load, e.g. an Israeli listener's +16 s pre-roll (feedback #20).
     * Ask the server to align THIS copy: send its length and the variant URL the stream
     * resolved to (ExoPlayer keeps the final redirect in the stream cache's metadata). Once
     * the server has the map it answers with the segments moved onto our copy, including the
     * ads only our copy has; until then auto-skip stays off and we ask again.
     */
    private void trimRequestCopySegments(de.danoeh.antennapod.model.feed.FeedMedia fm, int playerDurMs, int attempt) {
        if (fm.getStreamUrl() == null || playerDurMs <= 0) {
            return;
        }
        final String streamUrl = fm.getStreamUrl();
        if (fm.localFileAvailable()) {
            // A downloaded file: the link its bytes came from was recorded at download time,
            // and the map was asked for then, while the link still worked (see
            // EpisodeDownloadWorker#trimPremapDownloadedCopy). Send the length recorded with it
            // so the server finds that map. Until 2026-11-29 a downloaded episode just stayed
            // un-skipped: 60% of played episodes differed from the analysed copy.
            de.danoeh.antennapod.storage.preferences.UserPreferences.TrimDownloadedCopy dl =
                    de.danoeh.antennapod.storage.preferences.UserPreferences.getTrimDownloadedCopy(fm.getId());
            if (dl == null) {
                de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                        "copy-map unavailable: download has no recorded copy link ep=" + fm.getEpisodeTitle());
                return;
            }
            copyUrlStream = streamUrl;
            copyUrl = dl.url;
            sendCopySegmentsRequest(fm, dl.durationMs, attempt, dl.url);
            return;
        }
        if (attempt > 0 && streamUrl.equals(copyUrlStream)) {
            sendCopySegmentsRequest(fm, playerDurMs, attempt, copyUrl);
            return;
        }
        android.net.Uri resolved = androidx.media3.datasource.cache.ContentMetadata.getRedirectedUri(
                de.danoeh.antennapod.playback.service.trim.StreamingCache.getInstance(this).getContentMetadata(streamUrl));
        // No redirect in the stream cache's metadata is not "no copy link": ask the host where
        // the stream goes now (resolveFreshCopyUrl), which gives this region's variant too.
        resolveFreshCopyUrl(fm, playerDurMs,
                resolved != null && "https".equals(resolved.getScheme()) ? resolved.toString() : null);
    }

    /** The variant URL sent with this stream's copy-map requests (see resolveFreshCopyUrl). */
    private volatile String copyUrlStream;
    private volatile String copyUrl;

    /**
     * The stream cache keeps the redirect from when the bytes were first fetched, often hours
     * before play (the queue prefetcher), and signed variant links expire: megaphone's after
     * 2 h, after which the server is sent on to the US ad load and aligns the wrong copy (On
     * Purpose ep 5479, 2026-11-11: a link cached 5 h before play, so no map and no skips).
     * Ask the host where the stream goes now -- the same variant for this region -- and fall
     * back to the cached link if that fails. The server checks the copy's length either way.
     */
    private void resolveFreshCopyUrl(de.danoeh.antennapod.model.feed.FeedMedia fm, int playerDurMs, String cachedUrl) {
        final String streamUrl = fm.getStreamUrl();
        okhttp3.Request request;
        try {
            request = new okhttp3.Request.Builder().url(streamUrl).header("Range", "bytes=0-1").build();
        } catch (IllegalArgumentException e) {
            useCopyUrl(fm, playerDurMs, cachedUrl);
            return;
        }
        de.danoeh.antennapod.net.common.AntennapodHttpClient.getHttpClient().newCall(request)
                .enqueue(new okhttp3.Callback() {
                    @Override
                    public void onFailure(okhttp3.Call call, java.io.IOException e) {
                        useCopyUrl(fm, playerDurMs, cachedUrl);
                    }

                    @Override
                    public void onResponse(okhttp3.Call call, okhttp3.Response response) {
                        okhttp3.HttpUrl now = response.request().url();
                        response.close();
                        useCopyUrl(fm, playerDurMs, response.isSuccessful() && now.isHttps() ? now.toString() : cachedUrl);
                    }
                });
    }

    private void useCopyUrl(de.danoeh.antennapod.model.feed.FeedMedia fm, int playerDurMs, String url) {
        if (url == null) {
            de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                    "copy-map unavailable: no resolved https URL ep=" + fm.getEpisodeTitle());
            return;
        }
        trimPollHandler.post(() -> {
            copyUrlStream = fm.getStreamUrl();
            copyUrl = url;
            sendCopySegmentsRequest(fm, playerDurMs, 0, url);
        });
    }

    private void sendCopySegmentsRequest(de.danoeh.antennapod.model.feed.FeedMedia fm, int playerDurMs, int attempt,
                                         String variantUrl) {
        final String streamUrl = fm.getStreamUrl();
        final String guid = fm.getItem() != null ? fm.getItem().getItemIdentifier() : null;
        String clientId = de.danoeh.antennapod.storage.preferences.UserPreferences.getOrCreateTrimClientId();
        String proToken = de.danoeh.antennapod.storage.preferences.UserPreferences.getTrimProToken();
        if (proToken != null && de.danoeh.antennapod.storage.preferences.UserPreferences.getTrimProTokenExpiresMs() <= System.currentTimeMillis()) {
            proToken = null;
        }
        de.danoeh.antennapod.playback.service.trim.TrimClient.getInstance()
                .getSegmentsForCopy(streamUrl, guid, playerDurMs / 1000.0, variantUrl,
                        clientId, proToken)
                .enqueue(new retrofit2.Callback<de.danoeh.antennapod.playback.service.trim.TrimClient.EpisodeSegmentsResponse>() {
                    @Override
                    public void onResponse(retrofit2.Call<de.danoeh.antennapod.playback.service.trim.TrimClient.EpisodeSegmentsResponse> call, retrofit2.Response<de.danoeh.antennapod.playback.service.trim.TrimClient.EpisodeSegmentsResponse> response) {
                        de.danoeh.antennapod.model.playback.Playable now = getPlayable();
                        if (!(now instanceof de.danoeh.antennapod.model.feed.FeedMedia) || !streamUrl.equals(((de.danoeh.antennapod.model.feed.FeedMedia) now).getStreamUrl())) {
                            return; // the listener moved on
                        }
                        de.danoeh.antennapod.playback.service.trim.TrimClient.EpisodeSegmentsResponse body = response.isSuccessful() ? response.body() : null;
                        if (body != null && Boolean.TRUE.equals(body.copy_mapped) && body.segments != null) {
                            currentSegments = body.segments;
                            // A downloaded file IS the mapped copy; its length was measured by the
                            // download (MediaMetadataRetriever), which can differ by a little from
                            // the player's. Judge the next copy check by the player's own length so
                            // a small disagreement can't flip auto-skip off again and re-request.
                            int playerNow = getDuration();
                            trimServerDurationSec = fm.localFileAvailable() && playerNow > 0
                                    ? Double.valueOf(playerNow / 1000.0) : body.duration;
                            trimServerMinDurationSec = null;
                            trimCopyMismatch = false;
                            skippedSegmentIndices.clear();
                            debugLastSegments = currentSegments;
                            de.danoeh.antennapod.playback.service.trim.TrimSegmentCache.put(getApplicationContext(), guid, currentSegments,
                                    body.duration, null);
                            de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(PlaybackService.this, "copy-mapped -> auto-skip on  segments="
                                    + body.segments.size() + " copyDur=" + body.duration
                                    + " ep=" + fm.getEpisodeTitle());
                        } else if (body != null && Boolean.TRUE.equals(body.copy_pending)
                                && attempt + 1 < COPY_MAP_MAX_POLLS) {
                            trimPollHandler.postDelayed(
                                    () -> trimRequestCopySegments(fm, playerDurMs, attempt + 1),
                                    copyMapPollDelayMs(attempt));
                        } else {
                            de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(PlaybackService.this, "copy-map unavailable: http=" + response.code()
                                    + " attempt=" + attempt + " ep=" + fm.getEpisodeTitle());
                        }
                    }

                    @Override
                    public void onFailure(retrofit2.Call<de.danoeh.antennapod.playback.service.trim.TrimClient.EpisodeSegmentsResponse> call, Throwable t) {
                        Log.w(TAG, "Trim Player: copy-map request failed", t);
                        // A dropped connection (a tunnel, a cell handover) is not an answer.
                        de.danoeh.antennapod.model.playback.Playable now = getPlayable();
                        if (attempt + 1 < COPY_MAP_MAX_POLLS && now instanceof de.danoeh.antennapod.model.feed.FeedMedia
                                && streamUrl.equals(((de.danoeh.antennapod.model.feed.FeedMedia) now).getStreamUrl())) {
                            trimPollHandler.postDelayed(
                                    () -> trimRequestCopySegments(fm, playerDurMs, attempt + 1),
                                    copyMapPollDelayMs(attempt));
                        }
                    }
                });
    }

    private void playSkipCue() {
        SoundPool pool = skipCueSoundPool;
        if (pool == null || !skipCueLoaded || skipCueSoundId == 0) {
            return;
        }
        // Suppress re-fire within the seek-completion window. After that, every
        // fresh auto-skip should cue — including when the user rewinds past a
        // previously-skipped segment and the auto-skip re-fires.
        long now = System.currentTimeMillis();
        if (now - lastSkipCueTimeMs < 1500) {
            return;
        }
        lastSkipCueTimeMs = now;
        pool.play(skipCueSoundId, 0.9f, 0.9f, 1, 0, 1.0f);
    }

    private void showSegmentSkipToast(String eventType, int skippedMs) {
        int sec = skippedMs / 1000;
        if (sec <= 0) return;  // sub-second skip (e.g. tail-end of a tick) — no toast worth showing
        int stringRes;
        if ("intro".equals(eventType)) {
            stringRes = R.string.trim_skip_toast_intro;
        } else if ("ad".equals(eventType)) {
            stringRes = R.string.trim_skip_toast_ad;
        } else if ("outro".equals(eventType)) {
            stringRes = R.string.trim_skip_toast_outro;
        } else {
            stringRes = R.string.trim_skip_toast_generic;
        }
        String duration = formatSkipDuration(sec);
        Toast.makeText(getApplicationContext(),
                getString(stringRes, duration), Toast.LENGTH_SHORT).show();
    }

    /** Build the end-of-episode toast: total time saved + per-type breakdown.
     *
     *  Counts each skipped segment by its canonical type (intro / ad / outro)
     *  using the segments snapshot we have from this playback. The breakdown
     *  string only includes types whose count is > 0. If the snapshot is
     *  unexpectedly empty (segments list cleared between skip and post-playback),
     *  we still show the duration via the no-breakdown variant. */
    private String buildEpisodeSkipSummary(
            int totalSkippedSec,
            List<de.danoeh.antennapod.playback.service.trim.TrimClient.Segment> segsAtEnd) {
        String duration = formatSkipDuration(totalSkippedSec);
        int intros = 0, ads = 0, outros = 0;
        if (segsAtEnd != null) {
            for (Integer si : skippedSegmentIndices) {
                if (si == null || si < 0 || si >= segsAtEnd.size()) {
                    continue;
                }
                String t = segsAtEnd.get(si).type;
                if (t == null) {
                    ads++;  // matches the eventType fallback used at skip time
                    continue;
                }
                String tl = t.toLowerCase();
                if ("intro".equals(tl)) intros++;
                else if ("outro".equals(tl)) outros++;
                else {
                    ads++;
                }
            }
        }
        java.util.List<String> parts = new java.util.ArrayList<>(3);
        if (intros > 0) {
            parts.add(getResources().getQuantityString(R.plurals.trim_summary_intros, intros, intros));
        }
        if (ads    > 0) {
            parts.add(getResources().getQuantityString(R.plurals.trim_summary_ads,    ads,    ads));
        }
        if (outros > 0) {
            parts.add(getResources().getQuantityString(R.plurals.trim_summary_outros, outros, outros));
        }
        if (parts.isEmpty()) {
            return getString(R.string.trim_summary_no_breakdown, duration);
        }
        return getString(R.string.trim_summary_with_breakdown, duration, String.join(", ", parts));
    }

    /** Format a skip duration as "Xs" under a minute, "M:SS" under an hour, "H:MM:SS" beyond. */
    private static String formatSkipDuration(int totalSec) {
        if (totalSec < 60) {
            return totalSec + "s";
        }
        java.util.Locale loc = java.util.Locale.getDefault();
        if (totalSec < 3600) {
            int min = totalSec / 60;
            int sec = totalSec % 60;
            return String.format(loc, "%d:%02d", min, sec);
        }
        int hr  = totalSec / 3600;
        int min = (totalSec % 3600) / 60;
        int sec = totalSec % 60;
        return String.format(loc, "%d:%02d:%02d", hr, min, sec);
    }

    // Per-episode cooldown so we don't re-trigger /analyze on every playback start when the
    // backend has nothing for this episode (or has just been asked). Persisted via
    // SharedPreferences so it survives process restarts.
    private static final String TRIM_COOLDOWN_PREFS = "trim_player_cooldown";
    private static final long TRIM_ANALYZE_COOLDOWN_MS = 60L * 60L * 1000L; // 1 hour

    private static String trimCooldownKey(String guid, String episodeUrl) {
        if (guid != null && !guid.isEmpty()) return "g:" + guid;
        if (episodeUrl != null && !episodeUrl.isEmpty()) return "u:" + episodeUrl;
        return null;
    }

    private boolean trimAnalyzeOnCooldown(String guid, String episodeUrl) {
        String key = trimCooldownKey(guid, episodeUrl);
        if (key == null) {
            return false;
        }
        long last = getSharedPreferences(TRIM_COOLDOWN_PREFS, MODE_PRIVATE).getLong(key, 0L);
        return last > 0 && (System.currentTimeMillis() - last) < TRIM_ANALYZE_COOLDOWN_MS;
    }

    private void trimRecordAnalyzeAttempt(String guid, String episodeUrl) {
        String key = trimCooldownKey(guid, episodeUrl);
        if (key == null) {
            return;
        }
        getSharedPreferences(TRIM_COOLDOWN_PREFS, MODE_PRIVATE)
                .edit().putLong(key, System.currentTimeMillis()).apply();
    }

    private void trimTriggerAnalysis(String rssUrl, String episodeUrl, String episodeGuid,
                                     String podcastTitle) {
        de.danoeh.antennapod.playback.service.trim.TrimClient.getInstance()
                .analyze(rssUrl, episodeUrl, episodeGuid)
                .enqueue(new retrofit2.Callback<de.danoeh.antennapod.playback.service.trim.TrimClient.AnalyzeResponse>() {
                    @Override
                    public void onResponse(
                            retrofit2.Call<de.danoeh.antennapod.playback.service.trim.TrimClient.AnalyzeResponse> call,
                            retrofit2.Response<de.danoeh.antennapod.playback.service.trim.TrimClient.AnalyzeResponse> response) {
                        if (response.isSuccessful() && response.body() != null
                                && response.body().job_id != null) {
                            Log.d(TAG, "Trim Player: Analysis started, job=" + response.body().job_id);
                            trimStartPolling(response.body().job_id, episodeUrl, podcastTitle);
                        }
                    }

                    @Override
                    public void onFailure(
                            retrofit2.Call<de.danoeh.antennapod.playback.service.trim.TrimClient.AnalyzeResponse> call,
                            Throwable t) {
                        Log.e(TAG, "Trim Player: Failed to trigger analysis", t);
                    }
                });
    }

    private void trimStartPolling(String jobId, String episodeUrl, String announceUnlockTitle) {
        activePollingJobId = jobId;
        final int[] pollsSoFar = {0};
        Runnable[] pollRunnable = new Runnable[1];
        pollRunnable[0] = new Runnable() {
            @Override
            public void run() {
                if (!jobId.equals(activePollingJobId)) {
                    return;
                }
                de.danoeh.antennapod.playback.service.trim.TrimClient.getInstance()
                        .getJobStatus(jobId)
                        .enqueue(new retrofit2.Callback<de.danoeh.antennapod.playback.service.trim.TrimClient.JobStatusResponse>() {
                            @Override
                            public void onResponse(
                                    retrofit2.Call<de.danoeh.antennapod.playback.service.trim.TrimClient.JobStatusResponse> call,
                                    retrofit2.Response<de.danoeh.antennapod.playback.service.trim.TrimClient.JobStatusResponse> response) {
                                if (!jobId.equals(activePollingJobId)) {
                                    return;
                                }
                                if (!response.isSuccessful() || response.body() == null) {
                                    trimPollHandler.postDelayed(pollRunnable[0], 10000);
                                    return;
                                }
                                String status = response.body().status;
                                Log.d(TAG, "Trim Player: Job " + jobId + " status=" + status);
                                if ("done".equals(status)) {
                                    activePollingJobId = null;
                                    trimPollHandler.post(() -> {
                                        if (getPlayable() instanceof FeedMedia) {
                                            trimFetchSegments((FeedMedia) getPlayable(),
                                                    announceUnlockTitle);
                                        }
                                    });
                                } else if ("error".equals(status)) {
                                    activePollingJobId = null;
                                    Log.e(TAG, "Trim Player: Analysis failed: " + response.body().message);
                                } else {
                                    pollsSoFar[0]++;
                                    trimPollHandler.postDelayed(pollRunnable[0], trimPollDelayMs(pollsSoFar[0]));
                                }
                            }

                            @Override
                            public void onFailure(
                                    retrofit2.Call<de.danoeh.antennapod.playback.service.trim.TrimClient.JobStatusResponse> call,
                                    Throwable t) {
                                if (!jobId.equals(activePollingJobId)) {
                                    return;
                                }
                                Log.e(TAG, "Trim Player: Poll failed, retrying", t);
                                trimPollHandler.postDelayed(pollRunnable[0], 10000);
                            }
                        });
            }
        };
        trimPollHandler.postDelayed(pollRunnable[0], trimPollDelayMs(0));
    }

    private static long trimPollDelayMs(int priorPolls) {
        switch (priorPolls) {
            case 0: return 1000;
            case 1: return 1500;
            case 2: return 3000;
            default: return 5000;
        }
    }

    /**
     * Whether to auto-skip a segment of the given type. Per-feed prefs take precedence;
     * the global UserPreferences value is the fallback when no feed context exists.
     */
    private static boolean trimSkipEnabledForFeed(
            de.danoeh.antennapod.model.feed.FeedMedia fm, String eventType) {
        if (fm != null && fm.getItem() != null && fm.getItem().getFeed() != null
                && fm.getItem().getFeed().getPreferences() != null) {
            de.danoeh.antennapod.model.feed.FeedPreferences fp = fm.getItem().getFeed().getPreferences();
            if (eventType != null) {
                switch (eventType) {
                    case "intro": return fp.isTrimSkipIntros();
                    case "ad":    return fp.isTrimSkipAds();
                    case "outro": return fp.isTrimSkipOutros();
                    default:
                }
            }
        }
        return UserPreferences.isTrimSkipEnabledForType(eventType);
    }

    /**
     * When an auto-skip seek proves unreliable on a streaming episode, request a download.
     * The local file is always seekable, so once it lands, future playback of this episode
     * trims correctly instead of bouncing back to the start. This does not hot-swap the
     * currently-playing stream — the current session keeps playing linearly (auto-skip is
     * already disabled for it) — it makes the trim reliable on replay.
     *
     * <p>No-op when the media is already local or a download is already in flight. Uses the
     * constraint-respecting {@code download()} (not {@code downloadNow()}) so it honours the
     * user's metered/Wi-Fi download settings.
     */
    private void trimRequestDownloadForReliableSkips(
            de.danoeh.antennapod.model.feed.FeedMedia fm) {
        try {
            if (fm == null || fm.getItem() == null || fm.localFileAvailable()) {
                return;
            }
            String url = fm.getDownloadUrl();
            if (url == null || de.danoeh.antennapod.net.download.serviceinterface
                    .DownloadServiceInterface.get().isDownloadingEpisode(url)) {
                return;
            }
            Log.d(TAG, "Trim Player: requesting download so trims are seekable on replay");
            de.danoeh.antennapod.net.download.serviceinterface.DownloadServiceInterface.get()
                    .download(this, fm.getItem());
        } catch (Exception e) {
            Log.w(TAG, "Trim Player: failed to request download for reliable skips", e);
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        Log.d(TAG, "Service is about to be destroyed");

        if (notificationBuilder.getPlayerStatus() == PlayerStatus.PLAYING) {
            notificationBuilder.setPlayerStatus(PlayerStatus.STOPPED);
            NotificationManagerCompat notificationManager = NotificationManagerCompat.from(this);
            if (ContextCompat.checkSelfPermission(getApplicationContext(), Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED) {
                notificationManager.notify(R.id.notification_playing, notificationBuilder.build());
            }
        }
        singleShotDisposables.clear();
        WidgetUpdater.updateWidget(getApplicationContext(), new WidgetUpdater.WidgetState(getPlayable(), getStatus(),
                    getCurrentPosition(), getDuration(), getCurrentPlaybackSpeed()));
        stateManager.stopForeground(!UserPreferences.isPersistNotify());
        isRunning = false;
        currentMediaType = MediaType.UNKNOWN;
        castStateListener.destroy();
        activePollingJobId = null;
        trimPollHandler.removeCallbacksAndMessages(null);

        androidAutoConnectionState.removeObserver(androidAutoConnectionObserver);
        cancelPositionObserver();
        if (mediaSession != null) {
            mediaSession.release();
            mediaSession = null;
        }
        unregisterReceiver(headsetDisconnected);
        unregisterReceiver(shutdownReceiver);
        unregisterReceiver(bluetoothStateUpdated);
        unregisterReceiver(audioBecomingNoisy);
        unregisterVolumeObserver();
        mediaPlayer.shutdown();
        taskManager.shutdown();
        disableSleepTimer();
        EventBus.getDefault().unregister(this);
        if (skipCueSoundPool != null) {
            skipCueSoundPool.release();
            skipCueSoundPool = null;
            skipCueLoaded = false;
        }
    }

    @Override
    public BrowserRoot onGetRoot(@NonNull String clientPackageName, int clientUid, Bundle rootHints) {
        Log.d(TAG, "OnGetRoot: clientPackageName=" + clientPackageName +
                "; clientUid=" + clientUid + " ; rootHints=" + rootHints);

        if (!isKnownCaller(clientPackageName, clientUid)) {
            // Return a non-browsable root so unknown clients can still control playback
            // via MediaSession but cannot enumerate the library.
            return new BrowserRoot(AUTO_ROOT_ID, null);
        }

        if (rootHints != null && rootHints.getBoolean(BrowserRoot.EXTRA_RECENT)) {
            Bundle extras = new Bundle();
            extras.putBoolean(BrowserRoot.EXTRA_RECENT, true);
            return new BrowserRoot(AUTO_RECENT_ID, extras);
        }

        Bundle extras = new Bundle();
        extras.putInt(MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                MediaConstants.DESCRIPTION_EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM);
        extras.putInt(MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                MediaConstants.DESCRIPTION_EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM);
        return new BrowserRoot(AUTO_ROOT_ID, extras);
    }

    private boolean isKnownCaller(String packageName, int uid) {
        if (packageName.equals(getPackageName())) {
            return true;
        }
        if (uid < 1000) return true; // system process
        // Android Auto / AAOS
        if (packageName.equals("com.google.android.projection.gearhead")) return true;
        if (packageName.equals("com.android.car.media")) return true;
        if (packageName.startsWith("com.google.android.")) return true;
        return false;
    }

    private void loadQueueForMediaSession() {
        Disposable d = Single.<List<MediaSessionCompat.QueueItem>>create(emitter -> {
            List<MediaSessionCompat.QueueItem> queueItems = new ArrayList<>();
            for (FeedItem feedItem : DBReader.getQueue()) {
                if (feedItem.getMedia() != null) {
                    MediaDescriptionCompat mediaDescription = feedItem.getMedia().getMediaItem().getDescription();
                    queueItems.add(new MediaSessionCompat.QueueItem(mediaDescription, feedItem.getId()));
                }
            }
            emitter.onSuccess(queueItems);
        })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(queueItems -> mediaSession.setQueue(queueItems), Throwable::printStackTrace);
        singleShotDisposables.add(d);
    }

    private MediaBrowserCompat.MediaItem createBrowsableMediaItem(
            String mediaId, @StringRes int title, @DrawableRes int icon, int numEpisodes, boolean grid) {
        Uri uri = new Uri.Builder()
                .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
                .authority(getResources().getResourcePackageName(icon))
                .appendPath(getResources().getResourceTypeName(icon))
                .appendPath(getResources().getResourceEntryName(icon))
                .build();

        Bundle extras = new Bundle();
        if (grid) {
            extras.putInt(
                    MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                    MediaConstants.DESCRIPTION_EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM);
            extras.putInt(
                    MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                    MediaConstants.DESCRIPTION_EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM);
        }
        MediaDescriptionCompat description = new MediaDescriptionCompat.Builder()
                .setIconUri(uri)
                .setMediaId(mediaId)
                .setTitle(getResources().getString(title))
                .setSubtitle(getResources().getQuantityString(R.plurals.num_episodes, numEpisodes, numEpisodes))
                .setExtras(extras)
                .build();
        return new MediaBrowserCompat.MediaItem(description, MediaBrowserCompat.MediaItem.FLAG_BROWSABLE);
    }

    private MediaBrowserCompat.MediaItem createBrowsableMediaItemForFeed(Feed feed) {
        MediaDescriptionCompat.Builder builder = new MediaDescriptionCompat.Builder()
                .setMediaId(AUTO_FEED_ID_PREFIX + feed.getId())
                .setTitle(feed.getTitle())
                .setDescription(feed.getDescription());
        if (feed.getImageUrl() != null) {
            builder.setIconUri(Uri.parse(feed.getImageUrl()));
        }
        if (feed.getLink() != null) {
            builder.setMediaUri(Uri.parse(feed.getLink()));
        }
        MediaDescriptionCompat description = builder.build();
        return new MediaBrowserCompat.MediaItem(description,
                MediaBrowserCompat.MediaItem.FLAG_BROWSABLE);
    }

    @Override
    public void onLoadChildren(@NonNull String parentId,
                               @NonNull Result<List<MediaBrowserCompat.MediaItem>> result) {
        Log.d(TAG, "OnLoadChildren: parentMediaId=" + parentId);
        result.detach();

        Disposable d = Completable.create(emitter -> {
            result.sendResult(loadChildrenSynchronous(parentId));
            emitter.onComplete();
        })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                    () -> {
                    }, e -> {
                        e.printStackTrace();
                        result.sendResult(null);
                    });
        singleShotDisposables.add(d);
    }

    /**
     * Maps an in-app navigation-drawer section tag (see {@code R.array.nav_drawer_section_tags})
     * to the equivalent Android Auto root section. Drawer sections without an Auto counterpart
     * (Home, Inbox, history, add-podcast, etc.) return null and are skipped.
     */
    @Nullable
    private MediaBrowserCompat.MediaItem createRootSectionForDrawerTag(String tag) {
        switch (tag) {
            case "QueueFragment":
                return createBrowsableMediaItem(AUTO_QUEUE_ID,
                        R.string.queue_label, R.drawable.ic_playlist_play_black,
                        DBReader.getTotalEpisodeCount(new FeedItemFilter(FeedItemFilter.QUEUED)), false);
            case "DownloadsFragment":
                return createBrowsableMediaItem(AUTO_DOWNLOADS_ID,
                        R.string.downloads_label, R.drawable.ic_download_black,
                        DBReader.getTotalEpisodeCount(new FeedItemFilter(FeedItemFilter.DOWNLOADED)), false);
            case "EpisodesFragment":
                return createBrowsableMediaItem(AUTO_EPISODES_ID,
                        R.string.episodes_label, R.drawable.ic_feed_black,
                        DBReader.getTotalEpisodeCount(new FeedItemFilter(FeedItemFilter.UNPLAYED)), false);
            case "SubscriptionFragment":
                return createBrowsableMediaItem(AUTO_SUBSCRIPTIONS_ID,
                        R.string.subscriptions_label, R.drawable.ic_subscriptions_black,
                        DBReader.getFeedList().size(), true);
            default:
                return null;
        }
    }

    private List<MediaBrowserCompat.MediaItem> loadChildrenSynchronous(@NonNull String parentId) {
        List<MediaBrowserCompat.MediaItem> mediaItems = new ArrayList<>();

        if (AUTO_ROOT_ID.equals(parentId)) {
            FeedMedia current = DBReader.getFeedMedia(PlaybackPreferences.getCurrentlyPlayingFeedMediaId());
            if (current != null) {
                mediaItems.add(createBrowsableMediaItem(AUTO_RECENT_ID,
                        R.string.current_playing_episode, R.drawable.ic_folder_black, 1, false));
            }
            // Mirror the user's in-app navigation drawer configuration: the Auto menu uses the
            // same section order and omits sections the user has hidden in the drawer.
            for (String tag : UserPreferences.getVisibleDrawerItemOrder()) {
                MediaBrowserCompat.MediaItem item = createRootSectionForDrawerTag(tag);
                if (item != null) {
                    mediaItems.add(item);
                }
            }
            return mediaItems;
        }

        if (AUTO_SUBSCRIPTIONS_ID.equals(parentId)) {
            for (Feed feed : DBReader.getFeedList()) {
                if (feed.getState() == Feed.STATE_SUBSCRIBED) {
                    mediaItems.add(createBrowsableMediaItemForFeed(feed));
                }
            }
            return mediaItems;
        }

        List<FeedItem> feedItems;
        if (AUTO_QUEUE_ID.equals(parentId)) {
            feedItems = DBReader.getQueue();
        } else if (AUTO_DOWNLOADS_ID.equals(parentId)) {
            feedItems = DBReader.getEpisodes(0, MAX_ANDROID_AUTO_EPISODES_PER_FEED,
                    new FeedItemFilter(FeedItemFilter.DOWNLOADED), UserPreferences.getDownloadsSortedOrder());
        } else if (AUTO_EPISODES_ID.equals(parentId)) {
            feedItems = DBReader.getEpisodes(0, MAX_ANDROID_AUTO_EPISODES_PER_FEED,
                    new FeedItemFilter(UserPreferences.getPrefFilterAllEpisodes()),
                    UserPreferences.getAllEpisodesSortOrder());
        } else if (parentId.startsWith(AUTO_FEED_ID_PREFIX)) {
            long feedId = Long.parseLong(parentId.substring(AUTO_FEED_ID_PREFIX.length()));
            feedItems = DBReader.getFeed(feedId, true, 0, MAX_ANDROID_AUTO_EPISODES_PER_FEED).getItems();
        } else if (AUTO_RECENT_ID.equals(parentId)) {
            FeedMedia current = DBReader.getFeedMedia(PlaybackPreferences.getCurrentlyPlayingFeedMediaId());
            if (current != null) {
                feedItems = Collections.singletonList(current.getItem());
            } else {
                return mediaItems; // empty list, not null — null signals an error to the car
            }
        } else {
            Log.e(TAG, "Unknown Auto parentId: " + parentId);
            return mediaItems;
        }

        int count = 0;
        for (FeedItem feedItem : feedItems) {
            if (feedItem.getMedia() != null && feedItem.getMedia().getMediaItem() != null) {
                mediaItems.add(feedItem.getMedia().getMediaItem());
                if (++count >= MAX_ANDROID_AUTO_EPISODES_PER_FEED) {
                    break;
                }
            }
        }
        return mediaItems;
    }

    @Override
    public IBinder onBind(Intent intent) {
        Log.d(TAG, "Received onBind event");
        if (intent.getAction() != null && TextUtils.equals(intent.getAction(), MediaBrowserServiceCompat.SERVICE_INTERFACE)) {
            return super.onBind(intent);
        } else {
            return mBinder;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        super.onStartCommand(intent, flags, startId);
        Log.d(TAG, "OnStartCommand called");

        stateManager.startForeground(R.id.notification_playing, notificationBuilder.build());
        NotificationManagerCompat notificationManager = NotificationManagerCompat.from(this);
        notificationManager.cancel(R.id.notification_streaming_confirmation);

        if ((flags & Service.START_FLAG_REDELIVERY) != 0 || intent == null) {
            Log.d(TAG, "onStartCommand is a redelivered intent, calling stopForeground now.");
            stateManager.stopForeground(true);
            return Service.START_NOT_STICKY;
        }

        final int keycode = intent.getIntExtra(MediaButtonReceiver.EXTRA_KEYCODE, -1);
        final String customAction = intent.getStringExtra(MediaButtonReceiver.EXTRA_CUSTOM_ACTION);
        final boolean hardwareButton = intent.getBooleanExtra(MediaButtonReceiver.EXTRA_HARDWAREBUTTON, false);
        Playable playable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? intent.getParcelableExtra(PlaybackServiceInterface.EXTRA_PLAYABLE, Playable.class)
                : intent.getParcelableExtra(PlaybackServiceInterface.EXTRA_PLAYABLE);
        if (keycode == -1 && playable == null && customAction == null) {
            Log.e(TAG, "PlaybackService was started with no arguments");
            stateManager.stopService();
            return Service.START_NOT_STICKY;
        }

        if (keycode != -1) {
            boolean notificationButton;
            if (hardwareButton) {
                Log.d(TAG, "Received hardware button event");
                notificationButton = false;
            } else {
                Log.d(TAG, "Received media button event");
                notificationButton = true;
            }
            boolean handled = handleKeycode(keycode, notificationButton);
            if (!handled && !stateManager.hasReceivedValidStartCommand()) {
                stateManager.stopService();
                return Service.START_NOT_STICKY;
            }
        } else if (playable != null) {
            stateManager.validStartCommandWasReceived();
            boolean allowStreamThisTime = intent.getBooleanExtra(
                    PlaybackServiceInterface.EXTRA_ALLOW_STREAM_THIS_TIME, false);
            boolean allowStreamAlways = intent.getBooleanExtra(
                    PlaybackServiceInterface.EXTRA_ALLOW_STREAM_ALWAYS, false);
            sendNotificationBroadcast(PlaybackServiceInterface.NOTIFICATION_TYPE_RELOAD, 0);
            if (allowStreamAlways) {
                UserPreferences.setAllowMobileStreaming(true);
            }
            Disposable d = Observable.fromCallable(
                    () -> {
                        if (playable instanceof FeedMedia) {
                            return DBReader.getFeedMedia(((FeedMedia) playable).getId());
                        } else {
                            return playable;
                        }
                    })
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(
                            loadedPlayable -> startPlaying(loadedPlayable, allowStreamThisTime),
                            error -> {
                                Log.d(TAG, "Playable was not found. Stopping service.");
                                error.printStackTrace();
                                stateManager.stopService();
                            });
            singleShotDisposables.add(d);
        } else if (mediaSession != null) {
            mediaSession.getController().getTransportControls().sendCustomAction(customAction, null);
        }

        return Service.START_NOT_STICKY;
    }

    private void skipIntro(Playable playable) {
        if (! (playable instanceof FeedMedia)) {
            return;
        }

        FeedMedia feedMedia = (FeedMedia) playable;
        if (feedMedia.getItem() == null || feedMedia.getItem().getFeed() == null) {
            return;
        }
        FeedPreferences preferences = feedMedia.getItem().getFeed().getPreferences();
        int skipIntro = preferences.getFeedSkipIntro();

        Context context = getApplicationContext();
        if (skipIntro > 0 && playable.getPosition() < skipIntro * 1000) {
            int duration = getDuration();
            if (skipIntro * 1000 < duration || duration <= 0) {
                Log.d(TAG, "skipIntro " + playable.getEpisodeTitle());
                int skippedMs = skipIntro * 1000 - playable.getPosition();
                de.danoeh.antennapod.storage.database.DBWriter.recordSkipEvent(
                        feedMedia.getItem().getId(), "intro", skippedMs);
                // Diagnostic trail: skipIntro runs on every reload/resume that arrives with an
                // unknown position (onPlaybackStart INVALID_TIME). Logging the actual seek lets a
                // bug report show whether a mid-episode reload re-ran the manual skip-intro from a
                // dropped (~0) position — the "intro skipped and returned to the beginning" symptom.
                de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(context,
                        "skip-intro-preset fromPos=" + playable.getPosition()
                                + "ms->" + (skipIntro * 1000) + "ms ep=" + playable.getEpisodeTitle());
                mediaPlayer.seekTo(skipIntro * 1000);
                String skipIntroMesg = context.getString(R.string.pref_feed_skip_intro_toast,
                        skipIntro);
                Toast toast = Toast.makeText(context, skipIntroMesg,
                        Toast.LENGTH_LONG);
                toast.show();
            }
        }
    }

    @SuppressLint("LaunchActivityFromNotification")
    private void displayStreamingNotAllowedNotification(Intent originalIntent) {
        if (EventBus.getDefault().hasSubscriberForEvent(MessageEvent.class)) {
            EventBus.getDefault().post(new MessageEvent(
                    getString(R.string.confirm_mobile_streaming_notification_message)));
            return;
        }

        Intent intentAllowThisTime = new Intent(originalIntent);
        intentAllowThisTime.setAction(PlaybackServiceInterface.EXTRA_ALLOW_STREAM_THIS_TIME);
        intentAllowThisTime.putExtra(PlaybackServiceInterface.EXTRA_ALLOW_STREAM_THIS_TIME, true);
        PendingIntent pendingIntentAllowThisTime;
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            pendingIntentAllowThisTime = PendingIntent.getForegroundService(this,
                    R.id.pending_intent_allow_stream_this_time, intentAllowThisTime,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        } else {
            pendingIntentAllowThisTime = PendingIntent.getService(this,
                    R.id.pending_intent_allow_stream_this_time, intentAllowThisTime, PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        }

        Intent intentAlwaysAllow = new Intent(intentAllowThisTime);
        intentAlwaysAllow.setAction(PlaybackServiceInterface.EXTRA_ALLOW_STREAM_ALWAYS);
        intentAlwaysAllow.putExtra(PlaybackServiceInterface.EXTRA_ALLOW_STREAM_ALWAYS, true);
        PendingIntent pendingIntentAlwaysAllow;
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            pendingIntentAlwaysAllow = PendingIntent.getForegroundService(this,
                    R.id.pending_intent_allow_stream_always, intentAlwaysAllow,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        } else {
            pendingIntentAlwaysAllow = PendingIntent.getService(this,
                    R.id.pending_intent_allow_stream_always, intentAlwaysAllow, PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        }

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this,
                NotificationUtils.CHANNEL_ID_USER_ACTION)
                .setSmallIcon(R.drawable.ic_notification_stream)
                .setContentTitle(getString(R.string.confirm_mobile_streaming_notification_title))
                .setContentText(getString(R.string.confirm_mobile_streaming_notification_message))
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText(getString(R.string.confirm_mobile_streaming_notification_message)))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(pendingIntentAllowThisTime)
                .addAction(R.drawable.ic_notification_stream,
                        getString(R.string.confirm_mobile_streaming_button_once),
                        pendingIntentAllowThisTime)
                .addAction(R.drawable.ic_notification_stream,
                        getString(R.string.confirm_mobile_streaming_button_always),
                        pendingIntentAlwaysAllow)
                .setAutoCancel(true);
        NotificationManagerCompat notificationManager = NotificationManagerCompat.from(this);
        if (ContextCompat.checkSelfPermission(getApplicationContext(), Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) {
            notificationManager.notify(R.id.notification_streaming_confirmation, builder.build());
        } else {
            Toast.makeText(getApplicationContext(),
                    R.string.confirm_mobile_streaming_notification_message, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Handles media button events
     * return: keycode was handled
     */
    private boolean handleKeycode(int keycode, boolean notificationButton) {
        Log.d(TAG, "Handling keycode: " + keycode);
        final PlaybackServiceMediaPlayer.PSMPInfo info = mediaPlayer.getPSMPInfo();
        final PlayerStatus status = info.getPlayerStatus();
        switch (keycode) {
            case KeyEvent.KEYCODE_HEADSETHOOK:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (status == PlayerStatus.PLAYING) {
                    mediaPlayer.pause(!UserPreferences.isPersistNotify(), false);
                } else if (status == PlayerStatus.PAUSED || status == PlayerStatus.PREPARED) {
                    mediaPlayer.resume();
                } else if (status == PlayerStatus.PREPARING) {
                    mediaPlayer.setStartWhenPrepared(!mediaPlayer.isStartWhenPrepared());
                } else if (status == PlayerStatus.INITIALIZED) {
                    mediaPlayer.setStartWhenPrepared(true);
                    mediaPlayer.prepare();
                } else if (mediaPlayer.getPlayable() == null) {
                    startPlayingFromPreferences();
                } else {
                    return false;
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                if (status == PlayerStatus.PAUSED || status == PlayerStatus.PREPARED) {
                    mediaPlayer.resume();
                } else if (status == PlayerStatus.INITIALIZED) {
                    mediaPlayer.setStartWhenPrepared(true);
                    mediaPlayer.prepare();
                } else if (mediaPlayer.getPlayable() == null) {
                    startPlayingFromPreferences();
                } else {
                    return false;
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (status == PlayerStatus.PLAYING) {
                    mediaPlayer.pause(!UserPreferences.isPersistNotify(), false);
                    return true;
                }
                return false;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                if (!notificationButton) {
                    // Handle remapped button as notification button which is not remapped again.
                    return handleKeycode(UserPreferences.getHardwareForwardButton(), true);
                } else if (getStatus() == PlayerStatus.PLAYING || getStatus() == PlayerStatus.PAUSED) {
                    skipByUser();
                    return true;
                } else if (mediaPlayer.getPlayable() == null) {
                    // Cold service: playback was paused long enough for the OS to reclaim the
                    // service (see stopForeground on pause), so there is no in-memory player to
                    // skip. Load the last-playing episode from preferences and advance to the next
                    // queued episode — mirrors the MEDIA_PLAY cold-start (startPlayingFromPreferences).
                    skipToNextFromPreferences();
                    return true;
                }
                return false;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (getStatus() == PlayerStatus.PLAYING || getStatus() == PlayerStatus.PAUSED) {
                    mediaPlayer.seekDelta(UserPreferences.getFastForwardSecs() * 1000);
                    return true;
                }
                return false;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                if (!notificationButton) {
                    // Handle remapped button as notification button which is not remapped again.
                    return handleKeycode(UserPreferences.getHardwarePreviousButton(), true);
                } else if (getStatus() == PlayerStatus.PLAYING || getStatus() == PlayerStatus.PAUSED) {
                    mediaPlayer.seekTo(0);
                    return true;
                }
                return false;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (getStatus() == PlayerStatus.PLAYING || getStatus() == PlayerStatus.PAUSED) {
                    mediaPlayer.seekDelta(-UserPreferences.getRewindSecs() * 1000);
                    return true;
                }
                return false;
            case KeyEvent.KEYCODE_MEDIA_STOP:
                if (status == PlayerStatus.PLAYING) {
                    mediaPlayer.pause(true, true);
                }

                stateManager.stopForeground(true); // gets rid of persistent notification
                return true;
            default:
                Log.d(TAG, "Unhandled key code: " + keycode);
                // only notify the user about an unknown key event if it is actually doing something
                if (info.getPlayable() != null && info.getPlayerStatus() == PlayerStatus.PLAYING) {
                    String message = String.format(getResources().getString(R.string.unknown_media_key), keycode);
                    Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
                }
        }
        return false;
    }

    private void startPlayingFromPreferences() {
        Disposable d = Observable.fromCallable(() -> DBReader.getFeedMedia(PlaybackPreferences.getCurrentlyPlayingFeedMediaId()))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        playable -> startPlaying(playable, false),
                        error -> {
                            Log.d(TAG, "Playable was not loaded from preferences. Stopping service.");
                            error.printStackTrace();
                            stateManager.stopService();
                        });
        singleShotDisposables.add(d);
    }

    /**
     * Skips to the next queued episode when there is no live in-memory player — i.e. a "next"
     * media button arrived at a cold service because playback was paused and the service was
     * reclaimed. Loads the last-playing episode from preferences, resolves the next in queue via
     * the same {@link #getNextInQueue(Playable)} logic the auto-advance path uses, starts it, and
     * runs the same post-playback on the skipped episode as a warm skip (so "keep episode when
     * skipping" is honoured identically whether playback was playing or paused). If there is no
     * next episode (end of queue, or follow-queue disabled), the service is stopped, matching what
     * a warm skip does in those cases.
     */
    private void skipToNextFromPreferences() {
        userSkipRequested = true;
        // getNextInQueue() reads the database and may update the notification/session, so run the
        // DB work off the main thread (same as the auto-advance path in LocalPSMP.endPlayback).
        Disposable d = io.reactivex.rxjava3.core.Single.fromCallable(() -> {
            FeedMedia current = DBReader.getFeedMedia(
                    PlaybackPreferences.getCurrentlyPlayingFeedMediaId());
            if (current == null) {
                throw new IllegalStateException("No currently-playing media in preferences");
            }
            return new androidx.core.util.Pair<Playable, Playable>(current, getNextInQueue(current));
        })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        pair -> {
                            Playable next = pair.second;
                            if (next != null) {
                                startPlaying(next, false);
                            }
                            // Same post-playback the warm skip runs on the skipped episode: honours
                            // "keep episode when skipping" (mark played + dequeue, or keep as-is).
                            onPostPlayback(pair.first, false, true, next != null);
                            if (next == null) {
                                Log.d(TAG, "No next episode to skip to from cold start. Stopping service.");
                                stateManager.stopService();
                            }
                        },
                        error -> {
                            Log.d(TAG, "Could not skip to next from preferences. Stopping service.");
                            error.printStackTrace();
                            stateManager.stopService();
                        });
        singleShotDisposables.add(d);
    }

    private void startPlaying(Playable playable, boolean allowStreamThisTime) {
        boolean localFeed = URLUtil.isContentUrl(playable.getStreamUrl());
        boolean stream = !playable.localFileAvailable() || localFeed;
        if (stream && !localFeed && !NetworkUtils.isStreamingAllowed() && !allowStreamThisTime) {
            displayStreamingNotAllowedNotification(
                    new PlaybackServiceStarter(this, playable)
                            .getIntent());
            PlaybackPreferences.writeNoMediaPlaying();
            stateManager.stopService();
            return;
        }

        if (!playable.getIdentifier().equals(PlaybackPreferences.getCurrentlyPlayingFeedMediaId())) {
            PlaybackPreferences.clearCurrentlyPlayingTemporaryPlaybackSettings();
        }

        mediaPlayer.playMediaObject(playable, stream, true, true);
        stateManager.validStartCommandWasReceived();
        stateManager.startForeground(R.id.notification_playing, notificationBuilder.build());
        recreateMediaSessionIfNeeded();
        updateNotificationAndMediaSession(playable);
        addPlayableToQueue(playable);

        // Trim Player: segments are fetched when status transitions to PLAYING
        activePollingJobId = null;
    }

    /**
     * Warm the shared streaming cache for the episode currently starting playback. Mirrors
     * {@code QueuePrefetchManager}'s gating — full-cache the whole episode on Wi-Fi (or on mobile
     * when the user has allowed episode downloads over mobile), otherwise just keep the opening
     * warm so we never silently burn metered data. Unlike the queue prefetcher this fires for the
     * actually-playing episode even when it isn't in the queue, so a stream played straight from a
     * feed/home/history still gets cached protection against a mid-episode network drop.
     *
     * <p>No-op for already-downloaded media (it's fully on disk) and non-HTTP sources. The prefetch
     * itself is best-effort, idempotent (already-cached spans are skipped), and runs on
     * {@link EpisodePrefetcher}'s own low-priority single-thread executor, so calling it on every
     * new media — including a duplicate of what the queue prefetcher may already be doing — is cheap.
     */
    private void prefetchPlayingEpisode(FeedMedia media) {
        if (media == null || media.isDownloaded()) {
            return;
        }
        String url = media.getStreamUrl();
        if (url == null || !url.startsWith("http")) {
            return;
        }
        String user = null;
        String password = null;
        if (media.getItem() != null && media.getItem().getFeed() != null) {
            FeedPreferences prefs = media.getItem().getFeed().getPreferences();
            if (prefs != null) {
                user = prefs.getUsername();
                password = prefs.getPassword();
            }
        }
        if (NetworkUtils.isEpisodeDownloadAllowed()) {
            EpisodePrefetcher.prefetchFull(this, url, user, password);
        } else {
            EpisodePrefetcher.prefetchPrefix(this, url, user, password);
        }
    }

    /**
     * Called by a mediaplayer Activity as soon as it has prepared its
     * mediaplayer.
     */
    public void setVideoSurface(SurfaceHolder sh) {
        Log.d(TAG, "Setting display");
        mediaPlayer.setVideoSurface(sh);
    }

    public void notifyVideoSurfaceAbandoned() {
        mediaPlayer.pause(true, false);
        mediaPlayer.resetVideoSurface();
        updateNotificationAndMediaSession(getPlayable());
        stateManager.stopForeground(!UserPreferences.isPersistNotify());
    }

    private final PlaybackServiceTaskManager.PSTMCallback taskManagerCallback = new PlaybackServiceTaskManager.PSTMCallback() {
        @Override
        public void positionSaverTick() {
            saveCurrentPosition(true, null, Playable.INVALID_TIME);
        }

        @Override
        public WidgetUpdater.WidgetState requestWidgetState() {
            return new WidgetUpdater.WidgetState(getPlayable(), getStatus(),
                    getCurrentPosition(), getDuration(), getCurrentPlaybackSpeed());
        }

        @Override
        public void onChapterLoaded(Playable media) {
            sendNotificationBroadcast(PlaybackServiceInterface.NOTIFICATION_TYPE_RELOAD, 0);
            updateMediaSession(mediaPlayer.getPlayerStatus());
        }
    };

    private final PlaybackServiceMediaPlayer.PSMPCallback mediaPlayerCallback = new PlaybackServiceMediaPlayer.PSMPCallback() {
        @Override
        public void statusChanged(PlaybackServiceMediaPlayer.PSMPInfo newInfo) {
            if (mediaPlayer != null) {
                currentMediaType = mediaPlayer.getCurrentMediaType();
            } else {
                currentMediaType = MediaType.UNKNOWN;
            }

            updateMediaSession(newInfo.getPlayerStatus());
            switch (newInfo.getPlayerStatus()) {
                case INITIALIZED:
                    if (mediaPlayer.getPSMPInfo().getPlayable() != null) {
                        PlaybackPreferences.writeMediaPlaying(mediaPlayer.getPSMPInfo().getPlayable());
                    }
                    updateNotificationAndMediaSession(newInfo.getPlayable());
                    // Trim Player per-episode setup used to live here. It does NOT any more:
                    // LocalPSMP.playMediaObject skips setPlayerStatus(INITIALIZED) whenever
                    // Android Auto is connected, so this case never runs in the car and the
                    // segment fetch never happened there. See trimOnEpisodeLoaded().
                    break;
                case PREPARED:
                    if (mediaPlayer.getPSMPInfo().getPlayable() != null) {
                        PlaybackPreferences.writeMediaPlaying(mediaPlayer.getPSMPInfo().getPlayable());
                    }
                    taskManager.startChapterLoader(newInfo.getPlayable());
                    break;
                case PAUSED:
                    updateNotificationAndMediaSession(newInfo.getPlayable());
                    PlaybackPreferences.setCurrentPlayerStatus(PlaybackPreferences.PLAYER_STATUS_PAUSED);
                    // A focus-loss pause (nav prompt, notification, call) resumes on its own
                    // from the background when focus returns. Leaving the foreground here made
                    // that resume's startForeground() throw ForegroundServiceStartNotAllowed.
                    if (!isCasting && !mediaPlayer.isPausedForAudioFocusLoss()) {
                        stateManager.stopForeground(!UserPreferences.isPersistNotify());
                    }
                    cancelPositionObserver();
                    break;
                case STOPPED:
                    //writePlaybackPreferencesNoMediaPlaying();
                    //stopService();
                    break;
                case PLAYING:
                    mutePause = false; // user-initiated resume overrides any pending mute-pause
                    PlaybackPreferences.setCurrentPlayerStatus(PlaybackPreferences.PLAYER_STATUS_PLAYING);
                    // Arm BEFORE the first save of this run: when playback starts far behind the
                    // position the episode remembers, the resume-time restore seek did not land (a
                    // stream whose host ignores Range restarts at the top), and this very save is
                    // what used to overwrite the real position with that playhead.
                    Playable playingPlayable = newInfo.getPlayable();
                    if (playingPlayable != null && restoreGuard.armIfBehind(
                            playingPlayable.getPosition(), getCurrentPosition(),
                            System.currentTimeMillis())) {
                        restoreGuardVetoLogged = false;
                        de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(PlaybackService.this,
                                "restore-guard armed target=" + restoreGuard.targetMs()
                                        + "ms playerPos=" + getCurrentPosition()
                                        + "ms ep=" + playingPlayable.getEpisodeTitle());
                    }
                    saveCurrentPosition(true, null, Playable.INVALID_TIME);
                    recreateMediaSessionIfNeeded();
                    updateNotificationAndMediaSession(newInfo.getPlayable());
                    setupPositionObserver();
                    stateManager.validStartCommandWasReceived();
                    stateManager.startForeground(R.id.notification_playing, notificationBuilder.build());
                    // set sleep timer if auto-enabled
                    boolean autoEnableByTime = true;
                    int fromSetting = SleepTimerPreferences.autoEnableFrom();
                    int toSetting = SleepTimerPreferences.autoEnableTo();
                    if (fromSetting != toSetting) {
                        Calendar now = new GregorianCalendar();
                        now.setTimeInMillis(System.currentTimeMillis());
                        int currentHour = now.get(Calendar.HOUR_OF_DAY);
                        autoEnableByTime = SleepTimerPreferences.isInTimeRange(fromSetting, toSetting, currentHour);
                    }
                    if (androidAutoConnected) {
                        Log.i(TAG, "Android Auto is connected, sleep timer will not be auto-enabled");
                        autoEnableByTime = false;
                    }

                    if (newInfo.getOldPlayerStatus() != null && newInfo.getOldPlayerStatus() != PlayerStatus.SEEKING
                            && SleepTimerPreferences.autoEnable() && autoEnableByTime && !sleepTimerActive()) {
                        setSleepTimer(SleepTimerPreferences.timerMillisOrEpisodes());
                        EventBus.getDefault().post(new MessageEvent(getString(R.string.sleep_timer_enabled_label),
                                (ctx) -> disableSleepTimer(), getString(R.string.undo)));
                    }
                    loadQueueForMediaSession();
                    positionJustResetAfterPlayback = null;
                    PlayerStatus oldStatus = newInfo.getOldPlayerStatus();
                    if (oldStatus != PlayerStatus.PAUSED && oldStatus != PlayerStatus.SEEKING
                            && newInfo.getPlayable() instanceof FeedMedia) {
                        FeedMedia analyticsMedia = (FeedMedia) newInfo.getPlayable();
                        String podcastTitle = analyticsMedia.getItem() != null
                                && analyticsMedia.getItem().getFeed() != null
                                ? analyticsMedia.getItem().getFeed().getTitle() : "";
                        long durationMin = analyticsMedia.getDuration() > 0
                                ? analyticsMedia.getDuration() / 60000L : 0;
                        EventBus.getDefault().post(AnalyticsEvent.episodePlayed(
                                analyticsMedia.getEpisodeTitle(), podcastTitle,
                                durationMin, androidAutoConnected));
                        // Apply the feed's configured speed (covers Android Auto and any other
                        // path that starts a new episode without going through onSetPlaybackSpeed)
                        if (analyticsMedia.getItem() != null && analyticsMedia.getItem().getFeed() != null) {
                            float feedSpeed = analyticsMedia.getItem().getFeed().getPreferences().getFeedPlaybackSpeed();
                            if (feedSpeed == SPEED_USE_GLOBAL) {
                                setSpeed(UserPreferences.getPlaybackSpeed());
                            } else {
                                setSpeed(feedSpeed);
                            }
                        }
                    }
                    // If the device was already muted before playback started, the
                    // ContentObserver never fires (no volume change occurred). Check now.
                    new Handler(Looper.getMainLooper()).post(PlaybackService.this::pauseIfMuted);
                    break;
                case ERROR:
                    PlaybackPreferences.writeNoMediaPlaying();
                    stateManager.stopService();
                    break;
                default:
                    break;
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    TileService.requestListeningState(getApplicationContext(),
                            new ComponentName(getApplicationContext(), QuickSettingsTileService.class));
                } catch (IllegalArgumentException e) {
                    Log.d(TAG, "Skipping quick settings tile setup");
                }
            }

            IntentUtils.sendLocalBroadcast(getApplicationContext(), ACTION_PLAYER_STATUS_CHANGED);
            bluetoothNotifyChange(newInfo, AVRCP_ACTION_PLAYER_STATUS_CHANGED);
            bluetoothNotifyChange(newInfo, AVRCP_ACTION_META_CHANGED);
            taskManager.requestWidgetUpdate();
            EventBus.getDefault().post(new PlayerStatusEvent());
        }

        @Override
        public void shouldStop() {
            stateManager.stopForeground(!UserPreferences.isPersistNotify());
        }

        @Override
        public void onMediaChanged(boolean reloadUI) {
            Log.d(TAG, "reloadUI callback reached");
            if (reloadUI) {
                sendNotificationBroadcast(PlaybackServiceInterface.NOTIFICATION_TYPE_RELOAD, 0);
            }
            updateNotificationAndMediaSession(getPlayable());
            trimOnEpisodeLoaded(getPlayable());
        }

        @Override
        public void onPostPlayback(@NonNull Playable media, boolean ended, boolean skipped,
                                   boolean playingNext) {
            PlaybackService.this.onPostPlayback(media, ended, skipped, playingNext);
        }

        @Override
        public void onPlaybackStart(@NonNull Playable playable, int position) {
            userSkipRequested = false; // a skip that never reached getNextInQueue must not linger
            // "Stop after this" belongs to the episode it was set on; playing another clears it so
            // it can't stop that first episode unexpectedly when it is played again later.
            if (playable instanceof FeedMedia
                    && PlaybackPreferences.getStopAfterItemId() != PlaybackPreferences.NO_STOP_AFTER
                    && PlaybackPreferences.getStopAfterItemId() != ((FeedMedia) playable).getItemId()) {
                PlaybackPreferences.setStopAfterItemId(PlaybackPreferences.NO_STOP_AFTER);
            }
            // storedPos = the position the Playable itself still remembers. When a mid-episode
            // reload logs pos=-1 (INVALID_TIME → the skipIntro branch below), this field tells
            // us whether the listener's real position survived (restorable) or was dropped to
            // ~0 (→ the episode replays from the top and the intro is auto-skipped again, which
            // reads to the user as "the intro skipped and returned to the beginning"). Without
            // it a pos=-1 line is ambiguous; see docs/investigation-reported-issues-2026-07.md.
            de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(PlaybackService.this,
                    "start ep=" + playable.getEpisodeTitle() + " pos=" + position
                            + " storedPos=" + playable.getPosition()
                            + " dur=" + playable.getDuration()
                            + (androidAutoConnected ? " car" : ""));
            taskManager.startWidgetUpdater();
            if (position != Playable.INVALID_TIME) {
                playable.setPosition(position);
            } else {
                skipIntro(playable);
            }
            playable.onPlaybackStart();
            taskManager.startPositionSaver();
        }

        @Override
        public void onPlaybackPause(Playable playable, int position) {
            taskManager.cancelPositionSaver();
            cancelPositionObserver();
            taskManager.cancelWidgetUpdater();
            if (playable instanceof FeedMedia) {
                FeedMedia media = (FeedMedia) playable;
                if (media.getItem() != null && !media.getItem().getIdentifyingValue().equals(positionJustResetAfterPlayback)) {
                    // Don't store position after position is already reset
                    saveCurrentPosition(position == Playable.INVALID_TIME, playable, position);
                }
                SynchronizationQueue.getInstance().enqueueEpisodePlayed(media, false);
            }
            playable.onPlaybackPause(getApplicationContext());
        }

        @Override
        public Playable getNextInQueue(Playable currentMedia) {
            return PlaybackService.this.getNextInQueue(currentMedia);
        }

        @Override
        public boolean shouldContinueToNextEpisode() {
            return PlaybackService.this.shouldContinueToNextEpisode();
        }

        @Override
        public void episodeFinishedPlayback() {
            PlaybackService.this.episodeFinishedPlayback();
        }

        @Nullable
        @Override
        public Playable findMedia(@NonNull String url) {
            FeedItem item = DBReader.getFeedItemByGuidOrEpisodeUrl(null, url);
            return item != null ? item.getMedia() : null;
        }

        @Override
        public void onPlaybackEnded(MediaType mediaType, boolean stopPlaying) {
            PlaybackService.this.onPlaybackEnded(mediaType, stopPlaying);
        }

        @Override
        public void ensureMediaInfoLoaded(@NonNull Playable media) {
            if (media instanceof FeedMedia && ((FeedMedia) media).getItem() == null) {
                ((FeedMedia) media).setItem(DBReader.getFeedItem(((FeedMedia) media).getItemId()));
            }
        }
    };

    @Subscribe(threadMode = ThreadMode.MAIN)
    @SuppressWarnings("unused")
    public void playerError(PlayerErrorEvent event) {
        if (mediaPlayer.getPlayerStatus() == PlayerStatus.PLAYING) {
            mediaPlayer.pause(true, false);
        }
        stateManager.stopService();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    @SuppressWarnings("unused")
    public void bufferUpdate(BufferUpdateEvent event) {
        if (event.hasEnded()) {
            Playable playable = getPlayable();
            if (getPlayable() instanceof FeedMedia
                    && playable.getDuration() <= 0 && mediaPlayer.getDuration() > 0) {
                // Playable is being streamed and does not have a duration specified in the feed
                playable.setDuration(mediaPlayer.getDuration());
                DBWriter.setFeedMedia((FeedMedia) playable);
                updateNotificationAndMediaSession(playable);
            }
        }
    }

    /** The local edit sheet changed a segment in the cache. If it's for the
     *  episode we're playing, refresh the in-memory snapshot the auto-skip loop
     *  reads so dragged boundaries / removals take effect immediately. Clearing
     *  skippedSegmentIndices lets a now-moved segment re-evaluate this session. */
    @Subscribe(threadMode = ThreadMode.MAIN)
    @SuppressWarnings("unused")
    public void trimSegmentsEdited(de.danoeh.antennapod.event.TrimSegmentsEditedEvent event) {
        Playable playable = getPlayable();
        if (!(playable instanceof FeedMedia) || ((FeedMedia) playable).getItem() == null) {
            return;
        }
        String guid = ((FeedMedia) playable).getItem().getItemIdentifier();
        if (guid == null || !guid.equals(event.episodeGuid)) {
            return;
        }
        List<de.danoeh.antennapod.playback.service.trim.TrimClient.Segment> edited =
                de.danoeh.antennapod.playback.service.trim.TrimSegmentCache.get(getApplicationContext(), guid);
        currentSegments = edited != null ? edited : Collections.emptyList();
        // Edited segments are the listener's own, positioned on this file.
        trimServerDurationSec = null;
        trimServerMinDurationSec = null;
        trimCopyMismatch = false;
        skippedSegmentIndices.clear();
        debugLastSegments = currentSegments;
        Log.d(TAG, "Trim Player: reloaded " + currentSegments.size() + " segments after local edit");
    }

    /** An external sync (watch PortCast doc, account progress pull) wrote a new
     *  saved position for an episode. If that episode is loaded here and not
     *  actively playing, adopt it — otherwise this paused session's stale
     *  in-memory position silently overwrites the synced one on its next save
     *  (pause/stop/shutdown), undoing the sync. A session that is actually
     *  PLAYING is left alone: live local playback outranks a synced point. */
    @Subscribe(threadMode = ThreadMode.MAIN)
    @SuppressWarnings("unused")
    public void episodePositionSynced(de.danoeh.antennapod.event.playback.EpisodePositionSyncedEvent event) {
        Playable playable = getPlayable();
        if (!(playable instanceof FeedMedia) || ((FeedMedia) playable).getId() != event.mediaId) {
            return;
        }
        PlayerStatus status = mediaPlayer.getPlayerStatus();
        if (status == PlayerStatus.PLAYING || status == PlayerStatus.SEEKING) {
            return;
        }
        // Update the in-memory copy for any later save, and move the prepared
        // player itself when there is one (seek during PAUSED is safe; in
        // earlier states the position is picked up from the playable on start).
        playable.setPosition(event.positionMs);
        if (status == PlayerStatus.PAUSED || status == PlayerStatus.PREPARED) {
            seekTo(event.positionMs, true);
        }
        Log.d(TAG, "Adopted externally synced position " + event.positionMs
                + " ms for loaded media " + event.mediaId);
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    @SuppressWarnings("unused")
    public void sleepTimerUpdate(SleepTimerUpdatedEvent event) {
        if (event.isOver()) {
            updateMediaSession(mediaPlayer.getPlayerStatus());
            mediaPlayer.pause(true, true);
            mediaPlayer.setVolume(1.0f, 1.0f);
            int newPosition = mediaPlayer.getPosition() - (int) SleepTimer.NOTIFICATION_THRESHOLD / 2;
            newPosition = Math.max(newPosition, 0);
            seekTo(newPosition, true);
        } else if (event.getMillisTimeLeft() < SleepTimer.NOTIFICATION_THRESHOLD) {
            final float[] multiplicators = {0.1f, 0.2f, 0.3f, 0.3f, 0.3f, 0.4f, 0.4f, 0.4f, 0.6f, 0.8f};
            float multiplicator = multiplicators[Math.max(0, (int) event.getMillisTimeLeft() / 1000)];
            Log.d(TAG, "onSleepTimerAlmostExpired: " + multiplicator);
            mediaPlayer.setVolume(multiplicator, multiplicator);
        } else if (event.isCancelled()) {
            updateMediaSession(mediaPlayer.getPlayerStatus());
            mediaPlayer.setVolume(1.0f, 1.0f);
        } else if (event.wasJustEnabled()) {
            updateMediaSession(mediaPlayer.getPlayerStatus());
        }
    }

    private Playable getNextInQueue(final Playable currentMedia) {
        if (!(currentMedia instanceof FeedMedia)) {
            Log.d(TAG, "getNextInQueue(), but playable not an instance of FeedMedia, so not proceeding");
            PlaybackPreferences.writeNoMediaPlaying();
            return null;
        }
        Log.d(TAG, "getNextInQueue()");
        FeedMedia media = (FeedMedia) currentMedia;
        if (media.getItem() == null) {
            media.setItem(DBReader.getFeedItem(media.getItemId()));
        }
        FeedItem item = media.getItem();
        if (item == null) {
            Log.w(TAG, "getNextInQueue() with FeedMedia object whose FeedItem is null");
            PlaybackPreferences.writeNoMediaPlaying();
            return null;
        }
        // If playback is following a named playlist, continue with the next episode in the SAME
        // playlist. Once the current episode is no longer part of that playlist (the user played
        // something else), drop the playlist context and fall back to the global queue. An
        // episode reached by running through its show continues that show first.
        // A skip asked for the next episode, so "stop after this episode" only holds at its end.
        final boolean userSkip = consumeUserSkip();
        final boolean stopAfterThis = !userSkip && PlaybackPreferences.getStopAfterItemId() == item.getId();
        if (PlaybackPreferences.getStopAfterItemId() == item.getId()) {
            PlaybackPreferences.setStopAfterItemId(PlaybackPreferences.NO_STOP_AFTER);
        }
        de.danoeh.antennapod.playback.service.internal.NextEpisodePicker.Pick pick =
                de.danoeh.antennapod.playback.service.internal.NextEpisodePicker.pick(item,
                        PlaybackPreferences.getActivePlaylistId(), PlaybackPreferences.NO_ACTIVE_PLAYLIST,
                        PlaybackPreferences.getFeedRunItemId(), NextEpisodePreview.continueWithShow(),
                        DbNextEpisodeLookup.INSTANCE);
        // The sleep timer's answer is asked only when there is a next episode and continuous
        // playback is on, as before: an episode timer stops itself when it says no.
        final boolean sleepTimerAllows = pick.item == null || !UserPreferences.isFollowQueue()
                || shouldContinueToNextEpisode();
        final NextEpisodeDecision decision = NextEpisodeDecision.decide(pick, UserPreferences.isFollowQueue(),
                sleepTimerAllows, stopAfterThis,
                pick.item != null && DbNextEpisodeLookup.streamBlocked(pick.item));
        NextPickLog.record(getApplicationContext(), item, decision, userSkip,
                PlaybackPreferences.getFeedRunItemId() == item.getId(),
                PlaybackPreferences.getActivePlaylistId() != PlaybackPreferences.NO_ACTIVE_PLAYLIST,
                PlaybackPreferences.consumeUserQueuedDuring(media.getId()),
                DbNextEpisodeLookup.INSTANCE);
        if (pick.leftPlaylist) {
            PlaybackPreferences.setActivePlaylistId(PlaybackPreferences.NO_ACTIVE_PLAYLIST);
        }
        FeedItem nextItem = pick.item;
        PlaybackPreferences.setFeedRunItemId(nextItem != null && pick.fromFeed
                ? nextItem.getId() : PlaybackPreferences.NO_FEED_RUN);

        if (nextItem == null) {
            PlaybackPreferences.writeNoMediaPlaying();
            return null;
        }

        // Continuous playback off, "stop after this episode", or an episode sleep timer that ends
        // here: load the next episode paused so it is ready, but don't start it.
        if (decision.loadsNextPaused()) {
            Log.d(TAG, "getNextInQueue(): not continuing (" + decision.stop + ")");
            PlaybackPreferences.writeMediaPlaying(nextItem.getMedia());
            updateNotificationAndMediaSession(nextItem.getMedia());
            return null;
        }

        if (decision.stop == NextEpisodeDecision.Stop.STREAMING_NOT_ALLOWED) {
            displayStreamingNotAllowedNotification(
                    new PlaybackServiceStarter(this, nextItem.getMedia())
                            .getIntent());
            PlaybackPreferences.writeNoMediaPlaying();
            stateManager.stopService();
            return null;
        }
        return nextItem.getMedia();
    }

    /**
     * Set when the listener asks for the next episode; read once by {@link #getNextInQueue}.
     */
    private volatile boolean userSkipRequested = false;

    private boolean consumeUserSkip() {
        boolean skip = userSkipRequested;
        userSkipRequested = false;
        return skip;
    }

    /** The listener skipped to the next episode (a button, a media key, the next control). */
    private void skipByUser() {
        userSkipRequested = true;
        mediaPlayer.skip();
    }

    private void episodeFinishedPlayback() {
        if (sleepTimer != null) {
            sleepTimer.episodeFinishedPlayback();
        }
    }

    /**
     * Tells if we should continue to next episode
     * @return True if we can proceed to the next episode (might be blocked by other things), or not
     */
    private boolean shouldContinueToNextEpisode() {
        if (sleepTimer != null) {
            return sleepTimer.shouldContinueToNextEpisode();
        }
        return true; // always allow when no sleep timer is active
    }

    /**
     * Set of instructions to be performed when playback ends.
     */
    private void onPlaybackEnded(MediaType mediaType, boolean stopPlaying) {
        Log.d(TAG, "Playback ended");
        PlaybackPreferences.clearCurrentlyPlayingTemporaryPlaybackSettings();
        if (stopPlaying) {
            taskManager.cancelPositionSaver();
            cancelPositionObserver();
            disableSleepTimer();
            if (!isCasting) {
                stateManager.stopForeground(true);
                stateManager.stopService();
            }
        }
        if (mediaType == null) {
            sendNotificationBroadcast(PlaybackServiceInterface.NOTIFICATION_TYPE_PLAYBACK_END, 0);
        } else {
            sendNotificationBroadcast(PlaybackServiceInterface.NOTIFICATION_TYPE_RELOAD,
                    isCasting ? PlaybackServiceInterface.EXTRA_CODE_CAST :
                            (mediaType == MediaType.VIDEO) ? PlaybackServiceInterface.EXTRA_CODE_VIDEO :
                                    PlaybackServiceInterface.EXTRA_CODE_AUDIO);
        }
    }

    /**
     * This method processes the media object after its playback ended, either because it completed
     * or because a different media object was selected for playback.
     * <p>
     * Even though these tasks aren't supposed to be resource intensive, a good practice is to
     * usually call this method on a background thread.
     *
     * @param playable    the media object that was playing. It is assumed that its position
     *                    property was updated before this method was called.
     * @param ended       if true, it signals that {@param playable} was played until its end.
     *                    In such case, the position property of the media becomes irrelevant for
     *                    most of the tasks (although it's still a good practice to keep it
     *                    accurate).
     * @param skipped     if the user pressed a skip >| button.
     * @param playingNext if true, it means another media object is being loaded in place of this
     *                    one.
     *                    Instances when we'd set it to false would be when we're not following the
     *                    queue or when the queue has ended.
     */
    private void onPostPlayback(final Playable playable, boolean ended, boolean skipped,
                                boolean playingNext) {
        if (playable == null) {
            Log.e(TAG, "Cannot do post-playback processing: media was null");
            return;
        }
        Log.d(TAG, "onPostPlayback(): media=" + playable.getEpisodeTitle());

        if (!(playable instanceof FeedMedia)) {
            Log.d(TAG, "Not doing post-playback processing: media not of type FeedMedia");
            if (ended) {
                playable.onPlaybackCompleted(getApplicationContext());
            } else {
                playable.onPlaybackPause(getApplicationContext());
            }
            return;
        }
        FeedMedia media = (FeedMedia) playable;
        FeedItem item = media.getItem();
        de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                "post-playback ep=" + media.getEpisodeTitle() + " ended=" + ended
                        + " skipped=" + skipped + " playingNext=" + playingNext
                        + " pos=" + media.getPosition() + " dur=" + media.getDuration());
        int smartMarkAsPlayedSecs = UserPreferences.getSmartMarkAsPlayedSecs();
        boolean almostEnded = media.getDuration() > 0
                && media.getPosition() >= media.getDuration() - smartMarkAsPlayedSecs * 1000;
        if (!ended && almostEnded) {
            Log.d(TAG, "smart mark as played");
        }

        boolean autoSkipped = false;
        if (autoSkippedFeedMediaId != null && item != null && autoSkippedFeedMediaId.equals(item.getIdentifyingValue())) {
            autoSkippedFeedMediaId = null;
            autoSkipped = true;
        }

        if (ended || almostEnded) {
            SynchronizationQueue.getInstance().enqueueEpisodePlayed(media, true);
            media.onPlaybackCompleted(getApplicationContext());
            String completedPodcast = item != null && item.getFeed() != null
                    ? item.getFeed().getTitle() : "";
            int completionPct = media.getDuration() > 0
                    ? (int) (100.0 * media.getPosition() / media.getDuration()) : 100;
            EventBus.getDefault().post(AnalyticsEvent.episodeCompleted(
                    media.getEpisodeTitle(), completedPodcast, completionPct));
            int totalSkippedSec = media.getSkippedDuration() / 1000;
            if (totalSkippedSec > 0) {
                String summaryMsg = buildEpisodeSkipSummary(totalSkippedSec, currentSegments);
                new android.os.Handler(android.os.Looper.getMainLooper()).post(
                        () -> Toast.makeText(getApplicationContext(), summaryMsg, Toast.LENGTH_LONG).show());
            }
            // Record segment misses: segments that were present but never auto-skipped.
            List<de.danoeh.antennapod.playback.service.trim.TrimClient.Segment> segsAtEnd = currentSegments;
            if (item != null && !segsAtEnd.isEmpty()) {
                for (int si = 0; si < segsAtEnd.size(); si++) {
                    if (!skippedSegmentIndices.contains(si)) {
                        de.danoeh.antennapod.playback.service.trim.TrimClient.Segment seg = segsAtEnd.get(si);
                        int expectedMs = (int) ((seg.end - seg.start) * 1000);
                        de.danoeh.antennapod.storage.database.DBWriter.recordSkipEvent(
                                item.getId(), "miss", expectedMs);
                    }
                }
            }
            skippedSegmentIndices.clear();
        } else {
            SynchronizationQueue.getInstance().enqueueEpisodePlayed(media, false);
            media.onPlaybackPause(getApplicationContext());
        }

        if (item != null) {
            if (ended || almostEnded
                    || autoSkipped
                    || (skipped && !UserPreferences.shouldSkipKeepEpisode())) {
                // only mark the item as played if we're not keeping it anyways
                positionJustResetAfterPlayback = item.getIdentifyingValue();
                DBWriter.markItemPlayed(item, FeedItem.PLAYED, ended || (skipped && almostEnded));
                // don't know if it actually matters to not autodownload when smart mark as played is triggered
                DBWriter.removeQueueItem(PlaybackService.this, ended, item);
                // Delete episode if enabled
                if (item.getFeed() != null) {
                    FeedPreferences.AutoDeleteAction action =
                            item.getFeed().getPreferences().getCurrentAutoDelete();
                    boolean autoDeleteEnabledGlobally = UserPreferences.isAutoDelete()
                            && (!item.getFeed().isLocalFeed() || UserPreferences.isAutoDeleteLocal());
                    boolean shouldAutoDelete = action == FeedPreferences.AutoDeleteAction.ALWAYS
                            || (action == FeedPreferences.AutoDeleteAction.GLOBAL && autoDeleteEnabledGlobally);
                    if (shouldAutoDelete && (!item.isTagged(FeedItem.TAG_FAVORITE)
                            || !UserPreferences.shouldFavoriteKeepEpisode())) {
                        DBWriter.deleteFeedMediaOfItem(PlaybackService.this, media);
                        Log.d(TAG, "Episode Deleted");
                    }
                }
                notifyChildrenChanged(AUTO_QUEUE_ID);
            }
        }

        if (ended || skipped || playingNext) {
            DBWriter.addItemToPlaybackHistory(media);
        }

        // Record time saved by playing at faster-than-normal speed for this session.
        if ((ended || almostEnded) && item != null) {
            float speed = getCurrentPlaybackSpeed();
            if (speed > 1.0f) {
                int sessionMs = media.getPlayedDuration() - media.getPlayedDurationWhenStarted();
                if (sessionMs > 0) {
                    int speedSavedMs = (int) (sessionMs * (1.0f - 1.0f / speed));
                    if (speedSavedMs > 0) {
                        de.danoeh.antennapod.storage.database.DBWriter.recordSkipEvent(
                                item.getId(), "speed", speedSavedMs);
                    }
                }
            }
        }

        // Notify statistics screens to refresh after playback completes or skips.
        // Post via DBWriter.postAfterWrites so the event fires only after all pending DB writes
        // (e.g. insertSkipEvent, setFeedMediaPlaybackInformation) have completed, preventing
        // the statistics UI from reading stale data in a race with the DatabaseExecutor.
        if (ended || skipped || almostEnded) {
            DBWriter.postAfterWrites(() -> EventBus.getDefault().post(new StatisticsEvent()));
        }
    }

    public void setSleepTimer(long waitingTime) {
        Log.d(TAG, "Setting sleep timer to " + waitingTime + " milliseconds");
        if (waitingTime <= 0) {
            throw new IllegalArgumentException("Waiting time <= 0");
        }

        Log.d(TAG, "Setting sleep timer to " + waitingTime + " milliseconds or episodes");
        if (sleepTimerActive()) {
            sleepTimer.updateRemainingTime(waitingTime);
        } else {
            sleepTimer = SleepTimerPreferences.getSleepTimerType() == SleepTimerType.CLOCK ?
                    new ClockSleepTimer(getApplicationContext()) : new EpisodeSleepTimer(getApplicationContext());
            sleepTimer.start(waitingTime);
        }
    }

    public void disableSleepTimer() {
        if (sleepTimerActive()) {
            Log.d(TAG, "Disabling sleep timer");
            sleepTimer.stop();
        }
        sleepTimer = null;
    }

    private void sendNotificationBroadcast(int type, int code) {
        Intent intent = new Intent(PlaybackServiceInterface.ACTION_PLAYER_NOTIFICATION);
        intent.putExtra(PlaybackServiceInterface.EXTRA_NOTIFICATION_TYPE, type);
        intent.putExtra(PlaybackServiceInterface.EXTRA_NOTIFICATION_CODE, code);
        intent.setPackage(getPackageName());
        sendBroadcast(intent);
    }

    private void skipEndingIfNecessary() {
        Playable playable = mediaPlayer.getPlayable();
        if (! (playable instanceof FeedMedia)) {
            return;
        }

        int duration = getDuration();
        int remainingTime = duration - getCurrentPosition();

        FeedMedia feedMedia = (FeedMedia) playable;
        if (feedMedia.getItem() == null || feedMedia.getItem().getFeed() == null) {
            return;
        }
        FeedPreferences preferences = feedMedia.getItem().getFeed().getPreferences();
        int skipEnd = preferences.getFeedSkipEnding();
        if (skipEnd > 0
                && skipEnd * 1000 < getDuration()
                && (remainingTime - (skipEnd * 1000) > 0)
                && ((remainingTime - skipEnd * 1000) < (getCurrentPlaybackSpeed() * 1000))) {
            Log.d(TAG, "skipEndingIfNecessary: Skipping the remaining " + remainingTime + " " + skipEnd * 1000 + " speed " + getCurrentPlaybackSpeed());
            de.danoeh.antennapod.storage.database.DBWriter.recordSkipEvent(
                    feedMedia.getItem().getId(), "outro", skipEnd * 1000);
            Context context = getApplicationContext();
            String skipMesg = context.getString(R.string.pref_feed_skip_ending_toast, skipEnd);
            Toast toast = Toast.makeText(context, skipMesg, Toast.LENGTH_LONG);
            toast.show();

            this.autoSkippedFeedMediaId = feedMedia.getItem().getIdentifyingValue();
            mediaPlayer.skip();
        }
    }

    /**
     * Updates the Media Session for the corresponding status.
     *
     * @param playerStatus the current {@link PlayerStatus}
     */
    private void updateMediaSession(final PlayerStatus playerStatus) {
        if (mediaSession == null) {
            // The service may already be tearing down (onDestroy releases and nulls mediaSession).
            // A status change posted during end-of-episode auto-advance (endPlayback ->
            // finishEndPlayback -> playMediaObject -> statusChanged) can arrive after that, so
            // guard against the null deref here just like updateMediaSessionMetadata does.
            return;
        }
        PlaybackStateCompat.Builder sessionState = new PlaybackStateCompat.Builder();

        int state;
        if (playerStatus != null) {
            switch (playerStatus) {
                case PLAYING:
                    state = PlaybackStateCompat.STATE_PLAYING;
                    break;
                case PREPARED:
                case PAUSED:
                    state = PlaybackStateCompat.STATE_PAUSED;
                    break;
                case STOPPED:
                    state = PlaybackStateCompat.STATE_STOPPED;
                    break;
                case SEEKING:
                    state = PlaybackStateCompat.STATE_BUFFERING;
                    break;
                case PREPARING:
                case INITIALIZING:
                    state = PlaybackStateCompat.STATE_CONNECTING;
                    break;
                case ERROR:
                    state = PlaybackStateCompat.STATE_ERROR;
                    break;
                case INITIALIZED: // Deliberate fall-through
                case INDETERMINATE:
                default:
                    state = PlaybackStateCompat.STATE_NONE;
                    break;
            }
        } else {
            state = PlaybackStateCompat.STATE_NONE;
        }

        // Android Auto's progress bar reads the position from the media session and
        // extrapolates it forward (anchorPos + elapsed * speed) while STATE_PLAYING, with no
        // clamp to the duration. Cap the published position at the duration so the displayed
        // time can never run past the end of the episode.
        int sessionPosition = getCurrentPosition();
        int sessionDuration = getDuration();
        if (sessionDuration > 0 && sessionPosition > sessionDuration) {
            sessionPosition = sessionDuration;
        }
        sessionState.setState(state, sessionPosition, getCurrentPlaybackSpeed());
        long capabilities = PlaybackStateCompat.ACTION_PLAY
                | PlaybackStateCompat.ACTION_PLAY_PAUSE
                | PlaybackStateCompat.ACTION_REWIND
                | PlaybackStateCompat.ACTION_PAUSE
                | PlaybackStateCompat.ACTION_STOP
                | PlaybackStateCompat.ACTION_FAST_FORWARD
                | PlaybackStateCompat.ACTION_SEEK_TO
                | PlaybackStateCompat.ACTION_SET_PLAYBACK_SPEED
                | PlaybackStateCompat.ACTION_SKIP_TO_NEXT
                | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                | PlaybackStateCompat.ACTION_SKIP_TO_QUEUE_ITEM;

        sessionState.setActions(capabilities);

        if (androidAutoConnected) {
            // Android Auto: fixed set of car-optimised actions regardless of notification prefs.
            // Rewind / fast-forward are already rendered as standard control-row buttons via
            // ACTION_REWIND / ACTION_FAST_FORWARD — adding them again as custom actions would
            // create duplicates in the overflow panel, so we use that space for useful extras.

            // Skip episode — always useful in a podcast player
            sessionState.addCustomAction(new PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_SKIP_TO_NEXT,
                    getString(R.string.skip_episode_label),
                    R.drawable.ic_notification_skip
            ).build());

            // Sleep timer — toggle active/inactive, icon reflects state
            @DrawableRes int sleepIcon = sleepTimerActive()
                    ? R.drawable.ic_notification_sleep_off : R.drawable.ic_notification_sleep;
            sessionState.addCustomAction(new PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_TOGGLE_SLEEP_TIMER,
                    getString(R.string.sleep_timer_label),
                    sleepIcon
            ).build());

            // Next chapter — only when the episode has chapters
            if (getPlayable() != null && getPlayable().getChapters() != null) {
                sessionState.addCustomAction(new PlaybackStateCompat.CustomAction.Builder(
                        CUSTOM_ACTION_NEXT_CHAPTER,
                        getString(R.string.next_chapter),
                        R.drawable.ic_notification_next_chapter
                ).build());
            }
        } else {
            // Phone / Wear notification: Rewind + FF custom actions (for Wear compact view) plus
            // whatever the user has enabled in notification settings.
            PlaybackStateCompat.CustomAction.Builder rewindBuilder = new PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_REWIND,
                    getString(R.string.rewind_label),
                    R.drawable.ic_notification_fast_rewind
            );
            WearMediaSession.addWearExtrasToAction(rewindBuilder);
            sessionState.addCustomAction(rewindBuilder.build());

            PlaybackStateCompat.CustomAction.Builder fastForwardBuilder = new PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_FAST_FORWARD,
                    getString(R.string.fast_forward_label),
                    R.drawable.ic_notification_fast_forward
            );
            WearMediaSession.addWearExtrasToAction(fastForwardBuilder);
            sessionState.addCustomAction(fastForwardBuilder.build());

            if (UserPreferences.showPlaybackSpeedOnFullNotification()) {
                sessionState.addCustomAction(new PlaybackStateCompat.CustomAction.Builder(
                        CUSTOM_ACTION_CHANGE_PLAYBACK_SPEED,
                        getString(R.string.playback_speed),
                        R.drawable.ic_notification_playback_speed
                ).build());
            }

            if (UserPreferences.showSleepTimerOnFullNotification()) {
                @DrawableRes int sleepIcon = sleepTimerActive()
                        ? R.drawable.ic_notification_sleep_off : R.drawable.ic_notification_sleep;
                sessionState.addCustomAction(new PlaybackStateCompat.CustomAction.Builder(
                        CUSTOM_ACTION_TOGGLE_SLEEP_TIMER,
                        getString(R.string.sleep_timer_label),
                        sleepIcon
                ).build());
            }

            if (UserPreferences.showNextChapterOnFullNotification()) {
                if (getPlayable() != null && getPlayable().getChapters() != null) {
                    sessionState.addCustomAction(new PlaybackStateCompat.CustomAction.Builder(
                            CUSTOM_ACTION_NEXT_CHAPTER,
                            getString(R.string.next_chapter),
                            R.drawable.ic_notification_next_chapter
                    ).build());
                }
            }

            if (UserPreferences.showSkipOnFullNotification()) {
                sessionState.addCustomAction(new PlaybackStateCompat.CustomAction.Builder(
                        CUSTOM_ACTION_SKIP_TO_NEXT,
                        getString(R.string.skip_episode_label),
                        R.drawable.ic_notification_skip
                ).build());
            }
        }

        WearMediaSession.mediaSessionSetExtraForWear(mediaSession);

        mediaSession.setPlaybackState(sessionState.build());
    }

    private void updateNotificationAndMediaSession(final Playable p) {
        setupNotification(p);
        updateMediaSessionMetadata(p);
    }

    private void updateMediaSessionMetadata(final Playable p) {
        if (p == null || mediaSession == null) {
            return;
        }

        MediaMetadataCompat.Builder builder = new MediaMetadataCompat.Builder();
        builder.putString(MediaMetadataCompat.METADATA_KEY_ARTIST, p.getFeedTitle());
        builder.putString(MediaMetadataCompat.METADATA_KEY_TITLE, p.getEpisodeTitle());
        builder.putString(MediaMetadataCompat.METADATA_KEY_ALBUM, p.getFeedTitle());
        builder.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, p.getDuration());
        builder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, p.getEpisodeTitle());
        builder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, p.getFeedTitle());


        if (notificationBuilder.isIconCached()) {
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, notificationBuilder.getCachedIcon());
        } else {
            String iconUri = p.getImageLocation();
            if (p instanceof FeedMedia) { // Don't use embedded cover etc, which Android can't load
                FeedMedia m = (FeedMedia) p;
                if (m.getItem() != null) {
                    FeedItem item = m.getItem();
                    if (item.getImageUrl() != null) {
                        iconUri = item.getImageUrl();
                    } else if (item.getFeed() != null) {
                        iconUri = item.getFeed().getImageUrl();
                    }
                }
            }
            if (!TextUtils.isEmpty(iconUri)) {
                builder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON_URI, iconUri);
            }
        }

        if (stateManager.hasReceivedValidStartCommand()) {
            mediaSession.setSessionActivity(PendingIntent.getActivity(this, R.id.pending_intent_player_activity,
                    PlaybackService.getPlayerActivityIntent(this), PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0)));
            try {
                mediaSession.setMetadata(builder.build());
            } catch (OutOfMemoryError e) {
                Log.e(TAG, "Setting media session metadata", e);
                builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, null);
                mediaSession.setMetadata(builder.build());
            }
        }
    }

    /**
     * Used by setupNotification to load notification data in another thread.
     */
    private Thread playableIconLoaderThread;

    /**
     * Prepares notification and starts the service in the foreground.
     */
    private synchronized void setupNotification(final Playable playable) {
        Log.d(TAG, "setupNotification");
        if (playableIconLoaderThread != null) {
            playableIconLoaderThread.interrupt();
        }
        if (playable == null || mediaPlayer == null) {
            Log.d(TAG, "setupNotification: playable=" + playable);
            Log.d(TAG, "setupNotification: mediaPlayer=" + mediaPlayer);
            if (!stateManager.hasReceivedValidStartCommand()) {
                stateManager.stopService();
            }
            return;
        }

        if (mediaSession == null) {
            // Same teardown race as updateMediaSession: this runs from statusChanged (INITIALIZED)
            // during end-of-episode auto-advance, which can fire after onDestroy nulled mediaSession.
            // Without this guard the crash just moves from updateMediaSession to getSessionToken below.
            return;
        }

        PlayerStatus playerStatus = mediaPlayer.getPlayerStatus();
        notificationBuilder.setPlayable(playable);
        notificationBuilder.setMediaSessionToken(mediaSession.getSessionToken());
        notificationBuilder.setPlayerStatus(playerStatus);
        notificationBuilder.updatePosition(getCurrentPosition(), getCurrentPlaybackSpeed());

        NotificationManagerCompat notificationManager = NotificationManagerCompat.from(this);
        if (ContextCompat.checkSelfPermission(getApplicationContext(), Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) {
            notificationManager.notify(R.id.notification_playing, notificationBuilder.build());
        }

        if (!notificationBuilder.isIconCached()) {
            playableIconLoaderThread = new Thread(() -> {
                Log.d(TAG, "Loading notification icon");
                notificationBuilder.loadIcon();
                if (!Thread.currentThread().isInterrupted()) {
                    if (ContextCompat.checkSelfPermission(getApplicationContext(),
                            Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                        notificationManager.notify(R.id.notification_playing, notificationBuilder.build());
                    }
                    updateMediaSessionMetadata(playable);
                }
            });
            playableIconLoaderThread.start();
        }
    }

    /**
     * Persists the current position and last played time of the media file.
     *
     * @param fromMediaPlayer if true, the information is gathered from the current Media Player
     *                        and {@param playable} and {@param position} become irrelevant.
     * @param playable        the playable for which the current position should be saved, unless
     *                        {@param fromMediaPlayer} is true.
     * @param position        the position that should be saved, unless {@param fromMediaPlayer} is true.
     */
    private synchronized void saveCurrentPosition(boolean fromMediaPlayer, Playable playable, int position) {
        int duration;
        if (fromMediaPlayer) {
            position = getCurrentPosition();
            duration = getDuration();
            playable = mediaPlayer.getPlayable();
        } else {
            duration = playable.getDuration();
        }
        // Last line of defence, and the only one that does not depend on knowing HOW the playhead
        // moved. Arming the guard from named events (resume-restore, seekTo) keeps missing paths:
        // on 2026-10-11 19:51 an episode 27 minutes in was rewritten to 590ms mid-playback with no
        // seek, no resume and no focus event in the trail — the source restarted underneath us
        // (network re-prepare) and the automatic saver persisted the restarted playhead. Neither
        // the resume-restore arming (no PLAYING transition) nor the seek arming (no seekTo) fired.
        // So treat ANY automatic write that drops the stored position by more than the threshold as
        // suspect at the moment it happens: arm, and let the veto below drop this very write. The
        // guard then retries the seek once and releases if the listener plainly carries on, so a
        // genuinely restarted stream still records progress. A deliberate rewind never reaches here
        // as a regression because seekTo() writes the user's target to the Playable first.
        if (fromMediaPlayer && playable != null && !restoreGuard.isArmed()) {
            int stored = playable.getPosition();
            if (stored - position > de.danoeh.antennapod.playback.service.internal
                    .PositionRestoreGuard.THRESHOLD_MS
                    && restoreGuard.armIfBehind(stored, position, System.currentTimeMillis())) {
                restoreGuardVetoLogged = false;
                de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                        "auto-guard armed: playhead fell to " + position + "ms from stored "
                                + stored + "ms with no seek — protecting the stored position");
            }
        }
        if (fromMediaPlayer && restoreGuard.vetoSave(position)) {
            // The restore seek has not landed: this is the un-restored playhead, not where the
            // listener is. Writing it would destroy their position (see PositionRestoreGuard).
            if (!restoreGuardVetoLogged) {
                restoreGuardVetoLogged = true;
                de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                        "restore-guard veto save pos=" + position
                                + "ms target=" + restoreGuard.targetMs() + "ms");
            }
            Log.d(TAG, "Dropping position write " + position + ": restore seek has not landed");
            return;
        }
        if (position != Playable.INVALID_TIME && duration != Playable.INVALID_TIME && playable != null) {
            Log.d(TAG, "Saving current position to " + position);
            PlayableUtils.saveCurrentPosition(this, playable, position, System.currentTimeMillis());
        }
    }

    public boolean sleepTimerActive() {
        return sleepTimer != null && sleepTimer.isActive();
    }

    public TimerValue getSleepTimerTimeLeft() {
        if (sleepTimerActive()) {
            return sleepTimer.getTimeLeft();
        } else {
            return new TimerValue(0, 0);
        }
    }

    private void bluetoothNotifyChange(PlaybackServiceMediaPlayer.PSMPInfo info, String whatChanged) {
        boolean isPlaying = false;

        if (info.getPlayerStatus() == PlayerStatus.PLAYING) {
            isPlaying = true;
        }

        if (info.getPlayable() != null) {
            Intent i = new Intent(whatChanged);
            i.putExtra("id", 1L);
            i.putExtra("artist", "");
            i.putExtra("album", info.getPlayable().getFeedTitle());
            i.putExtra("track", info.getPlayable().getEpisodeTitle());
            i.putExtra("playing", isPlaying);
            i.putExtra("duration", (long) info.getPlayable().getDuration());
            i.putExtra("position", (long) info.getPlayable().getPosition());
            sendBroadcast(i);
        }
    }

    /**
     * Pauses playback when the headset is disconnected and the preference is
     * set
     */
    private final BroadcastReceiver headsetDisconnected = new BroadcastReceiver() {
        private static final String TAG = "headsetDisconnected";
        private static final int UNPLUGGED = 0;
        private static final int PLUGGED = 1;

        @Override
        public void onReceive(Context context, Intent intent) {
            if (isInitialStickyBroadcast()) {
                // Don't pause playback after we just started, just because the receiver
                // delivers the current headset state (instead of a change)
                return;
            }

            if (TextUtils.equals(intent.getAction(), Intent.ACTION_HEADSET_PLUG)) {
                int state = intent.getIntExtra("state", -1);
                Log.d(TAG, "Headset plug event. State is " + state);
                if (state != -1) {
                    if (state == UNPLUGGED) {
                        Log.d(TAG, "Headset was unplugged during playback.");
                    } else if (state == PLUGGED) {
                        Log.d(TAG, "Headset was plugged in during playback.");
                        unpauseIfPauseOnDisconnect(false);
                    }
                } else {
                    Log.e(TAG, "Received invalid ACTION_HEADSET_PLUG intent");
                }
            }
        }
    };

    private final BroadcastReceiver bluetoothStateUpdated = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (TextUtils.equals(intent.getAction(), BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)) {
                int state = intent.getIntExtra(BluetoothA2dp.EXTRA_STATE, -1);
                if (state == BluetoothA2dp.STATE_CONNECTED) {
                    Log.d(TAG, "Received bluetooth connection intent");
                    unpauseIfPauseOnDisconnect(true);
                }
            }
        }
    };

    private final BroadcastReceiver audioBecomingNoisy = new BroadcastReceiver() {

        @Override
        public void onReceive(Context context, Intent intent) {
            // sound is about to change, eg. bluetooth -> speaker
            Log.d(TAG, "Pausing playback because audio is becoming noisy");
            pauseIfPauseOnDisconnect();
        }
    };

    /**
     * Pauses playback if PREF_PAUSE_ON_HEADSET_DISCONNECT was set to true.
     */
    private void pauseIfPauseOnDisconnect() {
        Log.d(TAG, "pauseIfPauseOnDisconnect()");
        transientPause = (mediaPlayer.getPlayerStatus() == PlayerStatus.PLAYING);
        if (UserPreferences.isPauseOnHeadsetDisconnect() && !isCasting()) {
            mediaPlayer.pause(!UserPreferences.isPersistNotify(), false);
        }
    }

    /**
     * @param bluetooth true if the event for unpausing came from bluetooth
     */
    private void unpauseIfPauseOnDisconnect(boolean bluetooth) {
        if (mediaPlayer.isAudioChannelInUse()) {
            Log.d(TAG, "unpauseIfPauseOnDisconnect() audio is in use");
            return;
        }
        if (transientPause) {
            transientPause = false;
            if (Build.VERSION.SDK_INT >= 31) {
                stateManager.stopService();
                return;
            }
            if (!bluetooth && UserPreferences.isUnpauseOnHeadsetReconnect()) {
                mediaPlayer.resume();
            } else if (bluetooth && UserPreferences.isUnpauseOnBluetoothReconnect()) {
                // let the user know we've started playback again...
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    VibratorManager vm = (VibratorManager) getApplicationContext()
                            .getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                    if (vm != null) {
                        vm.getDefaultVibrator().vibrate(
                                VibrationEffect.createOneShot(500, VibrationEffect.DEFAULT_AMPLITUDE));
                    }
                } else {
                    Vibrator v = (Vibrator) getApplicationContext().getSystemService(Context.VIBRATOR_SERVICE);
                    if (v != null) {
                        v.vibrate(VibrationEffect.createOneShot(500, VibrationEffect.DEFAULT_AMPLITUDE));
                    }
                }
                mediaPlayer.resume();
            }
        }
    }

    private void registerVolumeObserver() {
        volumeReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                pauseIfMuted();
                unpauseIfMuted();
                maybeAutoAdjustVolumeBoost();
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction("android.media.VOLUME_CHANGED_ACTION");
        filter.addAction("android.media.STREAM_MUTE_CHANGED_ACTION");
        ContextCompat.registerReceiver(this, volumeReceiver, filter, ContextCompat.RECEIVER_EXPORTED);
    }

    /**
     * If the user presses volume-up while STREAM_MUSIC is already at max
     * (the redundant press the OS would normally just ignore), bump the
     * current podcast's volumeAdaptionSetting up the boost ladder. Symmetric
     * lower path: when the volume drops from at-max to below half-max while
     * the feed is currently boosted, step the boost back down one level.
     *
     * No-ops when: nothing is playing, the playable isn't a FeedMedia,
     * boost isn't supported on this device (no LOUDNESS_ENHANCER effect),
     * Android Auto is connected (car owns its own volume), or the cooldown
     * window is still open.
     */
    private void maybeAutoAdjustVolumeBoost() {
        if (androidAutoConnected) {
            if (BuildConfig.DEBUG) Log.d(TAG, "VolBoost bail: androidAutoConnected");
            return;
        }
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            return;
        }

        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int prev = autoBoostLastVolume;
        autoBoostLastVolume = cur;
        autoBoostMaxVolume  = max;
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "VolBoost tick: prev=" + prev + " cur=" + cur + " max=" + max);
        }

        // Don't infer intent from the first event after process start —
        // STREAM_MUSIC could already be at any value.
        if (prev < 0) {
            if (BuildConfig.DEBUG) Log.d(TAG, "VolBoost bail: first event (prev<0)");
            return;
        }
        if (max <= 0) {
            return;
        }
        if (System.currentTimeMillis() - autoBoostLastChangeMs < AUTO_BOOST_COOLDOWN_MS) {
            if (BuildConfig.DEBUG) Log.d(TAG, "VolBoost bail: cooldown");
            return;
        }
        if (!de.danoeh.antennapod.model.feed.VolumeAdaptionSetting.isBoostSupported()) {
            if (BuildConfig.DEBUG) Log.d(TAG, "VolBoost bail: boost not supported on device");
            return;
        }

        Playable p = mediaPlayer != null ? mediaPlayer.getPlayable() : null;
        if (!(p instanceof FeedMedia)) {
            if (BuildConfig.DEBUG) Log.d(TAG, "VolBoost bail: not playing FeedMedia (" + p + ")");
            return;
        }
        FeedMedia fm = (FeedMedia) p;
        if (fm.getItem() == null || fm.getItem().getFeed() == null
                || fm.getItem().getFeed().getPreferences() == null) {
            if (BuildConfig.DEBUG) Log.d(TAG, "VolBoost bail: item/feed/prefs null");
            return;
        }
        de.danoeh.antennapod.model.feed.FeedPreferences prefs =
                fm.getItem().getFeed().getPreferences();
        de.danoeh.antennapod.model.feed.VolumeAdaptionSetting current =
                prefs.getVolumeAdaptionSetting();
        de.danoeh.antennapod.model.feed.VolumeAdaptionSetting next = null;

        // Redundant volume-up press at the ceiling → step up the boost ladder.
        if (prev == max && cur == max) {
            next = stepBoostUp(current);
        }
        // User lowered well below the ceiling while boosted → step the boost
        // back down. The "well below" guard avoids demoting on small accidental
        // dips (e.g. a brief touch on volume-down).
        else if (prev == max && cur < max / 2) {
            next = stepBoostDown(current);
        }

        if (next == null || next == current) {
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "VolBoost no change: current=" + current + " next=" + next
                        + " (atMaxUp=" + (prev == max && cur == max)
                        + " downBelowHalf=" + (prev == max && cur < max / 2) + ")");
            }
            return;
        }

        applyVolumeBoostChange(prefs, fm, current, next);
    }

    /**
     * Step the currently-playing feed's volume boost one rung. Driven by the
     * foreground volume-up key intercept (via {@link VolumeBoostStepRequestedEvent})
     * because the broadcast gesture can't fire on devices that don't emit a
     * VOLUME_CHANGED broadcast for a no-op press at max. Gives explicit feedback
     * when already at the ceiling/floor so the user isn't left wondering.
     */
    private void stepVolumeBoost(boolean up) {
        if (!de.danoeh.antennapod.model.feed.VolumeAdaptionSetting.isBoostSupported()) {
            return;
        }
        Playable p = mediaPlayer != null ? mediaPlayer.getPlayable() : null;
        if (!(p instanceof FeedMedia)) {
            return;
        }
        FeedMedia fm = (FeedMedia) p;
        if (fm.getItem() == null || fm.getItem().getFeed() == null
                || fm.getItem().getFeed().getPreferences() == null) {
            return;
        }
        de.danoeh.antennapod.model.feed.FeedPreferences prefs =
                fm.getItem().getFeed().getPreferences();
        de.danoeh.antennapod.model.feed.VolumeAdaptionSetting current = prefs.getVolumeAdaptionSetting();
        de.danoeh.antennapod.model.feed.VolumeAdaptionSetting next =
                up ? stepBoostUp(current) : stepBoostDown(current);
        if (next == null || next == current) {
            Toast.makeText(this,
                    getString(up ? R.string.volume_boost_at_max : R.string.volume_boost_at_min),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        applyVolumeBoostChange(prefs, fm, current, next);
    }

    /** Persist the new boost level, apply it to the running player, and notify the UI. */
    private void applyVolumeBoostChange(de.danoeh.antennapod.model.feed.FeedPreferences prefs,
            FeedMedia fm, de.danoeh.antennapod.model.feed.VolumeAdaptionSetting current,
            de.danoeh.antennapod.model.feed.VolumeAdaptionSetting next) {
        prefs.setVolumeAdaptionSetting(next);
        autoBoostLastChangeMs = System.currentTimeMillis();
        long feedId = fm.getItem().getFeed().getId();
        // Persist and apply to the running player.
        de.danoeh.antennapod.storage.database.DBWriter.setFeedPreferences(prefs);
        EventBus.getDefault().post(
                new de.danoeh.antennapod.event.settings.VolumeAdaptionChangedEvent(next, feedId));

        String podcast = fm.getItem().getFeed().getTitle();
        if (podcast == null || podcast.isEmpty()) {
            podcast = getString(R.string.app_action_fallback_podcast_name);
        }
        // Toast fires regardless of whether the app UI is in the foreground —
        // useful for Bluetooth / locked-screen contexts where the Snackbar
        // (posted via VolumeBoostAutoChangedEvent below) won't render.
        Toast.makeText(this,
                getString(R.string.volume_boost_auto_changed, podcast, boostLabel(next)),
                Toast.LENGTH_SHORT).show();
        // In-app: MainActivity shows a longer Snackbar with an UNDO action.
        EventBus.getDefault().post(
                new de.danoeh.antennapod.event.VolumeBoostAutoChangedEvent(
                        feedId, podcast, next, current));
        Log.d(TAG, "Volume boost for feed " + feedId + ": " + current + " → " + next);
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    @SuppressWarnings("unused")
    public void onVolumeBoostStepRequested(de.danoeh.antennapod.event.VolumeBoostStepRequestedEvent event) {
        stepVolumeBoost(event.up);
    }

    private static de.danoeh.antennapod.model.feed.VolumeAdaptionSetting stepBoostUp(
            de.danoeh.antennapod.model.feed.VolumeAdaptionSetting current) {
        switch (current) {
            case LIGHT_REDUCTION:
            case HEAVY_REDUCTION:
                case OFF:           return de.danoeh.antennapod.model.feed.VolumeAdaptionSetting.LIGHT_BOOST;
            case LIGHT_BOOST:   return de.danoeh.antennapod.model.feed.VolumeAdaptionSetting.MEDIUM_BOOST;
            case MEDIUM_BOOST:  return de.danoeh.antennapod.model.feed.VolumeAdaptionSetting.HEAVY_BOOST;
            case HEAVY_BOOST:   return null;  // already at ceiling
            default:            return null;
        }
    }

    private static de.danoeh.antennapod.model.feed.VolumeAdaptionSetting stepBoostDown(
            de.danoeh.antennapod.model.feed.VolumeAdaptionSetting current) {
        switch (current) {
            case HEAVY_BOOST:   return de.danoeh.antennapod.model.feed.VolumeAdaptionSetting.MEDIUM_BOOST;
            case MEDIUM_BOOST:  return de.danoeh.antennapod.model.feed.VolumeAdaptionSetting.LIGHT_BOOST;
            case LIGHT_BOOST:   return de.danoeh.antennapod.model.feed.VolumeAdaptionSetting.OFF;
            default:            return null;  // not boosted → nothing to undo
        }
    }

    private String boostLabel(de.danoeh.antennapod.model.feed.VolumeAdaptionSetting setting) {
        switch (setting) {
            case OFF:           return getString(R.string.volume_boost_off);
            case LIGHT_BOOST:   return getString(R.string.volume_boost_light);
            case MEDIUM_BOOST:  return getString(R.string.volume_boost_medium);
            case HEAVY_BOOST:   return getString(R.string.volume_boost_heavy);
            default:            return setting.name();
        }
    }

    private void unregisterVolumeObserver() {
        if (volumeReceiver != null) {
            unregisterReceiver(volumeReceiver);
            volumeReceiver = null;
        }
    }

    private void pauseIfMuted() {
        if (!UserPreferences.isPauseOnMute()) {
            return;
        }
        if (androidAutoConnected) {
            return; // car controls its own volume; phone STREAM_MUSIC is irrelevant
        }
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            return;
        }
        boolean muted = am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
                || am.isStreamMute(AudioManager.STREAM_MUSIC);
        if (!muted) {
            return;
        }
        Log.d(TAG, "pauseIfMuted()");
        if (mediaPlayer.getPlayerStatus() == PlayerStatus.PLAYING) {
            mutePause = true;
            mediaPlayer.pause(!UserPreferences.isPersistNotify(), false);
            Toast.makeText(this, R.string.paused_due_to_muted, Toast.LENGTH_SHORT).show();
            EventBus.getDefault().post(AnalyticsEvent.mutePaused());
        }
    }

    private void unpauseIfMuted() {
        if (!mutePause) {
            return;
        }
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            return;
        }
        boolean stillMuted = am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
                || am.isStreamMute(AudioManager.STREAM_MUSIC);
        if (stillMuted) {
            return;
        }
        Log.d(TAG, "unpauseIfMuted()");
        mutePause = false;
        if (mediaPlayer.getPlayerStatus() == PlayerStatus.PAUSED) {
            mediaPlayer.resume();
        }
    }

    private final BroadcastReceiver shutdownReceiver = new BroadcastReceiver() {

        @Override
        public void onReceive(Context context, Intent intent) {
            if (TextUtils.equals(intent.getAction(), PlaybackServiceInterface.ACTION_SHUTDOWN_PLAYBACK_SERVICE)) {
                stateManager.stopService();
                PlaybackPreferences.writeNoMediaPlaying();
                EventBus.getDefault().post(new PlaybackServiceEvent(PlaybackServiceEvent.Action.SERVICE_SHUT_DOWN));
                EventBus.getDefault().post(new PlayerStatusEvent());
            }
        }

    };

    @Subscribe(threadMode = ThreadMode.MAIN)
    @SuppressWarnings("unused")
    public void volumeAdaptionChanged(VolumeAdaptionChangedEvent event) {
        PlaybackVolumeUpdater playbackVolumeUpdater = new PlaybackVolumeUpdater();
        playbackVolumeUpdater.updateVolumeIfNecessary(mediaPlayer, event.getFeedId(), event.getVolumeAdaptionSetting());
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    @SuppressWarnings("unused")
    public void speedPresetChanged(SpeedPresetChangedEvent event) {
        if (getPlayable() instanceof FeedMedia) {
            FeedMedia playable = (FeedMedia) getPlayable();
            if (playable.getItem() == null || playable.getItem().getFeed() == null) {
                return;
            }
            if (playable.getItem().getFeed().getId() == event.getFeedId()) {
                if (event.getSpeed() == SPEED_USE_GLOBAL) {
                    setSpeed(UserPreferences.getPlaybackSpeed());
                } else {
                    setSpeed(event.getSpeed());
                }
                if (event.getSkipSilence() == FeedPreferences.SkipSilence.GLOBAL) {
                    setSkipSilence(UserPreferences.isSkipSilence());
                } else {
                    setSkipSilence(event.getSkipSilence() == FeedPreferences.SkipSilence.AGGRESSIVE);
                }
            }
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    @SuppressWarnings("unused")
    public void skipIntroEndingPresetChanged(SkipIntroEndingChangedEvent event) {
        if (getPlayable() instanceof FeedMedia) {
            FeedMedia playable = (FeedMedia) getPlayable();
            if (playable.getItem() == null || playable.getItem().getFeed() == null) {
                return;
            }
            if (playable.getItem().getFeed().getId() == event.getFeedId()) {
                if (event.getSkipEnding() != 0) {
                    FeedPreferences feedPreferences = playable.getItem().getFeed().getPreferences();
                    feedPreferences.setFeedSkipIntro(event.getSkipIntro());
                    feedPreferences.setFeedSkipEnding(event.getSkipEnding());
                }
            }
        }
    }

    public static MediaType getCurrentMediaType() {
        return currentMediaType;
    }

    public static boolean isCasting() {
        return isCasting;
    }

    public void resume() {
        mediaPlayer.resume();
    }

    public void prepare() {
        mediaPlayer.prepare();
    }

    public void pause(boolean abandonAudioFocus, boolean reinit) {
        mediaPlayer.pause(abandonAudioFocus, reinit);
    }

    public PlaybackServiceMediaPlayer.PSMPInfo getPSMPInfo() {
        return mediaPlayer.getPSMPInfo();
    }

    public PlayerStatus getStatus() {
        return mediaPlayer.getPlayerStatus();
    }

    public Playable getPlayable() {
        return mediaPlayer.getPlayable();
    }

    public void setSpeed(float speed) {
        PlaybackPreferences.setCurrentlyPlayingTemporaryPlaybackSpeed(speed);
        mediaPlayer.setPlaybackParams(speed, getCurrentSkipSilence());
        updateMediaSession(mediaPlayer.getPlayerStatus());
    }

    void cycleSpeed() {
        List<Float> presets = UserPreferences.getPlaybackSpeedArray();
        if (presets.size() <= 1) {
            return;
        }
        float newSpeed = AutoMediaSessionUtils.nextSpeedPreset(mediaPlayer.getPlaybackSpeed(), presets);
        setSpeed(newSpeed);
        EventBus.getDefault().post(AnalyticsEvent.speedChanged(newSpeed));
    }


    public void setSkipSilence(boolean skipSilence) {
        PlaybackPreferences.setCurrentlyPlayingTemporarySkipSilence(skipSilence);
        mediaPlayer.setPlaybackParams(getCurrentPlaybackSpeed(), skipSilence);
    }

    public float getCurrentPlaybackSpeed() {
        if (mediaPlayer == null) {
            return 1.0f;
        }
        return mediaPlayer.getPlaybackSpeed();
    }

    public boolean getCurrentSkipSilence() {
        if (mediaPlayer == null) {
            return false;
        }
        return mediaPlayer.getSkipSilence();
    }

    public boolean isStartWhenPrepared() {
        return mediaPlayer.isStartWhenPrepared();
    }

    public void setStartWhenPrepared(boolean s) {
        mediaPlayer.setStartWhenPrepared(s);
    }

    /** A seek the listener asked for. Every public entry point (media session, UI scrub, widget)
     *  lands here, so internality is never guessed. */
    public void seekTo(final int t) {
        seekTo(t, false);
    }

    /**
     * @param internal true for a seek the app issued itself (auto-skip, restore retry, sleep-timer
     *                 rewind, adopted sync position) rather than one the listener asked for.
     *                 Passed explicitly: this used to be a {@code nextSeekIsInternal} field set
     *                 just before the call, but auto-skip and the restore retry run on the
     *                 position-observer thread while user scrubs arrive on the main thread, so a
     *                 scrub landing between any setter and its seekTo stole the "internal" label
     *                 — and the scrub then skipped the user-seek branch below (guard release,
     *                 telemetry, recording the listener's intent on the Playable). Observed
     *                 2026-10-12 as "seek-guard armed ... internal=true" on a manual scrub.
     */
    private void seekTo(final int t, final boolean internal) {
        int fromPos = getCurrentPosition();
        if (!internal && fromPos != Playable.INVALID_TIME) {
            recordSeekTelemetry(fromPos, t);
        }
        if (!internal) {
            // A deliberate seek says where the listener wants to be, so the stale remembered
            // position stops deserving protection -- and it must not be mistaken for an
            // auto-skip seek that bounced back (see pendingSkipVerify below).
            if (restoreGuard.isArmed()) {
                restoreGuard.disarm();
                de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                        "restore-guard released: user seek to=" + t + "ms");
            }
            pendingSkipVerify = null;
            // Record the listener's intent on the Playable immediately. A deliberate rewind moves
            // the stored position backwards by design, and the auto-guard in saveCurrentPosition
            // judges a write against that stored value — without this, the listener's own rewind
            // would read as a regression and be vetoed.
            Playable seekIntent = getPlayable();
            if (seekIntent != null && t >= 0) {
                seekIntent.setPosition(t);
            }
        }
        silenceTrackLastPos = -1; // reset silence tracking; seek invalidates the position delta
        mediaPlayer.seekTo(t);
        // Protect the DESTINATION until the seek actually lands. Two ways a forward seek loses the
        // listener's place, both observed on this device:
        //   1. The automatic saver fires in the gap between seekTo() and the seek settling, and
        //      writes the pre-seek playhead over the destination (2026-10-09: a seek to 17862824ms
        //      logged "position-regression ... to=26599ms" 18ms before the seek settled).
        //   2. The source cannot serve the target at all — a headerless MP3 whose SeekMap is
        //      unseekable resolves every seek to 0. ExoPlayerWrapper's collapse guard bounces once,
        //      that bounce collapses too, and playback then runs from the top; the saver persists
        //      that playhead and the episode is lost (2026-10-08, ep 11836).
        // armIfBehind only fires for a forward seek of more than THRESHOLD_MS, so a deliberate
        // rewind is never protected, and landed() disarms on the very next tick of a healthy seek.
        // Any seek supersedes a previous arming: without this, a short internal auto-skip that does
        // not qualify would leave the guard pointed at a stale, now-unreachable target and veto
        // every legitimate write until sustainedListening finally released it a minute later.
        restoreGuard.disarm();
        if (fromPos != Playable.INVALID_TIME
                && restoreGuard.armIfBehind(t, fromPos, System.currentTimeMillis())) {
            restoreGuardVetoLogged = false;
            de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                    "seek-guard armed target=" + t + "ms from=" + fromPos
                            + "ms internal=" + internal);
        }
        EventBus.getDefault().post(new PlaybackPositionEvent(t, getDuration()));
    }

    /** Classify a user-initiated seek as a "revert" (backwards into a recently auto-skipped
     *  range — likely a false positive) or "miss" (large forward jump through content that
     *  wasn't flagged as a segment — likely an ad we failed to detect). Both are recorded
     *  via the existing skip-event pipeline so they get uploaded by TrimEventsUploadWorker. */
    private void recordSeekTelemetry(int fromMs, int toMs) {
        de.danoeh.antennapod.model.playback.Playable p = getPlayable();
        if (!(p instanceof de.danoeh.antennapod.model.feed.FeedMedia)) {
            return;
        }
        de.danoeh.antennapod.model.feed.FeedMedia fm =
                (de.danoeh.antennapod.model.feed.FeedMedia) p;
        if (fm.getItem() == null) {
            return;
        }

        // Re-arm auto-skip for any segment the user manually seeks into. The auto-skip
        // de-dup (skippedSegmentIndices) suppresses re-skipping a segment once skipped;
        // a deliberate user seek back into one is the signal to skip it again. This only
        // runs for user seeks — internal auto-skip seeks pass internal=true to seekTo and never
        // reach here, and the skip-silence/speed dance seeks below LocalPSMP don't either.
        List<de.danoeh.antennapod.playback.service.trim.TrimClient.Segment> segsForReArm = currentSegments;
        if (segsForReArm != null) {
            for (int i = 0; i < segsForReArm.size(); i++) {
                de.danoeh.antennapod.playback.service.trim.TrimClient.Segment s = segsForReArm.get(i);
                if (toMs >= (int) (s.start * 1000) && toMs < (int) (s.end * 1000)) {
                    if (skippedSegmentIndices.remove(i)) {
                        Log.d(TAG, "Trim Player: re-armed segment " + i + " after user seek into it");
                    }
                    break;
                }
            }
        }

        long now = System.currentTimeMillis();
        while (!recentAutoSkips.isEmpty()
                && now - recentAutoSkips.peekFirst()[2] > REVERT_WINDOW_MS) {
            recentAutoSkips.removeFirst();
        }

        // Backward seek into a recently auto-skipped range → revert (false positive)
        if (toMs < fromMs) {
            for (long[] entry : recentAutoSkips) {
                int segStart = (int) entry[0];
                int segEnd   = (int) entry[1];
                if (toMs >= segStart && toMs < segEnd) {
                    int revertedMs = segEnd - toMs;
                    de.danoeh.antennapod.storage.database.DBWriter.recordSkipEvent(
                            fm.getItem().getId(), "revert", revertedMs);
                    EventBus.getDefault().post(
                            AnalyticsEvent.segmentRevertSkip(revertedMs / 1000));
                    Log.d(TAG, "Trim Player: revert seek " + revertedMs + " ms back into "
                            + "auto-skipped range [" + segStart + "," + segEnd + ")");
                    return;
                }
            }
            return;
        }

        // Forward seek of ≥ MIN_MISS_FORWARD_MS through non-segment content → miss (false negative)
        int jumpMs = toMs - fromMs;
        if (jumpMs >= MIN_MISS_FORWARD_MS
                && !positionIsInsideKnownSegment(fromMs)
                && !positionIsInsideKnownSegment(toMs)) {
            de.danoeh.antennapod.storage.database.DBWriter.recordSkipEvent(
                    fm.getItem().getId(), "miss", jumpMs);
            EventBus.getDefault().post(AnalyticsEvent.segmentMissed(jumpMs / 1000));
            Log.d(TAG, "Trim Player: miss seek " + jumpMs + " ms forward through non-segment content");
        }
    }

    private boolean positionIsInsideKnownSegment(int posMs) {
        List<de.danoeh.antennapod.playback.service.trim.TrimClient.Segment> segs = currentSegments;
        if (segs == null) {
            return false;
        }
        for (de.danoeh.antennapod.playback.service.trim.TrimClient.Segment seg : segs) {
            int startMs = (int) (seg.start * 1000);
            int endMs   = (int) (seg.end * 1000);
            if (posMs >= startMs && posMs < endMs) {
                return true;
            }
        }
        return false;
    }

    private void seekDelta(final int d) {
        mediaPlayer.seekDelta(d);
    }

    /**
     * call getDuration() on mediaplayer or return INVALID_TIME if player is in
     * an invalid state.
     */
    public int getDuration() {
        if (mediaPlayer == null) {
            return Playable.INVALID_TIME;
        }
        return mediaPlayer.getDuration();
    }

    /**
     * call getCurrentPosition() on mediaplayer or return INVALID_TIME if player
     * is in an invalid state.
     */
    public int getCurrentPosition() {
        if (mediaPlayer == null) {
            return Playable.INVALID_TIME;
        }
        return mediaPlayer.getPosition();
    }

    public List<String> getAudioTracks() {
        if (mediaPlayer == null) {
            return Collections.emptyList();
        }
        return mediaPlayer.getAudioTracks();
    }

    public int getSelectedAudioTrack() {
        if (mediaPlayer == null) {
            return -1;
        }
        return mediaPlayer.getSelectedAudioTrack();
    }

    public void setAudioTrack(int track) {
        if (mediaPlayer != null) {
            mediaPlayer.setAudioTrack(track);
        }
    }

    public boolean isStreaming() {
        return mediaPlayer.isStreaming();
    }

    public Pair<Integer, Integer> getVideoSize() {
        return mediaPlayer.getVideoSize();
    }

    private void setupPositionObserver() {
        if (positionEventTimer != null) {
            positionEventTimer.dispose();
        }

        Log.d(TAG, "Setting up position observer");
        silenceTrackLastPos = -1; // reset on every play/resume so the first tick is clean
        silenceTrackLastTime = -1;
        positionEventTimer = Observable.interval(1, TimeUnit.SECONDS)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(number -> {
                    EventBus.getDefault().post(new PlaybackPositionEvent(getCurrentPosition(), getDuration()));
                    // Re-anchor the media session position every tick. Android Auto extrapolates the
                    // position from the last published anchor using the playback speed; since the
                    // anchor was otherwise only refreshed on status changes/seeks, any drift (e.g.
                    // buffering stalls or skip-silence advancing audio faster than `speed`) would
                    // accumulate over an episode and could push the displayed time past the end.
                    if (mediaPlayer != null) {
                        updateMediaSession(mediaPlayer.getPlayerStatus());
                    }
                    if (Build.VERSION.SDK_INT < 29) {
                        notificationBuilder.updatePosition(getCurrentPosition(), getCurrentPlaybackSpeed());
                        NotificationManager notificationManager = (NotificationManager)
                                getSystemService(NOTIFICATION_SERVICE);
                        if (ContextCompat.checkSelfPermission(getApplicationContext(),
                                Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                            notificationManager.notify(R.id.notification_playing, notificationBuilder.build());
                        }
                    }
                    skipEndingIfNecessary();

                    // Phantom-tail guard: headerless/VBR MP3s make ExoPlayer over-estimate the
                    // duration, so playback runs past the real (feed) end into a silent tail that
                    // never reaches STATE_ENDED — the episode never finishes or auto-advances. End
                    // it at the publisher-provided duration instead. See PlaybackEndGuard.
                    de.danoeh.antennapod.model.playback.Playable endPlayable = getPlayable();
                    if (!phantomTailHandled
                            && endPlayable instanceof de.danoeh.antennapod.model.feed.FeedMedia
                            && de.danoeh.antennapod.playback.service.internal.PlaybackEndGuard
                                .shouldCompleteAtFeedDuration(getCurrentPosition(),
                                        ((de.danoeh.antennapod.model.feed.FeedMedia) endPlayable).getDuration(),
                                        getDuration(), PHANTOM_TAIL_MARGIN_MS)) {
                        Log.d(TAG, "Phantom-tail: position " + getCurrentPosition()
                                + " reached feed duration "
                                + ((de.danoeh.antennapod.model.feed.FeedMedia) endPlayable).getDuration()
                                + " but player duration is " + getDuration()
                                + " — completing episode");
                        phantomTailHandled = true;
                        de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                                "phantom-tail -> completePlayback  pos=" + getCurrentPosition()
                                        + " feedDur=" + ((de.danoeh.antennapod.model.feed.FeedMedia)
                                                endPlayable).getDuration()
                                        + " playerDur=" + getDuration());
                        mediaPlayer.completePlayback();
                        return;
                    }

                    int tickPos = getCurrentPosition();
                    int tickDur = getDuration();
                    if (!pastEndLogged && tickDur > 0 && tickPos > tickDur + PAST_END_LOG_MARGIN_MS
                            && mediaPlayer != null && mediaPlayer.getPlayerStatus() == PlayerStatus.PLAYING) {
                        pastEndLogged = true;
                        de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                                "playhead-past-end pos=" + tickPos + " playerDur=" + tickDur
                                        + " speed=" + getCurrentPlaybackSpeed()
                                        + " skipSilence=" + getCurrentSkipSilence()
                                        + " car=" + androidAutoConnected);
                    }

                    // Restore-seek guard: runs for every episode, with or without trim segments.
                    if (restoreGuard.isArmed()) {
                        int guardPos = getCurrentPosition();
                        long guardNow = System.currentTimeMillis();
                        if (restoreGuard.landed(guardPos, guardNow)) {
                            restoreGuard.disarm();
                            de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                                    "restore-guard landed pos=" + guardPos + "ms");
                        } else {
                            Integer retryTo = restoreGuard.retryTarget(guardPos, guardNow);
                            if (retryTo != null) {
                                de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                                        "restore-guard retry seek to=" + retryTo
                                                + "ms from=" + guardPos + "ms");
                                seekTo(retryTo, true);
                            } else if (restoreGuard.sustainedListening(guardPos, guardNow)) {
                                // They have carried on from where the stream restarted, so their
                                // progress is the truth worth saving now.
                                restoreGuard.disarm();
                                de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                                        "restore-guard released: listening on from pos="
                                                + guardPos + "ms");
                            }
                        }
                    }

                    // Trim Player: Check for skip
                    de.danoeh.antennapod.model.playback.Playable trimPlayable = getPlayable();
                    if (currentSegments != null && !trimSegmentEditPreviewActive
                            && trimPlayable instanceof de.danoeh.antennapod.model.feed.FeedMedia) {
                        de.danoeh.antennapod.model.feed.FeedMedia fm =
                                (de.danoeh.antennapod.model.feed.FeedMedia) trimPlayable;
                        if (fm.getItem() == null) {
                            // item not yet loaded, skip check this tick
                            return;
                        }
                        int pos = getCurrentPosition(); // ms
                        int dur = getDuration();

                        // The segment times were measured on the server's copy of this episode. On a
                        // dynamic-ad-insertion feed ours can carry a different ad load, which shifts
                        // every time onto the wrong audio (How I Built This, 2026-09-10: three skips in
                        // 12s, all in the interview). If the lengths provably differ, stop auto-skipping
                        // this episode rather than cut content. Evaluated per tick because our own
                        // duration is only known once the player has it -- and until then nothing
                        // may be skipped: getDuration() falls back to the feed's length, usually the
                        // server's copy, so the check passes and the skip lands on the wrong audio
                        // (How To Do Things ep 12531, 2026-11-03: intro skip 0->35.9 s on a copy
                        // with a 23 s pre-roll, one tick before the real 3282.6 s turned skips off).
                        boolean playerKnowsLength = mediaPlayer != null
                                && mediaPlayer.getPlayerReportedDuration() > 0;
                        if (playerKnowsLength && !trimCopyMismatch
                                && de.danoeh.antennapod.playback.service.trim.TrimCopyCheck.copyMismatch(
                                dur, trimServerDurationSec, trimServerMinDurationSec)) {
                            trimCopyMismatch = true;
                            Log.w(TAG, "Trim Player: server segment times were measured on a different copy"
                                    + " (playerDur=" + dur + "ms serverDur=" + trimServerDurationSec
                                    + "s serverMinDur=" + trimServerMinDurationSec
                                    + "s) — disabling auto-skip for this episode");
                            de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                                    "copy-mismatch -> auto-skip off  playerDur=" + dur
                                            + " serverDur=" + trimServerDurationSec
                                            + " serverMinDur=" + trimServerMinDurationSec
                                            + " ep=" + fm.getEpisodeTitle());
                            trimRequestCopySegments(fm, dur, 0);
                        }

                        // Verify the previous auto-skip seek actually held before doing any more
                        // skipping. On a non-seekable streaming source a forward seekTo() reports
                        // complete, then ExoPlayer silently restarts the stream at position 0; the
                        // de-dup below would then walk forward to the next segment and bounce again,
                        // looping the episode back to its start forever. If the playhead regressed to
                        // before the skipped segment, stand down for this episode.
                        if (pendingSkipVerify != null
                                && System.currentTimeMillis() >= pendingSkipVerify[2]) {
                            // Judge against the seek TARGET, not the segment start: a stream that
                            // ignores Range bounces the playhead back INSIDE the segment
                            // (2026-10-04: a skip to 35863ms landed back at 11183ms), which is
                            // still >= the start, so comparing against the start read that failure
                            // as success and the intro was heard in full.
                            if (pos < pendingSkipVerify[1] - SKIP_VERIFY_TOLERANCE_MS) {
                                Log.w(TAG, "Trim Player: auto-skip seek regressed (pos=" + pos
                                        + " < target=" + pendingSkipVerify[1]
                                        + " - tolerance " + SKIP_VERIFY_TOLERANCE_MS
                                        + ") — stream not"
                                        + " seekable; disabling auto-skip for this episode");
                                trimSeekUnreliable = true;
                                pendingSkipVerify = null;
                                trimRequestDownloadForReliableSkips(fm);
                            } else if (System.currentTimeMillis() > pendingSkipVerify[3]) {
                                // Stayed forward past the watch window — the seek held.
                                pendingSkipVerify = null;
                            }
                        }

                        List<de.danoeh.antennapod.playback.service.trim.TrimClient.Segment> segsSnap = currentSegments;
                        for (int si = 0; playerKnowsLength && !trimSeekUnreliable && !trimCopyMismatch
                                && si < segsSnap.size(); si++) {
                            de.danoeh.antennapod.playback.service.trim.TrimClient.Segment seg = segsSnap.get(si);
                            int startMs = (int) (seg.start * 1000);
                            // Cap endMs to episode duration so we never seek past the end.
                            int endMs = de.danoeh.antennapod.playback.service.trim.TrimSkipGeometry
                                    .cappedEndMs(seg.end, dur);
                            // Forward-only: this is true only when the playhead is inside the segment,
                            // and the skip below seeks to endMs > pos. A late/out-of-order segment
                            // already behind the playhead is skipped over, never seeked back into.
                            if (de.danoeh.antennapod.playback.service.trim.TrimSkipGeometry
                                    .playheadInside(pos, startMs, endMs)) {
                                // Index-based de-dup: skip each segment at most once. The post-skip
                                // seek can't be relied on to escape the segment on streaming starts
                                // (the skip-silence/speed dance clobbers our seekTo, landing us back
                                // inside), so a positional re-check would loop forever. Re-skipping is
                                // re-armed only by a genuine user seek back in (see recordSeekTelemetry).
                                if (skippedSegmentIndices.contains(si)) {
                                    continue;
                                }
                                String eventType = seg.type != null ? seg.type.toLowerCase() : "ad";
                                if (!trimSkipEnabledForFeed(fm, eventType)) {
                                    // User disabled auto-skip for this segment type. Don't skip,
                                    // don't record it as skipped — leaving skippedSegmentIndices
                                    // unchanged means re-enabling mid-episode will still take effect.
                                    continue;
                                }
                                Log.d(TAG, "Trim Player: Auto-skipping segment " + seg.type);
                                de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                                        "auto-skip " + eventType + " " + pos + "ms->" + endMs
                                                + "ms dur=" + dur + " ep=" + fm.getEpisodeTitle());
                                skippedSegmentIndices.add(si);
                                int skippedMs = endMs - pos;
                                fm.setSkippedDuration(fm.getSkippedDuration() + skippedMs);
                                de.danoeh.antennapod.storage.database.DBWriter.setFeedMediaPlaybackInformation(fm);
                                de.danoeh.antennapod.storage.database.DBWriter.recordSkipEvent(
                                        fm.getItem().getId(), eventType, skippedMs);
                                EventBus.getDefault().post(AnalyticsEvent.segmentSkipped(
                                        eventType, skippedMs / 1000));
                                // The first auto-skip this install ever performs is the
                                // activation-completion event: the user pressed play AND felt
                                // the trim. Fire once, stamped with how they entered (import
                                // source vs "start_fresh") so we can compare activation by cohort.
                                android.content.SharedPreferences trimPrefs =
                                        getSharedPreferences(PREF_TRIM_ANALYTICS, MODE_PRIVATE);
                                if (!trimPrefs.getBoolean(KEY_FIRST_TRIM_OBSERVED, false)) {
                                    trimPrefs.edit().putBoolean(KEY_FIRST_TRIM_OBSERVED, true).apply();
                                    EventBus.getDefault().post(AnalyticsEvent.firstTrimObserved(
                                            eventType, trimPrefs.getString(KEY_ENTRY_SOURCE, "organic")));
                                }
                                // Running count of skips this install has felt. The review
                                // prompt reads it so we only ever ask someone who has seen
                                // the feature work, never on a cold or broken install.
                                trimPrefs.edit().putInt(KEY_TRIM_SKIP_COUNT,
                                        trimPrefs.getInt(KEY_TRIM_SKIP_COUNT, 0) + 1).apply();
                                // Track the just-skipped range so a backwards user seek into it
                                // within REVERT_WINDOW_MS is classified as a revert (false positive).
                                recentAutoSkips.addLast(
                                        new long[]{startMs, endMs, System.currentTimeMillis()});
                                if (dur > 0 && endMs >= dur - SEGMENT_RUNS_TO_END_GUARD_MS) {
                                    // Segment runs to the end of the episode (e.g. an outro the
                                    // backend extended past the real end). Seeking to the duration
                                    // lands a hair short on streaming media and re-skips forever,
                                    // so end the episode instead of seeking into that limbo.
                                    // Use completePlayback() (hasEnded=true), NOT skip(): the listener
                                    // heard the whole episode up to the trimmed outro, so it must get
                                    // full completion processing (marked played, position reset,
                                    // completion synced/reported). skip() would only mark it played if
                                    // smart-mark-as-played happened to span the outro.
                                    de.danoeh.antennapod.storage.preferences.TrimPlaybackLog.log(this,
                                        "segment-runs-to-end -> completePlayback  "
                                                + eventType + " endMs=" + endMs + " dur=" + dur
                                                + " ep=" + fm.getEpisodeTitle());
                                Log.d(TAG, "Trim Player: segment reaches episode end — completing episode");
                                    showSegmentSkipToast(eventType, skippedMs);
                                    playSkipCue();
                                    mediaPlayer.completePlayback();
                                    break;
                                }
                                seekTo(endMs, true);
                                // Watch the next few ticks: if the playhead regresses to before
                                // this segment, the source couldn't honor the seek (see
                                // trimSeekUnreliable) and we stop auto-skipping it.
                                long nowMs = System.currentTimeMillis();
                                pendingSkipVerify = new long[]{startMs, endMs,
                                        nowMs + SKIP_VERIFY_SETTLE_MS, nowMs + SKIP_VERIFY_WINDOW_MS};
                                showSegmentSkipToast(eventType, skippedMs);
                                // Cue fires on every auto-skip (e.g. user rewinds
                                // past a previously-skipped segment); internal
                                // 1500ms debounce in playSkipCue blocks double-
                                // fires from the position-checker ticking twice
                                // during seek lag.
                                playSkipCue();
                                break;
                            }
                        }
                    }

                    // Silence-skip tracking: compare actual vs. expected position advance.
                    // ExoPlayer skips silence at the audio level; there is no callback in media3 1.x,
                    // so we infer it from the position advancing faster than speed * elapsed_time.
                    if (getCurrentSkipSilence()
                            && getPlayable() instanceof FeedMedia) {
                        FeedMedia silenceFm = (FeedMedia) getPlayable();
                        if (silenceFm.getItem() != null) {
                            int nowPos = getCurrentPosition();
                            long nowTime = System.currentTimeMillis();
                            if (silenceTrackLastPos >= 0 && silenceTrackLastTime > 0) {
                                long elapsedMs = nowTime - silenceTrackLastTime;
                                int expectedAdvance = (int) (elapsedMs * getCurrentPlaybackSpeed());
                                int actualAdvance = nowPos - silenceTrackLastPos;
                                int silenceMs = actualAdvance - expectedAdvance;
                                if (silenceMs > 200) { // 200 ms threshold filters out timer jitter
                                    de.danoeh.antennapod.storage.database.DBWriter.recordSkipEvent(
                                            silenceFm.getItem().getId(), "silence", silenceMs);
                                }
                            }
                            silenceTrackLastPos = nowPos;
                            silenceTrackLastTime = nowTime;
                        }
                    } else {
                        silenceTrackLastPos = -1;
                    }
                });
    }

    private void cancelPositionObserver() {
        if (positionEventTimer != null) {
            positionEventTimer.dispose();
        }
    }

    private void addPlayableToQueue(Playable playable) {
        if (playable instanceof FeedMedia) {
            DBWriter.addQueueItem(this, ((FeedMedia) playable).getItem());
            notifyChildrenChanged(AUTO_QUEUE_ID);
        }
    }

    private final MediaSessionCompat.Callback sessionCallback = new MediaSessionCompat.Callback() {

        private static final String TAG = "MediaSessionCompat";

        @Override
        public void onPlay() {
            Log.d(TAG, "onPlay()");
            PlayerStatus status = getStatus();
            if (status == PlayerStatus.PAUSED || status == PlayerStatus.PREPARED) {
                resume();
            } else if (status == PlayerStatus.INITIALIZED) {
                setStartWhenPrepared(true);
                prepare();
            } else if (getPlayable() == null) {
                // Nothing loaded in the player (cold Android Auto connect, or after an episode
                // ended and endPlayback nulled the media). The media-button keycode handler has
                // this same fallback; the session callback must too, otherwise Android Auto's
                // play button silently does nothing.
                startPlayingFromPreferences();
            }
        }

        @Override
        public void onPlayFromMediaId(String mediaId, Bundle extras) {
            Log.d(TAG, "onPlayFromMediaId: mediaId: " + mediaId + " extras: " + extras);
            Disposable d = io.reactivex.rxjava3.core.Maybe.fromCallable(
                            () -> DBReader.getFeedMedia(Long.parseLong(mediaId)))
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(
                            p -> startPlaying(p, true),
                            error -> Log.e(TAG, "onPlayFromMediaId: error loading id=" + mediaId, error));
            singleShotDisposables.add(d);
        }

        @Override
        public void onPlayFromSearch(String query, Bundle extras) {
            Log.d(TAG, "onPlayFromSearch  query=" + query + " extras=" + extras);

            if (query.isEmpty()) {
                Log.d(TAG, "onPlayFromSearch called with empty query, resuming from the last position");
                startPlayingFromPreferences();
                return;
            }

            Disposable d = Single.fromCallable(() -> DBReader.searchFeedItems(0, query, Feed.STATE_SUBSCRIBED))
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(results -> {
                        if (!results.isEmpty() && results.get(0).getMedia() != null) {
                            startPlaying(results.get(0).getMedia(), true);
                        } else {
                            onPlay();
                        }
                    }, error -> Log.e(TAG, "onPlayFromSearch failed", error));
            singleShotDisposables.add(d);
        }

        @Override
        public void onPause() {
            Log.d(TAG, "onPause()");
            if (getStatus() == PlayerStatus.PLAYING) {
                pause(!UserPreferences.isPersistNotify(), false);
            }
        }

        @Override
        public void onStop() {
            Log.d(TAG, "onStop()");
            if (!mediaPlayer.isCasting()) {
                mediaPlayer.stopPlayback(true);
            }
        }

        @Override
        public void onSkipToPrevious() {
            Log.d(TAG, "onSkipToPrevious()");
            seekDelta(-UserPreferences.getRewindSecs() * 1000);
        }

        @Override
        public void onRewind() {
            Log.d(TAG, "onRewind()");
            seekDelta(-UserPreferences.getRewindSecs() * 1000);
        }

        public void onNextChapter() {
            Playable playable = mediaPlayer.getPlayable();
            if (playable == null) {
                // Nothing loaded — the next-chapter custom action can be invoked against a
                // stale published session state (e.g. just after an episode ended). Avoid NPE.
                return;
            }
            List<Chapter> chapters = playable.getChapters();
            if (chapters == null) {
                // No chapters, just fallback to next episode
                skipByUser();
                return;
            }

            int nextChapter = Chapter.getAfterPosition(chapters, mediaPlayer.getPosition()) + 1;

            if (chapters.size() < nextChapter + 1) {
                // We are on the last chapter, just fallback to the next episode
                skipByUser();
                return;
            }

            mediaPlayer.seekTo((int) chapters.get(nextChapter).getStart());
        }

        @Override
        public void onFastForward() {
            Log.d(TAG, "onFastForward()");
            seekDelta(UserPreferences.getFastForwardSecs() * 1000);
        }

        @Override
        public void onSkipToNext() {
            Log.d(TAG, "onSkipToNext()");
            // The lock-screen / system media "next" control reaches here via ACTION_SKIP_TO_NEXT.
            // For a podcast player it should always advance to the next episode rather than honour
            // the headset "forward button" remap (whose default is fast-forward). That remap still
            // applies to actual hardware/headset buttons, which arrive through handleKeycode().
            if (mediaPlayer.getPlayable() != null) {
                skipByUser();
            } else {
                // Cold service: paused playback was reclaimed by the OS, so there is no in-memory
                // player to skip. Advance from preferences (same fallback as the MEDIA_NEXT button).
                skipToNextFromPreferences();
            }
        }

        @Override
        public void onSkipToQueueItem(long id) {
            Log.d(TAG, "onSkipToQueueItem(" + id + ")");
            // The queue exposes feedItem.getId() as the QueueItem id (see loadQueueForMediaSession),
            // so this callback receives a FeedItem id, not a FeedMedia id. Look it up accordingly —
            // getFeedMedia(id) would key on the wrong table and silently no-op the car's play button.
            Disposable d = io.reactivex.rxjava3.core.Maybe.fromCallable(() -> {
                FeedItem feedItem = DBReader.getFeedItem(id);
                return feedItem != null ? feedItem.getMedia() : null;
            })
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(
                            media -> startPlaying(media, !media.localFileAvailable()),
                            error -> Log.e(TAG, "onSkipToQueueItem: media not found id=" + id, error));
            singleShotDisposables.add(d);
        }

        @Override
        public void onSeekTo(long pos) {
            Log.d(TAG, "onSeekTo()");
            seekTo((int) pos);
        }

        @Override
        public void onSetPlaybackSpeed(float speed) {
            Log.d(TAG, "onSetPlaybackSpeed()");
            setSpeed(speed);
            EventBus.getDefault().post(AnalyticsEvent.speedChanged(speed));
        }

        @Override
        public boolean onMediaButtonEvent(final Intent mediaButton) {
            Log.d(TAG, "onMediaButtonEvent(" + mediaButton + ")");
            if (mediaButton != null) {
                KeyEvent keyEvent = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                        ? mediaButton.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent.class)
                        : mediaButton.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                if (keyEvent != null &&
                        keyEvent.getAction() == KeyEvent.ACTION_DOWN &&
                        keyEvent.getRepeatCount() == 0) {
                    int keyCode = keyEvent.getKeyCode();
                    if (keyCode == KeyEvent.KEYCODE_HEADSETHOOK || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                        clickCount++;
                        clickHandler.removeCallbacksAndMessages(null);
                        clickHandler.postDelayed(() -> {
                            if (clickCount == 1) {
                                handleKeycode(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, false);
                            } else if (clickCount == 2) {
                                onFastForward();
                            } else if (clickCount == 3) {
                                onRewind();
                            }
                            clickCount = 0;
                        }, ViewConfiguration.getDoubleTapTimeout());
                        return true;
                    } else {
                        return handleKeycode(keyCode, false);
                    }
                }
            }
            return false;
        }

        @Override
        public void onCustomAction(String action, Bundle extra) {
            Log.d(TAG, "onCustomAction(" + action + ")");
            if (CUSTOM_ACTION_FAST_FORWARD.equals(action)) {
                onFastForward();
            } else if (CUSTOM_ACTION_REWIND.equals(action)) {
                onRewind();
            } else if (CUSTOM_ACTION_SKIP_TO_NEXT.equals(action)) {
                skipByUser();
            } else if (CUSTOM_ACTION_NEXT_CHAPTER.equals(action)) {
                onNextChapter();
            } else if (CUSTOM_ACTION_CHANGE_PLAYBACK_SPEED.equals(action)) {
                cycleSpeed();
            } else if (CUSTOM_ACTION_TOGGLE_SLEEP_TIMER.equals(action)) {
                if (sleepTimerActive()) {
                    disableSleepTimer();
                } else {
                    setSleepTimer(SleepTimerPreferences.timerMillisOrEpisodes());
                }
            }
        }
    };
}
