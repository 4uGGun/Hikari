package app.hikari.extension

import app.hikari.data.db.RepoEntity
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Serializable
private data class IndexEntry(
    val name: String,
    val pkg: String,
    val apk: String,
    val lang: String = "all",
    val code: Long,
    val version: String,
    val nsfw: Int = 0,
    val sources: List<IndexSource>? = null,
)

@Serializable
private data class IndexSource(
    val name: String = "",
    val lang: String = "",
    val id: JsonPrimitive? = null,
    val baseUrl: String = "",
)

@Serializable
private data class RepoJson(val meta: RepoMeta)

@Serializable
private data class RepoMeta(
    val name: String,
    val shortName: String? = null,
    val website: String = "",
    val signingKeyFingerprint: String = "",
)

class RepoApi(private val network: NetworkHelper, private val json: Json) {
    companion object {
        /** Accepts a repo root or a link to index.min.json / repo.json and returns the repo root. */
        fun normalize(input: String): String? {
            var url = input.trim()
            if (url.isEmpty()) return null
            if (!url.contains("://")) url = "https://$url"
            url = url.trimEnd('/')
            for (suffix in listOf("/index.min.json", "/index.json", "/repo.json")) url = url.removeSuffix(suffix)
            url = url.trimEnd('/')
            val parsed = url.toHttpUrlOrNull() ?: return null
            val host = parsed.host
            if (!host.contains('.') && !host.contains(':') && host != "localhost") return null
            return url
        }
    }

    suspend fun fetchRepo(baseUrl: String): RepoEntity {
        val meta = runCatching {
            val body = network.genericClient.newCall(GET("$baseUrl/repo.json")).awaitSuccess().use { it.body.string() }
            json.decodeFromString<RepoJson>(body).meta
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()
        // Make sure the index exists, otherwise this is not a repository at all.
        val entries = fetchIndexRaw(baseUrl)
        val host = baseUrl.toHttpUrlOrNull()?.host ?: baseUrl
        return RepoEntity(
            baseUrl = baseUrl,
            name = meta?.name?.takeIf { it.isNotBlank() } ?: host,
            shortName = meta?.shortName,
            website = meta?.website.orEmpty().ifBlank { baseUrl },
            fingerprint = meta?.signingKeyFingerprint.orEmpty().lowercase(),
        ).also { check(entries.isNotEmpty() || meta != null) { "Репозиторий пуст" } }
    }

    private suspend fun fetchIndexRaw(baseUrl: String): List<IndexEntry> {
        val body = network.genericClient.newCall(GET("$baseUrl/index.min.json")).awaitSuccess().use { it.body.string() }
        return json.decodeFromString<List<IndexEntry>>(body)
    }

    suspend fun fetchExtensions(repo: RepoEntity): List<AvailableExtension> =
        fetchIndexRaw(repo.baseUrl).mapNotNull { e ->
            val lib = e.version.substringBeforeLast('.').toDoubleOrNull() ?: return@mapNotNull null
            if (lib < ExtensionLoader.LIB_VERSION_MIN || lib > ExtensionLoader.LIB_VERSION_MAX) return@mapNotNull null
            AvailableExtension(
                name = e.name.substringAfter("Aniyomi: ").substringAfter("Tachiyomi: "),
                pkgName = e.pkg,
                versionName = e.version,
                versionCode = e.code,
                libVersion = lib,
                lang = e.lang,
                isNsfw = e.nsfw == 1,
                sources = e.sources.orEmpty().map {
                    AvailableSource(
                        id = it.id?.content?.toLongOrNull() ?: 0L,
                        name = it.name,
                        lang = it.lang,
                        baseUrl = it.baseUrl,
                    )
                },
                apkName = e.apk,
                iconUrl = "${repo.baseUrl}/icon/${e.pkg}.png",
                repoUrl = repo.baseUrl,
                repoName = repo.shortName ?: repo.name,
            )
        }
}
