package app.hikari.sources

import app.hikari.catalog.CatalogAnime
import app.hikari.catalog.CatalogMatcher
import app.hikari.torrent.TorrServerFile
import app.hikari.util.Diag
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Headers
import java.io.IOException

/** Maps the public Hikari Sources API to the application's catalogue and player models. */
internal class HikariSource(
    val manifest: HikariManifest,
    private val network: HikariNetwork,
    private val catalogue: suspend (Long) -> CatalogAnime? = { null },
    val webSession: HikariWebSession? = null,
    private val invoke: suspend (String, String) -> String?,
) : AnimeCatalogueSource {
    override val id = manifest.sourceId
    override val name = manifest.name
    override val lang = manifest.lang
    override val supportsLatest = manifest.latest
    override val disableRelatedAnimes = manifest.torrents
    val supportsPopular = manifest.popular
    val usesTorrents = manifest.torrents
    val loginUrl = manifest.loginUrl
    val mediaClient = network.client().newBuilder().callTimeout(java.time.Duration.ZERO).build()

    override fun getFilterList() = AnimeFilterList()

    @Deprecated("Use getPopularAnime")
    override fun fetchPopularAnime(page: Int) = unsupported()

    @Deprecated("Use getSearchAnime")
    override fun fetchSearchAnime(page: Int, query: String, filters: AnimeFilterList) = unsupported()

    @Deprecated("Use getLatestUpdates")
    override fun fetchLatestUpdates(page: Int) = unsupported()

    private fun unsupported(): rx.Observable<AnimesPage> = rx.Observable.error(UnsupportedOperationException())

    override suspend fun getPopularAnime(page: Int): AnimesPage =
        if (supportsPopular) catalogue("popular", page) else AnimesPage(emptyList(), false)

    override suspend fun getLatestUpdates(page: Int): AnimesPage =
        if (supportsLatest) catalogue("latest", page) else AnimesPage(emptyList(), false)

    override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage =
        if (query.isBlank()) AnimesPage(emptyList(), false) else catalogue("search", page, query.trim())

    private suspend fun catalogue(method: String, page: Int, query: String? = null): AnimesPage {
        val result = call<Page>(method, buildJsonObject {
            if (query != null) put("query", query)
            put("page", page)
        }.toString())
        val items = result.items.asSequence().distinctBy { it.id }.mapNotNull(::asAnime).take(200).toList()
        return AnimesPage(items, result.hasNext)
    }

    private fun asAnime(item: ListItem): SAnime? =
        if (!validId(item.id) || item.title.isBlank()) null else SAnime.create().apply {
            url = item.id
            title = item.title
            thumbnail_url = mediaUrl(item.poster)
        }

    suspend fun findTitle(id: Long, names: CatalogMatcher.Names, anime: CatalogAnime?): SAnime? =
        call<ListItem?>("findTitle", titleInput("title/$id", names, anime)).let { it?.let(::asAnime) }

    private fun titleInput(id: String, names: CatalogMatcher.Names, anime: CatalogAnime?): String = buildJsonObject {
        put("id", id)
        put("title", anime?.title ?: names.all.firstOrNull().orEmpty())
        put("names", JsonArray(names.all.map(String::trim).filter(String::isNotEmpty).take(32).map { JsonPrimitive(it.take(180)) }))
        put("queries", JsonArray(CatalogMatcher.queries(lang, names).map { JsonPrimitive(it.take(180)) }))

        if (anime != null) {
            put("year", anime.year)
            put("kind", anime.kind)
            put("status", anime.status)
            put("episodes", anime.episodes)
            put("episodesAired", anime.episodesAired)
        }
    }.toString()

    private suspend fun catalogueIdentifier(id: String): String {
        if (!usesTorrents || !id.startsWith("title/")) return identifier(id)
        val catalogId = id.split('/').getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 } ?: return identifier(id)
        val anime = catalogue(catalogId) ?: return identifier(id)
        return titleInput(id, CatalogMatcher.Names.of(anime), anime)
    }

    override suspend fun getAnimeDetails(anime: SAnime): SAnime {
        val item = call<Details>("details", identifier(anime.url))
        return anime.copy().apply {
            title = item.title?.takeIf { it.isNotBlank() } ?: title
            description = item.description
            thumbnail_url = mediaUrl(item.poster) ?: thumbnail_url
            genre = item.genres.joinToString(", ").takeIf { it.isNotEmpty() }
            initialized = true
        }
    }

    override suspend fun getSeasonList(anime: SAnime): List<SAnime> = emptyList()

    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> =
        call<List<Episode>>("episodes", catalogueIdentifier(anime.url)).asSequence()
            .filter { validId(it.id) && it.number.toFloat().isFinite() && it.number >= 0 }
            .distinctBy { it.id }.take(5_000).map { item ->
                SEpisode.create().apply {
                    url = item.id
                    episode_number = item.number.toFloat()
                    name = item.title?.takeIf { it.isNotBlank() } ?: "Серия ${app.hikari.util.episodeNumberText(episode_number) ?: episode_number}"
                }
            }.sortedByDescending { it.episode_number }.toList()

    override suspend fun getVideoList(episode: SEpisode): List<Video> {
        if (usesTorrents) {
            return call<List<TorrentChoice>>("streams", catalogueIdentifier(episode.url)).asSequence()
                .filter { validId(it.id) && it.title.isNotBlank() }.distinctBy { it.id }.take(100)
                .map { Video(videoUrl = TORRENT_PREFIX + it.id, videoTitle = it.title.take(700), internalData = it.id) }.toList()
        }
        return call<List<Stream>>("streams", identifier(episode.url)).asSequence().mapNotNull { stream ->
            val media = checkedMediaUrl(stream.url) ?: return@mapNotNull null
            // Non-torrent sources always play through their isolated client.
            if (media.pathSegments.last().endsWith(".torrent", ignoreCase = true)) return@mapNotNull null
            val url = media.toString()
            val height = stream.height?.takeIf { it in 1..8640 }
            val dub = stream.dub?.trim()?.takeIf { it.isNotEmpty() }?.take(80)
            Video(
                videoUrl = url,
                videoTitle = listOfNotNull(dub, height?.let { "${it}p" }).joinToString(" ").ifEmpty { "Видео" },
                resolution = height,
                headers = Headers.Builder().apply {
                    stream.headers.forEach { (key, value) ->
                        if (key.lowercase() in MEDIA_HEADERS) runCatching { add(key, value) }
                    }
                }.build(),
                subtitleTracks = tracks(stream.subtitles),
                audioTracks = tracks(stream.audio),
                timestamps = stream.timestamps.asSequence().filter {
                    it.start.isFinite() && it.end.isFinite() && it.start >= 0 && it.end > it.start
                }.take(32).map { mark ->
                    val (type, label) = when (mark.type) {
                        "opening" -> ChapterType.Opening to "Опенинг"
                        "ending" -> ChapterType.Ending to "Эндинг"
                        "recap" -> ChapterType.Recap to "Повтор"
                        else -> ChapterType.Other to "Глава"
                    }
                    TimeStamp(mark.start, mark.end, mark.name?.takeIf { it.isNotBlank() } ?: label, type)
                }.toList(),
                internalData = DUB_MARKER + dub.orEmpty(),
                initialized = true,
            )
        }.take(100).toList()
    }

    suspend fun resolveVideo(video: Video): Video? {
        if (!usesTorrents) return video
        if (!validId(video.internalData)) return null
        if (video.initialized) return video.takeIf { magnet(it.videoUrl) != null }
        val resolved = call<ResolvedTorrent>("resolveTorrent", identifier(video.internalData))
        val link = magnet(resolved.magnet) ?: return null
        return video.copy(videoUrl = link, initialized = true)
    }

    suspend fun selectTorrentFile(video: Video, files: List<TorrServerFile>): Int? {
        if (!usesTorrents || !validId(video.internalData) || files.size > 5_000) return null
        val args = buildJsonObject {
            put("id", video.internalData)
            put("files", JsonArray(files.mapNotNull { file ->
                val id = file.id ?: return@mapNotNull null
                buildJsonObject {
                    put("id", id)
                    put("path", file.path.take(512))
                    put("length", file.length)
                }
            }))
        }.toString()
        return call<Int?>("selectTorrentFile", args)
    }

    private fun magnet(value: String): String? = value.takeIf {
        it.length <= 4096 && it.startsWith("magnet:?") && it.none { ch -> ch.isISOControl() || ch.isWhitespace() } &&
            it.substring(8).split('&').let { fields ->
                fields.count { field -> MAGNET_HASH.matches(field) } == 1 &&
                    fields.all { field -> MAGNET_HASH.matches(field) || field.startsWith("tr=") }
            }
    }

    private fun tracks(items: List<ExternalTrack>): List<Track> = items.asSequence().mapNotNull {
        mediaUrl(it.url)?.let { url -> Track(url, it.name.take(80)) }
    }.take(32).toList()

    private fun mediaUrl(value: String?): String? = checkedMediaUrl(value)?.toString()

    private fun checkedMediaUrl(value: String?): okhttp3.HttpUrl? = value?.let {
        try {
            network.requireUrl(it)
        } catch (_: IOException) {
            null
        }
    }

    private fun identifier(id: String): String = buildJsonObject { put("id", id) }.toString()

    private suspend inline fun <reified T> call(method: String, args: String): T {
        // Fail before script execution if honoring this split route would remove the
        // native source's existing HTTPS and public-address constraints.
        network.requireRoute()
        return try {
            val value = invoke(method, args) ?: error("Empty result")
            json.decodeFromString<T>(value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HikariRestrictedRouteException) {
            throw e
        } catch (e: Exception) {
            Diag.w("Hikari Sources", "${manifest.id}: ошибка $method", e)
            throw IOException("Источник не смог выполнить запрос. Повторите попытку или выберите другой источник.", e)
        }
    }

    @Serializable private data class Page(val items: List<ListItem>, val hasNext: Boolean = false)
    @Serializable private data class ListItem(val id: String, val title: String, val poster: String? = null)
    @Serializable private data class Details(
        val title: String? = null, val description: String? = null, val poster: String? = null,
        val genres: List<String> = emptyList(),
    )
    @Serializable private data class Episode(val id: String, val number: Double, val title: String? = null)
    @Serializable private data class TorrentChoice(val id: String, val title: String)
    @Serializable private data class ResolvedTorrent(val magnet: String)
    @Serializable private data class ExternalTrack(val url: String, val name: String)
    @Serializable private data class Mark(val start: Double, val end: Double, val type: String, val name: String? = null)
    @Serializable private data class Stream(
        val url: String,
        val dub: String? = null,
        val height: Int? = null,
        val headers: Map<String, String> = emptyMap(),
        val subtitles: List<ExternalTrack> = emptyList(),
        val audio: List<ExternalTrack> = emptyList(),
        val timestamps: List<Mark> = emptyList(),
    )

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val MEDIA_HEADERS = setOf("referer", "origin", "user-agent", "accept")
        private val MAGNET_HASH = Regex("xt=urn:btih:(?:[0-9a-f]{40}|[a-z2-7]{32})", RegexOption.IGNORE_CASE)
        private const val DUB_MARKER = "hikari-sources:v1:dub:"
        private const val TORRENT_PREFIX = "hikari-torrent:"
        /** A release of a torrent package, before resolveTorrent turned it into a magnet link. */
        fun isPackageTorrent(url: String): Boolean = url.startsWith(TORRENT_PREFIX)
        private fun validId(id: String) = id.isNotBlank() && id.length <= 512 && id.none(Char::isISOControl)
        /** Null for legacy sources. Empty for Hikari variants which explicitly have no named dub. */
        fun declaredDub(video: Video): String? =
            video.internalData.takeIf { it.startsWith(DUB_MARKER) }?.removePrefix(DUB_MARKER)
    }
}
