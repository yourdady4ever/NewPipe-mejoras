package org.schabi.newpipe.player.sponsorblock;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;

import org.schabi.newpipe.DownloaderImpl;
import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.stream.StreamInfo;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;

/**
 * Fetches segments to skip (sponsors, self promotion, ...) from the SponsorBlock community
 * database. The privacy preserving hash-prefix API is used: only the first 4 characters of the
 * SHA-256 hash of the video id are sent, so the server can't know which video is being watched.
 */
public final class SponsorBlockHelper {
    private static final String TAG = SponsorBlockHelper.class.getSimpleName();
    private static final String API_URL = "https://sponsor.ajay.app/api/skipSegments/";

    private SponsorBlockHelper() {
    }

    public static final class Segment {
        public final String uuid;
        public final String category;
        public final long startMs;
        public final long endMs;

        Segment(final String uuid, final String category, final long startMs, final long endMs) {
            this.uuid = uuid;
            this.category = category;
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    private static SharedPreferences prefs(@NonNull final Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context);
    }

    public static boolean isEnabled(@NonNull final Context context) {
        return prefs(context).getBoolean(
                context.getString(R.string.sponsorblock_enabled_key), true);
    }

    public static boolean isNotifyEnabled(@NonNull final Context context) {
        return prefs(context).getBoolean(
                context.getString(R.string.sponsorblock_notify_key), true);
    }

    @NonNull
    public static Set<String> getCategories(@NonNull final Context context) {
        final Set<String> defaults = new HashSet<>(Arrays.asList(context.getResources()
                .getStringArray(R.array.sponsorblock_categories_default)));
        final Set<String> selected = prefs(context).getStringSet(
                context.getString(R.string.sponsorblock_categories_key), defaults);
        return selected == null ? defaults : selected;
    }

    /**
     * @param context  context used to get the localized names
     * @param category a SponsorBlock category id
     * @return the localized name of the category
     */
    @NonNull
    public static String getCategoryName(@NonNull final Context context,
                                         @NonNull final String category) {
        final String[] values = context.getResources()
                .getStringArray(R.array.sponsorblock_categories_values);
        final String[] names = context.getResources()
                .getStringArray(R.array.sponsorblock_categories_names);
        for (int i = 0; i < values.length && i < names.length; i++) {
            if (values[i].equals(category)) {
                return names[i];
            }
        }
        return category;
    }

    /**
     * @param context context
     * @param info    the stream
     * @return the segments to skip for the stream, sorted by start; empty if SponsorBlock is
     * disabled, the stream is not a YouTube video or anything fails
     */
    @NonNull
    public static Single<List<Segment>> getSegments(@NonNull final Context context,
                                                    @NonNull final StreamInfo info) {
        if (!isEnabled(context)
                || info.getServiceId() != ServiceList.YouTube.getServiceId()) {
            return Single.just(Collections.emptyList());
        }
        final Set<String> categories = getCategories(context);
        if (categories.isEmpty()) {
            return Single.just(Collections.emptyList());
        }
        final String videoId = info.getId();
        return Single.fromCallable(() -> fetchSegments(videoId, categories))
                .subscribeOn(Schedulers.io())
                .onErrorReturn(throwable -> {
                    Log.w(TAG, "Could not fetch SponsorBlock segments", throwable);
                    return Collections.emptyList();
                });
    }

    @NonNull
    private static List<Segment> fetchSegments(@NonNull final String videoId,
                                               @NonNull final Set<String> categories)
            throws Exception {
        final JsonArray categoriesJson = new JsonArray();
        categoriesJson.addAll(categories);
        final String url = API_URL + sha256(videoId).substring(0, 4)
                + "?categories=" + URLEncoder.encode(
                        com.grack.nanojson.JsonWriter.string(categoriesJson),
                        StandardCharsets.UTF_8.name())
                + "&actionType=skip";

        final Response response = DownloaderImpl.getInstance().get(url);
        if (response.responseCode() != 200) {
            return Collections.emptyList(); // 404 means there are no segments
        }

        final List<Segment> segments = new ArrayList<>();
        final JsonArray videos = JsonParser.array().from(response.responseBody());
        for (final Object videoObj : videos) {
            if (!(videoObj instanceof JsonObject)) {
                continue;
            }
            final JsonObject video = (JsonObject) videoObj;
            if (!videoId.equals(video.getString("videoID"))) {
                continue;
            }
            for (final Object segmentObj : video.getArray("segments")) {
                if (!(segmentObj instanceof JsonObject)) {
                    continue;
                }
                final JsonObject segment = (JsonObject) segmentObj;
                final JsonArray times = segment.getArray("segment");
                if (times == null || times.size() < 2) {
                    continue;
                }
                final long start = (long) (times.getDouble(0) * 1000);
                final long end = (long) (times.getDouble(1) * 1000);
                if (end - start < 500) {
                    continue;
                }
                segments.add(new Segment(segment.getString("UUID", ""),
                        segment.getString("category", ""), start, end));
            }
        }
        segments.sort((a, b) -> Long.compare(a.startMs, b.startMs));
        return segments;
    }

    /**
     * @param segments segments sorted by start
     * @param positionMs the current playback position
     * @param skipped uuids of segments that were already skipped once and should not be skipped
     *                again (so the user can seek back to watch them)
     * @return the segment that contains the position, or null
     */
    @Nullable
    public static Segment findSegmentToSkip(@NonNull final List<Segment> segments,
                                            final long positionMs,
                                            @NonNull final Set<String> skipped) {
        for (final Segment segment : segments) {
            if (segment.startMs > positionMs) {
                break;
            }
            // leave a small margin at the end to avoid skipping right before the segment ends
            if (positionMs < segment.endMs - 300 && !skipped.contains(segment.uuid)) {
                return segment;
            }
        }
        return null;
    }

    @NonNull
    static String sha256(@NonNull final String text) throws Exception {
        final byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8));
        final StringBuilder sb = new StringBuilder();
        for (final byte b : hash) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
