package org.schabi.newpipe.shorts;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.schabi.newpipe.NewPipeDatabase;
import org.schabi.newpipe.database.subscription.SubscriptionEntity;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.channel.ChannelInfo;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs;
import org.schabi.newpipe.extractor.kiosk.KioskInfo;
import org.schabi.newpipe.extractor.kiosk.KioskList;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.util.ExtractorHelper;

import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;

/**
 * Builds a list of Shorts from the "Shorts" tab of some channels: subscriptions first, then the
 * uploaders of popular videos.
 */
public final class ShortsFeedLoader {
    private static final String TAG = "ShortsFeedLoader";
    private static final int MAX_CHANNELS = 8;
    private static final int MAX_PER_CHANNEL = 10;
    private static final int MAX_SHORTS = 60;
    private static final int CHANNEL_TIMEOUT_SECONDS = 8;

    private ShortsFeedLoader() {
    }

    /**
     * Load Shorts in background.
     *
     * @param context        any context
     * @param serviceId      the service
     * @param extraChannels  more channel urls to use after the subscriptions, or null to take
     *                       them from the default kiosk
     * @param forceLoad      whether to skip the cache
     * @return the Shorts, mixed between channels
     */
    public static Single<List<StreamInfoItem>> load(@NonNull final Context context,
                                                    final int serviceId,
                                                    @Nullable final List<String> extraChannels,
                                                    final boolean forceLoad) {
        final Context appContext = context.getApplicationContext();
        return Single.fromCallable(() -> getChannels(appContext, serviceId, extraChannels))
                .subscribeOn(Schedulers.io())
                .flatMap(channels -> Observable.fromIterable(channels)
                        .concatMapEager(url -> loadChannelShorts(serviceId, url, forceLoad)
                                .toObservable(), MAX_CHANNELS, 1)
                        .toList())
                .map(ShortsFeedLoader::interleave);
    }

    private static List<String> getChannels(final Context context, final int serviceId,
                                            @Nullable final List<String> extraChannels) {
        final Set<String> channels = new LinkedHashSet<>();
        try {
            final List<SubscriptionEntity> subscriptions = new ArrayList<>(
                    NewPipeDatabase.getInstance(context).subscriptionDAO()
                            .listByService(serviceId).blockingFirst());
            Collections.shuffle(subscriptions);
            for (final SubscriptionEntity subscription : subscriptions) {
                if (channels.size() >= MAX_CHANNELS / 2) {
                    break;
                }
                channels.add(subscription.getUrl());
            }
        } catch (final Exception e) {
            Log.w(TAG, "Could not read subscriptions", e);
        }

        List<String> others = extraChannels;
        if (others == null) {
            others = getKioskUploaders(serviceId);
        }
        for (final String url : others) {
            if (channels.size() >= MAX_CHANNELS) {
                break;
            }
            if (url != null && !url.isEmpty()) {
                channels.add(url);
            }
        }
        return new ArrayList<>(channels);
    }

    private static List<String> getKioskUploaders(final int serviceId) {
        final List<String> uploaders = new ArrayList<>();
        try {
            final KioskList kioskList = NewPipe.getService(serviceId).getKioskList();
            final String kioskId = kioskList.getDefaultKioskId();
            final String url = kioskList.getListLinkHandlerFactoryByType(kioskId)
                    .fromId(kioskId).getUrl();
            final KioskInfo info = ExtractorHelper.getKioskInfo(serviceId, url, false)
                    .blockingGet();
            uploaders.addAll(getUploaders(info.getRelatedItems()));
        } catch (final Exception e) {
            Log.w(TAG, "Could not load the default kiosk", e);
        }
        return uploaders;
    }

    /**
     * Get the channels that uploaded some streams.
     *
     * @param items some items
     * @return the unique uploader urls of the streams, in order
     */
    public static List<String> getUploaders(@NonNull final List<? extends InfoItem> items) {
        final Set<String> uploaders = new LinkedHashSet<>();
        for (final InfoItem item : items) {
            if (item instanceof StreamInfoItem) {
                final String url = ((StreamInfoItem) item).getUploaderUrl();
                if (url != null && !url.isEmpty()) {
                    uploaders.add(url);
                }
            }
        }
        return new ArrayList<>(uploaders);
    }

    private static Single<List<StreamInfoItem>> loadChannelShorts(final int serviceId,
                                                                   final String channelUrl,
                                                                   final boolean forceLoad) {
        return ExtractorHelper.getChannelInfo(serviceId, channelUrl, forceLoad)
                .subscribeOn(Schedulers.io())
                .flatMap((ChannelInfo info) -> {
                    for (final ListLinkHandler tab : info.getTabs()) {
                        if (tab.getContentFilters().contains(ChannelTabs.SHORTS)) {
                            return ExtractorHelper.getChannelTab(serviceId, tab, forceLoad)
                                    .map(ShortsFeedLoader::getStreams);
                        }
                    }
                    return Single.just(Collections.<StreamInfoItem>emptyList());
                })
                // a slow channel must not hold back the others
                .timeout(CHANNEL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .onErrorReturn(throwable -> {
                    Log.w(TAG, "Could not load Shorts of " + channelUrl, throwable);
                    return Collections.emptyList();
                });
    }

    private static List<StreamInfoItem> getStreams(final ChannelTabInfo tabInfo) {
        final List<StreamInfoItem> streams = new ArrayList<>();
        for (final InfoItem item : tabInfo.getRelatedItems()) {
            if (item instanceof StreamInfoItem && streams.size() < MAX_PER_CHANNEL) {
                streams.add((StreamInfoItem) item);
            }
        }
        return streams;
    }

    private static List<StreamInfoItem> interleave(final List<List<StreamInfoItem>> lists) {
        final List<StreamInfoItem> result = new ArrayList<>();
        final Set<String> urls = new LinkedHashSet<>();
        for (int i = 0; i < MAX_PER_CHANNEL; i++) {
            for (final List<StreamInfoItem> list : lists) {
                if (i < list.size() && result.size() < MAX_SHORTS
                        && urls.add(list.get(i).getUrl())) {
                    result.add(list.get(i));
                }
            }
        }
        return result;
    }
}
