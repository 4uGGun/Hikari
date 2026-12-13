@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.shorts

import android.content.Context
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRendererCapabilitiesList
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.PlaybackLooperProvider
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.preload.PreloadException
import androidx.media3.exoplayer.source.preload.PreloadMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Each clipped source can fill its own sample queues, even while another server is stalled. */
internal class ShortsPreloader(context: Context, renderers: RenderersFactory) {
    private val provider = PlaybackLooperProvider()
    private val playback = Handler(provider.obtainLooper())
    private val main = Handler(context.mainLooper)
    private val meter = DefaultBandwidthMeter.getSingletonInstance(context)
    private val limits = DefaultLoadControl.Builder()
        .setBufferDurationsMs(10_000, 20_000, 750, 2_000)
        .setPlayerTargetBufferBytes(PlayerId.PRELOAD.name, 48 * 1024 * 1024)
        .build()
    private val capabilities = DefaultRendererCapabilitiesList.Factory(renderers).createRendererCapabilitiesList()
    private val selector = DefaultTrackSelector(context).apply {
        init({ onParametersActivated(it) }, meter)
        setParameters(buildUponParameters().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).setPreferredAudioLanguage("ru"))
    }
    private val pending = mutableMapOf<Int, PreloadMediaSource>()
    private val attached = mutableMapOf<ExoPlayer, PreloadMediaSource>()
    private val control = object : PreloadMediaSource.PreloadControl {
        override fun onSourcePrepared(mediaSource: PreloadMediaSource) = true
        override fun onTracksSelected(mediaSource: PreloadMediaSource) = true
        override fun onContinueLoadingRequested(mediaSource: PreloadMediaSource, bufferedDurationUs: Long) =
            bufferedDurationUs < 10_000_000L
        override fun onUsedByPlayer(mediaSource: PreloadMediaSource) = Unit
        override fun onPreloadError(error: PreloadException, mediaSource: PreloadMediaSource) {
            // Discard only this failed copy. Selection will create a fresh source.
            main.post {
                val entry = pending.entries.firstOrNull { it.value === mediaSource }
                if (entry != null) discard(entry.key)
            }
        }
    }
    private val factory = PreloadMediaSource.Factory(
        DefaultMediaSourceFactory(context), control, selector, meter,
        capabilities.rendererCapabilities, limits, playback.looper,
    )

    fun buildPlayer(builder: ExoPlayer.Builder): ExoPlayer = builder
        .setPlaybackLooperProvider(provider)
        .setBandwidthMeter(meter)
        .setLoadControl(limits)
        .build()

    fun enqueue(index: Int, positionMs: Long, source: () -> MediaSource?) {
        if (index in pending) return
        val wrapped = factory.createMediaSource(source() ?: return)
        pending[index] = wrapped
        wrapped.preload(positionMs * 1_000L)
    }

    /** The player takes the same period and buffered samples, including partially loaded ones. */
    fun attach(player: ExoPlayer, index: Int, positionMs: Long, fallback: () -> MediaSource?): Boolean {
        val buffered = pending.remove(index)
        val source = buffered ?: fallback() ?: return false
        player.setMediaSource(source, positionMs)
        player.prepare()
        detach(player)
        if (buffered != null) attached[player] = buffered
        return true
    }

    fun detach(player: ExoPlayer) {
        attached.remove(player)?.releasePreloadMediaSource()
    }

    fun discard(index: Int) {
        pending.remove(index)?.releasePreloadMediaSource()
    }

    fun retain(range: Iterable<Int>) {
        pending.keys.filter { it !in range }.forEach(::discard)
    }

    fun release() {
        retain(IntRange.EMPTY)
        attached.keys.toList().forEach(::detach)
        playback.post {
            capabilities.release()
            selector.release()
            provider.releaseLooper()
        }
    }

    /** Manifests usually provide duration directly. Progressive files need an extractor, never a decoder. */
    suspend fun probeDuration(source: MediaSource): Long? = withTimeoutOrNull(18_000L) {
        var timeline = Timeline.EMPTY
        val caller = MediaSource.MediaSourceCaller { _, updated -> timeline = updated }
        var period: MediaPeriod? = null
        val window = Timeline.Window()
        val loading = LoadingInfo.Builder().setPlaybackPositionUs(0L).build()
        val callback = object : MediaPeriod.Callback {
            override fun onPrepared(mediaPeriod: MediaPeriod) = Unit
            override fun onContinueLoadingRequested(source: MediaPeriod) {
                if (source === period) source.continueLoading(loading)
            }
        }
        try {
            source.prepareSource(caller, PlayerId.UNSET, meter)
            while (!window.isSeekable || window.durationMs <= 0L) {
                source.maybeThrowSourceInfoRefreshError()
                period?.maybeThrowPrepareError()
                val info = timeline
                if (!info.isEmpty) {
                    info.getWindow(0, window)
                    if (window.durationMs > 0 && window.isSeekable) break
                    if (period == null && info.periodCount > 0) {
                        val id = MediaSource.MediaPeriodId(info.getUidOfPeriod(0))
                        period = source.createPeriod(id, DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), 0L)
                        period.prepare(callback, 0L)
                    }
                }
                delay(40)
            }
            window.durationMs
        } finally {
            val opened = period
            period = null
            if (opened != null) source.releasePeriod(opened)
            source.releaseSource(caller)
        }
    }
}
