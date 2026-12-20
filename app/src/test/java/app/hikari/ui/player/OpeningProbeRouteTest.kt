package app.hikari.ui.player

import androidx.media3.common.MimeTypes
import eu.kanade.tachiyomi.animesource.model.Video
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpeningProbeRouteTest {
    private val video = Video("https://fixture.invalid/opening", "opening", 720)
    private val choice = IncluderChoice(1L, "fixture", "episode", "local", "dub", "dub", 720, video)
    private val route = IncluderStream(choice, video, mapOf("X-Fixture" to "a"), null, null)

    @Test fun normalRebindMayOnlyConfirmHlsForTheOriginalStream() {
        assertTrue(sameOpeningProbeRoute(route, route))
        assertTrue(sameOpeningProbeRoute(route, route.copy()))
        val confirmed = route.copy(mime = MimeTypes.APPLICATION_M3U8)
        assertTrue(sameOpeningProbeRoute(route, confirmed))
        assertTrue(sameOpeningProbeRoute(confirmed, confirmed.copy()))
        assertFalse(sameOpeningProbeRoute(confirmed, route))
        assertFalse(sameOpeningProbeRoute(route, route.copy(mime = "video/mp4")))
    }

    @Test fun changedInputsInvalidateTheEarlierOpeningMeasurement() {
        val replacements = listOf(
            route.copy(video = video.copy()),
            route.copy(choice = choice.copy(dubKey = "other")),
            route.copy(headers = mapOf("X-Fixture" to "b")),
            route.copy(torrentHash = "different-source"),
            route.copy(client = OkHttpClient()),
        )
        for (replacement in replacements) assertFalse(sameOpeningProbeRoute(route, replacement))
        val client = OkHttpClient()
        val withClient = route.copy(client = client)
        assertTrue(sameOpeningProbeRoute(withClient, withClient.copy()))
        assertFalse(sameOpeningProbeRoute(withClient, withClient.copy(client = client.newBuilder().build())))
    }
}
