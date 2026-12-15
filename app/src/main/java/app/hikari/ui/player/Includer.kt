package app.hikari.ui.player

import android.graphics.drawable.Drawable
import app.hikari.data.db.EpisodeEntity
import app.hikari.player.VideoChoices
import app.hikari.player.VideoResolver
import app.hikari.sources.HikariSource
import app.hikari.torrent.TorrServerClient
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

private val unlabelledAudio = Regex(
    """(?:видео|video|поток|stream|сервер|server|плеер|player|зеркало|mirror|без названия|торренты|torrent|kodik|кодик|sibnet|сибнет)(?:\s*\d+)?|\d+""",
    RegexOption.IGNORE_CASE,
)
private val subtitlesOnly = Regex("""(?:^|[^\p{L}])(?:субтитры|сабы|subs?|subtitles?)(?:$|[^\p{L}])""", RegexOption.IGNORE_CASE)

/** A choice belongs to one episode. Never use a previous episode's resolved URL to restore a pair. */
data class IncluderChoice(
    val sourceId: Long, val sourceName: String, val titleUrl: String, val host: String,
    val dub: String, val dubKey: String, val height: Int, val video: Video,
    val original: Boolean = false,
) {
    val quality get() = VideoChoices.qualityLabel(height)
    val torrent get() = TorrServerClient.isTorrent(video.videoUrl) || HikariSource.isPackageTorrent(video.videoUrl)
    /** A tracker, a server and the episode's scanlator are not evidence of an audio track. */
    val confirmedDub: String? get() {
        if (torrent) return null
        val name = (HikariSource.declaredDub(video) ?: VideoChoices.dubTitle(video.videoTitle)).trim()
        return name.takeIf { it.isNotBlank() && !unlabelledAudio.matches(it) && !subtitlesOnly.containsMatchIn(it) }
    }
    val label get() = if (torrent) video.videoTitle.lineSequence().first().take(94) else confirmedDub ?: dub.ifBlank { sourceName }
}

data class IncluderPair(
    val audio: IncluderChoice, val picture: IncluderChoice, val remember: Boolean, val best: Boolean = false,
)
data class IncluderStream(
    val choice: IncluderChoice, val video: Video, val headers: Map<String, String>,
    val mime: String?, val client: OkHttpClient?, val torrentHash: String? = null,
)

data class IncluderMix(
    val audio: IncluderStream, val picture: IncluderStream, val remember: Boolean, val best: Boolean = false,
) {
    val summary get() = audio.choice.label + " · " + picture.choice.sourceName + " · " + picture.choice.quality
}

data class IncluderSource(
    val id: Long, val name: String,
    val icon: Drawable? = null, val iconUrl: String? = null,
    val loading: Boolean = true, val error: String? = null,
)

data class IncluderState(
    val options: List<IncluderChoice> = emptyList(), val searching: Boolean = false,
    val searched: Boolean = false, val failures: Int = 0,
    val sources: List<IncluderSource> = emptyList(),
) {
    internal fun shouldSearch(refresh: Boolean) = !searching && (refresh || !searched)

    /** A restored pair may already have loaded some of this episode's other sources. */
    internal fun begin(available: List<IncluderSource>, current: Long, refresh: Boolean): IncluderState {
        val ids = available.mapTo(mutableSetOf()) { it.id }
        val kept = if (refresh) emptyList() else options.filter { it.sourceId in ids }
        val loaded = kept.mapTo(mutableSetOf()) { it.sourceId }
        if (!refresh) sources.filter { !it.loading && it.error == null }.mapTo(loaded) { it.id }
        return IncluderState(
            options = kept, searching = true,
            sources = available.map { it.copy(loading = it.id != current && it.id !in loaded) },
        )
    }

    /** null means the provider failed; an empty list means no release of this episode. */
    internal fun complete(id: Long, choices: List<IncluderChoice>?): IncluderState {
        if (sources.none { it.id == id && it.loading }) return this
        val error = if (choices == null) "Источник не ответил" else null
        return copy(
            sources = sources.map { if (it.id == id) it.copy(loading = false, error = error) else it },
            options = options + choices.orEmpty().distinct(),
            failures = failures + if (error == null) 0 else 1,
        )
    }
}

internal fun PlayerState.localChoices(): List<IncluderChoice> {
    val pb = playback ?: return emptyList()
    val variants = hosters.videoChoices().variants
    return variants.map { variant ->
        val host = hosters[variant.hoster]
        val current = variant.hoster == pb.hosterIndex && variant.video == pb.videoIndex
        val video = host.videos!![variant.video]
        IncluderChoice(sourceId, sourceName, "", host.name, variant.dub, variant.dubKey, variant.height, video, current)
    }.sortedByDescending { it.original }
}

/** Changing a single menu never replaces the other track. Both original tracks mean a full reset. */
internal fun PlayerState.includerPair(choice: IncluderChoice, audio: Boolean, best: Boolean = false): IncluderPair? {
    val pb = playback ?: return null
    val current = pb.mix
    val other = (if (audio) current?.picture else current?.audio)?.choice
        ?: localChoices().firstOrNull { it.original } ?: return null
    if (choice.original && other.original) return null
    return if (audio) IncluderPair(choice, other, current?.remember ?: true, current?.best == true)
    else IncluderPair(other, choice, current?.remember ?: true, best)
}

internal fun matchingEpisodes(ep: EpisodeEntity, single: Boolean, list: List<SEpisode>): List<SEpisode> {
    if (single && list.size == 1 && (ep.episodeNumber < 0 || list.single().episode_number < 0)) return list
    if (ep.episodeNumber < 0) return emptyList()
    return list.filter { it.episode_number == ep.episodeNumber }
}

/** Never carry videos, their signed URLs or headers across episodes. */
internal data class IncluderPreference(
    val sourceId: Long, val titleUrl: String, val host: String,
    val dubKey: String, val height: Int, val torrentTitle: String?, val original: Boolean, val best: Boolean,
)

internal fun IncluderChoice.preference(best: Boolean = false) = IncluderPreference(
    sourceId, titleUrl, host, dubKey, height, if (torrent) video.videoTitle else null, original, best,
)

internal data class RememberedIncluder(val audio: IncluderPreference, val picture: IncluderPreference)

internal fun IncluderPair.saved() = if (remember) RememberedIncluder(audio.preference(), picture.preference(best)) else null

internal fun List<IncluderChoice>.restore(old: IncluderChoice, audio: Boolean): IncluderChoice? =
    restore(old.preference(), audio)

internal fun List<IncluderChoice>.restore(old: IncluderPreference, audio: Boolean): IncluderChoice? {
    if (old.original) return firstOrNull { it.original && it.sourceId == old.sourceId }
    val matches = filter { it.sourceId == old.sourceId && it.titleUrl == old.titleUrl && (!audio || it.dubKey == old.dubKey) }
    if (!audio && old.best) return matches.filter { it.height > 0 }.maxByOrNull { it.height }
    if (old.torrentTitle != null) return matches.singleOrNull { it.torrent && it.video.videoTitle == old.torrentTitle }
    return matches.maxWithOrNull(compareBy<IncluderChoice> { it.height == old.height }.thenBy { it.height }
        .thenBy { it.host == old.host }.thenBy { it.dubKey == old.dubKey })
}

/** A provider may set a shorter timeout. Its failure must not cancel other releases or hosters. */
internal suspend fun <T> includerAttempt(timeoutMs: Long = 25_000, block: suspend () -> T): T? = try {
    withTimeoutOrNull(timeoutMs) { block() }
} catch (_: TimeoutCancellationException) {
    currentCoroutineContext().ensureActive()
    null
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

internal suspend fun loadIncluderChoices(
    src: AnimeSource, url: String, episode: SEpisode, gate: Semaphore,
): List<IncluderChoice> = coroutineScope {
    val items = VideoResolver.hosters(src, episode).map { host ->
        async {
            val list = gate.withPermit { includerAttempt { VideoResolver.videos(src, host) } }
            HosterItem(VideoResolver.hosterTitle(host), list)
        }
    }.awaitAll()
    if (items.any { it.videos == null } && items.all { it.videos.isNullOrEmpty() }) error("Серверы не ответили")
    items.videoChoices().variants.map { variant ->
        val host = items[variant.hoster]
        val video = host.videos!![variant.video]
        IncluderChoice(src.id, src.name, url, host.name, variant.dub, variant.dubKey, variant.height, video)
    }
}
