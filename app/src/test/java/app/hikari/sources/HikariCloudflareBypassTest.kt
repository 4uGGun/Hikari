package app.hikari.sources

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HikariCloudflareBypassTest {
    private fun response(code: Int, headers: Map<String, String> = emptyMap(), body: String = ""): Response =
        Response.Builder()
            .request(Request.Builder().url("https://example.com/").build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("")
            .body(body.toResponseBody("text/html".toMediaType()))
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .build()

    @Test
    fun `rejected clearance is not success`() {
        assertFalse(HikariCloudflareSolver.hasFreshClearance("old", "old"))
        assertFalse(HikariCloudflareSolver.hasFreshClearance("old", null))
        assertFalse(HikariCloudflareSolver.hasFreshClearance(null, ""))
        assertTrue(HikariCloudflareSolver.hasFreshClearance("old", "new"))
        assertTrue(HikariCloudflareSolver.hasFreshClearance(null, "new"))
    }

    @Test
    fun `cf-mitigated challenge is detected`() {
        response(403, mapOf("Server" to "cloudflare", "cf-mitigated" to "challenge")).use {
            assertTrue(HikariCloudflareBypass.isChallenge(it))
        }
    }

    @Test
    fun `explicit challenge header is detected without server header`() {
        response(403, mapOf("cf-mitigated" to "challenge")).use {
            assertTrue(HikariCloudflareBypass.isChallenge(it))
        }
    }

    @Test
    fun `503 with challenge page body is detected`() {
        response(503, mapOf("Server" to "cloudflare"), "/cdn-cgi/challenge-platform/").use {
            assertTrue(HikariCloudflareBypass.isChallenge(it))
        }
    }

    @Test
    fun `plain 403 without cloudflare server is not a challenge`() {
        response(403, mapOf("Server" to "nginx")).use {
            assertFalse(HikariCloudflareBypass.isChallenge(it))
        }
    }

    @Test
    fun `cloudflare geo block without challenge markers is not a challenge`() {
        response(403, mapOf("Server" to "cloudflare"), "<html>error 1009</html>").use {
            assertFalse(HikariCloudflareBypass.isChallenge(it))
        }
    }

    @Test
    fun `successful response is not a challenge`() {
        response(200, mapOf("Server" to "cloudflare")).use {
            assertFalse(HikariCloudflareBypass.isChallenge(it))
        }
    }
}