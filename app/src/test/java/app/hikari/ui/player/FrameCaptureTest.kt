package app.hikari.ui.player

import androidx.media3.common.C
import app.hikari.sources.HikariNetwork
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import eu.kanade.tachiyomi.animesource.model.Video
import hikari.syncnet.bg.ShadowGuard
import hikari.syncnet.bg.ShadowPolicy
import hikari.syncnet.bg.ShadowStop
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer
import java.net.InetAddress
import java.net.Proxy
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
import java.io.InterruptedIOException
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class FrameCaptureTest {
    @Test fun prerollIsOptInSparseOnlyAndNeverSeeksBeforeZero() {
        val p = SyncFrameCapturePlan.shadowSparse(35_200)
        assertEquals(0L, p.decodeStartMs(2_900, 4_000))
        assertEquals(100L, p.decodeStartMs(100))
        assertEquals(100L, p.decodeStartMs(100, Long.MIN_VALUE))
        assertEquals(404_798L, p.decodeStartMs(408_798, Long.MAX_VALUE))
        assertEquals(408_798L, SyncFrameCapturePlan.shadowFine().decodeStartMs(408_798, 4_000))
        assertEquals(408_798L, SyncFrameCapturePlan.shadowDense().decodeStartMs(408_798, 4_000))
        assertEquals(408_798L, SyncFrameCapturePlan().decodeStartMs(408_798, 4_000))
    }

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
    fun lateOpeningAllowsOnlyTwoFixedBoundedWindowsAndRealAbsolutePts() = runTest {
        val regular = SyncFrameCapturePlan(windowMs = 40_000, stepMs = 1_000, timeoutMs = 7_500)
        val late = regular.copy(lateOpening = true)
        assertTrue(regular.canStartAt(0))
        assertFalse(regular.canStartAt(40_000))
        assertFalse(late.canStartAt(0))
        assertFalse(late.canStartAt(39_999))
        assertTrue(late.canStartAt(40_000))
        assertTrue(late.canStartAt(80_000))
        assertFalse(late.canStartAt(120_000))
        assertThrows(IllegalArgumentException::class.java) { SyncFrameCapturePlan(lateOpening = true) }
        assertThrows(IllegalArgumentException::class.java) { late.copy(timeoutMs = 7_501) }

        val origin = 80_000L
        val relative = FrameClip(origin)
        assertEquals(origin + 16L, relative.absoluteTime(16L))
        assertEquals(origin + 117L, relative.absoluteTime(117L))
        val absolute = FrameClip(origin)
        assertEquals(origin + 16L, absolute.absoluteTime(origin + 16L))
        assertEquals(origin + 117L, absolute.absoluteTime(origin + 117L))
        assertNull(FrameClip(origin).absoluteTime(origin / 2))

        val frames = collectSyncFrames(origin, reportProbeIssues = true, plan = late) { request ->
            VideoFrame(if (request == origin) origin - 1L else request + 13L, ByteArray(1024))
        }
        assertEquals(39, frames.size)
        assertEquals(81_013L, frames.first().timeMs)
        assertEquals(119_013L, frames.last().timeMs)
    }

    @Test
    fun aPlannedMiddleOrEndingWindowUsesOnlyItsBoundAbsoluteStart() = runTest {
        val start = 683_617L
        val base = SyncFrameCapturePlan(windowMs = 40_000, stepMs = 1_000, timeoutMs = 7_500)
        val middle = base.copy(lateOpening = true, lateStartMs = start)
        assertThrows(IllegalArgumentException::class.java) { base.copy(lateStartMs = start) }
        assertThrows(IllegalArgumentException::class.java) { middle.copy(lateStartMs = 39_999L) }
        assertThrows(IllegalArgumentException::class.java) { middle.copy(lateStartMs = Long.MAX_VALUE) }
        assertTrue(middle.canStartAt(start))
        assertTrue(middle.canRetainOpeningDetails(start))
        assertFalse(middle.canStartAt(40_000L))
        assertFalse(middle.canStartAt(start + 1L))
        assertTrue(collectSyncFrames(start + 1L, plan = middle) { error("Unplanned seek") }.isEmpty())

        val clip = FrameClip(start)
        assertEquals(start, clip.originMs)
        val frames = collectSyncFrames(start, reportProbeIssues = true, plan = middle) { request ->
            val relative = request - start + 24L
            VideoFrame(checkNotNull(clip.absoluteTime(relative)), ByteArray(1024))
        }
        assertEquals(40, frames.size)
        assertEquals(start + 24L, frames.first().timeMs)
        assertEquals(start + 39_024L, frames.last().timeMs)
        assertTrue(frames.all { it.timeMs in start until start + middle.windowMs })
    }

    @Test
    fun realRangeErrorCannotTurnAPartialLateWindowIntoAnOpeningMiss() = runTest {
        val plan = SyncFrameCapturePlan(windowMs = 40_000, stepMs = 1_000, timeoutMs = 7_500, lateOpening = true)
        val error = runCatching {
            collectSyncFrames(OPENING_LATE_FIRST_MS, reportProbeIssues = true, plan = plan) { at ->
                if (at - OPENING_LATE_FIRST_MS >= 4_000L) throw SyncProbeFailure(SyncProbeIssue.SEEK_RANGE)
                VideoFrame(at, ByteArray(1024))
            }
        }.exceptionOrNull() as? SyncProbeFailure
        assertEquals(SyncProbeIssue.SEEK_RANGE, error?.issue)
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
    fun coarseSamplingRequestsOnePerSecondWithoutFakingDecoderTimestamps() = runTest {
        val plan = SyncFrameCapturePlan(windowMs = 12_000L, stepMs = COARSE_SYNC_FRAME_STEP_MS, timeoutMs = 3_500L)
        val requested = mutableListOf<Long>()
        val frames = collectSyncFrames(0L, reportProbeIssues = true, plan = plan) { at ->
            requested += at
            val pts = when (at) {
                1_000L -> 16L // The first returned frame repeated.
                2_000L -> at + 150L // Still rejected even though coarse targets are a second apart.
                else -> at + 16L
            }
            VideoFrame(pts, ByteArray(32 * 32))
        }
        val wants = List(12) { it * 1_000L }
        val valid = wants.filterNot { it == 1_000L || it == 2_000L }
        assertEquals(wants, requested)
        assertEquals(valid, frames.map { it.requestedTimeMs })
        assertEquals(valid.map { it + 16L }, frames.map { it.timeMs })
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun coarseAndRefinedCapturesKeepTheirOwnBoundedCadenceAndParentDeadline() = runTest {
        val plan = SyncFrameCapturePlan(windowMs = 6_000L, stepMs = COARSE_SYNC_FRAME_STEP_MS, timeoutMs = 425L)
        val start = testScheduler.currentTime
        val frames = collectSyncFrames(300L, reportProbeIssues = true, plan = plan) { at ->
            delay(100L)
            VideoFrame(at + 12L, ByteArray(32 * 32))
        }
        assertEquals(425L, testScheduler.currentTime - start)
        assertEquals(listOf(312L, 1312L, 2312L, 3312L), frames.map { it.timeMs })
        val refine = SyncFrameCapturePlan(windowMs = 600L, timeoutMs = 180L)
        val fine = collectSyncFrames(2_900L, plan = refine) { at ->
            VideoFrame(at + 12L, ByteArray(32 * 32))
        }
        assertEquals(List(6) { 2_900L + it * 100L }, fine.map { it.requestedTimeMs })
        val parent = withTimeoutOrNull(50L) {
            collectSyncFrames(0L, reportProbeIssues = true, plan = plan) { awaitCancellation() }
            true
        }
        assertNull(parent)
    }

    @Test
    fun pausedSelectedHighBitrateFragmentFitsOneReadWithoutIncreasingWholeJobCap() {
        val window = SyncFrameCapturePlan.shadowSparse(33_600L)
        val profile = ShadowPolicy.pausedOneShot()
        val mega = 1024L * 1024L
        assertEquals(96L * mega, profile.maxSourceBytes)
        assertEquals(16L * mega, frameCaptureByteCap(window, fastPaused = false))
        assertEquals(24L * mega, frameCaptureByteCap(window, fastPaused = true))
        assertEquals(16L * mega, frameCaptureByteCap(SyncFrameCapturePlan.shadowSparse(10_800L), fastPaused = true))
        assertEquals(16L * mega, frameCaptureByteCap(SyncFrameCapturePlan.shadowFine(), fastPaused = true))
        val payload = 18 * mega // 4.5 Mbps for 33.6 seconds.
        streamFixture(List(3) { payload.toInt() }) { server ->
            val selected = Request.Builder().url(server.url("/selected.ts")).build()
            val upstream = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
            fun read(cap: Long, shared: SyncReadLimit): Long = FrameReadBudget(remaining = cap, limit = shared, timeoutMs = 10_000L).use { lease ->
                lease.attach(upstream).newCall(selected).execute().use { reply ->
                    val scratch = Buffer()
                    var total = 0L
                    while (true) {
                        val count = reply.body.source().read(scratch, 64L * 1024)
                        if (count < 0L) break
                        total += count
                        scratch.clear()
                    }
                    total
                }
            }
            val short = assertThrows(SyncProbeFailure::class.java) {
                read(frameCaptureByteCap(window, false), SyncReadLimit(profile.maxSourceBytes))
            }
            assertEquals(SyncProbeIssue.BUDGET, short.issue)
            // Simulate being near the end of the aggregate limit, not a larger job budget.
            val remaining = SyncReadLimit(payload + 1L)
            assertEquals(payload, read(frameCaptureByteCap(window, true), remaining))
            val exhausted = assertThrows(SyncProbeFailure::class.java) {
                read(frameCaptureByteCap(window, true), remaining)
            }
            assertEquals(SyncProbeIssue.BUDGET, exhausted.issue)
            assertEquals(3, server.requestCount)
        }
    }

    private fun streamFixture(sizes: List<Int>, block: (MockWebServer) -> Unit) {
        MockWebServer().use { server ->
            server.start(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0)
            for (size in sizes) server.enqueue(MockResponse.Builder().body(Buffer().write(ByteArray(size))).build())
            block(server)
        }
    }

    @Test
    fun sequentialDonorKeepsTheOldAttemptCapsAcrossMoreThan48HlsRequests() {
        val cap = 96L * 1024 * 1024
        val plan = SyncFrameCapturePlan.sequentialFastDonor(WidePlayingPlan.FAST_DONOR_CORRIDOR_MS)
        assertEquals(180_000L, plan.effectiveWallTimeoutMs(oneTapPaced = true))
        assertEquals(cap, frameCaptureByteCap(plan, fastPaused = true, sharedByteCap = cap))
        assertEquals(10_600L, plan.decodeStartMs(14_600L, 4_000))
        assertThrows(IllegalArgumentException::class.java) {
            SyncFrameCapturePlan.shadowSparse(WidePlayingPlan.FAST_DONOR_CORRIDOR_MS)
        }
        assertThrows(IllegalArgumentException::class.java) { plan.copy(sequentialDonor = false) }
        assertThrows(IllegalArgumentException::class.java) { plan.copy(windowMs = plan.windowMs + 1L) }
        val global = SyncReadLimit(cap)
        val profiles = mutableListOf<FrameReadProfile>()
        val picture = FrameReadBudget(limit = global)
        picture.use {
            repeat(10) { picture.fake().newCall(request).execute().use { assertEquals("abcd", it.body.string()) } }
        }
        val donor = FrameReadBudget(limit = global, maxRequests = SYNC_ATTEMPT_REQUEST_LIMIT, profile = { profiles += it })
        donor.use {
            val client = donor.fake()
            repeat(150) { client.newCall(request).execute().use { assertEquals("abcd", it.body.string()) } }
            val exhausted = assertThrows(SyncProbeFailure::class.java) {
                client.newCall(request).execute().close()
            }
            assertEquals(SyncProbeIssue.BUDGET, exhausted.issue)
        }
        donor.close() // Media3 release and parent lease close cannot double-log.
        val profile = profiles.single()
        assertEquals(150, profile.requests)
        assertEquals(150, profile.responses)
        assertEquals(600L, profile.bodyBytes)
        assertTrue(checkNotNull(profile.firstResponseMs) in 0L..profile.wallMs)
    }

    @Test
    fun onlyExplicitPauseCanUseConnectHeadroomAndStillHonorsGuardCancellation() {
        val g = ShadowGuard(ShadowPolicy.pausedOneShot(), { 0L }, { error("No wait needed") }, 0L)
        val playback = OkHttpClient.Builder().connectTimeout(15L, TimeUnit.SECONDS).build()
        FrameReadBudget(limit = SyncReadLimit(8L, g), admittedReadIdleMs = PAUSED_FRAME_CONNECT_MS,
            admittedConnectMs = PAUSED_FRAME_CONNECT_MS).use { budget ->
            val auxiliary = budget.attach(playback).newBuilder().addInterceptor { c ->
                assertEquals(4_000, c.connectTimeoutMillis())
                assertEquals(4_000, c.readTimeoutMillis())
                Response.Builder().request(c.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body("abcd".toResponseBody()).build()
            }.build()
            auxiliary.newCall(request).execute().use { assertEquals("abcd", it.body.string()) }
            g.stop(ShadowStop.ROUTE_CHANGED)
            assertThrows(CancellationException::class.java) { auxiliary.newCall(request).execute().close() }
        }
        assertEquals(15_000, playback.connectTimeoutMillis)
    }

    @Test
    fun pausedFramePolicyHasNoRetryFloor() {
        assertEquals(0, OneShotFrameLoadPolicy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))
    }

    @Test
    fun partialByteResponseMustHaveTheRealLengthExtentAndRequestedStart() {
        fun accepted(status: Int, request: String?, answer: String?, length: Long, encoding: String? = null) =
            matchesSyncByteResponse(status, request, answer, encoding, length)
        assertTrue(accepted(200, null, null, 100L))
        assertTrue(accepted(200, "bytes=0-", null, 100L))
        assertTrue(accepted(206, "bytes=10-19", "bytes 10-19/100", 10L))
        assertTrue(accepted(206, "bytes=10-", "bytes 10-19/*", -1L))
        assertFalse(accepted(200, "bytes=10-", null, 100L))
        assertFalse(accepted(206, "bytes=10-19", "bytes 9-19/100", 11L))
        assertFalse(accepted(206, "bytes=10-19", "bytes 10-20/100", 11L))
        assertFalse(accepted(206, "bytes=10-", "bytes 10-9/100", 0L))
        assertFalse(accepted(206, "bytes=10-", "bytes 10-19/19", 10L))
        assertFalse(accepted(206, "bytes=10-", "bytes 10-19/100", 3L))
        assertFalse(accepted(206, "bytes=10-", "bytes 10-19/100", 10L, "gzip"))
    }

    @Test
    fun capturePlanCannotWidenPastItsMediaNetworkOrSeekBounds() {
        assertThrows(IllegalArgumentException::class.java) {
            SyncFrameCapturePlan(windowMs = 20_001L, stepMs = COARSE_SYNC_FRAME_STEP_MS)
        }
        assertThrows(IllegalArgumentException::class.java) { SyncFrameCapturePlan(windowMs = 4_001L) }
        assertThrows(IllegalArgumentException::class.java) { SyncFrameCapturePlan(stepMs = 99L) }
        assertThrows(IllegalArgumentException::class.java) { SyncFrameCapturePlan(timeoutMs = 4_001L) }
        assertFalse(SyncFrameCapturePlan().canStartAt(Long.MAX_VALUE / 1_000L))
    }

    @Test
    fun shadowSegmentAllowanceScalesWithTheWindowWithoutRelaxingLegacyBounds() {
        assertEquals(9_000L, SyncFrameCapturePlan.shadowSparse(1_000L).timeoutMs)
        assertEquals(26_000L, SyncFrameCapturePlan.shadowSparse(18_000L).timeoutMs)
        assertEquals(42_500L, SyncFrameCapturePlan.shadowSparse(34_500L).timeoutMs)
        assertEquals(45_000L, SyncFrameCapturePlan.shadowSparse(40_000L).timeoutMs)
        assertEquals(28_400L, SyncFrameCapturePlan.shadowFine(20_400L).timeoutMs)
        assertEquals(22_000L, SyncFrameCapturePlan.shadowDense(14_000L).timeoutMs)
        val sparse = SyncFrameCapturePlan.shadowSparse(34_500L)
        assertEquals(3_000L, sparse.copy(timeoutMs = 3_000L).timeoutMs)
        assertThrows(IllegalArgumentException::class.java) { sparse.copy(timeoutMs = 42_501L) }
        assertThrows(IllegalArgumentException::class.java) {
            SyncFrameCapturePlan.shadowSparse(40_000L).copy(timeoutMs = 45_001L)
        }
        assertEquals(2_400L, SyncFrameCapturePlan().timeoutMs)
        assertThrows(IllegalArgumentException::class.java) {
            SyncFrameCapturePlan(40_000L, COARSE_SYNC_FRAME_STEP_MS, 7_501L)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun pacedWideReaderFinishesTheRealPtsWindowBeyondTheOldPerCaptureDeadline() = runTest {
        val window = 34_500L
        val start = 25_173L
        val plan = SyncFrameCapturePlan.shadowSparse(window)
        val targets = CpuFrameTargets(start, plan)
        val expected = (0L until window step 400L).map { start + it }
        val frames = withTimeoutOrNull(plan.timeoutMs) {
            delay(3_200L) // Manifest, seek and decoder setup in the fake reader.
            for (at in expected) {
                delay(400L) // A source supplying this clip at real-time speed.
                targets.offer((at + 29L) * 1_000L) { ByteArray(1024) }
            }
            targets.frames()
        }
        assertEquals(38_000L, testScheduler.currentTime)
        assertTrue(targets.complete)
        assertEquals(expected, frames?.map { it.requestedTimeMs })
        assertEquals(expected.map { it + 29L }, frames?.map { it.timeMs })
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun optedInPacedWallAllowanceIncludesBufferWaitButNeverChangesTheSampledWindow() = runTest {
        val start = 210_000L
        val window = 18_000L
        val plan = SyncFrameCapturePlan.shadowSparse(window)
        assertEquals(26_000L, plan.effectiveWallTimeoutMs(false))
        assertEquals(45_000L, plan.effectiveWallTimeoutMs(true))
        assertEquals(45_000L, SyncFrameCapturePlan.shadowSparse(40_000L).effectiveWallTimeoutMs(true))
        assertEquals(2_400L, SyncFrameCapturePlan().effectiveWallTimeoutMs(true))

        val expected = (0L until window step plan.stepMs).map { start + it }
        suspend fun read(pacedWall: Boolean): List<VideoFrame>? = withTimeoutOrNull(plan.effectiveWallTimeoutMs(pacedWall)) {
            val targets = CpuFrameTargets(start, plan)
            delay(4_000L)
            for ((i, at) in expected.withIndex()) {
                if (i == 16) delay(9_000L) // Foreground buffer temporarily owns the connection.
                delay(plan.stepMs)
                targets.offer((at + 26L) * 1_000L) { ByteArray(1024) }
            }
            targets.frames()
        }
        assertNull(read(false))
        val began = testScheduler.currentTime
        val rows = checkNotNull(read(true))
        assertEquals(31_000L, testScheduler.currentTime - began)
        assertEquals(expected, rows.map { it.requestedTimeMs })
        assertEquals(expected.map { it + 26L }, rows.map { it.timeMs })
    }

    @Test
    fun longerWholeCallStillCapsEachAuxiliarySocketReadAndLeavesActivePlaybackClientAlone() {
        val stage = SyncFrameCapturePlan.shadowSparse(34_500L)
        val g = ShadowGuard(ShadowPolicy.oneTapWide(), { 0L }, { error("Unexpected throttle in four-byte test") }, 0L)
        val playback = OkHttpClient.Builder()
            .connectTimeout(15L, TimeUnit.SECONDS).readTimeout(20L, TimeUnit.SECONDS)
            // Mimic the existing TorrServer/other scoped client timeout override.
            .addInterceptor { chain -> chain.withReadTimeout(2, TimeUnit.MINUTES).proceed(chain.request()) }
            .build()
        val limit = SyncReadLimit(4L, g)
        FrameReadBudget(limit = limit, timeoutMs = stage.effectiveWallTimeoutMs(true)).use { budget ->
            val auxiliary = budget.attach(playback).newBuilder().addInterceptor { chain ->
                assertEquals(1_000, chain.connectTimeoutMillis())
                assertEquals(1_000, chain.readTimeoutMillis())
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body("abcd".toResponseBody()).build()
            }.build()
            assertEquals(45_000, auxiliary.callTimeoutMillis)
            auxiliary.newCall(request).execute().use { assertEquals("abcd", it.body.string()) }
            assertTrue(limit.exhausted)
            g.stop(ShadowStop.LOW_BUFFER)
            assertThrows(CancellationException::class.java) {
                auxiliary.newCall(request).execute().close()
            }
        }
        assertEquals(0, playback.callTimeoutMillis)
        assertEquals(15_000, playback.connectTimeoutMillis)
        assertEquals(20_000, playback.readTimeoutMillis)
    }

    @Test
    fun auxiliaryLoaderInterruptDuringRateLimitStaysLocalWithoutSpendingMoreBytes() {
        var clock = 0L
        var waits = 0
        val g = ShadowGuard(
            ShadowPolicy.oneTapWide().copy(readBytesPerSec = 1_000, maxReadChunk = 4),
            { clock },
            { millis ->
                if (++waits == 1) throw InterruptedException("fake Media3 loader cancellation")
                clock += millis
            },
            0L,
        )
        g.chargeRead(4L) // Spend the one-chunk burst so the next request must wait.
        val duringWait = AtomicReference<Throwable?>()
        val withInterruptFlag = AtomicReference<Throwable?>()
        val loader = Thread {
            duringWait.set(runCatching { g.chargeRead(4L) }.exceptionOrNull())
            // The interrupted rate-limit sleep must restore the thread's flag for Media3.
            withInterruptFlag.set(runCatching { g.ioTimeoutMs() }.exceptionOrNull())
        }.apply { isDaemon = true; start() }
        loader.join(2_000L)
        assertFalse(loader.isAlive)
        assertTrue(duringWait.get() is InterruptedIOException)
        assertTrue(withInterruptFlag.get() is InterruptedIOException)
        assertNull(g.reason)
        assertEquals(4L, g.usage().sourceBytes)

        g.chargeRead(4L) // A subsequent seek/new load in the same attempt still proceeds normally.
        assertEquals(8L, g.usage().sourceBytes)
        g.stop(ShadowStop.LOW_BUFFER)
        assertThrows(CancellationException::class.java) { g.chargeRead(1L) }
        assertEquals(ShadowStop.LOW_BUFFER, g.reason)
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
