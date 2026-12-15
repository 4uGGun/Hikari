package app.hikari.ui.player

import app.hikari.AppContainer
import app.hikari.catalog.CatalogMatcher
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.safeTitle
import app.hikari.data.safeUrl
import app.hikari.player.VideoChoices
import app.hikari.player.VideoResolver
import app.hikari.sources.HikariSource
import app.hikari.torrent.TorrServerClient
import app.hikari.ui.browse.languageEnabled
import app.hikari.ui.details.SourceFinder
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

/** A choice belongs to one episode. Never use a previous episode's resolved URL to restore a pair. */
data class IncluderChoice(
    val sourceId: Long, val sourceName: String, val titleUrl: String, val host: String,
    val dub: String, val dubKey: String, val height: Int, val video: Video,
    val original: Boolean = false,
    /** Re-open this exact title/season for the next episode, never the old stream URL. */
    val manualTitle: SAnime? = null,
    val manualEpisode: String? = null,
    val canRemember: Boolean = true,
) {
    val quality get() = VideoChoices.qualityLabel(height)
    val torrent get() = TorrServerClient.isTorrent(video.videoUrl) || HikariSource.isPackageTorrent(video.videoUrl)
    val label get() = if (torrent) video.videoTitle.lineSequence().first().take(94) else dub.ifBlank { sourceName }
}

data class IncluderPair(val audio: IncluderChoice, val picture: IncluderChoice, val remember: Boolean)
data class IncluderStream(
    val choice: IncluderChoice, val video: Video, val headers: Map<String, String>,
    val mime: String?, val client: OkHttpClient?, val torrentHash: String? = null,
)

data class IncluderMix(val audio: IncluderStream, val picture: IncluderStream, val remember: Boolean) {
    val summary get() = audio.choice.label + " · " + picture.choice.sourceName + " · " + picture.choice.quality
}

data class IncluderState(
    val options: List<IncluderChoice> = emptyList(), val searching: Boolean = false,
    val searched: Boolean = false, val failures: Int = 0,
)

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

internal fun matchingEpisodes(ep: EpisodeEntity, single: Boolean, list: List<SEpisode>): List<SEpisode> {
    if (single && list.size == 1 && (ep.episodeNumber < 0 || list.single().episode_number < 0)) return list
    if (ep.episodeNumber < 0) return emptyList()
    return list.filter { it.episode_number == ep.episodeNumber }
}

internal fun List<IncluderChoice>.restore(old: IncluderChoice, audio: Boolean): IncluderChoice? {
    val matches = filter { it.sourceId == old.sourceId && it.titleUrl == old.titleUrl && (!audio || it.dubKey == old.dubKey) }
    if (old.torrent) return matches.singleOrNull { it.video.videoTitle == old.video.videoTitle }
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

internal suspend fun searchIncluder(
    c: AppContainer, state: PlayerState, catalogId: Long?, only: Set<Long>? = null,
    result: (List<IncluderChoice>, Boolean) -> Unit,
) = coroutineScope {
    val ep = state.episode ?: return@coroutineScope
    val finder = SourceFinder(c, this)
    val info = catalogId?.let { id -> includerAttempt(3_500) { c.shikimori.details(id) } }
    val stored = CatalogMatcher.Names.ofTitle(state.animeTitle)
    val names = info?.let {
        val catalog = CatalogMatcher.Names.of(it)
        catalog.copy(russian = (catalog.russian + stored.russian).distinct(), latin = (catalog.latin + stored.latin).distinct())
    } ?: stored
    val settings = c.settings.current
    val gate = Semaphore(4)
    val servers = Semaphore(5)
    c.sources.catalogueSources().filter {
        it.id != state.sourceId && (only == null || it.id in only) && it.id.toString() !in settings.hiddenSources &&
            (it.id.toString() in settings.pinnedSources || languageEnabled(it.lang, settings.languages))
    }.forEach { src ->
        launch(Dispatchers.IO) {
            gate.withPermit {
                val found = includerAttempt { finder.findIn(src, names, catalogId, info) }
                ensureActive()
                if (found == null || found.error != null) {
                    result(emptyList(), true)
                    return@withPermit
                }
                for (title in found.matches) {
                    val entries = includerAttempt {
                        if (title.fetch_type == FetchType.Seasons) {
                            val keys = CatalogMatcher.keys(names)
                            src.getSeasonList(title).filter { CatalogMatcher.matches(it.safeTitle().orEmpty(), keys) }
                        } else listOf(title)
                    } ?: continue
                    for (entry in entries) {
                        val episodes = includerAttempt { src.getEpisodeList(entry) }
                        if (episodes == null) {
                            result(emptyList(), true)
                            continue
                        }
                        for (episode in matchingEpisodes(ep, state.playlist.size == 1, episodes)) {
                            ensureActive()
                            val choices = includerAttempt { loadIncluderChoices(src, entry.safeUrl().orEmpty(), episode, servers) }
                            ensureActive()
                            result(choices.orEmpty(), choices == null)
                        }
                    }
                }
            }
        }
    }
}

internal suspend fun loadIncluderChoices(
    src: AnimeSource, url: String, episode: SEpisode, gate: Semaphore,
): List<IncluderChoice> = coroutineScope {
    val items = VideoResolver.hosters(src, episode).map { host ->
        async {
            val list = gate.withPermit { includerAttempt { VideoResolver.videos(src, host) } }
            HosterItem(VideoResolver.hosterTitle(host), list.orEmpty())
        }
    }.awaitAll()
    items.videoChoices().variants.map { variant ->
        val host = items[variant.hoster]
        val video = host.videos!![variant.video]
        val dub = variant.dub.ifBlank { episode.scanlator.orEmpty().ifBlank { host.name.takeUnless { it == VideoResolver.PLACEHOLDER }.orEmpty() } }
        IncluderChoice(src.id, src.name, url, host.name, dub, variant.dubKey.ifBlank { dub }, variant.height, video)
    }
}
