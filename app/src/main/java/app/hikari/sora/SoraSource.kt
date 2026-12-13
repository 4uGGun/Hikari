package app.hikari.sora

import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import rx.Observable
import java.io.IOException
import java.net.URLEncoder

/** Search-only feature of Sora modules: the catalogue is not browsable, only searchable. */
class SoraSearchOnlyException : UnsupportedOperationException("Модули Sora поддерживают только поиск — введите название")

/** A Sora module exposed to the rest of the app as a regular anime source. */
class SoraSource(
    val module: SoraModule,
    private val runtime: SoraRuntime,
    private val http: SoraHttp,
) : AnimeCatalogueSource {
    private val manifest = module.manifest

    override val id: Long = module.id
    override val name: String = manifest.sourceName
    override val lang: String = module.lang
    override val supportsLatest: Boolean = false

    override fun getFilterList(): AnimeFilterList = AnimeFilterList()

    @Deprecated("Use the non-RxJava API instead", replaceWith = ReplaceWith("getPopularAnime"))
    override fun fetchPopularAnime(page: Int): Observable<AnimesPage> = Observable.error(SoraSearchOnlyException())

    @Deprecated("Use the non-RxJava API instead", replaceWith = ReplaceWith("getSearchAnime"))
    override fun fetchSearchAnime(page: Int, query: String, filters: AnimeFilterList): Observable<AnimesPage> =
        Observable.error(UnsupportedOperationException())

    @Deprecated("Use the non-RxJava API instead", replaceWith = ReplaceWith("getLatestUpdates"))
    override fun fetchLatestUpdates(page: Int): Observable<AnimesPage> = Observable.error(SoraSearchOnlyException())

    override suspend fun getPopularAnime(page: Int): AnimesPage = throw SoraSearchOnlyException()

    override suspend fun getLatestUpdates(page: Int): AnimesPage = throw SoraSearchOnlyException()

    override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
        val q = query.trim()
        if (q.isEmpty()) throw SoraSearchOnlyException()
        if (page > 1) return AnimesPage(emptyList(), false)
        val arg = if (manifest.asyncJS) q else html(searchUrl(q))
        val items = SoraResults.search(SoraResults.parseElement(runtime.call("searchResults", listOf(arg), SEARCH_TIMEOUT)))
        val animes = items.map { item ->
            SAnime.create().apply {
                url = item.href
                title = item.title
                thumbnail_url = absolute(item.image)
            }
        }
        return AnimesPage(animes, false)
    }

    override suspend fun getAnimeDetails(anime: SAnime): SAnime {
        val arg = if (manifest.asyncJS) anime.url else html(absolute(anime.url) ?: anime.url)
        val details = SoraResults.details(SoraResults.parseElement(runtime.call("extractDetails", listOf(arg), DETAILS_TIMEOUT)))
        return SAnime.create().apply {
            url = anime.url
            title = anime.title
            thumbnail_url = anime.thumbnail_url
            description = details?.let(::describe)
            genre = anime.genre
            status = SAnime.UNKNOWN
            initialized = true
        }
    }

    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> {
        val arg = if (manifest.asyncJS) anime.url else html(absolute(anime.url) ?: anime.url)
        val episodes = SoraResults.episodes(SoraResults.parseElement(runtime.call("extractEpisodes", listOf(arg), EPISODES_TIMEOUT)))
        return episodes.map { e ->
            SEpisode.create().apply {
                url = e.href
                episode_number = e.number.toFloat()
                name = e.title.takeIf { it.isNotBlank() && it != e.number.format() } ?: "Серия ${e.number.format()}"
            }
        }.sortedByDescending { it.episode_number }
    }

    override suspend fun getSeasonList(anime: SAnime): List<SAnime> = emptyList()

    override suspend fun getVideoList(episode: SEpisode): List<Video> {
        val raw = when {
            manifest.asyncJS -> runtime.call("extractStreamUrl", listOf(episode.url), STREAM_TIMEOUT)
            else -> runtime.call("extractStreamUrl", listOf(html(absolute(episode.url) ?: episode.url)), STREAM_TIMEOUT)
        }
        val streams = SoraResults.streams(SoraResults.parseElement(raw))
        if (streams.streams.isEmpty()) throw IOException("Модуль «$name» не нашёл видео для этой серии")
        val subtitles = streams.subtitles.mapIndexed { i, url ->
            Track(absolute(url) ?: url, if (streams.subtitles.size == 1) "Субтитры" else "Субтитры ${i + 1}")
        }
        return streams.streams.map { s ->
            val url = if (s.url.startsWith("//")) "https:${s.url}" else s.url
            Video(
                videoUrl = url,
                videoTitle = s.title,
                resolution = RESOLUTION.find(s.title)?.groupValues?.get(1)?.toIntOrNull(),
                headers = headersFor(s),
                subtitleTracks = subtitles,
                initialized = true,
            )
        }
    }

    private fun headersFor(stream: SoraStream): Headers {
        val b = Headers.Builder()
        stream.headers.forEach { (k, v) -> runCatching { b.add(k, v) } }
        if (stream.headers.isEmpty()) {
            val base = baseUrl()
            if (base != null) {
                b.add("Referer", "$base/")
                b.add("Origin", base)
            }
        }
        if (b["User-Agent"] == null) b.add("User-Agent", SoraHttp.DESKTOP_UA)
        return b.build()
    }

    /** `https://host` of the module's site, if known. */
    private fun baseUrl(): String? = manifest.baseUrl.trim().toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}${if (it.port != defaultPort(it.scheme)) ":${it.port}" else ""}" }

    private fun defaultPort(scheme: String) = if (scheme == "https") 443 else 80

    private fun searchUrl(query: String): String {
        val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        val template = manifest.searchBaseUrl.ifBlank { throw IOException("В манифесте модуля «$name» нет searchBaseUrl") }
        return if ("%s" in template) template.replace("%s", encoded) else template + encoded
    }

    private fun absolute(url: String?): String? {
        val u = url?.trim().orEmpty()
        if (u.isEmpty()) return null
        if (u.startsWith("http://") || u.startsWith("https://")) return u
        if (u.startsWith("//")) return "https:$u"
        val base = manifest.baseUrl.trim().toHttpUrlOrNull() ?: return u
        return base.resolve(u)?.toString() ?: u
    }

    private val htmlCache = object : LinkedHashMap<String, Pair<Long, String>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, String>>?) = size > 6
    }

    /** Downloads a page for modules that parse HTML provided by the app (non-async modules). */
    private suspend fun html(url: String): String {
        synchronized(htmlCache) {
            htmlCache[url]?.let { (time, text) -> if (System.currentTimeMillis() - time < 90_000) return text }
        }
        val text = withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url.toHttpUrlOrNull() ?: throw IOException("Неверная ссылка: ${url.take(200)}"))
                .header("User-Agent", SoraHttp.DESKTOP_UA)
                .apply { baseUrl()?.let { header("Referer", "$it/") } }
                .build()
            http.client.newCall(request).execute().use { r: Response ->
                if (!r.isSuccessful) throw IOException("Сайт модуля ответил HTTP ${r.code}")
                SoraRuntime.decode(r.body.bytes(), null, r.body.contentType())
            }
        }
        synchronized(htmlCache) { htmlCache[url] = System.currentTimeMillis() to text }
        return text
    }

    private fun describe(d: SoraDetails): String? = buildList {
        if (d.description.isNotBlank() && !d.description.equals("N/A", true)) add(d.description)
        if (d.aliases.isNotBlank() && !d.aliases.equals("N/A", true)) add("Другие названия: ${d.aliases}")
        if (d.airdate.isNotBlank() && !d.airdate.equals("N/A", true)) add("Выход: ${d.airdate}")
    }.joinToString("\n\n").ifBlank { null }

    /** Stops the module's script engine (the module was removed, disabled or updated). */
    fun close() = runtime.close()

    override fun toString(): String = "$name (Sora)"

    companion object {
        private const val SEARCH_TIMEOUT = 25_000L
        private const val DETAILS_TIMEOUT = 25_000L
        private const val EPISODES_TIMEOUT = 30_000L
        private const val STREAM_TIMEOUT = 40_000L
        private val RESOLUTION = Regex("""(\d{3,4})[pP]""")

        private fun Double.format(): String = if (this % 1.0 == 0.0) toLong().toString() else toString()
    }
}
