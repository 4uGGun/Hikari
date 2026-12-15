package app.hikari.catalog

import app.hikari.util.Diag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Client of the public Shikimori GraphQL API (anime information in Russian: names, posters, scores,
 * ongoings). Works through any of the mirrors and falls back to the next one when a mirror is down.
 */
class Shikimori(
    baseClient: OkHttpClient,
    /** Where the verdicts of «Одиночный фильм» are kept between launches; null — not kept. */
    private val verdictFile: java.io.File? = null,
    private val preferredMirror: () -> String,
) {
    private val client = baseClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    @Volatile private var lastGood: String? = null
    @Volatile private var lastPreferred: String? = null

    /** The mirror that answered last (used for links to the site). */
    val activeMirror: String get() = lastGood ?: preferredMirror()

    /**
     * A page of the catalogue under [filter]. [ids] — only these titles («Моя библиотека»: Shikimori filters by them
     * along with the rest); empty — nothing to show, no request.
     */
    suspend fun list(
        filter: CatalogFilter,
        page: Int,
        censored: Boolean = true,
        limit: Int = PAGE_SIZE,
        ids: Set<Long>? = null,
    ): CatalogPage {
        if (ids != null && ids.isEmpty()) return CatalogPage(emptyList(), hasNext = false)
        // «Одиночный фильм» is told by the titles linked to the film: they come in the same request.
        val fields = if (filter.standaloneMovie) "$LIST_FIELDS $RELATED_FIELDS" else LIST_FIELDS
        val items = animes(listArgs(filter, page, limit, censored, ids = ids), fields)
        return CatalogPage(items, hasNext = items.size >= limit)
    }

    suspend fun search(query: String, page: Int = 1, censored: Boolean = true, limit: Int = PAGE_SIZE): CatalogPage {
        val args = listOf("search: ${quote(query.trim())}", "page: $page", "limit: $limit", "censored: $censored")
        val items = animes(args, LIST_FIELDS)
        return CatalogPage(items, hasNext = items.size >= limit)
    }

    suspend fun details(id: Long): CatalogAnime? =
        animes(listOf("ids: ${quote(id.toString())}", "limit: 1", "censored: false"), DETAIL_FIELDS).firstOrNull()

    /**
     * Dubbing teams credited for this title by Shikimori.rip, in catalogue order. Unlike
     * `fansubbers`, these are voices, not subtitles. They say nothing about the particular
     * source, episode or video resolution. Keep this optional lookup off the main details path.
     */
    suspend fun voiceovers(id: Long): List<String> = withContext(Dispatchers.IO) {
        if (id <= 0L) return@withContext emptyList()
        val anime = get(DEFAULT_MIRROR, "/api/animes/$id")
        if (anime["id"]?.str()?.toLongOrNull() != id) throw IOException("Неожиданный ответ Shikimori.rip")
        (anime["fandubbers"] as? JsonArray).orEmpty().mapNotNull { item ->
            (item as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
        }.distinctBy { it.lowercase() }
    }

    /** Scores of up to 50 titles in one request (sorting the library by score). */
    suspend fun scores(ids: List<Long>): Map<Long, Double> {
        if (ids.isEmpty()) return emptyMap()
        val args = listOf("ids: ${quote(ids.joinToString(","))}", "limit: ${ids.size}", "censored: false")
        return animes(args, "id name russian score").associate { it.id to it.score }
    }

    /** The catalogue kinds of a small batch of titles, used for labels on preloaded Shorts. */
    suspend fun kinds(ids: List<Long>): Map<Long, String> {
        val distinct = ids.distinct().take(50)
        if (distinct.isEmpty()) return emptyMap()
        val wanted = distinct.toSet()
        val queryText = "{ animes(ids: " + quote(distinct.joinToString(",")) + ", limit: " + distinct.size + ", censored: false) { id kind } }"
        val (root, _) = query(queryText)
        return (root["data"]?.objOrNull()?.get("animes") as? JsonArray).orEmpty().mapNotNull { item ->
            val anime = item.objOrNull() ?: return@mapNotNull null
            val id = anime["id"]?.str()?.toLongOrNull() ?: return@mapNotNull null
            if (id !in wanted) return@mapNotNull null
            val kind = anime["kind"]?.str()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            id to kind
        }.toMap()
    }

    /**
     * The franchise of [id] in watching order: seasons, films, OVA and side stories (no music videos, no titles
     * that only share characters). The title itself is in the list too. Empty when it has none.
     */
    suspend fun franchise(id: Long): List<RelatedAnime> {
        val graph = try {
            val (root, _) = mirrored { host -> get(host, "/api/animes/$id/franchise") }
            Franchise.parse(root, id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Without the franchise graph: the titles Shikimori links to this one directly.
            Diag.w(TAG, "Франшиза $id: ${e.message}")
            null
        }
        val relations = graph ?: direct(id)
        if (relations.size <= 1) return emptyList()
        val fields = "id name russian kind status episodes episodesAired score airedOn { year date } poster { mainUrl main2xUrl }"
        val first = relations.keys.take(50)
        val (root, host) = query("{ animes(ids: ${quote(first.joinToString(","))}, limit: ${first.size}, censored: false) { $fields } }")
        val list = (root["data"]?.objOrNull()?.get("animes") as? JsonArray).orEmpty()
        val more = relations.keys.drop(50)
        val extra = if (more.isEmpty()) emptyList() else {
            val (r2, h2) = query("{ animes(ids: ${quote(more.joinToString(","))}, limit: ${more.size}, censored: false) { $fields } }")
            (r2["data"]?.objOrNull()?.get("animes") as? JsonArray).orEmpty().map { it to h2 }
        }
        val items = (list.map { it to host } + extra).mapNotNull { (element, h) ->
            val o = element as? JsonObject ?: return@mapNotNull null
            val anime = parseAnime(o, h) ?: return@mapNotNull null
            if (anime.kind in Franchise.SKIPPED_KINDS) return@mapNotNull null
            RelatedAnime(
                anime = anime,
                relation = relations[anime.id],
                aired = o["airedOn"]?.objOrNull()?.let { a -> a["date"]?.str() ?: a["year"]?.str()?.let { "$it-12-31" } },
                current = anime.id == id,
            )
        }
        return if (items.size <= 1) emptyList() else Franchise.order(items)
    }

    /**
     * Titles like [id], as the users of Shikimori recommend them (`/api/animes/:id/similar`), the closest first: up
     * to [limit] of them, no music videos and promos, [censored] — without hentai.
     */
    suspend fun similar(id: Long, censored: Boolean = true, limit: Int = SIMILAR_MAX): List<CatalogAnime> {
        val (list, _) = mirrored { host -> fetch(host, "/api/animes/$id/similar") }
        val ids = (list as? JsonArray).orEmpty()
            .mapNotNull { it.objOrNull()?.get("id")?.str()?.toLongOrNull() }
            .filter { it != id }
            .distinct()
            .take(limit)
        if (ids.isEmpty()) return emptyList()
        // The same fields as everywhere: the posters and the names of the catalog, not of the REST answer.
        val fields = "id name russian kind status episodes episodesAired score airedOn { year } poster { mainUrl main2xUrl }"
        val (root, host) = query("{ animes(ids: ${quote(ids.joinToString(","))}, limit: ${ids.size}, censored: $censored) { $fields } }")
        val found = (root["data"]?.objOrNull()?.get("animes") as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.let { o -> parseAnime(o, host) } }
            .filter { it.kind !in Franchise.SKIPPED_KINDS }
            .associateBy { it.id }
        return ids.mapNotNull { found[it] }
    }

    /** The titles linked to [id] directly, by GraphQL: id → its relation to [id] (null for [id] itself). */
    private suspend fun direct(id: Long): Map<Long, String?> {
        val (root, _) = query("{ animes(ids: ${quote(id.toString())}, limit: 1, censored: false) { id related { relationKind anime { id } } } }")
        val anime = (root["data"]?.objOrNull()?.get("animes") as? JsonArray)?.firstOrNull()?.objOrNull() ?: return emptyMap()
        val related = (anime["related"] as? JsonArray).orEmpty().mapNotNull { r ->
            val o = r.objOrNull() ?: return@mapNotNull null
            val kind = o["relationKind"]?.str() ?: return@mapNotNull null
            val other = o["anime"]?.objOrNull()?.get("id")?.str()?.toLongOrNull() ?: return@mapNotNull null
            if (kind !in Franchise.RELATIONS) null else other to kind
        }
        return linkedMapOf<Long, String?>(id to null).apply { related.forEach { (other, kind) -> putIfAbsent(other, kind) } }
    }

    fun pageUrl(id: Long): String = "https://$activeMirror/animes/$id"

    /** Franchises already looked at for «Одиночный фильм»: name → its links and its series. */
    private val franchiseSeries = java.util.concurrent.ConcurrentHashMap<String, FranchiseSeries>()

    /** Verdicts of «Одиночный фильм» kept on the phone: film id → (alone, when found out). */
    private val standaloneVerdicts: MutableMap<Long, Pair<Boolean, Long>> by lazy { loadVerdicts() }

    /**
     * «Одиночный фильм»: which of [films] (loaded with their links, see [list]) have no series anywhere in their
     * franchise — not only among the titles linked to them directly: the last film of «Гинтамы» links only to a
     * special, which links to the series. The franchise is walked by every link but shared characters, so a film
     * of the same world (a planetarium show of «Атаки титанов») is not one of its own either.
     *
     * Fast: the films with a series among their direct links or without a franchise need no request; the answers
     * are kept on the phone for [VERDICT_DAYS] days; the franchises left are asked [FRANCHISE_PARALLEL] at a time,
     * each once. A film whose franchise could not be loaded is left out.
     */
    suspend fun standaloneMovies(films: List<CatalogAnime>): Set<Long> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val result = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
        val toCheck = ArrayList<CatalogAnime>()
        for (film in films) {
            if (film.standaloneMovie != true) continue
            if (film.franchise == null) {
                // No franchise: its direct links are all there is.
                result += film.id
                continue
            }
            val known = synchronized(standaloneVerdicts) { standaloneVerdicts[film.id] }
            if (known != null && now - known.second < VERDICT_DAYS * DAY_MS) {
                if (known.first) result += film.id
            } else {
                toCheck += film
            }
        }
        if (toCheck.isEmpty()) return@withContext result
        val permits = kotlinx.coroutines.sync.Semaphore(FRANCHISE_PARALLEL)
        val verdicts = java.util.concurrent.ConcurrentHashMap<Long, Boolean>()
        toCheck.groupBy { it.franchise!! }.map { (name, members) ->
            async {
                val series = try {
                    franchiseSeries[name] ?: permits.withPermit { loadFranchiseSeries(members.first().id) }.also { franchiseSeries[name] = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Diag.w(TAG, "Франшиза $name: ${e.message}")
                    return@async
                }
                for (film in members) {
                    val alone = series.component(film.id).none { it in series.series }
                    verdicts[film.id] = alone
                    if (alone) result += film.id
                }
            }
        }.awaitAll()
        if (verdicts.isNotEmpty()) {
            synchronized(standaloneVerdicts) { verdicts.forEach { (id, alone) -> standaloneVerdicts[id] = alone to now } }
            saveVerdicts()
        }
        result
    }

    private suspend fun loadFranchiseSeries(id: Long): FranchiseSeries {
        val (root, _) = mirrored { host -> get(host, "/api/animes/$id/franchise") }
        val edges = HashMap<Long, MutableSet<Long>>()
        (root["links"] as? JsonArray).orEmpty().forEach { element ->
            val o = element.objOrNull() ?: return@forEach
            if (o["relation"]?.str() == "character") return@forEach
            val from = o["source_id"]?.str()?.toLongOrNull() ?: return@forEach
            val to = o["target_id"]?.str()?.toLongOrNull() ?: return@forEach
            edges.getOrPut(from) { HashSet() } += to
            edges.getOrPut(to) { HashSet() } += from
        }
        // The graph says what each title is («TV Сериал»): a TV one is a series. Only ONA (a series or a short
        // film — the graph has no episodes) and kinds it names unlike we know are asked by GraphQL.
        val series = HashSet<Long>()
        val ask = ArrayList<Long>()
        (root["nodes"] as? JsonArray).orEmpty().forEach { n ->
            val o = n.objOrNull() ?: return@forEach
            val nodeId = o["id"]?.str()?.toLongOrNull() ?: return@forEach
            when (Franchise.nodeKind(o["kind"]?.str())) {
                "tv" -> series += nodeId
                "ona", null -> ask += nodeId
                else -> Unit
            }
        }
        for (chunk in ask.chunked(100)) {
            val (r, _) = query("{ animes(ids: ${quote(chunk.joinToString(","))}, kind: ${quote("tv,ona")}, limit: 50, censored: false) { id kind episodes } }")
            (r["data"]?.objOrNull()?.get("animes") as? JsonArray).orEmpty().forEach { a ->
                val o = a.objOrNull() ?: return@forEach
                val kind = o["kind"]?.str()
                val episodes = (o["episodes"] as? JsonPrimitive)?.intOrNull ?: 0
                if (kind != "ona" || episodes != 1) o["id"]?.str()?.toLongOrNull()?.let(series::add)
            }
        }
        return FranchiseSeries(edges, series)
    }

    private fun loadVerdicts(): MutableMap<Long, Pair<Boolean, Long>> {
        val file = verdictFile ?: return HashMap()
        return runCatching {
            val root = json.parseToJsonElement(file.readText()).jsonObject
            root.entries.mapNotNull { (k, v) ->
                val a = v as? JsonArray ?: return@mapNotNull null
                val id = k.toLongOrNull() ?: return@mapNotNull null
                val alone = (a.getOrNull(0) as? JsonPrimitive)?.contentOrNull == "true"
                val at = (a.getOrNull(1) as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                id to (alone to at)
            }.toMap(HashMap())
        }.getOrElse { HashMap() }
    }

    private fun saveVerdicts() {
        val file = verdictFile ?: return
        val now = System.currentTimeMillis()
        val text = synchronized(standaloneVerdicts) {
            standaloneVerdicts.entries.removeAll { now - it.value.second > VERDICT_DAYS * DAY_MS }
            JsonObject(standaloneVerdicts.mapKeys { it.key.toString() }.mapValues { (_, v) ->
                JsonArray(listOf(JsonPrimitive(v.first), JsonPrimitive(v.second)))
            }).toString()
        }
        runCatching {
            val tmp = java.io.File(file.path + ".tmp")
            tmp.writeText(text)
            tmp.renameTo(file)
        }.onFailure { Diag.w(TAG, "Не удалось сохранить одиночные фильмы: ${it.message}") }
    }

    private suspend fun animes(args: List<String>, fields: String): List<CatalogAnime> {
        val (root, host) = query("{ animes(${args.joinToString(", ")}) { $fields } }")
        val list = root["data"]?.objOrNull()?.get("animes") as? JsonArray ?: return emptyList()
        return list.mapNotNull { (it as? JsonObject)?.let { o -> parseAnime(o, host) } }
    }

    private suspend fun query(gql: String): Pair<JsonObject, String> {
        val body = JsonObject(mapOf("query" to JsonPrimitive(gql))).toString()
        return mirrored { host -> post(host, body) }
    }

    /** Runs [call] on the mirrors in turn — the one that answered last first — until one answers. */
    private suspend fun <T> mirrored(call: suspend (String) -> T): Pair<T, String> = withContext(Dispatchers.IO) {
        val preferred = preferredMirror().trim().ifEmpty { DEFAULT_MIRROR }
        if (preferred != lastPreferred) {
            lastPreferred = preferred
            lastGood = null
        }
        val hosts = ArrayDeque((listOfNotNull(lastGood, preferred) + MIRRORS).distinct())
        val tried = HashSet<String>()
        var failure: Throwable? = null
        while (hosts.isNotEmpty()) {
            val host = hosts.removeFirst()
            if (!tried.add(host)) continue
            try {
                val result = call(host)
                lastGood = host
                return@withContext result to host
            } catch (e: CancellationException) {
                throw e
            } catch (e: GraphQlException) {
                throw e
            } catch (e: MovedException) {
                // The mirror moved (shikimori.one → shikimori.io): POST the same query to the new address.
                hosts.addFirst(e.host)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.w(TAG, "$host: ${e.message}")
                failure = e
            }
        }
        throw IOException("Shikimori недоступен: ${failure?.message ?: "нет ответа"}", failure)
    }

    private suspend fun post(host: String, body: String): JsonObject {
        repeat(2) { attempt ->
            val request = Request.Builder()
                .url("https://$host/api/graphql")
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .post(body.toRequestBody(JSON))
                .build()
            client.newCall(request).execute().use { r ->
                if (r.code == 429 && attempt == 0) {
                    delay(1_200)
                    return@repeat
                }
                if (r.code in 300..399) {
                    val moved = r.header("Location")?.let { r.request.url.resolve(it) }?.host
                    if (moved != null && moved != host) throw MovedException(moved)
                }
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                val text = r.body.string()
                val root = runCatching { json.parseToJsonElement(text).jsonObject }
                    .getOrElse { throw IOException("Неожиданный ответ (${text.take(60)})") }
                val errors = root["errors"] as? JsonArray
                if (errors != null && errors.isNotEmpty() && root["data"].let { it == null || it is JsonNull }) {
                    val message = errors.firstOrNull()?.objOrNull()?.get("message")?.str()
                    throw GraphQlException(message ?: "ошибка запроса")
                }
                return root
            }
        }
        throw IOException("Слишком много запросов, попробуйте позже")
    }

    /** A GET of the REST API: a JSON object. */
    private suspend fun get(host: String, path: String): JsonObject =
        fetch(host, path) as? JsonObject ?: throw IOException("Неожиданный ответ")

    /** A GET of the REST API: its JSON (an object or a list). */
    private suspend fun fetch(host: String, path: String): JsonElement {
        repeat(2) { attempt ->
            val request = Request.Builder()
                .url("https://$host$path")
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()
            client.newCall(request).execute().use { r ->
                if (r.code == 429 && attempt == 0) {
                    delay(1_200)
                    return@repeat
                }
                if (r.code in 300..399) {
                    val moved = r.header("Location")?.let { r.request.url.resolve(it) }?.host
                    if (moved != null && moved != host) throw MovedException(moved)
                }
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                val text = r.body.string()
                return runCatching { json.parseToJsonElement(text) }
                    .getOrElse { throw IOException("Неожиданный ответ (${text.take(60)})") }
            }
        }
        throw IOException("Слишком много запросов, попробуйте позже")
    }

    /** A franchise for «Одиночный фильм»: its links (shared characters left out) and its series. */
    internal class FranchiseSeries(private val edges: Map<Long, Set<Long>>, val series: Set<Long>) {
        /** The titles reachable from [id] by the links. */
        fun component(id: Long): Set<Long> {
            val seen = linkedSetOf(id)
            val queue = ArrayDeque(listOf(id))
            while (queue.isNotEmpty()) {
                for (other in edges[queue.removeFirst()].orEmpty()) if (seen.add(other)) queue += other
            }
            return seen
        }
    }

    private class GraphQlException(message: String) : IOException("Shikimori: $message")

    private class MovedException(val host: String) : IOException("moved to $host")

    companion object {
        private const val TAG = "Shikimori"
        const val DEFAULT_MIRROR = "shikimori.rip"
        val MIRRORS = listOf("shikimori.rip", "shikimori.io", "shikimori.one")
        const val PAGE_SIZE = 30

        /** How long a verdict of «Одиночный фильм» is trusted: a series may be announced for a film. */
        private const val VERDICT_DAYS = 14L
        private const val DAY_MS = 24 * 60 * 60 * 1000L

        /** Franchises asked at once: Shikimori allows about five requests a second. */
        private const val FRANCHISE_PARALLEL = 4

        /** «Похожие» of the anime page: a row, not the whole list Shikimori has (up to ~80). */
        const val SIMILAR_MAX = 30
        private const val USER_AGENT = "Hikari"
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        /** Virtual source id of catalogue entries in the local database (not a real source). */
        const val SOURCE_ID = 0x53484B4D4F524931L

        private const val LIST_FIELDS = "id name russian licenseNameRu english japanese synonyms kind score status " +
            "episodes episodesAired airedOn { year date } season nextEpisodeAt duration poster { mainUrl main2xUrl }"
        private const val DETAIL_FIELDS = "$LIST_FIELDS genres { russian kind } studios { name } description"

        /** The titles linked to one directly (a manga there has no anime: null). */
        private const val RELATED_FIELDS = "franchise related { relationKind anime { id kind episodes } }"

        fun animeUrl(id: Long) = "/animes/$id"

        fun idFromUrl(url: String): Long? = url.removePrefix("/animes/").takeWhile { it.isDigit() }.toLongOrNull()

        internal fun listArgs(
            filter: CatalogFilter,
            page: Int,
            limit: Int,
            censored: Boolean,
            now: java.util.Calendar = java.util.Calendar.getInstance(),
            ids: Set<Long>? = null,
        ): List<String> {
            val args = mutableListOf("page: $page", "limit: $limit", "censored: $censored")
            if (!ids.isNullOrEmpty()) args += "ids: ${quote(ids.sorted().joinToString(","))}"
            val order = filter.order.value ?: if (filter.listing == CatalogListing.TOP) "ranked" else "popularity"
            args += "order: $order"
            if (filter.statuses.isNotEmpty()) {
                args += "status: ${quote(CatalogOptions.STATUSES.map { it.value }.filter { it in filter.statuses }.joinToString(","))}"
            } else {
                when (filter.listing) {
                    CatalogListing.ONGOING -> args += "status: ${quote("ongoing")}"
                    CatalogListing.ANNOUNCED -> args += "status: ${quote("anons")}"
                    CatalogListing.TOP -> args += "status: ${quote("!anons")}"
                    CatalogListing.POPULAR -> Unit
                }
            }
            filter.requestKinds.takeIf { it.isNotEmpty() }?.let { kinds ->
                val known = (CatalogOptions.KINDS + CatalogOptions.TV_LENGTHS).map { it.value }
                args += "kind: ${quote(kinds.sortedBy { known.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } }.joinToString(","))}"
            }
            // Comma-separated genres must all be there; «!id» excludes one.
            val genres = (filter.genres + listOfNotNull(filter.demographic)).sorted().map { it.toString() } +
                filter.excludedGenres.sorted().map { "!$it" }
            if (genres.isNotEmpty()) args += "genre: ${quote(genres.joinToString(","))}"
            filter.seasonValue(now)?.let { args += "season: ${quote(it)}" }
            filter.minScore?.let { args += "score: $it" }
            filter.durationGroups?.let { args += "duration: ${quote(it)}" }
            if (filter.ratings.isNotEmpty()) {
                args += "rating: ${quote(CatalogOptions.RATINGS.map { it.value }.filter { it in filter.ratings }.joinToString(","))}"
            }
            if (filter.origins.isNotEmpty()) {
                args += "origin: ${quote(CatalogOptions.ORIGINS.map { it.value }.filter { it in filter.origins }.joinToString(","))}"
            }
            filter.studio?.let { args += "studio: ${quote(it.id.toString())}" }
            return args
        }

        /** A GraphQL string literal (same escaping rules as JSON). */
        internal fun quote(s: String): String = JsonPrimitive(s).toString()

        internal fun parseAnime(o: JsonObject, host: String): CatalogAnime? {
            val id = o["id"]?.str()?.toLongOrNull() ?: (o["id"] as? JsonPrimitive)?.longOrNull ?: return null
            val name = o["name"]?.str().orEmpty()
            val russian = o["russian"]?.str()?.takeIf { it.isNotBlank() }
            if (name.isBlank() && russian == null) return null
            val poster = o["poster"]?.objOrNull()
            return CatalogAnime(
                id = id,
                name = name.ifBlank { russian.orEmpty() },
                russian = russian,
                licenseNameRu = o["licenseNameRu"]?.str()?.takeIf { it.isNotBlank() },
                english = o["english"]?.str()?.takeIf { it.isNotBlank() },
                japanese = o["japanese"]?.str()?.takeIf { it.isNotBlank() },
                synonyms = (o["synonyms"] as? JsonArray)?.mapNotNull { it.str()?.takeIf(String::isNotBlank) }.orEmpty(),
                kind = o["kind"]?.str(),
                score = (o["score"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                status = o["status"]?.str(),
                episodes = (o["episodes"] as? JsonPrimitive)?.intOrNull ?: 0,
                episodesAired = (o["episodesAired"] as? JsonPrimitive)?.intOrNull ?: 0,
                year = (o["airedOn"]?.objOrNull()?.get("year") as? JsonPrimitive)?.intOrNull,
                airedOn = o["airedOn"]?.objOrNull()?.get("date")?.str()?.takeIf { it.length == 10 },
                season = o["season"]?.str(),
                nextEpisodeAt = o["nextEpisodeAt"]?.str(),
                poster = absolute(poster?.get("mainUrl")?.str(), host),
                posterLarge = absolute(poster?.get("main2xUrl")?.str(), host),
                genres = (o["genres"] as? JsonArray)?.mapNotNull { it.objOrNull()?.get("russian")?.str()?.takeIf(String::isNotBlank) }.orEmpty(),
                studios = (o["studios"] as? JsonArray)?.mapNotNull { it.objOrNull()?.get("name")?.str()?.takeIf(String::isNotBlank) }.orEmpty(),
                description = cleanDescription(o["description"]?.str()),
                duration = (o["duration"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 },
                franchise = o["franchise"]?.str()?.takeIf { it.isNotBlank() },
                related = (o["related"] as? JsonArray)?.mapNotNull { r ->
                    val rel = r.objOrNull() ?: return@mapNotNull null
                    val other = rel["anime"]?.objOrNull() ?: return@mapNotNull null
                    CatalogRelation(
                        relation = rel["relationKind"]?.str() ?: return@mapNotNull null,
                        kind = other["kind"]?.str(),
                        episodes = (other["episodes"] as? JsonPrimitive)?.intOrNull ?: 0,
                    )
                },
            )
        }

        private fun absolute(path: String?, host: String): String? = when {
            path.isNullOrBlank() || "/missing" in path -> null
            path.startsWith("http://") || path.startsWith("https://") -> path
            path.startsWith("//") -> "https:$path"
            else -> "https://$host/${path.trimStart('/')}"
        }

        private val WIKI_LINK = Regex("""\[\[([^\]\n]*)\]\]""")
        private val BB_TAG = Regex("""\[/?[a-z_]+(?:=[^\]\n]*)?\]""")
        private val BLANK_LINES = Regex("""\n{3,}""")

        /** Drops Shikimori BBCode ([character=1]Name[/character] → Name). */
        internal fun cleanDescription(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            var s = raw.replace("\r", "")
            s = WIKI_LINK.replace(s) { it.groupValues[1] }
            s = BB_TAG.replace(s, "")
            s = BLANK_LINES.replace(s, "\n\n").trim()
            return s.ifEmpty { null }
        }

        internal fun JsonElement.objOrNull(): JsonObject? = this as? JsonObject
        internal fun JsonElement.str(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    }
}
