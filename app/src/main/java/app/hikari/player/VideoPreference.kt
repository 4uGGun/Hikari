package app.hikari.player

/**
 * The dub (server and video) a title was watched with last. Next episodes start with the same one when
 * the source has it: the same server and video, or the same dub in another quality or on another server.
 */
data class VideoPreference(val hoster: String?, val video: String?) {
    val isSet: Boolean get() = !hoster.isNullOrBlank() || !video.isNullOrBlank()

    /** What the player says while it looks for this dub. */
    val label: String
        get() = video?.let(::dubKey)?.takeIf { it.isNotBlank() }?.let { video.trim() } ?: hoster.orEmpty().trim()

    /**
     * How well a video matches: 4 — the same server and video; 3 — the same server and dub in another
     * quality; 2 — the same server when its videos differ only in quality, or the same dub on another
     * server; 1 — just the same server; 0 — nothing in common.
     */
    fun score(hosterName: String, videoTitle: String): Int {
        if (!isSet) return 0
        val sameHoster = hoster != null && hosterName.trim().equals(hoster.trim(), ignoreCase = true)
        val sameVideo = video != null && videoTitle.trim().equals(video.trim(), ignoreCase = true)
        val wantedDub = video?.let(::dubKey).orEmpty()
        val sameDub = wantedDub.isNotEmpty() && dubKey(videoTitle) == wantedDub
        return when {
            sameHoster && sameVideo -> 4
            sameHoster && sameDub -> 3
            sameHoster && wantedDub.isEmpty() -> 2
            sameDub -> 2
            // The dub is the server's name on one source and a part of the video title on another.
            wantedDub.isEmpty() && hoster != null && dubKey(videoTitle).let { it.isNotEmpty() && it == dubKey(hoster) } -> 2
            sameHoster -> 1
            else -> 0
        }
    }

    companion object {
        private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")
        private val QUALITY = Regex(
            "\\d{3,4}p?|\\d{3,4}x\\d{3,4}|[248]k|uhd|fhd|full|hd|sd|hq|lq|hls|dash|mp4|m3u8|auto|default|" +
                "авто|высокое|среднее|низкое|качество|quality|kbps|\\d+(?:mb|kb)ps?",
        )

        /** The dub part of a video or server title: «AniLibria 1080p» and «AniLibria · HD» are both «anilibria». */
        fun dubKey(title: String): String = title.lowercase()
            .split(SEPARATORS)
            .filter { it.isNotEmpty() && !QUALITY.matches(it) }
            .joinToString(" ")

        /** A word of a title that names a quality or a format, not a dub: «1080p», «HD», «mp4», «Авто». */
        fun isQualityWord(word: String): Boolean = QUALITY.matches(word.lowercase())
    }
}
