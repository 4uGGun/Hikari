@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
class PlaybackPcmTapeTest {
    private fun shortPcm(frames: Int, channels: Int = 1, value: (Int, Int) -> Int): ByteBuffer =
        ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(frames) { i -> repeat(channels) { j -> putShort(value(i, j).toShort()) } }
            flip()
        }

    @Test fun rollsTenSecondsAtRealPtsAndDoesNotMutateSnapshot() {
        val tape = PlaybackPcmTape()
        tape.setEnabled(true)
        val epoch = tape.captureEpoch()!!
        repeat(120) { i ->
            tape.append(shortPcm(1600) { _, _ -> 100 * i }, 3_000_000L + i * 100_000L,
                16_000, 1, C.ENCODING_PCM_16BIT, epoch)
        }
        val window = tape.snapshot()!!
        assertEquals(5_000_000L, window.startUs)
        assertEquals(15_000_000L, window.endUs)
        assertEquals(160_000, window.samples.size)
        assertEquals(2000 / 32768f, window.samples.first(), 0f)
        assertEquals(11900 / 32768f, window.samples.last(), 0f)
        tape.clear()
        assertNull(tape.snapshot())
        tape.append(shortPcm(3) { _, _ -> 100 }, 18_000_000L, 16_000, 1, C.ENCODING_PCM_16BIT, epoch)
        assertNull(tape.snapshot()) // Old-epoch decoder callback cannot repopulate the tape.
        assertEquals(11900 / 32768f, window.samples.last(), 0f)
    }

    @Test fun resamplesNonIntegerStereoRateAndRestartsAfterGap() {
        val tape = PlaybackPcmTape()
        tape.setEnabled(true)
        val epoch = tape.captureEpoch()!!
        repeat(10) { i ->
            tape.append(shortPcm(4410, 2) { _, channel -> if (channel == 0) 16_384 else 0 },
                2_000_000L + i * 100_000L, 44_100, 2, C.ENCODING_PCM_16BIT, epoch)
        }
        val a = tape.snapshot()!!
        assertEquals(16_000, a.samples.size)
        assertEquals(3_000_000L, a.endUs)
        assertTrue(a.samples.all { it == .25f })
        tape.append(shortPcm(4410, 2) { _, _ -> -8192 }, 9_000_000L, 44_100, 2, C.ENCODING_PCM_16BIT, epoch)
        val b = tape.snapshot()!!
        assertEquals(9_000_000L, b.startUs)
        assertEquals(1_600, b.samples.size)
        assertTrue(b.samples.all { it == -.25f })
    }

    @Test fun partialSinkWritesCountOnlyConsumedFramesWithOriginalTimestamp() {
        val tape = PlaybackPcmTape()
        val delegate = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            if (method.name == "handleBuffer") {
                val b = args!![0] as ByteBuffer
                b.position(b.position() + minOf(b.remaining(), 8))
                !b.hasRemaining()
            } else null
        } as AudioSink
        val sink = PlaybackPcmSink(delegate, tape)
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setSampleRate(16_000)
            .setChannelCount(1).setPcmEncoding(C.ENCODING_PCM_16BIT).build()
        sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
        sink.setOutputStreamOffsetUs(37_000_000L)
        val bytes = shortPcm(12) { i, _ -> i * 1024 }
        // Nonzero initial ByteBuffer position is not part of this decoder packet.
        bytes.position(4)
        val ptsUs = 38_000_000L
        assertFalse(sink.handleBuffer(bytes, ptsUs, 1)) // Four frames consumed with tape disabled.
        tape.setEnabled(true)
        assertFalse(sink.handleBuffer(bytes, ptsUs, 1))
        assertTrue(sink.handleBuffer(bytes, ptsUs, 1))
        val window = tape.snapshot()!!
        assertEquals(1_000_250L, window.startUs)
        assertArrayEquals(FloatArray(6) { (it + 6) / 32f }, window.samples, 0f)
        sink.flush()
        assertNull(tape.snapshot())
        tape.setEnabled(false)
        assertNull(tape.captureEpoch())
    }
}
