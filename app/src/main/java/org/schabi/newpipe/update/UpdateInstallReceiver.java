package org.schabi.newpipe.update;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.util.Log;
import android.widget.Toast;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.IntentCompat;

import org.schabi.newpipe.R;

/**
 * Receives the result of an update installation. When Android needs a confirmation (the first
 * time), it is shown directly if the user asked for the update, otherwise as a notification.
 */
public class UpdateInstallReceiver extends BroadcastReceiver {
    private static final String TAG = "UpdateInstallReceiver";
    private static final int NOTIFICATION_ID = 0x4d454a;

    @Override
    public void onReceive(final Context context, final Intent intent) {
        final int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        final boolean manual = intent.getBooleanExtra(MejorasUpdater.EXTRA_MANUAL, false);

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            final Intent confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT,
                    Intent.class);
            if (confirm == null) {
                return;
            }
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (manual) {
                try {
                    context.startActivity(confirm);
                    return;
                } catch (final Exception e) {
                    Log.w(TAG, "Could not show the confirmation", e);
                }
            }
            showNotification(context, confirm);
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            Log.i(TAG, "Update installed");
        } else {
            final String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Log.w(TAG, "Update failed: " + status + " " + message);
            if (manual) {
                Toast.makeText(context, context.getString(R.string.mejoras_update_failed,
                        message == null ? "" : message), Toast.LENGTH_LONG).show();
            }
        }
    }

    private static void showNotification(final Context context, final Intent confirm) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        final PendingIntent pendingIntent =
                PendingIntent.getActivity(context, NOTIFICATION_ID, confirm, flags);
        final NotificationCompat.Builder builder = new NotificationCompat.Builder(context,
                context.getString(R.string.app_update_notification_channel_id))
                .setSmallIcon(R.drawable.ic_newpipe_update)
                .setContentTitle(context.getString(R.string.mejoras_update_ready_title))
                .setContentText(context.getString(R.string.mejoras_update_ready_text))
                .setContentIntent(pendingIntent)
                .setAutoCancel(true);
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, builder.build());
        } catch (final SecurityException e) {
            Log.w(TAG, "No permission to show notifications", e);
        }
    }
}
