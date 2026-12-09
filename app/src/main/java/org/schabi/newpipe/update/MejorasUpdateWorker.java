package org.schabi.newpipe.update;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/**
 * Daily check for a new version on GitHub.
 */
public class MejorasUpdateWorker extends Worker {
    private static final String TAG = "MejorasUpdateWorker";

    public MejorasUpdateWorker(@NonNull final Context context,
                               @NonNull final WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        if (!MejorasUpdater.isAutoUpdateEnabled(getApplicationContext())) {
            return Result.success();
        }
        try {
            final MejorasUpdater.Release release =
                    MejorasUpdater.checkAndInstall(getApplicationContext(), false);
            Log.i(TAG, release == null ? "Up to date" : "Installing " + release.name);
            return Result.success();
        } catch (final Exception e) {
            Log.w(TAG, "Update check failed", e);
            return getRunAttemptCount() < 2 ? Result.retry() : Result.success();
        }
    }
}
