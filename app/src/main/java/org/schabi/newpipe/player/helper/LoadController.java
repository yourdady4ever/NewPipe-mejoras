package org.schabi.newpipe.player.helper;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.DefaultLoadControl;
import com.google.android.exoplayer2.upstream.DefaultAllocator;

public class LoadController extends DefaultLoadControl {

    public static final String TAG = "LoadController";
    /** Start playing once this much is buffered (ExoPlayer waits 2.5 s by default). */
    public static final int FAST_START_BUFFER_MS = 1000;
    /** After running out of buffer, wait for this much (ExoPlayer waits 5 s by default). */
    public static final int FAST_REBUFFER_MS = 2000;

    private boolean preloadingEnabled = true;

    public LoadController() {
        this(FAST_START_BUFFER_MS, FAST_REBUFFER_MS);
    }

    /**
     * Load control that starts playback as soon as a little has been buffered.
     *
     * @param bufferForPlaybackMs              buffer needed to start playing
     * @param bufferForPlaybackAfterRebufferMs buffer needed to resume after running out
     */
    public LoadController(final int bufferForPlaybackMs,
                          final int bufferForPlaybackAfterRebufferMs) {
        super(new DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
                DEFAULT_MIN_BUFFER_MS,
                DEFAULT_MAX_BUFFER_MS,
                bufferForPlaybackMs,
                bufferForPlaybackAfterRebufferMs,
                DEFAULT_TARGET_BUFFER_BYTES,
                DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS,
                DEFAULT_BACK_BUFFER_DURATION_MS,
                DEFAULT_RETAIN_BACK_BUFFER_FROM_KEYFRAME);
    }

    @Override
    public void onPrepared() {
        preloadingEnabled = true;
        super.onPrepared();
    }

    @Override
    public void onStopped() {
        preloadingEnabled = true;
        super.onStopped();
    }

    @Override
    public void onReleased() {
        preloadingEnabled = true;
        super.onReleased();
    }

    @Override
    public boolean shouldContinueLoading(final long playbackPositionUs,
                                         final long bufferedDurationUs,
                                         final float playbackSpeed) {
        if (!preloadingEnabled) {
            return false;
        }
        return super.shouldContinueLoading(
                playbackPositionUs, bufferedDurationUs, playbackSpeed);
    }

    public void disablePreloadingOfCurrentTrack() {
        preloadingEnabled = false;
    }
}
