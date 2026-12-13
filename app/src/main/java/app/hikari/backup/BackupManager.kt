package app.hikari.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.room.withTransaction
import app.hikari.BuildConfig
import app.hikari.data.ExtensionInstallerMode
import app.hikari.data.SettingsRepository
import app.hikari.data.db.AnimeEntity
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.db.HikariDatabase
import app.hikari.data.db.RepoEntity
import app.hikari.extension.ExtensionManager
import app.hikari.sora.SoraModuleManager
import app.hikari.util.Diag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import app.hikari.data.LIST_NAME_MAX
import app.hikari.data.db.AnimeCategoryEntity
import app.hikari.data.db.CategoryEntity

@Serializable
data class BackupAnime(
    val id: Long,
    val source: Long,
    val url: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val backgroundUrl: String? = null,
    val description: String? = null,
    val genre: String? = null,
    val author: String? = null,
    val artist: String? = null,
    val status: Int = 0,
    val fetchType: Int = AnimeEntity.FETCH_EPISODES,
    val favorite: Boolean = false,
    val dateAdded: Long = 0,
    val sortDescending: Boolean = false,
    val linkedAnimeId: Long? = null,
    val catalogId: Long? = null,
    val preferredHoster: String? = null,
    val preferredVideo: String? = null,
    val preferredDub: String? = null,
    /** [BackupList.id] of the list the title is in. */
    val list: Long? = null,
)

@Serializable
data class BackupEpisode(
    val animeId: Long,
    val url: String,
    val name: String,
    val episodeNumber: Float = -1f,
    val dateUpload: Long = 0,
    val scanlator: String? = null,
    val filler: Boolean = false,
    val sourceOrder: Int = 0,
    val seen: Boolean = false,
    val lastPositionMs: Long = 0,
    val durationMs: Long = 0,
    val lastWatchedAt: Long = 0,
)

@Serializable
data class BackupRepo(
    val baseUrl: String,
    val name: String,
    val shortName: String? = null,
    val website: String = "",
    val fingerprint: String = "",
)

/** Everything a user would miss after reinstalling: library, history, repositories, modules and settings. */
@Serializable
data class Backup(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val appVersion: String = "",
    val createdAt: Long = 0,
    val anime: List<BackupAnime> = emptyList(),
    val episodes: List<BackupEpisode> = emptyList(),
    val repos: List<BackupRepo> = emptyList(),
    /** Manifest URLs of the Sora modules. */
    val modules: List<String> = emptyList(),
    /** Package names of the installed extensions; the APKs themselves come from the repositories again. */
    val extensions: List<String> = emptyList(),
    val settings: JsonObject? = null,
    /** The lists of «Избранного»; [BackupAnime.list] points at them. */
    val lists: List<BackupList> = emptyList(),
) {
    val favorites: Int get() = anime.count { it.favorite }

    companion object {
        const val FORMAT = "hikari-backup"
        const val VERSION = 1
    }
}

data class RestoreResult(
    val animeAdded: Int,
    val episodesRestored: Int,
    val repos: Int,
    val modulesAdded: Int,
    val modulesFailed: Int,
    val extensionsInstalling: Int,
    val extensionsMissing: Int,
    val settings: Int,
) {
    fun summary(): String = buildList {
        add("тайтлов: $animeAdded")
        add("серий: $episodesRestored")
        if (modulesAdded > 0) add("модулей: $modulesAdded")
        if (extensionsInstalling > 0) add("ставится расширений: $extensionsInstalling")
        if (extensionsMissing > 0) add("расширений поставить вручную: $extensionsMissing")
        if (modulesFailed > 0) add("модулей не скачалось: $modulesFailed")
    }.joinToString(", ")
}

class BackupManager(
    private val context: Context,
    private val db: HikariDatabase,
    private val settings: SettingsRepository,
    private val extensions: () -> ExtensionManager,
    private val sora: () -> SoraModuleManager,
) {
    private val animeDao get() = db.animeDao()
    private val categoryDao get() = db.categoryDao()
    private val episodeDao get() = db.episodeDao()
    private val repoDao get() = db.repoDao()

    /** Collects the backup: favourites, everything with history, and the entries they are linked with. */
    suspend fun create(): Backup = withContext(Dispatchers.IO) {
        val all = animeDao.all()
        val episodes = episodeDao.withProgress()
        val ids = selectAnime(all, episodes)
        val inList = categoryDao.links().associate { it.animeId to it.categoryId }
        Backup(
            appVersion = BuildConfig.VERSION_NAME,
            createdAt = System.currentTimeMillis(),
            anime = all.filter { it.id in ids }.map { it.toBackup().copy(list = inList[it.id]) },
            episodes = episodes.filter { it.animeId in ids }.map { it.toBackup() },
            repos = repoDao.getAll().map { it.toBackup() },
            modules = runCatching { sora().modules.value.map { it.manifestUrl } }.getOrDefault(emptyList()),
            extensions = runCatching { extensions().installed.value.map { it.pkgName } }.getOrDefault(emptyList()).distinct(),
            settings = settings.exportJson(),
            lists = categoryDao.all().map { BackupList(it.id, it.name, it.position, it.status) },
        )
    }

    /** Writes a backup into a file the user picked. */
    suspend fun exportTo(uri: Uri): Backup = withContext(Dispatchers.IO) {
        val backup = create()
        write(uri, backup)
        backup
    }

    /** Reads a backup file without changing anything. */
    suspend fun read(uri: Uri): Backup = withContext(Dispatchers.IO) {
        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
            ?: throw IOException("Не удалось открыть файл")
        decode(text)
    }

    /**
     * Adds the backup to the current data: nothing is deleted, titles are matched by source and address,
     * episodes by address; the newer progress wins and «просмотрено» is never taken back.
     */
    suspend fun restore(backup: Backup): RestoreResult = withContext(Dispatchers.IO) {
        val ids = HashMap<Long, Long>()
        var animeAdded = 0
        var episodesRestored = 0
        db.withTransaction {
            for (b in backup.anime) {
                val existing = animeDao.find(b.source, b.url)
                if (existing == null) {
                    ids[b.id] = animeDao.insert(b.toEntity())
                    animeAdded++
                } else {
                    ids[b.id] = existing.id
                    val merged = existing.copy(
                        favorite = existing.favorite || b.favorite,
                        dateAdded = listOf(existing.dateAdded, b.dateAdded).filter { it > 0 }.minOrNull() ?: 0,
                        preferredHoster = existing.preferredHoster ?: b.preferredHoster,
                        preferredVideo = existing.preferredVideo ?: b.preferredVideo,
                        preferredDub = existing.preferredDub ?: b.preferredDub,
                    )
                    if (merged != existing) animeDao.update(merged)
                }
            }
            // Links point at ids of the old database.
            for (b in backup.anime) {
                val id = ids[b.id] ?: continue
                val current = animeDao.get(id) ?: continue
                val catalogId = current.catalogId ?: b.catalogId?.let(ids::get)
                val linked = current.linkedAnimeId ?: b.linkedAnimeId?.let(ids::get)
                if (catalogId != current.catalogId || linked != current.linkedAnimeId) {
                    animeDao.update(current.copy(catalogId = catalogId, linkedAnimeId = linked))
                }
            }
            // Lists: Shikimori ones by status, own ones by name. A title that is in a list here already stays
            // there, and nothing is sent to the site: its lists win on the next sync.
            if (backup.lists.isNotEmpty()) {
                val current = categoryDao.all()
                val listIds = HashMap<Long, Long>()
                var next = (current.maxOfOrNull { it.position } ?: -1) + 1
                for (b in backup.lists.sortedBy { it.position }) {
                    val name = b.name.trim().take(LIST_NAME_MAX).ifEmpty { "Список" }
                    val match = current.firstOrNull { cat ->
                        if (b.status != null) cat.status == b.status else cat.status == null && cat.name.equals(name, ignoreCase = true)
                    }
                    listIds[b.id] = match?.id ?: categoryDao.insert(CategoryEntity(name = name, position = next++, status = b.status))
                }
                for (b in backup.anime) {
                    val listId = b.list?.let(listIds::get) ?: continue
                    val id = ids[b.id] ?: continue
                    if (categoryDao.linkOf(id) == null) categoryDao.setLink(AnimeCategoryEntity(animeId = id, categoryId = listId))
                }
            }
            for ((oldId, list) in backup.episodes.groupBy { it.animeId }) {
                val animeId = ids[oldId] ?: continue
                val existing = episodeDao.forAnime(animeId).associateBy { it.url }
                val inserts = ArrayList<EpisodeEntity>()
                val updates = ArrayList<EpisodeEntity>()
                for (b in list) {
                    val e = existing[b.url]
                    if (e == null) {
                        inserts += b.toEntity(animeId)
                    } else {
                        val merged = mergeProgress(e, b)
                        if (merged != e) updates += merged
                    }
                }
                if (inserts.isNotEmpty()) episodesRestored += episodeDao.insertAll(inserts).count { it > 0 }
                if (updates.isNotEmpty()) {
                    episodeDao.updateAll(updates)
                    episodesRestored += updates.size
                }
            }
            backup.repos.forEach { repoDao.upsert(it.toEntity()) }
        }
        val settingsCount = backup.settings?.let { settings.importJson(it) } ?: 0

        var modulesAdded = 0
        var modulesFailed = 0
        if (backup.modules.isNotEmpty()) {
            val manager = sora()
            manager.awaitReady()
            for (url in backup.modules.distinct()) {
                if (manager.installed(url) != null) continue
                try {
                    manager.add(url)
                    modulesAdded++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    modulesFailed++
                    Diag.w(TAG, "модуль $url: ${e.message}")
                }
            }
        }

        val (installing, missing) = restoreExtensions(backup.extensions)
        Diag.i(TAG, "восстановлено: тайтлов $animeAdded, серий $episodesRestored, настроек $settingsCount")
        RestoreResult(animeAdded, episodesRestored, backup.repos.size, modulesAdded, modulesFailed, installing, missing, settingsCount)
    }

    /** Extensions come back from the restored repositories; inside Hikari they install without questions. */
    private suspend fun restoreExtensions(packages: List<String>): Pair<Int, Int> {
        if (packages.isEmpty()) return 0 to 0
        val manager = extensions()
        return try {
            manager.awaitReady()
            val installed = manager.installed.value.mapTo(HashSet()) { it.pkgName }
            val wanted = packages.filterNot { it in installed }.toSet()
            if (wanted.isEmpty()) return 0 to 0
            if (settings.current.extensionInstaller != ExtensionInstallerMode.PRIVATE) return 0 to wanted.size
            manager.refreshAvailable()
            val found = manager.available.value.filter { it.pkgName in wanted }.distinctBy { it.pkgName }
            found.forEach { manager.install(it) }
            found.size to (wanted.size - found.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diag.w(TAG, "расширения: ${e.message}")
            0 to packages.size
        }
    }

    /**
     * Writes a backup into the folder [treeUri] picked for automatic copies and keeps the last [KEEP_AUTO] of them.
     * A copy of the same day is replaced. Returns the file name.
     */
    suspend fun writeToFolder(treeUri: Uri): String = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        val name = AUTO_PREFIX + day.format(Date()) + ".json"
        val files = listFolder(treeUri)
        files.filter { it.first == name }.forEach { runCatching { DocumentsContract.deleteDocument(resolver, it.second) } }
        val doc = DocumentsContract.createDocument(resolver, parent, MIME, name)
            ?: throw IOException("Не удалось создать файл в папке")
        write(doc, create())
        files.map { it.first }
            .filter { it.startsWith(AUTO_PREFIX) && it != name }
            .let { autoCopiesToDelete(it + name, KEEP_AUTO) }
            .forEach { old -> files.filter { it.first == old }.forEach { runCatching { DocumentsContract.deleteDocument(resolver, it.second) } } }
        name
    }

    private fun listFolder(treeUri: Uri): List<Pair<String, Uri>> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val out = ArrayList<Pair<String, Uri>>()
        context.contentResolver.query(children, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                out += name to DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
            }
        }
        return out
    }

    private fun write(uri: Uri, backup: Backup) {
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Не удалось записать файл")
        out.use { it.write(encode(backup).encodeToByteArray()) }
    }

    companion object {
        private const val TAG = "Backup"
        const val MIME = "application/json"
        const val AUTO_PREFIX = "hikari-auto-"
        const val KEEP_AUTO = 7

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
            explicitNulls = false
        }
        private val day get() = SimpleDateFormat("yyyy-MM-dd", Locale.US)

        /** File name offered when saving by hand. */
        fun fileName(now: Long = System.currentTimeMillis()): String = "hikari-backup-" + day.format(Date(now)) + ".json"

        fun encode(backup: Backup): String = json.encodeToString(Backup.serializer(), backup)

        fun decode(text: String): Backup {
            val backup = try {
                json.decodeFromString(Backup.serializer(), text)
            } catch (e: Exception) {
                throw IOException("Это не резервная копия Hikari", e)
            }
            if (backup.format != Backup.FORMAT) throw IOException("Это не резервная копия Hikari")
            if (backup.version > Backup.VERSION) throw IOException("Копия сделана более новой версией Hikari — обновите приложение")
            return backup
        }

        /** Favourites, everything with history, and the Shikimori pages and source entries linked with them. */
        fun selectAnime(all: List<AnimeEntity>, episodes: List<EpisodeEntity>): Set<Long> {
            val keep = HashSet<Long>()
            all.filter { it.favorite }.forEach { keep += it.id }
            episodes.forEach { keep += it.animeId }
            val byId = all.associateBy { it.id }
            var changed = true
            while (changed) {
                changed = false
                for (id in keep.toList()) {
                    val a = byId[id] ?: continue
                    a.catalogId?.takeIf { it in byId }?.let { if (keep.add(it)) changed = true }
                    a.linkedAnimeId?.takeIf { it in byId }?.let { if (keep.add(it)) changed = true }
                }
            }
            // The source entry a kept Shikimori page plays from.
            all.filter { it.catalogId != null && it.catalogId in keep && it.id == byId[it.catalogId]?.linkedAnimeId }
                .forEach { keep += it.id }
            return keep
        }

        /** The newer progress wins; «просмотрено» is never taken back. */
        fun mergeProgress(e: EpisodeEntity, b: BackupEpisode): EpisodeEntity {
            val newer = b.lastWatchedAt > e.lastWatchedAt
            return e.copy(
                seen = e.seen || b.seen,
                lastWatchedAt = maxOf(e.lastWatchedAt, b.lastWatchedAt),
                lastPositionMs = if (newer) b.lastPositionMs else e.lastPositionMs,
                durationMs = if (newer && b.durationMs > 0) b.durationMs else e.durationMs,
            )
        }

        /** Automatic copies beyond the newest [keep] (names carry the date, so they sort by it). */
        fun autoCopiesToDelete(names: List<String>, keep: Int): List<String> =
            names.filter { it.startsWith(AUTO_PREFIX) }.distinct().sortedDescending().drop(keep)

        /** A readable name of a picked folder, e.g. «Download/Hikari». */
        fun folderName(treeUri: String): String = runCatching {
            val id = DocumentsContract.getTreeDocumentId(Uri.parse(treeUri))
            id.substringAfter(':', id).ifBlank { "Память устройства" }
        }.getOrDefault("Выбранная папка")
    }
}

private fun AnimeEntity.toBackup() = BackupAnime(
    id = id, source = source, url = url, title = title, thumbnailUrl = thumbnailUrl, backgroundUrl = backgroundUrl,
    description = description, genre = genre, author = author, artist = artist, status = status, fetchType = fetchType,
    favorite = favorite, dateAdded = dateAdded, sortDescending = sortDescending, linkedAnimeId = linkedAnimeId,
    catalogId = catalogId, preferredHoster = preferredHoster, preferredVideo = preferredVideo, preferredDub = preferredDub,
)

/** A new entry; the details and episodes are loaded again when it is opened. */
private fun BackupAnime.toEntity() = AnimeEntity(
    source = source, url = url, title = title, thumbnailUrl = thumbnailUrl, backgroundUrl = backgroundUrl,
    description = description, genre = genre, author = author, artist = artist, status = status, fetchType = fetchType,
    favorite = favorite, initialized = false, dateAdded = dateAdded, sortDescending = sortDescending,
    preferredHoster = preferredHoster, preferredVideo = preferredVideo, preferredDub = preferredDub,
)

private fun EpisodeEntity.toBackup() = BackupEpisode(
    animeId = animeId, url = url, name = name, episodeNumber = episodeNumber, dateUpload = dateUpload,
    scanlator = scanlator, filler = filler, sourceOrder = sourceOrder, seen = seen,
    lastPositionMs = lastPositionMs, durationMs = durationMs, lastWatchedAt = lastWatchedAt,
)

private fun BackupEpisode.toEntity(animeId: Long) = EpisodeEntity(
    animeId = animeId, url = url, name = name, episodeNumber = episodeNumber, dateUpload = dateUpload,
    scanlator = scanlator, filler = filler, sourceOrder = sourceOrder, seen = seen,
    lastPositionMs = lastPositionMs, durationMs = durationMs, lastWatchedAt = lastWatchedAt,
)

private fun RepoEntity.toBackup() = BackupRepo(baseUrl, name, shortName, website, fingerprint)

private fun BackupRepo.toEntity() = RepoEntity(baseUrl = baseUrl, name = name, shortName = shortName, website = website, fingerprint = fingerprint)

@Serializable
data class BackupList(
    val id: Long,
    val name: String,
    val position: Int = 0,
    /** Shikimori status for the site's lists, null for own ones. */
    val status: String? = null,
)
