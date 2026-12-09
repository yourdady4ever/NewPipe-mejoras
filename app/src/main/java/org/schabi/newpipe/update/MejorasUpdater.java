package org.schabi.newpipe.update;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;

import org.schabi.newpipe.BuildConfig;
import org.schabi.newpipe.R;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Updates the app from the releases of its GitHub repository. The APK is installed with the
 * system package installer, which only accepts it if it is signed with the same key as the
 * installed app.
 */
public final class MejorasUpdater {
    public static final String REPO = "yourdady4ever/NewPipe-mejoras";
    private static final String TAG = "MejorasUpdater";
    private static final String LATEST_RELEASE_URL =
            "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String DOWNLOAD_PREFIX =
            "https://github.com/" + REPO + "/releases/download/";
    private static final String WORK_NAME = "mejoras_auto_update";
    static final String EXTRA_MANUAL = "manual";

    private MejorasUpdater() {
    }

    /**
     * A version published on GitHub.
     */
    public static final class Release {
        public final int versionCode;
        public final String name;
        public final String apkUrl;

        Release(final int versionCode, final String name, final String apkUrl) {
            this.versionCode = versionCode;
            this.name = name;
            this.apkUrl = apkUrl;
        }
    }

    private static OkHttpClient client() {
        return new OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build();
    }

    public static boolean isAutoUpdateEnabled(@NonNull final Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(
                context.getString(R.string.mejoras_auto_update_key), true);
    }

    /**
     * Schedule or cancel the daily check, following the setting.
     *
     * @param context any context
     */
    public static void schedule(@NonNull final Context context) {
        final WorkManager workManager = WorkManager.getInstance(context);
        if (!isAutoUpdateEnabled(context)) {
            workManager.cancelUniqueWork(WORK_NAME);
            return;
        }
        final PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
                MejorasUpdateWorker.class, 1, TimeUnit.DAYS)
                .setConstraints(new Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true)
                        .build())
                .build();
        workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP,
                request);
    }

    /**
     * Get the latest published version. Blocking.
     *
     * @return the latest release, or null if there is none with an APK
     * @throws IOException if it could not be loaded
     */
    @Nullable
    public static Release getLatestRelease() throws IOException {
        final Request request = new Request.Builder()
                .url(LATEST_RELEASE_URL)
                .header("Accept", "application/vnd.github+json")
                .build();
        try (Response response = client().newCall(request).execute()) {
            if (response.code() == 404) {
                return null; // nothing published yet
            }
            final ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null) {
                throw new IOException("GitHub answered " + response.code());
            }
            final JsonObject json = JsonParser.object().from(body.string());
            final String tag = json.getString("tag_name", "");
            final int versionCode;
            try {
                versionCode = Integer.parseInt(tag.replaceAll("[^0-9]", ""));
            } catch (final NumberFormatException e) {
                return null;
            }
            final JsonArray assets = json.getArray("assets");
            for (int i = 0; i < assets.size(); i++) {
                final String url = assets.getObject(i).getString("browser_download_url", "");
                // only APKs of this repository
                if (url.startsWith(DOWNLOAD_PREFIX) && url.endsWith(".apk")) {
                    return new Release(versionCode, json.getString("name", tag), url);
                }
            }
            return null;
        } catch (final com.grack.nanojson.JsonParserException e) {
            throw new IOException("Invalid answer from GitHub", e);
        }
    }

    public static boolean isNewer(@NonNull final Release release) {
        return release.versionCode > BuildConfig.VERSION_CODE;
    }

    /**
     * Download the APK and give it to the system installer. Blocking.
     *
     * @param context any context
     * @param release the version to install
     * @param manual  whether the user asked for it, so the confirmation can be shown directly
     * @throws IOException if the download or the installation could not start
     */
    public static void downloadAndInstall(@NonNull final Context context,
                                          @NonNull final Release release,
                                          final boolean manual) throws IOException {
        final File dir = new File(context.getCacheDir(), "update");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("Could not create " + dir);
        }
        final File apk = new File(dir, "NewPipe-mejoras.apk");
        final Request request = new Request.Builder().url(release.apkUrl).build();
        try (Response response = client().newCall(request).execute()) {
            final ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null) {
                throw new IOException("Download failed: " + response.code());
            }
            try (InputStream in = body.byteStream();
                 OutputStream out = new java.io.FileOutputStream(apk)) {
                final byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
            }
        }

        // never give the installer something that is not this app
        final PackageInfo info = context.getPackageManager()
                .getPackageArchiveInfo(apk.getAbsolutePath(), 0);
        if (info == null || !context.getPackageName().equals(info.packageName)) {
            //noinspection ResultOfMethodCallIgnored
            apk.delete();
            throw new IOException("The downloaded file is not an update of this app");
        }

        install(context, apk, manual);
    }

    private static void install(@NonNull final Context context, @NonNull final File apk,
                                final boolean manual) throws IOException {
        final PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        final PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // after the first update the app is its own installer and needs no confirmation
            params.setRequireUserAction(
                    PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        final int sessionId = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(sessionId)) {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                final byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                session.fsync(out);
            }
            final Intent intent = new Intent(context, UpdateInstallReceiver.class)
                    .putExtra(EXTRA_MANUAL, manual);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                flags |= PendingIntent.FLAG_MUTABLE; // the installer adds the status
            }
            final PendingIntent pendingIntent =
                    PendingIntent.getBroadcast(context, sessionId, intent, flags);
            session.commit(pendingIntent.getIntentSender());
            Log.i(TAG, "Update session " + sessionId + " committed");
        }
    }

    /**
     * Check and install if there is something new. Blocking.
     *
     * @param context any context
     * @param manual  whether the user asked for it
     * @return the release that is being installed, or null if already up to date
     * @throws IOException if anything failed
     */
    @Nullable
    public static Release checkAndInstall(@NonNull final Context context, final boolean manual)
            throws IOException {
        final Release release = getLatestRelease();
        if (release == null || !isNewer(release)) {
            return null;
        }
        downloadAndInstall(context, release, manual);
        return release;
    }
}
