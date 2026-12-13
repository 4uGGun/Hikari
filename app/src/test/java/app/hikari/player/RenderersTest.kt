package app.hikari.player

import android.os.Handler
import android.os.Looper
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class RenderersTest {
    @Test
    fun ffmpegAfterThePhonesDecoders() {
        val factory = HikariRenderersFactory(ApplicationProvider.getApplicationContext())
        val renderers = factory.createRenderers(Handler(Looper.getMainLooper()), object : androidx.media3.exoplayer.video.VideoRendererEventListener {}, object : androidx.media3.exoplayer.audio.AudioRendererEventListener {}, {}, {}).toList()
        // The phone's decoders keep what they can play; FFmpeg comes after them, for 10-bit H.264, AC3, DTS…
        val video = renderers.indexOfFirst { it is MediaCodecVideoRenderer }
        val audio = renderers.indexOfFirst { it is MediaCodecAudioRenderer }
        assertTrue(video >= 0 && renderers.indexOfFirst { it is FfmpegVideoRenderer } > video)
        assertTrue(audio >= 0 && renderers.indexOfFirst { it is FfmpegAudioRenderer } > audio)
        // After a decoder of the phone failed on the video, its type is not offered to them any more.
        factory.softwareVideo = setOf(MimeTypes.VIDEO_H264)
        val codecSelector = HikariRenderersFactory::class.java.superclass.getDeclaredField("mediaCodecSelector").apply { isAccessible = true }
            .get(factory) as androidx.media3.exoplayer.mediacodec.MediaCodecSelector
        assertTrue(codecSelector.getDecoderInfos(MimeTypes.VIDEO_H264, false, false).isEmpty())
    }
}
