package app.hikari.player

import org.junit.Assert.*
import org.junit.Test

class HikariDecoderPreferenceTest {
    @Test fun ffmpegFirstForBothTracksDoesNotMoveOtherRendererTypes() {
        val video = mutableListOf("native-video")
        video.addHikariFfmpegRenderer(0, HikariDecoderPreference.FFMPEG_FIRST, true, { it == "ffmpeg-video" }) { "ffmpeg-video" }
        assertEquals(listOf("ffmpeg-video", "native-video"), video)

        val audioStart = video.size
        video += "native-audio"
        video.addHikariFfmpegRenderer(audioStart, HikariDecoderPreference.FFMPEG_FIRST, true, { it == "ffmpeg-audio" }) { "ffmpeg-audio" }
        assertEquals(listOf("ffmpeg-video", "native-video", "ffmpeg-audio", "native-audio"), video)
    }

    @Test fun missingLibraryPlatformOnlyAndDuplicateLeavePlatformUntouched() {
        val out = mutableListOf("native")
        out.addHikariFfmpegRenderer(0, HikariDecoderPreference.FFMPEG_FIRST, false, { false }) { error("Unavailable") }
        out.addHikariFfmpegRenderer(0, HikariDecoderPreference.PLATFORM_ONLY, true, { false }) { error("Platform only") }
        assertEquals(listOf("native"), out)
        out.addHikariFfmpegRenderer(0, HikariDecoderPreference.PLATFORM_FIRST, true, { it == "ffmpeg" }) { "ffmpeg" }
        out.addHikariFfmpegRenderer(0, HikariDecoderPreference.PLATFORM_FIRST, true, { it == "ffmpeg" }) { error("Duplicate") }
        assertEquals(listOf("native", "ffmpeg"), out)
    }
}
