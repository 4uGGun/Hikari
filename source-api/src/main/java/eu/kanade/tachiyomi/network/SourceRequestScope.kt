package eu.kanade.tachiyomi.network

import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext

/** Only host-issued source operations use this context. OkHttp never reads it to select a route. */
object SourceRequestScope {
    private val source = ThreadLocal<Long?>()
    val currentSourceId: Long? get() = source.get()
    suspend fun <T> withSource(sourceId: Long, block: suspend () -> T): T =
        withContext(source.asContextElement(sourceId)) { block() }
}

/** Internal request metadata; never an HTTP header. The app supplies a current-policy check. */
class SourceWebViewRoute(val allowed: () -> Boolean)

/** A shared OkHttp client may be cloned by the extension without losing its source binding. */
interface SourceBoundProxy {
    val boundSourceId: Long
}

/** Marks requests whose transport was admitted by the host routing layer. */
class SourceRouteAdmission(val sourceId: Long)
