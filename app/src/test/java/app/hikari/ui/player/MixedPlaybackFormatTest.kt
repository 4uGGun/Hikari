@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import androidx.media3.common.MimeTypes
import app.hikari.player.StreamProbe
import app.hikari.player.StreamProbe.Result
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class MixedPlaybackFormatTest {
    private val video = Video("https://cdn.example/episode", "Studio A")
    private val playback = Playback(11, 42, video, emptyMap(), 750, 0, 0)
    private val original = IncluderChoice(1, "A", "", "One", "Studio A", "a", 720, video, original = true)
    private val other = IncluderChoice(2, "B", "series", "Two", "Studio B", "b", 1080,
        Video("https://other.example/stream", "Studio B"))
    private fun stream(choice: IncluderChoice) = IncluderStream(choice, choice.video, emptyMap(), null, null)

    // Intercept at the application layer: no DNS, network, redirects or real credentials.
    private val requests = mutableListOf<Request>()
    private fun checkStream(
        path: String, data: String, type: String, code: Int = 200, verify: Boolean = true,
    ): Result = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .header("Content-Type", type).body(data.toByteArray().toResponseBody()).build()
        }.build()
        StreamProbe.probe(client, "https://cdn.example/" + path, Headers.headersOf("X-Fixture", "test"), verify)
    }

    @Test fun ignoresQueryAndFragmentWhenGuessingWithoutRewritingTheSignedRequest() {
        val path = "movie.mp4?token=AB%2FC%3D&ref=audio.m3u8"
        assertEquals(MimeTypes.VIDEO_MP4, StreamProbe.guessMime("https://cdn.example/" + path))
        assertNull(StreamProbe.guessMime("https://cdn.example/play?ref=old.mpd?x=1#video.m3u8"))
        assertEquals(Result.Playable(MimeTypes.APPLICATION_M3U8),
            checkStream(path, "\uFEFF#EXTM3U\n#EXT-X-VERSION:3\n", "video/mp4"))
        val request = requests.single()
        assertEquals("https://cdn.example/" + path, request.url.toString())
        assertEquals("test", request.header("X-Fixture"))
        assertEquals("bytes=0-2047", request.header("Range"))
    }

    @Test fun explicitMp4SignatureOverridesPlaylistExtensionAndServerType() {
        assertEquals(Result.Playable(MimeTypes.VIDEO_MP4),
            checkStream("movie.m3u8", "\u0000\u0000\u0000 ftypisom", "application/vnd.apple.mpegurl"))
        assertEquals(Result.Playable(MimeTypes.APPLICATION_MPD),
            checkStream("movie.mp4", "<?xml version=\"1.0\"?><MPD xmlns=\"urn:test\"/>", "text/plain"))
    }

    @Test fun doesNotSwitchToLoginPagesApiErrorsOrPlainText() {
        for (body in listOf("<html>sign in</html>", "<!DOCTYPE html>", """{"error":"unavailable"}""",
            """["missing"]""", "not a playlist", "", "#EXTM3U-not-a-playlist")) {
            assertTrue(checkStream("movie.m3u8", body, "application/vnd.apple.mpegurl") is Result.Broken)
        }
        assertTrue(checkStream("movie.mp4", "#EXTM3U\n", "video/mp4", code = 403) is Result.Broken)
    }

    @Test fun decoderRecoveryResumesFromActualPositionAndHonorsPause() {
        val active = playback.copy(startPositionMs = 20_000L, resumePlaying = true)
        val retry = active.atDecoderFailure(3_000L, false)
        assertEquals(active.copy(startPositionMs = 3_000L, resumePlaying = false), retry)
        assertEquals(0L, active.atDecoderFailure(0L, true).startPositionMs)
        assertEquals(20_000L, active.atDecoderFailure(androidx.media3.common.C.TIME_UNSET, true).startPositionMs)
    }

    @Test fun normalKnownPlaybackStillSkipsPreflight() {
        assertEquals(Result.Playable(MimeTypes.VIDEO_MP4), checkStream("movie.mp4", "", "text/plain", verify = false))
        assertTrue(requests.isEmpty())
    }

    @Test fun retriesSharedUnknownStreamExactlyOnceAndPreservesSharedIdentity() {
        val one = stream(other)
        val current = playback.copy(mix = IncluderMix(one, one, remember = true))
        assertTrue(current.canRetryHls(tried = false, separate = false))
        assertFalse(current.canRetryHls(tried = true, separate = false))
        val confirmed = current.withConfirmedHls(audio = false)
        val mix = requireNotNull(confirmed.mix)
        assertSame(mix.audio, mix.picture)
        assertEquals(MimeTypes.APPLICATION_M3U8, mix.picture.mime)
        assertFalse(confirmed.canRetryHls(tried = false, separate = false))
        assertNull(confirmed.mimeType)
        assertEquals(playback.token, confirmed.token)
    }

    @Test fun onlyOneKnownExternalFailureCanReuseTheOriginalAndKeepTheWorkingSide() {
        val audio = stream(other)
        val picture = stream(other.copy(sourceId = 3, video = Video("https://third.example/movie", "Studio C")))
        val pair = IncluderMix(audio, picture, remember = true, best = true)
        val active = playback.copy(mix = pair, mimeType = MimeTypes.APPLICATION_M3U8,
            headers = mapOf("X-Fixture" to "preserved"), resumePlaying = false)
        val restoredAudio = requireNotNull(active.recoverMixSide(FailedMixSide.Audio, original))
        assertSame(picture, restoredAudio.picture)
        assertSame(active.video, restoredAudio.audio.video)
        assertSame(active.headers, restoredAudio.audio.headers)
        assertEquals(active.mimeType, restoredAudio.audio.mime)
        assertTrue(restoredAudio.best)
        val restoredPicture = requireNotNull(active.recoverMixSide(FailedMixSide.Picture, original))
        assertSame(audio, restoredPicture.audio)
        assertSame(active.video, restoredPicture.picture.video)
        assertFalse(restoredPicture.best)
        assertNull(active.copy(mix = restoredAudio).recoverMixSide(FailedMixSide.Picture, original))
        assertNull(active.copy(mix = restoredPicture).recoverMixSide(FailedMixSide.Audio, original))
        assertNull(active.recoverMixSide(null, original))
        assertNull(active.recoverMixSide(FailedMixSide.Picture, null))
        assertNull(active.copy(mix = pair.copy(picture = audio)).recoverMixSide(FailedMixSide.Audio, original))
        val local = stream(original.copy(original = false))
        assertNull(active.copy(mix = pair.copy(picture = local)).recoverMixSide(FailedMixSide.Audio, original))
    }

    @Test fun onlyConfirmedSideIsMarkedAndOriginalSurvivesALaterSwap() {
        val sound = stream(other)
        val picture = stream(original)
        val current = playback.copy(mix = IncluderMix(sound, picture, remember = true))
        assertFalse(current.canRetryHls(tried = false, separate = false))
        assertTrue(current.canRetryHls(tried = false, separate = true))
        val dub = current.withConfirmedHls(audio = true)
        val dubMix = requireNotNull(dub.mix)
        assertSame(picture, dubMix.picture)
        assertEquals(MimeTypes.APPLICATION_M3U8, dubMix.audio.mime)
        assertNull(dub.mimeType)
        val both = dub.withConfirmedHls(audio = false)
        assertSame(dubMix.audio, requireNotNull(both.mix).audio)
        assertEquals(MimeTypes.APPLICATION_M3U8, both.mimeType)
        assertEquals(MimeTypes.APPLICATION_M3U8, playback.withConfirmedHls(audio = false).mimeType)
        assertSame(playback, playback.withConfirmedHls(audio = true))
    }
}
