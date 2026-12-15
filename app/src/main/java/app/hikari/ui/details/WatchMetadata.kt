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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal data class WatchMeta(
    val voices: List<String> = emptyList(),
    val heights: List<Int> = emptyList(),
    /** Known formats for each dub; never assign another dub's quality to the requested dub. */
    val heightsByVoice: Map<String, List<Int>> = emptyMap(),
    val complete: Boolean = true,
    /** Track/host labels can verify an exact selection later, but aren't menu suggestions on their own. */
    val observedHeightsByVoice: Map<String, List<Int>> = emptyMap(),
)

internal data class WatchMetaProgress(
    val completed: Int = 0,
    val total: Int = 0,
    /** Sources with an interrupted, unavailable or limited check and no confirmed match yet. */
    val incomplete: Int = 0,
    val voice: String? = null,
)

private val subtitles = setOf(
    "субтитры", "субтитрами", "сабы", "суб", "субы", "subtitle", "subtitles", "sub", "subs", "fansub", "fansubs",
)
private val dubPrefix = Regex("""^\s*(?:озвучка|дубляж|dub|dubbing)\s*:""", RegexOption.IGNORE_CASE)
private val nonDub = Regex(
    """(?:видео|video|поток|stream|сервер|server|плеер|player|зеркало|mirror|хост|host|хостер|hoster|kodik|кодик|sibnet|сибнет)(?:\s*\d+)?""",
    RegexOption.IGNORE_CASE,
)

private fun words(text: String): List<String> =
    VideoPreference.dubKey(text.replace('ё', 'е', ignoreCase = true)).split(' ').filter(String::isNotEmpty)

private val libriaNames = setOf(
    "anilibria", "ani libria", "анилибрия", "ани либрия", "анелибрия",
    "aniliberty", "ani liberty", "анилиберти", "ани либерти",
)

/** Strip only known player labels at the edges. "Online", "Studio" and other team names matter. */
private fun voiceKey(text: String): String? {
    val tokens = words(text.replaceFirst(dubPrefix, ""))
    if (tokens.any { it in subtitles }) return null
    var first = 0
    var end = tokens.size
    while (first < end && nonDub.matches(tokens[first])) {
        first++
        if (first < end && tokens[first].all(Char::isDigit)) first++
    }
    while (first < end) {
        val last = end - 1
        val player = if (tokens[last].all(Char::isDigit)) last - 1 else last
        if (player < first || !nonDub.matches(tokens[player])) break
        end = player
    }
    if (first == end) return null
    val key = tokens.subList(first, end).joinToString(" ")
    // Shikimori uses the old and new names. Domain suffixes are aliases for this team only.
    val brand = if (tokens[end - 1] == "tv" || tokens[end - 1] == "top") key.substringBeforeLast(' ') else key
    return if (brand in libriaNames) "anilibria" else key
}

internal fun sameVoice(actual: String, requested: String): Boolean {
    val wanted = voiceKey(requested) ?: return false
    return voiceKey(actual) == wanted
}

internal fun WatchMeta.hasVoice(voice: String): Boolean {
    val wanted = voiceKey(voice) ?: return false
    return voices.any { voiceKey(it) == wanted } || observedHeightsByVoice.keys.any { voiceKey(it) == wanted }
}

internal fun watchVoices(catalogVoices: List<String>, metadata: Map<Long, WatchMeta>): List<String> {
    // One pass, catalogue spelling first; do not compare each source label with the entire catalogue.
    val names = linkedMapOf<String, String>()
    fun add(label: String) {
        val key = voiceKey(label) ?: return
        names.putIfAbsent(key, label.trim())
    }
    catalogVoices.forEach(::add)
    metadata.values.forEach { it.voices.forEach(::add) }
    return names.values.sortedBy(String::lowercase)
}

internal fun WatchMeta.heightsFor(voice: String?): List<Int> {
    if (voice.isNullOrBlank()) return heights.filter { it > 0 }.distinct()
    val wanted = voiceKey(voice) ?: return emptyList()
    return (heightsByVoice.asSequence() + observedHeightsByVoice.asSequence())
        .filter { voiceKey(it.key) == wanted }
        .flatMap { it.value }.filter { it > 0 }.distinct().toList()
}

internal fun Iterable<WatchMeta>.mergedWatchMeta(): WatchMeta {
    val meta = toList()
    meta.singleOrNull()?.let { return it }
    fun mergeHeights(select: (WatchMeta) -> Map<String, List<Int>>) = meta.flatMap { select(it).entries }
        .groupBy({ it.key }, { it.value }).mapValues { it.value.flatten().distinct() }
    return WatchMeta(
        voices = meta.flatMap { it.voices }.distinct(),
        heights = meta.flatMap { it.heights }.distinct(),
        heightsByVoice = mergeHeights { it.heightsByVoice },
        complete = meta.all { it.complete },
        observedHeightsByVoice = mergeHeights { it.observedHeightsByVoice },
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
    onPartial: (suspend (WatchMeta) -> Unit)? = null,
): WatchMeta = coroutineScope {
    val hosters = VideoResolver.hosters(source, episode)
    val titles = hosters.map(VideoResolver::hosterTitle)
    val videos = hosters.map { it.videoList }.toMutableList()
    val pending = videos.indices.filter { videos[it] == null }
    val known = linkedMapOf<String, String>()
    knownVoices.forEach { label -> voiceKey(label)?.let { known.putIfAbsent(it, label.trim()) } }
    fun snapshot() = watchSnapshot(titles, videos.toList(), known)

    if (pending.isNotEmpty()) {
        // Publish inline videos before starting slow mirrors. Only two requests per source;
        // commits and callbacks are serialized so a late snapshot cannot overwrite a newer one.
        if (videos.any { !it.isNullOrEmpty() }) onPartial?.invoke(snapshot())
        val parallel = Semaphore(2)
        val updates = Mutex()
        withTimeoutOrNull(7_500) {
            pending.map { index ->
                async {
                    val loaded = parallel.withPermit {
                        try {
                            withTimeoutOrNull(4_000) { VideoResolver.videos(source, hosters[index]) }
                        } catch (_: TimeoutCancellationException) {
                            currentCoroutineContext().ensureActive()
                            null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null // Other hosters can still confirm a dub.
                        }
                    } ?: return@async
                    updates.withLock {
                        videos[index] = loaded
                        if (loaded.isNotEmpty() && null in videos) onPartial?.invoke(snapshot())
                    }
                }
            }.awaitAll()
        }
    }
    snapshot()
}

private enum class VoiceEvidence { DUB, HOSTER, AUDIO_TRACK }

private fun watchSnapshot(
    titles: List<String>,
    videos: List<List<Video>?>,
    known: Map<String, String>,
): WatchMeta {
    val choices = VideoChoices.of(titles.zip(videos))
    val confirmed = linkedMapOf<String, MutableSet<Int>>()
    val observed = linkedMapOf<String, MutableSet<Int>>()
    fun record(label: String, height: Int, evidence: VoiceEvidence) {
        val name = label.trim()
        if (name == VideoChoices.OTHER_DUB || name == "Торренты") return
        val key = voiceKey(name) ?: return
        if (evidence != VoiceEvidence.DUB) {
            val heights = observed.getOrPut(name) { linkedSetOf() }
            if (height > 0) heights += height
        }
        val display = when {
            evidence == VoiceEvidence.DUB -> name
            // A recognized team on an actual audio track is stronger than a host or language label.
            evidence == VoiceEvidence.AUDIO_TRACK && key == "anilibria" -> known[key] ?: "AniLibria"
            else -> known[key] ?: return
        }
        val heights = confirmed.getOrPut(display) { linkedSetOf() }
        if (height > 0) heights += height
    }
    for (variant in choices.variants) {
        if (variant.dub == "Торренты") continue
        val video = videos[variant.hoster]?.getOrNull(variant.video) ?: continue
        val declared = HikariSource.declaredDub(video)
        when {
            // A package can explicitly declare no dub. Never substitute a host name in that case.
            declared != null -> record(declared, variant.height, VoiceEvidence.DUB)
            VideoPreference.dubKey(video.videoTitle).isBlank() ->
                record(titles[variant.hoster], variant.height, VoiceEvidence.HOSTER)
            else -> record(variant.dub, variant.height, VoiceEvidence.DUB)
        }
        for (track in video.audioTracks) record(track.lang, variant.height, VoiceEvidence.AUDIO_TRACK)
    }
    return WatchMeta(
        voices = confirmed.keys.toList(),
        heights = choices.qualities(null).filter { it > 0 },
        heightsByVoice = confirmed.mapValues { it.value.toList() },
        complete = null !in videos,
        observedHeightsByVoice = observed.mapValues { it.value.toList() },
    )
}
