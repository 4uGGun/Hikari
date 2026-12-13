package app.hikari.sources

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse

import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class HikariSourceSettingsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun externalTorrentScriptRegistersExactlyOneSourceAfterRestart() = runBlocking {
        val dir = folder.newFolder()
        val manager = HikariSourceManager(dir, this).also { it.init() }
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(
                """{"id":"org.example.torrents","name":"Fixture","version":1,"apiVersion":2,"language":"ru","torrents":true}"""
                    .toByteArray(),
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("index.js"))
            zip.write("Hikari.register({ search() {}, details() {}, episodes() {}, streams() {} });".toByteArray())
            zip.closeEntry()
        }
        val manifest = manager.install(manager.prepare { buffer.toByteArray().inputStream() })
        val first = manager.sources.value.single()
        assertEquals(manifest.sourceId, first.id)
        assertEquals(true, first.usesTorrents)

        val restarted = HikariSourceManager(dir, this).also { it.init() }
        restarted.awaitReady()
        assertEquals(first.id, restarted.sources.value.single().id)
        restarted.setEnabled(first.id, false)
        assertFalse(restarted.installed.value.single().enabled)
        assertEquals(emptyList<Any>(), restarted.sources.value)
    }

    @Test
    fun savesOverridesPerSourceAndRestoresThemAfterRestart() = runBlocking {
        val dir = folder.newFolder()
        val manager = HikariSourceManager(dir, this).also { it.init() }
        val first = manager.install(manager.prepare { source("org.example.first", 1).inputStream() })
        val second = manager.install(manager.prepare { source("org.example.second", 1).inputStream() })
        val flag = JsonPrimitive(true)

        manager.setSetting(first.sourceId, "flag", flag)
        assertEquals(flag, manager.installed.value.first { it.manifest == first }.settings["flag"])
        assertEquals(JsonPrimitive(false), manager.installed.value.first { it.manifest == second }.settings["flag"])

        val restarted = HikariSourceManager(dir, this).also { it.init() }
        restarted.awaitReady()
        assertEquals(flag, restarted.installed.value.first { it.manifest == first }.settings["flag"])

        val next = restarted.install(restarted.prepare { source("org.example.first", 2).inputStream() })
        assertEquals(flag, restarted.installed.value.first { it.manifest == next }.settings["flag"])
        restarted.remove(first.sourceId)
        val again = restarted.install(restarted.prepare { source("org.example.first", 2).inputStream() })
        assertEquals(JsonPrimitive(false), restarted.installed.value.first { it.manifest == again }.settings["flag"])
    }

    @Test
    fun invalidOverridesDoNotReplaceSavedValues() = runBlocking {
        val manager = HikariSourceManager(folder.newFolder(), this).also { it.init() }
        val manifest = manager.install(manager.prepare { source("org.example.first", 1).inputStream() })
        assertThrows(HikariPackageException::class.java) {
            runBlocking { manager.setSetting(manifest.sourceId, "flag", JsonPrimitive("true")) }
        }
        assertEquals(JsonObject(mapOf("flag" to JsonPrimitive(false))), manager.installed.value.single().settings)
    }

    private fun source(id: String, version: Int): ByteArray {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write("""{"id":"$id","name":"Demo","version":$version,"apiVersion":1,"language":"ru","settings":[{"key":"flag","type":"switch","label":"Flag","default":false}]}""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("index.js"))
            zip.write("Hikari.register({ search() {}, details() {}, episodes() {}, streams() {} });".toByteArray())
            zip.closeEntry()
        }
        return buffer.toByteArray()
    }
}