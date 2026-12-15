package app.hikari.ui.details

import app.hikari.player.VideoChoices
import app.hikari.player.VideoPreference
import app.hikari.player.VideoResolver
import app.hikari.sources.HikariSource
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

internal data class WatchMeta(
    val voices: List<String> = emptyList(),
    val heights: List<Int> = emptyList(),
    /** Known formats for each dub; never assign another dub's quality to the requested dub. */
    val heightsByVoice: Map<String, List<Int>> = emptyMap(),
    val complete: Boolean = true,
)

internal data class WatchMetaProgress(
    val completed: Int = 0,
    val total: Int = 0,
    /** Sources with an interrupted, unavailable or limited check and no confirmed match yet. */
    val incomplete: Int = 0,
)

private val carrier = setOf("kodik", "кодик", "sibnet", "сибнет", "сервер", "server", "плеер", "player")
private val subtitles = setOf("субтитры", "subtitle", "subtitles", "sub", "subs")
private val nonDub = Regex(
    """(?:видео|video|поток|stream|сервер|server|плеер|player|зеркало|mirror|kodik|кодик|sibnet|сибнет)(?:\s*\d+)?""",
    RegexOption.IGNORE_CASE,
)

private fun words(text: String): List<String> =
    VideoPreference.dubKey(text.replace('ё', 'е', ignoreCase = true)).split(' ').filter(String::isNotEmpty)

private fun canonicalVoice(words: List<String>): String = when (val key = words.joinToString(" ")) {
    "anilibria tv" -> "anilibria"
    else -> key
}

internal fun sameVoice(actual: String, requested: String): Boolean {
    val all = words(actual)
    val wanted = words(requested)
    if (all.any { it in subtitles } || wanted.any { it in subtitles }) return false
    val key = canonicalVoice(wanted)
    if (key.isEmpty()) return actual.trim().equals(requested.trim(), ignoreCase = true)
    return (listOf(actual) + actual.split('·', ':')).any { part ->
        val tokens = words(part)
        val unwrapped = tokens.dropWhile { it in carrier }.dropLastWhile { it in carrier }
        canonicalVoice(tokens) == key || canonicalVoice(unwrapped) == key
    }
}

internal fun WatchMeta.hasVoice(voice: String): Boolean = voices.any { sameVoice(it, voice) }

internal fun watchVoices(catalogVoices: List<String>, metadata: Map<Long, WatchMeta>): List<String> {
    val catalog = catalogVoices.map(String::trim).filter(String::isNotEmpty)
    val additional = metadata.values.flatMap { it.voices }
        .filter { words(it).none { word -> word in subtitles } }
        .filterNot { actual -> catalog.any { sameVoice(actual, it) } }
    return (catalog + additional).map(String::trim).filter(String::isNotEmpty)
        .distinctBy { canonicalVoice(words(it)).ifEmpty { it.lowercase() } }
        .sortedBy(String::lowercase)
}

internal fun WatchMeta.heightsFor(voice: String?): List<Int> =
    (if (voice.isNullOrBlank()) heights
    else heightsByVoice.filterKeys { sameVoice(it, voice) }.values.flatten())
        .filter { it > 0 }.distinct()

internal fun Iterable<WatchMeta>.mergedWatchMeta(): WatchMeta {
    val meta = toList()
    return WatchMeta(
        voices = meta.flatMap { it.voices }.distinct(),
        heights = meta.flatMap { it.heights }.distinct(),
        heightsByVoice = meta.flatMap { it.heightsByVoice.entries }
            .groupBy({ it.key }, { it.value }).mapValues { it.value.flatten().distinct() },
        complete = meta.all { it.complete },
    )
}

/** A chosen dub is a hard filter. Quality ordering never makes unchecked sources match. */
internal fun sortedWatchOptions(
    options: List<SourceOption>,
    metadata: Map<Long, WatchMeta>,
    voice: String?,
    quality: Int?,
): List<SourceOption> {
    val filtered = if (voice.isNullOrBlank()) options else options.filter { metadata[it.entryId]?.hasVoice(voice) == true }
    if (quality == null) return filtered
    return filtered.sortedBy { option ->
        val heights = metadata[option.entryId]?.heightsFor(voice).orEmpty()
        when {
            heights.isEmpty() -> Int.MAX_VALUE
            quality == -2 -> heights.min()
            quality < 0 -> -heights.max()
            quality in heights -> 0
            else -> heights.minOf { kotlin.math.abs(it - quality) }
        }
    }
}

/** Inspect advertised options without opening streams or resolving torrent files. */
internal suspend fun inspectWatchMeta(
    source: AnimeSource,
    episode: SEpisode,
    knownVoices: List<String>,
): WatchMeta = coroutineScope {
    val hosters = VideoResolver.hosters(source, episode)
    val byHoster = ConcurrentHashMap<Int, List<Video>>()
    hosters.forEachIndexed { index, hoster -> hoster.videoList?.let { byHoster[index] = it } }
    val parallel = Semaphore(2)
    withTimeoutOrNull(7_500) {
        hosters.mapIndexedNotNull { index, hoster ->
            if (index in byHoster.keys) null
            else async {
                parallel.withPermit {
                    try {
                        withTimeoutOrNull(4_000) { VideoResolver.videos(source, hoster) }
                            ?.let { byHoster[index] = it }
                    } catch (_: TimeoutCancellationException) {
                        currentCoroutineContext().ensureActive()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Other hosters can still confirm a dub.
                    }
                }
            }
        }.awaitAll()
    }
    val choices = VideoChoices.of(hosters.mapIndexed { index, hoster ->
        VideoResolver.hosterTitle(hoster) to byHoster[index]
    })
    // If the catalogue has not answered yet, recheck a legacy named hoster
    // when the user eventually picks a dub instead of caching an unknown as a negative.
    val possibleHosterDub = hosters.singleOrNull()?.let(VideoResolver::hosterTitle)
        ?.takeUnless { nonDub.matches(it.trim()) || words(it).any { word -> word in subtitles } }
    val needsCatalogueName = possibleHosterDub != null &&
        knownVoices.none { sameVoice(possibleHosterDub, it) } &&
        byHoster[0].orEmpty().any { video ->
            HikariSource.declaredDub(video) == null && VideoPreference.dubKey(video.videoTitle).isBlank()
        }
    val confirmed = choices.variants.flatMap { variant ->
        val video = byHoster[variant.hoster]?.getOrNull(variant.video) ?: return@flatMap emptyList()
        val declared = HikariSource.declaredDub(video)
        val inferred = when {
            declared != null -> declared
            variant.dub.isNotBlank() -> variant.dub
            hosters.size == 1 && VideoPreference.dubKey(video.videoTitle).isBlank() ->
                VideoResolver.hosterTitle(hosters.single()).takeIf { server -> knownVoices.any { sameVoice(server, it) } }.orEmpty()
            else -> ""
        }
        val namedTracks = video.audioTracks.mapNotNull { track ->
            knownVoices.firstOrNull { sameVoice(track.lang, it) }
        }
        (listOf(inferred) + namedTracks).map(String::trim).filter {
            it.isNotEmpty() && variant.dub != "Торренты" && it != VideoChoices.OTHER_DUB &&
                !nonDub.matches(it) && words(it).none { word -> word in subtitles }
        }.map { it to variant.height }
    }.groupBy({ it.first }, { it.second })
    WatchMeta(
        voices = confirmed.keys.toList(),
        heights = choices.qualities(null).filter { it > 0 },
        heightsByVoice = confirmed.mapValues { it.value.filter { height -> height > 0 }.distinct() },
        complete = byHoster.size == hosters.size && !needsCatalogueName,
    )
}
