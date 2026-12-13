package app.hikari.torrent

import app.hikari.data.AppSettings
import app.hikari.data.TorrentMode
import app.hikari.util.Diag
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.torrentutils.model.DeadTorrentException
import eu.kanade.tachiyomi.torrentutils.model.TorrentInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

/** The torrent engine itself: the native TorrServer, or a fake one in tests. */
interface TorrEngine {
    /** Starts on [port] with its files in [path]; the port it listens on, -1 — it did not start. */
    fun start(port: String, path: String): Int
    fun stop()
    fun addTrackers(trackers: String)
}

/** TorrServer compiled for Android: loaded only when a torrent is played for the first time. */
object NativeTorrEngine : TorrEngine {
    override fun start(port: String, path: String): Int =
        xyz.secozzi.torrserver.TorrServer.startServer(port, path, "tracker", "")

    override fun stop() = xyz.secozzi.torrserver.TorrServer.stopServer()

    override fun addTrackers(trackers: String) = xyz.secozzi.torrserver.TorrServer.addTrackers(trackers)
}

/**
 * A torrent opened for the player: the stream of its video file and of the audio and subtitle files that go with it
 * (a dub in «RUS Sound/…», subtitles in «Subs/…»), to be chosen in «Аудиодорожка» and «Субтитры». [hash] — the
 * torrent's, to close it on the server when another one plays.
 */
data class TorrentStream(
    val url: String,
    val audio: List<Track> = emptyList(),
    val subtitles: List<Track> = emptyList(),
    val hash: String? = null,
)

internal class TorrentEpisodeMissingException : IOException("В раздаче не найден файл выбранной серии")

/** Torrents are turned off in the settings. */
class TorrentsOffException : IOException("Торренты выключены: включите TorrServer в «Другое → Торренты»")

/**
 * TorrServer for torrent extensions: the built-in one (started when a torrent is needed, stopped a while after nothing
 * is watched — in Hikari or in another player — so nothing is downloaded in the background) or the user's own at an
 * address.
 */
class TorrServerManager(
    /** Where the built-in server keeps its files. */
    private val filesDir: File,
    private val settings: () -> AppSettings,
    private val client: TorrServerClient,
    private val scope: CoroutineScope,
    private val engine: TorrEngine = NativeTorrEngine,
    /** How often the built-in server is asked what it is doing. */
    private val pollMs: Long = 3_000,
    private val clock: () -> Long = System::currentTimeMillis,
    /** «Торренты через туннель или прокси»: the proxy of the built-in server (http://, socks5://); null — straight. */
    private val proxyUrl: () -> String? = { null },
) {
    data class Status(
        val running: Boolean = false,
        val starting: Boolean = false,
        val base: String? = null,
        val version: String? = null,
        val error: String? = null,
        /** It is the built-in server, inside Hikari. */
        val local: Boolean = false,
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _active = MutableStateFlow<List<TorrServerTorrent>>(emptyList())

    /** What the built-in server is busy with now: the torrents read by a player (Hikari's or another app's). */
    val active: StateFlow<List<TorrServerTorrent>> = _active.asStateFlow()

    private val lock = Mutex()
    private var builtInBase: String? = null
    @Volatile
    private var users = 0
    private var watchJob: Job? = null

    /** The address of a server that answers; the built-in one is started when it is not running. */
    suspend fun ensure(): String = lock.withLock {
        val s = settings()
        when (s.torrentMode) {
            TorrentMode.OFF -> throw TorrentsOffException()
            TorrentMode.REMOTE -> {
                val base = TorrServerClient.normalize(s.torrentAddress) ?: throw IOException("Не указан адрес TorrServer («Другое → Торренты»)")
                val version = client.echo(base)
                _status.value = Status(running = version != null, base = base, version = version, error = if (version == null) "Не отвечает" else null)
                version ?: throw IOException("TorrServer по адресу $base не отвечает")
                base
            }
            TorrentMode.BUILT_IN -> {
                builtInBase?.let { base -> client.echo(base)?.let { return@withLock base } }
                startBuiltIn(s.torrentPort, s.torrentTrackers)
            }
        }
    }

    private suspend fun startBuiltIn(port: Int, trackers: String): String {
        _status.update { it.copy(starting = true, error = null) }
        try {
            val actual = withContext(Dispatchers.IO) {
                val dir = File(filesDir, "torrserver").apply { mkdirs() }
                engine.start(port.toString(), dir.absolutePath)
            }
            if (actual <= 0) throw IOException("Не удалось запустить TorrServer (порт $port занят?)")
            val base = "http://127.0.0.1:$actual"
            // The server needs a moment to open its port.
            var version: String? = null
            for (attempt in 0 until 20) {
                version = client.echo(base)
                if (version != null) break
                delay(500)
            }
            if (version == null) throw IOException("TorrServer запустился, но не отвечает")
            withContext(Dispatchers.IO) { engine.addTrackers(trackers.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",\n")) }
            builtInBase = base
            pushSettings(base)
            _status.value = Status(running = true, base = base, version = version, local = true)
            watch(base)
            Diag.i(TAG, "Встроенный TorrServer запущен: $base ($version)")
            return base
        } catch (e: Throwable) {
            _status.value = Status(error = e.message)
            throw e
        }
    }

    /** What the torrent of an extension holds (for [eu.kanade.tachiyomi.torrentutils.TorrentUtils]). */
    suspend fun info(url: String, title: String): TorrentInfo {
        val base = ensure()
        val added = client.add(base, url, title)
        val torrent = try {
            withInfo(base, added, INFO_TIMEOUT_MS) {}
        } catch (e: Throwable) {
            dropFailed(base, added)
            if (e is InterruptedIOException) throw DeadTorrentException()
            throw e
        }
        return TorrServerClient.toInfo(torrent, title)
    }

    /**
     * A torrent that did not open (no peers, or the player gave up on it) is closed: the server would go on looking
     * for its peers — it closes by itself only torrents that were read.
     */
    private suspend fun dropFailed(base: String, added: TorrServerTorrent) {
        val hash = added.hash ?: return
        withContext(NonCancellable) { runCatching { client.drop(base, hash) } }
    }

    /** Closes the torrent [hash] on the server of the settings (without starting it): another torrent is watched. */
    suspend fun drop(hash: String) {
        val s = settings()
        val base = when (s.torrentMode) {
            TorrentMode.OFF -> null
            TorrentMode.BUILT_IN -> builtInBase
            TorrentMode.REMOTE -> TorrServerClient.normalize(s.torrentAddress)
        } ?: return
        runCatching { client.drop(base, hash) }
            .onSuccess { Diag.i(TAG, "Прошлый торрент закрыт на TorrServer") }
            .onFailure { Diag.w(TAG, "Прошлый торрент не закрылся: ${it.message}") }
    }

    /**
     * The stream of a torrent video (`magnet:?…&index=N` or a .torrent link) for the player, with the audio and
     * subtitle files of the torrent that go with it. [onWait] hears how the search for the peers goes while the file
     * list is not there yet.
     */
    suspend fun stream(
        url: String,
        title: String,
        /** The file of the torrent the video is, by its path ([TorrentMeta.file]). */
        file: String? = null,
        /** The link's `&index=N` is TorrServer's numbering ([TorrentMeta.serverIndex]). */
        useIndex: Boolean = true,
        /** If supplied, a missing or ambiguous episode must not fall back to the largest file. */
        selectIndex: (suspend (List<TorrServerFile>) -> Int?)? = null,
        /** A failed selection must not stop the same torrent if the player is still reading it. */
        keepHash: String? = null,
        onWait: (String) -> Unit = {},
    ): TorrentStream {
        val base = ensure()
        val added = client.add(base, url, title)
        suspend fun discard() {
            if (added.hash?.equals(keepHash, ignoreCase = true) != true) dropFailed(base, added)
        }
        val torrent = try {
            withInfo(base, added, STREAM_INFO_TIMEOUT_MS) { t ->
                onWait(TorrServerClient.statsText(t)?.let { "Ищем раздающих · $it" } ?: "Ищем раздающих…")
            }
        } catch (e: Throwable) {
            discard()
            if (e is DeadTorrentException || e is InterruptedIOException) {
                throw IOException("Торрент не ответил: похоже, его сейчас никто не раздаёт")
            }
            throw e
        }
        val index = try {
            if (selectIndex == null) {
                TorrServerClient.pickIndex(torrent, TorrServerClient.indexOf(url).takeIf { useIndex }, file)
            } else {
                val files = torrent.fileStats.orEmpty().filter { it.id != null }
                selectIndex(files)?.takeIf { selected -> files.any { it.id == selected } }
                    ?: throw TorrentEpisodeMissingException()
            }
        } catch (e: Throwable) {
            discard()
            throw e
        }
        val (audio, subtitles) = TorrServerClient.companions(torrent, index)
        fun tracks(files: List<TorrentTrackFile>) = files.map { Track(TorrServerClient.playLink(base, torrent, it.id), it.label) }
        return TorrentStream(TorrServerClient.playLink(base, torrent, index), tracks(audio), tracks(subtitles), torrent.hash?.lowercase())
    }

    /**
     * A magnet is added at once but gets its files from the peers a moment later: asked again until they are there.
     * Too long without them — nobody seeds it.
     */
    private suspend fun withInfo(base: String, added: TorrServerTorrent, timeoutMs: Long, onWait: (TorrServerTorrent) -> Unit): TorrServerTorrent {
        if (added.hasInfo) return added
        val hash = added.hash ?: throw IOException("TorrServer не смог открыть торрент")
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            delay(INFO_POLL_MS)
            val now = client.get(base, hash)
            if (now.hasInfo) return now
            onWait(now)
        }
        throw DeadTorrentException()
    }

    /** Peers and speed of the torrent behind a stream link of the player; null when it is not one. */
    suspend fun stats(streamUrl: String): Result<String?> {
        val (base, hash) = TorrServerClient.streamTarget(streamUrl) ?: return Result.success(null)
        return try {
            Result.success(TorrServerClient.statsText(client.get(base, hash)))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** The cache, the connections and the upload of the built-in server, as set in Hikari. */
    suspend fun applySettings() {
        val base = builtInBase ?: return
        runCatching { pushSettings(base) }.onFailure { Diag.w(TAG, "Настройки TorrServer: ${it.message}") }
    }

    private suspend fun pushSettings(base: String) {
        val s = settings()
        val current = client.settings(base)
        val proxy = proxyUrl()
        val next = kotlinx.serialization.json.JsonObject(
            current + mapOf(
                "CacheSize" to kotlinx.serialization.json.JsonPrimitive(s.torrentCacheMb * 1024L * 1024L),
                "ConnectionsLimit" to kotlinx.serialization.json.JsonPrimitive(s.torrentConnections),
                "DisableUpload" to kotlinx.serialization.json.JsonPrimitive(!s.torrentUpload),
            ) + proxySettings(proxy),
        )
        if (next != current) client.setSettings(base, next)
    }

    /**
     * The proxy of TorrServer: «full» — trackers, DHT and peers (its other modes are «peers» and HTTP trackers only).
     * Without one it is switched off, and the address is cleared.
     */
    private fun proxySettings(url: String?): Map<String, kotlinx.serialization.json.JsonElement> = mapOf(
        "EnableProxy" to kotlinx.serialization.json.JsonPrimitive(url != null),
        "ProxyURL" to kotlinx.serialization.json.JsonPrimitive(url.orEmpty()),
        "ProxyMode" to kotlinx.serialization.json.JsonPrimitive("full"),
    )

    /** A player of Hikari plays a torrent: the built-in server is kept running while it is open. */
    @Synchronized
    fun acquire() {
        users++
    }

    /** The player closed: the server keeps going while another player reads from it ([watch] stops it after that). */
    @Synchronized
    fun release() {
        users = (users - 1).coerceAtLeast(0)
    }

    /**
     * Every few seconds the built-in server is asked what it is doing: for the notification and to stop it the time
     * set in the settings after nothing is watched — no player of Hikari is open and no torrent is read (a player of
     * another app reading the stream keeps a torrent on the server's list; it is dropped ~30 s after the last read).
     */
    private fun watch(base: String) {
        watchJob?.cancel()
        watchJob = scope.launch {
            var busySince = clock()
            while (true) {
                val torrents = try {
                    client.list(base)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                val active = torrents.orEmpty().filter { it.isActive }
                _active.value = active
                if (active.isNotEmpty() || users > 0 || torrents == null) busySince = clock()
                if (idleLongEnough(settings().torrentStopMinutes, busySince, clock())) {
                    Diag.i(TAG, "TorrServer ничего не раздаёт ${settings().torrentStopMinutes} мин — выключаем")
                    // Stopped from aside: stop() ends this loop.
                    scope.launch { stop() }
                    return@launch
                }
                delay(pollMs)
            }
        }
    }

    /** Starts the built-in server by hand (the button in the settings). */
    suspend fun start(): Result<String> = runCatching { ensure() }

    suspend fun stop() = lock.withLock {
        if (builtInBase == null) return@withLock
        watchJob?.cancel()
        watchJob = null
        withContext(Dispatchers.IO) { runCatching { engine.stop() } }
        builtInBase = null
        _active.value = emptyList()
        _status.value = Status()
        Diag.i(TAG, "Встроенный TorrServer остановлен")
    }

    /** Asks the server of the current settings whether it is there, without starting anything. */
    suspend fun check() {
        val s = settings()
        val base = when (s.torrentMode) {
            TorrentMode.OFF -> return run { _status.value = Status() }
            TorrentMode.REMOTE -> TorrServerClient.normalize(s.torrentAddress) ?: return run { _status.value = Status(error = "Адрес не указан") }
            TorrentMode.BUILT_IN -> builtInBase ?: return run { _status.value = Status() }
        }
        val version = client.echo(base)
        _status.value = Status(
            running = version != null,
            base = base,
            version = version,
            error = if (version == null) "Не отвечает" else null,
            local = s.torrentMode == TorrentMode.BUILT_IN,
        )
    }

    /** The web page of the server: its cache, preload and the rest of its own settings. */
    suspend fun webPage(): String = ensure()

    companion object {
        /** [minutes] — the setting «Выключать через»; 0 — never. */
        fun idleLongEnough(minutes: Int, busySince: Long, now: Long): Boolean = minutes > 0 && now - busySince >= minutes * 60_000L

        private const val TAG = "TorrServer"
        private const val INFO_POLL_MS = 700L

        /** An extension asks about several torrents in a row: each may wait this long for its files. */
        private const val INFO_TIMEOUT_MS = 30_000L

        /** The player waits longer: the episode is chosen already. */
        private const val STREAM_INFO_TIMEOUT_MS = 60_000L
    }
}
