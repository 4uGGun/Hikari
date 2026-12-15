package app.hikari.ui.details

import app.hikari.data.toSEpisode
import app.hikari.player.VideoChoices
import app.hikari.player.VideoPreference
import app.hikari.player.VideoResolver
import eu.kanade.tachiyomi.animesource.AnimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal data class WatchMeta(
    val voices: List<String> = emptyList(),
    val heights: List<Int> = emptyList(),
    /** Known formats for each dub; never assign another dub's quality to the requested dub. */
    val heightsByVoice: Map<String, List<Int>> = emptyMap(),
)

private fun voiceKey(text: String): String =
    VideoPreference.dubKey(text.replace('ё', 'е', ignoreCase = true)).ifBlank { text.trim().lowercase() }

internal fun sameVoice(actual: String, requested: String): Boolean {
    val key = voiceKey(requested)
    return voiceKey(actual) == key ||
        actual.split('·').any { voiceKey(it) == key || voiceKey(it.substringAfter(':')) == key }
}

internal fun watchVoices(catalogVoices: List<String>, metadata: Map<Long, WatchMeta>): List<String> {
    val catalog = catalogVoices.map(String::trim).filter(String::isNotEmpty)
    val additional = metadata.values.flatMap { it.voices }
        .filterNot { actual -> catalog.any { sameVoice(actual, it) } }
    return (catalog + additional).map(String::trim).filter(String::isNotEmpty)
        .distinctBy(::voiceKey).sortedBy(String::lowercase)
}

private val nonDub = Regex(
    """(?:видео|video|поток|stream|сервер|server|плеер|player|зеркало|mirror|субтитры|subs?|subtitles?)(?:\s*\d+)?""",
    RegexOption.IGNORE_CASE,
)

internal fun WatchMeta.heightsFor(voice: String?): List<Int> =
    (if (voice.isNullOrBlank()) heights
    else heightsByVoice.filterKeys { sameVoice(it, voice) }.values.flatten())
        .filter { it > 0 }.distinct()

/** Display order only. Unknown metadata stays visible and goes after known matches. */
internal fun sortedWatchOptions(
    options: List<SourceOption>,
    metadata: Map<Long, WatchMeta>,
    voice: String?,
    quality: Int?,
): List<SourceOption> {
    if (voice.isNullOrBlank() && quality == null) return options
    fun voiceRank(option: SourceOption): Int {
        if (voice.isNullOrBlank()) return 0
        val voices = metadata[option.entryId]?.voices.orEmpty()
        return when {
            voices.any { sameVoice(it, voice) } -> 0
            voices.isEmpty() -> 1
            else -> 2
        }
    }
    fun qualities(option: SourceOption): List<Int> = metadata[option.entryId]?.heightsFor(voice).orEmpty()
    return options.sortedWith(
        compareBy<SourceOption>(::voiceRank)
            .thenBy { option ->
                if (quality == null) 0 else {
                    val heights = qualities(option)
                    when {
                        heights.isEmpty() -> Int.MAX_VALUE
                        quality == -2 -> heights.min()
                        quality < 0 -> -heights.max()
                        quality in heights -> 0
                        else -> heights.minOf { kotlin.math.abs(it - quality) }
                    }
                }
            },
    )
}

/** Inspect one episode's advertised choices. Do not start playback or resolve torrent files. */
internal suspend fun inspectWatchMeta(source: AnimeSource, episode: app.hikari.data.db.EpisodeEntity): WatchMeta {
    val hosters = VideoResolver.hosters(source, episode.toSEpisode())
    val videos = hosters.map { it.videoList }.toMutableList()
    withTimeoutOrNull(6_500) {
        hosters.forEachIndexed { index, hoster ->
            if (videos[index] == null) {
                videos[index] = try {
                    withTimeoutOrNull(2_000) { VideoResolver.videos(source, hoster) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }
    }
    val choices = VideoChoices.of(hosters.mapIndexed { index, hoster ->
        VideoResolver.hosterTitle(hoster) to videos[index]
    })
    val dubs = choices.dubs.filter {
        it.name != VideoChoices.OTHER_DUB && it.name != "Торренты" && !nonDub.matches(it.name.trim())
    }
    return WatchMeta(
        voices = dubs.map { it.name },
        heights = choices.qualities(null).filter { it > 0 },
        heightsByVoice = dubs.associate { it.name to it.qualities.filter { height -> height > 0 } },
    )
}
