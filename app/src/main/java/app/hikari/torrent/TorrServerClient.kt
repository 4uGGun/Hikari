package app.hikari.torrent

import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.torrentutils.model.TorrentFile
import eu.kanade.tachiyomi.torrentutils.model.TorrentInfo
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** A torrent as TorrServer describes it. */
@Serializable
data class TorrServerTorrent(
    /** What Hikari (or an extension) called it when adding: «Фрирен — Серия 5». */
    val title: String = "",
    /** The torrent's own name, once the peers sent it. */
    val name: String? = null,
    val hash: String? = null,
    @SerialName("stat_string") val statString: String? = null,
    @SerialName("torrent_size") val torrentSize: Long? = null,
    val trackers: List<String>? = null,
    @SerialName("file_stats") val fileStats: List<TorrServerFile>? = null,
    @SerialName("active_peers") val activePeers: Int? = null,
    @SerialName("total_peers") val totalPeers: Int? = null,
    @SerialName("connected_seeders") val connectedSeeders: Int? = null,
    @SerialName("download_speed") val downloadSpeed: Double? = null,
    @SerialName("upload_speed") val uploadSpeed: Double? = null,
    /** 0 added, 1 getting its files, 2 preloading, 3 working, 4 closed, 5 only in the server's list. */
    val stat: Int? = null,
) {
    /** The server is busy with it: someone reads it now or did a moment ago (it drops a torrent ~30 s after that). */
    val isActive: Boolean get() = (stat ?: 0) in 0..3

    /** The file list came from the peers (a magnet has none right after it is added). */
    val hasInfo: Boolean get() = !fileStats.isNullOrEmpty()
}

@Serializable
data class TorrServerFile(val id: Int? = null, val path: String = "", val length: Long = 0)

/** An audio or subtitle file of a torrent that goes with the episode played: its file id and its name in the player. */
data class TorrentTrackFile(val id: Int, val label: String)

@Serializable
private data class TorrServerRequest(
    val action: String,
    val link: String = "",
    val hash: String = "",
    val title: String = "",
    @SerialName("save_to_db") val saveToDb: Boolean = false,
)

/** The HTTP API of a TorrServer (the built-in one or the user's own) at [base] — `http://127.0.0.1:8090`. */
class TorrServerClient(baseClient: OkHttpClient) {
    /**
     * Adding a magnet waits for its file list from the peers: that may take a while. Its own queue of requests: the
     * questions of extensions and the polls for the notification do not wait behind other traffic to the server.
     */
    private val client = baseClient.newBuilder()
        .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 16 })
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(ADD_TIMEOUT_S, TimeUnit.SECONDS)
        .callTimeout(ADD_TIMEOUT_S + 5, TimeUnit.SECONDS)
        .build()

    /**
     * Everything that is not adding a magnet: asking what a torrent is doing now, closing it, reading or writing
     * the settings. Such an answer is there at once or it is not worth waiting for.
     *
     * It matters most for the polls that draw the spinner: they run every couple of seconds, one after another, so
     * on the minute-long timeouts of [ADD_TIMEOUT_S] a single busy moment of the server freezes the line of peers
     * and speed for a minute — and on older versions wiped it. The connection pool and the queue are shared with
     * [client]; only the waiting is shorter.
     */
    private val quick = client.newBuilder()
        .readTimeout(QUICK_TIMEOUT_S, TimeUnit.SECONDS)
        .callTimeout(QUICK_TIMEOUT_S, TimeUnit.SECONDS)
        .build()

    /**
     * Sends [request] and reads the answer with [read], off the thread that asked.
     *
     * await() hands the call itself to OkHttp's own threads, but it resumes the coroutine on the dispatcher of
     * whoever called — and the player polls the peers and the speed from the main one. Reading the body is a
     * socket read, so there it threw NetworkOnMainThreadException whenever the answer was not already buffered:
     * the line under the spinner went out at random, and every other question to the server was a coin toss too.
     */
    private suspend fun <T> answer(request: Request, http: OkHttpClient = quick, read: (Response) -> T): T =
        withContext(Dispatchers.IO) { http.newCall(request).await().use(read) }

    /** The version of the server («MatriX.136»), or null when nothing answers there. */
    suspend fun echo(base: String): String? = try {
        answer(Request.Builder().url("$base/echo").build()) { r ->
            if (r.isSuccessful) r.body.string().trim().ifEmpty { "TorrServer" } else null
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * Adds a magnet link or a link to a .torrent file. The answer comes at once: it has the hash, but a magnet gets
     * its files only when the peers send them — see [get].
     */
    suspend fun add(base: String, link: String, title: String): TorrServerTorrent =
        torrents(base, TorrServerRequest("add", link = link, title = title))

    /** The torrent as it is now: its files (once known), peers and speed. */
    suspend fun get(base: String, hash: String): TorrServerTorrent = torrents(base, TorrServerRequest("get", hash = hash))

    /** Closes the torrent [hash] on the server: it stops downloading and seeding it (nobody watches it any more). */
    suspend fun drop(base: String, hash: String) {
        val body = json.encodeToString(TorrServerRequest.serializer(), TorrServerRequest("drop", hash = hash))
        val request = Request.Builder()
            .url("$base/torrents")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        answer(request) { r -> if (!r.isSuccessful) throw IOException("TorrServer ответил ${r.code}") }
    }

    /** Every torrent the server has now, with its peers and speed. */
    suspend fun list(base: String): List<TorrServerTorrent> {
        val body = json.encodeToString(TorrServerRequest.serializer(), TorrServerRequest("list"))
        val request = Request.Builder()
            .url("$base/torrents")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        return answer(request) { r ->
            if (!r.isSuccessful) throw IOException("TorrServer ответил ${r.code}")
            json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(TorrServerTorrent.serializer()), r.body.string())
        }
    }

    private suspend fun torrents(base: String, req: TorrServerRequest): TorrServerTorrent {
        val body = json.encodeToString(TorrServerRequest.serializer(), req)
        val request = Request.Builder()
            .url("$base/torrents")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        // Only «add» waits for the peers; «get» and the rest answer at once or not at all.
        val http = if (req.action == "add") client else quick
        return answer(request, http) { r ->
            if (!r.isSuccessful) throw IOException("TorrServer ответил ${r.code}")
            val torrent = json.decodeFromString(TorrServerTorrent.serializer(), r.body.string())
            if (torrent.hash.isNullOrBlank()) throw IOException("TorrServer не смог открыть торрент")
            torrent
        }
    }

    /** The settings of the server itself (cache, connections, upload…): a JSON object as TorrServer keeps it. */
    suspend fun settings(base: String): JsonObject {
        val request = Request.Builder()
            .url("$base/settings")
            .post("""{"action":"get"}""".toRequestBody("application/json".toMediaType()))
            .build()
        return answer(request) { r ->
            if (!r.isSuccessful) throw IOException("TorrServer ответил ${r.code}")
            json.parseToJsonElement(r.body.string()).jsonObject
        }
    }

    suspend fun setSettings(base: String, sets: JsonObject) {
        val body = buildJsonObject {
            put("action", "set")
            put("sets", sets)
        }.toString()
        val request = Request.Builder()
            .url("$base/settings")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        answer(request) { r -> if (!r.isSuccessful) throw IOException("TorrServer ответил ${r.code}") }
    }

    companion object {
        const val ADD_TIMEOUT_S = 60L

        /** Everything that is not «add»: the server either knows the answer now or it is of no use. */
        const val QUICK_TIMEOUT_S = 6L
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** A video of a torrent extension: a magnet link or a link to a .torrent file. */
        fun isTorrent(url: String): Boolean =
            url.startsWith("magnet:", ignoreCase = true) || url.substringBefore('?').endsWith(".torrent", ignoreCase = true)

        /** The file the extension means: `&index=N` of its magnet link; null when it says none. */
        fun indexOf(url: String): Int? =
            if (!url.startsWith("magnet:", ignoreCase = true) || "index=" !in url) null
            else url.substringAfter("index=").substringBefore('&').toIntOrNull()

        private val VIDEO_EXTENSIONS = setOf("mkv", "mp4", "avi", "webm", "m4v", "ts", "m2ts", "mov", "wmv", "flv")

        /**
         * The file to play: the one named [file] (its path in the torrent, as Torrentio writes it), else the one the
         * extension asked for by [wanted] if the torrent has it, else the biggest video (a batch of episodes with
         * subtitles and covers) or the biggest file. TorrServer counts files from 1 and puts the torrent's name first.
         */
        fun pickIndex(torrent: TorrServerTorrent, wanted: Int?, file: String? = null): Int {
            val files = torrent.fileStats.orEmpty().filter { it.id != null }
            file?.trim()?.replace('\\', '/')?.lowercase()?.takeIf { it.isNotEmpty() }?.let { name ->
                files.firstOrNull { f -> f.path.lowercase().let { it == name || it.endsWith("/$name") } }?.id?.let { return it }
            }
            if (wanted != null && files.any { it.id == wanted }) return wanted
            val videos = files.filter { it.path.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS }
            return (videos.ifEmpty { files }).maxByOrNull { it.length }?.id ?: wanted ?: 1
        }

        /**
         * «Раздающих: 23 · 1,2 МБ/с» while a torrent is loading. Who seeds is known only once the file list is there;
         * before that the peers are only connected: «Подключено: 4».
         */
        fun statsText(t: TorrServerTorrent): String? {
            val seeders = t.connectedSeeders?.takeIf { it > 0 && t.hasInfo }
            val peers = seeders?.let { "Раздающих: $it" } ?: t.activePeers?.takeIf { it > 0 }?.let { "Подключено: $it" } ?: return null
            val speed = t.downloadSpeed?.takeIf { it > 1_000 }?.let(::speedText)
            return listOfNotNull(peers, speed).joinToString(" · ")
        }

        /** «1,2 МБ/с», «300 КБ/с» for bytes a second. */
        fun speedText(bytesPerSecond: Double): String =
            if (bytesPerSecond >= 1_000_000) String.format(java.util.Locale("ru"), "%.1f МБ/с", bytesPerSecond / 1_048_576)
            else "${(bytesPerSecond / 1024).toInt()} КБ/с"


        private val AUDIO_EXTENSIONS = setOf("mka", "ac3", "eac3", "aac", "m4a", "flac", "mp3", "opus", "ogg", "wav")
        private val SUBTITLE_EXTENSIONS = setOf("ass", "ssa", "srt", "vtt")

        /** The player buffers every audio file it is given: a few is plenty. */
        private const val MAX_TRACKS = 8

        /**
         * The audio and subtitle files of the torrent that go with the video [index], for the player's «Аудиодорожка»
         * and «Субтитры»: «RUS Sound/[AniLibria]/Ep 05.mka», «Ep 05.AniDUB.mka», «Subs/Ep 05.ass». With one video in
         * the torrent every such file goes with it; with many — those named like the video («Ep 05…», not «Ep 06» or
         * «Ep 050»). Each is named by its folders and by what its name adds: «RUS Sound · AniLibria».
         */
        fun companions(torrent: TorrServerTorrent, index: Int): Pair<List<TorrentTrackFile>, List<TorrentTrackFile>> {
            val files = torrent.fileStats.orEmpty().filter { it.id != null }
            val video = files.firstOrNull { it.id == index } ?: return emptyList<TorrentTrackFile>() to emptyList()
            val single = files.count { extensionOf(it.path) in VIDEO_EXTENSIONS } <= 1
            val videoStem = stemOf(video.path)
            val stem = flat(videoStem)
            val videoDirs = video.path.split('/').dropLast(1)
            val episode = if (single) null else episodeNumber(videoStem)

            // «Ep 1» is not «Ep 10»: the name may go on, but not with more digits of the number.
            fun named(f: TorrServerFile): Boolean {
                val own = flat(stemOf(f.path))
                return stem.isNotEmpty() && own.startsWith(stem) &&
                    !(stem.last().isDigit() && own.getOrNull(stem.length)?.isDigit() == true)
            }

            fun pick(extensions: Set<String>): List<TorrentTrackFile> {
                val candidates = files.filter { it.id != index && extensionOf(it.path) in extensions }
                if (single) {
                    return candidates.take(MAX_TRACKS)
                        .map { TorrentTrackFile(it.id!!, trackLabel(it.path, videoDirs, videoStem.takeIf { _ -> named(it) })) }
                }
                val byName = candidates.filter(::named)
                if (byName.isNotEmpty()) {
                    return byName.take(MAX_TRACKS).map { TorrentTrackFile(it.id!!, trackLabel(it.path, videoDirs, videoStem)) }
                }
                // Named unlike the video — «Frieren_05_AniLibria.mka» next to «[Group] Sousou no Frieren - 05.mkv»:
                // the files of the same episode by the number in their names. Only when nothing was named like the
                // video, so a release that names its files properly is never mixed with this.
                if (episode == null) return emptyList()
                return candidates.asSequence()
                    .filter { episodeNumber(stemOf(it.path)) == episode }
                    .take(MAX_TRACKS)
                    .map { TorrentTrackFile(it.id!!, trackLabel(it.path, videoDirs, null)) }
                    .toList()
            }
            return pick(AUDIO_EXTENSIONS) to pick(SUBTITLE_EXTENSIONS)
        }

        /**
         * «S01E05», «E05», «Ep 05», «серия 05» — the number is said outright. After a season there is no word
         * boundary before the «E», so that case is spelled out.
         */
        private val EPISODE_MARK =
            Regex("""(?:\bs\d{1,2}[\s._-]*e|\be(?:p|pisode)?|\bсери[яию])[\s._\-#]*(\d{1,3})(?!\d)""", RegexOption.IGNORE_CASE)

        /** Parts of a name that are a quality, a codec, a season or a year — not the number of an episode. */
        private val NOISE = Regex(
            "\\d{3,4}p|p\\d{3,4}|\\d{3,4}x\\d{3,4}|x26[45]|h26[45]|hevc|avc|\\d+bits?|aac|ac3|eac3|dts|flac|opus|mp3|" +
                "wav|bd|bdrip|bluray|web|webrip|webdl|hdtv|hdrip|dvdrip|rip|raw|v\\d|s\\d{1,2}|season|сезон|" +
                "360|480|540|576|720|1080|1440|1920|2160|19\\d{2}|20\\d{2}|\\d+ch|\\d+kbps|\\d+[km]b",
        )

        /**
         * The episode a file is of by its name: «[Group] Sousou no Frieren - 05» and «Frieren_05_AniLibria» are both
         * 5. Said outright («S01E05», «Ep 05») it is taken as it is; otherwise it is the last number left once the
         * parts that name a quality, a codec, a season or a year are dropped. Null — the name holds no number.
         */
        internal fun episodeNumber(stem: String): Int? {
            EPISODE_MARK.findAll(stem).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
            return stem.lowercase()
                .split(Regex("[^\\p{L}\\p{N}]+"))
                .filter { it.isNotEmpty() && !NOISE.matches(it) }
                .lastOrNull { token -> token.length <= 3 && token.all { it.isDigit() } }
                ?.toIntOrNull()
        }

        private fun extensionOf(path: String) = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

        private fun stemOf(path: String) = path.substringAfterLast('/').substringBeforeLast('.')

        private fun flat(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

        /**
         * «RUS Sound · AniLibria» for «Release/RUS Sound/[AniLibria]/Ep 05.mka» next to «Release/Ep 05.mkv»; «AniDUB»
         * for «Ep 05.AniDUB.mka». [videoStem] — the file is named like the video: only what it adds is said; null —
         * its whole name is.
         */
        private fun trackLabel(path: String, videoDirs: List<String>, videoStem: String?): String {
            val dirs = path.split('/').dropLast(1)
            val shared = dirs.zip(videoDirs).takeWhile { (a, b) -> a == b }.size
            val stem = stemOf(path)
            // What the name adds to the video's, by its dot-separated parts: «.Crunchyroll.надписи».
            val added = when {
                videoStem == null -> listOf(stem)
                stem.startsWith(videoStem, ignoreCase = true) -> stem.substring(videoStem.length).split('.')
                else -> emptyList()
            }
            // «[AniLibria]» → «AniLibria», «.AniDUB» → «AniDUB»; «Russian (MVO)» stays as it is.
            fun clean(s: String): String {
                val t = s.trim().trim('.', '_', '-', ' ')
                val wrapped = t.length > 2 && ((t.first() == '[' && t.last() == ']') || (t.first() == '(' && t.last() == ')'))
                return if (wrapped) t.substring(1, t.length - 1).trim() else t
            }
            return (dirs.drop(shared) + added).map(::clean).filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.joinToString(" · ")
        }

        /** The address of the server and the hash a stream link of [playLink] points to. */
        fun streamTarget(url: String): Pair<String, String>? {
            val parsed = url.toHttpUrlOrNull() ?: return null
            if (!parsed.encodedPath.startsWith("/stream")) return null
            val hash = parsed.queryParameter("link") ?: return null
            val port = if (parsed.port == HttpUrl.defaultPort(parsed.scheme)) "" else ":${parsed.port}"
            return "${parsed.scheme}://${parsed.host}$port" to hash
        }

        /** A stream of TorrServer: the player may wait long for its first pieces. */
        fun isStream(url: HttpUrl): Boolean =
            url.encodedPath.startsWith("/stream") && url.queryParameter("link") != null && "play" in url.queryParameterNames

        /** The stream of one file: TorrServer downloads the pieces as the player asks for them. */
        fun playLink(base: String, torrent: TorrServerTorrent, index: Int): String {
            val file = torrent.fileStats?.firstOrNull { it.id == index }
            val name = file?.let { File(it.path).name } ?: torrent.title.ifBlank { "video" }
            return "$base/stream/${URLEncoder.encode(name, "UTF-8").replace("+", "%20")}?link=${torrent.hash}&index=$index&play"
        }

        /** What the extension gets back: the files with their indexes, the hash and the trackers. */
        fun toInfo(torrent: TorrServerTorrent, title: String): TorrentInfo {
            val hash = torrent.hash ?: throw IOException("TorrServer не смог открыть торрент")
            val trackers = torrent.trackers.orEmpty()
            return TorrentInfo(
                title.ifBlank { torrent.title },
                torrent.fileStats.orEmpty().map { TorrentFile(it.path, it.id ?: 0, it.length, hash, trackers) },
                hash,
                torrent.torrentSize ?: -1,
                trackers,
            )
        }

        /** «192.168.1.5:8090» → «http://192.168.1.5:8090»; null when it is not an address. */
        fun normalize(address: String): String? {
            val a = address.trim().trimEnd('/')
            if (a.isEmpty() || ' ' in a) return null
            return if (a.startsWith("http://", true) || a.startsWith("https://", true)) a else "http://$a"
        }

        /** General-purpose BitTorrent trackers; source-specific trackers come from the supplied magnet. */
        val DEFAULT_TRACKERS = listOf(
            "udp://tracker.uw0.xyz:6969/announce",
            "udp://exodus.desync.com:6969/announce",
            "udp://explodie.org:6969/announce",
            "udp://open.stealth.si:80/announce",

            "udp://retracker.lanta-net.ru:2710/announce",
            "udp://tracker.dler.org:6969/announce",
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://tracker.tiny-vps.com:6969/announce",
        ).joinToString("\n")
    }
}
