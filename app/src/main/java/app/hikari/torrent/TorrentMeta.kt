package app.hikari.torrent

import app.hikari.player.VideoChoices
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * What can be told about a torrent video before it is opened: its site, release group, size, peers and quality. The
 * first guess comes from the magnet link and the title the extension gave; the .torrent file (its file list) and the
 * trackers (their peer counts) add to it. Dubs are not guessed: the audio tracks of a torrent are chosen in the player
 * once it plays.
 */
data class TorrentMeta(
    /** The info hash, lower-case hex; null for a .torrent link not read yet. */
    val hash: String? = null,
    /** The name of the torrent as the site has it, without the peers and the size the extension added. */
    val name: String = "",
    /** Source label supplied by the extension, or the host of a direct download. */
    val site: String? = null,
    /** The release group of the name: «[SubsPlease] …» → «SubsPlease». */
    val group: String? = null,
    val sizeBytes: Long? = null,
    val seeders: Int? = null,
    val leechers: Int? = null,
    /** Files in the torrent (a batch of episodes has many), when known. */
    val files: Int? = null,
    /** «1080p», «HEVC», «10-bit», «BD». */
    val tags: List<String> = emptyList(),
    val trackers: List<String> = emptyList(),
    /**
     * The peers were asked from the trackers (or the title said both how many seed and how many download); false
     * while they are being asked.
     */
    val peersChecked: Boolean = false,
    /**
     * The file of a torrent with many that the video is, by its path in the torrent — as Torrentio writes it under the
     * torrent's name: «[anti-raws]Sousou no Frieren ep.05[BDRemux].mkv», «Special/…mkv».
     */
    val file: String? = null,
    /**
     * The `&index=N` of the link counts the files as TorrServer does (an extension that asked it). Torrentio counts
     * them its own way — from 0, in the torrent's order — so its file is found by [file] instead.
     */
    val serverIndex: Boolean = true,
) {
    companion object {

        private val SIZE = Regex("""(?iu)(\d+(?:[.,]\d+)?)\s*(TiB|GiB|MiB|KiB|TB|GB|MB|KB|ТБ|ГБ|МБ|КБ|Тб|Гб|Мб|Кб)(?![\p{L}\p{N}_])""")

        /**
         * «Seeders: 125», «Сиды 45», «↑ 125», «👤 66» (Torrentio), «S: 125». A bare letter needs its colon: «Frieren
         * S2» is the second season, not two seeders.
         */
        private val SEEDERS = Regex("""(?iu)(?:(?<!\p{L})(?:seed(?:er)?s?|сид(?:ы|ов|еры|еров|ер)?|раздают|раздающих)|[↑⬆▲]|👤|\bS(?=\s*[:=]))\s*[:=]?\s*(\d{1,7})\b""")
        private val LEECHERS = Regex("""(?iu)(?:(?<!\p{L})(?:leech(?:er)?s?|peers?(?=\s*[:=])|пиры|пиров|личи|личей|качают)|[↓⬇▼]|\bL(?=\s*[:=]))\s*[:=]?\s*(\d{1,6})\b""")

        private val VIDEO_EXTENSIONS = setOf("mkv", "mp4", "avi", "webm", "m4v", "ts", "m2ts", "mov", "wmv", "flv")

        /** Icons for peers, size and source on a stats line. */
        private val STATS_ICONS = Regex("""👤\s*\d|💾|⚙""")
        private val STATS_SITE = Regex("""⚙\uFE0F?\s*(.+)$""")
        private val TRAILING_SITE = Regex("""^[^\p{L}\p{N}]*([\p{L}\p{N}][\p{L}\p{N}.-]{0,79})\s*$""")

        /** «…/[Group] Show - 05.mkv» → «mkv». */
        private fun extensionOf(line: String) = line.substringAfterLast('.', "").lowercase()

        /** Words that are the label of a number on a stats line, not part of a name. */
        private val STATS_WORDS = setOf(
            "seeders", "seeder", "seeds", "seed", "leechers", "leecher", "peers", "peer", "size", "source",
            "сиды", "сидов", "сидеры", "сидеров", "сидер", "пиры", "пиров", "личи", "личей",
            "раздают", "раздающих", "качают", "размер",
        )

        /** A number of its own on a stats line: «12», not the «7» of «7.9 GB» or the «1080» of «1080p». */
        private val BARE_COUNT = Regex("""(?<![\d.,\p{L}])(\d{1,7})(?![\d.,]|\s*[\p{L}])""")

        /**
         * The line with the peers, the size and the site among [lines], or null when the title has none.
         *
         * The icons are Torrentio's own, not a standard, so a line is taken as that one either by them or by its
         * shape: it states a size, names no file, and is data rather than prose — digits, units and at most the
         * name of the site. A torrent's own name usually reads as prose even when it carries a size, which is
         * what keeps it from being mistaken for this line.
         */
        private fun statsLineOf(lines: List<String>): String? =
            lines.firstOrNull { STATS_ICONS.containsMatchIn(it) } ?: lines.firstOrNull(::looksLikeStats)

        private fun looksLikeStats(line: String): Boolean {
            if (!SIZE.containsMatchIn(line) || extensionOf(line) in VIDEO_EXTENSIONS) return false
            val words = SIZE.replace(line, " ")
                .split(Regex("[^\\p{L}]+"))
                .filter { it.length > 1 && it.lowercase() !in STATS_WORDS }
            return words.size <= 1
        }

        /** Legacy stats lines may end in a one-word source label after the size. */
        private fun siteOnStatsLine(line: String): String? {
            val size = SIZE.find(line) ?: return null
            return TRAILING_SITE.matchEntire(line.substring(size.range.last + 1))?.groupValues?.get(1)
                ?.takeIf { it.any(Char::isLetter) }
        }

        /** Keep legacy bare seeder counts, but never borrow the size or a labelled leecher count. */
        private fun seedersOnStatsLine(line: String): Int? =
            BARE_COUNT.find(LEECHERS.replace(SIZE.replace(line, " "), " "))?.groupValues?.get(1)?.toIntOrNull()

        /** «4k HDR», «1080p», «4k DV | HDR»: the quality such extensions write on a line before the torrent's name. */
        private val QUALITY_LINE = Regex("""(?i)^(?:\d{3,4}[pi]|[248]k|hdr\d*|dv|sdr|hevc|cam|scr|tc|ts|3d|unknown|[|+/\s])+$""")
        private val GROUP = Regex("""^\s*\[([^\]]{2,40})]""")

        /**
         * The first guess, without the network: the torrent link and the title supplied by the extension.
         *
         * Some extensions write several lines - "4k HDR", the torrent's name, its file, "👤 66 💾 18.07 GB ⚙️
         * Example" and the languages - and put the hash for the name of the magnet: the name is the line after the
         * quality; the peers, the size and the site are those of the line with «👤».
         */
        fun parse(title: String, url: String): TorrentMeta {
            val magnet = if (url.startsWith("magnet:", ignoreCase = true)) magnetParams(url) else emptyMap()
            val hash = magnet["xt"]?.firstNotNullOfOrNull(::hashOf)
            // A hash for the name says nothing.
            val dn = magnet["dn"]?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() && hashOf("urn:btih:$it") == null }
            val trackers = magnet["tr"].orEmpty()
            val text = listOfNotNull(title.takeIf { it.isNotBlank() }, dn).joinToString(" ")
            val lines = title.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val stats = statsLineOf(lines)
            val head = lines.takeWhile { it !== stats }
            val described = if (head.size >= 2 && QUALITY_LINE.matches(head[0])) head.drop(1) else head
            // The numbers are those of the stats line when there is one: a name is free to hold digits of its own.
            val counted = stats ?: title
            val size = magnet["xl"]?.firstOrNull()?.toLongOrNull() ?: SIZE.find(counted)?.let(::bytesOf)
            // Named outright when the line says so; on a stats line with icons nobody knows, by the bare number.
            val seeders = SEEDERS.find(counted)?.groupValues?.get(1)?.toIntOrNull()
                ?: stats?.let(::seedersOnStatsLine)
            val leechers = LEECHERS.find(counted)?.groupValues?.get(1)?.toIntOrNull()
            val site = stats?.let(STATS_SITE::find)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
                ?: stats?.let(::siteOnStatsLine)
                ?: directDownloadHost(url)
            val name = cleanName(dn ?: described.firstOrNull() ?: title)
            // Torrentio: under the torrent's name it writes the file, when the torrent has more than one. Found by
            // the name of a video file rather than by its place, so an added line does not hide it.
            val file = described.drop(1).firstOrNull { extensionOf(it) in VIDEO_EXTENSIONS }
            val group = GROUP.find(name)?.groupValues?.get(1)?.let(::normalizeGroup)
            return TorrentMeta(
                hash = hash,
                name = name,
                site = site,
                group = group,
                sizeBytes = size,
                seeders = seeders,
                leechers = leechers,
                tags = tagsOf(text),
                trackers = trackers,
                // «👤 103» of Torrentio is the site's count of seeders only: the trackers are asked for the downloaders too.
                peersChecked = seeders != null && leechers != null,
                file = file,
                // Only a plain one-line title — what an ordinary extension writes — carries an index TorrServer
                // understands. Torrentio writes several lines and an index of its own: taken for TorrServer's, it
                // would play the wrong file of a batch, so a title like that is never read that way even if the
                // stats line is not recognised.
                serverIndex = stats == null && lines.size < 2,
            )
        }

        /** What the file list of the .torrent adds: the hash, the size, the number of files and the quality. */
        fun TorrentMeta.with(file: TorrentFileInfo): TorrentMeta = copy(
            hash = hash ?: file.hash,
            name = name.ifBlank { file.name },
            sizeBytes = file.size.takeIf { it > 0 } ?: sizeBytes,
            files = file.files.size,
            trackers = (trackers + file.trackers).distinct(),
            tags = (tags + tagsOf(file.files.joinToString(" ") { it.first.substringAfterLast('/') })).distinct(),
        )

        /** «AniLibria.TV» → «AniLibria». */
        fun normalizeGroup(raw: String): String = raw.trim().removeSuffix(".TV").removeSuffix(".tv").trim()


        /** «1080p», «HEVC», «10-bit», «BD», «WEB». */
        fun tagsOf(text: String): List<String> = buildList {
            VideoChoices.heightOf(text).takeIf { it > 0 }?.let { add("${it}p") }
            val t = text.lowercase(Locale.ROOT)
            when {
                Regex("""\b(hevc|x265|h\.?265)\b""").containsMatchIn(t) -> add("HEVC")
                Regex("""\bav1\b""").containsMatchIn(t) -> add("AV1")
                Regex("""\b(avc|x264|h\.?264)\b""").containsMatchIn(t) -> add("AVC")
            }
            if (Regex("""\b(10[ -]?bit|hi10p?)\b""").containsMatchIn(t)) add("10-bit")
            when {
                Regex("""\b(bd|bdrip|blu-?ray|bdremux|remux)\b""").containsMatchIn(t) -> add("BD")
                Regex("""\b(web-?dl|webrip|web)\b""").containsMatchIn(t) -> add("WEB")
                Regex("""\b(tvrip|hdtv|tv-?rip)\b""").containsMatchIn(t) -> add("TV")
            }
            if (Regex("""\b(dual[ -]?audio|multi[ -]?audio|multi)\b""").containsMatchIn(t)) add("Несколько дорожек")
        }

        /** The name without what the extension added to it: the peers and the size go to their own chips. */
        fun cleanName(raw: String): String {
            var s = raw
            listOf(SEEDERS, LEECHERS, SIZE).forEach { r -> s = r.replace(s, " ") }
            return s.replace(Regex("""\s*[|•·,;/-]\s*(?=[|•·,;/-]|$)"""), " ")
                .replace(Regex("""[\s|•·,;]+$"""), "")
                .replace(Regex("""\(\s*\)|\[\s*]"""), "")
                .replace(Regex("""\s{2,}"""), " ")
                .trim()
        }

        /** A tracker from a magnet is not necessarily the site that published the torrent. */
        private fun directDownloadHost(url: String): String? {
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            return uri.host?.lowercase(Locale.ROOT)?.takeIf {
                uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)
            }
        }

        /** The parameters of a magnet link; «tr» and «xt» may repeat. */
        fun magnetParams(magnet: String): Map<String, List<String>> =
            magnet.substringAfter('?', "").split('&').mapNotNull { p ->
                val k = p.substringBefore('=').lowercase().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val v = runCatching { URLDecoder.decode(p.substringAfter('=', "").replace("+", "%2B"), "UTF-8") }.getOrDefault(p.substringAfter('=', ""))
                k.substringBefore('.') to v
            }.groupBy({ it.first }, { it.second })

        /** `urn:btih:` in hex (40) or base32 (32) → lower-case hex. */
        fun hashOf(xt: String): String? {
            val h = xt.substringAfter("urn:btih:", "").trim()
            return when {
                h.length == 40 && h.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' } -> h.lowercase()
                h.length == 32 -> base32ToHex(h.uppercase())
                else -> null
            }
        }

        private fun base32ToHex(s: String): String? {
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
            var bits = 0
            var value = 0
            val out = StringBuilder()
            for (c in s) {
                val v = alphabet.indexOf(c).takeIf { it >= 0 } ?: return null
                value = (value shl 5) or v
                bits += 5
                if (bits >= 8) {
                    bits -= 8
                    out.append("%02x".format((value shr bits) and 0xFF))
                }
            }
            return out.toString().takeIf { it.length == 40 }
        }

        private fun bytesOf(m: MatchResult): Long? {
            val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
            val unit = m.groupValues[2].lowercase()
            val mult = when {
                unit.startsWith("t") || unit.startsWith("т") -> 1L shl 40
                unit.startsWith("g") || unit.startsWith("г") -> 1L shl 30
                unit.startsWith("m") || unit.startsWith("м") -> 1L shl 20
                else -> 1L shl 10
            }
            return (n * mult).toLong()
        }

        /** «1,4 ГБ», «700 МБ». */
        fun sizeText(bytes: Long): String = when {
            bytes >= 1L shl 30 -> String.format(Locale("ru"), "%.1f ГБ", bytes / (1L shl 30).toDouble())
            bytes >= 1L shl 20 -> "${bytes / (1L shl 20)} МБ"
            else -> "${(bytes / 1024).coerceAtLeast(1)} КБ"
        }
    }
}
