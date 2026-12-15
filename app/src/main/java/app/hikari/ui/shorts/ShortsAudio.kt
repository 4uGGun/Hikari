@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.shorts

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.DefaultLoadControl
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder

private fun sampleBytes(encoding: Int) = when (encoding) {
    C.ENCODING_PCM_8BIT -> 1
    C.ENCODING_PCM_16BIT -> 2
    C.ENCODING_PCM_24BIT -> 3
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
    else -> 0
}

/** Convert decoded frames to Whisper's mono 16 kHz, carrying fractional frames across buffers. */
internal class CaptionPcm(durationMs: Long, private val syncProbe: Boolean = false) {
    private val pcm = FloatArray((durationMs * 16).toInt())
    private var size = 0
    private var phase = 0
    private var sum = 0f
    private var frames = 0
    private var padding = 0
    private var interrupted = false
    val full get() = interrupted || size == pcm.size
    // Keep the timestamps of real samples but never count inserted preroll as extra evidence.
    fun samples() = pcm.copyOf(if (syncProbe) size - padding else size)

    fun append(buffer: ByteBuffer, channels: Int, rate: Int, encoding: Int, positionUs: Long) {
        val frameBytes = channels * sampleBytes(encoding)
        require(channels in 1..32 && rate in 8000..384000 && frameBytes > 0)
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        val first = positionUs.coerceIn(-86_400_000_000L, 86_400_000_000L) * 16 / 1000
        // Discard preroll. A jump to a different timestamp is not silence. Stop at the last
        // contiguous sample instead of filling the rest of the window with invented zeroes.
        if (syncProbe && (full || first > size + 1_280 || (size > 0 && first < size - 1_280))) {
            interrupted = true
            buffer.position(buffer.limit())
            return
        }
        if (first > size + 32) {
            val next = first.coerceAtMost(pcm.size.toLong()).toInt()
            padding += next - size
            size = next
        }
        if (first < size - 32) {
            val skip = ((size - first) * rate / 16_000).coerceAtMost((buffer.remaining() / frameBytes).toLong())
            buffer.position(buffer.position() + skip.toInt() * frameBytes)
        }
        while (!full && buffer.remaining() >= frameBytes) {
            var mono = 0f
            repeat(channels) {
                mono += when (encoding) {
                    C.ENCODING_PCM_16BIT -> buffer.short / 32768f
                    C.ENCODING_PCM_FLOAT -> buffer.float
                    C.ENCODING_PCM_24BIT -> ((buffer.short.toInt() and 0xffff) or (buffer.get().toInt() shl 16)) / 8388608f
                    C.ENCODING_PCM_32BIT -> buffer.int / 2147483648f
                    else -> ((buffer.get().toInt() and 255) - 128) / 128f
                }
            }
            if (syncProbe && !mono.isFinite()) {
                interrupted = true
                break
            }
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
    private val done: CompletableDeferred<Unit>, private val syncProbe: Boolean,
) :
    ForwardingAudioSink(DefaultAudioSink.Builder(context).build()) {
    private lateinit var format: Format
    private var offset = 0L
    private var position = AudioSink.CURRENT_POSITION_NOT_SET
    private var ended = false

    override fun supportsFormat(format: Format) = format.sampleMimeType == MimeTypes.AUDIO_RAW &&
        (format.pcmEncoding == C.ENCODING_PCM_16BIT || format.pcmEncoding == C.ENCODING_PCM_FLOAT ||
            (syncProbe && sampleBytes(format.pcmEncoding) != 0))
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
        pcm.append(buffer, format.channelCount, format.sampleRate, format.pcmEncoding,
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

/**
 * BaseRenderer adds the stream offset; the sink removes it to get period timestamps. Clipping
 * advances the window in that period without rebasing samples. Only a fixed episode timeline
 * (progressive MP4/MKV or HLS VOD) with the requested clip start has the expected origin.
 */
private fun Timeline.matchesSyncWindow(startMs: Long): Boolean {
    if (windowCount != 1 || periodCount != 1) return false
    val window = getWindow(0, Timeline.Window())
    return !window.isPlaceholder && !window.isLive && (startMs == 0L || window.isSeekable) &&
        window.positionInFirstPeriodUs == startMs * 1000
}

internal suspend fun captionAudio(
    context: Context, source: MediaSource, startMs: Long, durationMs: Long, preferred: Format? = null,
    syncProbe: Boolean = false, wanted: () -> Boolean = { true },
): FloatArray {
    if (syncProbe && !wanted()) return FloatArray(0)
    val pcm = CaptionPcm(durationMs, syncProbe)
    val done = CompletableDeferred<Unit>()
    val renderers = RenderersFactory { handler, _, audio, _, _ ->
        val sink = CaptionSink(context, pcm, startMs * 1000, done, syncProbe)
        arrayOf<androidx.media3.exoplayer.Renderer>(
            MediaCodecAudioRenderer(context, MediaCodecSelector.DEFAULT, true, handler, audio, sink),
            FfmpegAudioRenderer(handler, audio, sink),
        )
    }
    val player = ExoPlayer.Builder(context, renderers).apply {
        if (syncProbe) {
            // No playout buffer needed for a consumer that drains PCM as fast as it arrives.
            setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(1_000, 2_000, 0, 0).build())
        }
    }.build()
    try {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(preferred?.language ?: "ru")
            .apply {
                preferred?.label?.let { setPreferredAudioLabels(it) }
                if (syncProbe) setForceLowestBitrate(true)
            }.build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED ||
                    (syncProbe && playbackState == Player.STATE_READY &&
                        !player.currentTracks.isTypeSupported(C.TRACK_TYPE_AUDIO))
                ) done.complete(Unit)
            }
            override fun onPlayerError(error: PlaybackException) {
                if (syncProbe && error.errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                ) done.complete(Unit) else done.completeExceptionally(error)
            }
        })
        // A VOD playlist may declare EXT-X-START; sync must start at zero *within the clip*.
        if (syncProbe) player.setMediaSource(source, 0L) else player.setMediaSource(source)
        player.prepare()
        player.play()
        suspend fun drain() {
            while (withTimeoutOrNull(250) { done.await() } == null) {
                if (!wanted()) return
            }
        }
        if (syncProbe) {
            // A local timeout can still leave useful contiguous PCM. Never mask parent cancellation.
            withTimeoutOrNull(4_000L) { drain() }
            currentCoroutineContext().ensureActive()
            if (!wanted() || !player.currentTimeline.matchesSyncWindow(startMs)) return FloatArray(0)
        } else {
            withTimeout(35_000) { drain() }
        }
    } finally {
        player.release()
    }
    return pcm.samples()
}
