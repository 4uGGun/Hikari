package app.hikari.sources

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.ZipInputStream

class HikariPackageException(message: String, cause: Throwable? = null) : IOException(message, cause)

@Serializable
data class HikariManifest(
    val id: String,
    val name: String,
    val version: Int,
    val apiVersion: Int,
    @SerialName("language") val lang: String,
    val domains: List<String> = emptyList(),
    val author: String? = null,
    val iconUrl: String? = null,
    val popular: Boolean = false,
    val latest: Boolean = false,
    val settings: List<HikariSetting> = emptyList(),
    val torrents: Boolean = false,
    val loginUrl: String? = null,
    val provider: String? = null,
) {
    /** Independent of version and of how the package was installed. */
    val sourceId: Long
        get() = ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest("hikari-source:$id".toByteArray()))
            .long.and(Long.MAX_VALUE).coerceAtLeast(1)
}

data class HikariPackage(val manifest: HikariManifest, val script: String) {
    companion object {
        const val API_VERSION = 1
        const val SCRIPT_API_VERSION = 2
        private const val MAX_ARCHIVE = 2 * 1024 * 1024
        private const val MAX_SCRIPT = 1024 * 1024
        private const val MAX_MANIFEST = 16 * 1024
        private val PLUGIN_ID = Regex("[a-z][a-z0-9]*(?:[.-][a-z0-9]+)+")
        private val LANG = Regex("[a-z]{2,3}(?:-[a-z0-9]{2,8})*")
        private val DNS_LABEL = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
        private val json = Json { ignoreUnknownKeys = true }

        fun read(input: InputStream): HikariPackage {
            try {
                val packed = archiveBytes(input)
                var manifestText: String? = null
                var script: String? = null
                ZipInputStream(packed.inputStream()).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        when {
                            entry.name == "manifest.json" && !entry.isDirectory && manifestText == null ->
                                manifestText = zip.readBounded(MAX_MANIFEST, "Манифест слишком большой").utf8()
                            entry.name == "index.js" && !entry.isDirectory && script == null ->
                                script = zip.readBounded(MAX_SCRIPT, "Скрипт источника слишком большой").utf8()
                            else -> throw HikariPackageException("В пакете .hikari есть лишние или повторяющиеся файлы")
                        }
                        zip.closeEntry()
                    }
                }
                val manifest = parseManifest(manifestText ?: throw HikariPackageException("В пакете нет manifest.json"))
                if (script.isNullOrBlank()) {
                    throw HikariPackageException("В пакете нет скрипта index.js")
                }
                return HikariPackage(manifest, script)
            } catch (e: HikariPackageException) {
                throw e
            } catch (e: Exception) {
                throw HikariPackageException("Не удалось прочитать пакет .hikari. Выберите исправный файл", e)
            }
        }

        internal fun archiveBytes(input: InputStream): ByteArray =
            input.readBounded(MAX_ARCHIVE, "Пакет .hikari слишком большой")

        private fun parseManifest(text: String): HikariManifest {
            val manifest = try {
                json.decodeFromString<HikariManifest>(text)
            } catch (e: IllegalArgumentException) {
                throw HikariPackageException("Манифест источника повреждён или в нём нет обязательных полей", e)
            }
            if (manifest.apiVersion !in API_VERSION..SCRIPT_API_VERSION) {
                throw HikariPackageException(
                    "Пакет использует API ${manifest.apiVersion}. Эта версия Hikari поддерживает API $API_VERSION и $SCRIPT_API_VERSION",
                )
            }
            if (manifest.provider != null) {
                throw HikariPackageException("Пакеты со встроенным провайдером больше не поддерживаются. Импортируйте пакет со скриптом.")
            }
            if (manifest.apiVersion == API_VERSION && (manifest.torrents || manifest.loginUrl != null)) {
                throw HikariPackageException("Торренты и вход в источник требуют API $SCRIPT_API_VERSION")
            }
            if (manifest.id.length > 96 || !PLUGIN_ID.matches(manifest.id) || manifest.version < 1 ||
                manifest.name.isBlank() || manifest.name.length > 80 || manifest.name.any(Char::isISOControl) ||
                !LANG.matches(manifest.lang) || (manifest.author?.length ?: 0) > 80
            ) {
                throw HikariPackageException("Проверьте ID, название, версию и язык в манифесте источника")
            }
            if (manifest.domains.size > 32 || manifest.domains.toSet().size != manifest.domains.size ||
                manifest.domains.any { !validDomain(it) }
            ) {
                throw HikariPackageException("Укажите точные домены источника, без IP-адресов и подстановок")
            }
            manifest.loginUrl?.let { value ->
                val url = value.toHttpUrlOrNull()
                if (value.length > 2_048 || url == null || !url.isHttps || url.port != 443 ||
                    url.username.isNotEmpty() || url.password.isNotEmpty() || url.host !in manifest.domains
                ) throw HikariPackageException("Ссылка входа должна быть HTTPS-ссылкой на объявленный домен")
            }
            val settings = manifest.settings
            if (settings.size > 24 || settings.any { !it.validDefinition() } ||
                settings.map { it.key }.toSet().size != settings.size
            ) {
                throw HikariPackageException("Проверьте типы, ключи и значения настроек источника")
            }
            return manifest
        }

        private fun validDomain(domain: String): Boolean {
            val labels = domain.split('.')
            return domain.length <= 253 && labels.size >= 2 && labels.last().any { it in 'a'..'z' } &&
                labels.all(DNS_LABEL::matches)
        }

        private fun ByteArray.utf8(): String = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(this)).toString()

        private fun InputStream.readBounded(limit: Int, message: String): ByteArray {
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val read = read(buffer)
                if (read == -1) return output.toByteArray()
                if (read > limit - output.size()) throw HikariPackageException(message)
                output.write(buffer, 0, read)
            }
        }
    }
}