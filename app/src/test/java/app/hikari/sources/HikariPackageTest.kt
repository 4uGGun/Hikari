package app.hikari.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class HikariPackageTest {
    @Test
    fun readsExternalTorrentScript() {
        val bytes = zip("manifest.json" to torrentManifest, "index.js" to script)
        val pack = HikariPackage.read(bytes.inputStream())

        assertTrue(pack.manifest.torrents)
        assertEquals("https://example.org/login", pack.manifest.loginUrl)
        assertEquals(script, pack.script)
    }

    @Test
    fun rejectsManifestOnlyPackages() {
        val bytes = zip("manifest.json" to torrentManifest)
        assertThrows(HikariPackageException::class.java) { HikariPackage.read(bytes.inputStream()) }
    }

    @Test
    fun rejectsLegacyProviderAndLoginOnUndeclaredHost() {
        assertThrows(HikariPackageException::class.java) {
            read(torrentManifest.dropLast(1) + ""","provider":"legacy-provider"}""")
        }
        assertThrows(HikariPackageException::class.java) {
            read(torrentManifest.replace("https://example.org/login", "https://other.example/login"))
        }
    }

    @Test
    fun readsVersionedPackageAndKeepsSourceIdAcrossUpdates() {
        val first = read()
        val update = read(manifest = manifest.replace("\"version\":1", "\"version\":2"))
        val other = read(manifest = manifest.replace("org.example.demo", "org.example.other"))

        assertEquals("Демо", first.manifest.name)
        assertEquals(setOf("example.org"), first.manifest.domains.toSet())
        assertEquals(2, update.manifest.version)
        assertEquals(first.manifest.sourceId, update.manifest.sourceId)
        assertNotEquals(first.manifest.sourceId, other.manifest.sourceId)
        assertEquals(script, first.script)
    }

    @Test
    fun reportsUnsupportedApiAndMissingEntry() {
        val apiError = assertThrows(HikariPackageException::class.java) {
            read(manifest = manifest.replace("\"apiVersion\":1", "\"apiVersion\":3"))
        }
        assertTrue(apiError.message.orEmpty().contains("API"))
        assertThrows(HikariPackageException::class.java) {
            HikariPackage.read(zip("manifest.json" to manifest).inputStream())
        }
    }

    @Test
    fun rejectsUnexpectedPathsAndOversizedScript() {
        assertThrows(HikariPackageException::class.java) {
            HikariPackage.read(zip("manifest.json" to manifest, "../index.js" to script).inputStream())
        }
        assertThrows(HikariPackageException::class.java) {
            read(script = " ".repeat(1024 * 1024 + 1))
        }
    }

    @Test
    fun rejectsAmbiguousIdsAndWildcardDomains() {
        assertThrows(HikariPackageException::class.java) {
            read(manifest = manifest.replace("org.example.demo", "../demo"))
        }
        assertThrows(HikariPackageException::class.java) {
            read(manifest = manifest.replace("example.org", "*.example.org"))
        }
    }

    @Test
    fun rejectsSettingsWithInvalidDefaults() {
        val settings = listOf(
            """{"key":"flag","type":"switch","label":"Flag","default":"false"}""",
            """{"key":"mirror","type":"select","label":"Mirror","default":"missing","options":[{"value":"main","label":"Main"}]}""",
            """{"key":"prefix","type":"text","label":"Prefix","default":"too long","maxLength":4}""",
        )
        for (setting in settings) {
            assertThrows(HikariPackageException::class.java) { read(withSettings(setting)) }
        }
    }

    @Test
    fun rejectsDuplicateSettingKeys() {
        val setting = """{"key":"flag","type":"switch","label":"Flag","default":true}"""
        assertThrows(HikariPackageException::class.java) { read(withSettings(setting, setting)) }
    }

    private fun withSettings(vararg settings: String): String =
        manifest.dropLast(1) + ""","settings":[${settings.joinToString()}]}"""

    private fun read(manifest: String = this.manifest, script: String = this.script) =
        HikariPackage.read(zip("manifest.json" to manifest, "index.js" to script).inputStream())

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            entries.forEach { (name, contents) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(contents.toByteArray())
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private val manifest = """{"id":"org.example.demo","name":"Демо","version":1,"apiVersion":1,"language":"ru","domains":["example.org"]}"""
    private val script = "Hikari.register({ search() {}, details() {}, episodes() {}, streams() {} });"
    private val torrentManifest = """{"id":"org.example.torrents","name":"Fixture","version":1,"apiVersion":2,"language":"ru","domains":["example.org"],"torrents":true,"loginUrl":"https://example.org/login"}"""
}