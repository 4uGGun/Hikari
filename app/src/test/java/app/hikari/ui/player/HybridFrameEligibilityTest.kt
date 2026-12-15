package app.hikari.ui.player

import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridFrameEligibilityTest {
    private fun stream(id: Long, path: String, mime: String? = null): IncluderStream {
        val video = Video("https://media.example/$path", "Release $id")
        val choice = IncluderChoice(id, "Source $id", "", "Host", "Studio", "dub", 720, video)
        return IncluderStream(choice, video, emptyMap(), mime, null)
    }

    private val picture = stream(1, "picture.mp4", "video/mp4")
    private val base = Playback(11, 42, picture.video, emptyMap(), 750, 0, 0)
    private fun pair(audio: IncluderStream) = base.copy(mix = IncluderMix(audio, picture, remember = false))

    @Test fun onlyTwoDifferentVideoStreamsCanBeCompared() {
        assertFalse(base.canMeasureFrames(null))
        assertFalse(pair(picture).canMeasureFrames(null))
        val hls = pair(stream(2, "master.m3u8?alternate=sound.mka", "application/x-mpegURL"))
        assertTrue(hls.canMeasureFrames(null))
        assertTrue(pair(stream(2, "other.mp4#track-1", "video/mp4")).canMeasureFrames(null))
        assertFalse(hls.canMeasureFrames("https://audio.example/dub.mka"))
        assertFalse(hls.copy(selectAudioUrl = "https://audio.example/dub.mka").canMeasureFrames(null))
    }

    @Test fun onlyTheSidecarOfThisSelectionCanBeMeasured() {
        val url = "http://127.0.0.1:8090/stream/ru.mka?link=" + "a".repeat(40) + "&index=2&play"
        val current = picture.copy(video = picture.video.copy(audioTracks = listOf(Track(url, "RU"))))
        assertEquals(picture.video.videoUrl, current.syncAudioInput(null)?.videoUrl)
        assertEquals(url, current.syncAudioInput(url)?.videoUrl)
        assertNull(current.syncAudioInput(url.replace("index=2", "index=3")))
        assertNull(current.syncAudioInput(url.replace("8090", "8091")))
        assertNull(picture.syncAudioInput(url))
        assertFalse(pair(current).canMeasureFrames(url))
    }

    @Test fun signedAudioFilesAndExtensionlessAudioNeverRequestPictures() {
        for (ext in listOf("MKA", "m4a", "flac", "aac", "mp3", "ogg", "opus", "wav")) {
            assertFalse(ext, pair(stream(2, "dub.$ext?sig=abc&file=movie.mp4")).canMeasureFrames(null))
        }
        assertFalse(pair(stream(2, "dub.mka#movie.mp4")).canMeasureFrames(null))
        assertFalse(pair(stream(2, "play?id=42", "Audio/MP4")).canMeasureFrames(null))
    }
}
