package app.hikari.torrent

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Seeders and leechers of a torrent as a tracker counts them. */
data class Peers(val seeders: Int, val leechers: Int)

/**
 * «Scrape»: a tracker tells how many peers a torrent has without joining it — what torrent sites show next to a
 * release. HTTP trackers answer at /scrape, UDP ones by BEP 15. The best answer of a few trackers wins.
 */
class TrackerScrape(baseClient: OkHttpClient) {
    private val client = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .build()

    /**
     * The peers of [hashHex] by up to [limit] of [trackers]. A tracker answers 0 and 0 for a torrent it never saw
     * (extensions put the same list of public trackers into every magnet), so such an answer counts as none: null —
     * nobody could tell, rather than «0 раздают» for a torrent that lives elsewhere.
     */
    suspend fun peers(hashHex: String, trackers: List<String>, limit: Int = 10): Peers? {
        val hash = hexToBytes(hashHex) ?: return null
        val usable = trackers.map { it.trim() }
            .filter { it.startsWith("udp://", true) || it.startsWith("http://", true) || it.startsWith("https://", true) }
            .distinct()
            .take(limit)
        if (usable.isEmpty()) return null
        val answers = coroutineScope {
            usable.map { t ->
                async {
                    withTimeoutOrNull(7_000) {
                        try {
                            if (t.startsWith("udp://", true)) udp(t, hash) else http(t, hash)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull().filter { it.seeders > 0 || it.leechers > 0 }
        }
        return answers.maxByOrNull { it.seeders }
    }

    private suspend fun http(announce: String, hash: ByteArray): Peers? {
        val scrape = scrapeUrl(announce) ?: return null
        val url = scrape.toHttpUrlOrNull()?.newBuilder()?.addEncodedQueryParameter("info_hash", percent(hash))?.build() ?: return null
        // The UDP sibling below already does this: reading the answer does not belong on the caller's thread.
        return withContext(Dispatchers.IO) {
            client.newCall(Request.Builder().url(url).build()).await().use { r ->
                if (!r.isSuccessful) null else parseHttp(r.body.bytes(), hash)
            }
        }
    }

    private suspend fun udp(announce: String, hash: ByteArray): Peers? = withContext(Dispatchers.IO) {
        val uri = URI(announce)
        val host = uri.host ?: return@withContext null
        val port = uri.port.takeIf { it > 0 } ?: return@withContext null
        DatagramSocket().use { socket ->
            socket.soTimeout = 3_000
            socket.connect(InetSocketAddress(host, port))
            // Connect: the magic protocol id, action 0 and a transaction id; the answer gives a connection id.
            val tx1 = Random.nextInt()
            val connect = ByteBuffer.allocate(16).putLong(0x41727101980L).putInt(0).putInt(tx1).array()
            socket.send(DatagramPacket(connect, connect.size))
            val buf = ByteArray(2048)
            val reply = DatagramPacket(buf, buf.size)
            socket.receive(reply)
            val r1 = ByteBuffer.wrap(buf, 0, reply.length)
            if (reply.length < 16 || r1.int != 0 || r1.int != tx1) return@withContext null
            val connection = r1.long
            // Scrape: action 2 and the hash; the answer: seeders, completed, leechers.
            val tx2 = Random.nextInt()
            val scrape = ByteBuffer.allocate(36).putLong(connection).putInt(2).putInt(tx2).put(hash).array()
            socket.send(DatagramPacket(scrape, scrape.size))
            val reply2 = DatagramPacket(buf, buf.size)
            socket.receive(reply2)
            parseUdp(buf.copyOf(reply2.length), tx2)
        }
    }

    companion object {
        /** «…/announce» → «…/scrape» (the convention of HTTP trackers); null when the address does not end so. */
        fun scrapeUrl(announce: String): String? {
            val path = announce.substringBefore('?')
            val last = path.substringAfterLast('/')
            if (!last.startsWith("announce")) return null
            return path.dropLast(last.length) + "scrape" + last.removePrefix("announce") +
                (announce.substringAfter('?', "").takeIf { it.isNotEmpty() }?.let { "?$it" } ?: "")
        }

        /** The bencoded answer of /scrape: files → hash → complete / incomplete. */
        fun parseHttp(body: ByteArray, @Suppress("UNUSED_PARAMETER") hash: ByteArray): Peers? {
            val root = runCatching { Bencode.decode(body).value as? Map<*, *> }.getOrNull() ?: return null
            val files = root["files"] as? Map<*, *> ?: return null
            // One hash was asked: its entry is the only one (the key is the raw hash).
            val m = files.values.firstOrNull() as? Map<*, *> ?: return null
            val seeders = (m["complete"] as? Long)?.toInt() ?: return null
            return Peers(seeders, (m["incomplete"] as? Long)?.toInt() ?: 0)
        }

        /** The UDP answer: action 2, the transaction id, then seeders, completed, leechers. */
        fun parseUdp(data: ByteArray, transaction: Int): Peers? {
            if (data.size < 20) return null
            val b = ByteBuffer.wrap(data)
            if (b.int != 2 || b.int != transaction) return null
            val seeders = b.int
            b.int
            val leechers = b.int
            return Peers(seeders, leechers)
        }

        fun hexToBytes(hex: String): ByteArray? {
            if (hex.length != 40) return null
            return ByteArray(20) { i -> hex.substring(i * 2, i * 2 + 2).toIntOrNull(16)?.toByte() ?: return null }
        }

        /** The raw bytes of the hash in a URL: %xx for each. */
        fun percent(bytes: ByteArray): String = bytes.joinToString("") { "%%%02X".format(it) }
    }
}
