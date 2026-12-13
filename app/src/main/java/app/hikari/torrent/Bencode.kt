package app.hikari.torrent

import java.io.IOException
import java.security.MessageDigest

/**
 * The format of .torrent files and tracker answers: numbers `i42e`, strings `4:spam`, lists `l…e`, dictionaries
 * `d…e`. Strings stay bytes ([ByteArray]): file names are text, info hashes are not.
 */
object Bencode {
    class Parsed(val value: Any, internal val spans: Map<String, IntRange>)

    /**
     * Reads [data]. The bytes of the top-level values are remembered by key ([Parsed.spans]): the info hash of a
     * torrent is the SHA-1 of the bytes of its «info», exactly as they are in the file.
     */
    fun decode(data: ByteArray): Parsed {
        val spans = HashMap<String, IntRange>()
        val reader = Reader(data, spans)
        val value = reader.read(top = true)
        return Parsed(value, spans)
    }

    private class Reader(val b: ByteArray, val spans: MutableMap<String, IntRange>) {
        var i = 0

        fun read(top: Boolean = false): Any {
            if (i >= b.size) throw IOException("Обрыв данных")
            return when (val c = b[i].toInt().toChar()) {
                'i' -> {
                    i++
                    val end = indexOf('e')
                    val n = String(b, i, end - i).toLongOrNull() ?: throw IOException("Не число")
                    i = end + 1
                    n
                }
                'l' -> {
                    i++
                    val list = ArrayList<Any>()
                    while (b[i].toInt().toChar() != 'e') list += read()
                    i++
                    list
                }
                'd' -> {
                    i++
                    val map = LinkedHashMap<String, Any>()
                    while (b[i].toInt().toChar() != 'e') {
                        val key = String(read() as ByteArray, Charsets.UTF_8)
                        val start = i
                        map[key] = read()
                        if (top) spans[key] = start until i
                    }
                    i++
                    map
                }
                in '0'..'9' -> {
                    val colon = indexOf(':')
                    val len = String(b, i, colon - i).toIntOrNull() ?: throw IOException("Не длина")
                    i = colon + 1
                    if (len < 0 || i + len > b.size) throw IOException("Обрыв строки")
                    val s = b.copyOfRange(i, i + len)
                    i += len
                    s
                }
                else -> throw IOException("Не bencode: «$c»")
            }
        }

        private fun indexOf(c: Char): Int {
            var j = i
            while (j < b.size && b[j].toInt().toChar() != c) j++
            if (j >= b.size) throw IOException("Обрыв данных")
            return j
        }
    }

    fun sha1Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
}

/** What a .torrent file says without a single peer: its hash, name, files and trackers. */
data class TorrentFileInfo(
    val hash: String,
    val name: String,
    val files: List<Pair<String, Long>>,
    val trackers: List<String>,
) {
    val size: Long get() = files.sumOf { it.second }

    companion object {
        fun parse(data: ByteArray): TorrentFileInfo {
            val parsed = Bencode.decode(data)
            val root = parsed.value as? Map<*, *> ?: throw IOException("Это не .torrent")
            val info = root["info"] as? Map<*, *> ?: throw IOException("В .torrent нет info")
            val span = parsed.spans["info"] ?: throw IOException("В .torrent нет info")
            val hash = Bencode.sha1Hex(data.copyOfRange(span.first, span.last + 1))
            fun text(v: Any?) = (v as? ByteArray)?.toString(Charsets.UTF_8)
            val name = text(info["name.utf-8"]) ?: text(info["name"]).orEmpty()
            val list = info["files"] as? List<*>
            val files = if (list == null) {
                listOf(name to ((info["length"] as? Long) ?: 0L))
            } else {
                list.mapNotNull { f ->
                    val m = f as? Map<*, *> ?: return@mapNotNull null
                    val path = ((m["path.utf-8"] ?: m["path"]) as? List<*>)?.mapNotNull(::text) ?: return@mapNotNull null
                    (listOf(name) + path).joinToString("/") to ((m["length"] as? Long) ?: 0L)
                }
            }
            val trackers = buildList {
                text(root["announce"])?.let(::add)
                (root["announce-list"] as? List<*>)?.forEach { tier -> (tier as? List<*>)?.mapNotNull(::text)?.let(::addAll) }
            }.distinct()
            return TorrentFileInfo(hash, name, files, trackers)
        }
    }
}
