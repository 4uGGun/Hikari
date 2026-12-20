package app.hikari.sora

import android.app.Application
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Module identity, rather than a URL/host guess, chooses the client even on a shared CDN. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class SoraScopedRoutingTest {
    @get:Rule val folder = TemporaryFolder()

    private fun response(request: Request, code: Int, body: String = "") = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture").body(body.toResponseBody()).build()

    @Test fun installedModulesUseDistinctClientsAtTheSameUrlWhileRegistryRemainsGlobal() {
        runBlocking {
            val leftUrl = "https://registry.example/left.json"
            val rightUrl = "https://registry.example/right.json"
            val left = SoraModule.idFor(leftUrl)
            val right = SoraModule.idFor(rightUrl)
            assertNotEquals(left, right)
            val common = "https://video.example/search?q=hero"
            val manifest = """
                {"sourceName":"Same display title","baseUrl":"https://video.example","version":"1",
                "searchBaseUrl":"https://video.example/search?q=","scriptUrl":"script.js"}
            """.trimIndent()
            val globalCalls = ConcurrentLinkedQueue<String>()
            val global = OkHttpClient.Builder().addInterceptor { c ->
                val r = c.request()
                globalCalls.add(r.url.toString())
                when (r.url.encodedPath) {
                    "/left.json", "/right.json" -> response(r, 200, manifest)
                    "/script.js" -> response(r, 200, "function searchResults() {}")
                    "/repo" -> response(r, 200, "module-list")
                    else -> throw AssertionError("Module traffic reached registry transport")
                }
            }.build()
            val callbackIds = ConcurrentLinkedQueue<Long>()
            val sourceCalls = ConcurrentLinkedQueue<Pair<Long, String>>()
            val concurrent = CountDownLatch(2)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val manager = SoraModuleManager(
                    RuntimeEnvironment.getApplication(), global, scope, null, folder.newFolder(),
                    clientForSource = { sourceId ->
                        callbackIds.add(sourceId)
                        check(sourceId == left || sourceId == right)
                        OkHttpClient.Builder().addInterceptor { c ->
                            sourceCalls.add(sourceId to c.request().url.toString())
                            concurrent.countDown()
                            check(concurrent.await(4, TimeUnit.SECONDS)) { "Requests did not overlap" }
                            // The HTTP status exits before QuickJS, while exercising the actual source adapter.
                            response(c.request(), if (sourceId == left) 418 else 429)
                        }.build()
                    },
                )
                assertEquals(left, manager.add(leftUrl).id)
                assertEquals(right, manager.add(rightUrl).id)
                val sources = withTimeout(5_000) { manager.sources.first { it.size == 2 } }.associateBy { it.id }
                assertEquals(setOf(left, right), sources.keys)
                suspend fun failure(id: Long): String? = runCatching {
                    sources.getValue(id).getSearchAnime(1, "hero", AnimeFilterList())
                }.exceptionOrNull()?.message
                val a = async { failure(left) }
                val b = async { failure(right) }
                assertEquals("Сайт модуля ответил HTTP 418", a.await())
                assertEquals("Сайт модуля ответил HTTP 429", b.await())
                assertEquals(listOf(left to common, right to common).toSet(), sourceCalls.toSet())
                assertEquals(2, sourceCalls.size)
                assertEquals(setOf(left, right), callbackIds.toSet())
                assertEquals(2, callbackIds.size)
                val repo = "https://registry.example/repo"
                assertEquals("module-list", manager.fetchPage(repo, 1024).text)
                assertEquals(listOf(leftUrl, "https://registry.example/script.js", rightUrl, "https://registry.example/script.js", repo),
                    globalCalls.toList())
            } finally {
                scope.cancel()
            }
        }
    }
}
