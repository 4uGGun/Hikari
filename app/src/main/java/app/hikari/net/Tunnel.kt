package app.hikari.net

import android.content.Context
import app.hikari.util.Diag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.TimeUnit

/** What the tunnel is doing, for «Настройки → Сеть». */
sealed interface TunnelState {
    data object Off : TunnelState
    data object Starting : TunnelState

    /** The proxy of the tunnel listens on [port]; [handshakeAt] — the last handshake with the server (unix seconds). */
    data class Running(val port: Int, val handshakeAt: Long? = null) : TunnelState

    /** [fatal] — the configuration itself is wrong: no new attempts until it changes. */
    data class Failed(val message: String, val fatal: Boolean = false) : TunnelState
}

/**
 * The WireGuard / AmneziaWG tunnel of Hikari: the `awgproxy` program (built from tools/awgproxy, shipped as
 * libawgproxy.so) runs next to the app and gives it a SOCKS5 / HTTP proxy on 127.0.0.1. Not a system VPN: only
 * Hikari goes through it. A tunnel that falls is started again, less and less often.
 *
 * [resolve] — the address of the server's host (by the DNS of the app: the tunnel program asks no DNS outside).
 */
class Tunnel(
    private val context: Context,
    private val scope: CoroutineScope,
    private val resolve: (String) -> String,
) {
    private val _state = MutableStateFlow<TunnelState>(TunnelState.Off)
    val state: StateFlow<TunnelState> = _state.asStateFlow()

    private var config: String? = null
    private var configEpoch = 0L
    private var job: Job? = null

    @Volatile private var process: Process? = null

    private val binary: File get() = File(context.applicationInfo.nativeLibraryDir, BINARY)

    /** Runs the tunnel with the configuration [text] (a «.conf»), restarting it when it changes; null stops it. */
    @Synchronized
    fun apply(text: String?) {
        if (text == config) return
        config = text
        val owner = ++configEpoch
        job?.cancel()
        kill()
        if (text == null) {
            _state.value = TunnelState.Off
            return
        }
        _state.value = TunnelState.Starting
        job = scope.launch(Dispatchers.IO) { keepRunning(text, owner) }
    }

    /** The port of the tunnel's proxy; while it starts, waits up to [waitMs] for it. Null — no tunnel to use. */
    fun port(waitMs: Long = 8_000): Int? {
        (state.value as? TunnelState.Running)?.let { return it.port }
        if (state.value != TunnelState.Starting) return null
        return runBlocking {
            withTimeoutOrNull(waitMs) { state.first { it != TunnelState.Starting } } as? TunnelState.Running
        }?.port
    }

    /** A selected source must never use a port left over from a previous configuration. */
    @Synchronized
    internal fun runningPortFor(expected: String): Int? =
        if (config == expected) (state.value as? TunnelState.Running)?.port else null

    internal fun portFor(expected: String): Int? {
        val owner = synchronized(this) {
            if (config != expected) return null
            runningPortFor(expected)?.let { return it }
            if (state.value != TunnelState.Starting) return null
            configEpoch
        }
        port()
        return synchronized(this) { if (owner == configEpoch) runningPortFor(expected) else null }
    }

    @Synchronized
    private fun publish(owner: Long, status: TunnelState) {
        if (owner == configEpoch) _state.value = status
    }

    /** A new key pair for WireGuard: (private, public) in base64. */
    suspend fun generateKeys(): Pair<String, String> = withContext(Dispatchers.IO) {
        val p = ProcessBuilder(binary.path, "genkey").redirectErrorStream(true).start()
        val line = p.inputStream.bufferedReader().readLine().orEmpty()
        p.waitFor(5, TimeUnit.SECONDS)
        val parts = line.trim().split(' ')
        if (parts.size != 2) throw IllegalStateException("Не удалось создать ключи: $line")
        parts[0] to parts[1]
    }

    private suspend fun keepRunning(text: String, owner: Long) {
        var pause = 1_000L
        while (currentCoroutineContext().isActive) {
            val failure = try {
                runOnce(text, owner)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                publish(owner, TunnelState.Failed(e.message ?: "Неверная конфигурация", fatal = true))
                return
            } catch (e: Throwable) {
                e.message ?: e.toString()
            }
            if (!currentCoroutineContext().isActive) return
            Diag.w(TAG, "Туннель: $failure")
            publish(owner, TunnelState.Failed(failure))
            delay(pause)
            pause = (pause * 2).coerceAtMost(30_000)
            publish(owner, TunnelState.Starting)
        }
    }

    /** Runs the program once; returns why it stopped. */
    private fun runOnce(text: String, owner: Long): String {
        val wg = WgConfig.parse(text)
        val uapi = wg.uapi { host -> if (WgConfig.isIp(host)) host else resolve(host) }
        val p = ProcessBuilder(
            binary.path, "run",
            "-listen", "127.0.0.1:0",
            "-address", wg.addresses.joinToString(","),
            "-dns", wg.dns.joinToString(","),
            "-mtu", wg.mtu.toString(),
        ).start()
        synchronized(this) {
            if (owner != configEpoch) {
                runCatching { p.outputStream.close() }
                p.destroy()
                return "Настройки туннеля изменились"
            }
            process = p
        }
        val errors = ArrayDeque<String>()
        Thread {
            runCatching {
                p.errorStream.bufferedReader().forEachLine { line ->
                    // The engine's own complaints go to «Журнал»: what to look at when a configuration does not work.
                    Diag.w(TAG, line.removePrefix("awg: "))
                    synchronized(errors) {
                        errors.addLast(line)
                        if (errors.size > 5) errors.removeFirst()
                    }
                }
            }
        }.apply { isDaemon = true }.start()
        // The configuration, then stdin stays open: when the app goes, its end stops the tunnel.
        p.outputStream.write((uapi + "end\n").toByteArray())
        p.outputStream.flush()
        var port: Int? = null
        var reported: String? = null
        p.inputStream.bufferedReader().forEachLine { line ->
            val (word, rest) = line.substringBefore(' ') to line.substringAfter(' ', "")
            when (word) {
                "ready" -> {
                    port = rest.toIntOrNull()
                    port?.let { publish(owner, TunnelState.Running(it)) }
                    Diag.i(TAG, "Туннель запущен" + if (wg.isAmnezia) " (AmneziaWG)" else "")
                }
                "handshake" -> {
                    val at = rest.toLongOrNull()
                    port?.let { publish(owner, TunnelState.Running(it, at)) }
                }
                "error" -> reported = rest
            }
        }
        val code = runCatching { p.waitFor() }.getOrDefault(-1)
        synchronized(this) { if (process === p) process = null }
        val tail = synchronized(errors) { errors.lastOrNull() }
        return reported ?: tail ?: "туннель остановился (код $code)"
    }

    private fun kill() {
        process?.let { p ->
            runCatching { p.outputStream.close() }
            p.destroy()
        }
        process = null
    }

    private companion object {
        const val TAG = "Network"
        const val BINARY = "libawgproxy.so"
    }
}
