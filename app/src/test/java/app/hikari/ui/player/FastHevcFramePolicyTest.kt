package app.hikari.ui.player

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import org.junit.Assert.*
import org.junit.Test

class FastHevcFramePolicyTest {
    private fun fixture(codec: String?, color: ColorInfo? = null) = Format.Builder()
        .setSampleMimeType(MimeTypes.VIDEO_H265)
        .setCodecs(codec)
        .setWidth(1280)
        .setHeight(720)
        .setColorInfo(color)
        // The profile/shape gate requires nonempty extractor CSD but never decodes it.
        .setInitializationData(listOf(byteArrayOf(0, 0, 0, 1, 0x40.toByte(), 1)))
        .build()

    @Test fun onlyExplicitFastGateAdmitsRecognizedEightBitMain() {
        val main = fixture("hvc1.1.6.L93.B0", ColorInfo.Builder().setLumaBitdepth(8).setChromaBitdepth(8).build())
        assertFalse(fastSyncHevcMainFormat(main, false))
        assertTrue(fastSyncHevcMainFormat(main, true))
        assertFalse(fastSyncHevcMainFormat(main.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H264).build(), true))
    }

    @Test fun main10UnknownDepthHdrAndUnconfirmedShapeNeverEnterTheByteSampler() {
        assertFalse(fastSyncHevcMainFormat(fixture("hvc1.2.4.L93.B0"), true))
        assertFalse(fastSyncHevcMainFormat(fixture(null), true))
        assertFalse(fastSyncHevcMainFormat(fixture("hvc1.1.6.L93.B0",
            ColorInfo.Builder().setLumaBitdepth(10).setChromaBitdepth(10).build()), true))
        assertFalse(fastSyncHevcMainFormat(fixture("hvc1.1.6.L93.B0",
            ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_ST2084).build()), true))
        val real = fixture("hev1.1.6.L93.B0")
        assertFalse(fastSyncHevcMainFormat(real.buildUpon().setWidth(3840).setHeight(2160).build(), true))
        assertFalse(fastSyncHevcMainFormat(real.buildUpon().setRotationDegrees(90).build(), true))
        assertFalse(fastSyncHevcMainFormat(real.buildUpon().setInitializationData(emptyList()).build(), true))
    }
}
