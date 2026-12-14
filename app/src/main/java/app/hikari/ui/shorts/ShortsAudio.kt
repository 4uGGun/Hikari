@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.shorts

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Convert decoded frames to Whisper's mono 16 kHz, carrying fractional frames across buffers. */
internal class CaptionPcm(durationMs: Long) {
    private val pcm = FloatArray((durationMs * 16).toInt())
    private var size = 0
    private var phase = 0
    private var sum = 0f
    private var frames = 0
    val full get() = size == pcm.size
    fun samples() = pcm.copyOf(size)

    fun append(buffer: ByteBuffer, channels: Int, rate: Int, floating: Boolean, positionUs: Long) {
        require(channels in 1..32 && rate in 8000..384000)
        val frameBytes = channels * if (floating) 4 else 2
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        val first = (positionUs * 16 / 1000).toInt()
        // Preserve gaps and trim keyframe preroll, but ignore sub-frame timestamp rounding.
        if (first > size + 32) size = first.coerceAtMost(pcm.size)
        if (first < size - 32) {
            val skip = ((size - first).toLong() * rate / 16_000).coerceAtMost((buffer.remaining() / frameBytes).toLong())
            buffer.position(buffer.position() + skip.toInt() * frameBytes)
        }
        while (!full && buffer.remaining() >= frameBytes) {
            var mono = 0f
            repeat(channels) { mono += if (floating) buffer.float else buffer.short / 32768f }
            sum += mono / channels
            frames++
            phase += 16_000
            while (phase >= rate && !full) {
                pcm[size++] = sum / frames
                phase -= rate
            }
            if (phase < 16_000) {
                sum = 0f
                frames = 0
            }
        }
        buffer.position(buffer.limit())
    }
}

/** Drain audio as fast as the source permits. No AudioTrack, video decoder or audio focus. */
private class CaptionSink(
    context: Context, private val pcm: CaptionPcm, private val startUs: Long,
    private val done: CompletableDeferred<Unit>,
) :
    ForwardingAudioSink(DefaultAudioSink.Builder(context).build()) {
    private lateinit var format: Format
    private var offset = 0L
    private var position = AudioSink.CURRENT_POSITION_NOT_SET
    private var ended = false

    override fun supportsFormat(format: Format) = format.sampleMimeType == MimeTypes.AUDIO_RAW &&
        (format.pcmEncoding == C.ENCODING_PCM_16BIT || format.pcmEncoding == C.ENCODING_PCM_FLOAT)
    override fun getFormatSupport(format: Format) = if (supportsFormat(format)) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        else AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun configure(config: AudioSink.AudioSinkConfig) {
        require(supportsFormat(config.format))
        format = config.format
    }
    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) { offset = outputStreamOffsetUs }
    override fun getCurrentPositionUs(sourceEnded: Boolean) = position
    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        position = presentationTimeUs
        pcm.append(buffer, format.channelCount, format.sampleRate, format.pcmEncoding == C.ENCODING_PCM_FLOAT,
            presentationTimeUs - offset - startUs)
        if (pcm.full) done.complete(Unit)
        return true
    }
    // Media3 waits for a ready sink to start its clock. The PCM consumer has no AudioTrack.
    override fun hasPendingData() = !ended && position != AudioSink.CURRENT_POSITION_NOT_SET
    override fun playToEndOfStream() {
        ended = true
        done.complete(Unit)
    }
    override fun isEnded() = ended
    override fun flush() {
        ended = false
        position = AudioSink.CURRENT_POSITION_NOT_SET
    }
}

/** The source is clipped in episode time. Media3 presents each decoded timestamp in period time. */
internal suspend fun captionAudio(
    context: Context, source: MediaSource, startMs: Long, durationMs: Long, preferred: Format? = null,
    wanted: () -> Boolean = { true },
): FloatArray {
    val pcm = CaptionPcm(durationMs)
    val done = CompletableDeferred<Unit>()
    val renderers = RenderersFactory { handler, _, audio, _, _ ->
        val sink = CaptionSink(context, pcm, startMs * 1000, done)
        arrayOf<androidx.media3.exoplayer.Renderer>(
            MediaCodecAudioRenderer(context, MediaCodecSelector.DEFAULT, true, handler, audio, sink),
            FfmpegAudioRenderer(handler, audio, sink),
        )
    }
    val player = ExoPlayer.Builder(context, renderers).build()
    try {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(preferred?.language ?: "ru")
            .apply { preferred?.label?.let { setPreferredAudioLabels(it) } }.build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) done.complete(Unit)
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                done.completeExceptionally(error)
            }
        })
        player.setMediaSource(source)
        player.prepare()
        player.play()
        withTimeout(35_000) {
            while (withTimeoutOrNull(250) { done.await() } == null) {
                if (!wanted()) return@withTimeout
            }
        }
    } finally {
        player.release()
    }
    return pcm.samples()
}
