@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.shorts

import androidx.media3.common.C
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SyncPcmTest {
    private fun mono(count: Int, value: Short = 16_384): ByteBuffer =
        ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(count) { putShort(value) }
            flip()
        }

    @Test fun realSilenceCountsButAnIgnoredSeekCannotCreateAWindowOfZeroes() {
        val seek = CaptionPcm(14_000, syncProbe = true)
        seek.append(mono(1_600), 1, 16_000, C.ENCODING_PCM_16BIT, 12_000_000)
        assertTrue(seek.full)
        assertTrue(seek.samples().isEmpty())
        val silent = CaptionPcm(14_000, syncProbe = true)
        silent.append(mono(16_000, 0), 1, 16_000, C.ENCODING_PCM_16BIT, 0)
        assertEquals(16_000, silent.samples().size)
        assertTrue(silent.samples().all { it == 0f })
    }

    @Test fun laterTimestampJumpKeepsOnlyTheContiguousMeasuredPrefix() {
        val pcm = CaptionPcm(14_000, syncProbe = true)
        pcm.append(mono(80_000), 1, 16_000, C.ENCODING_PCM_16BIT, 0)
        pcm.append(mono(16_000), 1, 16_000, C.ENCODING_PCM_16BIT, 8_000_000)
        assertTrue(pcm.full)
        assertEquals(80_000, pcm.samples().size)
        assertTrue(pcm.samples().all { it == 0.5f })
    }

    @Test fun prerollAndTimestampRoundingPreserveTheSampleClock() {
        val pcm = CaptionPcm(14_000, syncProbe = true)
        pcm.append(mono(160, 0), 1, 16_000, C.ENCODING_PCM_16BIT, -10_000)
        pcm.append(mono(1_600), 1, 16_000, C.ENCODING_PCM_16BIT, 0)
        pcm.append(mono(1_600), 1, 16_000, C.ENCODING_PCM_16BIT, 100_001)
        assertEquals(3_200, pcm.samples().size)
        assertTrue(pcm.samples().all { it == 0.5f })
    }

    @Test fun packedSamplesAndStereoHaveTheSameMonoScale() {
        val pcm = CaptionPcm(1_000, syncProbe = true)
        val packed = ByteBuffer.wrap(byteArrayOf(0, 0, 64, 0, 0, -64))
        pcm.append(packed, 1, 16_000, C.ENCODING_PCM_24BIT, 0)
        val high = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(1 shl 30).putInt(-(1 shl 30)).apply { flip() }
        pcm.append(high, 1, 16_000, C.ENCODING_PCM_32BIT, 125)
        pcm.append(ByteBuffer.wrap(byteArrayOf(-64, 64)), 1, 16_000, C.ENCODING_PCM_8BIT, 250)
        pcm.append(mono(6), 2, 48_000, C.ENCODING_PCM_16BIT, 375)
        assertArrayEquals(floatArrayOf(0.5f, -0.5f, 0.5f, -0.5f, 0.5f, -0.5f, 0.5f), pcm.samples(), 0.0f)
    }

    @Test fun anInvalidFloatCannotPoisonTheMatcherOrPadItsInput() {
        val pcm = CaptionPcm(1_000, syncProbe = true)
        val bytes = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(0.25f); putFloat(Float.NaN); putFloat(0.5f); flip()
        }
        pcm.append(bytes, 1, 16_000, C.ENCODING_PCM_FLOAT, 0)
        assertArrayEquals(floatArrayOf(0.25f), pcm.samples(), 0f)
    }

    @Test fun delayedFirstPacketPreservesTheLastSampleAndDoesNotInflateEvidence() {
        val pcm = CaptionPcm(1_000, syncProbe = true)
        val audio = mono(12_800, 8192)
        audio.putShort(audio.limit() - 2, 24_576)
        pcm.append(audio, 1, 16_000, C.ENCODING_PCM_16BIT, 200_000)
        val result = pcm.samples()
        assertEquals(16_000, result.size)
        assertEquals(12_800, pcm.actualSamples)
        assertTrue(result.take(3_200).all { it == 0f })
        assertEquals(0.25f, result[3_200], 0f)
        assertEquals(0.75f, result.last(), 0f)
    }

    @Test fun lateStartIsBoundedAndRepeatedShortGapsCannotInventEvidence() {
        val late = CaptionPcm(2_000, syncProbe = true)
        late.append(mono(1_600), 1, 16_000, C.ENCODING_PCM_16BIT, 300_000)
        assertTrue(late.full)
        assertEquals(0, late.actualSamples)

        val holes = CaptionPcm(2_000, syncProbe = true)
        holes.append(mono(1_600), 1, 16_000, C.ENCODING_PCM_16BIT, 0)
        holes.append(mono(1_600), 1, 16_000, C.ENCODING_PCM_16BIT, 160_000)
        holes.append(mono(1_600), 1, 16_000, C.ENCODING_PCM_16BIT, 320_000)
        assertTrue(holes.discontinuity)
        assertEquals(3_200, holes.actualSamples)
        assertEquals(4_160, holes.samples().size)
    }
}
