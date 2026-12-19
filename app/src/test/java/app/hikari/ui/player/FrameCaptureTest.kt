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
        // Retain which verified requests supplied these PTS; do not hide the two missed seeks.
        assertEquals(listOf(20_000L, 20_300L), frames.take(2).map { it.requestedTimeMs })
        assertTrue(collectSyncFrames(Long.MAX_VALUE) { error("Invalid window") }.isEmpty())
    }

    @Test
    fun aLocalDeadlineReturnsOnlyCompletedFramesButParentCancellationPropagates() = runTest {
        val partial = collectSyncFrames(10_000L) { at ->
            delay(1_100)
            VideoFrame(at, ByteArray(32 * 32))
        }
        assertEquals(2, partial.size)
        val cancelled = withTimeoutOrNull(50L) {
            collectSyncFrames(10_000L) { awaitCancellation() }
            true
        }
        assertNull(cancelled)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun slowStartupRetainsVerifiedDensePrefixAndCancelsTheOutstandingSeekAtTheHardDeadline() = runTest {
        val start = 90_000L
        val beganAt = testScheduler.currentTime
        val requests = mutableListOf<Long>()
        val cancelled = mutableListOf<Long>()
        val frames = collectSyncFrames(start, reportProbeIssues = true) { target ->
            requests += target
            var complete = false
            try {
                // A synthetic startup, then a slower decoder whose PTS round to the encoded grid.
                delay(if (target == start) 700L else 150L)
                val index = (target - start) / SYNC_FRAME_STEP_MS
                val pts = target + if (index % 2 == 0L) 0L else 20L
                VideoFrame(pts, ByteArray(32 * 32)).also { complete = true }
            } finally {
                if (!complete) cancelled += target
            }
        }
        val completed = List(12) { start + it * SYNC_FRAME_STEP_MS }
        assertEquals(2_400L, testScheduler.currentTime - beganAt)
        assertEquals(completed + (start + 1_200L), requests)
        assertEquals(listOf(start + 1_200L), cancelled)
        assertEquals(completed, frames.map { it.requestedTimeMs })
        assertEquals(completed.mapIndexed { i, target -> target + if (i % 2 == 0) 0L else 20L },
            frames.map { it.timeMs })
    }

    @Test
    fun frameAndPcmShareOneBudgetWithoutKeepingPreviousRequestsOrCancellingPlayback() {
        val limit = SyncReadLimit(8)
        val audio = FrameReadBudget.forAudio(request.url.toString(), limit)
        val playback = OkHttpClient()
        val client = audio.fake(playback)
        assertEquals(4_000, client.callTimeoutMillis)
        client.newCall(request).execute().use { assertEquals("abcd", it.body.string()) }
        audio.close()
        assertFalse(limit.exhausted)
        FrameReadBudget(limit = limit).use { frames ->
            val video = frames.fake(playback)
            assertEquals(2_400, video.callTimeoutMillis)
            video.newCall(request).execute().use { assertEquals("abcd", it.body.string()) }
            assertTrue(limit.exhausted)
            assertThrows(IOException::class.java) { video.newCall(request).execute().close() }
        }
        assertEquals(0, playback.callTimeoutMillis)
        FrameReadBudget().use { fresh ->
            fresh.fake(playback).newCall(request).execute().use { assertEquals("abcd", it.body.string()) }
        }
    }

    @Test
    fun progressiveSeeksAcceptOnlyTheRequestedByteRange() {
        val seek = request.newBuilder().header("Range", "bytes=9000000-").build()
        fun response(first: Long): String = FrameReadBudget.forAudio(request.url.toString(), SyncReadLimit()).use { budget ->
            val client = budget.attach(OkHttpClient()).newBuilder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(206).message("Partial Content").header("Content-Range", "bytes $first-${first + 3}/9900000")
                    .body("abcd".toResponseBody()).build()
            }.build()
            client.newCall(seek).execute().use { it.body.string() }
        }
        assertEquals("abcd", response(9_000_000))
        assertThrows(IOException::class.java) { response(0L) }
    }

    @Test
    fun syncCanUseOnlyAnActiveTorrentHostAndPinsTheSelectedFileForTheWholeProbe() {
        val base = "https://torr.example"
        val hash = "a".repeat(40)
        val url = "$base/stream/release.mkv?link=$hash&index=1&play".toHttpUrl()
        val choice = IncluderChoice(
            20L, "Test", "", "", "", "", 720, Video(videoUrl = "magnet:?xt=urn:btih:$hash"), original = true,
        )
        val stream = IncluderStream(choice, Video(videoUrl = url.toString()), emptyMap(), null, null)
        assertTrue(isSyncTorrent(stream, url, base, local = false))
        assertFalse(isSyncTorrent(stream, url, base))
        assertFalse(isSyncTorrent(stream, url, "https://other.invalid", local = false))
        assertFalse(isSyncHttp(stream, url))
        assertFalse(isSyncHttp(stream, "http://127.0.0.1:8080/stream".toHttpUrl()))
        FrameReadBudget.forAudio(url.toString(), SyncReadLimit()).use { budget ->
            val client = budget.fake()
            assertFalse(client.followRedirects)
            val another = url.newBuilder().setQueryParameter("index", "2").build()
            assertThrows(IOException::class.java) { client.newCall(request.newBuilder().url(another).build()).execute().close() }
        }
    }

    @Test
    fun clippingUsesOneClockAndNeverTurnsRepeatedFramesIntoNewSamples() = runTest {
        val absolute = FrameClip(70_000)
        assertEquals(70_000L, absolute.originMs)
        assertEquals(70_016L, absolute.absoluteTime(70_016))
        assertEquals(70_112L, absolute.absoluteTime(70_112))
        val relative = FrameClip(70_000)
        assertEquals(70_016L, relative.absoluteTime(16))
        assertEquals(70_112L, relative.absoluteTime(112))
        assertNull(FrameClip(70_000).absoluteTime(21_000))
        assertNull(FrameClip(70_000).absoluteTime(Long.MAX_VALUE))
        assertEquals(0L, FrameClip(150).originMs)
        var calls = 0
        val frames = collectSyncFrames(70_000) {
            calls++
            VideoFrame(relative.absoluteTime(16)!!, ByteArray(32 * 32))
        }
        assertEquals(listOf(70_016L), frames.map { it.timeMs })
        assertEquals(5, calls)
    }

    @Test fun publicReadReasonsDistinguishRangeBudgetAndTimeoutWithoutSourceDetails() = runTest {
        val urlWithPrivateQuery = request.newBuilder().url("https://cdn.example/movie.mp4?token=redacted-me")
            .header("Range", "bytes=9000000-").build()
        FrameReadBudget().use { budget ->
            val failure = assertThrows(SyncProbeFailure::class.java) {
                budget.fake().newCall(urlWithPrivateQuery).execute().close()
            }
            assertEquals(SyncProbeIssue.SEEK_RANGE, failure.issue)
            assertFalse(failure.toString().contains("redacted-me"))
            assertNull(failure.cause)
        }
        val budget = assertThrows(SyncProbeFailure::class.java) { SyncReadLimit(0).open() }
        assertEquals(SyncProbeIssue.BUDGET, budget.issue)
        assertEquals(SyncProbeIssue.BUDGET, IOException("do not display", budget).probeIssue(SyncProbeIssue.DECODE))
        val failure = runCatching { collectSyncFrames(0, reportProbeIssues = true) { awaitCancellation() } }
            .exceptionOrNull() as SyncProbeFailure
        assertEquals(SyncProbeIssue.TIMEOUT, failure.issue)
    }

    @Test fun confirmedFramePrefixSurvivesALaterReadFailureAndParentCancellationEscapes() = runTest {
        val result = collectSyncFrames(0, reportProbeIssues = true) { at ->
            if (at >= 400) throw SyncProbeFailure(SyncProbeIssue.BUDGET)
            VideoFrame(at, ByteArray(32 * 32))
        }
        assertEquals(4, result.size)
        val parent = withTimeoutOrNull(50L) {
            collectSyncFrames(0, reportProbeIssues = true) { awaitCancellation() }
            true
        }
        assertNull(parent)
    }
}
