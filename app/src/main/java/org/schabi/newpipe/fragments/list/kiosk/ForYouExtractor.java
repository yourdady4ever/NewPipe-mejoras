package org.schabi.newpipe.fragments.list.kiosk;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import org.schabi.newpipe.NewPipeDatabase;
import org.schabi.newpipe.database.AppDatabase;
import org.schabi.newpipe.database.feed.model.FeedGroupEntity;
import org.schabi.newpipe.database.stream.StreamStatisticsEntry;
import org.schabi.newpipe.database.stream.StreamWithState;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.kiosk.KioskExtractor;
import org.schabi.newpipe.extractor.kiosk.KioskInfo;
import org.schabi.newpipe.extractor.kiosk.KioskList;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.shorts.ShortsHelper;
import org.schabi.newpipe.util.ExtractorHelper;

import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;

/**
 * A local "For you" page, made on the device without any account: videos related to what was
 * watched recently, mixed with new videos of the subscriptions. Nothing is sent anywhere apart
 * from the normal requests to load the videos.
 */
public final class ForYouExtractor extends KioskExtractor<StreamInfoItem> {
    public static final String KIOSK_ID = "for_you";
    public static final String URL = "newpipe://for_you";
    private static final String TAG = "ForYouExtractor";
    private static final int PAGE_SIZE = 20;
    private static final int RECENT_SEEDS = 6;
    private static final int FAVORITE_SEEDS = 2;
    private static final int RELATED_PER_SEED = 12;
    private static final int SEED_TIMEOUT_SECONDS = 6;
    private static final int MAX_FEED = 40;
    private static final int MAX_ITEMS = 200;

    private final List<StreamInfoItem> items;
    private final String name;

    private ForYouExtractor(final StreamingService service, final String name,
                            final List<StreamInfoItem> items) {
        super(service, new ListLinkHandler(URL, URL, KIOSK_ID, Collections.emptyList(), ""),
                KIOSK_ID);
        this.name = name;
        this.items = items;
    }

    /**
     * Build the page. Blocking: call it in background.
     *
     * @param context   any context
     * @param serviceId the service of the videos
     * @param name      the shown name
     * @param shuffle   whether to change the order of the sources, to see something new
     * @return the extractor holding all the items
     * @throws ExtractionException if the service does not exist
     */
    public static ForYouExtractor build(@NonNull final Context context, final int serviceId,
                                        @NonNull final String name, final boolean shuffle)
            throws ExtractionException {
        final StreamingService service = NewPipe.getService(serviceId);
        final AppDatabase db = NewPipeDatabase.getInstance(context.getApplicationContext());

        // what was watched: the seeds, and also never recommended again
        final Set<String> watched = new HashSet<>();
        final List<StreamStatisticsEntry> history = new ArrayList<>();
        try {
            for (final StreamStatisticsEntry entry
                    : db.streamHistoryDAO().getStatistics().blockingFirst()) {
                if (entry.getStreamEntity().getServiceId() == serviceId) {
                    history.add(entry);
                    watched.add(entry.getStreamEntity().getUrl());
                }
            }
        } catch (final Exception e) {
            Log.w(TAG, "Could not read the history", e);
        }

        final Map<String, Boolean> seeds = new LinkedHashMap<>();
        history.sort((a, b) -> b.getLatestAccessDate().compareTo(a.getLatestAccessDate()));
        for (final StreamStatisticsEntry entry : history) {
            if (seeds.size() >= RECENT_SEEDS) {
                break;
            }
            seeds.put(entry.getStreamEntity().getUrl(), true);
        }
        history.sort((a, b) -> Long.compare(b.getWatchCount(), a.getWatchCount()));
        int favorites = 0;
        for (final StreamStatisticsEntry entry : history) {
            if (favorites >= FAVORITE_SEEDS) {
                break;
            }
            if (seeds.put(entry.getStreamEntity().getUrl(), true) == null) {
                favorites++;
            }
        }

        final List<String> seedUrls = new ArrayList<>(seeds.keySet());
        if (shuffle) {
            Collections.shuffle(seedUrls);
        }

        final List<List<StreamInfoItem>> related = Observable.fromIterable(seedUrls)
                .concatMapEager(url -> ExtractorHelper.getStreamInfo(serviceId, url, false)
                        .subscribeOn(Schedulers.io())
                        // a slow video must not hold back the whole page
                        .timeout(SEED_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        .map(info -> filter(info.getRelatedItems(), watched,
                                RELATED_PER_SEED))
                        .onErrorReturn(throwable -> {
                            Log.w(TAG, "Could not load related items of " + url, throwable);
                            return Collections.emptyList();
                        })
                        .toObservable(), RECENT_SEEDS + FAVORITE_SEEDS, 1)
                .toList()
                .blockingGet();

        final List<StreamInfoItem> feed = new ArrayList<>();
        try {
            final List<InfoItem> feedItems = new ArrayList<>();
            for (final StreamWithState stream : db.feedDAO().getStreams(
                    FeedGroupEntity.GROUP_ALL_ID, false, true, null)
                    .blockingGet(Collections.emptyList())) {
                if (stream.getStream().getServiceId() == serviceId) {
                    feedItems.add(stream.getStream().toStreamInfoItem());
                }
            }
            feed.addAll(filter(feedItems, watched, MAX_FEED));
            if (shuffle) {
                Collections.shuffle(feed);
            }
        } catch (final Exception e) {
            Log.w(TAG, "Could not read the subscriptions feed", e);
        }

        List<StreamInfoItem> result = mix(related, feed);
        if (result.isEmpty()) {
            // nothing watched and no subscriptions yet: show something popular instead
            result = getPopular(service, watched);
        }
        return new ForYouExtractor(service, name, result);
    }

    private static List<StreamInfoItem> filter(@NonNull final List<? extends InfoItem> items,
                                               @NonNull final Set<String> watched,
                                               final int max) {
        final List<StreamInfoItem> result = new ArrayList<>();
        for (final InfoItem item : items) {
            if (result.size() >= max) {
                break;
            }
            if (!(item instanceof StreamInfoItem)) {
                continue;
            }
            final StreamInfoItem stream = (StreamInfoItem) item;
            if (watched.contains(stream.getUrl())
                    || stream.getStreamType() == StreamType.LIVE_STREAM
                    || stream.getStreamType() == StreamType.AUDIO_LIVE_STREAM
                    || ShortsHelper.isShort(stream)) {
                continue; // Shorts have their own shelf
            }
            result.add(stream);
        }
        return result;
    }

    private static List<StreamInfoItem> mix(@NonNull final List<List<StreamInfoItem>> related,
                                            @NonNull final List<StreamInfoItem> feed) {
        final List<StreamInfoItem> result = new ArrayList<>();
        final Set<String> urls = new HashSet<>();
        int feedIndex = 0;
        for (int i = 0; i < RELATED_PER_SEED; i++) {
            for (final List<StreamInfoItem> list : related) {
                if (i < list.size() && urls.add(list.get(i).getUrl())) {
                    result.add(list.get(i));
                }
                // one new video of the subscriptions every three recommendations
                if (result.size() % 3 == 2 && feedIndex < feed.size()
                        && urls.add(feed.get(feedIndex).getUrl())) {
                    result.add(feed.get(feedIndex));
                    feedIndex++;
                }
            }
        }
        while (feedIndex < feed.size()) {
            if (urls.add(feed.get(feedIndex).getUrl())) {
                result.add(feed.get(feedIndex));
            }
            feedIndex++;
        }
        return result.size() > MAX_ITEMS ? new ArrayList<>(result.subList(0, MAX_ITEMS))
                : result;
    }

    private static List<StreamInfoItem> getPopular(@NonNull final StreamingService service,
                                                   @NonNull final Set<String> watched) {
        try {
            final KioskList kioskList = service.getKioskList();
            for (final String id : sortedKioskIds(kioskList)) {
                final String url = kioskList.getListLinkHandlerFactoryByType(id).fromId(id)
                        .getUrl();
                final KioskInfo info = ExtractorHelper.getKioskInfo(service.getServiceId(),
                        url, false).blockingGet();
                final List<StreamInfoItem> items = filter(info.getRelatedItems(), watched,
                        MAX_ITEMS);
                if (!items.isEmpty()) {
                    return items;
                }
            }
        } catch (final Exception e) {
            Log.w(TAG, "Could not load popular videos", e);
        }
        return Collections.emptyList();
    }

    /**
     * The kiosks of a service, with the default one first but the live ones last.
     *
     * @param kioskList the kiosks of the service
     * @return the kiosk ids in a good order for the home page
     */
    public static List<String> sortedKioskIds(@NonNull final KioskList kioskList) {
        final List<String> ids = new ArrayList<>();
        final List<String> live = new ArrayList<>();
        final List<String> all = new ArrayList<>();
        try {
            all.add(kioskList.getDefaultKioskId());
        } catch (final Exception ignored) {
            // no default kiosk
        }
        for (final String id : kioskList.getAvailableKiosks()) {
            if (!all.contains(id)) {
                all.add(id);
            }
        }
        for (final String id : all) {
            if (id.toLowerCase(Locale.ROOT).contains("live")) {
                live.add(id);
            } else {
                ids.add(id);
            }
        }
        ids.addAll(live);
        return ids;
    }

    /**
     * Load the next items.
     *
     * @param extractor the extractor of the current page, may be null after a restore
     * @param page      the page to load
     * @return the items of the page
     */
    public static Single<ListExtractor.InfoItemsPage<StreamInfoItem>> loadMore(
            final ForYouExtractor extractor, final Page page) {
        if (extractor == null) {
            return Single.just(ListExtractor.InfoItemsPage.emptyPage());
        }
        return Single.fromCallable(() -> extractor.getPage(page));
    }

    @Override
    public void onFetchPage(@NonNull final Downloader downloader) {
        // everything is ready already
    }

    @NonNull
    @Override
    public String getName() {
        return name;
    }

    @NonNull
    @Override
    public InfoItemsPage<StreamInfoItem> getInitialPage() {
        return getPageAt(0);
    }

    @Override
    public InfoItemsPage<StreamInfoItem> getPage(final Page page) {
        if (page == null || page.getId() == null) {
            return InfoItemsPage.emptyPage();
        }
        return getPageAt(Integer.parseInt(page.getId()));
    }

    private InfoItemsPage<StreamInfoItem> getPageAt(final int start) {
        final int end = Math.min(items.size(), start + PAGE_SIZE);
        if (start >= end) {
            return InfoItemsPage.emptyPage();
        }
        final Page next = end < items.size() ? new Page(URL, String.valueOf(end)) : null;
        return new InfoItemsPage<>(new ArrayList<>(items.subList(start, end)), next,
                Collections.emptyList());
    }

    /**
     * Get the info of the whole page.
     *
     * @return the info with the first items
     * @throws ExtractionException never, but required by the extractor API
     */
    public KioskInfo toInfo() throws ExtractionException {
        return KioskInfo.getInfo(this);
    }
}
