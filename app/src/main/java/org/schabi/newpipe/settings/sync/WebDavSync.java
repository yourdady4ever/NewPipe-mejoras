package org.schabi.newpipe.settings.sync;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import org.schabi.newpipe.NewPipeDatabase;
import org.schabi.newpipe.R;
import org.schabi.newpipe.settings.export.BackupFileLocator;
import org.schabi.newpipe.settings.export.ImportExportManager;
import org.schabi.newpipe.streams.io.StoredFileHelper;
import org.schabi.newpipe.util.ZipHelper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import okhttp3.Credentials;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Synchronizes NewPipe's database and settings (subscriptions, history, playlists, ...) with a
 * WebDAV server, e.g. Nextcloud, ownCloud or any NAS. The backup is the same zip produced by
 * "Export database", so it can also be imported manually on another device.
 *
 * <p>The WebDAV credentials are never included in the uploaded backup and are preserved when
 * restoring one.</p>
 */
public final class WebDavSync {
    public static final String BACKUP_FILE_NAME = "NewPipe-sync.zip";
    private static final String WORK_NAME = "webdav_auto_upload";
    private static final MediaType ZIP = MediaType.get("application/zip");

    private WebDavSync() {
    }

    private static SharedPreferences prefs(@NonNull final Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context);
    }

    @NonNull
    private static String getString(@NonNull final Context context, final int keyRes) {
        final String value = prefs(context).getString(context.getString(keyRes), "");
        return value == null ? "" : value.trim();
    }

    public static boolean isConfigured(@NonNull final Context context) {
        return !getString(context, R.string.webdav_url_key).isEmpty();
    }

    /**
     * @param context context
     * @return the url of the backup file on the server
     * @throws IOException if the server url is not valid
     */
    @NonNull
    static String getBackupUrl(@NonNull final Context context) throws IOException {
        String folder = getString(context, R.string.webdav_url_key);
        // Android blocks unencrypted http:// for this app, and credentials must not be sent in
        // clear text anyway
        if (!folder.startsWith("https://")) {
            throw new IOException(context.getString(R.string.webdav_invalid_url));
        }
        if (!folder.endsWith("/")) {
            folder += "/";
        }
        return folder + BACKUP_FILE_NAME;
    }

    @NonNull
    private static OkHttpClient client() {
        return new OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .writeTimeout(120, TimeUnit.SECONDS)
                .build();
    }

    @NonNull
    private static Request.Builder authorized(@NonNull final Context context,
                                              @NonNull final String url) {
        final Request.Builder builder = new Request.Builder().url(url);
        final String user = getString(context, R.string.webdav_user_key);
        final String password = prefs(context).getString(
                context.getString(R.string.webdav_password_key), "");
        if (!user.isEmpty()) {
            builder.header("Authorization",
                    Credentials.basic(user, password == null ? "" : password));
        }
        return builder;
    }

    /**
     * Checks that the server is reachable and the credentials are accepted.
     *
     * @param context context
     * @throws IOException with a human readable message on failure
     */
    public static void testConnection(@NonNull final Context context) throws IOException {
        final String backupUrl = getBackupUrl(context);
        final String folderUrl = backupUrl.substring(0, backupUrl.length()
                - BACKUP_FILE_NAME.length());
        final Request request = authorized(context, folderUrl)
                .method("PROPFIND", RequestBody.create(new byte[0], null))
                .header("Depth", "0")
                .build();
        try (Response response = client().newCall(request).execute()) {
            if (response.code() == 404) {
                createFolder(context, folderUrl);
            } else if (!response.isSuccessful()) {
                throw httpError(context, response.code());
            }
        }
    }

    private static void createFolder(@NonNull final Context context,
                                     @NonNull final String folderUrl) throws IOException {
        final Request request = authorized(context, folderUrl)
                .method("MKCOL", null)
                .build();
        try (Response response = client().newCall(request).execute()) {
            // 405 means the folder already exists
            if (!response.isSuccessful() && response.code() != 405) {
                throw httpError(context, response.code());
            }
        }
    }

    @NonNull
    private static IOException httpError(@NonNull final Context context, final int code) {
        if (code == 401 || code == 403) {
            return new IOException(context.getString(R.string.webdav_auth_error));
        }
        return new IOException(context.getString(R.string.webdav_http_error, code));
    }

    /**
     * Exports the database and settings and uploads them to the server. Blocking: call it from a
     * background thread.
     *
     * @param context context
     * @throws Exception on failure
     */
    public static void upload(@NonNull final Context context) throws Exception {
        final String backupUrl = getBackupUrl(context);
        final File zip = new File(context.getCacheDir(), BACKUP_FILE_NAME);
        if (zip.exists() && !zip.delete()) {
            throw new IOException("Could not delete old temporary backup");
        }

        NewPipeDatabase.checkpoint();

        // do not upload the WebDAV credentials
        final SharedPreferences preferences = prefs(context);
        final Set<String> hidden = new HashSet<>(Arrays.asList(
                context.getString(R.string.webdav_url_key),
                context.getString(R.string.webdav_user_key),
                context.getString(R.string.webdav_password_key)));
        final StoredFileHelper file = new StoredFileHelper(context, null,
                Uri.fromFile(zip), "application/zip");
        new ImportExportManager(new BackupFileLocator(context))
                .exportDatabase(new FilteredPreferences(preferences, hidden), file);

        final String folderUrl = backupUrl.substring(0, backupUrl.length()
                - BACKUP_FILE_NAME.length());
        try {
            put(context, backupUrl, zip);
        } catch (final FolderMissingException e) {
            createFolder(context, folderUrl);
            put(context, backupUrl, zip);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            zip.delete();
        }

        preferences.edit().putLong(context.getString(R.string.webdav_last_sync_key),
                System.currentTimeMillis()).apply();
    }

    /**
     * Read-only view of the preferences without some keys, used for the export.
     */
    private static final class FilteredPreferences implements SharedPreferences {
        private final SharedPreferences delegate;
        private final Set<String> hidden;

        FilteredPreferences(final SharedPreferences delegate, final Set<String> hidden) {
            this.delegate = delegate;
            this.hidden = hidden;
        }

        @Override
        public Map<String, ?> getAll() {
            final Map<String, Object> all = new HashMap<>(delegate.getAll());
            all.keySet().removeAll(hidden);
            return all;
        }

        @Override
        public String getString(final String key, final String defValue) {
            return hidden.contains(key) ? defValue : delegate.getString(key, defValue);
        }

        @Override
        public Set<String> getStringSet(final String key, final Set<String> defValues) {
            return delegate.getStringSet(key, defValues);
        }

        @Override
        public int getInt(final String key, final int defValue) {
            return delegate.getInt(key, defValue);
        }

        @Override
        public long getLong(final String key, final long defValue) {
            return delegate.getLong(key, defValue);
        }

        @Override
        public float getFloat(final String key, final float defValue) {
            return delegate.getFloat(key, defValue);
        }

        @Override
        public boolean getBoolean(final String key, final boolean defValue) {
            return delegate.getBoolean(key, defValue);
        }

        @Override
        public boolean contains(final String key) {
            return !hidden.contains(key) && delegate.contains(key);
        }

        @Override
        public Editor edit() {
            return delegate.edit();
        }

        @Override
        public void registerOnSharedPreferenceChangeListener(
                final OnSharedPreferenceChangeListener listener) {
            delegate.registerOnSharedPreferenceChangeListener(listener);
        }

        @Override
        public void unregisterOnSharedPreferenceChangeListener(
                final OnSharedPreferenceChangeListener listener) {
            delegate.unregisterOnSharedPreferenceChangeListener(listener);
        }
    }

    private static final class FolderMissingException extends IOException {
        FolderMissingException() {
            super("Folder missing");
        }
    }

    private static void put(@NonNull final Context context, @NonNull final String url,
                            @NonNull final File zip) throws IOException {
        final Request request = authorized(context, url)
                .put(RequestBody.create(zip, ZIP))
                .build();
        try (Response response = client().newCall(request).execute()) {
            if (response.code() == 404 || response.code() == 409) {
                throw new FolderMissingException();
            } else if (!response.isSuccessful()) {
                throw httpError(context, response.code());
            }
        }
    }

    /**
     * Downloads the backup from the server and replaces the local database with it. The app must
     * be restarted afterwards. Blocking: call it from a background thread.
     *
     * @param context        context
     * @param importSettings whether to also import the settings contained in the backup
     * @throws Exception on failure
     */
    public static void downloadAndRestore(@NonNull final Context context,
                                          final boolean importSettings) throws Exception {
        final String backupUrl = getBackupUrl(context);
        final File zip = new File(context.getCacheDir(), "download-" + BACKUP_FILE_NAME);

        final Request request = authorized(context, backupUrl).get().build();
        try (Response response = client().newCall(request).execute()) {
            if (response.code() == 404) {
                throw new IOException(context.getString(R.string.webdav_no_backup));
            } else if (!response.isSuccessful()) {
                throw httpError(context, response.code());
            }
            final ResponseBody body = response.body();
            if (body == null) {
                throw new IOException(context.getString(R.string.webdav_no_backup));
            }
            try (InputStream in = body.byteStream();
                 OutputStream out = new FileOutputStream(zip)) {
                final byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
            }
        }

        try {
            final StoredFileHelper file = new StoredFileHelper(context, null,
                    Uri.fromFile(zip), "application/zip");
            if (!ZipHelper.isValidZipFile(file)) {
                throw new IOException(context.getString(R.string.no_valid_zip_file));
            }
            final ImportExportManager manager =
                    new ImportExportManager(new BackupFileLocator(context));
            manager.ensureDbDirectoryExists();
            if (!manager.extractDb(file)) {
                throw new IOException(context.getString(R.string.could_not_import_all_files));
            }

            if (importSettings && manager.exportHasJsonPrefs(file)) {
                final SharedPreferences preferences = prefs(context);
                // keep this device's WebDAV configuration
                final String urlKey = context.getString(R.string.webdav_url_key);
                final String userKey = context.getString(R.string.webdav_user_key);
                final String passwordKey = context.getString(R.string.webdav_password_key);
                final String autoKey = context.getString(R.string.webdav_auto_upload_key);
                final String url = preferences.getString(urlKey, "");
                final String user = preferences.getString(userKey, "");
                final String password = preferences.getString(passwordKey, "");
                final boolean auto = preferences.getBoolean(autoKey, false);
                manager.loadJsonPrefs(file, preferences);
                preferences.edit()
                        .putString(urlKey, url)
                        .putString(userKey, user)
                        .putString(passwordKey, password)
                        .putBoolean(autoKey, auto)
                        .commit();
            }
            prefs(context).edit().putLong(context.getString(R.string.webdav_last_sync_key),
                    System.currentTimeMillis()).commit();
        } finally {
            //noinspection ResultOfMethodCallIgnored
            zip.delete();
        }
    }

    /**
     * Schedules or cancels the daily automatic upload, according to the preference.
     *
     * @param context context
     */
    public static void updateAutoUpload(@NonNull final Context context) {
        final WorkManager workManager = WorkManager.getInstance(context);
        final boolean enabled = prefs(context).getBoolean(
                context.getString(R.string.webdav_auto_upload_key), false);
        if (enabled && isConfigured(context)) {
            final PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
                    WebDavUploadWorker.class, 1, TimeUnit.DAYS)
                    .setConstraints(new Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.UNMETERED)
                            .setRequiresBatteryNotLow(true)
                            .build())
                    .build();
            workManager.enqueueUniquePeriodicWork(WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE, request);
        } else {
            workManager.cancelUniqueWork(WORK_NAME);
        }
    }
}
