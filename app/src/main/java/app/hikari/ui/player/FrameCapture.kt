@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.GlUtil
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.inspector.frame.FrameExtractor
import app.hikari.container
import app.hikari.player.StreamProbe
import app.hikari.sources.HikariSource
import app.hikari.torrent.TorrServerClient
import app.hikari.torrent.TorrentMeta
import app.hikari.util.Diag
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.util.concurrent.TimeUnit

internal const val SYNC_FRAME_WINDOW_MS = 4_000L
internal const val COARSE_SYNC_FRAME_STEP_MS = 1_000L
internal const val OPENING_LATE_FIRST_MS = 40_000L
internal const val OPENING_LATE_SECOND_MS = 80_000L
private const val FRAME_PTS_TOLERANCE_MS = SYNC_FRAME_STEP_MS
private const val FRAME_TIMEOUT_MS = 2_400L
internal const val MAX_SPARSE_PREROLL_MS = 4_000L
private const val SHADOW_FRAME_STARTUP_MS = 8_000L
private const val SHADOW_FRAME_TIMEOUT_CAP_MS = 45_000L
private const val SHADOW_PACED_HEADROOM_MS = 20_000L
internal const val PAUSED_FRAME_CONNECT_MS = 4_000
internal const val SYNC_ATTEMPT_REQUEST_LIMIT = 160
internal const val SYNC_SEQUENTIAL_DONOR_TIMEOUT_MS = 4 * SHADOW_FRAME_TIMEOUT_CAP_MS

/** High-bitrate selected HLS can exceed 16 MiB in a 34-second fragment before the shared
 * 96 MiB cap is reached. Only the explicit paused search gets bounded per-piece headroom.
 * Neither the rate nor the whole-attempt byte, time or seek limits change. */
internal fun frameCaptureByteCap(
    plan: SyncFrameCapturePlan,
    fastPaused: Boolean,
    sharedByteCap: Long = 96L * 1024 * 1024,
): Long =
    if (fastPaused && plan.sequentialDonor) sharedByteCap
    else (when {
        fastPaused && plan.shadowMode == ShadowFrameMode.SPARSE && plan.windowMs >= 18_000L -> 24L
        plan.extendedOpening || plan.shadowMode != null -> 16L
        else -> 8L
    }) * 1024 * 1024

/** The UI asked to sample one resolved source, not blacklist a rendition and try another. */
internal object OneShotFrameLoadPolicy : DefaultLoadErrorHandlingPolicy(0) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo) = C.TIME_UNSET
    override fun getFallbackSelectionFor(
        fallbackOptions: LoadErrorHandlingPolicy.FallbackOptions,
        loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo,
    ): LoadErrorHandlingPolicy.FallbackSelection? = null
}

/** Explicit auxiliary-CPU modes only. The legacy foreground reader keeps its original limits. */
internal enum class ShadowFrameMode(val step: Long, val side: Int, val maxWindow: Long) {
    SPARSE(400L, 32, 40_000L), FINE(100L, 32, 24_000L), DENSE(40L, 64, 18_000L),
}

/** Per-source bounds. The caller still owns the shared network budget and the attempt deadline. */
internal data class SyncFrameCapturePlan(
    val windowMs: Long = SYNC_FRAME_WINDOW_MS,
    val stepMs: Long = SYNC_FRAME_STEP_MS,
    val timeoutMs: Long = FRAME_TIMEOUT_MS,
    val lateOpening: Boolean = false,
    val lateStartMs: Long? = null,
    val shadowMode: ShadowFrameMode? = null,
    /** Applies to exactly the paused Fast Wide donor corridor; never to an active player. */
    val sequentialDonor: Boolean = false,
) {
    companion object {
        // Allow real-time media delivery plus manifest/setup and decode preroll. This budget is
        // per independent capture; the shared playback guard may still stop the entire pass earlier.
        private fun shadowTimeoutMs(windowMs: Long): Long =
            minOf(windowMs + SHADOW_FRAME_STARTUP_MS, SHADOW_FRAME_TIMEOUT_CAP_MS)

        private fun shadow(windowMs: Long, mode: ShadowFrameMode): SyncFrameCapturePlan {
            require(windowMs in 1_000L..mode.maxWindow)
            return SyncFrameCapturePlan(windowMs, mode.step, shadowTimeoutMs(windowMs), shadowMode = mode)
        }
        fun shadowSparse(windowMs: Long) = shadow(windowMs, ShadowFrameMode.SPARSE)
        fun sequentialFastDonor(windowMs: Long) = SyncFrameCapturePlan(
            windowMs, ShadowFrameMode.SPARSE.step, SYNC_SEQUENTIAL_DONOR_TIMEOUT_MS,
            shadowMode = ShadowFrameMode.SPARSE, sequentialDonor = true,
        )
        fun shadowFine(windowMs: Long = 5_000L) = shadow(windowMs, ShadowFrameMode.FINE)
        fun shadowDense(windowMs: Long = 3_000L) = shadow(windowMs, ShadowFrameMode.DENSE)
    }

    val extendedOpening: Boolean get() =
        shadowMode == null && windowMs == OpeningFrameSync.SCAN_LIMIT_MS && stepMs == COARSE_SYNC_FRAME_STEP_MS

    init {
        if (sequentialDonor) {
            require(shadowMode == ShadowFrameMode.SPARSE && stepMs == shadowMode.step &&
                windowMs == WidePlayingPlan.FAST_DONOR_CORRIDOR_MS && !lateOpening && lateStartMs == null &&
                timeoutMs in 1L..SYNC_SEQUENTIAL_DONOR_TIMEOUT_MS)
        } else if (shadowMode == null) {
            require(stepMs in SYNC_FRAME_STEP_MS..COARSE_SYNC_FRAME_STEP_MS)
            require((extendedOpening || windowMs in stepMs..20_000L) && (windowMs - 1) / stepMs < 40L)
            require(timeoutMs in 1L..(if (extendedOpening) 7_500L else 4_000L))
            require(!lateOpening || extendedOpening)
            // The owner binds a later probe to one preselected common timeline coordinate.
            require(lateStartMs == null ||
                (lateOpening && lateStartMs in OPENING_LATE_FIRST_MS..Long.MAX_VALUE / 1_000 - windowMs))
        } else {
            require(!lateOpening && lateStartMs == null && stepMs == shadowMode.step)
            require(windowMs in 1_000L..shadowMode.maxWindow)
            require(timeoutMs in 1L..shadowTimeoutMs(windowMs))
        }
    }

    fun canStartAt(startMs: Long): Boolean =
        startMs in 0L..Long.MAX_VALUE / 1_000 - windowMs && when {
            lateOpening && lateStartMs != null -> startMs == lateStartMs
            lateOpening -> startMs == OPENING_LATE_FIRST_MS || startMs == OPENING_LATE_SECOND_MS
            extendedOpening -> startMs == 0L
            else -> true
        }

    /** Seek the auxiliary decoder earlier, without moving the observation grid or the clip end. */
    fun decodeStartMs(startMs: Long, shadowPrerollMs: Long = 0L): Long {
        require(canStartAt(startMs))
        return if (shadowMode == ShadowFrameMode.SPARSE)
            startMs - shadowPrerollMs.coerceIn(0L, minOf(startMs, MAX_SPARSE_PREROLL_MS))
        else startMs
    }

    /** Allow a paused auxiliary read to resume within the unchanged hard per-window cap. */
    fun effectiveWallTimeoutMs(oneTapPaced: Boolean): Long =
        if (oneTapPaced && shadowMode != null && !sequentialDonor)
            minOf(timeoutMs + SHADOW_PACED_HEADROOM_MS, SHADOW_FRAME_TIMEOUT_CAP_MS)
        else timeoutMs

    fun canRetainOpeningDetails(startMs: Long): Boolean =
        stepMs == COARSE_SYNC_FRAME_STEP_MS && canStartAt(startMs) && (startMs == 0L || lateOpening)
}
private const val SIDE = 32
private val audioFiles = setOf("mka", "m4a", "aac", "mp3", "oga", "opus", "flac", "wav")
private val torrentId = Regex("[0-9a-fA-F]{40}")

/** Never drop a scoped client, or turn a local service URL into an ordinary HTTP probe. */
internal fun isSyncHttp(stream: IncluderStream, url: HttpUrl): Boolean =
    url.username.isEmpty() && url.password.isEmpty() && url.host != "localhost" &&
        !url.host.endsWith(".localhost") && url.host != "::1" && url.host != "0.0.0.0" &&
        !url.host.startsWith("127.") && !TorrServerClient.isStream(url) &&
        (stream.client != null || HikariSource.declaredDub(stream.video) == null)

/** Only an already opened file on the active configured server, never an arbitrary local URL. */
internal fun isSyncTorrent(stream: IncluderStream, url: HttpUrl, activeBase: String?, local: Boolean = true): Boolean {
    if (activeBase == null || stream.client != null || stream.headers.isNotEmpty()) return false
    val (base, hash) = TorrServerClient.streamTarget(url.toString()) ?: return false
    if (base != activeBase || (local && (url.scheme != "http" || url.host != "127.0.0.1")) ||
        url.username.isNotEmpty() || url.password.isNotEmpty() ||
        !TorrServerClient.isStream(url) || !url.encodedPath.startsWith("/stream/") ||
        url.querySize != 3 || url.queryParameter("index")?.toIntOrNull()?.let { it > 0 } != true ||
        !torrentId.matches(hash) || !stream.choice.torrent
    ) return false
    stream.torrentHash?.let { return it.equals(hash, ignoreCase = true) }
    // The original Playback does not retain torrentHash. A magnet carries it; .torrent files do not.
    if (!stream.choice.original) return false
    val origin = stream.choice.video.videoUrl
    if (!origin.startsWith("magnet:", ignoreCase = true)) return true
    return TorrentMeta.magnetParams(origin)["xt"].orEmpty().any { TorrentMeta.hashOf(it).equals(hash, ignoreCase = true) }
}

/**
 * Use the playing stream's policy for every request, including adaptive child playlists. Only the
 * extractor's own video renderer seeks. Never resolve a new torrent or give a restricted URL to a
 * platform decoder with its own network stack. Unavailable frames leave audio-only matching intact.
 */
internal suspend fun captureSyncFrames(
    context: Context,
    stream: IncluderStream,
    defaultClient: OkHttpClient,
    asHls: Boolean,
    startMs: Long,
    torrentClient: OkHttpClient? = null,
    limit: SyncReadLimit = SyncReadLimit(),
    reportProbeIssues: Boolean = false,
    plan: SyncFrameCapturePlan = SyncFrameCapturePlan(),
    onOpeningDetails: ((List<VideoFrame>) -> Unit)? = null,
    shadowDispatcher: CoroutineDispatcher? = null,
    shadowPrerollMs: Long = 0L,
    shadowPacedWallTime: Boolean = false,
    singleWideSocketIdle: Boolean = false,
    segmentReuse: SyncSegmentReuse? = null,
): List<VideoFrame> = withContext(shadowDispatcher ?: Dispatchers.Main.immediate) {
    fun unavailable(issue: SyncProbeIssue): List<VideoFrame> {
        if (reportProbeIssues) throw SyncProbeFailure(issue)
        return emptyList()
    }
    if (!plan.canStartAt(startMs))
        return@withContext unavailable(SyncProbeIssue.NOT_SEEKABLE)
    // These wider/higher-frequency modes are NEVER an unmetered foreground or GL fallback.
    if (plan.shadowMode != null && (limit.shadow == null || shadowDispatcher == null) ||
        plan.sequentialDonor && limit.shadow?.policy?.requiresExplicitPause != true
    ) return@withContext unavailable(SyncProbeIssue.BUDGET)
    limit.shadow?.check()
    if (limit.exhausted) {
        if (plan.shadowMode != null) Diag.i("Player", "Wide read budget exhausted before capture: " + limit.diagnosticCounters())
        return@withContext unavailable(SyncProbeIssue.BUDGET)
    }
    val url = stream.video.videoUrl.toHttpUrlOrNull() ?: return@withContext unavailable(SyncProbeIssue.SOURCE)
    val mime = if (asHls) MimeTypes.APPLICATION_M3U8 else stream.mime ?: StreamProbe.guessMime(stream.video.videoUrl)
    if (mime?.startsWith("audio/", ignoreCase = true) == true ||
        url.pathSegments.last().substringAfterLast('.').lowercase() in audioFiles
    ) return@withContext unavailable(SyncProbeIssue.NO_TRACK)
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return@withContext unavailable(SyncProbeIssue.SOURCE)
    val torrent = stream.choice.torrent || stream.torrentHash != null
    val client = if (torrent) {
        val active = context.applicationContext.container.torrServer.status.value
        if (!isSyncTorrent(stream, url, active.base?.takeIf { active.running }, active.local)) {
            return@withContext unavailable(SyncProbeIssue.SOURCE)
        }
        torrentClient ?: return@withContext unavailable(SyncProbeIssue.SOURCE)
    } else {
        if (!isSyncHttp(stream, url)) return@withContext unavailable(SyncProbeIssue.SOURCE)
        stream.client ?: defaultClient
    }
    val guardPolicy = limit.shadow?.policy
    val pacedWall = plan.shadowMode != null && shadowPacedWallTime &&
        guardPolicy?.let { it.requiresExplicitPause || (it.retryOnlyTransientStops && it.pauseReadBelowMs != null) } == true
    val wallTimeoutMs = plan.effectiveWallTimeoutMs(pacedWall)
    val fastPaused = plan.shadowMode == ShadowFrameMode.SPARSE && guardPolicy?.requiresExplicitPause == true
    val knownHlsHeight = stream.choice.height.takeIf { it > 0 && fastPaused && mime == MimeTypes.APPLICATION_M3U8 }
    val patientIdle = pacedWall && singleWideSocketIdle && !torrent
    val activeReuse = segmentReuse?.takeIf { patientIdle && mime == MimeTypes.APPLICATION_M3U8 }
    val pacedDeadlineMs = if (pacedWall) SystemClock.elapsedRealtime() + wallTimeoutMs else null
    try {
        FrameReadBudget(
            remaining = frameCaptureByteCap(plan, fastPaused, guardPolicy?.maxSourceBytes ?: 0L),
            only = url.takeIf { torrent }, limit = limit, timeoutMs = wallTimeoutMs,
            admittedReadIdleMs = if (patientIdle) 4_000 else null,
            admittedConnectMs = if (patientIdle && fastPaused) PAUSED_FRAME_CONNECT_MS else null,
            // A 2 s HLS media playlist needs about 70 requests for the full single corridor.
            // No larger shared request cap than the four old fragments had together.
            maxRequests = if (plan.sequentialDonor) SYNC_ATTEMPT_REQUEST_LIMIT else 48,
            profile = if (fastPaused) ({ stats ->
                Diag.i("Player", "Fast capture transport: sequential=" + plan.sequentialDonor +
                    ", networkRequests=" + stats.requests + ", responseHeaders=" + stats.responses +
                    ", successfulBodyBytes=" + stats.bodyBytes + ", firstResponseMs=" + stats.firstResponseMs +
                    ", elapsedMs=" + stats.wallMs)
            }) else null,
        ).use { budget ->
            val probeClient = budget.attach(client, activeReuse)
            if (plan.shadowMode != null) {
                val route = if (torrent) "torrent" else if (stream.client != null) "scoped_http" else "default_http"
                Diag.i("Player", "Wide reader: mode=${plan.shadowMode}, route=$route, hls=${mime == MimeTypes.APPLICATION_M3U8}, " +
                    "frameBudgetMs=$wallTimeoutMs, pacedWall=$pacedWall, callMs=${probeClient.callTimeoutMillis}, " +
                    "connectMs=${probeClient.connectTimeoutMillis}, readIdleMs=${probeClient.readTimeoutMillis}")
            }
            val http = OkHttpDataSource.Factory(probeClient).setDefaultRequestProperties(stream.headers)
            val factory = DefaultMediaSourceFactory(http).setLoadErrorHandlingPolicy(
                if (fastPaused) OneShotFrameLoadPolicy else DefaultLoadErrorHandlingPolicy(0),
            )
            // FrameExtractor first prepares a frame at item position zero. Start the item here,
            // not at the beginning of the episode (an unrelated HLS segment or torrent piece).
            val decodeStartMs = plan.decodeStartMs(startMs, shadowPrerollMs)
            val clip = FrameClip(decodeStartMs)
            val item = MediaItem.Builder().setUri(stream.video.videoUrl).setMimeType(mime)
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(clip.originMs)
                    .setEndPositionMs(startMs + plan.windowMs)
                    .build())
                .build()
            val deadlineMs = pacedDeadlineMs ?: (SystemClock.elapsedRealtime() + wallTimeoutMs)
            fun remainingMs(): Long {
                val left = deadlineMs - SystemClock.elapsedRealtime()
                if (left <= 0L) throw SyncProbeFailure(SyncProbeIssue.TIMEOUT)
                if (limit.exhausted) throw SyncProbeFailure(SyncProbeIssue.BUDGET)
                return left
            }
            val sequentialOpening = onOpeningDetails != null && plan.canRetainOpeningDetails(startMs)
            suspend fun readCpu(): List<VideoFrame> = try {
                remainingMs()
                factory.setDrmSessionManagerProvider { DrmSessionManager.DRM_UNSUPPORTED }
                val frames = captureCpuSyncFrames(
                    context.applicationContext, factory, item, clip.originMs, startMs, plan, deadlineMs,
                    onOpeningDetails = onOpeningDetails, identifyUnsupportedOpening = sequentialOpening,
                    shadow = limit.shadow, decodeStartMs = decodeStartMs,
                    closeAuxiliaryTransport = if (limit.shadow != null) budget::close else null,
                    requiredVideoHeight = knownHlsHeight,
                )
                if (frames.size < 4 && reportProbeIssues) throw SyncProbeFailure(SyncProbeIssue.SHORT)
                frames
            } catch (e: Exception) {
                val shadow = limit.shadow
                if (plan.shadowMode != null && (e.probeIssue(SyncProbeIssue.DECODE) == SyncProbeIssue.BUDGET ||
                        shadow?.reason == hikari.syncnet.bg.ShadowStop.IO_BUDGET)
                ) {
                    Diag.i("Player", "Wide read budget reached: mode=${plan.shadowMode}, " +
                        budget.diagnosticCounters() + ", chargedBytes=${shadow?.usage()?.sourceBytes}, " +
                        "guardByteCap=${shadow?.policy?.maxSourceBytes}")
                }
                throw e
            }
            if (limit.shadow != null) return@withContext readCpu()
            // One sequential decode supplies both cadences even on devices with working GL.
            // Never reopen a failed network/DRM/PTS/timed-out probe. A clear unsupported
            // codec/shape may use the old GPU route once, on exactly the remaining budget.
            if (sequentialOpening) {
                try { return@withContext readCpu() } catch (_: CpuOpeningFormatUnsupported) {
                    // GPU fallback would bypass raw-picture accounting and requires many random seeks.
                    if(limit.shadow!=null) return@withContext unavailable(SyncProbeIssue.DECODE)
                    currentCoroutineContext().ensureActive()
                    remainingMs()
                }
            }
            val scale = Presentation.createForWidthAndHeight(SIDE, SIDE, Presentation.LAYOUT_STRETCH_TO_FIT)
            try {
                FrameExtractor.Builder(context.applicationContext, item)
                    .setMediaSourceFactory(factory)
                    .setEffects(listOf(scale))
                    .setSeekParameters(SeekParameters.EXACT)
                    .build().use { extractor ->
                        val glPlan = if (sequentialOpening) plan.copy(timeoutMs = remainingMs()) else plan
                        collectSyncFrames(startMs, reportProbeIssues, glPlan, allowGlFallback = !sequentialOpening) { position ->
                            val frame = extractor.getFrame(position - clip.originMs).awaitFrame()
                            val time = clip.absoluteTime(frame.presentationTimeMs) ?: return@collectSyncFrames null
                            frame.bitmap.luma()?.let { VideoFrame(time, it) }
                        }
                    }
            } catch (_: GlFrameFallbackRequested) {
                readCpu()
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (reportProbeIssues && plan.shadowMode != null && e is SyncProbeFailure && e.earlyEmptyTransportTimeout)
            throw e
        unavailable(e.probeIssue(SyncProbeIssue.DECODE))
    }
}

/**
 * Seeks are item-relative, but effects can see the period clock. Establish the coordinate system
 * once from the first PTS. Keep the two candidates disjoint and never retime a repeated frame.
 */
internal class FrameClip(startMs: Long) {
    val originMs = if (startMs > SYNC_FRAME_WINDOW_MS + FRAME_PTS_TOLERANCE_MS) startMs else 0L
    private var offset: Long? = null

    fun absoluteTime(ptsMs: Long): Long? {
        if (ptsMs < 0L || ptsMs > Long.MAX_VALUE - originMs) return null
        val shift = offset ?: when {
            originMs == 0L || ptsMs in originMs - FRAME_PTS_TOLERANCE_MS..originMs + FRAME_PTS_TOLERANCE_MS -> 0L
            ptsMs <= FRAME_PTS_TOLERANCE_MS -> originMs
            else -> return null
        }.also { offset = it }
        return ptsMs + shift
    }
}

/** Real PTS only: a deduplicated seek or a non-seekable source cannot manufacture a sequence. */
internal suspend fun collectSyncFrames(
    startMs: Long, reportProbeIssues: Boolean = false, plan: SyncFrameCapturePlan = SyncFrameCapturePlan(),
    allowGlFallback: Boolean = false,
    decode: suspend (Long) -> VideoFrame?,
): List<VideoFrame> {
    if (!plan.canStartAt(startMs)) return emptyList()
    val frames = mutableListOf<VideoFrame>()
    var badSeeks = 0
    var issue = SyncProbeIssue.SHORT
    try {
        val finished = withTimeoutOrNull(plan.timeoutMs) {
            for (offset in 0L until plan.windowMs step plan.stepMs) {
                currentCoroutineContext().ensureActive()
                val target = startMs + offset
                val frame = decode(target)
                if (frame == null) {
                    issue = SyncProbeIssue.NOT_SEEKABLE
                    break
                }
                // Coarser requests do not loosen validation of the actual presentation time.
                if (frame.timeMs >= 0 && frame.timeMs in target - FRAME_PTS_TOLERANCE_MS..target + FRAME_PTS_TOLERANCE_MS &&
                    frame.timeMs > (frames.lastOrNull()?.timeMs ?: -1L) &&
                    (!plan.lateOpening || frame.timeMs in startMs until startMs + plan.windowMs)
                ) {
                    frames += frame.copy(requestedTimeMs = target)
                    badSeeks = 0
                } else if (++badSeeks >= 4 && frames.size < 2) {
                    issue = SyncProbeIssue.NOT_SEEKABLE
                    break // This source keeps returning the first frame despite precise seeks.
                }
            }
            true
        } ?: false
        if (!finished) issue = SyncProbeIssue.TIMEOUT
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        issue = SyncProbeIssue.TIMEOUT
    } catch (e: Exception) {
        if (allowGlFallback && frames.size < 4 && e.isGlProbeFailure()) throw GlFrameFallbackRequested()
        issue = e.probeIssue(SyncProbeIssue.DECODE)
    }
    // A discarded range, bad presentation clock or real decode error is not "no match"
    // and must not trigger the next opening window, even if a few frames preceded it.
    if (plan.lateOpening && issue != SyncProbeIssue.SHORT && !usableCpuFramePrefix(issue, frames.size)) {
        if (reportProbeIssues) throw SyncProbeFailure(issue)
        return emptyList()
    }
    // Four observations are the minimum to attempt a visual match. Preserve useful partial reads.
    if (reportProbeIssues && frames.size < 4) throw SyncProbeFailure(issue)
    return frames
}

/** Retry only a known GPU processing error, never DRM, network, seek or timeout failures. */
private class GlFrameFallbackRequested : Exception()

internal fun Throwable.isGlProbeFailure(): Boolean {
    var next: Throwable? = this
    repeat(12) {
        val cause = next ?: return false
        if (cause is GlUtil.GlException) return true
        next = cause.cause
    }
    return false
}

private suspend fun ListenableFuture<FrameExtractor.Frame>.awaitFrame(): FrameExtractor.Frame =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel(true) }
        addListener({
            if (continuation.isActive) continuation.resumeWith(runCatching { get() })
        }, Runnable::run)
    }

private fun Bitmap.luma(): ByteArray? {
    if (width != SIDE || height != SIDE || isRecycled) return null
    val cpu = if (config == Bitmap.Config.HARDWARE) copy(Bitmap.Config.ARGB_8888, false) ?: return null else this
    val pixels = IntArray(SIDE * SIDE)
    try {
        cpu.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
    } finally {
        // Media3 owns the original and may reuse it if two positions resolve to the same frame.
        if (cpu !== this) cpu.recycle()
    }
    return ByteArray(pixels.size) { i ->
        val rgb = pixels[i]
        val y = 77 * (rgb ushr 16 and 255) + 150 * (rgb ushr 8 and 255) + 29 * (rgb and 255)
        (y ushr 8).toByte()
    }
}

/** One alignment attempt only. Never hold media, URLs, credentials or clients between attempts. */
internal class SyncReadLimit(private var bytes: Long = 48L * 1024 * 1024,
    val shadow:hikari.syncnet.bg.ShadowGuard?=null) {
    private var requests = SYNC_ATTEMPT_REQUEST_LIMIT
    val exhausted get() = synchronized(this) { bytes <= 0 || requests <= 0 }

    @Synchronized
    fun diagnosticCounters() = "sharedRemainingBytes=$bytes, sharedRemainingRequests=$requests"

    @Synchronized
    fun open() {
        if (bytes <= 0 || requests <= 0) throw SyncProbeFailure(SyncProbeIssue.BUDGET)
        requests--
    }

    @Synchronized
    fun reserve(count: Long): Long {
        if (bytes <= 0) throw SyncProbeFailure(SyncProbeIssue.BUDGET)
        return minOf(bytes, count).also { bytes -= it }
    }

    @Synchronized
    fun refund(count: Long) { bytes += count }
}

private val syncRequestedByteRange = Regex("bytes=([0-9]{1,19})-([0-9]{0,19})", RegexOption.IGNORE_CASE)
private val syncDeliveredByteRange = Regex("bytes ([0-9]{1,19})-([0-9]{1,19})/([0-9]{1,19}|\\*)", RegexOption.IGNORE_CASE)

/** A valid top-level 200 is fine, but a positioned read must really start at that byte.
 * A matching start alone is insufficient: reject impossible ends, contradictory lengths
 * or content encodings before Media3 can interpret any partial bytes as a seek. */
internal fun matchesSyncByteResponse(
    status: Int, requested: String?, delivered: String?, encoding: String?, bodyLength: Long,
): Boolean {
    val request = requested?.let { syncRequestedByteRange.matchEntire(it) ?: return false }
    val start = request?.groupValues?.get(1)?.let { it.toLongOrNull() ?: return false } ?: 0L
    val requestedEnd = request?.groupValues?.get(2)?.takeIf(String::isNotEmpty)
        ?.let { it.toLongOrNull() ?: return false }
    if (requestedEnd != null && requestedEnd < start) return false
    if (status != 206) return start == 0L && delivered == null
    if (encoding != null && !encoding.equals("identity", true)) return false
    val answer = syncDeliveredByteRange.matchEntire(delivered ?: return false) ?: return false
    val first = answer.groupValues[1].toLongOrNull() ?: return false
    val last = answer.groupValues[2].toLongOrNull() ?: return false
    val total = answer.groupValues[3].takeUnless { it == "*" }?.let { it.toLongOrNull() ?: return false }
    if (first != start || last < first || total != null && last >= total ||
        requestedEnd != null && last > requestedEnd
    ) return false
    val lengthMinusOne = last - first
    return lengthMinusOne < Long.MAX_VALUE && (bodyLength == -1L || bodyLength == lengthMinusOne + 1L)
}

/** Never carry request details, headers, URL labels or original errors to the journal. */
internal data class FrameReadProfile(
    val requests: Int, val responses: Int, val bodyBytes: Long, val firstResponseMs: Long?, val wallMs: Long,
)

/** One bounded HTTP capture, with limits also shared across both streams and all windows. */
internal class FrameReadBudget(
    private var remaining: Long = 8L * 1024 * 1024,
    private val only: HttpUrl? = null,
    private val limit: SyncReadLimit = SyncReadLimit(),
    private val timeoutMs: Long = FRAME_TIMEOUT_MS,
    private val admittedReadIdleMs: Int? = null,
    private val admittedConnectMs: Int? = null,
    private val maxRequests: Int = 48,
    private val profile: ((FrameReadProfile) -> Unit)? = null,
) : Interceptor, AutoCloseable {
    init { require(maxRequests in 1..SYNC_ATTEMPT_REQUEST_LIMIT) }
    private val calls = mutableListOf<Call>()
    private var closed = false
    private val openedNs = System.nanoTime()
    private var responses = 0
    private var bodyBytes = 0L
    private var firstResponseMs: Long? = null
    private fun elapsedMs() = (System.nanoTime() - openedNs) / 1_000_000L

    companion object {
        fun forAudio(url: String, limit: SyncReadLimit): FrameReadBudget {
            val parsed = requireNotNull(url.toHttpUrlOrNull())
            return FrameReadBudget(12L * 1024 * 1024, parsed.takeIf { TorrServerClient.isStream(it) }, limit, 4_000L)
        }
    }

    fun diagnosticCounters(): String {
        val local = synchronized(this) { "captureRemainingBytes=$remaining, captureCalls=${calls.size}" }
        return "$local, " + limit.diagnosticCounters()
    }

    fun attach(client: OkHttpClient, reuse: SyncSegmentReuse? = null): OkHttpClient = client.newBuilder().apply {
        limit.shadow?.let { g ->
            // Creating a client does no I/O and must not wait on the pacing gate.
            // Every actual exchange is checked at the interceptor below.
            val t=g.policy.maxTransportTimeoutMs.toLong()
            connectTimeout(admittedConnectMs?.toLong() ?: t, TimeUnit.MILLISECONDS)
            readTimeout(admittedReadIdleMs?.toLong() ?: t, TimeUnit.MILLISECONDS)
            // Auxiliary background HTTP client only; no global DNS/proxy/header modifications.
        }
        if (only != null) followRedirects(false).followSslRedirects(false)
        if (client.callTimeoutMillis == 0 || client.callTimeoutMillis > timeoutMs) {
            callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        }
        if (reuse != null) addInterceptor(reuse.interceptor(limit.shadow, client.cookieJar))
    }.addInterceptor(this).build()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        synchronized(this) {
            limit.shadow?.checkTransport()
            if (closed || (only != null && request.url != only)) throw SyncProbeFailure(SyncProbeIssue.SOURCE)
            if (remaining <= 0 || calls.size >= maxRequests) throw SyncProbeFailure(SyncProbeIssue.BUDGET)
            limit.open()
            calls += chain.call()
        }
        val transport = limit.shadow?.let { guard ->
            val timeout = guard.ioTimeoutMs()
            fun bound(existing: Int, cap: Int) = if (existing <= 0) cap else minOf(existing, cap)
            // Bound the actual socket operation as well as the derived client defaults. A scoped
            // upstream interceptor (for example the TorrServer player) can override those defaults.
            // Owner heartbeat still controls admission and cancellation; an admitted socket
            // read may wait a little longer, within the whole capture/call deadline.
            chain.withConnectTimeout(bound(chain.connectTimeoutMillis(), admittedConnectMs ?: timeout), TimeUnit.MILLISECONDS)
                .withReadTimeout(bound(chain.readTimeoutMillis(), admittedReadIdleMs ?: timeout), TimeUnit.MILLISECONDS)
        } ?: chain
        val response = transport.proceed(request)
        if (profile != null) synchronized(this) {
            responses++
            if (firstResponseMs == null) firstResponseMs = elapsedMs()
        }
        val requestedRange = request.header("Range")
        if (response.code == 401 || response.code == 403 || response.code == 404) {
            response.close()
            throw SyncProbeFailure(SyncProbeIssue.SOURCE)
        }
        if (response.code == 416 && requestedRange != null || response.isSuccessful &&
            !matchesSyncByteResponse(response.code, requestedRange, response.header("Content-Range"),
                response.header("Content-Encoding"), response.body.contentLength())
        ) {
            response.close()
            throw SyncProbeFailure(SyncProbeIssue.SEEK_RANGE)
        }
        val body = response.body
        val source = object : ForwardingSource(body.source()) {
            private var received = 0L
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (byteCount == 0L) return 0L
                if (body.contentLength() == received) return -1L
                val reserved = synchronized(this@FrameReadBudget) {
                    if (closed) throw SyncProbeFailure(SyncProbeIssue.SOURCE)
                    if (remaining <= 0) throw SyncProbeFailure(SyncProbeIssue.BUDGET)
                    limit.reserve(minOf(remaining, byteCount, limit.shadow?.policy?.maxReadChunk?.toLong() ?: Long.MAX_VALUE)).also { remaining -= it }
                }
                var used = 0L
                try {
                    // On the independent loader thread; never throttle the foreground Media3 client.
                    limit.shadow?.chargeRead(reserved)
                    return super.read(sink, reserved).also {
                        used = it.coerceAtLeast(0)
                        received += used
                    }
                } finally {
                    synchronized(this@FrameReadBudget) {
                        remaining += reserved - used
                        limit.refund(reserved - used)
                        if (profile != null) bodyBytes += used
                    }
                }
            }
        }.buffer()
        return response.newBuilder().body(source.asResponseBody(body.contentType(), body.contentLength())).build()
    }

    override fun close() {
        val (pending, stats) = synchronized(this) {
            if (closed) return
            closed = true
            val stats = profile?.let {
                FrameReadProfile(calls.size, responses, bodyBytes, firstResponseMs, elapsedMs())
            }
            calls.toList().also { calls.clear() } to stats
        }
        pending.forEach { it.cancel() }
        if (stats != null) runCatching { profile?.invoke(stats) }
    }
}
