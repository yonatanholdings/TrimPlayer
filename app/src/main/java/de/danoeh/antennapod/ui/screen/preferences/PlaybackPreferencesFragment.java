package de.danoeh.antennapod.ui.screen.preferences;

import android.app.Activity;
import android.content.Context;
import android.content.res.Resources;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.collection.ArrayMap;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import de.danoeh.antennapod.BuildConfig;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.playback.service.PlaybackService;
import de.danoeh.antennapod.playback.service.trim.TrimClient;
import de.danoeh.antennapod.storage.database.WaitingEpisodes;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import de.danoeh.antennapod.ui.preferences.screen.AnimatedPreferenceFragment;
import de.danoeh.antennapod.ui.screen.feed.preferences.SkipPreferenceDialog;
import de.danoeh.antennapod.ui.screen.playback.VariableSpeedDialog;

import java.util.List;
import java.util.Map;

public class PlaybackPreferencesFragment extends AnimatedPreferenceFragment {
    private static final String TAG = "PlaybackPreferences";
    private final CompositeDisposable disposables = new CompositeDisposable();
    private static final String PREF_PLAYBACK_SPEED_LAUNCHER = "prefPlaybackSpeedLauncher";
    private static final String PREF_PLAYBACK_REWIND_DELTA_LAUNCHER = "prefPlaybackRewindDeltaLauncher";
    private static final String PREF_PLAYBACK_FAST_FORWARD_DELTA_LAUNCHER = "prefPlaybackFastForwardDeltaLauncher";

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        addPreferencesFromResource(R.xml.preferences_playback);

        setupPlaybackScreen();
        buildSmartMarkAsPlayedPreference();
    }

    @Override
    public void onStart() {
        super.onStart();
        ((PreferenceActivity) getActivity()).getSupportActionBar().setTitle(R.string.playback_pref);
    }

    private void setupPlaybackScreen() {
        final Activity activity = getActivity();

        findPreference(PREF_PLAYBACK_SPEED_LAUNCHER).setOnPreferenceClickListener(preference -> {
            // Global entry point: this screen edits the app-wide defaults, so the
            // dialog must not write per-feed preferences for whatever episode the
            // playback service still has loaded.
            VariableSpeedDialog.newGlobalInstance().show(getChildFragmentManager(), null);
            return true;
        });
        findPreference(PREF_PLAYBACK_REWIND_DELTA_LAUNCHER).setOnPreferenceClickListener(preference -> {
            SkipPreferenceDialog.showSkipPreference(activity, SkipPreferenceDialog.SkipDirection.SKIP_REWIND, null);
            return true;
        });
        findPreference(PREF_PLAYBACK_FAST_FORWARD_DELTA_LAUNCHER).setOnPreferenceClickListener(preference -> {
            SkipPreferenceDialog.showSkipPreference(activity, SkipPreferenceDialog.SkipDirection.SKIP_FORWARD, null);
            return true;
        });
        if (Build.VERSION.SDK_INT >= 31) {
            findPreference(UserPreferences.PREF_UNPAUSE_ON_HEADSET_RECONNECT).setVisible(false);
            findPreference(UserPreferences.PREF_UNPAUSE_ON_BLUETOOTH_RECONNECT).setVisible(false);
        }
        findPreference(UserPreferences.PREF_TRIM_STUB_ENABLED).setVisible(BuildConfig.DEBUG);

        Preference debugSegmentsPref = findPreference("prefTrimDebugSegments");
        debugSegmentsPref.setVisible(BuildConfig.DEBUG);
        debugSegmentsPref.setOnPreferenceClickListener(pref -> {
            showDebugSegmentsDialog();
            return true;
        });

        buildEnqueueLocationPreference();

        findPreference(UserPreferences.PREF_AUTO_ADD_ALL_SHOWS_TO_QUEUE).setOnPreferenceChangeListener(
                (preference, newValue) -> {
                    if (Boolean.TRUE.equals(newValue)) {
                        // Episodes published from now on are auto-added; what already arrived
                        // is offered once below.
                        UserPreferences.setAutoAddAllShowsSince(System.currentTimeMillis());
                        offerWaitingEpisodes();
                    }
                    return true;
                });
    }

    /** Offer to move what is waiting in New episodes into Up Next, show by show. */
    private void offerWaitingEpisodes() {
        Context context = requireContext();
        disposables.add(Observable.fromCallable(WaitingEpisodes::count)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(count -> {
                    if (count == 0 || getContext() == null) {
                        return;
                    }
                    new MaterialAlertDialogBuilder(context)
                            .setTitle(R.string.auto_add_all_shows_waiting_title)
                            .setMessage(getResources().getQuantityString(
                                    R.plurals.auto_add_all_shows_waiting_message, count, count))
                            .setPositiveButton(R.string.auto_add_all_shows_waiting_yes,
                                    (d, w) -> addWaitingEpisodes(context.getApplicationContext()))
                            .setNegativeButton(R.string.auto_add_all_shows_waiting_no, null)
                            .show();
                }, error -> Log.e(TAG, "counting waiting episodes failed", error)));
    }

    private static void addWaitingEpisodes(Context appContext) {
        // Not tied to the screen: the write finishes even if the listener leaves settings.
        Observable.fromCallable(WaitingEpisodes::addAllToQueue)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(added -> Toast.makeText(appContext, appContext.getResources().getQuantityString(
                                R.plurals.auto_add_all_shows_added, added, added), Toast.LENGTH_LONG).show(),
                        error -> Log.e(TAG, "adding waiting episodes failed", error));
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        disposables.clear();
    }

    private void buildEnqueueLocationPreference() {
        final Resources res = requireActivity().getResources();
        final Map<String, String> options = new ArrayMap<>();
        {
            String[] keys = res.getStringArray(R.array.enqueue_location_values);
            String[] values = res.getStringArray(R.array.enqueue_location_options);
            for (int i = 0; i < keys.length; i++) {
                options.put(keys[i], values[i]);
            }
        }

        ListPreference pref = requirePreference(UserPreferences.PREF_ENQUEUE_LOCATION);
        pref.setSummary(res.getString(R.string.pref_enqueue_location_sum, options.get(pref.getValue())));

        pref.setOnPreferenceChangeListener((preference, newValue) -> {
            if (!(newValue instanceof String)) {
                return false;
            }
            String newValStr = (String) newValue;
            pref.setSummary(res.getString(R.string.pref_enqueue_location_sum, options.get(newValStr)));
            return true;
        });
    }

    @NonNull
    private <T extends Preference> T requirePreference(@NonNull CharSequence key) {
        // Possibly put it to a common method in abstract base class
        T result = findPreference(key);
        if (result == null) {
            throw new IllegalArgumentException("Preference with key '" + key + "' is not found");

        }
        return result;
    }

    private void buildSmartMarkAsPlayedPreference() {
        final Resources res = getActivity().getResources();

        ListPreference pref = findPreference(UserPreferences.PREF_SMART_MARK_AS_PLAYED_SECS);
        String[] values = res.getStringArray(R.array.smart_mark_as_played_values);
        String[] entries = new String[values.length];
        for (int x = 0; x < values.length; x++) {
            if (x == 0) {
                entries[x] = res.getString(R.string.pref_smart_mark_as_played_disabled);
            } else {
                int v = Integer.parseInt(values[x]);
                if (v < 60) {
                    entries[x] = res.getQuantityString(R.plurals.time_seconds_quantified, v, v);
                } else {
                    v /= 60;
                    entries[x] = res.getQuantityString(R.plurals.time_minutes_quantified, v, v);
                }
            }
        }
        pref.setEntries(entries);
    }

    private void showDebugSegmentsDialog() {
        List<TrimClient.Segment> segs = PlaybackService.debugLastSegments;
        String episode = PlaybackService.debugLastSegmentsEpisode;
        StringBuilder sb = new StringBuilder();
        if (episode != null) {
            sb.append("Episode: ").append(episode).append("\n\n");
        }
        if (segs == null || segs.isEmpty()) {
            sb.append("No segments received yet.");
        } else {
            sb.append(segs.size()).append(" segment(s):\n");
            for (TrimClient.Segment s : segs) {
                sb.append(String.format("  [%s] %.1f – %.1f s\n", s.type, s.start, s.end));
            }
        }
        new AlertDialog.Builder(requireContext())
                .setTitle("TrimBrain Segments")
                .setMessage(sb.toString())
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }
}
