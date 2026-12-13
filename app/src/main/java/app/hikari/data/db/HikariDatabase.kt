package app.hikari.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [AnimeEntity::class, EpisodeEntity::class, RepoEntity::class, CategoryEntity::class, AnimeCategoryEntity::class],
    version = 6,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3, spec = HikariDatabase.CatalogOwners::class),
        AutoMigration(from = 3, to = 4, spec = HikariDatabase.FreshUpdates::class),
        AutoMigration(from = 4, to = 5),
        AutoMigration(from = 5, to = 6),
    ],
)
abstract class HikariDatabase : RoomDatabase() {
    abstract fun animeDao(): AnimeDao
    abstract fun episodeDao(): EpisodeDao
    abstract fun repoDao(): RepoDao
    abstract fun categoryDao(): CategoryDao

    /** Source entries already chosen on a Shikimori page belong to that page. */
    class CatalogOwners : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "UPDATE anime SET catalogId = (SELECT c.id FROM anime c WHERE c.linkedAnimeId = anime.id ORDER BY c.favorite DESC LIMIT 1) " +
                    "WHERE catalogId IS NULL",
            )
        }
    }

    /**
     * «Уведомления» show episodes found after a title was added; older versions dated every loaded episode,
     * so the dates start over and only episodes found from now on count as new.
     */
    class FreshUpdates : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) {
            db.execSQL("UPDATE episodes SET dateFetch = 0")
        }
    }

    companion object {
        fun build(context: Context): HikariDatabase =
            Room.databaseBuilder(context, HikariDatabase::class.java, "hikari.db").build()

        fun inMemory(context: Context): HikariDatabase =
            Room.inMemoryDatabaseBuilder(context, HikariDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }
}
