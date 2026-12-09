package org.schabi.newpipe.shorts;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.Lifecycle;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.PlaybackParameters;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.audio.AudioAttributes;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.ui.AspectRatioFrameLayout;
import com.google.android.exoplayer2.upstream.DefaultBandwidthMeter;
import com.google.android.exoplayer2.video.VideoSize;

import org.schabi.newpipe.R;
import org.schabi.newpipe.download.DownloadDialog;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.VideoStream;
import org.schabi.newpipe.local.history.HistoryRecordManager;
import org.schabi.newpipe.player.helper.LoadController;
import org.schabi.newpipe.player.helper.PlayerDataSource;
import org.schabi.newpipe.player.resolver.VideoPlaybackResolver;
import org.schabi.newpipe.util.ExtractorHelper;
import org.schabi.newpipe.util.ListHelper;
import org.schabi.newpipe.util.Localization;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.ReturnYouTubeDislike;
import org.schabi.newpipe.util.external_communication.ShareUtils;
import org.schabi.newpipe.util.image.CoilHelper;
import org.schabi.newpipe.util.image.ImageStrategy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/**
 * A full screen, vertically swipeable player for YouTube Shorts (and any other short video).
 * One {@link ExoPlayer} instance is shared between all the pages: when a page is selected the
 * player's video output is moved to that page's {@link TextureView}.
 */
public class ShortsActivity extends AppCompatActivity implements Player.Listener {
    private static final String TAG = ShortsActivity.class.getSimpleName();

    private static final String EXTRA_SERVICE_ID = "shorts_service_id";
    private static final String EXTRA_URLS = "shorts_urls";
    private static final String EXTRA_TITLES = "shorts_titles";
    private static final String EXTRA_THUMBNAILS = "shorts_thumbnails";
    private static final String EXTRA_START_INDEX = "shorts_start_index";
    private static final String STATE_POSITION = "shorts_position";

    private static final Object PAYLOAD_INFO = new Object();
    private static final long PROGRESS_INTERVAL_MS = 200;
    private static final int SEEK_MAX = 1000;

    private int serviceId;
    private final List<ShortItem> items = new ArrayList<>();
    private final Set<String> knownUrls = new HashSet<>();
    private final Map<String, StreamInfo> infos = new HashMap<>();
    private final Map<String, Long> dislikes = new HashMap<>();
    private final Set<String> failedUrls = new HashSet<>();
    private final Set<String> retriedUrls = new HashSet<>();

    // used to keep adding Shorts from the uploader's "Shorts" tab when there are no related ones
    private final Set<String> fetchedChannels = new HashSet<>();
    @Nullable
    private ListLinkHandler channelShortsTab = null;
    @Nullable
    private Page channelShortsNextPage = null;
    private boolean loadingMoreShorts = false;

    private ExoPlayer player;
    private VideoPlaybackResolver resolver;
    private VideoPlaybackResolver prefetchResolver;
    private ViewPager2 pager;
    private ShortsAdapter adapter;

    private int currentPosition = -1;
    private boolean firstFrameRendered = false;
    private boolean userPaused = false;
    private boolean muted = false;
    private boolean seeking = false;
    private boolean loop = true;
    private boolean endless = true;
    private boolean noMoreShortsShown = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final SerialDisposable loadDisposable = new SerialDisposable();
    private HistoryRecordManager historyRecordManager;

    private final Runnable progressUpdater = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            handler.postDelayed(this, PROGRESS_INTERVAL_MS);
        }
    };

    private static final class ShortItem {
        final String url;
        String title;
        String thumbnail;

        ShortItem(final String url, final String title, final String thumbnail) {
            this.url = url;
            this.title = title;
            this.thumbnail = thumbnail;
        }
    }

    @NonNull
    public static Intent getIntent(@NonNull final Context context,
                                   final int serviceId,
                                   @NonNull final ArrayList<String> urls,
                                   @NonNull final ArrayList<String> titles,
                                   @NonNull final ArrayList<String> thumbnails,
                                   final int startIndex) {
        final Intent intent = new Intent(context, ShortsActivity.class)
                .putExtra(EXTRA_SERVICE_ID, serviceId)
                .putStringArrayListExtra(EXTRA_URLS, urls)
                .putStringArrayListExtra(EXTRA_TITLES, titles)
                .putStringArrayListExtra(EXTRA_THUMBNAILS, thumbnails)
                .putExtra(EXTRA_START_INDEX, startIndex);
        if (!(context instanceof android.app.Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        return intent;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Lifecycle
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    protected void onCreate(@Nullable final Bundle savedInstanceState) {
        setTheme(R.style.DarkTheme);
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        setContentView(R.layout.activity_shorts);

        historyRecordManager = new HistoryRecordManager(this);
        loop = ShortsHelper.isLoopEnabled(this);
        endless = ShortsHelper.isEndlessEnabled(this);
        muted = ShortsHelper.isStartMutedEnabled(this);

        if (!readIntent(getIntent())) {
            finish();
            return;
        }

        initPlayer();

        pager = findViewById(R.id.shorts_pager);
        pager.setOrientation(ViewPager2.ORIENTATION_VERTICAL);
        pager.setOffscreenPageLimit(1);
        adapter = new ShortsAdapter();
        pager.setAdapter(adapter);
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(final int position) {
                playAt(position);
            }
        });

        int start = getIntent().getIntExtra(EXTRA_START_INDEX, 0);
        if (savedInstanceState != null) {
            start = savedInstanceState.getInt(STATE_POSITION, start);
        }
        start = Math.max(0, Math.min(start, items.size() - 1));
        pager.setCurrentItem(start, false);
        final int finalStart = start;
        pager.post(() -> {
            if (currentPosition == -1) {
                playAt(finalStart);
            }
        });

        findViewById(R.id.shorts_back).setOnClickListener(v -> finish());
    }

    private boolean readIntent(@NonNull final Intent intent) {
        serviceId = intent.getIntExtra(EXTRA_SERVICE_ID, 0);
        final ArrayList<String> urls = intent.getStringArrayListExtra(EXTRA_URLS);
        final ArrayList<String> titles = intent.getStringArrayListExtra(EXTRA_TITLES);
        final ArrayList<String> thumbnails = intent.getStringArrayListExtra(EXTRA_THUMBNAILS);
        if (urls == null || urls.isEmpty()) {
            return false;
        }
        for (int i = 0; i < urls.size(); i++) {
            final String url = urls.get(i);
            if (url == null || !knownUrls.add(url)) {
                continue;
            }
            items.add(new ShortItem(url,
                    titles != null && i < titles.size() ? titles.get(i) : null,
                    thumbnails != null && i < thumbnails.size() ? thumbnails.get(i) : null));
        }
        return !items.isEmpty();
    }

    private void initPlayer() {
        final PlayerDataSource dataSource = new PlayerDataSource(this,
                new DefaultBandwidthMeter.Builder(this).build());
        resolver = new VideoPlaybackResolver(this, dataSource,
                new VideoPlaybackResolver.QualityResolver() {
                    @Override
                    public int getDefaultResolutionIndex(final List<VideoStream> sortedVideos) {
                        return ListHelper.getDefaultResolutionIndex(ShortsActivity.this,
                                sortedVideos);
                    }

                    @Override
                    public int getOverrideResolutionIndex(final List<VideoStream> sortedVideos,
                                                          final String playbackQuality) {
                        return ListHelper.getResolutionIndex(ShortsActivity.this,
                                sortedVideos, playbackQuality);
                    }
                });

        // a separate resolver for prefetching, since resolving changes the resolver's state
        prefetchResolver = new VideoPlaybackResolver(this, dataSource,
                new VideoPlaybackResolver.QualityResolver() {
                    @Override
                    public int getDefaultResolutionIndex(final List<VideoStream> sortedVideos) {
                        return ListHelper.getDefaultResolutionIndex(ShortsActivity.this,
                                sortedVideos);
                    }

                    @Override
                    public int getOverrideResolutionIndex(final List<VideoStream> sortedVideos,
                                                          final String playbackQuality) {
                        return ListHelper.getResolutionIndex(ShortsActivity.this,
                                sortedVideos, playbackQuality);
                    }
                });

        player = new ExoPlayer.Builder(this)
                // Shorts are small: start as soon as half a second is buffered
                .setLoadControl(new LoadController(500, 1500))
                .setUsePlatformDiagnostics(false)
                .build();
        player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(), true);
        player.setHandleAudioBecomingNoisy(true);
        player.setRepeatMode(loop ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
        player.setVolume(muted ? 0f : 1f);
        player.addListener(this);
    }

    @Override
    protected void onSaveInstanceState(@NonNull final Bundle outState) {
        super.onSaveInstanceState(outState);
        if (currentPosition >= 0) {
            outState.putInt(STATE_POSITION, currentPosition);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (player != null && !userPaused) {
            player.setPlayWhenReady(true);
        }
        handler.removeCallbacks(progressUpdater);
        handler.post(progressUpdater);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (player != null) {
            player.setPlayWhenReady(false);
        }
        handler.removeCallbacks(progressUpdater);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        disposables.dispose();
        loadDisposable.dispose();
        if (player != null) {
            player.removeListener(this);
            player.release();
            player = null;
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Playback
    //////////////////////////////////////////////////////////////////////////*/

    private void playAt(final int position) {
        if (position == currentPosition || position < 0 || position >= items.size()
                || player == null) {
            return;
        }
        currentPosition = position;
        firstFrameRendered = false;
        userPaused = false;
        player.stop();
        player.clearMediaItems();
        player.setPlaybackParameters(PlaybackParameters.DEFAULT);
        attachPlayerToCurrentPage(0);

        final ShortItem item = items.get(position);
        failedUrls.remove(item.url);
        final ShortViewHolder holder = getHolder(position);
        if (holder != null) {
            holder.showLoading();
        }

        loadDisposable.set(loadShort(item.url, false)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(loaded -> onInfoLoaded(position, loaded.info, loaded.source),
                        throwable -> onLoadError(position, throwable)));
    }

    /**
     * Result of {@link #loadShort(String, boolean)}.
     */
    private static final class LoadedShort {
        final StreamInfo info;
        @Nullable
        final MediaSource source;

        LoadedShort(final StreamInfo info, @Nullable final MediaSource source) {
            this.info = info;
            this.source = source;
        }
    }

    /**
     * Loads the stream info and builds the media source in background: both may need network
     * access (e.g. for creating the DASH manifests of YouTube streams).
     *
     * @param url       the url of the Short
     * @param forceLoad whether to bypass the cache
     * @return the loaded info and media source, observed on a background thread
     */
    @NonNull
    private Single<LoadedShort> loadShort(@NonNull final String url, final boolean forceLoad) {
        return ExtractorHelper.getStreamInfo(serviceId, url, forceLoad)
                .subscribeOn(Schedulers.io())
                .observeOn(Schedulers.io())
                .map(info -> new LoadedShort(info, resolver.resolve(info)));
    }

    private void onInfoLoaded(final int position, @NonNull final StreamInfo info,
                              @Nullable final MediaSource source) {
        storeInfo(position, info);
        if (position != currentPosition || player == null) {
            return;
        }

        if (source == null) {
            onLoadError(position, new IllegalStateException("No playable stream"));
            return;
        }
        Log.i(TAG, "Loaded short " + info.getId() + " at position " + position);
        player.setMediaSource(source);
        player.prepare();
        // only start playing if the activity is in foreground (e.g. not behind the lock screen)
        player.setPlayWhenReady(!userPaused && !isFinishing()
                && getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED));

        disposables.add(historyRecordManager.onViewed(info)
                .onErrorComplete()
                .subscribe(ignored -> { }, throwable -> { }));

        prefetch(position + 1);
        prefetch(position + 2);
        prefetch(position + 3);
        maybeExtendQueue(position);
    }

    private void onLoadError(final int position, @NonNull final Throwable throwable) {
        Log.w(TAG, "Could not load short at " + position, throwable);
        if (position >= items.size()) {
            return;
        }
        failedUrls.add(items.get(position).url);
        final ShortViewHolder holder = getHolder(position);
        if (holder != null) {
            holder.showError();
        }
    }

    private void storeInfo(final int position, @NonNull final StreamInfo info) {
        if (position >= items.size()) {
            return;
        }
        final ShortItem item = items.get(position);
        infos.put(item.url, info);
        if (item.title == null || item.title.isEmpty()) {
            item.title = info.getName();
        }
        if (item.thumbnail == null) {
            item.thumbnail = ImageStrategy.choosePreferredImage(info.getThumbnails());
        }
        adapter.notifyItemChanged(position, PAYLOAD_INFO);
        loadDislikes(position, info);
    }

    private void loadDislikes(final int position, @NonNull final StreamInfo info) {
        if (dislikes.containsKey(info.getUrl())) {
            return;
        }
        disposables.add(ReturnYouTubeDislike.getDislikes(this, info.getServiceId(),
                        info.getId())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(count -> {
                    dislikes.put(info.getUrl(), count);
                    if (position < items.size()) {
                        adapter.notifyItemChanged(position, PAYLOAD_INFO);
                    }
                }, throwable -> { }));
    }

    private void prefetch(final int position) {
        if (position >= items.size() || infos.containsKey(items.get(position).url)) {
            return;
        }
        disposables.add(ExtractorHelper.getStreamInfo(serviceId, items.get(position).url, false)
                .subscribeOn(Schedulers.io())
                .observeOn(Schedulers.io())
                .map(info -> {
                    // also create the stream manifests now (they need network requests and are
                    // cached), so that the Short starts right away when swiping to it
                    try {
                        synchronized (prefetchResolver) {
                            prefetchResolver.resolve(info);
                        }
                    } catch (final Exception e) {
                        Log.w(TAG, "Could not prepare short " + info.getId(), e);
                    }
                    return info;
                })
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(info -> storeInfo(position, info), throwable -> { }));
    }

    /**
     * When getting close to the end of the list, add the related Shorts of the current one, so
     * that the user can keep swiping.
     *
     * @param position the position of the Short being played
     */
    private void maybeExtendQueue(final int position) {
        if (!endless || position < items.size() - 3) {
            return;
        }
        final StreamInfo info = infos.get(items.get(position).url);
        if (info == null || info.getRelatedItems() == null) {
            return;
        }

        final List<InfoItem> candidates = new ArrayList<>();
        for (final InfoItem related : info.getRelatedItems()) {
            if (ShortsHelper.isShort(related)) {
                candidates.add(related);
            }
        }
        if (candidates.isEmpty()) {
            for (final InfoItem related : info.getRelatedItems()) {
                if (ShortsHelper.isShortOrVeryShort(related)) {
                    candidates.add(related);
                }
            }
        }

        if (appendShorts(candidates) == 0) {
            loadMoreFromChannel(info);
        }
    }

    /**
     * @param newItems items to add at the end of the queue (non-streams and duplicates are
     *                 skipped)
     * @return how many items were actually added
     */
    private int appendShorts(@NonNull final List<? extends InfoItem> newItems) {
        final int oldSize = items.size();
        for (final InfoItem item : newItems) {
            if (item instanceof StreamInfoItem && knownUrls.add(item.getUrl())) {
                items.add(new ShortItem(item.getUrl(), item.getName(),
                        ImageStrategy.choosePreferredImage(item.getThumbnails())));
            }
        }
        final int added = items.size() - oldSize;
        if (added > 0) {
            noMoreShortsShown = false;
            adapter.notifyItemRangeInserted(oldSize, added);
        }
        return added;
    }

    /**
     * YouTube rarely returns Shorts as related items, so continue with the next page of the
     * uploader's "Shorts" tab.
     *
     * @param info the Short being played
     */
    private void loadMoreFromChannel(@NonNull final StreamInfo info) {
        if (loadingMoreShorts) {
            return;
        }
        if (channelShortsTab != null && Page.isValid(channelShortsNextPage)) {
            loadingMoreShorts = true;
            disposables.add(ExtractorHelper.getMoreChannelTabItems(serviceId, channelShortsTab,
                            channelShortsNextPage)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(page -> {
                        loadingMoreShorts = false;
                        channelShortsNextPage = page.getNextPage();
                        appendShorts(page.getItems());
                    }, throwable -> {
                        loadingMoreShorts = false;
                        channelShortsNextPage = null;
                    }));
            return;
        }

        final String uploaderUrl = info.getUploaderUrl();
        if (uploaderUrl == null || uploaderUrl.isEmpty() || !fetchedChannels.add(uploaderUrl)) {
            return;
        }
        loadingMoreShorts = true;
        final ListLinkHandler[] foundTab = new ListLinkHandler[1];
        disposables.add(ExtractorHelper.getChannelInfo(serviceId, uploaderUrl, false)
                .subscribeOn(Schedulers.io())
                .flatMap(channel -> {
                    for (final ListLinkHandler tab : channel.getTabs()) {
                        if (!tab.getContentFilters().isEmpty() && ChannelTabs.SHORTS.equals(
                                tab.getContentFilters().get(0))) {
                            foundTab[0] = tab;
                            return ExtractorHelper.getChannelTab(serviceId, tab, false);
                        }
                    }
                    return Single.error(new NoSuchElementException("No Shorts tab"));
                })
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(tabInfo -> {
                    loadingMoreShorts = false;
                    channelShortsTab = foundTab[0];
                    channelShortsNextPage = tabInfo.getNextPage();
                    appendShorts(tabInfo.getRelatedItems());
                }, throwable -> {
                    loadingMoreShorts = false;
                    Log.w(TAG, "Could not load the uploader's Shorts", throwable);
                }));
    }

    private void goToNext() {
        if (currentPosition + 1 < items.size()) {
            pager.setCurrentItem(currentPosition + 1, true);
        } else if (!noMoreShortsShown) {
            noMoreShortsShown = true;
            Toast.makeText(this, R.string.shorts_no_more, Toast.LENGTH_SHORT).show();
        }
    }

    private void togglePlayPause() {
        if (player == null) {
            return;
        }
        if (player.getPlaybackState() == Player.STATE_ENDED) {
            player.seekTo(0);
            player.setPlayWhenReady(true);
            userPaused = false;
        } else {
            userPaused = player.getPlayWhenReady();
            player.setPlayWhenReady(!userPaused);
        }
        final ShortViewHolder holder = getHolder(currentPosition);
        if (holder != null) {
            holder.flashPlayPause(!userPaused);
        }
    }

    private void toggleMute() {
        muted = !muted;
        if (player != null) {
            player.setVolume(muted ? 0f : 1f);
        }
        final ShortViewHolder holder = getHolder(currentPosition);
        if (holder != null) {
            holder.updateMuteIcon();
        }
    }

    private void updateProgress() {
        if (player == null || seeking) {
            return;
        }
        final ShortViewHolder holder = getHolder(currentPosition);
        if (holder == null) {
            return;
        }
        final long duration = player.getDuration();
        if (duration > 0 && duration != C.TIME_UNSET) {
            holder.seekBar.setProgress((int) (player.getCurrentPosition() * SEEK_MAX / duration));
        } else {
            holder.seekBar.setProgress(0);
        }
    }

    /**
     * Moves the video output of the player to the page currently shown. The page might not have
     * been laid out yet, in that case retry a few times.
     *
     * @param attempt how many times this was already retried
     */
    private void attachPlayerToCurrentPage(final int attempt) {
        if (player == null) {
            return;
        }
        final ShortViewHolder holder = getHolder(currentPosition);
        if (holder == null) {
            if (attempt < 10) {
                handler.postDelayed(() -> attachPlayerToCurrentPage(attempt + 1), 50);
            }
            return;
        }
        holder.attachPlayer();
    }

    @Nullable
    private ShortViewHolder getHolder(final int position) {
        if (pager == null || position < 0) {
            return null;
        }
        final View child = pager.getChildAt(0);
        if (!(child instanceof RecyclerView)) {
            return null;
        }
        final RecyclerView.ViewHolder holder =
                ((RecyclerView) child).findViewHolderForAdapterPosition(position);
        return holder instanceof ShortViewHolder ? (ShortViewHolder) holder : null;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Player.Listener
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void onVideoSizeChanged(@NonNull final VideoSize videoSize) {
        final ShortViewHolder holder = getHolder(currentPosition);
        if (holder != null) {
            holder.applyVideoSize(videoSize);
        }
    }

    @Override
    public void onRenderedFirstFrame() {
        firstFrameRendered = true;
        final ShortViewHolder holder = getHolder(currentPosition);
        if (holder != null) {
            holder.thumbnail.setVisibility(View.GONE);
        }
    }

    @Override
    public void onPlaybackStateChanged(final int playbackState) {
        final ShortViewHolder holder = getHolder(currentPosition);
        if (holder != null) {
            holder.loading.setVisibility(playbackState == Player.STATE_BUFFERING
                    ? View.VISIBLE : View.GONE);
        }
        if (playbackState == Player.STATE_ENDED && !loop) {
            goToNext();
        }
    }

    @Override
    public void onPlayerError(@NonNull final PlaybackException error) {
        if (currentPosition < 0 || currentPosition >= items.size() || player == null) {
            return;
        }
        final String url = items.get(currentPosition).url;
        if (!retriedUrls.add(url)) {
            onLoadError(currentPosition, error);
            return;
        }
        // stream urls expire or get blocked (e.g. HTTP 403): reload them once, bypassing the cache
        final int position = currentPosition;
        final long resumeAt = Math.max(0, player.getCurrentPosition());
        infos.remove(url);
        loadDisposable.set(loadShort(url, true)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(loaded -> {
                    onInfoLoaded(position, loaded.info, loaded.source);
                    if (position == currentPosition && player != null && resumeAt > 0) {
                        player.seekTo(resumeAt);
                    }
                }, throwable -> onLoadError(position, throwable)));
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Adapter
    //////////////////////////////////////////////////////////////////////////*/

    private final class ShortsAdapter extends RecyclerView.Adapter<ShortViewHolder> {
        @NonNull
        @Override
        public ShortViewHolder onCreateViewHolder(@NonNull final ViewGroup parent,
                                                  final int viewType) {
            return new ShortViewHolder(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_short, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull final ShortViewHolder holder, final int position) {
            holder.bind(position, true);
        }

        @Override
        public void onBindViewHolder(@NonNull final ShortViewHolder holder, final int position,
                                     @NonNull final List<Object> payloads) {
            if (payloads.contains(PAYLOAD_INFO)) {
                holder.bind(position, false);
            } else {
                super.onBindViewHolder(holder, position, payloads);
            }
        }

        @Override
        public void onViewAttachedToWindow(@NonNull final ShortViewHolder holder) {
            super.onViewAttachedToWindow(holder);
            if (holder.getBindingAdapterPosition() == currentPosition) {
                holder.attachPlayer();
            }
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private final class ShortViewHolder extends RecyclerView.ViewHolder {
        final AspectRatioFrameLayout surfaceFrame;
        final TextureView texture;
        final ImageView thumbnail;
        final ImageView playPause;
        final ProgressBar loading;
        final TextView error;
        final View uploaderRow;
        final ImageView uploaderAvatar;
        final TextView uploader;
        final TextView title;
        final TextView views;
        final TextView likes;
        final ImageView dislikeIcon;
        final TextView dislikesText;
        final ImageButton mute;
        final SeekBar seekBar;
        private boolean speedUp = false;

        @SuppressLint("ClickableViewAccessibility")
        ShortViewHolder(@NonNull final View itemView) {
            super(itemView);
            surfaceFrame = itemView.findViewById(R.id.short_surface_frame);
            texture = itemView.findViewById(R.id.short_texture);
            thumbnail = itemView.findViewById(R.id.short_thumbnail);
            playPause = itemView.findViewById(R.id.short_play_pause);
            loading = itemView.findViewById(R.id.short_loading);
            error = itemView.findViewById(R.id.short_error);
            uploaderRow = itemView.findViewById(R.id.short_uploader_row);
            uploaderAvatar = itemView.findViewById(R.id.short_uploader_avatar);
            uploader = itemView.findViewById(R.id.short_uploader);
            title = itemView.findViewById(R.id.short_title);
            views = itemView.findViewById(R.id.short_views);
            likes = itemView.findViewById(R.id.short_likes);
            dislikeIcon = itemView.findViewById(R.id.short_dislike_icon);
            dislikesText = itemView.findViewById(R.id.short_dislikes);
            mute = itemView.findViewById(R.id.short_mute);
            seekBar = itemView.findViewById(R.id.short_seek);
            seekBar.setMax(SEEK_MAX);
            surfaceFrame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);

            final View touchArea = itemView.findViewById(R.id.short_touch_area);
            touchArea.setOnClickListener(v -> togglePlayPause());
            // hold to play at 2x speed, like the official app
            touchArea.setOnLongClickListener(v -> {
                if (player != null && player.isPlaying()) {
                    speedUp = true;
                    player.setPlaybackParameters(new PlaybackParameters(2f));
                }
                return true;
            });
            touchArea.setOnTouchListener((v, event) -> {
                if (speedUp && (event.getAction() == MotionEvent.ACTION_UP
                        || event.getAction() == MotionEvent.ACTION_CANCEL)) {
                    speedUp = false;
                    if (player != null) {
                        player.setPlaybackParameters(PlaybackParameters.DEFAULT);
                    }
                }
                return false;
            });

            mute.setOnClickListener(v -> toggleMute());
            itemView.findViewById(R.id.short_share).setOnClickListener(v -> share());
            itemView.findViewById(R.id.short_download).setOnClickListener(v -> download());
            itemView.findViewById(R.id.short_open_player).setOnClickListener(v ->
                    openInRegularPlayer());
            uploaderRow.setOnClickListener(v -> openChannel());

            seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(final SeekBar bar, final int progress,
                                              final boolean fromUser) {
                }

                @Override
                public void onStartTrackingTouch(final SeekBar bar) {
                    seeking = true;
                }

                @Override
                public void onStopTrackingTouch(final SeekBar bar) {
                    seeking = false;
                    if (player != null && getBindingAdapterPosition() == currentPosition) {
                        final long duration = player.getDuration();
                        if (duration > 0 && duration != C.TIME_UNSET) {
                            player.seekTo(duration * bar.getProgress() / SEEK_MAX);
                        }
                    }
                }
            });
        }

        @Nullable
        private StreamInfo currentInfo() {
            final int position = getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION || position >= items.size()) {
                return null;
            }
            return infos.get(items.get(position).url);
        }

        @Nullable
        private ShortItem currentItem() {
            final int position = getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION || position >= items.size()) {
                return null;
            }
            return items.get(position);
        }

        void bind(final int position, final boolean full) {
            final ShortItem item = items.get(position);
            final StreamInfo info = infos.get(item.url);
            final boolean isCurrent = position == currentPosition;

            if (full) {
                seekBar.setProgress(0);
                playPause.setAlpha(0f);
                thumbnail.setVisibility(isCurrent && firstFrameRendered
                        ? View.GONE : View.VISIBLE);
                CoilHelper.INSTANCE.loadThumbnail(thumbnail, item.thumbnail);
                if (failedUrls.contains(item.url)) {
                    showError();
                } else {
                    error.setVisibility(View.GONE);
                    loading.setVisibility(isCurrent && !firstFrameRendered
                            ? View.VISIBLE : View.GONE);
                }
            }

            title.setText(item.title);
            if (info == null) {
                uploader.setText("");
                views.setVisibility(View.GONE);
                likes.setText("");
                uploaderAvatar.setImageDrawable(null);
            } else {
                uploader.setText(info.getUploaderName());
                CoilHelper.INSTANCE.loadAvatar(uploaderAvatar, info.getUploaderAvatars());
                if (info.getViewCount() >= 0) {
                    views.setVisibility(View.VISIBLE);
                    views.setText(Localization.shortViewCount(ShortsActivity.this,
                            info.getViewCount()));
                } else {
                    views.setVisibility(View.GONE);
                }
                likes.setText(info.getLikeCount() >= 0
                        ? Localization.shortCount(ShortsActivity.this, info.getLikeCount())
                        : "–");
            }

            final boolean rydEnabled = ReturnYouTubeDislike.isEnabled(ShortsActivity.this);
            dislikeIcon.setVisibility(rydEnabled ? View.VISIBLE : View.GONE);
            dislikesText.setVisibility(rydEnabled ? View.VISIBLE : View.GONE);
            final Long dislikeCount = info == null ? null : dislikes.get(info.getUrl());
            dislikesText.setText(dislikeCount == null ? "–"
                    : Localization.shortCount(ShortsActivity.this, dislikeCount));

            updateMuteIcon();
        }

        void attachPlayer() {
            if (player == null) {
                return;
            }
            player.setVideoTextureView(texture);
            final VideoSize size = player.getVideoSize();
            if (size.width > 0 && size.height > 0) {
                applyVideoSize(size);
            }
        }

        void applyVideoSize(@NonNull final VideoSize size) {
            if (size.height > 0) {
                final float ratio = size.width * size.pixelWidthHeightRatio / size.height;
                // vertical videos fill the screen (cropping the sides a bit, like the official
                // app), horizontal ones are shown entirely
                surfaceFrame.setResizeMode(ratio < 1f
                        ? AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        : AspectRatioFrameLayout.RESIZE_MODE_FIT);
                surfaceFrame.setAspectRatio(ratio);
            }
        }

        void showLoading() {
            error.setVisibility(View.GONE);
            loading.setVisibility(View.VISIBLE);
            thumbnail.setVisibility(View.VISIBLE);
        }

        void showError() {
            loading.setVisibility(View.GONE);
            error.setVisibility(View.VISIBLE);
            error.setText(R.string.shorts_loading_error);
        }

        void updateMuteIcon() {
            mute.setImageResource(muted ? R.drawable.ic_volume_off : R.drawable.ic_volume_up);
        }

        void flashPlayPause(final boolean playing) {
            // while paused show "play" (what a tap will do), when resuming briefly show "pause"
            playPause.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play_arrow);
            playPause.animate().cancel();
            playPause.setAlpha(1f);
            if (playing) {
                playPause.animate().alpha(0f).setStartDelay(400).setDuration(300).start();
            }
        }

        private void share() {
            final ShortItem item = currentItem();
            if (item == null) {
                return;
            }
            final StreamInfo info = currentInfo();
            final String name = info != null ? info.getName()
                    : (item.title != null ? item.title : "");
            ShareUtils.shareText(ShortsActivity.this, name, item.url, item.thumbnail);
        }

        private void download() {
            final StreamInfo info = currentInfo();
            if (info == null) {
                return;
            }
            try {
                new DownloadDialog(ShortsActivity.this, info)
                        .show(getSupportFragmentManager(), "downloadDialog");
            } catch (final Exception e) {
                Log.e(TAG, "Could not open download dialog", e);
            }
        }

        private void openInRegularPlayer() {
            final ShortItem item = currentItem();
            if (item == null) {
                return;
            }
            if (player != null) {
                player.setPlayWhenReady(false);
            }
            NavigationHelper.openVideoDetail(ShortsActivity.this, serviceId, item.url,
                    item.title != null ? item.title : "", null, false);
            finish();
        }

        private void openChannel() {
            final StreamInfo info = currentInfo();
            if (info == null || info.getUploaderUrl() == null
                    || info.getUploaderUrl().isEmpty()) {
                return;
            }
            userPaused = true;
            if (player != null) {
                player.setPlayWhenReady(false);
            }
            NavigationHelper.openChannelFragmentUsingIntent(ShortsActivity.this, serviceId,
                    info.getUploaderUrl(), info.getUploaderName());
        }
    }
}
