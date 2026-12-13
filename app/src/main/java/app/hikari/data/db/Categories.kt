package app.hikari.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * A list of «Избранное». [status] — the Shikimori list it mirrors (planned, watching…); null — the user's own list.
 * [remoteId] — the id of an own list on shikimori.rip (kept for when the site lets apps create lists).
 */
@Entity(tableName = "categories", indices = [Index(value = ["status"], unique = true)])
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val position: Int = 0,
    val status: String? = null,
    val remoteId: Long? = null,
) {
    val own: Boolean get() = status == null
}

/** The list a favourite is in — one per title, like on Shikimori. [dirty] — not sent to Shikimori yet. */
@Entity(
    tableName = "anime_categories",
    foreignKeys = [
        ForeignKey(
            entity = AnimeEntity::class,
            parentColumns = ["id"],
            childColumns = ["animeId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("categoryId")],
)
data class AnimeCategoryEntity(
    @PrimaryKey val animeId: Long,
    val categoryId: Long,
    @ColumnInfo(defaultValue = "0") val dirty: Boolean = false,
)

@Dao
abstract class CategoryDao {
    @Query("SELECT * FROM categories ORDER BY position, id")
    abstract fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY position, id")
    abstract suspend fun all(): List<CategoryEntity>

    @Query("SELECT * FROM categories WHERE id = :id")
    abstract suspend fun get(id: Long): CategoryEntity?

    @Insert
    abstract suspend fun insert(category: CategoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertAll(categories: List<CategoryEntity>): List<Long>

    /** Shikimori lists keep the names of the site. */
    @Query("UPDATE categories SET name = :name WHERE id = :id AND status IS NULL")
    abstract suspend fun renameOwn(id: Long, name: String)

    @Query("UPDATE categories SET position = :position WHERE id = :id")
    abstract suspend fun setPosition(id: Long, position: Int)

    /** Only own lists can be deleted; their titles stay in «Избранное» without a list. */
    @Query("DELETE FROM categories WHERE id = :id AND status IS NULL")
    abstract suspend fun deleteOwn(id: Long)

    @Query("SELECT IFNULL(MAX(position), -1) FROM categories")
    abstract suspend fun maxPosition(): Int

    @Query("SELECT * FROM anime_categories")
    abstract fun observeLinks(): Flow<List<AnimeCategoryEntity>>

    @Query("SELECT * FROM anime_categories")
    abstract suspend fun links(): List<AnimeCategoryEntity>

    @Query("SELECT * FROM anime_categories WHERE animeId = :animeId")
    abstract suspend fun linkOf(animeId: Long): AnimeCategoryEntity?

    @Query("SELECT * FROM anime_categories WHERE animeId = :animeId")
    abstract fun observeLink(animeId: Long): Flow<AnimeCategoryEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun setLink(link: AnimeCategoryEntity)

    @Query("DELETE FROM anime_categories WHERE animeId = :animeId")
    abstract suspend fun clearLink(animeId: Long)

    /** Only when the title is still in that list (it may have moved again meanwhile). */
    @Query("UPDATE anime_categories SET dirty = 0 WHERE animeId = :animeId AND categoryId = :categoryId")
    abstract suspend fun markClean(animeId: Long, categoryId: Long)

    @Query("UPDATE categories SET remoteId = :remoteId WHERE id = :id")
    abstract suspend fun setRemoteId(id: Long, remoteId: Long?)

    @Transaction
    open suspend fun reorder(ids: List<Long>) {
        ids.forEachIndexed { i, id -> setPosition(id, i) }
    }
}
