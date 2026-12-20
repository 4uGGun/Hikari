// The audio tap receives Media3's decoded, pre-volume PCM, never microphone/system audio.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.abs
import kotlin.math.min

internal data class PlaybackPcmWindow(val startUs: Long, val samples: FloatArray) {
    val endUs: Long get() = startUs + samples.size * 1_000_000L / PlaybackPcmTape.SAMPLE_RATE
}

/** A copied snapshot is independent of the short, session-only playback ring. */
internal class PlaybackPcmTape {
    private val lock = ReentrantLock()
    private val ring = FloatArray(CAPACITY)
    @Volatile private var enabled = false
    @Volatile private var epoch = 0L
    private var anchorUs: Long? = null
    private var sourceRate = 0
    private var sourceChannels = 0
    private var sourceEncoding = 0
    private var inputFrames = 0L
    private var outputFrames = 0L
    private var phase = 0
    private var weighted = 0f

    fun setEnabled(value: Boolean) = lock.withLock {
        if (enabled != value) {
            enabled = value
            invalidate()
        }
    }

    fun clear() = lock.withLock { invalidate() }

    fun captureEpoch(): Long? {
        val generation = epoch
        return generation.takeIf { enabled }
    }

    fun snapshot(): PlaybackPcmWindow? = lock.withLock {
        val anchor = anchorUs ?: return null
        val size = min(outputFrames, CAPACITY.toLong()).toInt()
        if (!enabled || size == 0) return null
        val first = outputFrames - size
        val from = (first % CAPACITY).toInt()
        val a = min(size, CAPACITY - from)
        val data = FloatArray(size)
        ring.copyInto(data, 0, from, from + a)
        if (a < size) ring.copyInto(data, a, 0, size - a)
        PlaybackPcmWindow(anchor + first * 1_000_000L / SAMPLE_RATE, data)
    }

    /**
     * Audio never waits on the app-thread snapshot. If it loses a race, subsequent PTS checks
     * cause a new continuous segment rather than closing the hole with fabricated samples.
     */
    fun append(
        buffer: ByteBuffer, startUs: Long, sampleRate: Int, channels: Int, encoding: Int, expectedEpoch: Long,
    ) {
        if (startUs !in 0L..MAX_MEDIA_TIME_US || sampleRate !in 8_000..192_000 || channels !in 1..16) return
        val width = playbackSampleBytes(encoding)
        val stride = channels * width
        if (stride == 0 || !buffer.hasRemaining() || buffer.remaining() % stride != 0 ||
            buffer.remaining() / stride > MAX_FRAMES_PER_APPEND || !lock.tryLock()) return
        try {
            if (!enabled || epoch != expectedEpoch) return
            val anchor = anchorUs
            if (anchor == null || sourceRate != sampleRate || sourceChannels != channels ||
                sourceEncoding != encoding || abs(startUs - (anchor + inputFrames * 1_000_000L / sampleRate)) > CLOCK_SLIP_US
            ) {
                resetSegment()
                anchorUs = startUs
                sourceRate = sampleRate
                sourceChannels = channels
                sourceEncoding = encoding
            }
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            while (buffer.remaining() >= stride) {
                var mono = 0f
                repeat(channels) { mono += buffer.playbackSample(encoding) }
                mono /= channels
                // Integrate over each output interval so 44.1/48 kHz neither drifts nor aliases
                // as strongly as dropping samples. Preserve the partial interval across callbacks.
                var rest = SAMPLE_RATE
                while (rest > 0) {
                    val span = min(rest, sampleRate - phase)
                    weighted += mono * span
                    rest -= span
                    phase += span
                    if (phase == sampleRate) {
                        ring[(outputFrames % CAPACITY).toInt()] = weighted / sampleRate
                        outputFrames++
                        phase = 0
                        weighted = 0f
                    }
                }
                inputFrames++
            }
        } finally {
            lock.unlock()
        }
    }

    private fun invalidate() {
        epoch++
        resetSegment()
    }

    private fun resetSegment() {
        anchorUs = null
        inputFrames = 0L
        outputFrames = 0L
        phase = 0
        weighted = 0f
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val CAPACITY = 10 * SAMPLE_RATE
        private const val MAX_FRAMES_PER_APPEND = 32_768
        private const val CLOCK_SLIP_US = 2_500L
        private const val MAX_MEDIA_TIME_US = 1_000_000_000_000L
    }
}

private fun playbackSampleBytes(encoding: Int): Int = when (encoding) {
    C.ENCODING_PCM_8BIT -> 1
    C.ENCODING_PCM_16BIT -> 2
    C.ENCODING_PCM_24BIT -> 3
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
    else -> 0
}

private fun ByteBuffer.playbackSample(encoding: Int): Float = when (encoding) {
    C.ENCODING_PCM_8BIT -> ((get().toInt() and 255) - 128) / 128f
    C.ENCODING_PCM_16BIT -> short / 32_768f
    C.ENCODING_PCM_24BIT -> ((get().toInt() and 255) or
        ((get().toInt() and 255) shl 8) or (get().toInt() shl 16)) / 8_388_608f
    C.ENCODING_PCM_32BIT -> int / 2_147_483_648f
    C.ENCODING_PCM_FLOAT -> float.let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
    else -> 0f
}

/** Do not alter format support, hardware output, volume, clock, or the renderer's input buffer decisions. */
internal class PlaybackPcmSink(delegate: AudioSink, private val tape: PlaybackPcmTape) : ForwardingAudioSink(delegate) {
    private var decoded: Format? = null
    private var offsetUs: Long? = null
    private var currentBuffer: ByteBuffer? = null
    private var currentPtsUs = 0L
    private var firstPosition = 0

    override fun configure(config: AudioSink.AudioSinkConfig) {
        super.configure(config)
        val format = config.format
        decoded = format.takeIf { it.sampleMimeType == MimeTypes.AUDIO_RAW && playbackSampleBytes(it.pcmEncoding) != 0 }
        resetCapture()
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
        if (offsetUs != outputStreamOffsetUs) resetCapture()
        offsetUs = outputStreamOffsetUs.takeUnless { it == C.TIME_UNSET }
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val before = buffer.position()
        if (currentBuffer !== buffer || currentPtsUs != presentationTimeUs) {
            currentBuffer = buffer
            currentPtsUs = presentationTimeUs
            firstPosition = before
        }
        val format = decoded
        val epoch = tape.captureEpoch()
        val offset = offsetUs
        if (format == null || epoch == null || offset == null || presentationTimeUs == C.TIME_UNSET ||
            format.channelCount !in 1..16 || format.sampleRate !in 8_000..192_000
        ) {
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount).also {
                if (it) currentBuffer = null
            }
        }
        // A sink can accept only part of a buffer. Copy only the bytes it actually consumed;
        // the next call for this same ByteBuffer starts at its newly advanced position.
        val view = buffer.duplicate()
        val done = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        val count = buffer.position() - before
        val stride = playbackSampleBytes(format.pcmEncoding) * format.channelCount
        if (count > 0 && before >= firstPosition && count % stride == 0 && (before - firstPosition) % stride == 0) {
            view.limit(before + count)
            view.position(before)
            val delta = (before - firstPosition) / stride * 1_000_000L / format.sampleRate
            tape.append(view, presentationTimeUs - offset + delta,
                format.sampleRate, format.channelCount, format.pcmEncoding, epoch)
        } else if (count != 0) {
            // No safe timestamp for an unaligned decoder span.
            tape.clear()
        }
        if (done) currentBuffer = null
        return done
    }

    override fun handleDiscontinuity() {
        resetCapture()
        super.handleDiscontinuity()
    }

    override fun flush() {
        resetCapture()
        super.flush()
    }

    override fun reset() {
        resetCapture()
        decoded = null
        offsetUs = null
        super.reset()
    }

    override fun release() {
        resetCapture()
        decoded = null
        offsetUs = null
        super.release()
    }

    private fun resetCapture() {
        currentBuffer = null
        tape.clear()
    }
}
