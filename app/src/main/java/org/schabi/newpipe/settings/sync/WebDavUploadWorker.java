package org.schabi.newpipe.settings.sync;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/**
 * Periodically uploads the backup to the configured WebDAV server.
 */
public class WebDavUploadWorker extends Worker {
    private static final String TAG = WebDavUploadWorker.class.getSimpleName();

    public WebDavUploadWorker(@NonNull final Context context,
                              @NonNull final WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        if (!WebDavSync.isConfigured(getApplicationContext())) {
            return Result.success();
        }
        try {
            WebDavSync.upload(getApplicationContext());
            return Result.success();
        } catch (final Exception e) {
            Log.w(TAG, "Automatic WebDAV upload failed", e);
            return getRunAttemptCount() < 3 ? Result.retry() : Result.failure();
        }
    }
}
