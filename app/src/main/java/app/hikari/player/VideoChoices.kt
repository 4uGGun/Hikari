package app.hikari.player

import eu.kanade.tachiyomi.animesource.model.Video

/** One video of one server, placed by its dub and quality. [height] is 0 when the source did not say («Авто»). */
data class VideoVariant(
    val hoster: Int,
    val video: Int,
    val dubKey: String,
    val dub: String,
    val height: Int,
)

/** One dub across all servers of the episode. */
data class DubOption(val key: String, val name: String, val variants: List<VideoVariant>) {
    /** Its qualities, the best first; «Авто» (0) last. */
    val qualities: List<Int> = variants.map { it.height }.distinct().sortedWith(VideoChoices.QualityOrder)
    val best: Int get() = qualities.first()

    fun has(height: Int): Boolean = variants.any { it.height == height }
}

/** The quality chosen in the player. It stays for the next episodes while the player is open. */
sealed interface QualityPick {
    /** Nothing chosen: another dub starts in the quality that plays now, if it has it, else in its best. */
    data object Auto : QualityPick

    /** «Лучшее»: the highest quality of the dub. */
    data object Best : QualityPick

    data class Height(val height: Int) : QualityPick
}

/**
 * The videos of an episode as «dub × quality». Sources mix them up in different ways: a server per dub with
 * videos named «1080p», one list of «AniLibria 1080p»-like videos, servers with «Kodik: AniDUB (720p)» inside.
 * The dub is what is left of the server and video names without the quality words; the quality is the
 * video's resolution or the one its name mentions.
 */
class VideoChoices(
    val variants: List<VideoVariant>,
    /**
     * Dub keys of the servers still loading, when each server is a dub of its own («AniLibria», «AniDUB»…): they
     * will be dubs, so the player splits «Озвучка» and «Качество» from the start instead of once they load.
     */
    val pendingDubs: Set<String> = emptySet(),
) {
    /** Dubs in the source's order. */
    val dubs: List<DubOption> = variants
        .groupBy { it.dubKey }
        .map { (key, list) -> DubOption(key, list.first().dub.ifBlank { OTHER_DUB }, list) }

    /**
     * The source has several dubs (or will have, by the servers still loading): the player shows «Качество» and
     * «Озвучка» instead of one list of videos.
     */
    val multiDub: Boolean get() = (dubs.map { it.key } + pendingDubs).distinct().size > 1

    fun variantAt(hoster: Int, video: Int): VideoVariant? = variants.firstOrNull { it.hoster == hoster && it.video == video }

    fun dub(key: String?): DubOption? = key?.let { k -> dubs.firstOrNull { it.key == k } }

    /** Qualities of the dub [dubKey], or of all dubs when it is unknown. */
    fun qualities(dubKey: String?): List<Int> =
        (dub(dubKey)?.variants ?: variants).map { it.height }.distinct().sortedWith(QualityOrder)

    /** Dubs that have [height]. */
    fun dubsWith(height: Int): List<DubOption> = dubs.filter { it.has(height) }

    /** The dub to play [height] in: [preferred] when it has this quality, else the first dub that has it. */
    fun dubWith(height: Int, preferred: String?): DubOption? =
        dub(preferred)?.takeIf { it.has(height) } ?: dubsWith(height).firstOrNull()

    /** The quality [pick] means for the dub [dubKey]; [current] — the quality playing now. */
    fun heightFor(dubKey: String?, pick: QualityPick, current: Int?): Int? {
        val available = qualities(dubKey)
        if (available.isEmpty()) return null
        val wanted = when (pick) {
            QualityPick.Best -> null
            QualityPick.Auto -> current
            is QualityPick.Height -> pick.height
        }
        return wanted?.takeIf { it in available } ?: available.first()
    }

    /**
     * The videos to try, in order, for the dub [dubKey] (any dub when null) in the quality [pick]: every server
     * that has this dub in this quality, so a dead one is replaced by the next.
     */
    fun target(dubKey: String?, pick: QualityPick, current: Int?): List<VideoVariant> {
        val height = heightFor(dubKey, pick, current) ?: return emptyList()
        val pool = dub(dubKey)?.variants ?: variants
        return pool.filter { it.height == height }
    }

    companion object {
        /** Name of the videos whose dub could not be told. */
        const val OTHER_DUB = "Без названия"

        /** All torrents of an episode are one choice in «Озвучка». */
        private const val TORRENTS = "торренты"
        private const val TORRENTS_NAME = "Торренты"

        /** Higher first, unknown («Авто») last. */
        val QualityOrder: Comparator<Int> = compareBy<Int> { it <= 0 }.thenByDescending { it }

        private val WORD = Regex("[\\p{L}\\p{N}]+")
        private val P_HEIGHT = Regex("(\\d{3,4})[pi](?:\\d{2,3})?")
        private val WH = Regex("\\d{3,4}x(\\d{3,4})")
        private val KNOWN_HEIGHTS = setOf(144, 240, 288, 360, 480, 540, 576, 720, 1080, 1440, 2160, 4320)

        /**
         * [hosters] — the server names and their videos (null while a server is loading), as the player has them.
         * The server name only counts when there are several servers: the only one says nothing about the dub.
         *
         * When a server lists several dubs in its video names, the servers are mirrors: the same dub on two of
         * them is one dub (and one server stands in for the other). Otherwise a server can be a dub of its own,
         * and its name is kept with the video's: «Kodik 1080p» on «AniLibria» and on «AniDUB» stay two dubs.
         */
        fun of(hosters: List<Pair<String, List<Video>?>>, loading: List<Boolean> = hosters.map { it.second == null }): VideoChoices {
            val multiHoster = hosters.size > 1
            val mirrors = hosters.any { (_, videos) ->
                videos.orEmpty().map { VideoPreference.dubKey(it.videoTitle) }.filter { it.isNotEmpty() }.distinct().size > 1
            }
            val variants = hosters.flatMapIndexed { h, (hosterName, videos) ->
                val server = hosterName.takeIf { multiHoster && it != VideoResolver.PLACEHOLDER }.orEmpty()
                videos.orEmpty().mapIndexed { v, video ->
                    val (key, name) = if (app.hikari.torrent.TorrServerClient.isTorrent(video.videoUrl) ||
                        app.hikari.sources.HikariSource.isPackageTorrent(video.videoUrl)
                    ) {
                        // Torrents are not told apart by dub: one is picked in «Видео», its audio track once it plays.
                        TORRENTS to TORRENTS_NAME
                    } else {
                        app.hikari.sources.HikariSource.declaredDub(video)
                            ?.let { VideoPreference.dubKey(it).ifBlank { it.lowercase() } to it }
                            ?: dubOf(server, video.videoTitle, mirrors)
                    }
                    VideoVariant(h, v, key, name, heightOf(video, hosterName))
                }
            }
            // The servers loaded so far are dubs by their names (their videos only say the quality): the ones still
            // loading are dubs too. With servers named after players (Kodik, Sibnet) and the dubs in the video names,
            // nothing is guessed — the split would come and go.
            val serversAreDubs = multiHoster && !mirrors && variants.all { v ->
                namesDub(hosters[v.hoster].first) && v.dubKey == VideoPreference.dubKey(hosters[v.hoster].first)
            }
            val pending = if (!serversAreDubs) emptySet() else hosters.indices
                .filter { loading.getOrElse(it) { false } && hosters[it].second == null && namesDub(hosters[it].first) }
                .map { VideoPreference.dubKey(hosters[it].first) }
                .toSet()
            return VideoChoices(variants, pending)
        }

        /** Words of server names that say nothing of the dub: «Сервер 1», «Player 2», «Зеркало», «Резерв». */
        private val GENERIC_SERVER = Regex("сервер|server|плеер|player|зеркало|mirror|резерв|резервный|backup|основной|main|источник|source|видео|video|\\d+")

        /** The server name [name] can name a dub: something is left after the generic words and the quality. */
        private fun namesDub(name: String): Boolean =
            name != VideoResolver.PLACEHOLDER && VideoPreference.dubKey(name).split(' ').any { it.isNotEmpty() && !GENERIC_SERVER.matches(it) }

        /**
         * The dub of a video on the server [hosterName]: its key (to compare) and its name (to show).
         * [mirrors] — the servers are mirrors, the video name alone tells the dub when it has one.
         */
        fun dubOf(hosterName: String, videoTitle: String, mirrors: Boolean = false): Pair<String, String> {
            val titleKey = VideoPreference.dubKey(videoTitle)
            val hosterKey = VideoPreference.dubKey(hosterName)
            if (mirrors && titleKey.isNotEmpty()) return titleKey to dubTitle(videoTitle)
            val titleWords = titleKey.split(' ').filter { it.isNotEmpty() }.toSet()
            val hosterWords = hosterKey.split(' ').filter { it.isNotEmpty() }.toSet()
            return when {
                hosterWords.isEmpty() -> titleKey to dubTitle(videoTitle)
                titleWords.isEmpty() -> hosterKey to dubTitle(hosterName)
                // «AniLibria» server with «AniLibria 1080p» videos.
                titleWords.containsAll(hosterWords) -> titleKey to dubTitle(videoTitle)
                hosterWords.containsAll(titleWords) -> hosterKey to dubTitle(hosterName)
                // Both say something: «Kodik» server with «AniDUB 720p» — kept apart from «AniDUB» on «Sibnet».
                else -> "$hosterKey · $titleKey" to (dubTitle(hosterName) + " · " + dubTitle(videoTitle))
            }
        }

        /** The video's quality: its resolution, else the one its name (or its server's) mentions; 0 — unknown. */
        fun heightOf(video: Video, hosterName: String = ""): Int =
            video.resolution?.takeIf { it > 0 }
                ?: heightOf(video.videoTitle).takeIf { it > 0 }
                ?: heightOf(hosterName)

        /** «AniLibria 1080p» → 1080, «1920x1080» → 1080, «Full HD» → 1080, «4K» → 2160; 0 when nothing fits. */
        fun heightOf(title: String): Int {
            val words = WORD.findAll(title.lowercase()).map { it.value }.toList()
            for (w in words) {
                P_HEIGHT.matchEntire(w)?.let { return it.groupValues[1].toInt() }
                WH.matchEntire(w)?.let { return it.groupValues[1].toInt() }
            }
            words.forEachIndexed { i, w ->
                when (w) {
                    "8k" -> return 4320
                    "4k", "uhd" -> return 2160
                    "2k", "qhd" -> return 1440
                    "fhd", "fullhd" -> return 1080
                    "full" -> if (words.getOrNull(i + 1) == "hd") return 1080
                }
            }
            words.firstNotNullOfOrNull { w -> w.toIntOrNull()?.takeIf { it in KNOWN_HEIGHTS } }?.let { return it }
            if ("hd" in words) return 720
            if ("sd" in words) return 480
            return 0
        }

        /** «1080p», «Авто» for an unknown quality. */
        fun qualityLabel(height: Int): String = if (height > 0) "${height}p" else "Авто"

        /** The common name of a quality: «Full HD» for 1080p. */
        fun qualityName(height: Int): String? = when {
            height <= 0 -> null
            height >= 4320 -> "8K"
            height >= 2160 -> "4K"
            height >= 1440 -> "2K"
            height >= 1080 -> "Full HD"
            height >= 720 -> "HD"
            else -> "SD"
        }

        /**
         * The dub part of a title as it is written: «Kodik: AniLibria.TV 1080p» → «Kodik: AniLibria.TV»,
         * «Studio Band (720p, mp4)» → «Studio Band». Empty when the title is only a quality.
         */
        fun dubTitle(title: String): String {
            val kept = WORD.findAll(title).filter { !VideoPreference.isQualityWord(it.value) }.toList()
            if (kept.isEmpty()) return ""
            val text = buildString {
                append(kept[0].value)
                for (i in 1 until kept.size) {
                    val gap = title.substring(kept[i - 1].range.last + 1, kept[i].range.first)
                    // A quality word was cut out of the gap: only a space is left of it.
                    append(if (WORD.containsMatchIn(gap)) " " else gap)
                    append(kept[i].value)
                }
            }
            val balanced = text.count { it == '(' } == text.count { it == ')' } && text.count { it == '[' } == text.count { it == ']' }
            return if (balanced) text else kept.joinToString(" ") { it.value }
        }
    }
}
