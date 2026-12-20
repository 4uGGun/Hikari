package app.hikari.net

import eu.kanade.tachiyomi.network.SourceRequestScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy

class SourceRoutingPolicyTest {
    @Test
    fun modeAffectsOnlyKnownSourceAndKeepsOrdinaryProxyForExcluded() {
        val all = NetSettings(tunnel = true, tunnelConfig = "fixture",
            proxy = ProxyKind.HTTP, proxyHost = "ordinary.example.test", proxyPort = 8012)
        val include = all.copy(tunnelSourceMode = TunnelSourceMode.INCLUDE, tunnelSourceIds = setOf(11L))
        val exclude = include.copy(tunnelSourceMode = TunnelSourceMode.EXCLUDE)
        assertTrue(include.forSourceRoute(null).tunnelActive)
        assertTrue(exclude.forSourceRoute(null).tunnelActive)
        assertTrue(include.forSourceRoute(11L).tunnelActive)
        assertTrue(exclude.forSourceRoute(12L).tunnelActive)
        for (off in listOf(include.forSourceRoute(12L), exclude.forSourceRoute(11L))) {
            assertFalse(off.tunnelActive)
            assertTrue(off.proxyActive)
            val actual = AppProxySelector.routeProxy("same-cdn.example.test", off, null)
            assertEquals(Proxy.Type.HTTP, actual.type())
            assertEquals("ordinary.example.test", (actual.address() as InetSocketAddress).hostString)
        }
        assertTrue(all.copy(tunnelSourceIds = setOf(11L)).forSourceRoute(12L).tunnelActive)
        assertFalse(include.copy(tunnelSourceIds = emptySet()).forSourceRoute(11L).tunnelActive)
        assertTrue(exclude.copy(tunnelSourceIds = emptySet()).forSourceRoute(11L).tunnelActive)
        val systemVpn = include.forSystemVpn(true).forSourceRoute(12L)
        assertFalse(systemVpn.tunnelActive)
        assertFalse(systemVpn.proxyActive)
    }

    @Test
    fun temporaryMetadataScopeSurvivesSuspensionWithoutLeakingToAnotherSource() = runBlocking {
        assertNull(SourceRequestScope.currentSourceId)
        val observed = (1L..16L).map { id ->
            async(Dispatchers.Default) {
                val before = SourceRequestScope.currentSourceId
                val result = SourceRequestScope.withSource(id) {
                    delay(5L)
                    withContext(Dispatchers.IO) {
                        val atIo = SourceRequestScope.currentSourceId
                        val inside = SourceRequestScope.withSource(id + 100L) { SourceRequestScope.currentSourceId }
                        Triple(atIo, inside, SourceRequestScope.currentSourceId)
                    }
                }
                Triple(before, result, SourceRequestScope.currentSourceId)
            }
        }.awaitAll()
        observed.forEachIndexed { index, result ->
            val id = index + 1L
            assertNull(result.first)
            assertEquals(Triple(id, id + 100L, id), result.second)
            assertNull(result.third)
        }
        assertNull(SourceRequestScope.currentSourceId)
    }
}
