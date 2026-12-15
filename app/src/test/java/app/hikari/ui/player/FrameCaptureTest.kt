package app.hikari.ui.player

import app.hikari.sources.HikariNetwork
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class FrameCaptureTest {
    private val request = Request.Builder().url("https://cdn.example/movie.mp4").build()

    // Reply in the interceptor. Tests use no network, video, device decoder or application accounts.
    private fun FrameReadBudget.fake(client: OkHttpClient = OkHttpClient()) =
        attach(client).newBuilder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("abcd".toResponseBody()).build()
        }.build()

    @Test
    fun budgetIsSharedAcrossRequestsAndClosedWithTheCapture() {
        val budget = FrameReadBudget(6)
        val client = budget.fake()
        client.newCall(request).execute().use { assertEquals("abcd", it.body.string()) }
        assertThrows(IOException::class.java) {
            client.newCall(request).execute().use { it.body.string() }
        }
        budget.close()
        assertThrows(IOException::class.java) { client.newCall(request).execute().close() }
    }

    @Test
    fun cancellingASessionAbortsOnlyItsCallsAndRejectsLateRetries() {
        val budget = FrameReadBudget()
        val client = budget.fake()
        val inFlight = client.newCall(request)
        inFlight.execute().use {
            budget.close()
            assertTrue(inFlight.isCanceled())
        }
        assertThrows(IOException::class.java) { client.newCall(request).execute().close() }
        FrameReadBudget().use { other ->
            other.fake().newCall(request).execute().use { assertEquals("abcd", it.body.string()) }
        }
    }

    @Test
    fun ignoredRangesAndUndeclaredPackageHostsFailWithoutTryingAnUnrestrictedClient() {
        FrameReadBudget().use { budget ->
            val client = budget.fake(HikariNetwork(setOf("cdn.example")).client())
            val outside = request.newBuilder().url("https://other.invalid/file.mp4").build()
            assertThrows(IOException::class.java) { client.newCall(outside).execute().close() }
            val ignored = request.newBuilder().header("Range", "bytes=9000000-").build()
            assertThrows(IOException::class.java) { client.newCall(ignored).execute().close() }
            client.newCall(request).execute().use { assertEquals("abcd", it.body.string()) }
        }
    }

    @Test
    fun onlyExistingTorrentFilesOnTheActiveLocalServerCanBeSampled() {
        val base = "http://127.0.0.1:8090"
        val hash = "a".repeat(40)
        val url = "$base/stream/release.mkv?link=$hash&index=1&play".toHttpUrl()
        val choice = IncluderChoice(
            20L, "Test", "", "", "", "", 720, Video(videoUrl = "magnet:?xt=urn:btih:$hash"), original = true,
        )
        val stream = IncluderStream(choice, Video(videoUrl = url.toString()), emptyMap(), null, null)
        assertTrue(isSyncTorrent(stream, url, base))
        assertTrue(isSyncTorrent(stream.copy(torrentHash = hash), url, base))
        assertFalse(isSyncTorrent(stream, url, null))
        assertFalse(isSyncTorrent(stream, url, "http://127.0.0.1:8091"))
        assertFalse(isSyncTorrent(stream.copy(torrentHash = "b".repeat(40)), url, base))
        assertFalse(isSyncTorrent(stream, url.newBuilder().encodedPath("/stream-other").build(), base))
        assertFalse(isSyncTorrent(stream, url.newBuilder().removeAllQueryParameters("index").build(), base))
        FrameReadBudget(only = url).use { limit ->
            val client = limit.fake()
            assertFalse(client.followRedirects)
            assertThrows(IOException::class.java) { client.newCall(request).execute().close() }
        }
    }

    @Test
    fun actualPresentationTimesSurviveWhileDuplicatesAndImpossibleSeeksAreRemoved() = runTest {
        val requested = mutableListOf<Long>()
        val frames = collectSyncFrames(20_000L) { at ->
            requested += at
            val pts = when (at) {
                20_100L -> 20_015L // Media3 returned the same frame.
                20_200L -> 0L // Stream ignored the seek.
                else -> at + 15
            }
            VideoFrame(pts, ByteArray(32 * 32))
        }
        assertEquals(40, requested.size)
        assertEquals(23_900L, requested.last())
        assertEquals(38, frames.size)
        assertEquals(listOf(20_015L, 20_315L), frames.take(2).map { it.timeMs })
        assertTrue(collectSyncFrames(Long.MAX_VALUE) { error("Invalid window") }.isEmpty())
    }

    @Test
    fun aLocalDeadlineReturnsOnlyCompletedFramesButParentCancellationPropagates() = runTest {
        val partial = collectSyncFrames(10_000L) { at ->
            delay(1_100)
            VideoFrame(at, ByteArray(32 * 32))
        }
        assertEquals(3, partial.size)
        val cancelled = withTimeoutOrNull(50L) {
            collectSyncFrames(10_000L) { awaitCancellation() }
            true
        }
        assertNull(cancelled)
    }
}
