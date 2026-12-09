package org.schabi.newpipe.shorts;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.util.image.ImageStrategy;

import java.util.ArrayList;
import java.util.List;

/**
 * Preferences and helpers for the vertical Shorts player.
 */
public final class ShortsHelper {
    private ShortsHelper() {
    }

    private static SharedPreferences prefs(@NonNull final Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context);
    }

    public static boolean isShortsPlayerEnabled(@NonNull final Context context) {
        return prefs(context).getBoolean(
                context.getString(R.string.shorts_player_enabled_key), true);
    }

    public static boolean isLoopEnabled(@NonNull final Context context) {
        return context.getString(R.string.shorts_on_end_loop_key).equals(
                prefs(context).getString(context.getString(R.string.shorts_on_end_key),
                        context.getString(R.string.shorts_on_end_default)));
    }

    public static boolean isEndlessEnabled(@NonNull final Context context) {
        return prefs(context).getBoolean(context.getString(R.string.shorts_endless_key), true);
    }

    public static boolean isStartMutedEnabled(@NonNull final Context context) {
        return prefs(context).getBoolean(
                context.getString(R.string.shorts_start_muted_key), false);
    }

    public static boolean isHideShortsEnabled(@NonNull final Context context) {
        return prefs(context).getBoolean(context.getString(R.string.hide_shorts_key), false);
    }

    /**
     * @param url a stream url
     * @return whether the url is a YouTube Shorts url (e.g. {@code youtube.com/shorts/ID})
     */
    public static boolean isShortsUrl(@Nullable final String url) {
        return url != null && url.contains("/shorts/");
    }

    /**
     * @param item an info item
     * @return whether the item is a Short (vertical, short form content)
     */
    public static boolean isShort(@Nullable final InfoItem item) {
        if (!(item instanceof StreamInfoItem)) {
            return false;
        }
        final StreamInfoItem stream = (StreamInfoItem) item;
        return stream.isShortFormContent() || isShortsUrl(stream.getUrl());
    }

    /**
     * Used to extend the Shorts queue with related items.
     *
     * @param item an info item
     * @return whether the item is a Short, or at least a very short regular video
     */
    public static boolean isShortOrVeryShort(@Nullable final InfoItem item) {
        if (isShort(item)) {
            return true;
        }
        if (!(item instanceof StreamInfoItem)) {
            return false;
        }
        final StreamInfoItem stream = (StreamInfoItem) item;
        return stream.getStreamType() == StreamType.VIDEO_STREAM
                && stream.getDuration() > 0 && stream.getDuration() <= 70;
    }

    /**
     * Removes Shorts from a list of info items if the user chose to hide them.
     *
     * @param context context to read the preference
     * @param items   the items
     * @param <T>     the item type
     * @return the same list if nothing has to be hidden, otherwise a filtered copy
     */
    @NonNull
    public static <T extends InfoItem> List<T> filterShorts(@NonNull final Context context,
                                                            @NonNull final List<T> items) {
        if (!isHideShortsEnabled(context)) {
            return items;
        }
        final List<T> result = new ArrayList<>(items.size());
        for (final T item : items) {
            if (!isShort(item)) {
                result.add(item);
            }
        }
        return result;
    }

    /**
     * Opens the Shorts player with all the Shorts contained in {@code items}, starting from
     * {@code selected}.
     *
     * @param context  context
     * @param items    the list the user tapped on, may contain non-Shorts which are ignored
     * @param selected the Short the user tapped on
     */
    public static void openShortsPlayer(@NonNull final Context context,
                                        @NonNull final List<? extends InfoItem> items,
                                        @NonNull final StreamInfoItem selected) {
        final ArrayList<String> urls = new ArrayList<>();
        final ArrayList<String> titles = new ArrayList<>();
        final ArrayList<String> thumbnails = new ArrayList<>();
        int startIndex = 0;
        for (final InfoItem item : items) {
            if (!isShort(item) && item != selected) {
                continue;
            }
            if (item == selected) {
                startIndex = urls.size();
            }
            urls.add(item.getUrl());
            titles.add(item.getName());
            thumbnails.add(ImageStrategy.choosePreferredImage(item.getThumbnails()));
            if (urls.size() >= 300) {
                break; // keep the intent small
            }
        }
        if (urls.isEmpty()) {
            urls.add(selected.getUrl());
            titles.add(selected.getName());
            thumbnails.add(ImageStrategy.choosePreferredImage(selected.getThumbnails()));
        }
        context.startActivity(ShortsActivity.getIntent(context, selected.getServiceId(),
                urls, titles, thumbnails, startIndex));
    }

    /**
     * Opens the Shorts player with a single Short given by url.
     *
     * @param context   context
     * @param serviceId the service of the stream
     * @param url       the url of the Short
     */
    public static void openShortsPlayer(@NonNull final Context context,
                                        final int serviceId,
                                        @NonNull final String url) {
        final ArrayList<String> urls = new ArrayList<>();
        final ArrayList<String> titles = new ArrayList<>();
        final ArrayList<String> thumbnails = new ArrayList<>();
        urls.add(url);
        titles.add("");
        thumbnails.add(null);
        final Intent intent = ShortsActivity.getIntent(context, serviceId, urls, titles,
                thumbnails, 0);
        context.startActivity(intent);
    }
}
