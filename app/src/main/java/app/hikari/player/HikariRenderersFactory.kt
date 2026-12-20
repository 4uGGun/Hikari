// Media3's player API is marked @UnstableApi: this file uses it knowingly, without passing the
// requirement on to its callers. Kotlin's own @OptIn does not apply to a Java marker like this one.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.player

import android.content.Context
import android.os.Handler
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer

/** Order for a newly prepared, exact selected stream. Format/DRM capabilities still decide eligibility. */
internal enum class HikariDecoderPreference { FFMPEG_FIRST, PLATFORM_FIRST, PLATFORM_ONLY }

internal fun <T> MutableList<T>.addHikariFfmpegRenderer(
    firstOfType: Int, preference: HikariDecoderPreference, available: Boolean,
    isAlreadyPresent: (T) -> Boolean, create: () -> T,
) {
    if (!available || preference == HikariDecoderPreference.PLATFORM_ONLY || any(isAlreadyPresent)) return
    if (preference == HikariDecoderPreference.FFMPEG_FIRST) add(firstOfType, create()) else add(create())
}

/**
 * Prefer the bundled FFmpeg renderers for clear audio and video they advertise as supported.
 * Keep platform renderers for unsupported formats and protected playback. This controls only
 * viewing; detached thumbnail and synchronization readers have independent bounded strategies.
 */
class HikariRenderersFactory internal constructor(
    context: Context, private val playbackPcmTape: PlaybackPcmTape? = null,
    internal val videoPreference: HikariDecoderPreference = HikariDecoderPreference.FFMPEG_FIRST,
    internal val audioPreference: HikariDecoderPreference = HikariDecoderPreference.FFMPEG_FIRST,
) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? {
        val delegate = super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams) ?: return null
        return playbackPcmTape?.let { PlaybackPcmSink(delegate, it) } ?: delegate
    }

    /**
     * Video types the phone's decoders are not offered any more: one of them took this video and failed (a phone may
     * claim 10-bit H.264 and fail on it), so FFmpeg plays it. Cleared for the next video.
     */
    @Volatile
    var softwareVideo: Set<String> = emptySet()

    init {
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
        setEnableDecoderFallback(true)
        setMediaCodecSelector { mimeType, secure, tunneling ->
            // Legacy explicit same-stream retry. Never suppress the platform for secure/tunneled
            // decoders, a platform-only recovery, or when there is no real FFmpeg decoder.
            if (videoPreference != HikariDecoderPreference.PLATFORM_ONLY && !secure && !tunneling &&
                mimeType in softwareVideo && FfmpegLibrary.supportsFormat(mimeType)
            ) emptyList() else MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, secure, tunneling)
        }
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        val start = out.size
        val mode = if (videoPreference == HikariDecoderPreference.PLATFORM_ONLY) EXTENSION_RENDERER_MODE_OFF
            else extensionRendererMode
        super.buildVideoRenderers(
            context, mode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener,
            allowedVideoJoiningTimeMs, out,
        )
        out.addHikariFfmpegRenderer(start, videoPreference,
            available = mode != EXTENSION_RENDERER_MODE_OFF && FfmpegLibrary.isAvailable(),
            isAlreadyPresent = { it is FfmpegVideoRenderer },
        ) {
            FfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
        }
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val start = out.size
        val mode = if (audioPreference == HikariDecoderPreference.PLATFORM_ONLY) EXTENSION_RENDERER_MODE_OFF
            else extensionRendererMode
        super.buildAudioRenderers(
            context, mode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out,
        )
        out.addHikariFfmpegRenderer(start, audioPreference,
            available = mode != EXTENSION_RENDERER_MODE_OFF && FfmpegLibrary.isAvailable(),
            isAlreadyPresent = { it is FfmpegAudioRenderer },
        ) {
            FfmpegAudioRenderer(eventHandler, eventListener, audioSink)
        }
    }
}
