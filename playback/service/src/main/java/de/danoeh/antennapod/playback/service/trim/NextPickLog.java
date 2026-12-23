package de.danoeh.antennapod.playback.service.trim;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.playback.service.internal.NextEpisodeDecision;
import de.danoeh.antennapod.playback.service.internal.NextEpisodePicker;
import de.danoeh.antennapod.storage.preferences.PlaybackPreferences;
import de.danoeh.antennapod.storage.preferences.UserPreferences;

/**
 * Why each next episode was chosen, kept on the device until TrimEventsUploadWorker sends it
 * to /next-picks. Until now the only evidence of queue trouble was the few listeners who wrote
 * in (feedback #21, #22): a pick from the show while other episodes wait in Up Next is the
 * pattern of #22, and it is now visible without a report.
 *
 * <p>A bounded buffer in its own preferences file, one {@code id<TAB>json} line per pick, so
 * the device database needs no migration. Uploading acknowledges up to an id; a failed upload
 * keeps the lines for the next run. Recording never throws into playback.
 */
public final class NextPickLog {
    private static final String TAG = "NextPickLog";
    private static final String PREFS = "TrimNextPicks";
    private static final String KEY_LINES = "lines";
    private static final String KEY_SEQ = "seq";
    @VisibleForTesting
    static final int MAX_PICKS = 300;

    private NextPickLog() {
    }

    /**
     * Pending picks: JSON objects to send, and the last id among them for {@link #ack}.
     */
    public static final class Pending {
        @NonNull
        public final List<String> json;
        public final long maxId;

        Pending(@NonNull List<String> json, long maxId) {
            this.json = json;
            this.maxId = maxId;
        }
    }

    public static synchronized void record(@NonNull Context context, @NonNull FeedItem current,
                                           @NonNull NextEpisodeDecision decision, boolean userSkip,
                                           boolean feedRun, boolean activePlaylist, boolean userQueued,
                                           @NonNull NextEpisodePicker.Lookup lookup) {
        try {
            SharedPreferences prefs = prefs(context);
            long id = prefs.getLong(KEY_SEQ, 0) + 1;
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("ts", System.currentTimeMillis());
            o.put("trigger", userSkip ? "skip" : "ended");
            o.put("source", decision.pick.source.name().toLowerCase(Locale.ROOT));
            o.put("stop", decision.stop.name().toLowerCase(Locale.ROOT));
            o.put("cur_in_queue", lookup.isInQueue(current.getId()));
            o.put("queue_has_other",
                    lookup.firstInPlaylist(PlaybackPreferences.NO_ACTIVE_PLAYLIST, current.getId()) != null);
            o.put("active_playlist", activePlaylist);
            o.put("feed_run", feedRun);
            // Queued by hand while this episode played: a "show" pick then is feedback #22.
            o.put("user_queued", userQueued);
            o.put("continue_mode", UserPreferences.getContinueWithShowMode());
            o.put("follow_queue", UserPreferences.isFollowQueue());
            FeedItem next = decision.pick.item;
            if (next != null) {
                o.put("next_on_device", next.getMedia() != null && next.getMedia().localFileAvailable());
                o.put("next_same_show", next.getFeedId() == current.getFeedId());
            }
            String version = appVersion(context);
            if (version != null) {
                o.put("app_version", version);
            }
            String lines = append(prefs.getString(KEY_LINES, ""), id, o.toString(), MAX_PICKS);
            prefs.edit().putString(KEY_LINES, lines).putLong(KEY_SEQ, id).apply();
        } catch (Exception e) {
            Log.w(TAG, "could not record next pick", e);
        }
    }

    @NonNull
    public static synchronized Pending pending(@NonNull Context context) {
        return parse(prefs(context).getString(KEY_LINES, ""));
    }

    /**
     * Drop every pick up to {@code maxId}: they reached the server.
     */
    public static synchronized void ack(@NonNull Context context, long maxId) {
        SharedPreferences prefs = prefs(context);
        prefs.edit().putString(KEY_LINES, dropUpTo(prefs.getString(KEY_LINES, ""), maxId)).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @Nullable
    private static String appVersion(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Add a line, keeping only the newest {@code max}.
     */
    @VisibleForTesting
    static String append(String lines, long id, String json, int max) {
        List<String> all = split(lines);
        all.add(id + "\t" + json);
        while (all.size() > max) {
            all.remove(0);
        }
        return String.join("\n", all);
    }

    @VisibleForTesting
    static String dropUpTo(String lines, long maxId) {
        List<String> kept = new ArrayList<>();
        for (String line : split(lines)) {
            if (idOf(line) > maxId) {
                kept.add(line);
            }
        }
        return String.join("\n", kept);
    }

    @VisibleForTesting
    static Pending parse(String lines) {
        List<String> json = new ArrayList<>();
        long maxId = 0;
        for (String line : split(lines)) {
            int tab = line.indexOf('\t');
            long id = idOf(line);
            if (tab < 0 || id <= 0) {
                continue;
            }
            json.add(line.substring(tab + 1));
            maxId = Math.max(maxId, id);
        }
        return new Pending(json, maxId);
    }

    private static List<String> split(String lines) {
        List<String> out = new ArrayList<>();
        if (lines == null || lines.isEmpty()) {
            return out;
        }
        for (String line : lines.split("\n")) {
            if (!line.isEmpty()) {
                out.add(line);
            }
        }
        return out;
    }

    private static long idOf(String line) {
        int tab = line.indexOf('\t');
        try {
            return Long.parseLong(tab < 0 ? line : line.substring(0, tab));
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
