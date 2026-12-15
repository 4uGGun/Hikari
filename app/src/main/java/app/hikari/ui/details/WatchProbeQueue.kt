package app.hikari.ui.details

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.TimeSource

internal data class WatchProbeResult<T>(val value: T?, val elapsedMs: Long)

/** FIFO permits are shared per episode, not held for a whole source scan. */
internal class WatchProbeQueue(maxConcurrent: Int = 6) {
    private val slots = Semaphore(maxConcurrent)
    private val sources = ConcurrentHashMap<Long, Semaphore>()

    suspend fun <T : Any> probe(sourceId: Long, timeoutMs: Long, load: suspend () -> T): WatchProbeResult<T> =
        sources.getOrPut(sourceId) { Semaphore(1) }.withPermit {
            slots.withPermit {
                // Queue time is not the provider's timeout. Don't occupy a global slot while waiting for the same provider.
                val start = TimeSource.Monotonic.markNow()
                val value = try {
                    withTimeoutOrNull(timeoutMs) { load() }
                } catch (_: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                WatchProbeResult(value, start.elapsedNow().inWholeMilliseconds)
            }
        }
}
