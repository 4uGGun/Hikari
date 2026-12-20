package app.hikari.ui.player

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncSegmentReuseTest {
    private val cache = SyncSegmentReuse(capacity = 128, maxSegmentBytes = 32)
    private var upstream = 0
    private var cacheControl: String? = null
    private val bytes = ByteArray(9) { it.toByte() }
    private val client = OkHttpClient.Builder().addInterceptor(cache.interceptor()).addInterceptor { c ->
        upstream++
        Response.Builder().request(c.request()).protocol(Protocol.HTTP_1_1)
            .code(if (c.request().header("Range") == null) 200 else 206).message("OK")
            .apply { cacheControl?.let { addHeader("Cache-Control", it) } }.body(bytes.toResponseBody()).build()
    }.build()
    private fun req(path: String = "part.ts", range: String? = null, privateHeader: Boolean = false) =
        Request.Builder().url("https://media.example/" + path)
            .apply { if (range != null) header("Range", range); if (privateHeader) header("Authorization", "Bearer fixture") }.build()
    private fun read(r: Request) = client.newCall(r).execute().use { assertArrayEquals(bytes, it.body.bytes()) }

    @Test fun exactCompletedSegmentReusedButNotAnotherRange() {
        read(req(range = "bytes=0-8"))
        read(req(range = "bytes=0-8"))
        read(req(range = "bytes=2-10"))
        assertEquals(2, upstream)
        assertEquals("reuseHits=1, reusedBytes=9", cache.counters())
    }

    @Test fun privateUncacheableAndNonSegmentsNotRetained() {
        cacheControl = "no-store"
        repeat(2) { read(req()) }
        cacheControl = null
        repeat(2) { read(req(privateHeader = true)); read(req(path = "index.m3u8")) }
        assertEquals(6, upstream)
        assertEquals("reuseHits=0, reusedBytes=0", cache.counters())
    }

    @Test fun onlyFullyConsumedSegmentsAreKept() {
        client.newCall(req()).execute().close()
        read(req())
        read(req())
        assertEquals(2, upstream)
    }
}
