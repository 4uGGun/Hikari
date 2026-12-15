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
import java.io.IOException
import java.util.concurrent.TimeUnit

internal const val SYNC_FRAME_WINDOW_MS = 4_000L
private const val STEP_MS = 100L
private const val FRAME_TIMEOUT_MS = 4_000L
private const val SIDE = 32
private val audioFiles = setOf("mka", "m4a", "aac", "mp3", "oga", "opus", "flac", "wav")
private val torrentId = Regex("[0-9a-fA-F]{40}")

/** Only an already opened file on the active built-in server, not a magnet or an arbitrary local URL. */
internal fun isSyncTorrent(stream: IncluderStream, url: HttpUrl, activeBase: String?): Boolean {
    if (activeBase == null || stream.client != null || stream.headers.isNotEmpty()) return false
    val (base, hash) = TorrServerClient.streamTarget(url.toString()) ?: return false
    if (url.scheme != "http" || url.host != "127.0.0.1" || base != activeBase ||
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
): List<VideoFrame> = withContext(Dispatchers.Main.immediate) {
    val url = stream.video.videoUrl.toHttpUrlOrNull() ?: return@withContext emptyList()
    val mime = if (asHls) MimeTypes.APPLICATION_M3U8 else stream.mime ?: StreamProbe.guessMime(stream.video.videoUrl)
    if (mime?.startsWith("audio/", ignoreCase = true) == true ||
        url.pathSegments.last().substringAfterLast('.').lowercase() in audioFiles ||
        url.username.isNotEmpty() || url.password.isNotEmpty()
    ) return@withContext emptyList()
    val torrent = stream.choice.torrent || stream.torrentHash != null
    val client = if (torrent) {
        val active = context.applicationContext.container.torrServer.status.value
        if (!isSyncTorrent(stream, url, active.base?.takeIf { active.running && active.local })) return@withContext emptyList()
        torrentClient ?: return@withContext emptyList()
    } else {
        if (url.host == "localhost" || url.host.endsWith(".localhost") || url.host == "::1" ||
            url.host == "0.0.0.0" || url.host.startsWith("127.") ||
            (stream.client == null && HikariSource.declaredDub(stream.video) != null)
        ) return@withContext emptyList()
        stream.client ?: defaultClient
    }
    try {
        FrameReadBudget(only = url.takeIf { torrent }).use { budget ->
            val http = OkHttpDataSource.Factory(budget.attach(client)).setDefaultRequestProperties(stream.headers)
            val factory = DefaultMediaSourceFactory(http).setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
            val item = MediaItem.Builder().setUri(stream.video.videoUrl).setMimeType(mime).build()
            val scale = Presentation.createForWidthAndHeight(SIDE, SIDE, Presentation.LAYOUT_STRETCH_TO_FIT)
            FrameExtractor.Builder(context.applicationContext, item)
                .setMediaSourceFactory(factory)
                .setEffects(listOf(scale))
                .setSeekParameters(SeekParameters.EXACT)
                .build().use { extractor ->
                    collectSyncFrames(startMs) { position ->
                        val frame = extractor.getFrame(position).awaitFrame()
                        frame.bitmap.luma()?.let { VideoFrame(frame.presentationTimeMs, it) }
                    }
                }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }
}

/** Real PTS only: a deduplicated seek or a non-seekable source cannot manufacture a sequence. */
internal suspend fun collectSyncFrames(startMs: Long, decode: suspend (Long) -> VideoFrame?): List<VideoFrame> {
    if (startMs < 0 || startMs > Long.MAX_VALUE - SYNC_FRAME_WINDOW_MS) return emptyList()
    val frames = mutableListOf<VideoFrame>()
    try {
        withTimeoutOrNull(FRAME_TIMEOUT_MS) {
            for (offset in 0L until SYNC_FRAME_WINDOW_MS step STEP_MS) {
                currentCoroutineContext().ensureActive()
                val target = startMs + offset
                val frame = decode(target) ?: break
                if (frame.timeMs >= 0 && frame.timeMs in target - STEP_MS..target + STEP_MS &&
                    frame.timeMs > (frames.lastOrNull()?.timeMs ?: -1L)
                ) frames += frame
            }
        }
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
    } catch (_: Exception) {
        // A slow mirror or the byte limit can end a window early. The matcher checks its coverage.
    }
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

/** One budget for all requests (including server-side range fallbacks) of one extraction. */
internal class FrameReadBudget(
    private var remaining: Long = 8L * 1024 * 1024,
    private val only: HttpUrl? = null,
) : Interceptor, AutoCloseable {
    private val calls = mutableListOf<Call>()
    private var closed = false

    fun attach(client: OkHttpClient): OkHttpClient = client.newBuilder().apply {
        if (only != null) followRedirects(false).followSslRedirects(false)
        if (client.callTimeoutMillis == 0 || client.callTimeoutMillis > FRAME_TIMEOUT_MS) {
            callTimeout(FRAME_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }
    }.addInterceptor(this).build()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        synchronized(this) {
            if (closed || remaining <= 0 || calls.size >= 48 || (only != null && request.url != only)) {
                throw IOException("Frame read unavailable")
            }
            calls += chain.call()
        }
        val response = chain.proceed(request)
        val offset = request.header("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0L
        if (offset > 0L && response.code == 200) {
            response.close()
            throw IOException("Frame seek unavailable")
        }
        val body = response.body
        val source = object : ForwardingSource(body.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                val reserved = synchronized(this@FrameReadBudget) {
                    if (closed || remaining <= 0) throw IOException("Frame read limit")
                    minOf(remaining, byteCount).also { remaining -= it }
                }
                var used = 0L
                try {
                    return super.read(sink, reserved).also { used = it.coerceAtLeast(0) }
                } finally {
                    synchronized(this@FrameReadBudget) { remaining += reserved - used }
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
