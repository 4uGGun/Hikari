package eu.kanade.tachiyomi.torrentutils

import eu.kanade.tachiyomi.torrentutils.model.TorrentInfo
import kotlinx.coroutines.runBlocking

/**
 * What torrent extensions call: a magnet link or a link to a .torrent goes to the app's TorrServer, which tells
 * what files are inside. The videos the extension makes of them (`magnet:?…&index=N`) are played through it too.
 */
object TorrentUtils {
    /** Set by the app; null — torrents are off. */
    @Volatile
    var backend: (suspend (url: String, title: String) -> TorrentInfo)? = null

    suspend fun getTorrentInfo(url: String, title: String): TorrentInfo {
        val b = backend ?: throw UnsupportedOperationException("Торренты выключены: включите TorrServer в «Настройки → Торренты»")
        return b(url, title)
    }

    /**
     * Extensions built for forks where getTorrentInfo is not a suspend function call this signature (a suspend
     * function gets an extra Continuation parameter on the JVM).
     */
    @Deprecated(
        message = "Only for binary compatibility with extensions where getTorrentInfo is not a suspend function",
        level = DeprecationLevel.HIDDEN,
    )
    @JvmName("getTorrentInfo")
    fun blockingShimForGetTorrentInfo(url: String, title: String): TorrentInfo = runBlocking { getTorrentInfo(url, title) }
}
