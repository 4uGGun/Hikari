package app.hikari.catalog

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * The user's shikimori.rip account: OAuth login through the browser (hikari://oauth) and marking watched
 * episodes in the user's list. Only shikimori.rip is logged into (a Shikimori account can be linked to it
 * there); the catalog reads shikimori.one/.io without an account. Tokens are kept apart from the settings,
 * so they never get into a backup file.
 */
class ShikimoriAccount(
    context: Context,
    baseClient: OkHttpClient,
    private val clientId: String,
    private val clientSecret: String,
) {
    data class User(val id: Long, val nickname: String, val avatar: String?)

    /** A list entry on Shikimori. */
    data class Rate(val id: Long, val status: String, val episodes: Int, val score: Int = 0)

    /** An own list of the user on the site («Создать новый список»). */
    data class CustomList(val id: Long, val name: String)

    /** What the list entry should become. */
    data class Plan(val status: String, val episodes: Int)

    private class Tokens(val access: String, val refresh: String, val expiresAt: Long)

    /** The server answered with an error; another mirror would answer the same. */
    private class HttpException(val code: Int, body: String) : IOException("HTTP $code ${body.take(120)}")

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val client = baseClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
    private val tokenLock = Mutex()
    private val syncLock = Mutex()

    private val _user = MutableStateFlow(storedUser())
    val user: StateFlow<User?> = _user.asStateFlow()

    /** The build has the keys of the shikimori.rip application (without them there is nothing to log in with). */
    val available: Boolean get() = clientId.isNotBlank() && clientSecret.isNotBlank()

    val loggedIn: Boolean get() = _user.value != null && prefs.getString(K_REFRESH, null) != null

    /** The page that asks the user to let Hikari edit the list; it returns to hikari://oauth. */
    fun authorizeUrl(): String {
        val state = UUID.randomUUID().toString()
        prefs.edit().putString(K_STATE, state).apply()
        return "https://" + HOST + "/oauth/authorize?client_id=${enc(clientId)}&redirect_uri=${enc(REDIRECT_URI)}" +
            "&response_type=code&scope=${enc(SCOPE)}&state=${enc(state)}"
    }

    /** Exchanges the code from hikari://oauth for tokens and loads the profile. */
    suspend fun finishLogin(code: String, state: String?): User = tokenLock.withLock {
        if (!available) throw IOException("в этой сборке нет ключа приложения $TITLE")
        val expected = prefs.getString(K_STATE, null)
        if (state != null && expected != null && state != expected) throw IOException("ссылка входа устарела, войдите ещё раз")
        val tokens = requestToken(
            "grant_type" to "authorization_code",
            "client_id" to clientId,
            "client_secret" to clientSecret,
            "code" to code,
            "redirect_uri" to REDIRECT_URI,
        )
        val me = withHost { host -> parseUser(call(host, "/api/users/whoami", tokens.access)) }
            ?: throw IOException("$TITLE не отдал профиль")
        saveTokens(tokens)
        prefs.edit()
            .remove(K_STATE)
            .putLong(K_USER_ID, me.id)
            .putString(K_NICKNAME, me.nickname)
            .putString(K_AVATAR, me.avatar)
            .apply()
        _user.value = me
        me
    }

    fun logout() {
        prefs.edit().clear().apply()
        _user.value = null
    }

    /**
     * Marks [episode] of the anime [malId] as watched in the user's list. The count only grows; the last
     * episode of [totalEpisodes] (0 — unknown) moves the title to «Просмотрено». Returns null when nothing changed.
     */
    suspend fun markWatched(malId: Long, episode: Int, totalEpisodes: Int): Plan? = syncLock.withLock {
        val me = _user.value ?: return null
        val token = accessToken()
        try {
            withHost { host ->
                val answer = call(host, "/api/v2/user_rates?user_id=${me.id}&target_id=$malId&target_type=Anime", token)
                val rate = parseRates(answer).firstOrNull()
                val plan = planUpdate(rate, episode, totalEpisodes) ?: return@withHost null
                if (rate == null) {
                    val body = buildJsonObject {
                        putJsonObject("user_rate") {
                            put("user_id", me.id)
                            put("target_id", malId)
                            put("target_type", "Anime")
                            put("status", plan.status)
                            put("episodes", plan.episodes)
                        }
                    }
                    call(host, "/api/v2/user_rates", token, "POST", body.toString().toRequestBody(JSON))
                } else {
                    val body = buildJsonObject {
                        putJsonObject("user_rate") {
                            if (plan.status != rate.status) put("status", plan.status)
                            put("episodes", plan.episodes)
                        }
                    }
                    call(host, "/api/v2/user_rates/${rate.id}", token, "PATCH", body.toString().toRequestBody(JSON))
                }
                plan
            }
        } catch (e: HttpException) {
            // The token was taken back on the site: the next call refreshes it.
            if (e.code == 401) prefs.edit().putLong(K_EXPIRES, 0).apply()
            throw e
        }
    }

    /** The whole anime list of the user, with names and posters, for «Избранное». */
    suspend fun animeList(): List<ListEntry> = syncLock.withLock {
        val me = _user.value ?: throw IOException("нужно войти в " + TITLE)
        val token = accessToken()
        guarded {
            withHost { host ->
                val all = ArrayList<ListEntry>()
                var page = 1
                while (page <= LIST_MAX_PAGES) {
                    val part = parseAnimeList(call(host, "/api/users/" + me.id + "/anime_rates?limit=" + LIST_PAGE + "&page=" + page, token), host)
                    all += part
                    // The site gives limit + 1 rows when there is one more page.
                    if (part.size <= LIST_PAGE) break
                    page++
                }
                val list = all.distinctBy { it.animeId }
                // The v1 list does not say which own list a `custom` title is in; v2 does.
                if (list.any { it.status == CUSTOM_STATUS && it.customListId == null }) {
                    val ids = try {
                        parseCustomListIds(
                            call(host, "/api/v2/user_rates?user_id=" + me.id + "&target_type=Anime&status=" + CUSTOM_STATUS, token),
                        )
                    } catch (e: Exception) {
                        if (e is kotlin.coroutines.cancellation.CancellationException) throw e
                        emptyMap()
                    }
                    list.map { e ->
                        if (e.status != CUSTOM_STATUS || e.customListId != null) {
                            e
                        } else {
                            ListEntry(
                                rateId = e.rateId,
                                animeId = e.animeId,
                                status = e.status,
                                episodes = e.episodes,
                                anime = e.anime,
                                customListId = ids[e.animeId],
                            )
                        }
                    }
                } else {
                    list
                }
            }
        }
    }

    /**
     * Moves the anime [malId] to the list [status] on the site (adds it when it is in no list). [rateId] — the
     * known entry; without it the entry is looked up first when [lookup] is set.
     */
    suspend fun setStatus(
        malId: Long,
        status: String,
        rateId: Long? = null,
        lookup: Boolean = true,
        customListId: Long? = null,
    ) {
        syncLock.withLock {
            val me = _user.value ?: throw IOException("нужно войти в " + TITLE)
            val token = accessToken()
            guarded {
                withHost { host ->
                    val id = rateId ?: if (lookup) findRate(host, me.id, malId, token)?.id else null
                    if (id == null) {
                        val body = buildJsonObject {
                            putJsonObject("user_rate") {
                                put("user_id", me.id)
                                put("target_id", malId)
                                put("target_type", "Anime")
                                put("status", status)
                                if (customListId != null) put("custom_list_id", customListId)
                            }
                        }
                        call(host, "/api/v2/user_rates", token, "POST", body.toString().toRequestBody(JSON))
                    } else {
                        val body = buildJsonObject {
                            putJsonObject("user_rate") {
                                put("status", status)
                                // Back to a Shikimori list: off the own one (the site sends an empty id for it).
                                if (status == CUSTOM_STATUS) put("custom_list_id", customListId) else put("custom_list_id", JsonNull)
                            }
                        }
                        call(host, "/api/v2/user_rates/" + id, token, "PATCH", body.toString().toRequestBody(JSON))
                    }
                    Unit
                }
            }
        }
    }

    /** The user's own anime lists on the site. Null — the site gave something else than lists. */
    suspend fun customLists(): List<CustomList>? = syncLock.withLock {
        val me = _user.value ?: throw IOException("нужно войти в " + TITLE)
        val token = accessToken()
        guarded { withHost { host -> parseCustomLists(call(host, customListsPath(me), token, xhr = true)) } }
    }

    /**
     * «Создать новый список» on the site, the way the site does it: a list that works like a status (a title is in
     * one list at a time). Returns its id.
     */
    suspend fun createCustomList(name: String): Long = syncLock.withLock {
        val me = _user.value ?: throw IOException("нужно войти в " + TITLE)
        val token = accessToken()
        val clean = name.trim()
        guarded {
            withHost { host ->
                val body = buildJsonObject {
                    putJsonObject("custom_list") {
                        put("name", clean)
                        put("target_type", "Anime")
                        put("is_status", true)
                        put("color", colorFor(clean))
                    }
                }
                val answer = call(host, customListsPath(me), token, "POST", body.toString().toRequestBody(JSON), xhr = true)
                // The answer may be not the list itself: then the list is found by its name.
                parseCustomList(answer)?.id
                    ?: parseCustomLists(call(host, customListsPath(me), token, xhr = true))
                        ?.lastOrNull { it.name.equals(clean, ignoreCase = true) }?.id
                    ?: throw IOException("сайт не вернул список «" + clean + "»")
            }
        }
    }

    /** Renames the own list [id] on the site. */
    suspend fun renameCustomList(id: Long, name: String) {
        syncLock.withLock {
            val me = _user.value ?: throw IOException("нужно войти в " + TITLE)
            val token = accessToken()
            guarded {
                withHost { host ->
                    val body = buildJsonObject { putJsonObject("custom_list") { put("name", name.trim()) } }
                    call(host, customListsPath(me) + "/" + id, token, "PATCH", body.toString().toRequestBody(JSON), xhr = true)
                    Unit
                }
            }
        }
    }

    /** Deletes the own list [id] on the site. */
    suspend fun deleteCustomList(id: Long) {
        syncLock.withLock {
            val me = _user.value ?: throw IOException("нужно войти в " + TITLE)
            val token = accessToken()
            guarded {
                withHost { host ->
                    call(host, customListsPath(me) + "/" + id, token, "DELETE", xhr = true)
                    Unit
                }
            }
        }
    }

    private fun customListsPath(me: User): String = "/" + enc(me.nickname) + "/custom_lists/anime"

    /** The list entry of [malId] on the site, with the score. Null — in no list, or nobody is logged in. */
    suspend fun rateOf(malId: Long): Rate? = syncLock.withLock {
        val me = _user.value ?: return null
        val token = accessToken()
        guarded {
            withHost { host -> findRate(host, me.id, malId, token) }
        }
    }

    /**
     * Puts the score [score] (1–10; 0 takes it off) on [malId]. The site keeps a score only on a list entry:
     * a title in no list goes to «Просмотрено». Returns the entry as it is now (null — there is none).
     */
    suspend fun setScore(malId: Long, score: Int): Rate? = syncLock.withLock {
        val me = _user.value ?: throw IOException("нужно войти в " + TITLE)
        val token = accessToken()
        val value = score.coerceIn(0, 10)
        guarded {
            withHost { host ->
                val rate = findRate(host, me.id, malId, token)
                if (rate == null) {
                    if (value == 0) return@withHost null
                    val body = buildJsonObject {
                        putJsonObject("user_rate") {
                            put("user_id", me.id)
                            put("target_id", malId)
                            put("target_type", "Anime")
                            put("status", "completed")
                            put("score", value)
                        }
                    }
                    parseRate(call(host, "/api/v2/user_rates", token, "POST", body.toString().toRequestBody(JSON)))
                        ?: Rate(0, "completed", 0, value)
                } else {
                    val body = buildJsonObject {
                        putJsonObject("user_rate") { put("score", value) }
                    }
                    parseRate(call(host, "/api/v2/user_rates/" + rate.id, token, "PATCH", body.toString().toRequestBody(JSON)))
                        ?: rate.copy(score = value)
                }
            }
        }
    }

    /** «Удалить из списка» on the site. False — it was in no list (or nobody is logged in). */
    suspend fun removeFromList(malId: Long): Boolean = syncLock.withLock {
        val me = _user.value ?: return false
        val token = accessToken()
        guarded {
            withHost { host ->
                val rate = findRate(host, me.id, malId, token) ?: return@withHost false
                call(host, "/api/v2/user_rates/" + rate.id, token, "DELETE")
                true
            }
        }
    }

    private fun findRate(host: String, userId: Long, malId: Long, token: String): Rate? =
        parseRates(call(host, "/api/v2/user_rates?user_id=" + userId + "&target_id=" + malId + "&target_type=Anime", token)).firstOrNull()

    /** The token was taken back on the site: the next call refreshes it. */
    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: HttpException) {
        if (e.code == 401) prefs.edit().putLong(K_EXPIRES, 0).apply()
        throw e
    }

    private suspend fun accessToken(): String = tokenLock.withLock {
        val refresh = prefs.getString(K_REFRESH, null) ?: throw IOException("нужно войти в $TITLE")
        val access = prefs.getString(K_ACCESS, null)
        if (access != null && prefs.getLong(K_EXPIRES, 0) - System.currentTimeMillis() > REFRESH_MARGIN_MS) return access
        val tokens = try {
            requestToken(
                "grant_type" to "refresh_token",
                "client_id" to clientId,
                "client_secret" to clientSecret,
                "refresh_token" to refresh,
            )
        } catch (e: HttpException) {
            if (e.code == 400 || e.code == 401) {
                logout()
                throw IOException("вход в $TITLE истёк — войдите снова", e)
            }
            throw e
        }
        saveTokens(tokens)
        tokens.access
    }

    private suspend fun requestToken(vararg fields: Pair<String, String>): Tokens {
        val form = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        return withHost { host -> parseTokens(call(host, "/oauth/token", null, "POST", form)) }
    }

    private fun saveTokens(t: Tokens) {
        prefs.edit()
            .putString(K_ACCESS, t.access)
            .putString(K_REFRESH, t.refresh)
            .putLong(K_EXPIRES, t.expiresAt)
            .apply()
    }

    private fun storedUser(): User? {
        val id = prefs.getLong(K_USER_ID, 0)
        val nickname = prefs.getString(K_NICKNAME, null)
        if (id <= 0 || nickname == null || prefs.getString(K_REFRESH, null) == null) return null
        return User(id, nickname, prefs.getString(K_AVATAR, null))
    }

    private suspend fun <T> withHost(block: (String) -> T): T = withContext(Dispatchers.IO) { block(HOST) }

    private fun call(
        host: String,
        path: String,
        token: String?,
        method: String = "GET",
        body: RequestBody? = null,
        xhr: Boolean = false,
    ): String {
        repeat(2) { attempt ->
            val request = Request.Builder()
                .url("https://$host$path")
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .apply { if (token != null) header("Authorization", "Bearer $token") }
                // The site pages (own lists) answer JSON only to the requests the site itself makes.
                .apply { if (xhr) header("X-Requested-With", "XMLHttpRequest") }
                .method(method, body)
                .build()
            client.newCall(request).execute().use { r ->
                if (r.code == 429 && attempt == 0) {
                    Thread.sleep(1_200)
                    return@repeat
                }
                // A mirror that moved: try the next one.
                if (r.code in 300..399) throw IOException(if (xhr) "$host не пустил без входа на сайте" else "$host переехал")
                val text = r.body.string()
                if (!r.isSuccessful) throw HttpException(r.code, text)
                return text
            }
        }
        throw HttpException(429, "слишком много запросов")
    }

    companion object {
        const val REDIRECT_URI = "hikari://oauth"
        const val HOST = "shikimori.rip"
        const val TITLE = "Shikimori.rip"
        private const val PREFS = "shikimori_rip_account"
        private const val SCOPE = "user_rates"
        private const val USER_AGENT = "Hikari"
        private const val REFRESH_MARGIN_MS = 5 * 60_000L
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        private const val K_ACCESS = "access_token"
        private const val K_REFRESH = "refresh_token"
        private const val K_EXPIRES = "expires_at"
        private const val K_STATE = "state"
        private const val K_USER_ID = "user_id"
        private const val K_NICKNAME = "nickname"
        private const val K_AVATAR = "avatar"

        private val PAUSED = setOf("planned", "on_hold", "dropped")

        /** What to send for a watched [episode]; null when the list already has it. */
        fun planUpdate(rate: Rate?, episode: Int, totalEpisodes: Int): Plan? {
            if (episode <= 0) return null
            val done = totalEpisodes > 0 && episode >= totalEpisodes
            if (rate == null) return Plan(if (done) "completed" else "watching", episode)
            if (episode <= rate.episodes) return null
            val status = when {
                // An own list is a status of its own on the site: watching does not take the title out of it.
                rate.status == CUSTOM_STATUS -> rate.status
                done -> "completed"
                rate.status in PAUSED -> "watching"
                else -> rate.status
            }
            return Plan(status, episode)
        }

        private fun obj(text: String): JsonObject? = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()

        private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

        private fun parseTokens(text: String): Tokens {
            val o = obj(text) ?: throw IOException("неожиданный ответ Shikimori")
            val access = o.str("access_token") ?: throw IOException("Shikimori не выдал токен")
            val refresh = o.str("refresh_token") ?: throw IOException("Shikimori не выдал токен")
            val createdAt = (o["created_at"] as? JsonPrimitive)?.longOrNull ?: (System.currentTimeMillis() / 1000)
            val expiresIn = (o["expires_in"] as? JsonPrimitive)?.longOrNull ?: 86_400
            return Tokens(access, refresh, (createdAt + expiresIn) * 1000)
        }

        internal fun parseUser(text: String): User? {
            val o = obj(text) ?: return null
            val id = (o["id"] as? JsonPrimitive)?.longOrNull ?: return null
            val nickname = o.str("nickname") ?: return null
            val avatar = (o["image"] as? JsonObject)?.str("x160") ?: o.str("avatar")
            return User(id, nickname, avatar)
        }

        internal fun parseRates(text: String): List<Rate> {
            val list = runCatching { json.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return emptyList()
            return list.mapNotNull { item ->
                val o = item as? JsonObject ?: return@mapNotNull null
                val id = (o["id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                Rate(
                    id,
                    o.str("status") ?: "watching",
                    (o["episodes"] as? JsonPrimitive)?.intOrNull ?: 0,
                    (o["score"] as? JsonPrimitive)?.intOrNull ?: 0,
                )
            }
        }

        /** One entry, as `POST` / `PATCH /api/v2/user_rates` answer with it. */
        internal fun parseRate(text: String): Rate? = parseRates("[" + text.trim() + "]").firstOrNull()

        /** `/api/v2/user_rates`: anime id → the own list it is in, for the `custom` entries. */
        internal fun parseCustomListIds(text: String): Map<Long, Long> {
            val list = runCatching { json.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return emptyMap()
            val out = HashMap<Long, Long>()
            for (item in list) {
                val o = item as? JsonObject ?: continue
                val target = (o["target_id"] as? JsonPrimitive)?.longOrNull ?: continue
                val listId = (o["custom_list_id"] as? JsonPrimitive)?.longOrNull ?: continue
                out[target] = listId
            }
            return out
        }

        private const val LIST_PAGE = 5000
        private const val LIST_MAX_PAGES = 10

        /** `/api/users/{id}/anime_rates`: the list entries with the anime in them. */
        internal fun parseAnimeList(text: String, host: String = HOST): List<ListEntry> {
            val list = runCatching { json.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return emptyList()
            return list.mapNotNull { item ->
                val o = item as? JsonObject ?: return@mapNotNull null
                val rateId = (o["id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                val a = o["anime"] as? JsonObject
                val animeId = (a?.get("id") as? JsonPrimitive)?.longOrNull
                    ?: (o["target_id"] as? JsonPrimitive)?.longOrNull
                    ?: return@mapNotNull null
                val status = o.str("status") ?: return@mapNotNull null
                ListEntry(
                    rateId = rateId,
                    animeId = animeId,
                    status = status,
                    episodes = (o["episodes"] as? JsonPrimitive)?.intOrNull ?: 0,
                    anime = a?.let { parseListAnime(it, animeId, host) },
                    customListId = (o["custom_list_id"] as? JsonPrimitive)?.longOrNull
                        ?: ((o["custom_list"] as? JsonObject)?.get("id") as? JsonPrimitive)?.longOrNull,
                    score = (o["score"] as? JsonPrimitive)?.intOrNull ?: 0,
                )
            }
        }

        private fun parseListAnime(a: JsonObject, id: Long, host: String): CatalogAnime? {
            val name = a.str("name") ?: return null
            val image = a["image"] as? JsonObject
            val poster = (image?.str("original") ?: image?.str("preview"))
                ?.takeUnless { "missing_" in it }
                ?.let { if (it.startsWith("/")) "https://" + host + it else it }
            return CatalogAnime(
                id = id,
                name = name,
                russian = a.str("russian")?.takeIf { it.isNotBlank() },
                kind = a.str("kind"),
                score = a.str("score")?.toDoubleOrNull() ?: 0.0,
                status = a.str("status"),
                episodes = (a["episodes"] as? JsonPrimitive)?.intOrNull ?: 0,
                episodesAired = (a["episodes_aired"] as? JsonPrimitive)?.intOrNull ?: 0,
                year = a.str("aired_on")?.take(4)?.toIntOrNull(),
                poster = poster,
            )
        }

        private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

        /** Status of a title in an own list; the list itself goes as `custom_list_id`. */
        const val CUSTOM_STATUS = "custom"

        private val COLORS = listOf("#8e44ad", "#2980b9", "#27ae60", "#d35400", "#c0392b", "#16a085", "#f39c12", "#2c3e50")

        /** The colour of a new own list on the site: always the same for a name. */
        internal fun colorFor(name: String): String = COLORS[Math.floorMod(name.trim().lowercase().hashCode(), COLORS.size)]

        /** The list the site answered with after creating it. */
        internal fun parseCustomList(text: String): CustomList? {
            val o = obj(text) ?: return null
            return customListOf(o) ?: (o["custom_list"] as? JsonObject)?.let { customListOf(it) }
        }

        /** The own lists: an array or an object with one; manga lists are skipped. Null — not lists at all. */
        internal fun parseCustomLists(text: String): List<CustomList>? {
            val root = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return null
            val items = when (root) {
                is JsonArray -> root
                is JsonObject -> LIST_KEYS.firstNotNullOfOrNull { root[it] as? JsonArray } ?: return null
                else -> return null
            }
            return items.mapNotNull { item ->
                val o = item as? JsonObject ?: return@mapNotNull null
                val list = o["custom_list"] as? JsonObject ?: o
                val type = list.str("target_type")
                if (type != null && !type.equals("Anime", ignoreCase = true)) return@mapNotNull null
                customListOf(list)
            }
        }

        private val LIST_KEYS = listOf("custom_lists", "collection", "lists", "data")

        private fun customListOf(o: JsonObject): CustomList? {
            val id = (o["id"] as? JsonPrimitive)?.longOrNull ?: return null
            val name = o.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return CustomList(id, name)
        }
    }
}

/** One title of the user's list on Shikimori. */
data class ListEntry(
    val rateId: Long,
    val animeId: Long,
    val status: String,
    val episodes: Int,
    val anime: CatalogAnime?,
    /** The own list of a `custom` entry. */
    val customListId: Long? = null,
    /** The own score, 1–10; 0 — none. */
    val score: Int = 0,
)
