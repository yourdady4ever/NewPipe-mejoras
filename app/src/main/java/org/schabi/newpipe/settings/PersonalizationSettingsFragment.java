package org.schabi.newpipe.settings;

import android.os.Bundle;
import android.text.InputType;
import android.text.format.DateUtils;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.core.app.ActivityCompat;
import androidx.preference.EditTextPreference;
import androidx.preference.Preference;

import org.schabi.newpipe.BuildConfig;
import org.schabi.newpipe.R;
import org.schabi.newpipe.settings.sync.WebDavSync;
import org.schabi.newpipe.update.MejorasUpdater;
import org.schabi.newpipe.util.Constants;
import org.schabi.newpipe.util.NavigationHelper;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.functions.Action;
import io.reactivex.rxjava3.schedulers.Schedulers;

/**
 * Settings for the vertical Shorts player, SponsorBlock, Return YouTube Dislike, WebDAV sync
 * and the accent color.
 */
public class PersonalizationSettingsFragment extends BasePreferenceFragment {
    private final CompositeDisposable disposables = new CompositeDisposable();
    private boolean working = false;

    @Override
    public void onCreatePreferences(final Bundle savedInstanceState, final String rootKey) {
        addPreferencesFromResourceRegistry();
        setupAccentColor();
        setupWebDav();
        setupUpdates();
    }

    private void setupUpdates() {
        final Preference autoPref = findPreference(getString(R.string.mejoras_auto_update_key));
        if (autoPref != null) {
            autoPref.setOnPreferenceChangeListener((preference, newValue) -> {
                defaultPreferences.edit().putBoolean(
                        getString(R.string.mejoras_auto_update_key), (Boolean) newValue).apply();
                MejorasUpdater.schedule(requireContext());
                return true;
            });
        }
        final Preference checkPref = findPreference(getString(R.string.mejoras_check_update_key));
        if (checkPref == null) {
            return;
        }
        checkPref.setSummary(getString(R.string.mejoras_check_update_summary,
                BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")"));
        checkPref.setOnPreferenceClickListener(preference -> {
            if (working) {
                return true;
            }
            working = true;
            Toast.makeText(requireContext(), R.string.mejoras_update_checking,
                    Toast.LENGTH_SHORT).show();
            final android.content.Context appContext = requireContext().getApplicationContext();
            disposables.add(io.reactivex.rxjava3.core.Single.fromCallable(() -> {
                final MejorasUpdater.Release release =
                        MejorasUpdater.checkAndInstall(appContext, true);
                return release == null ? "" : release.name;
            })
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(name -> {
                        working = false;
                        if (getContext() != null) {
                            Toast.makeText(requireContext(), name.isEmpty()
                                    ? getString(R.string.mejoras_update_none)
                                    : getString(R.string.mejoras_update_installing, name),
                                    Toast.LENGTH_LONG).show();
                        }
                    }, throwable -> {
                        working = false;
                        if (getContext() != null) {
                            Toast.makeText(requireContext(), getString(
                                    R.string.mejoras_update_failed, String.valueOf(
                                            throwable.getMessage())), Toast.LENGTH_LONG).show();
                        }
                    }));
            return true;
        });
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        disposables.dispose();
    }

    private void setupAccentColor() {
        final Preference accentPref = findPreference(getString(R.string.accent_color_key));
        if (accentPref == null) {
            return;
        }
        accentPref.setOnPreferenceChangeListener((preference, newValue) -> {
            final String oldValue = defaultPreferences.getString(
                    getString(R.string.accent_color_key),
                    getString(R.string.accent_color_default));
            if (!oldValue.equals(newValue)) {
                defaultPreferences.edit()
                        .putBoolean(Constants.KEY_THEME_CHANGE, true)
                        .putString(getString(R.string.accent_color_key), newValue.toString())
                        .apply();
                if (getActivity() != null) {
                    ActivityCompat.recreate(getActivity());
                }
            }
            return false; // already saved above
        });
    }

    private void setupWebDav() {
        final EditTextPreference urlPref = findPreference(getString(R.string.webdav_url_key));
        if (urlPref != null) {
            urlPref.setOnBindEditTextListener(editText -> editText.setInputType(
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI));
            urlPref.setSummaryProvider(preference -> {
                final String url = ((EditTextPreference) preference).getText();
                return url == null || url.trim().isEmpty()
                        ? getString(R.string.webdav_url_summary) : url;
            });
            urlPref.setOnPreferenceChangeListener((preference, newValue) -> {
                // the new value is saved after this listener returns
                requireView().post(() -> {
                    if (getContext() != null) {
                        WebDavSync.updateAutoUpload(requireContext());
                    }
                });
                return true;
            });
        }

        final EditTextPreference passwordPref =
                findPreference(getString(R.string.webdav_password_key));
        if (passwordPref != null) {
            passwordPref.setOnBindEditTextListener(editText -> editText.setInputType(
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
            passwordPref.setSummaryProvider(preference -> {
                final String password = ((EditTextPreference) preference).getText();
                return password == null || password.isEmpty()
                        ? null : getString(R.string.webdav_password_set);
            });
        }

        final Preference autoPref = findPreference(getString(R.string.webdav_auto_upload_key));
        if (autoPref != null) {
            autoPref.setOnPreferenceChangeListener((preference, newValue) -> {
                defaultPreferences.edit().putBoolean(
                        getString(R.string.webdav_auto_upload_key), (Boolean) newValue).apply();
                WebDavSync.updateAutoUpload(requireContext());
                return true;
            });
        }

        final Preference testPref = findPreference(getString(R.string.webdav_test_key));
        if (testPref != null) {
            testPref.setOnPreferenceClickListener(preference -> {
                runWebDavAction(() -> WebDavSync.testConnection(requireContext()),
                        R.string.webdav_connection_ok);
                return true;
            });
        }

        final Preference uploadPref = findPreference(getString(R.string.webdav_upload_key));
        if (uploadPref != null) {
            uploadPref.setOnPreferenceClickListener(preference -> {
                runWebDavAction(() -> WebDavSync.upload(requireContext()),
                        R.string.webdav_upload_done);
                return true;
            });
        }

        final Preference downloadPref = findPreference(getString(R.string.webdav_download_key));
        if (downloadPref != null) {
            downloadPref.setOnPreferenceClickListener(preference -> {
                confirmRestore();
                return true;
            });
        }

        updateLastSyncSummary();
    }

    private void updateLastSyncSummary() {
        final Preference testPref = findPreference(getString(R.string.webdav_test_key));
        if (testPref == null) {
            return;
        }
        final long lastSync = defaultPreferences.getLong(
                getString(R.string.webdav_last_sync_key), 0);
        testPref.setSummary(lastSync <= 0 ? getString(R.string.webdav_never_synced)
                : getString(R.string.webdav_last_sync, DateUtils.getRelativeTimeSpanString(
                        lastSync, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)));
    }

    private void confirmRestore() {
        if (!WebDavSync.isConfigured(requireContext())) {
            Toast.makeText(requireContext(), R.string.webdav_not_configured,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        final boolean[] importSettings = {true};
        new AlertDialog.Builder(requireContext())
                // a message would hide the checkbox list, so the question is the title
                .setTitle(R.string.webdav_restore_confirm)
                .setMultiChoiceItems(new CharSequence[]{
                        getString(R.string.webdav_restore_import_settings)},
                        importSettings, (dialog, which, isChecked) ->
                                importSettings[0] = isChecked)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ok, (dialog, which) -> runWebDavAction(
                        () -> WebDavSync.downloadAndRestore(requireContext(),
                                importSettings[0]),
                        0))
                .show();
    }

    /**
     * Runs a blocking WebDAV action in background, showing the result.
     *
     * @param action    the action
     * @param successRes the message to show on success, or 0 to restart the app instead
     */
    private void runWebDavAction(@NonNull final Action action, final int successRes) {
        if (working) {
            return;
        }
        if (!WebDavSync.isConfigured(requireContext())) {
            Toast.makeText(requireContext(), R.string.webdav_not_configured,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        working = true;
        Toast.makeText(requireContext(), R.string.webdav_working, Toast.LENGTH_SHORT).show();
        disposables.add(Completable.fromAction(action)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    working = false;
                    if (getContext() == null) {
                        return;
                    }
                    if (successRes == 0) {
                        NavigationHelper.restartApp(requireActivity());
                    } else {
                        Toast.makeText(requireContext(), successRes, Toast.LENGTH_SHORT).show();
                        updateLastSyncSummary();
                    }
                }, throwable -> {
                    working = false;
                    if (getContext() != null) {
                        final String message = throwable.getMessage() != null
                                ? throwable.getMessage() : throwable.getClass().getSimpleName();
                        new AlertDialog.Builder(requireContext())
                                .setTitle(R.string.general_error)
                                .setMessage(message)
                                .setPositiveButton(R.string.ok, null)
                                .show();
                    }
                }));
    }
}
