package app.hikari.catalog

import app.hikari.data.EpisodeNames
import app.hikari.data.InfoSource
import app.hikari.data.RatingSource
import app.hikari.util.Diag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Scores of one title on a 0–10 scale; null — the site has no score for it (or it isn't loaded yet). */
data class TitleScores(val shikimori: Double? = null, val mal: Double? = null, val anilist: Double? = null) {
    fun pick(source: RatingSource): Double? = when (source) {
        RatingSource.SHIKIMORI -> shikimori
        RatingSource.MAL -> mal
        RatingSource.ANILIST -> anilist
        RatingSource.AVERAGE -> averageScore(listOf(shikimori, mal, anilist))
    }

    /** «Shikimori 8.5 · MAL 8.6 · AniList 8.4» — only the sites that have a score. */
    fun summary(): String? = listOfNotNull(
        formatScore(shikimori)?.let { "Shikimori $it" },
        formatScore(mal)?.let { "MAL $it" },
        formatScore(anilist)?.let { "AniList $it" },
    ).takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

internal fun averageScore(values: List<Double?>): Double? =
    values.filterNotNull().filter { it > 0 }.takeIf { it.isNotEmpty() }?.average()

/** "8.4"; null for no score. */
fun formatScore(value: Double?): String? = value?.takeIf { it > 0 }?.let { String.format(Locale.US, "%.1f", it) }

/** What MyAnimeList or AniList say about a title (in English: neither has Russian descriptions). */
data class ExternalInfo(
    val source: InfoSource,
    val title: String?,
    val description: String?,
    val genres: List<String>,
    val studios: List<String>,
    val episodes: Int?,
    val score: Double?,
    val url: String?,
)

/** The scores remembered for one title; [shikimoriAt] etc. — when they were loaded (0 — never). */
internal class CachedScores(
    var shikimori: Double? = null,
    var shikimoriAt: Long = 0,
    var mal: Double? = null,
    var malAt: Long = 0,
    var anilist: Double? = null,
    var anilistAt: Long = 0,
) {
    fun scores() = TitleScores(shikimori, mal, anilist)

    fun isFresh(site: RatingSource, now: Long): Boolean {
        val (value, at) = when (site) {
            RatingSource.SHIKIMORI -> shikimori to shikimoriAt
            RatingSource.MAL -> mal to malAt
            RatingSource.ANILIST -> anilist to anilistAt
            RatingSource.AVERAGE -> return true
        }
        if (at <= 0) return false
        // «No score» is asked again sooner: a fresh ongoing gets one in a few days.
        val ttl = if (value != null) ExternalCatalogs.SCORE_TTL_MS else ExternalCatalogs.EMPTY_TTL_MS
        return now - at in 0 until ttl
    }

    fun set(site: RatingSource, value: Double?, now: Long) {
        val v = value?.takeIf { it > 0 }
        when (site) {
            RatingSource.SHIKIMORI -> { shikimori = v; shikimoriAt = now }
            RatingSource.MAL -> { mal = v; malAt = now }
            RatingSource.ANILIST -> { anilist = v; anilistAt = now }
            RatingSource.AVERAGE -> Unit
        }
    }
}

/** The episodes of one title on Kitsu: frames and titles by number. */
private class KitsuEpisodes(val frames: Map<Int, String> = emptyMap(), val titles: Map<Int, String> = emptyMap())

/** The episodes of one release on AniLibria: Russian titles and frames by number. */
private class AnilibriaEpisodes(val titles: Map<Int, String> = emptyMap(), val previews: Map<Int, String> = emptyMap())

/** The episodes of one title on TMDB: Russian titles and frames by the Shikimori number. */
internal class TmdbEpisodes(val titles: Map<Int, String> = emptyMap(), val stills: Map<Int, String> = emptyMap())

/** An answer of a site with the time it came. */
private class Timed<T>(val at: Long, val value: T)

internal enum class GuideKind { FRAMES, RUSSIAN, ENGLISH }

/** One part of what is known of the episodes: number → picture or title, and when it was asked. */
@Serializable
internal data class GuidePart(val at: Long = 0, val map: Map<Int, String> = emptyMap())

/** What is known of the episodes of one title, kept on the phone between launches. */
@Serializable
internal data class StoredGuide(
    val frames: GuidePart? = null,
    val ru: GuidePart? = null,
    val en: GuidePart? = null,
    /** What was kept by another version of the sites' list shows, but is asked again. */
    val v: Int = 0,
) {
    fun part(kind: GuideKind): GuidePart? = when (kind) {
        GuideKind.FRAMES -> frames
        GuideKind.RUSSIAN -> ru
        GuideKind.ENGLISH -> en
    }

    fun with(kind: GuideKind, part: GuidePart): StoredGuide = when (kind) {
        GuideKind.FRAMES -> copy(frames = part)
        GuideKind.RUSSIAN -> copy(ru = part)
        GuideKind.ENGLISH -> copy(en = part)
    }.let { if (it.v == GUIDE_VERSION) it else it.copy(v = GUIDE_VERSION).staleExcept(kind) }

    /** Parts kept by another version are kept on screen but asked again. */
    private fun staleExcept(kind: GuideKind): StoredGuide = copy(
        frames = frames?.takeIf { kind == GuideKind.FRAMES } ?: frames?.copy(at = 0),
        ru = ru?.takeIf { kind == GuideKind.RUSSIAN } ?: ru?.copy(at = 0),
        en = en?.takeIf { kind == GuideKind.ENGLISH } ?: en?.copy(at = 0),
    )

    companion object {
        /** The sites asked for the episodes; another number asks again for everything kept before (TMDB came in 2). */
        const val GUIDE_VERSION = 2
    }
}

/**
 * Scores and information from MyAnimeList (through the open Jikan API, no key needed) and AniList (its public
 * GraphQL API). Shikimori ids are MyAnimeList ids, so every catalogue entry is found on both directly.
 * Scores are kept in [file] for days: sorting the library by score doesn't ask the sites every time.
 */
class ExternalCatalogs(
    baseClient: OkHttpClient,
    /** Shikimori scores of up to 50 titles in one request. */
    private val shikimoriScores: suspend (List<Long>) -> Map<Long, Double>,
    private val file: File,
    private val jikanBase: String = "https://api.jikan.moe/v4",
    private val anilistUrl: String = "https://graphql.anilist.co",
    private val kitsuBase: String = "https://kitsu.io/api/edge",
    private val malBase: String = "https://myanimelist.net",
    private val anilibriaBase: String = "https://anilibria.top/api/v1",
    private val animelibBase: String = "https://api.cdnlibs.org/api",
    /** A title on Shikimori: its names to find it by on the other sites, the day it came out to check what is found. */
    private val shikimoriInfo: suspend (Long) -> CatalogAnime? = { null },
    private val tmdbBase: String = "https://api.themoviedb.org/3",
    /** The key of the TMDB API; blank — TMDB is not asked. */
    private val tmdbKey: String = "",
    /** Where the frames and titles of the episodes are kept between launches; null — in memory only. */
    private val guideDir: File? = null,
    /** Jikan allows 3 requests a second and 60 a minute. */
    private val jikanGapMs: Long = 1_100,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val client = baseClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    /** Jikan is often slow or out of reach: it is only the fallback, and it may not hold anything up for long. */
    private val jikanClient = baseClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    private val malLock = Mutex()
    @Volatile private var lastMalAt = 0L

    private val cacheLock = Mutex()
    private val saveLock = Mutex()
    private var cache: HashMap<Long, CachedScores>? = null
    private val jikanLock = Mutex()
    @Volatile private var lastJikanAt = 0L
    private val infoCache = object : LinkedHashMap<String, ExternalInfo>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ExternalInfo>?): Boolean = size > 40
    }

    /** The three scores of [malId]; [shikimoriScore] — already known from the page (0 — Shikimori has none). */
    suspend fun scores(malId: Long, shikimoriScore: Double? = null): TitleScores = withContext(Dispatchers.IO) {
        if (shikimoriScore != null) remember(mapOf(malId to shikimoriScore), RatingSource.SHIKIMORI)
        for (site in SITES) fetchMissing(listOf(malId), site)
        cacheLock.withLock { loaded()[malId]?.scores() ?: TitleScores() }
    }

    /**
     * Scores of [malIds] from [source]; what isn't remembered is loaded. [onUpdate] gets the scores known so far
     * after every batch: MyAnimeList answers one title a second, a big library is filled in gradually.
     */
    suspend fun scoresFor(
        malIds: Collection<Long>,
        source: RatingSource,
        onUpdate: (Map<Long, Double>) -> Unit = {},
    ): Map<Long, Double> = withContext(Dispatchers.IO) {
        val ids = malIds.distinct()
        onUpdate(cached(ids, source))
        val sites = if (source == RatingSource.AVERAGE) SITES else listOf(source)
        for (site in sites) fetchMissing(ids, site) { onUpdate(cached(ids, source)) }
        cached(ids, source).also(onUpdate)
    }

    /** The description and genres from MyAnimeList or AniList; null for Shikimori or a title the site doesn't have. */
    suspend fun info(malId: Long, source: InfoSource): ExternalInfo? = withContext(Dispatchers.IO) {
        if (source == InfoSource.SHIKIMORI) return@withContext null
        val key = source.name + ":" + malId
        synchronized(infoCache) { infoCache[key] }?.let { return@withContext it }
        val info = when (source) {
            InfoSource.MAL -> jikanInfo(malId)
            InfoSource.ANILIST -> anilistInfo(malId)
            InfoSource.SHIKIMORI -> null
        } ?: return@withContext null
        remember(mapOf(malId to info.score), if (source == InfoSource.MAL) RatingSource.MAL else RatingSource.ANILIST)
        synchronized(infoCache) { infoCache[key] = info }
        info
    }

    private suspend fun cached(ids: List<Long>, source: RatingSource): Map<Long, Double> = cacheLock.withLock {
        val c = loaded()
        buildMap { for (id in ids) c[id]?.scores()?.pick(source)?.let { put(id, it) } }
    }

    private suspend fun fetchMissing(ids: List<Long>, site: RatingSource, onBatch: suspend () -> Unit = {}) {
        val t = now()
        val missing = cacheLock.withLock {
            val c = loaded()
            ids.filter { id -> c[id]?.isFresh(site, t) != true }
        }
        if (missing.isEmpty()) return
        try {
            when (site) {
                RatingSource.SHIKIMORI -> for (chunk in missing.chunked(50)) {
                    val got = shikimoriScores(chunk)
                    remember(chunk.associateWith { got[it] }, site)
                    onBatch()
                }
                RatingSource.ANILIST -> for (chunk in missing.chunked(50)) {
                    val got = anilistScores(chunk)
                    remember(chunk.associateWith { got[it] }, site)
                    onBatch()
                }
                RatingSource.MAL -> for (chunk in missing.chunked(5)) {
                    val got = chunk.associateWith { id -> jikanInfo(id)?.score }
                    remember(got, site)
                    onBatch()
                }
                RatingSource.AVERAGE -> Unit
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // What was loaded stays; the rest is asked next time.
            Diag.w(TAG, site.title + ": " + (e.message ?: e.javaClass.simpleName))
        }
    }

    private suspend fun remember(values: Map<Long, Double?>, site: RatingSource) {
        if (values.isEmpty()) return
        val t = now()
        val text = cacheLock.withLock {
            val c = loaded()
            for ((id, v) in values) c.getOrPut(id) { CachedScores() }.set(site, v, t)
            encodeScores(c)
        }
        saveLock.withLock {
            runCatching {
                val tmp = File(file.path + ".tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(file)) {
                    file.writeText(text)
                    tmp.delete()
                }
            }.onFailure { Diag.w(TAG, "Не удалось сохранить оценки: " + it.message) }
        }
    }

    /** Under [cacheLock]. */
    private fun loaded(): HashMap<Long, CachedScores> = cache ?: run {
        val text = runCatching { if (file.exists()) file.readText() else "" }.getOrDefault("")
        decodeScores(text).also { cache = it }
    }

    // ---- The episodes of a title: frames and titles ------------------------------------------------------------

    private val guides = ConcurrentHashMap<Long, StoredGuide>()
    private val onceLocks = ConcurrentHashMap<String, Mutex>()
    private val kitsuCache = ConcurrentHashMap<Long, Timed<KitsuEpisodes>>()
    private val anilibriaCache = ConcurrentHashMap<Long, Timed<AnilibriaEpisodes>>()
    private val animelibCache = ConcurrentHashMap<Long, Timed<Map<Int, String>>>()
    private val shikimoriCache = ConcurrentHashMap<Long, Timed<CatalogAnime>>()
    private val tmdbCache = ConcurrentHashMap<Long, Timed<TmdbEpisodes>>()
    private val kitsuPermits = Semaphore(4)
    @Volatile private var guideWrites = 0

    /**
     * Frames of the episodes of [malId] (number → picture), for the sources that give none. What is known comes at
     * once — kept on the phone from the last time, even after a restart — then fresh frames, if those are older than
     * [GUIDE_FRESH_MS]. Kitsu and AniLibria are asked together: the one with more frames gives them, the other fills
     * the gaps; MyAnimeList (Jikan, slow and often out of reach) only when neither has any. Nothing comes — nobody
     * has them, or the sites could not be reached (they are asked again next time).
     */
    fun frames(malId: Long): Flow<Map<Int, String>> = guideFlow(malId, GuideKind.FRAMES)

    /**
     * Titles of the episodes of [malId] (number → title), the same whichever source plays them, in the [language]
     * chosen: known ones at once, fresh ones after them, as with [frames].
     * [EpisodeNames.RUSSIAN] — from AnimeLib and AniLibria (neither has every title, nor always every episode);
     * [EpisodeNames.ENGLISH] — the list of episodes on myanimelist.net, the gaps filled from Kitsu.
     */
    fun titles(malId: Long, language: EpisodeNames): Flow<Map<Int, String>> = when (language) {
        EpisodeNames.SOURCE -> emptyFlow()
        EpisodeNames.RUSSIAN -> guideFlow(malId, GuideKind.RUSSIAN)
        EpisodeNames.ENGLISH -> guideFlow(malId, GuideKind.ENGLISH)
    }

    /** The last of [frames]: what is known, refreshed when it is old. Empty — nobody has them. */
    suspend fun episodeFrames(malId: Long): Map<Int, String> = frames(malId).lastOrNull().orEmpty()

    /** The last of [titles]: what is known, refreshed when it is old. Empty — nobody has them. */
    suspend fun episodeTitles(malId: Long, language: EpisodeNames = EpisodeNames.RUSSIAN): Map<Int, String> =
        titles(malId, language).lastOrNull().orEmpty()

    private fun guideFlow(malId: Long, kind: GuideKind): Flow<Map<Int, String>> = flow {
        val stored = storedGuide(malId)
        val known = stored.part(kind)
        if (known != null && known.map.isNotEmpty()) emit(known.map)
        if (known != null && stored.isFresh(known)) return@flow
        // Two pages of one title at once (the anime page and the player) ask the sites once.
        val fresh = once("$kind:$malId", { storedGuide(malId).let { g -> g.part(kind)?.takeIf { g.isFresh(it) }?.map } }) {
            fetchGuide(malId, kind)?.also { saveGuide(malId, kind, it) }
        } ?: return@flow
        // A site that lost its titles keeps the old ones on screen.
        if (fresh.isNotEmpty() && fresh != known?.map) emit(fresh)
    }.flowOn(Dispatchers.IO)

    /** Asks the sites; null — not one of them could be reached. */
    private suspend fun fetchGuide(malId: Long, kind: GuideKind): Map<Int, String>? = coroutineScope {
        when (kind) {
            GuideKind.FRAMES -> {
                val kitsu = async { kitsu(malId) }
                val libria = async { anilibria(malId) }
                val tmdb = async { tmdb(malId) }
                val k = kitsu.await()
                val l = libria.await()
                val t = tmdb.await()
                if (k == null && l == null && t == null) return@coroutineScope null
                // TMDB only fills the gaps: its pictures are on a host that may be out of reach.
                val merged = t?.stills.orEmpty() + mergeTitles(k?.frames.orEmpty(), l?.previews.orEmpty())
                when {
                    merged.isNotEmpty() -> merged
                    // Only when both answered: Jikan is slow, and a failed site may have frames next time.
                    k != null && l != null -> runCatching { jikanFrames(malId) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                        .orEmpty()
                    else -> null
                }
            }
            GuideKind.RUSSIAN -> {
                val tmdb = async { tmdb(malId) }
                val lib = async { animelib(malId) }
                val libria = async { anilibria(malId) }
                val t = tmdb.await()
                val a = lib.await()
                val b = libria.await()
                if (t == null && a == null && b == null) null else mergeTitles(t?.titles.orEmpty(), a.orEmpty(), b?.titles.orEmpty())
            }
            GuideKind.ENGLISH -> {
                val mal = async {
                    runCatching { malEpisodeTitles(malId, MAX_EPISODES) }
                        .onFailure { if (it is CancellationException) throw it else Diag.w(TAG, "MyAnimeList: " + it.message) }
                        .getOrNull()
                }
                val kitsu = async { kitsu(malId) }
                val m = mal.await()
                val k = kitsu.await()
                if (m == null && k == null) null else k?.titles.orEmpty() + m.orEmpty()
            }
        }
    }

    /** One fetch of [key] at a time: the second caller waits and takes the first one's answer from [cached]. */
    private suspend fun <T : Any> once(key: String, cached: () -> T?, fetch: suspend () -> T?): T? {
        cached()?.let { return it }
        return onceLocks.getOrPut(key) { Mutex() }.withLock { cached() ?: fetch() }
    }

    private fun <T : Any> ConcurrentHashMap<Long, Timed<T>>.fresh(malId: Long): T? =
        get(malId)?.takeIf { now() - it.at < GUIDE_FRESH_MS }?.value

    /** [malId] on Shikimori; null — Shikimori could not be reached. */
    private suspend fun shikimori(malId: Long): CatalogAnime? = once("shikimori:$malId", { shikimoriCache.fresh(malId) }) {
        site("Shikimori") { shikimoriInfo(malId) }?.also { shikimoriCache[malId] = Timed(now(), it) }
    }

    /** The names of [malId] on Shikimori to search the other sites by; null — Shikimori could not be reached. */
    private suspend fun names(malId: Long): List<String>? = shikimori(malId)
        ?.let { listOfNotNull(it.russian, it.name, it.english) }
        ?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct()?.take(3)
        ?.takeIf { it.isNotEmpty() }

    /**
     * The episodes of [malId] on TMDB: Russian titles and frames. TMDB keeps the seasons of an anime as one show and
     * often as one season, so the show found by the names is checked by the day [malId] came out: its first episode
     * is the TMDB episode that came out that day, and the numbers go on from it. Null — TMDB could not be reached,
     * or there is no key for it (then it does not count as a site that answered).
     */
    private suspend fun tmdb(malId: Long): TmdbEpisodes? {
        if (tmdbKey.isBlank()) return null
        return once("tmdb:$malId", { tmdbCache.fresh(malId) }) {
            val info = shikimori(malId) ?: return@once null
            site("TMDB") { tmdbFetch(info) }?.also { tmdbCache[malId] = Timed(now(), it) }
        }
    }

    private fun tmdbFetch(info: CatalogAnime): TmdbEpisodes? {
        val aired = info.airedOn?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() } ?: return TmdbEpisodes()
        // A film or a clip has no episodes to name.
        if (info.kind in setOf("movie", "music", "pv", "cm")) return TmdbEpisodes()
        val count = info.episodes.takeIf { it > 0 } ?: info.episodesAired
        var reached = false
        val tried = HashSet<Long>()
        for (query in listOfNotNull(info.english, info.name, info.japanese).map { it.trim() }.filter { it.isNotEmpty() }.distinct()) {
            val found = tmdbGet("/search/tv", "query" to query) ?: continue
            reached = true
            for (id in parseTmdbSearch(found).filter { it !in tried }.take(3)) {
                tried += id
                val show = tmdbShow(id) ?: return null
                matchTmdbEpisodes(show, aired, count)?.let { return it }
            }
        }
        return if (reached) TmdbEpisodes() else null
    }

    /** A TMDB show with all its seasons: up to 20 of them come in one request, the rest after. */
    private fun tmdbShow(id: Long): JsonObject? {
        val first = tmdbGet("/tv/$id", "append_to_response" to (0 until 20).joinToString(",") { "season/$it" }) ?: return null
        val seasons = (first["seasons"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("season_number") as? JsonPrimitive)?.intOrNull }
        val more = seasons.filter { it >= 20 }
        if (more.isEmpty()) return first
        val extra = more.chunked(20).mapNotNull { chunk ->
            tmdbGet("/tv/$id", "append_to_response" to chunk.joinToString(",") { "season/$it" })
        }
        return JsonObject(first + extra.flatMap { o -> o.entries.filter { it.key.startsWith("season/") }.map { it.toPair() } })
    }

    private fun tmdbGet(path: String, vararg params: Pair<String, String>): JsonObject? {
        val url = (tmdbBase + path).toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("api_key", tmdbKey)
            ?.addQueryParameter("language", "ru-RU")
            ?.apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }
            ?.build() ?: return null
        val request = Request.Builder().url(url).header("Accept", "application/json").header("User-Agent", USER_AGENT).build()
        return client.newCall(request).execute().use { r -> if (r.isSuccessful) parseObject(r.body.string()) else null }
    }

    /** The episodes of [malId] on Kitsu, frames and titles in one go; null — Kitsu could not be reached. */
    private suspend fun kitsu(malId: Long): KitsuEpisodes? = once("kitsu:$malId", { kitsuCache.fresh(malId) }) {
        site("Kitsu") { kitsuFetch(malId, MAX_EPISODES) }?.also { kitsuCache[malId] = Timed(now(), it) }
    }

    /** The release of [malId] on AniLibria: titles and frames of its episodes; null — it could not be reached. */
    private suspend fun anilibria(malId: Long): AnilibriaEpisodes? = once("anilibria:$malId", { anilibriaCache.fresh(malId) }) {
        val names = names(malId) ?: return@once null
        site("AniLibria") { anilibriaFetch(malId, names) }?.also { anilibriaCache[malId] = Timed(now(), it) }
    }

    /** The Russian titles of [malId] on AnimeLib; null — it could not be reached. */
    private suspend fun animelib(malId: Long): Map<Int, String>? = once("animelib:$malId", { animelibCache.fresh(malId) }) {
        val names = names(malId) ?: return@once null
        site("AnimeLib") { animelibFetch(malId, names) }?.also { animelibCache[malId] = Timed(now(), it) }
    }

    private suspend fun <T> site(name: String, block: suspend () -> T?): T? =
        runCatching { block() }
            .onFailure { if (it is CancellationException) throw it else Diag.w(TAG, "$name: " + it.message) }
            .getOrNull()

    /**
     * The release of [malId] on AniLibria, found by the [names] of the title (its releases carry the Shikimori and
     * MyAnimeList ids, so the one found is the right one, not just a similar name), with the titles and the frames
     * of its episodes. Null — AniLibria could not be reached; empty — it has no such release.
     */
    private fun anilibriaFetch(malId: Long, names: List<String>): AnilibriaEpisodes? {
        var reached = false
        for (name in names) {
            val found = anilibriaGet("$anilibriaBase/app/search/releases?query=" + java.net.URLEncoder.encode(name, "UTF-8")) as? JsonArray
                ?: continue
            reached = true
            val id = findAnilibriaRelease(found, malId) ?: continue
            val release = anilibriaGet("$anilibriaBase/anime/releases/$id") as? JsonObject ?: return null
            return AnilibriaEpisodes(parseAnilibriaTitles(release), parseAnilibriaPreviews(release, anilibriaBase.substringBefore("/api/")))
        }
        return if (reached) AnilibriaEpisodes() else null
    }

    /**
     * The anime [malId] on AnimeLib (anilib.me), found by the [names] of the title — every result links to its page on
     * Shikimori, so the one found is the right one — and the titles of its episodes. AnimeLib has no open API: this
     * is the one its site uses, asked the way the site asks it. Null — AnimeLib could not be reached; empty — no such
     * anime there (it hides some licensed ones) or no titles in it.
     */
    private fun animelibFetch(malId: Long, names: List<String>): Map<Int, String>? {
        var reached = false
        for (name in names) {
            val found = animelibGet("$animelibBase/anime?q=" + java.net.URLEncoder.encode(name, "UTF-8")) ?: continue
            reached = true
            val slug = findAnimelibAnime(found, malId) ?: continue
            val episodes = animelibGet("$animelibBase/episodes?anime_id=" + java.net.URLEncoder.encode(slug, "UTF-8")) ?: return null
            return parseAnimelibTitles(episodes)
        }
        return if (reached) emptyMap() else null
    }

    private fun animelibGet(url: String): JsonObject? {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", DESKTOP_AGENT)
            .header("Site-Id", "5")
            .header("Referer", "https://anilib.me/")
            .header("Origin", "https://anilib.me")
            .build()
        return client.newCall(request).execute().use { r -> if (r.isSuccessful) parseObject(r.body.string()) else null }
    }

    private fun anilibriaGet(url: String): JsonElement? {
        val request = Request.Builder().url(url).header("Accept", "application/json").header("User-Agent", USER_AGENT).build()
        return client.newCall(request).execute().use { r ->
            if (!r.isSuccessful) null else runCatching { Json.parseToJsonElement(r.body.string()) }.getOrNull()
        }
    }

    private fun kitsuGet(url: String): JsonObject? {
        val request = Request.Builder().url(url).header("Accept", "application/vnd.api+json").header("User-Agent", USER_AGENT).build()
        return client.newCall(request).execute().use { r -> if (r.isSuccessful) parseObject(r.body.string()) else null }
    }

    /** Kitsu gives 20 episodes a page: the first one tells how many there are, the rest are asked at once. */
    private suspend fun kitsuFetch(malId: Long, maxEpisodes: Int): KitsuEpisodes? {
        val mapping = kitsuGet("$kitsuBase/mappings?filter%5BexternalSite%5D=myanimelist/anime&filter%5BexternalId%5D=$malId&include=item")
            ?: return null
        val kitsuId = (mapping["included"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { (it["type"] as? JsonPrimitive)?.contentOrNull == "anime" }
            ?.let { (it["id"] as? JsonPrimitive)?.contentOrNull }
            ?: return KitsuEpisodes()
        fun page(offset: Int) = kitsuGet(
            "$kitsuBase/anime/$kitsuId/episodes?page%5Blimit%5D=20&page%5Boffset%5D=$offset&sort=number" +
                "&fields%5Bepisodes%5D=number,thumbnail,canonicalTitle,titles",
        )
        val first = page(0) ?: return null
        val count = ((first["meta"] as? JsonObject)?.get("count") as? JsonPrimitive)?.intOrNull ?: 0
        val rest = coroutineScope {
            (20 until minOf(count, maxEpisodes) step 20).map { offset -> async { kitsuPermits.withPermit { page(offset) } } }.awaitAll()
        }
        val frames = LinkedHashMap<Int, String>()
        val titles = LinkedHashMap<Int, String>()
        for (p in listOf(first) + rest.filterNotNull()) {
            val data = p["data"] as? JsonArray ?: continue
            frames.putAll(parseKitsuFrames(data))
            titles.putAll(parseKitsuTitles(data))
        }
        return KitsuEpisodes(frames, titles)
    }

    /** What is kept of [malId]: in memory, else on the phone ([guideDir]), else nothing yet. */
    private fun StoredGuide.isFresh(part: GuidePart): Boolean = v == StoredGuide.GUIDE_VERSION && now() - part.at < GUIDE_FRESH_MS

    private fun storedGuide(malId: Long): StoredGuide = guides[malId] ?: run {
        val f = guideDir?.let { File(it, "$malId.json") }
        val read = f?.takeIf { it.exists() }?.let { file ->
            runCatching { GUIDE_JSON.decodeFromString(StoredGuide.serializer(), file.readText()) }.getOrNull()
        } ?: StoredGuide()
        guides.putIfAbsent(malId, read) ?: read
    }

    private fun saveGuide(malId: Long, kind: GuideKind, map: Map<Int, String>) {
        val base = storedGuide(malId)
        val updated = guides.compute(malId) { _, old -> (old ?: base).with(kind, GuidePart(now(), map)) }!!
        val dir = guideDir ?: return
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "$malId.json.tmp")
            tmp.writeText(GUIDE_JSON.encodeToString(StoredGuide.serializer(), updated))
            if (!tmp.renameTo(File(dir, "$malId.json"))) tmp.delete()
            // Only the titles looked at lately are kept.
            if (++guideWrites % 20 == 0) {
                dir.listFiles { f -> f.name.endsWith(".json") }
                    ?.sortedByDescending { it.lastModified() }
                    ?.drop(GUIDE_KEEP)
                    ?.forEach { it.delete() }
            }
        }.onFailure { Diag.w(TAG, "Серии: не сохранить: " + it.message) }
    }

    /** The list of episodes on myanimelist.net, 100 to a page. Null — the site could not be reached. */
    private suspend fun malEpisodeTitles(malId: Long, maxEpisodes: Int): Map<Int, String>? {
        val out = LinkedHashMap<Int, String>()
        var offset = 0
        while (offset < maxEpisodes) {
            val url = "$malBase/anime/$malId/x/episode" + if (offset > 0) "?offset=$offset" else ""
            val page = malGet(url, DESKTOP_AGENT) ?: return if (offset == 0) null else out
            out.putAll(parseMalEpisodeTitles(page))
            val rows = MAL_EPISODE_NUMBER.findAll(page).count()
            // A full page means there may be another one.
            if (rows < MAL_EPISODES_PAGE) break
            offset += rows
        }
        return out
    }

    /** A page of myanimelist.net, no faster than one in 400 ms; null — no answer (404 — an empty page). */
    private suspend fun malGet(url: String, agent: String): String? = malLock.withLock {
        val wait = lastMalAt + 400 - now()
        if (wait > 0) delay(wait)
        lastMalAt = now()
        val request = Request.Builder().url(url).header("User-Agent", agent).header("Accept-Language", "en").build()
        client.newCall(request).execute().use { r ->
            when {
                r.code == 404 -> ""
                r.isSuccessful -> r.body.string()
                else -> null
            }
        }
    }

    private suspend fun jikanFrames(malId: Long): Map<Int, String> {
        val out = LinkedHashMap<Int, String>()
        for (page in 1..3) {
            val root = jikanGet("$jikanBase/anime/$malId/videos/episodes?page=$page") ?: break
            val data = root["data"] as? JsonArray ?: break
            for (item in data) {
                val o = item as? JsonObject ?: continue
                val number = (o["mal_id"] as? JsonPrimitive)?.content?.toIntOrNull() ?: continue
                val url = ((o["images"] as? JsonObject)?.get("jpg") as? JsonObject)?.get("image_url")
                    ?.let { (it as? JsonPrimitive)?.contentOrNull }
                    ?.takeIf { it.startsWith("http") && "icon-banned" !in it && "questionmark" !in it }
                    ?: continue
                out[number] = url
            }
            val more = ((root["pagination"] as? JsonObject)?.get("has_next_page") as? JsonPrimitive)?.content == "true"
            if (!more) break
        }
        return out
    }

    /** MyAnimeList: its own page first (fast and reachable), the Jikan API when the page gives nothing. */
    private suspend fun jikanInfo(malId: Long): ExternalInfo? {
        malPageInfo(malId)?.let { return it }
        return jikanApiInfo(malId)
    }

    /** The page of [malId] on myanimelist.net, read for the score, the description, the genres and the studios. */
    private suspend fun malPageInfo(malId: Long): ExternalInfo? = runCatching {
        malGet("$malBase/anime/$malId", BROWSER_AGENT)?.let { parseMalPage(it, "$malBase/anime/$malId") }
    }.getOrNull()

    private suspend fun jikanApiInfo(malId: Long): ExternalInfo? {
        val root = runCatching { jikanGet("$jikanBase/anime/$malId") }.getOrNull() ?: return null
        val data = root["data"] as? JsonObject ?: return null
        return parseJikan(data)
    }

    private suspend fun jikanGet(url: String): JsonObject? = jikanLock.withLock {
        repeat(3) { attempt ->
            val wait = lastJikanAt + jikanGapMs - now()
            if (wait > 0) delay(wait)
            lastJikanAt = now()
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()
            val root: JsonObject? = jikanClient.newCall(request).execute().use { r ->
                when {
                    r.code == 404 -> return@withLock null
                    // Too often: wait a little and try again.
                    r.code == 429 -> null
                    !r.isSuccessful -> throw IOException("HTTP " + r.code)
                    else -> parseObject(r.body.string())
                }
            }
            if (root != null) return@withLock root
            delay(2_000L * (attempt + 1))
        }
        throw IOException("слишком много запросов, попробуйте позже")
    }

    private suspend fun anilistInfo(malId: Long): ExternalInfo? {
        val root = anilistPost(ANILIST_MEDIA, buildJsonObject { put("id", malId) }) ?: return null
        val media = (root["data"] as? JsonObject)?.get("Media") as? JsonObject ?: return null
        return parseAniList(media)
    }

    private suspend fun anilistScores(ids: List<Long>): Map<Long, Double> {
        val variables = buildJsonObject { put("ids", JsonArray(ids.map { JsonPrimitive(it) })) }
        val root = anilistPost(ANILIST_PAGE, variables) ?: return emptyMap()
        val page = (root["data"] as? JsonObject)?.get("Page") as? JsonObject
        val media = page?.get("media") as? JsonArray ?: return emptyMap()
        return buildMap {
            for (e in media) {
                val o = e as? JsonObject ?: continue
                val id = (o["idMal"] as? JsonPrimitive)?.longOrNull ?: continue
                anilistScore(o)?.let { put(id, it) }
            }
        }
    }

    private suspend fun anilistPost(query: String, variables: JsonObject): JsonObject? {
        val body = buildJsonObject {
            put("query", query)
            put("variables", variables)
        }.toString()
        repeat(2) {
            val request = Request.Builder()
                .url(anilistUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .post(body.toRequestBody(JSON_TYPE))
                .build()
            val root: JsonObject? = client.newCall(request).execute().use { r ->
                when {
                    // AniList answers 404 for a title it doesn't have.
                    r.code == 404 -> return null
                    r.code == 429 -> null
                    !r.isSuccessful -> throw IOException("HTTP " + r.code)
                    else -> parseObject(r.body.string())
                }
            }
            if (root != null) return root
            delay(3_000)
        }
        throw IOException("слишком много запросов, попробуйте позже")
    }

    companion object {
        private const val TAG = "External"
        private const val USER_AGENT = "Hikari"
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private val SITES = listOf(RatingSource.SHIKIMORI, RatingSource.MAL, RatingSource.ANILIST)
        internal const val SCORE_TTL_MS = 7L * 24 * 60 * 60 * 1000
        internal const val EMPTY_TTL_MS = 24L * 60 * 60 * 1000

        private const val ANILIST_MEDIA =
            "query (\$id: Int) { Media(idMal: \$id, type: ANIME) { siteUrl averageScore meanScore " +
                "description(asHtml: false) genres episodes title { romaji english } " +
                "studios(isMain: true) { nodes { name } } } }"
        private const val ANILIST_PAGE =
            "query (\$ids: [Int]) { Page(page: 1, perPage: 50) { media(idMal_in: \$ids, type: ANIME) " +
                "{ idMal averageScore meanScore } } }"

        private val WRITTEN_BY = Regex("""\s*\[Written by [^\]]*]\s*$""")
        private val SOURCE_NOTE = Regex("""\s*\(Source:[^)]*\)\s*$""")
        private val BR = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
        private val TAG_RE = Regex("""<[^>]+>""")
        private val BLANK_LINES = Regex("""\n{3,}""")

        private fun parseObject(text: String): JsonObject? =
            runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()

        private fun JsonObject.text(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        private fun names(e: Any?): List<String> =
            (e as? JsonArray)?.mapNotNull { (it as? JsonObject)?.text("name") }.orEmpty()

        private const val BROWSER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

        /** Kitsu `episodes`: number → the original frame. */
        internal fun parseKitsuFrames(data: JsonArray): Map<Int, String> = buildMap {
            for (item in data) {
                val a = (item as? JsonObject)?.get("attributes") as? JsonObject ?: continue
                val number = (a["number"] as? JsonPrimitive)?.intOrNull ?: continue
                val thumb = (a["thumbnail"] as? JsonObject)?.let { t ->
                    listOf("original", "large", "medium").firstNotNullOfOrNull { (t[it] as? JsonPrimitive)?.contentOrNull }
                }?.takeIf { it.startsWith("http") } ?: continue
                put(number, thumb)
            }
        }

        /** Kitsu `episodes`: number → the English title (the romaji one if there is no other). */
        internal fun parseKitsuTitles(data: JsonArray): Map<Int, String> = buildMap {
            for (item in data) {
                val a = (item as? JsonObject)?.get("attributes") as? JsonObject ?: continue
                val number = (a["number"] as? JsonPrimitive)?.intOrNull ?: continue
                val titles = a["titles"] as? JsonObject
                val title = (listOf("en_us", "en").mapNotNull { titles?.text(it) } + listOfNotNull(a.text("canonicalTitle"), titles?.text("en_jp")))
                    .map { html(it) }
                    .firstOrNull { isEpisodeTitle(it) }
                    ?: continue
                put(number, title)
            }
        }

        private val MAL_EPISODE_NUMBER = Regex("""<td class="episode-number[^"]*"[^>]*>\s*(\d+)\s*</td>""")
        private val MAL_EPISODE_ROW = Regex(
            """<td class="episode-number[^"]*"[^>]*>\s*(\d+)\s*</td>[\s\S]*?<td class="episode-title[^"]*"[^>]*>([\s\S]*?)</td>""",
        )

        /** The bold link (desktop) or the bold line (mobile) of the title cell is the English title. */
        private val MAL_EPISODE_TITLE = Regex("""<(?:a|span)\b[^>]*\bclass="[^"]*\bfw-b\b[^"]*"[^>]*>([^<]+)<""")
        private const val MAL_EPISODES_PAGE = 100
        private const val DESKTOP_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

        /** The list of episodes on myanimelist.net (desktop or mobile page): number → the English title. */
        internal fun parseMalEpisodeTitles(page: String): Map<Int, String> = buildMap {
            for (row in MAL_EPISODE_ROW.findAll(page)) {
                val number = row.groupValues[1].toIntOrNull() ?: continue
                val title = MAL_EPISODE_TITLE.find(row.groupValues[2])?.groupValues?.get(1)?.let(::html) ?: continue
                if (isEpisodeTitle(title)) put(number, title)
            }
        }

        private val PLACEHOLDER_TITLE = Regex(
            """^(?:(?:episode|ep\.?|e|серия|эпизод)\s*[#№]?\s*\d+(?:[.,]\d+)?|\d+(?:[.,]\d+)?\s*(?:серия|эпизод))$""",
            RegexOption.IGNORE_CASE,
        )

        /** A real title, not «Episode 12» or «12 серия» that the sites put in until the episode has one. */
        internal fun isEpisodeTitle(text: String): Boolean = text.isNotBlank() && !PLACEHOLDER_TITLE.matches(text.trim())

        /** AniLibria search results: the id of the release that is [malId] on Shikimori or MyAnimeList. */
        internal fun findAnilibriaRelease(results: JsonArray, malId: Long): Long? = results
            .mapNotNull { it as? JsonObject }
            .firstOrNull { r ->
                listOf("shikimori", "mal").any { site -> ((r[site] as? JsonObject)?.get("id") as? JsonPrimitive)?.longOrNull == malId }
            }
            ?.let { (it["id"] as? JsonPrimitive)?.longOrNull }

        /** An AniLibria release: number → the Russian title of the episode (the episodes without one are left out). */
        internal fun parseAnilibriaTitles(release: JsonObject): Map<Int, String> = buildMap {
            val episodes = release["episodes"] as? JsonArray ?: return@buildMap
            for (item in episodes) {
                val e = item as? JsonObject ?: continue
                val ordinal = (e["ordinal"] as? JsonPrimitive)?.doubleOrNull ?: continue
                if (ordinal < 0 || ordinal != Math.floor(ordinal)) continue
                val title = e.text("name")?.let(::cleanRussianTitle)?.takeIf(::isEpisodeTitle) ?: continue
                put(ordinal.toInt(), title)
            }
        }

        /** The frames and titles of the episodes are asked again when older than this; older ones still show at once. */
        internal const val GUIDE_FRESH_MS = 6L * 60 * 60 * 1000

        /** The titles whose episodes are kept on the phone. */
        private const val GUIDE_KEEP = 300

        /** Episodes asked for on the sites that go page by page (Kitsu, MyAnimeList). */
        private const val MAX_EPISODES = 300

        private val GUIDE_JSON = Json { ignoreUnknownKeys = true }

        /** An AniLibria release: number → the frame of the episode ([site] — where its relative paths lead). */
        internal fun parseAnilibriaPreviews(release: JsonObject, site: String): Map<Int, String> = buildMap {
            for (item in (release["episodes"] as? JsonArray).orEmpty()) {
                val e = item as? JsonObject ?: continue
                val ordinal = (e["ordinal"] as? JsonPrimitive)?.doubleOrNull ?: continue
                if (ordinal < 0 || ordinal != Math.floor(ordinal)) continue
                val preview = e["preview"] as? JsonObject ?: continue
                val path = ((preview["optimized"] as? JsonObject)?.text("src") ?: preview.text("src")) ?: continue
                val url = if (path.startsWith("http")) path else site.trimEnd('/') + "/" + path.trimStart('/')
                put(ordinal.toInt(), url)
            }
        }

        private val SHIKIMORI_HREF = Regex("""/animes/[a-z]?(\d+)""")

        /** AnimeLib search results: the `slug_url` of the anime whose Shikimori page is [malId] («…/animes/52991»). */
        internal fun findAnimelibAnime(results: JsonObject, malId: Long): String? = (results["data"] as? JsonArray)
            .orEmpty()
            .mapNotNull { it as? JsonObject }
            .firstOrNull { a -> a.text("shikimori_href")?.let { SHIKIMORI_HREF.find(it)?.groupValues?.get(1)?.toLongOrNull() } == malId }
            ?.text("slug_url")

        /**
         * AnimeLib episodes: number → the Russian title (the episodes without one are left out). An anime split into
         * seasons there keeps the first season's title for a number that repeats.
         */
        internal fun parseAnimelibTitles(episodes: JsonObject): Map<Int, String> {
            val out = LinkedHashMap<Int, String>()
            for (item in (episodes["data"] as? JsonArray).orEmpty()) {
                val e = item as? JsonObject ?: continue
                val number = e.text("number")?.replace(',', '.')?.toDoubleOrNull() ?: continue
                if (number < 0 || number != Math.floor(number)) continue
                val title = e.text("name")?.let(::cleanRussianTitle)?.takeIf(::isEpisodeTitle) ?: continue
                out.putIfAbsent(number.toInt(), title)
            }
            return out
        }

        /**
         * The sites' titles as one list: the one with more titles gives them (the earlier one of equals), the others
         * fill its gaps — the bigger first. The list mostly reads in one translation.
         */
        internal fun mergeTitles(vararg sites: Map<Int, String>): Map<Int, String> =
            sites.reversed().sortedBy { it.size }.fold(emptyMap()) { acc, m -> acc + m }

        /** TMDB search results: the ids of the animated shows, in the order found. */
        internal fun parseTmdbSearch(found: JsonObject): List<Long> = (found["results"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
            .filter { r -> (r["genre_ids"] as? JsonArray)?.any { (it as? JsonPrimitive)?.intOrNull == TMDB_ANIMATION } == true }
            .mapNotNull { (it["id"] as? JsonPrimitive)?.longOrNull }

        private const val TMDB_ANIMATION = 16
        private const val TMDB_STILL = "https://image.tmdb.org/t/p/w300"

        /** How far the day an episode came out on TMDB may be from the day on Shikimori (time zones, late dubs). */
        private const val TMDB_DAYS = 3L

        /**
         * The episodes of a TMDB [show] (with its seasons appended) that are a title which came out on [aired]: its
         * first episode is the one that came out that day (the regular seasons in order, then the specials), the next
         * [count] (0 — unknown: to the end) follow it. Null — no episode came out that day: not this show.
         */
        internal fun matchTmdbEpisodes(show: JsonObject, aired: java.time.LocalDate, count: Int): TmdbEpisodes? {
            val seasons = show.entries
                .filter { it.key.startsWith("season/") }
                .mapNotNull { (k, v) -> k.removePrefix("season/").toIntOrNull()?.let { it to (v as? JsonObject) } }
                .sortedBy { it.first }
            fun episodes(of: List<Pair<Int, JsonObject?>>) = of.flatMap { (_, season) ->
                (season?.get("episodes") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                    .sortedBy { (it["episode_number"] as? JsonPrimitive)?.intOrNull ?: 0 }
            }
            for (list in listOf(episodes(seasons.filter { it.first > 0 }), episodes(seasons.filter { it.first == 0 }))) {
                val start = list.indexOfFirst { e ->
                    val day = e.text("air_date")?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() } ?: return@indexOfFirst false
                    kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(aired, day)) <= TMDB_DAYS
                }
                if (start < 0) continue
                val slice = list.drop(start).let { if (count > 0) it.take(count) else it }
                val titles = LinkedHashMap<Int, String>()
                val stills = LinkedHashMap<Int, String>()
                slice.forEachIndexed { i, e ->
                    e.text("name")?.let(::cleanRussianTitle)?.takeIf(::isEpisodeTitle)?.let { titles[i + 1] = it }
                    e.text("still_path")?.takeIf { it.startsWith("/") }?.let { stills[i + 1] = TMDB_STILL + it }
                }
                return TmdbEpisodes(titles, stills)
            }
            return null
        }

        private val QUOTED = Regex("""^[«"„“”](.*)[»"“”]$""")

        /**
         * «Конец приключений» → Конец приключений; ПРИВЕДЕНИЕ В ИСПОЛНЕНИЕ → Приведение в исполнение: AniLibria puts some
         * titles in quotes and some in capitals, the list reads better without either.
         */
        internal fun cleanRussianTitle(raw: String): String {
            var s = html(raw).replace(Regex("\\s+"), " ").trim()
            QUOTED.matchEntire(s)?.let { m -> m.groupValues[1].trim().takeIf { it.isNotEmpty() }?.let { s = it } }
            val letters = s.filter { it.isLetter() }
            if (letters.length >= 4 && letters.none { it.isLowerCase() }) {
                s = s.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
            }
            return s
        }

        private fun html(text: String): String = text
            .replace(Regex("<br\\s*/?>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&quot;", "\"").replace("&#039;", "'").replace("&mdash;", "—").replace("&ndash;", "–").replace("&hellip;", "…")
            .replace("&nbsp;", " ").replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
            .lines().joinToString("\n") { it.trim() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()

        /** The page of a title on myanimelist.net: its score, description, genres and studios; null — not a title page. */
        internal fun parseMalPage(page: String, url: String): ExternalInfo? {
            val score = Regex("""itemprop="ratingValue"[^>]*>\s*(?:<span[^>]*>)?\s*([0-9]+\.[0-9]+)""").find(page)?.groupValues?.get(1)?.toDoubleOrNull()
            val description = Regex("""<p[^>]*itemprop="description"[^>]*>([\s\S]*?)</p>""").find(page)?.groupValues?.get(1)?.let(::html)
            if (score == null && description == null) return null
            val genres = Regex("""<span itemprop="genre"[^>]*>([^<]+)</span>""").findAll(page).map { it.groupValues[1].trim() }.distinct().toList()
            // The desktop page lists the studios under «Studios:», the mobile one in <span class="studios">.
            val studios = (
                Regex("""Studios:</span>\s*([\s\S]*?)</div>""").find(page)?.groupValues?.get(1)
                    ?.let { block -> Regex("""title="([^"]+)"""").findAll(block).map { it.groupValues[1] }.toList() }
                    ?: Regex("""<span class="studios">([\s\S]*?)</li>""").find(page)?.groupValues?.get(1)
                        ?.let { block -> Regex("""producer/\d+/[^"]*"><span>([^<]+)</span>""").findAll(block).map { it.groupValues[1] }.toList() }
                ).orEmpty()
            val english = Regex("""<p class="title-english[^"]*">([^<]+)</p>""").find(page)?.groupValues?.get(1)?.let(::html)
            val title = english ?: Regex("""<h1 class="title-name[^"]*"><strong>([^<]+)</strong>""").find(page)?.groupValues?.get(1)?.let(::html)
            val episodes = (Regex("""Episodes:</span>\s*([0-9]+)""").find(page) ?: Regex("""\(([0-9]+)eps\)""").find(page))
                ?.groupValues?.get(1)?.toIntOrNull()
            return ExternalInfo(
                source = InfoSource.MAL,
                title = title,
                description = cleanSynopsis(description),
                genres = genres,
                studios = studios,
                episodes = episodes,
                score = score?.takeIf { it > 0 },
                url = url,
            )
        }

        internal fun parseJikan(d: JsonObject): ExternalInfo = ExternalInfo(
            source = InfoSource.MAL,
            title = d.text("title_english") ?: d.text("title"),
            description = cleanSynopsis(d.text("synopsis")),
            genres = (names(d["genres"]) + names(d["themes"]) + names(d["demographics"])).distinct(),
            studios = names(d["studios"]),
            episodes = (d["episodes"] as? JsonPrimitive)?.intOrNull,
            score = (d["score"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 },
            url = d.text("url"),
        )

        internal fun parseAniList(m: JsonObject): ExternalInfo {
            val title = m["title"] as? JsonObject
            val studios = (m["studios"] as? JsonObject)?.get("nodes")
            return ExternalInfo(
                source = InfoSource.ANILIST,
                title = title?.text("english") ?: title?.text("romaji"),
                description = cleanAniList(m.text("description")),
                genres = (m["genres"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }.orEmpty(),
                studios = names(studios),
                episodes = (m["episodes"] as? JsonPrimitive)?.intOrNull,
                score = anilistScore(m),
                url = m.text("siteUrl"),
            )
        }

        /** AniList scores are 0–100. */
        internal fun anilistScore(m: JsonObject): Double? {
            val v = (m["averageScore"] as? JsonPrimitive)?.intOrNull ?: (m["meanScore"] as? JsonPrimitive)?.intOrNull ?: return null
            return (v / 10.0).takeIf { it > 0 }
        }

        internal fun cleanSynopsis(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            var s = raw.replace("\r", "")
            s = WRITTEN_BY.replace(s, "")
            s = SOURCE_NOTE.replace(s, "")
            s = BLANK_LINES.replace(s, "\n\n").trim()
            return s.ifEmpty { null }
        }

        internal fun cleanAniList(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            var s = raw.replace("\r", "")
            s = BR.replace(s, "\n")
            s = TAG_RE.replace(s, "")
            s = s.replace("&quot;", "\"").replace("&#039;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
            return cleanSynopsis(s)
        }

        internal fun encodeScores(c: Map<Long, CachedScores>): String = buildJsonObject {
            put("v", 1)
            putJsonObject("items") {
                for ((id, e) in c) {
                    putJsonObject(id.toString()) {
                        e.shikimori?.let { put("s", it) }
                        if (e.shikimoriAt > 0) put("sa", e.shikimoriAt)
                        e.mal?.let { put("m", it) }
                        if (e.malAt > 0) put("ma", e.malAt)
                        e.anilist?.let { put("a", it) }
                        if (e.anilistAt > 0) put("aa", e.anilistAt)
                    }
                }
            }
        }.toString()

        internal fun decodeScores(text: String): HashMap<Long, CachedScores> {
            val out = HashMap<Long, CachedScores>()
            if (text.isBlank()) return out
            val items = parseObject(text)?.get("items") as? JsonObject ?: return out
            for ((key, value) in items) {
                val id = key.toLongOrNull() ?: continue
                val o = value as? JsonObject ?: continue
                out[id] = CachedScores(
                    shikimori = o.num("s"),
                    shikimoriAt = o.time("sa"),
                    mal = o.num("m"),
                    malAt = o.time("ma"),
                    anilist = o.num("a"),
                    anilistAt = o.time("aa"),
                )
            }
            return out
        }

        private fun JsonObject.num(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 }
        private fun JsonObject.time(key: String): Long = (this[key] as? JsonPrimitive)?.longOrNull ?: 0L
    }
}
