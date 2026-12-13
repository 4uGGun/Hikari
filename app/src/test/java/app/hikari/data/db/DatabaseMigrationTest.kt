package app.hikari.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * Databases of older versions open in the current one with their data. Room runs the migrations and then
 * checks the result against the current schema (it throws if they differ). The old databases are built from
 * the schemas exported to app/schemas — the same files the auto-migrations are generated from.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class DatabaseMigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-test.db"

    @Before
    fun cleanBefore() {
        context.deleteDatabase(name)
    }

    @After
    fun cleanAfter() {
        context.deleteDatabase(name)
    }

    @Test
    fun everyOldVersionOpens() {
        for (version in 1..5) {
            createAt(version) {}
            open { db -> db.query("SELECT COUNT(*) FROM anime").use { assertTrue(it.moveToFirst()) } }
            context.deleteDatabase(name)
        }
    }

    @Test
    fun version1KeepsTitlesAndWatchProgress() {
        createAt(1) { db ->
            db.execSQL("$ANIME_V1 VALUES (1, 10, '/a', 'Title', 0, 0, 1, 1, 100, 200, 0)")
            db.execSQL("$EPISODE VALUES (1, 1, '/a/1', 'Episode 1', 1.0, 0, 0, 0, 1, 5000, 24000, 300, 123)")
        }
        open { db ->
            db.query("SELECT title, favorite, catalogCheckedAt, linkedAnimeId, catalogId FROM anime WHERE id = 1").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Title", c.getString(0))
                assertEquals(1, c.getInt(1))
                assertEquals(0L, c.getLong(2))
                assertTrue(c.isNull(3))
                assertTrue(c.isNull(4))
            }
            db.query("SELECT seen, lastPositionMs, durationMs, dateFetch FROM episodes WHERE id = 1").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
                assertEquals(5000L, c.getLong(1))
                assertEquals(24000L, c.getLong(2))
                // 3 → 4 starts the dates of «new» episodes over.
                assertEquals(0L, c.getLong(3))
            }
        }
    }

    @Test
    fun version2LinksFillCatalogIds() {
        createAt(2) { db ->
            db.execSQL("$ANIME_V2 VALUES (1, 0, '/catalog/1', 'Catalog page', 0, 0, 0, 1, 100, 200, 0, NULL)")
            db.execSQL("$ANIME_V2 VALUES (2, 10, '/a', 'Entry', 0, 0, 0, 1, 100, 200, 0, 1)")
            db.execSQL("$ANIME_V2 VALUES (3, 11, '/b', 'Favorite entry', 0, 0, 1, 1, 100, 200, 0, 1)")
        }
        open { db ->
            // CatalogOwners (2 → 3): the row the entries link to gets the favorite one of them.
            db.query("SELECT id, catalogId FROM anime ORDER BY id").use { c ->
                assertTrue(c.moveToNext())
                assertEquals(3L, c.getLong(1))
                assertTrue(c.moveToNext())
                assertTrue(c.isNull(1))
                assertTrue(c.moveToNext())
                assertTrue(c.isNull(1))
            }
        }
    }

    @Test
    fun version5KeepsTheChosenVideoAndHasNoDubYet() {
        createAt(5) { db ->
            db.execSQL("$ANIME_V5 VALUES (1, 10, '/a', 'Title', 0, 0, 1, 1, 100, 200, 0, 'Kodik', 'AniLibria 1080p')")
        }
        open { db ->
            db.query("SELECT title, preferredHoster, preferredVideo, preferredDub FROM anime WHERE id = 1").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Title", c.getString(0))
                assertEquals("Kodik", c.getString(1))
                assertEquals("AniLibria 1080p", c.getString(2))
                // 5 → 6 adds the dub of a torrent: the titles already there have none chosen.
                assertTrue(c.isNull(3))
            }
        }
    }

    /** Builds the database file exactly as version [version] of the app left it. */
    private fun createAt(version: Int, fill: (SQLiteDatabase) -> Unit) {
        val schema = Json.parseToJsonElement(schemaFile(version).readText()).jsonObject.getValue("database").jsonObject
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            for (entity in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
                val table = entity.getValue("tableName").jsonPrimitive.content
                db.execSQL(entity.sql(table))
                entity["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject.sql(table)) }
            }
            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            fill(db)
            db.version = version
        } finally {
            db.close()
        }
    }

    /** Opens the file with the app's database, as an update of the app would. */
    private fun open(check: (SupportSQLiteDatabase) -> Unit) {
        val room = Room.databaseBuilder(context, HikariDatabase::class.java, name).allowMainThreadQueries().build()
        try {
            check(room.openHelper.writableDatabase)
        } finally {
            room.close()
        }
    }

    private fun JsonObject.sql(table: String): String =
        getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)

    private fun schemaFile(version: Int): File {
        val path = "schemas/app.hikari.data.db.HikariDatabase/$version.json"
        return listOf(File(path), File("app/$path")).firstOrNull { it.exists() }
            ?: error("No exported schema $path (working directory ${File(".").absolutePath})")
    }

    private companion object {
        const val ANIME_V1 = "INSERT INTO anime (id, source, url, title, status, fetchType, favorite, initialized, " +
            "dateAdded, lastUpdate, sortDescending)"
        const val ANIME_V2 = "INSERT INTO anime (id, source, url, title, status, fetchType, favorite, initialized, " +
            "dateAdded, lastUpdate, sortDescending, linkedAnimeId)"
        const val ANIME_V5 = "INSERT INTO anime (id, source, url, title, status, fetchType, favorite, initialized, " +
            "dateAdded, lastUpdate, sortDescending, preferredHoster, preferredVideo)"
        const val EPISODE = "INSERT INTO episodes (id, animeId, url, name, episodeNumber, dateUpload, filler, sourceOrder, " +
            "seen, lastPositionMs, durationMs, lastWatchedAt, dateFetch)"
    }
}
