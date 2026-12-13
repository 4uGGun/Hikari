package app.hikari.data

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request

/**
 * The covers of «Избранное» kept on the phone: they show without the internet and whatever the image cache
 * throws away. [fetch] downloads a cover with the source's own headers and client.
 */
class OfflineCovers(private val dir: File, private val fetch: (url: String, sourceId: Long?) -> Request, private val calls: Call.Factory) {
    /** The kept file of [url]; null — not kept (yet). */
    fun local(url: String?): File? {
        if (url.isNullOrBlank()) return null
        return fileOf(url).takeIf { it.isFile && it.length() > 0 }
    }

    /** Keeps the covers of [favorites] (url to source) and forgets the ones no longer there. */
    suspend fun keep(favorites: Map<String, Long?>) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val wanted = favorites.keys.map { fileOf(it).name }.toSet()
        dir.listFiles()?.forEach { if (it.name !in wanted && it.name.endsWith(EXT)) it.delete() }
        for ((url, source) in favorites) {
            val file = fileOf(url)
            if (file.isFile && file.length() > 0) continue
            runCatching {
                calls.newCall(fetch(url, source)).execute().use { r ->
                    if (!r.isSuccessful) return@use
                    val type = r.header("Content-Type").orEmpty()
                    if (type.isNotEmpty() && !type.startsWith("image")) return@use
                    val tmp = File(dir, file.name + ".part")
                    tmp.outputStream().use { out -> r.body.byteStream().copyTo(out) }
                    if (tmp.length() > 0) tmp.renameTo(file) else tmp.delete()
                }
            }
        }
    }

    private fun fileOf(url: String): File = File(dir, key(url) + EXT)

    companion object {
        private const val EXT = ".img"

        internal fun key(url: String): String =
            MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
