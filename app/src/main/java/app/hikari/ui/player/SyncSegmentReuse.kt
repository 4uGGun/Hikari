package app.hikari.ui.player

import hikari.syncnet.bg.ShadowGuard
import okhttp3.CookieJar
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer

/** Small, in-memory cache for fully consumed media segments in one experimental sync attempt.
 * Not used by foreground playback. Separate instance per side, no manifest or MP4 storage.
 * Exact request URL, Range and headers must match; never reuse incomplete or redirected reads. */
internal class SyncSegmentReuse(
    private val capacity: Int = 8 * 1024 * 1024,
    private val maxSegmentBytes: Int = 2 * 1024 * 1024,
) {
    private data class Key(val url: HttpUrl, val headers: Headers)
    private data class Entry(
        val bytes: ByteArray, val headers: Headers, val protocol: Protocol,
        val code: Int, val message: String, val type: MediaType?,
    )
    private val values = LinkedHashMap<Key, Entry>(16, .75f, true)
    private var held = 0
    private var hits = 0
    private var reused = 0L

    @Synchronized fun counters(): String = "reuseHits=" + hits + ", reusedBytes=" + reused

    private fun key(r: Request): Key? {
        if (r.method != "GET" || !r.url.isHttps || r.cacheControl.noStore || r.cacheControl.noCache ||
            r.headers.names().any { it.startsWith("If-", ignoreCase = true) }) return null
        // Do not cache playlists, keys, or whole progressive videos.
        val ext = r.url.encodedPath.substringAfterLast('.').lowercase()
        if (ext !in setOf("ts", "m4s", "cmfv", "cmfa")) return null
        return Key(r.url, r.headers)
    }

    @Synchronized private fun hit(key: Key): Entry? = values[key]?.also { hits++; reused += it.bytes.size }

    @Synchronized private fun keep(key: Key, entry: Entry) {
        if (entry.bytes.size > capacity) return
        values.put(key, entry)?.let { held -= it.bytes.size }
        held += entry.bytes.size
        val iter = values.entries.iterator()
        while (held > capacity && iter.hasNext()) {
            held -= iter.next().value.bytes.size
            iter.remove()
        }
    }

    fun interceptor(guard: ShadowGuard? = null, cookieJar: CookieJar = CookieJar.NO_COOKIES): Interceptor = Interceptor { chain ->
        val request = chain.request()
        val key = key(request) ?: return@Interceptor chain.proceed(request)
        // Bridge may add cookies after application interceptors. Don't reuse those responses.
        if (request.header("Cookie") != null || request.header("Authorization") != null ||
            !runCatching { cookieJar.loadForRequest(request.url).isEmpty() }.getOrDefault(false))
            return@Interceptor chain.proceed(request)
        guard?.checkTransport()
        hit(key)?.let { cached ->
            return@Interceptor Response.Builder().request(request).protocol(cached.protocol)
                .code(cached.code).message(cached.message).headers(cached.headers)
                .body(cached.bytes.toResponseBody(cached.type)).build()
        }
        // Inner interceptor keeps the original range checks, rate/byte limits and cancellation.
        val r = chain.proceed(request)
        val body = r.body
        val size = body.contentLength()
        val encoding = r.header("Content-Encoding")
        if (r.request.url != request.url || r.code !in listOf(200, 206) || r.cacheControl.noStore ||
            r.cacheControl.noCache || r.header("Set-Cookie") != null || r.headers.values("Vary").any { "*" in it } ||
            (encoding != null && !encoding.equals("identity", true)) ||
            size !in 1L..minOf(capacity, maxSegmentBytes).toLong()) return@Interceptor r
        val copy = Buffer()
        var saved = false
        var tooLong = false
        val collecting = object : ForwardingSource(body.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                val initial = sink.size
                val count = super.read(sink, byteCount)
                if (saved || tooLong || count <= 0L) return count
                if (copy.size + count > size) {
                    tooLong = true
                    copy.clear()
                    return count
                }
                sink.copyTo(copy, initial, count)
                if (copy.size == size) {
                    guard?.checkTransport()
                    saved = true
                    keep(key, Entry(copy.readByteArray(), r.headers, r.protocol, r.code, r.message, body.contentType()))
                }
                return count
            }
        }
        r.newBuilder().body(collecting.buffer().asResponseBody(body.contentType(), size)).build()
    }
}
