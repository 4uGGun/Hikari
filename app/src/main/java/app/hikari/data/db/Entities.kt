package app.hikari.data.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "anime",
    indices = [Index(value = ["source", "url"], unique = true), Index("favorite"), Index("catalogId")],
)
data class AnimeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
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
    /** 0 = seasons, 1 = episodes */
    val fetchType: Int = FETCH_EPISODES,
    val favorite: Boolean = false,
    val initialized: Boolean = false,
    val dateAdded: Long = 0,
    val lastUpdate: Long = 0,
    val sortDescending: Boolean = false,
    /**
     * For Shikimori catalogue entries: the source entry the user chose to watch this title from.
     * Its episodes are shown on the catalogue page.
     */
    val linkedAnimeId: Long? = null,
    /**
     * For source entries: the Shikimori entry this title is. Episodes watched in different sources
     * then make one title in the history.
     */
    val catalogId: Long? = null,
    /** When this source entry was looked up in Shikimori without a match (0 — not yet). */
    @ColumnInfo(defaultValue = "0") val catalogCheckedAt: Long = 0,
    /**
     * For source entries: the server and the video (usually a dub) the title was watched with. The next
     * episodes start with the same one when the source has it.
     */
    val preferredHoster: String? = null,
    val preferredVideo: String? = null,
    /**
     * The dub in a file of its own a torrent was watched with («RUS Sound · AniLibria»): the next episodes of the
     * title start with the same one when their torrent has it.
     */
    val preferredDub: String? = null,
) {
    companion object {
        const val FETCH_SEASONS = 0
        const val FETCH_EPISODES = 1
    }
}

fun AnimeEntity.genreList(): List<String> =
    genre?.split(',', ';')?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct().orEmpty()

@Entity(
    tableName = "episodes",
    foreignKeys = [
        ForeignKey(
            entity = AnimeEntity::class,
            parentColumns = ["id"],
            childColumns = ["animeId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("animeId"), Index(value = ["animeId", "url"], unique = true), Index("lastWatchedAt")],
)
data class EpisodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val animeId: Long,
    val url: String,
    val name: String,
    val episodeNumber: Float = -1f,
    val dateUpload: Long = 0,
    val scanlator: String? = null,
    val summary: String? = null,
    val previewUrl: String? = null,
    val filler: Boolean = false,
    val sourceOrder: Int = 0,
    val seen: Boolean = false,
    val lastPositionMs: Long = 0,
    val durationMs: Long = 0,
    val lastWatchedAt: Long = 0,
    val dateFetch: Long = 0,
) {
    val progress: Float
        get() = if (durationMs > 0) (lastPositionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

@Entity(tableName = "repos")
data class RepoEntity(
    @PrimaryKey val baseUrl: String,
    val name: String,
    val shortName: String? = null,
    val website: String = "",
    val fingerprint: String = "",
)

/** An entry without its details: for telling which Shikimori titles are in the library. */
data class AnimeRef(
    val id: Long,
    val source: Long,
    val url: String,
    val catalogId: Long?,
    val favorite: Boolean,
)

data class LibraryItem(
    @Embedded val anime: AnimeEntity,
    val unseen: Int,
    val total: Int,
    val lastWatched: Long,
)

/** A watched episode with its source entry and the title it belongs to (its Shikimori entry, if known). */
data class HistoryRow(
    @Embedded val episode: EpisodeEntity,
    val entryTitle: String,
    val entryCover: String?,
    val entrySource: Long,
    /** The page to open: the Shikimori entry of the title, or the source entry itself. */
    val ownerId: Long,
    val ownerTitle: String,
    val ownerCover: String?,
    val ownerSource: Long,
    /** The title is in the favourites. */
    val ownerFavorite: Boolean = false,
)

/** A new episode of a favourite: it appeared after the title was added to the favourites. */
data class UpdateRow(
    @Embedded val episode: EpisodeEntity,
    val entrySource: Long,
    /** The favourite: the Shikimori entry watched through this source entry, or the source entry itself. */
    val ownerId: Long,
    val ownerTitle: String,
    val ownerCover: String?,
    val ownerSource: Long,
)

/** A dated episode of a favourite's source entry, for the release calendar. */
data class ReleaseRow(
    @Embedded val episode: EpisodeEntity,
    val entrySource: Long,
    /** What the source says of the title: ongoing, finished… */
    val entryStatus: Int,
    /** The favourite: the Shikimori entry watched through this source entry, or the source entry itself. */
    val ownerId: Long,
    val ownerTitle: String,
    val ownerCover: String?,
    val ownerSource: Long,
)

/** How many episodes a source entry has and which of them are watched. */
data class EntryStats(
    val animeId: Long,
    val total: Int,
    val seen: Int,
    /** Numbers of the watched episodes, comma-separated ("1.0,2.0"). */
    val seenNumbers: String?,
)

data class HistoryItem(
    @Embedded val episode: EpisodeEntity,
    val animeTitle: String,
    val animeCover: String?,
    val animeSource: Long,
    /** The page to open: the catalogue entry that links to this source entry, or the entry itself. */
    val ownerId: Long = episode.animeId,
)
