package org.schabi.newpipe.util;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;

import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;

import org.schabi.newpipe.DownloaderImpl;
import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.downloader.Response;

import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.schedulers.Schedulers;

/**
 * Estimated dislike counts from the Return YouTube Dislike project
 * (<a href="https://returnyoutubedislike.com">returnyoutubedislike.com</a>), since YouTube hides
 * them.
 */
public final class ReturnYouTubeDislike {
    private static final String TAG = ReturnYouTubeDislike.class.getSimpleName();
    private static final String API_URL = "https://returnyoutubedislikeapi.com/votes?videoId=";

    private ReturnYouTubeDislike() {
    }

    public static boolean isEnabled(@NonNull final Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(
                context.getString(R.string.ryd_enabled_key), true);
    }

    /**
     * @param context   context
     * @param serviceId the service of the stream, only YouTube is supported
     * @param videoId   the YouTube video id
     * @return the estimated dislike count, or empty if disabled, unsupported or on error
     */
    @NonNull
    public static Maybe<Long> getDislikes(@NonNull final Context context,
                                          final int serviceId,
                                          @NonNull final String videoId) {
        if (!isEnabled(context) || serviceId != ServiceList.YouTube.getServiceId()) {
            return Maybe.empty();
        }
        return Maybe.fromCallable(() -> {
            final Response response = DownloaderImpl.getInstance().get(API_URL + videoId);
            if (response.responseCode() != 200) {
                return null;
            }
            final JsonObject json = JsonParser.object().from(response.responseBody());
            final long dislikes = json.getLong("dislikes", -1);
            return dislikes < 0 ? null : dislikes;
        })
                .subscribeOn(Schedulers.io())
                .doOnError(throwable -> Log.w(TAG, "Could not fetch dislikes", throwable))
                .onErrorComplete();
    }
}
