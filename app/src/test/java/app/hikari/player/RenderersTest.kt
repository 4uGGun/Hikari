package app.hikari.player

import android.os.Handler
import android.os.Looper
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class RenderersTest {
    @Test
    fun defaultPrefersFfmpegAndPlatformFirstIsExplicit() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val available = FfmpegLibrary.isAvailable()
        val defaultFactory = HikariRenderersFactory(ctx)
        assertEquals(HikariDecoderPreference.FFMPEG_FIRST, defaultFactory.videoPreference)
        assertEquals(HikariDecoderPreference.FFMPEG_FIRST, defaultFactory.audioPreference)
        assertRendererOrder(defaultFactory, available, ffmpegFirst = true)

        val explicit = HikariRenderersFactory(
            ctx, videoPreference = HikariDecoderPreference.PLATFORM_FIRST,
            audioPreference = HikariDecoderPreference.PLATFORM_FIRST,
        )
        assertRendererOrder(explicit, available, ffmpegFirst = false)
    }

    private fun assertRendererOrder(factory: HikariRenderersFactory, available: Boolean, ffmpegFirst: Boolean) {
        val renderers = factory.createRenderers(
            Handler(Looper.getMainLooper()), object : VideoRendererEventListener {},
            object : AudioRendererEventListener {}, {}, {},
        )
        val nativeVideo = renderers.indexOfFirst { it is MediaCodecVideoRenderer }
        val nativeAudio = renderers.indexOfFirst { it is MediaCodecAudioRenderer }
        val ffmpegVideo = renderers.indexOfFirst { it is FfmpegVideoRenderer }
        val ffmpegAudio = renderers.indexOfFirst { it is FfmpegAudioRenderer }
        assertTrue(nativeVideo >= 0 && nativeAudio >= 0)
        assertEquals(if (available) 1 else 0, renderers.count { it is FfmpegVideoRenderer })
        assertEquals(if (available) 1 else 0, renderers.count { it is FfmpegAudioRenderer })
        if (available) {
            assertEquals(ffmpegFirst, ffmpegVideo < nativeVideo)
            assertEquals(ffmpegFirst, ffmpegAudio < nativeAudio)
        }
    }

    @Test
    fun sameStreamSoftwareRetryNeverSuppressesSecureOrUnavailableFallback() {
        val factory = HikariRenderersFactory(ApplicationProvider.getApplicationContext())
        val mime = MimeTypes.VIDEO_H264
        factory.softwareVideo = setOf(mime)
        val codecSelector = HikariRenderersFactory::class.java.superclass
            .getDeclaredField("mediaCodecSelector").apply { isAccessible = true }
            .get(factory) as MediaCodecSelector

        fun assertMatchesPlatform(secure: Boolean, tunneling: Boolean) {
            val platform = runCatching { MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling) }
            val actual = runCatching { codecSelector.getDecoderInfos(mime, secure, tunneling) }
            assertEquals(platform.exceptionOrNull()?.javaClass, actual.exceptionOrNull()?.javaClass)
            assertEquals(platform.getOrNull()?.map { it.name }, actual.getOrNull()?.map { it.name })
        }

        if (FfmpegLibrary.supportsFormat(mime)) {
            assertTrue(codecSelector.getDecoderInfos(mime, false, false).isEmpty())
        } else {
            assertMatchesPlatform(secure = false, tunneling = false)
        }
        assertMatchesPlatform(secure = true, tunneling = false)
        assertMatchesPlatform(secure = false, tunneling = true)
    }
}
