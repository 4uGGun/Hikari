package app.hikari.data

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import app.hikari.data.db.AnimeEntity
import app.hikari.data.db.EpisodeEntity
import app.hikari.data.db.HikariDatabase
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import app.hikari.data.db.AnimeCategoryEntity
import app.hikari.data.db.CategoryEntity

class LibraryRepository(private val db: HikariDatabase) {
    val animeDao = db.animeDao()
    val categoryDao = db.categoryDao()
    val episodeDao = db.episodeDao()

    /** Returns the local id for a remote anime, inserting it when necessary. */
    suspend fun getOrInsert(sourceId: Long, remote: SAnime): Long {
        val url = remote.safeUrl() ?: error("У тайтла нет ссылки")
        val title = remote.safeTitle().orEmpty()
        val existing = animeDao.find(sourceId, url)
        if (existing != null) {
            if (!existing.initialized) {
                val updated = existing.copy(
                    title = title.ifBlank { existing.title },
                    thumbnailUrl = remote.thumbnail_url?.takeIf { it.isNotBlank() } ?: existing.thumbnailUrl,
                )
                if (updated != existing) animeDao.update(updated)
            }
            return existing.id
        }
        val entity = AnimeEntity(
            source = sourceId,
            url = url,
            title = title,
            thumbnailUrl = remote.thumbnail_url,
            description = remote.description,
            genre = remote.genre,
            author = remote.author,
            artist = remote.artist,
            status = remote.status,
            fetchType = remote.fetchTypeInt(),
        )
        return try {
            animeDao.insert(entity)
        } catch (e: SQLiteConstraintException) {
            // Two screens opened the same title at once: the other insert won, use its row.
            animeDao.find(sourceId, url)?.id ?: throw e
        }
    }

    suspend fun applyDetails(anime: AnimeEntity, details: SAnime): AnimeEntity {
        val updated = anime.copy(
            title = details.safeTitle()?.takeIf { it.isNotBlank() } ?: anime.title,
            thumbnailUrl = details.thumbnail_url?.takeIf { it.isNotBlank() } ?: anime.thumbnailUrl,
            backgroundUrl = details.background_url?.takeIf { it.isNotBlank() } ?: anime.backgroundUrl,
            description = details.description ?: anime.description,
            genre = details.genre ?: anime.genre,
            author = details.author ?: anime.author,
            artist = details.artist ?: anime.artist,
            status = details.status,
            fetchType = details.fetchTypeInt(),
            initialized = true,
            lastUpdate = System.currentTimeMillis(),
        )
        animeDao.update(updated)
        return updated
    }

    /**
     * Synchronises the local episode list with the list returned by the source.
     * Watch progress is kept for episodes that still exist (matched by url, then by number).
     * @return the number of new episodes (0 on the very first fetch).
     */
    suspend fun syncEpisodes(animeId: Long, remote: List<SEpisode>): Int = db.withTransaction {
        val existing = episodeDao.forAnime(animeId)
        val byUrl = existing.associateBy { it.url }
        val now = System.currentTimeMillis()
        // Episodes that come with the title are not news: only later ones get a fetch date.
        val fetchedAt = if (existing.isEmpty()) 0L else now
        val seenUrls = HashSet<String>()
        val toInsert = mutableListOf<EpisodeEntity>()
        val toUpdate = mutableListOf<EpisodeEntity>()
        remote.forEachIndexed { index, ep ->
            val url = ep.safeUrl() ?: return@forEachIndexed
            if (!seenUrls.add(url)) return@forEachIndexed
            val name = ep.safeName().orEmpty().ifBlank { "Серия ${index + 1}" }
            val old = byUrl[url]
            if (old == null) {
                toInsert += EpisodeEntity(
                    animeId = animeId,
                    url = url,
                    name = name,
                    episodeNumber = ep.episode_number,
                    dateUpload = ep.date_upload,
                    scanlator = ep.scanlator,
                    summary = ep.summary,
                    previewUrl = ep.preview_url,
                    filler = ep.fillermark,
                    sourceOrder = index,
                    dateFetch = fetchedAt,
                )
            } else {
                val updated = old.copy(
                    name = name,
                    episodeNumber = ep.episode_number,
                    dateUpload = ep.date_upload.takeIf { it > 0 } ?: old.dateUpload,
                    scanlator = ep.scanlator,
                    summary = ep.summary,
                    previewUrl = ep.preview_url,
                    filler = ep.fillermark,
                    sourceOrder = index,
                )
                if (updated != old) toUpdate += updated
            }
        }
        if (seenUrls.isEmpty()) return@withTransaction 0
        val removed = existing.filter { it.url !in seenUrls }
        // Carry progress over to re-uploaded episodes with the same number.
        val carried = toInsert.map { new ->
            val match = removed.firstOrNull { it.episodeNumber >= 0 && it.episodeNumber == new.episodeNumber }
            if (match == null) new else new.copy(
                seen = match.seen,
                lastPositionMs = match.lastPositionMs,
                durationMs = match.durationMs,
                lastWatchedAt = match.lastWatchedAt,
                // A re-upload is not a new episode.
                dateFetch = match.dateFetch,
            )
        }
        if (removed.isNotEmpty()) episodeDao.deleteIds(removed.map { it.id })
        if (toUpdate.isNotEmpty()) episodeDao.updateAll(toUpdate)
        if (carried.isNotEmpty()) episodeDao.insertAll(carried)
        if (existing.isEmpty()) 0 else carried.count { it.lastWatchedAt == 0L && !it.seen }
    }

    /** Caches one episode reference for Shorts without editing progress, favourites or release dates. */
    suspend fun cacheShortsEpisode(animeId: Long, remote: SEpisode): EpisodeEntity? = db.withTransaction {
        val url = remote.safeUrl() ?: return@withTransaction null
        episodeDao.forAnime(animeId).firstOrNull { it.url == url }?.let { return@withTransaction it }
        val fallback = remote.episode_number.takeIf { it.isFinite() && it >= 0f }
            ?.let { app.hikari.util.episodeNumberText(it) }?.let { "Серия $it" } ?: "Серия"
        val row = EpisodeEntity(
            animeId = animeId, url = url, name = remote.safeName().orEmpty().ifBlank { fallback },
            episodeNumber = remote.episode_number, dateUpload = remote.date_upload, scanlator = remote.scanlator,
            summary = remote.summary, previewUrl = remote.preview_url, filler = remote.fillermark,
        )
        val id = episodeDao.insertAll(listOf(row)).singleOrNull() ?: return@withTransaction null
        if (id > 0) row.copy(id = id) else episodeDao.forAnime(animeId).firstOrNull { it.url == url }
    }

    /** Remembers which source entry provides the episodes of a catalogue entry. */
    suspend fun link(catalogId: Long, sourceAnimeId: Long?) {
        animeDao.setLinked(catalogId, sourceAnimeId)
        // The source entry is this title now: its episodes join the title in the history.
        if (sourceAnimeId != null) animeDao.setCatalog(sourceAnimeId, catalogId)
    }

    /** Stores fresh Shikimori information in a catalogue entry (keeps the user's flags and link). */
    suspend fun applyCatalog(id: Long, info: app.hikari.catalog.CatalogAnime) = animeDao.updateCatalogInfo(
        id = id,
        title = info.title,
        thumbnailUrl = info.posterLarge ?: info.poster,
        description = info.description,
        genre = info.genres.joinToString(", ").ifEmpty { null },
        author = info.studios.joinToString(", ").ifEmpty { null },
        status = info.sAnimeStatus,
        now = System.currentTimeMillis(),
    )

    suspend fun setFavorite(id: Long, favorite: Boolean) {
        db.withTransaction {
            animeDao.setFavorite(id, favorite, if (favorite) System.currentTimeMillis() else 0)
            // A title that left «Избранное» is in no list any more.
            if (!favorite) categoryDao.clearLink(id)
        }
    }

    /**
     * The lists of «Избранное»: the six Shikimori ones first (they are the statuses on the site), then the user's
     * own. Missing Shikimori lists are added, so this is safe to call any time.
     */
    suspend fun ensureCategories(): List<CategoryEntity> = db.withTransaction {
        val current = categoryDao.all()
        val have = current.mapNotNull { it.status }.toSet()
        val missing = ShikimoriLists.ALL.filter { it.key !in have }
        if (missing.isNotEmpty()) {
            if (have.isEmpty()) {
                // First start: the site's lists go on top, own lists (from a backup) after them.
                current.sortedBy { it.position }.forEachIndexed { i, cat ->
                    categoryDao.setPosition(cat.id, ShikimoriLists.ALL.size + i)
                }
                categoryDao.insertAll(ShikimoriLists.ALL.mapIndexed { i, st -> CategoryEntity(name = st.title, position = i, status = st.key) })
            } else {
                val start = categoryDao.maxPosition() + 1
                categoryDao.insertAll(missing.mapIndexed { i, st -> CategoryEntity(name = st.title, position = start + i, status = st.key) })
            }
        }
        categoryDao.all()
    }

    /** A new own list at the end; returns its id. [remoteId] — the list on the site it mirrors. */
    suspend fun createCategory(name: String, remoteId: Long? = null): Long {
        val clean = name.trim().take(LIST_NAME_MAX)
        require(clean.isNotEmpty()) { "пустое название" }
        return db.withTransaction {
            categoryDao.insert(CategoryEntity(name = clean, position = categoryDao.maxPosition() + 1, remoteId = remoteId))
        }
    }

    /** Only own lists can be renamed or deleted: the Shikimori ones mirror the site. */
    suspend fun renameCategory(id: Long, name: String) {
        val clean = name.trim().take(LIST_NAME_MAX)
        if (clean.isNotEmpty()) categoryDao.renameOwn(id, clean)
    }

    /** The titles of a deleted list stay in «Избранное», just without a list. */
    suspend fun deleteCategory(id: Long) = categoryDao.deleteOwn(id)

    suspend fun reorderCategories(ids: List<Long>) = categoryDao.reorder(ids)

    /**
     * Puts the title into a list (null — «Без списка»), adding it to «Избранное» when needed. [dirty] — the change
     * still has to go to Shikimori; changes that came from the site are clean.
     */
    suspend fun putInList(animeId: Long, categoryId: Long?, dirty: Boolean = true) {
        db.withTransaction {
            val anime = animeDao.get(animeId) ?: return@withTransaction
            if (!anime.favorite) animeDao.setFavorite(animeId, true, System.currentTimeMillis())
            if (categoryId == null) {
                categoryDao.clearLink(animeId)
            } else {
                categoryDao.setLink(AnimeCategoryEntity(animeId = animeId, categoryId = categoryId, dirty = dirty))
            }
        }
    }

    suspend fun setSeen(ids: List<Long>, seen: Boolean) = episodeDao.setSeen(ids, seen)

    suspend fun saveProgress(episodeId: Long, positionMs: Long, durationMs: Long, markSeen: Boolean) =
        episodeDao.updateProgress(episodeId, positionMs, durationMs, System.currentTimeMillis(), markSeen)
}

fun SAnime.safeUrl(): String? = runCatching { url }.getOrNull()?.takeIf { it.isNotEmpty() }
fun SAnime.safeTitle(): String? = runCatching { title }.getOrNull()
fun SAnime.fetchTypeInt(): Int = runCatching {
    if (fetch_type == FetchType.Seasons) AnimeEntity.FETCH_SEASONS else AnimeEntity.FETCH_EPISODES
}.getOrDefault(AnimeEntity.FETCH_EPISODES)

fun SEpisode.safeUrl(): String? = runCatching { url }.getOrNull()?.takeIf { it.isNotEmpty() }
fun SEpisode.safeName(): String? = runCatching { name }.getOrNull()

fun AnimeEntity.toSAnime(): SAnime = SAnime.create().also {
    it.url = url
    it.title = title
    it.thumbnail_url = thumbnailUrl
    it.background_url = backgroundUrl
    it.description = description
    it.genre = genre
    it.author = author
    it.artist = artist
    it.status = status
    it.fetch_type = if (fetchType == AnimeEntity.FETCH_SEASONS) FetchType.Seasons else FetchType.Episodes
    it.initialized = initialized
}

fun EpisodeEntity.toSEpisode(): SEpisode = SEpisode.create().also {
    it.url = url
    it.name = name
    it.episode_number = episodeNumber
    it.date_upload = dateUpload
    it.scanlator = scanlator
    it.summary = summary
    it.preview_url = previewUrl
    it.fillermark = filler
}

/** Natural watching order: by episode number when available, otherwise reversed source order. */
fun List<EpisodeEntity>.sortedForWatching(): List<EpisodeEntity> {
    val numbered = count { it.episodeNumber >= 0 }
    return if (isNotEmpty() && numbered * 2 >= size) {
        sortedWith(compareBy<EpisodeEntity> { if (it.episodeNumber < 0) Float.MAX_VALUE else it.episodeNumber }.thenByDescending { it.sourceOrder })
    } else {
        sortedByDescending { it.sourceOrder }
    }
}
