package app.hikari.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import app.hikari.ui.player.PlayerActivity
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
@Config(sdk = [35], application = app.hikari.TestApp::class)
class CodecNameTest {
    private fun name(mime: String, codecs: String? = null) =
        PlayerActivity.codecName(Format.Builder().setSampleMimeType(mime).setCodecs(codecs).build())

    @Test
    fun codecsAsPeopleKnowThem() {
        // H.264 High 10 (Hi10P) of anime BD rips: phones decode only 8-bit H.264.
        assertEquals("H.264 10-bit", name(MimeTypes.VIDEO_H264, "avc1.6E0028"))
        assertEquals("H.264", name(MimeTypes.VIDEO_H264, "avc1.640028"))
        assertEquals("HEVC 10-bit", name(MimeTypes.VIDEO_H265, "hvc1.2.4.L120.B0"))
        assertEquals("HEVC", name(MimeTypes.VIDEO_H265, "hvc1.1.6.L120.90"))
        assertEquals("DTS", name(MimeTypes.AUDIO_DTS_HD))
        assertEquals("TrueHD", name(MimeTypes.AUDIO_TRUEHD))
        assertEquals("AC3", name(MimeTypes.AUDIO_AC3))
    }

    @Test
    fun aPartPastTheEndOfTheFile() {
        // TorrServer answers 416 when the player asks for bytes past the end of the file.
        val url = "http://127.0.0.1:8090/stream/ep05.Crunchyroll.ass?link=h&index=7&play"
        val answer = HttpDataSource.InvalidResponseCodeException(
            416, "Requested Range Not Satisfiable", null, mapOf("Content-Range" to listOf("bytes */43960")),
            DataSpec.Builder().setUri(url).setPosition(50_000).build(), ByteArray(0),
        )
        val error = PlaybackException("source", answer, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        assertEquals(url, PlayerActivity.failedRequest(error)!!.dataSpec.uri.toString())
        assertTrue(PlayerActivity.describe(error), "416" in PlayerActivity.describe(error) && "повреждён" in PlayerActivity.describe(error))
    }
}
