package app.hikari.updates

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class HikariReleaseTest {
    @get:Rule val folder = TemporaryFolder()
    private val data = ByteArray(120000) { it.toByte() }
    private val hash = MessageDigest.getInstance("SHA-256").digest(data).toHexString()
    private val json = """{"tag_name":"v1.22.0","draft":false,"prerelease":false,"assets":[
        {"name":"extra.txt"},{"name":"Hikari-1.22.0-42.apk","digest":"sha256:$hash","size":120000}]}"""

    @Test fun onlyNewerStableVersions() {
        assertNull(parseRelease(json, 42))
        assertNull(parseRelease(json, 43))
        val release = requireNotNull(parseRelease(json, 41))
        assertEquals("https://github.com/4uGGun/Hikari/releases/download/v1.22.0/Hikari-1.22.0-42.apk", release.url)
        for (bad in listOf("false" to "true", "v1.22" to "v1.21", "sha256:" to "", "120000" to "987654321",
            "Hikari-" to "debug-", "extra.txt" to "Hikari-1.22.0-43.apk")) {
            assertTrue(runCatching { parseRelease(json.replace(bad.first, bad.second), 41) }.isFailure)
        }
    }

    @Test fun githubResponsesAreNotAllConnectionErrors() {
        fun check(status: Int, body: String = "") = latestRelease(OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals("https://api.github.com/repos/4uGGun/Hikari/releases/latest", chain.request().url.toString())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status)
                .message("test").body(body.toResponseBody()).build()
        }.build(), 41)
        assertEquals(42L, check(200, json)?.code)
        for (code in listOf(404, 403, 429, 503)) {
            val error = assertThrows(ReleaseHttpException::class.java) { check(code) }
            assertEquals(code, error.status)
            assertNotEquals(releaseCheckMessage(IOException()), releaseCheckMessage(error))
        }
        val invalid = assertThrows(IllegalArgumentException::class.java) { check(200, "<html>") }
        assertNotEquals(releaseCheckMessage(IOException()), releaseCheckMessage(invalid))
    }

    @Test fun onlySamePackageAndSignersCanUpdate() {
        val release = requireNotNull(parseRelease(json, 41))
        fun accepts(pkg: String = "app.hikari", version: String = "1.22.0", code: Long = 42L,
                    signatures: Set<String>? = setOf("original"), installed: Long = 41L) =
            release.accepts("app.hikari", installed, setOf("original"), pkg, version, code, signatures)
        assertTrue(accepts())
        assertFalse(accepts(pkg = "app.hikari.debug"))
        assertFalse(accepts(version = "1.22.1"))
        assertFalse(accepts(code = 43))
        assertFalse(accepts(installed = 42))
        assertFalse(accepts(signatures = null))
        assertFalse(accepts(signatures = setOf("other")))
        assertFalse(accepts(signatures = setOf("original", "other")))
    }

    @Test fun invalidOrInterruptedDownloadsAreDiscarded() = runBlocking {
        val release = requireNotNull(parseRelease(json, 41))
        val file = File(folder.root, release.name)
        var percent = 0
        release.save(data.inputStream(), file) { percent = it }
        assertArrayEquals(data, file.readBytes())
        assertEquals(100, percent)
        for (bad in listOf(ByteArray(data.size), data.copyOf(17), data.copyOf(data.size + 1))) {
            assertTrue(runCatching { release.save(bad.inputStream(), file) {} }.isFailure)
            assertFalse(file.exists())
        }
    }
}
