@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import android.content.Context
import android.graphics.Bitmap
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.inspector.frame.FrameExtractor
import app.hikari.container
import app.hikari.player.StreamProbe
import app.hikari.sources.HikariSource
import app.hikari.torrent.TorrServerClient
import app.hikari.torrent.TorrentMeta
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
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
private const val STEP_MS = SYNC_FRAME_STEP_MS
private const val FRAME_TIMEOUT_MS = 2_400L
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
): List<VideoFrame> = withContext(Dispatchers.Main.immediate) {
    fun unavailable(issue: SyncProbeIssue): List<VideoFrame> {
        if (reportProbeIssues) throw SyncProbeFailure(issue)
        return emptyList()
    }
    if (startMs !in 0L..Long.MAX_VALUE / 1_000 - SYNC_FRAME_WINDOW_MS)
        return@withContext unavailable(SyncProbeIssue.NOT_SEEKABLE)
    if (limit.exhausted) return@withContext unavailable(SyncProbeIssue.BUDGET)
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
    try {
        FrameReadBudget(only = url.takeIf { torrent }, limit = limit).use { budget ->
            val http = OkHttpDataSource.Factory(budget.attach(client)).setDefaultRequestProperties(stream.headers)
            val factory = DefaultMediaSourceFactory(http).setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
            // FrameExtractor first prepares a frame at item position zero. Start the item here,
            // not at the beginning of the episode (an unrelated HLS segment or torrent piece).
            val clip = FrameClip(startMs)
            val item = MediaItem.Builder().setUri(stream.video.videoUrl).setMimeType(mime)
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(clip.originMs)
                    .setEndPositionMs(startMs + SYNC_FRAME_WINDOW_MS)
                    .build())
                .build()
            val scale = Presentation.createForWidthAndHeight(SIDE, SIDE, Presentation.LAYOUT_STRETCH_TO_FIT)
            FrameExtractor.Builder(context.applicationContext, item)
                .setMediaSourceFactory(factory)
                .setEffects(listOf(scale))
                .setSeekParameters(SeekParameters.EXACT)
                .build().use { extractor ->
                    collectSyncFrames(startMs, reportProbeIssues) { position ->
                        val frame = extractor.getFrame(position - clip.originMs).awaitFrame()
                        val time = clip.absoluteTime(frame.presentationTimeMs) ?: return@collectSyncFrames null
                        frame.bitmap.luma()?.let { VideoFrame(time, it) }
                    }
                }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        unavailable(e.probeIssue(SyncProbeIssue.DECODE))
    }
}

/**
 * Seeks are item-relative, but effects can see the period clock. Establish the coordinate system
 * once from the first PTS. Keep the two candidates disjoint and never retime a repeated frame.
 */
internal class FrameClip(startMs: Long) {
    val originMs = if (startMs > SYNC_FRAME_WINDOW_MS + STEP_MS) startMs else 0L
    private var offset: Long? = null

    fun absoluteTime(ptsMs: Long): Long? {
        if (ptsMs < 0L || ptsMs > Long.MAX_VALUE - originMs) return null
        val shift = offset ?: when {
            originMs == 0L || ptsMs in originMs - STEP_MS..originMs + STEP_MS -> 0L
            ptsMs <= STEP_MS -> originMs
            else -> return null
        }.also { offset = it }
        return ptsMs + shift
    }
}

/** Real PTS only: a deduplicated seek or a non-seekable source cannot manufacture a sequence. */
internal suspend fun collectSyncFrames(
    startMs: Long, reportProbeIssues: Boolean = false, decode: suspend (Long) -> VideoFrame?,
): List<VideoFrame> {
    if (startMs < 0 || startMs > Long.MAX_VALUE - SYNC_FRAME_WINDOW_MS) return emptyList()
    val frames = mutableListOf<VideoFrame>()
    var badSeeks = 0
    var issue = SyncProbeIssue.SHORT
    try {
        val finished = withTimeoutOrNull(FRAME_TIMEOUT_MS) {
            for (offset in 0L until SYNC_FRAME_WINDOW_MS step STEP_MS) {
                currentCoroutineContext().ensureActive()
                val target = startMs + offset
                val frame = decode(target)
                if (frame == null) {
                    issue = SyncProbeIssue.NOT_SEEKABLE
                    break
                }
                if (frame.timeMs >= 0 && frame.timeMs in target - STEP_MS..target + STEP_MS &&
                    frame.timeMs > (frames.lastOrNull()?.timeMs ?: -1L)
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
        issue = e.probeIssue(SyncProbeIssue.DECODE)
    }
    // Four observations are the minimum to attempt a visual match. Preserve useful partial reads.
    if (reportProbeIssues && frames.size < 4) throw SyncProbeFailure(issue)
    return frames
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
internal class SyncReadLimit(private var bytes: Long = 48L * 1024 * 1024) {
    private var requests = 160
    val exhausted get() = synchronized(this) { bytes <= 0 || requests <= 0 }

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

/** One bounded HTTP capture, with limits also shared across both streams and all windows. */
internal class FrameReadBudget(
    private var remaining: Long = 8L * 1024 * 1024,
    private val only: HttpUrl? = null,
    private val limit: SyncReadLimit = SyncReadLimit(),
    private val timeoutMs: Long = FRAME_TIMEOUT_MS,
) : Interceptor, AutoCloseable {
    private val calls = mutableListOf<Call>()
    private var closed = false

    companion object {
        fun forAudio(url: String, limit: SyncReadLimit): FrameReadBudget {
            val parsed = requireNotNull(url.toHttpUrlOrNull())
            return FrameReadBudget(12L * 1024 * 1024, parsed.takeIf { TorrServerClient.isStream(it) }, limit, 4_000L)
        }
    }

    fun attach(client: OkHttpClient): OkHttpClient = client.newBuilder().apply {
        if (only != null) followRedirects(false).followSslRedirects(false)
        if (client.callTimeoutMillis == 0 || client.callTimeoutMillis > timeoutMs) {
            callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        }
    }.addInterceptor(this).build()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        synchronized(this) {
            if (closed || (only != null && request.url != only)) throw SyncProbeFailure(SyncProbeIssue.SOURCE)
            if (remaining <= 0 || calls.size >= 48) throw SyncProbeFailure(SyncProbeIssue.BUDGET)
            limit.open()
            calls += chain.call()
        }
        val response = chain.proceed(request)
        val offset = request.header("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0L
        if (response.isSuccessful && (offset > 0L || response.code == 206)) {
            val first = response.header("Content-Range")?.substringAfter("bytes ", "")?.substringBefore('-')?.toLongOrNull()
            if (response.code != 206 || first != offset) {
                response.close()
                throw SyncProbeFailure(SyncProbeIssue.SEEK_RANGE)
            }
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
                    limit.reserve(minOf(remaining, byteCount)).also { remaining -= it }
                }
                var used = 0L
                try {
                    return super.read(sink, reserved).also {
                        used = it.coerceAtLeast(0)
                        received += used
                    }
                } finally {
                    synchronized(this@FrameReadBudget) {
                        remaining += reserved - used
                        limit.refund(reserved - used)
                    }
                }
            }
        }.buffer()
        return response.newBuilder().body(source.asResponseBody(body.contentType(), body.contentLength())).build()
    }

    override fun close() {
        val pending = synchronized(this) {
            closed = true
            calls.toList().also { calls.clear() }
        }
        pending.forEach { it.cancel() }
    }
}
