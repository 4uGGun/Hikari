@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Only an explicitly unsupported clear track permits a second capture path. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class OpeningCaptureCapabilityTest {
    private fun format(mime: String) = Format.Builder()
        .setSampleMimeType(mime).setWidth(1280).setHeight(720).build()

    private fun tracks(vararg formats: Format) = Tracks(formats.mapIndexed { i, format ->
        Tracks.Group(TrackGroup(i.toString(), format), false, intArrayOf(C.FORMAT_UNSUPPORTED_TYPE), booleanArrayOf(false))
    })

    @Test fun allVideoRenditionsMustBeExplicitlyBeyondTheCpuRenderer() {
        val avc = format(MimeTypes.VIDEO_H264)
        val hevc = format(MimeTypes.VIDEO_H265)
        assertTrue(tracks(hevc).onlyUnsupportedClearOpeningVideo())
        assertTrue(tracks(avc.buildUpon().setWidth(3840).setHeight(2160).build()).onlyUnsupportedClearOpeningVideo())
        assertTrue(tracks(avc.buildUpon().setRotationDegrees(90).build()).onlyUnsupportedClearOpeningVideo())
        assertFalse(tracks(avc).onlyUnsupportedClearOpeningVideo())
        assertFalse(tracks(hevc, avc).onlyUnsupportedClearOpeningVideo())
    }

    @Test fun missingUnknownOrProtectedNeverAuthorizesAnotherRead() {
        val clear = format(MimeTypes.VIDEO_H265)
        assertFalse(tracks().onlyUnsupportedClearOpeningVideo())
        assertFalse(tracks(format(MimeTypes.AUDIO_AAC)).onlyUnsupportedClearOpeningVideo())
        assertFalse(tracks(format(MimeTypes.VIDEO_UNKNOWN)).onlyUnsupportedClearOpeningVideo())
        val protected = clear.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build()
        assertFalse(tracks(protected).onlyUnsupportedClearOpeningVideo())
        assertFalse(tracks(clear, protected).onlyUnsupportedClearOpeningVideo())
    }
}
