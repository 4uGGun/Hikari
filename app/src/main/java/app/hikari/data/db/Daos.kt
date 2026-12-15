package app.hikari.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface AnimeDao {
    @Query("SELECT * FROM anime WHERE id = :id")
    suspend fun get(id: Long): AnimeEntity?

    @Query("SELECT * FROM anime WHERE id = :id")
    fun observe(id: Long): Flow<AnimeEntity?>

    /** Local options already found by «Где смотреть» for this exact catalogue entry. */
    @Query("SELECT * FROM anime WHERE catalogId = :catalogId")
    suspend fun forCatalog(catalogId: Long): List<AnimeEntity>

    @Query("SELECT * FROM anime WHERE source = :source AND url = :url LIMIT 1")
    suspend fun find(source: Long, url: String): AnimeEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(anime: AnimeEntity): Long

    @Update
    suspend fun update(anime: AnimeEntity)

    @Query("UPDATE anime SET favorite = :favorite, dateAdded = :dateAdded WHERE id = :id")
    suspend fun setFavorite(id: Long, favorite: Boolean, dateAdded: Long)

    @Query("UPDATE anime SET sortDescending = :desc WHERE id = :id")
    suspend fun setSortDescending(id: Long, desc: Boolean)

    @Query("UPDATE anime SET linkedAnimeId = :linked WHERE id = :id")
    suspend fun setLinked(id: Long, linked: Long?)

    /** The catalogue entry that uses [animeId] as its source entry, if any. */
    @Query("SELECT * FROM anime WHERE linkedAnimeId = :animeId ORDER BY favorite DESC LIMIT 1")
    suspend fun linkedFrom(animeId: Long): AnimeEntity?

    @Query(
        """
        UPDATE anime SET title = :title, thumbnailUrl = IFNULL(:thumbnailUrl, thumbnailUrl), description = :description,
            genre = :genre, author = :author, status = :status, initialized = 1, lastUpdate = :now
        WHERE id = :id
        """,
    )
    suspend fun updateCatalogInfo(
        id: Long,
        title: String,
        thumbnailUrl: String?,
        description: String?,
        genre: String?,
        author: String?,
        status: Int,
        now: Long,
    )

    @Query("UPDATE anime SET catalogId = :catalogId WHERE id = :id")
    suspend fun setCatalog(id: Long, catalogId: Long?)

    /** Marks [id] as a part of the Shikimori entry [catalogId] unless it already belongs to one. */
    @Query("UPDATE anime SET catalogId = :catalogId WHERE id = :id AND catalogId IS NULL")
    suspend fun setCatalogIfMissing(id: Long, catalogId: Long)

    @Query("UPDATE anime SET catalogCheckedAt = :at WHERE id = :id")
    suspend fun setCatalogChecked(id: Long, at: Long)

    @Query("UPDATE anime SET preferredHoster = :hoster, preferredVideo = :video WHERE id = :id")
    suspend fun setPreferredVideo(id: Long, hoster: String?, video: String?)

    /** The dub in a file of its own the title is watched with; null — the video's own tracks. */
    @Query("UPDATE anime SET preferredDub = :dub WHERE id = :id")
    suspend fun setPreferredDub(id: Long, dub: String?)

    @Query("SELECT url FROM anime WHERE source = :source AND favorite = 1")
    fun observeFavoriteUrls(source: Long): Flow<List<String>>

    /** Episodes of catalogue entries live in their linked source entry. */
    @Query(
        """
        SELECT a.*,
            (SELECT COUNT(*) FROM episodes e WHERE e.animeId = IFNULL(a.linkedAnimeId, a.id) AND e.seen = 0) AS unseen,
            (SELECT COUNT(*) FROM episodes e WHERE e.animeId = IFNULL(a.linkedAnimeId, a.id)) AS total,
            (SELECT IFNULL(MAX(e.lastWatchedAt), 0) FROM episodes e WHERE e.animeId = IFNULL(a.linkedAnimeId, a.id)) AS lastWatched
        FROM anime a WHERE a.favorite = 1
        """,
    )
    fun observeLibrary(): Flow<List<LibraryItem>>

    @Query("SELECT * FROM anime WHERE favorite = 1")
    suspend fun favorites(): List<AnimeEntity>

    /** What the library filters of «Главная» need of every entry: which Shikimori title it is and if it is a favourite. */
    @Query("SELECT id, source, url, catalogId, favorite FROM anime")
    fun observeRefs(): Flow<List<AnimeRef>>

    @Query("SELECT * FROM anime")
    suspend fun all(): List<AnimeEntity>

    @Query("SELECT COUNT(*) FROM anime WHERE favorite = 1")
    fun observeFavoriteCount(): Flow<Int>

    @Query(
        """
        DELETE FROM anime WHERE favorite = 0
        AND id NOT IN (SELECT DISTINCT animeId FROM episodes WHERE lastWatchedAt > 0)
        AND IFNULL(linkedAnimeId, -1) NOT IN (SELECT DISTINCT animeId FROM episodes WHERE lastWatchedAt > 0)
        AND id NOT IN (SELECT linkedAnimeId FROM anime WHERE linkedAnimeId IS NOT NULL)
        AND id NOT IN (
            SELECT a2.catalogId FROM anime a2 WHERE a2.catalogId IS NOT NULL
            AND a2.id IN (SELECT DISTINCT animeId FROM episodes WHERE lastWatchedAt > 0)
        )
        """,
    )
    suspend fun deleteUnused(): Int
}

@Dao
interface EpisodeDao {
    @Query("SELECT * FROM episodes")
    suspend fun all(): List<EpisodeEntity>

    @Query("SELECT * FROM episodes WHERE animeId = :animeId")
    fun observeForAnime(animeId: Long): Flow<List<EpisodeEntity>>

    @Query("SELECT * FROM episodes WHERE animeId = :animeId")
    suspend fun forAnime(animeId: Long): List<EpisodeEntity>

    /** Episodes with any progress: seen, started or in the history. */
    @Query("SELECT * FROM episodes WHERE seen = 1 OR lastWatchedAt > 0 OR lastPositionMs > 0")
    suspend fun withProgress(): List<EpisodeEntity>

    @Query("SELECT * FROM episodes WHERE id = :id")
    suspend fun get(id: Long): EpisodeEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(list: List<EpisodeEntity>): List<Long>

    @Update
    suspend fun updateAll(list: List<EpisodeEntity>)

    @Query("DELETE FROM episodes WHERE id IN (:ids)")
    suspend fun deleteIds(ids: List<Long>)

    @Query(
        """
        UPDATE episodes SET lastPositionMs = :positionMs, durationMs = :durationMs,
            lastWatchedAt = :watchedAt, seen = CASE WHEN :seen THEN 1 ELSE seen END
        WHERE id = :id
        """,
    )
    suspend fun updateProgress(id: Long, positionMs: Long, durationMs: Long, watchedAt: Long, seen: Boolean)

    @Query(
        """
        UPDATE episodes SET seen = :seen,
            lastPositionMs = CASE WHEN :seen THEN 0 ELSE lastPositionMs END
        WHERE id IN (:ids)
        """,
    )
    suspend fun setSeen(ids: List<Long>, seen: Boolean)

    // Episodes of a source entry chosen on a Shikimori page are shown with the catalogue title and poster.
    @Query(
        """
        SELECT e.*, IFNULL(c.title, a.title) AS animeTitle, IFNULL(c.thumbnailUrl, a.thumbnailUrl) AS animeCover,
            IFNULL(c.source, a.source) AS animeSource, IFNULL(c.id, a.id) AS ownerId
        FROM episodes e JOIN anime a ON a.id = e.animeId
        LEFT JOIN anime c ON c.id = (SELECT c2.id FROM anime c2 WHERE c2.linkedAnimeId = a.id ORDER BY c2.favorite DESC LIMIT 1)
        WHERE e.lastWatchedAt > 0 ORDER BY e.lastWatchedAt DESC LIMIT :limit
        """,
    )
    fun observeHistory(limit: Int): Flow<List<HistoryItem>>

    @Query(
        """
        SELECT e.*, IFNULL(c.title, a.title) AS animeTitle, IFNULL(c.thumbnailUrl, a.thumbnailUrl) AS animeCover,
            IFNULL(c.source, a.source) AS animeSource, IFNULL(c.id, a.id) AS ownerId
        FROM episodes e JOIN anime a ON a.id = e.animeId
        LEFT JOIN anime c ON c.id = (SELECT c2.id FROM anime c2 WHERE c2.linkedAnimeId = a.id ORDER BY c2.favorite DESC LIMIT 1)
        WHERE e.lastWatchedAt > 0
            AND e.lastWatchedAt = (SELECT MAX(e2.lastWatchedAt) FROM episodes e2 WHERE e2.animeId = e.animeId)
        ORDER BY e.lastWatchedAt DESC LIMIT :limit
        """,
    )
    fun observeContinueWatching(limit: Int): Flow<List<HistoryItem>>

    /**
     * Watched episodes, the newest first, each with the title it belongs to: the Shikimori entry of its
     * source entry (set when it was found or chosen on a Shikimori page, or matched later), else the
     * source entry itself.
     */
    @Query(
        """
        SELECT e.*, a.title AS entryTitle, a.thumbnailUrl AS entryCover, a.source AS entrySource,
            IFNULL(o.id, a.id) AS ownerId, IFNULL(o.title, a.title) AS ownerTitle,
            IFNULL(o.thumbnailUrl, a.thumbnailUrl) AS ownerCover, IFNULL(o.source, a.source) AS ownerSource,
            IFNULL(o.favorite, a.favorite) AS ownerFavorite
        FROM episodes e JOIN anime a ON a.id = e.animeId
        LEFT JOIN anime o ON o.id = IFNULL(
            a.catalogId,
            (SELECT c2.id FROM anime c2 WHERE c2.linkedAnimeId = a.id ORDER BY c2.favorite DESC LIMIT 1)
        )
        WHERE e.lastWatchedAt > 0 ORDER BY e.lastWatchedAt DESC LIMIT :limit
        """,
    )
    fun observeHistoryRows(limit: Int): Flow<List<HistoryRow>>

    /**
     * New episodes of the favourites, the newest first: episodes that came after the title was added
     * (episodes fetched together with the title have no fetch date). A Shikimori favourite gets the new
     * episodes of the source it is watched from.
     */
    @Query(
        """
        SELECT e.*, a.source AS entrySource, f.id AS ownerId, f.title AS ownerTitle,
            f.thumbnailUrl AS ownerCover, f.source AS ownerSource
        FROM episodes e JOIN anime a ON a.id = e.animeId
        JOIN anime f ON f.favorite = 1 AND (f.id = a.id OR f.linkedAnimeId = a.id)
        WHERE e.dateFetch > 0 AND e.dateFetch >= f.dateAdded AND e.dateFetch >= :since
        ORDER BY e.dateFetch DESC, e.episodeNumber DESC LIMIT :limit
        """,
    )
    fun observeUpdates(since: Long, limit: Int): Flow<List<UpdateRow>>

    /**
     * Every episode of the favourites' source entries that has a date (the source's own or when Hikari found it),
     * with the favourite it belongs to: the release calendar of «Новое».
     */
    @Query(
        """
        SELECT e.*, a.source AS entrySource, a.status AS entryStatus, f.id AS ownerId, f.title AS ownerTitle,
            f.thumbnailUrl AS ownerCover, f.source AS ownerSource
        FROM episodes e JOIN anime a ON a.id = e.animeId
        JOIN anime f ON f.favorite = 1 AND (f.id = a.id OR f.linkedAnimeId = a.id)
        WHERE e.dateUpload > 0 OR e.dateFetch > 0
        """,
    )
    fun observeFavoriteReleases(): Flow<List<ReleaseRow>>

    /** How many new episodes of the favourites came after [since]. */
    @Query(
        """
        SELECT COUNT(DISTINCT e.id) FROM episodes e JOIN anime a ON a.id = e.animeId
        JOIN anime f ON f.favorite = 1 AND (f.id = a.id OR f.linkedAnimeId = a.id)
        WHERE e.dateFetch > 0 AND e.dateFetch >= f.dateAdded AND e.dateFetch > :since AND e.seen = 0
        """,
    )
    fun observeUpdatesCount(since: Long): Flow<Int>

    /** Episode counts of every source entry with something in the history. */
    @Query(
        """
        SELECT animeId, COUNT(*) AS total, IFNULL(SUM(seen), 0) AS seen,
            GROUP_CONCAT(CASE WHEN seen = 1 AND episodeNumber >= 0 THEN episodeNumber END) AS seenNumbers
        FROM episodes WHERE animeId IN (SELECT DISTINCT animeId FROM episodes WHERE lastWatchedAt > 0)
        GROUP BY animeId
        """,
    )
    fun observeHistoryStats(): Flow<List<EntryStats>>

    @Query("UPDATE episodes SET lastWatchedAt = 0 WHERE animeId IN (:animeIds)")
    suspend fun removeEntriesFromHistory(animeIds: List<Long>)

    @Query("UPDATE episodes SET lastWatchedAt = 0 WHERE id = :id")
    suspend fun removeFromHistory(id: Long)

    @Query("UPDATE episodes SET lastWatchedAt = 0 WHERE animeId = :animeId")
    suspend fun removeAnimeFromHistory(animeId: Long)

    @Query("UPDATE episodes SET lastWatchedAt = 0")
    suspend fun clearHistory()
}

@Dao
interface RepoDao {
    @Query("SELECT * FROM repos ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<RepoEntity>>

    @Query("SELECT * FROM repos")
    suspend fun getAll(): List<RepoEntity>

    @Upsert
    suspend fun upsert(repo: RepoEntity)

    @Query("DELETE FROM repos WHERE baseUrl = :baseUrl")
    suspend fun delete(baseUrl: String)
}
