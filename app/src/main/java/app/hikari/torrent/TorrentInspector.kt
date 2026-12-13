package app.hikari.torrent

import app.hikari.torrent.TorrentMeta.Companion.with
import app.hikari.util.Diag
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import okhttp3.Headers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Looks at a torrent video before it is opened: reads its .torrent file (a few kilobytes: the files and dubs inside)
 * and asks the trackers how many peers it has. The answers are kept a while, the same torrent is not asked twice.
 */
class TorrentInspector(private val scrape: TrackerScrape) {
    private val files = ConcurrentHashMap<String, TorrentFileInfo>()
    private val peers = ConcurrentHashMap<String, Pair<Long, Peers?>>()

    /**
     * The full picture of a torrent video: [quick] — what its link and title say; [client] and [headers] — how its
     * site is reached (cookies and all) for the .torrent file.
     */
    suspend fun inspect(quick: TorrentMeta, url: String, client: OkHttpClient, headers: Headers): TorrentMeta {
        var meta = quick
        if (url.startsWith("http", ignoreCase = true)) {
            val file = files[url] ?: try {
                download(url, client, headers).also { files[url] = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.w(TAG, ".torrent не прочитан: ${e.message}")
                null
            }
            if (file != null) meta = meta.with(file)
        }
        val hash = meta.hash
        if (!meta.peersChecked && hash != null) {
            val cached = peers[hash]?.takeIf { System.currentTimeMillis() - it.first < PEERS_TTL_MS }
            val p = if (cached != null) {
                cached.second
            } else {
                scrape.peers(hash, (PUBLIC_TRACKERS + meta.trackers).distinct()).also { peers[hash] = System.currentTimeMillis() to it }
            }
            // The source and public trackers may see different seeders. Keep the higher count.
            meta = meta.copy(
                seeders = listOfNotNull(p?.seeders, meta.seeders).maxOrNull(),
                leechers = p?.leechers ?: meta.leechers,
                peersChecked = true,
            )
        }
        return meta
    }

    private suspend fun download(url: String, client: OkHttpClient, headers: Headers): TorrentFileInfo = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).headers(headers).build()
        client.newCall(request).await().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val length = r.body.contentLength()
            if (length > MAX_TORRENT_BYTES) throw IOException("слишком большой .torrent")
            val bytes = r.body.source().use { s ->
                s.request(MAX_TORRENT_BYTES + 1)
                s.buffer.readByteArray(minOf(s.buffer.size, MAX_TORRENT_BYTES + 1))
            }
            if (bytes.size > MAX_TORRENT_BYTES) throw IOException("слишком большой .torrent")
            TorrentFileInfo.parse(bytes)
        }
    }

    private companion object {
        const val TAG = "Torrent"
        const val PEERS_TTL_MS = 10 * 60_000L
        const val MAX_TORRENT_BYTES = 4L * 1024 * 1024

        /** Big public trackers that count most anime torrents too: asked first, then the torrent's own. */
        val PUBLIC_TRACKERS = listOf(
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.stealth.si:80/announce",
            "udp://exodus.desync.com:6969/announce",
            "udp://tracker.torrent.eu.org:451/announce",
        )
    }
}
