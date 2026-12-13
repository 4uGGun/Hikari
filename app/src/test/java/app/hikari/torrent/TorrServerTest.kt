package app.hikari.torrent

import app.hikari.data.AppSettings
import app.hikari.data.TorrentMode
import eu.kanade.tachiyomi.torrentutils.TorrentUtils
import eu.kanade.tachiyomi.torrentutils.model.TorrentInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class TorrServerTest {
    /** What TorrServer answers when a magnet is added. */
    private val added = """
        {"title":"[Group] Frieren - 05 (1080p).mkv","hash":"0123456789abcdef0123456789abcdef01234567","stat":3,
         "torrent_size":1468006400,"trackers":["udp://tracker.opentrackr.org:1337/announce"],
         "file_stats":[{"id":1,"path":"Frieren/Frieren - 05 (1080p).mkv","length":1468006400},
                       {"id":2,"path":"Frieren/Frieren - 05.ass","length":51200}]}
    """.trimIndent()

    /** What TorrServer really answers to «add» of a magnet: the hash, but no files yet (they come from the peers). */
    private val justAdded = """{"title":"Frieren 05","hash":"0123456789abcdef0123456789abcdef01234567","stat":0,"stat_string":"Torrent added"}"""

    private lateinit var server: MockWebServer
    private val requests = mutableListOf<RecordedRequest>()
    private var settingsSet: String? = null

    /** What the server answers to «list»: the torrents it is busy with. */
    @Volatile
    private var listBody = "[]"

    /** The torrent gets no files from the peers: nobody seeds it. */
    @Volatile
    private var dead = false

    /** The server takes its time answering about torrents (busy hashing, say). */
    @Volatile
    private var slowTorrents = false

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(requests) { requests += request }
                val body = request.body?.utf8().orEmpty()
                return when (request.url.encodedPath) {
                    "/echo" -> MockResponse.Builder().body("MatriX.136").build()
                    // A stream of the player that does not answer yet: it holds its connection.
                    "/hang" -> MockResponse.Builder().headersDelay(10, java.util.concurrent.TimeUnit.SECONDS).body("x").build()
                    "/torrents" -> MockResponse.Builder().addHeader("Content-Type", "application/json")
                        .apply { if (slowTorrents) headersDelay(30, java.util.concurrent.TimeUnit.SECONDS) }
                        .body(
                            when {
                                "\"action\":\"add\"" in body -> justAdded
                                "\"action\":\"list\"" in body -> listBody
                                dead -> justAdded
                                else -> added
                            },
                        ).build()
                    "/settings" -> if ("\"get\"" in body) {
                        MockResponse.Builder().body("""{"CacheSize":67108864,"ConnectionsLimit":25,"DisableUpload":false,"ResponsiveMode":true}""").build()
                    } else {
                        settingsSet = body
                        MockResponse.Builder().build()
                    }
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private val base get() = "http://127.0.0.1:${server.port}"

    /**
     * Asking what a torrent is doing now runs on the short timeouts, not on the minute that adding a magnet is
     * allowed to wait for its peers. The spinner polls this every couple of seconds, one after another: on the
     * «add» timeouts one busy moment of the server froze the line of peers and speed for a minute.
     */
    @Test
    fun askingWhatATorrentIsDoingDoesNotWaitLikeAddingDoes() {
        slowTorrents = true
        val client = TorrServerClient(OkHttpClient())
        var failed = false
        val elapsed = kotlin.system.measureTimeMillis {
            runBlocking {
                try {
                    client.get(base, "0123456789abcdef0123456789abcdef01234567")
                } catch (e: Exception) {
                    failed = true
                }
            }
        }
        assertTrue("медленный ответ должен был оборваться по таймауту", failed)
        val quickMs = TorrServerClient.QUICK_TIMEOUT_S * 1000
        assertTrue("ждали $elapsed мс, а «add» ждёт ${TorrServerClient.ADD_TIMEOUT_S * 1000}", elapsed < quickMs * 2)
    }

    /**
     * Questions to the server are asked, and their answers read, away from the thread that asked. The player
     * polls the peers and the speed from the main one, and reading a body there is a socket read: Android threw
     * NetworkOnMainThreadException for it whenever the answer was not already buffered.
     */
    @Test
    fun theServerIsNotAskedOnTheThreadThatAsked() {
        // callStart runs on whatever thread handed the call to OkHttp — the one this is about. Threads are
        // compared by identity: the coroutine agent adds «@coroutine#N» to their names.
        val asked = java.util.concurrent.CopyOnWriteArrayList<Thread>()
        val base = OkHttpClient.Builder().eventListener(object : okhttp3.EventListener() {
            override fun callStart(call: okhttp3.Call) {
                asked += Thread.currentThread()
            }
        }).build()
        val client = TorrServerClient(base)
        val caller = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "the-caller") }
        var callerThread: Thread? = null
        try {
            runBlocking(caller.asCoroutineDispatcher()) {
                callerThread = Thread.currentThread()
                client.echo(this@TorrServerTest.base)
                client.get(this@TorrServerTest.base, "0123456789abcdef0123456789abcdef01234567")
                client.list(this@TorrServerTest.base)
            }
        } finally {
            caller.shutdownNow()
        }
        assertEquals(3, asked.size)
        assertTrue("запросы ушли с потока вызывающего", asked.none { it === callerThread })
    }

    @Test
    fun linksOfTorrentExtensions() {
        assertTrue(TorrServerClient.isTorrent("magnet:?xt=urn:btih:ABC&index=2"))
        assertTrue(TorrServerClient.isTorrent("https://nyaa.si/download/1.torrent"))
        assertTrue(TorrServerClient.isTorrent("https://nyaa.si/download/1.torrent?key=x"))
        assertFalse(TorrServerClient.isTorrent("https://cdn.example/1080.m3u8"))
        assertEquals(2, TorrServerClient.indexOf("magnet:?xt=urn:btih:ABC&tr=udp%3A%2F%2Fx&index=2"))
        assertNull(TorrServerClient.indexOf("magnet:?xt=urn:btih:ABC"))
        assertNull(TorrServerClient.indexOf("https://nyaa.si/download/1.torrent"))
        assertEquals("http://192.168.1.5:8090", TorrServerClient.normalize(" 192.168.1.5:8090/ "))
        assertEquals("https://ts.example", TorrServerClient.normalize("https://ts.example"))
        assertNull(TorrServerClient.normalize(""))
    }

    @Test
    fun addAndPlayLink() = runBlocking {
        val client = TorrServerClient(OkHttpClient())
        assertEquals("MatriX.136", client.echo(base))
        assertNull(client.echo("http://127.0.0.1:1"))
        val fresh = client.add(base, "magnet:?xt=urn:btih:0123&index=1", "Фрирен — Серия 5")
        assertFalse(fresh.hasInfo)
        val body = requests.first { it.url.encodedPath == "/torrents" }.body!!.utf8()
        assertTrue(body, "\"action\":\"add\"" in body && "\"save_to_db\":false" in body && "Фрирен" in body)
        val torrent = client.get(base, fresh.hash!!)
        assertTrue(torrent.hasInfo)
        assertEquals(
            "$base/stream/Frieren%20-%2005%20%281080p%29.mkv?link=0123456789abcdef0123456789abcdef01234567&index=1&play",
            TorrServerClient.playLink(base, torrent, 1),
        )
        val info = TorrServerClient.toInfo(torrent, "Фрирен 5")
        assertEquals("Фрирен 5", info.title)
        assertEquals(listOf(1, 2), info.files.map { it.indexFile })
        // What the extension turns into a video: a magnet of one file that the player gives back to TorrServer.
        val magnet = info.files.first().toMagnetURI()
        assertTrue(magnet, magnet.startsWith("magnet:?xt=urn:btih:0123456789abcdef") && magnet.endsWith("&index=1"))
        assertEquals(1, TorrServerClient.indexOf(magnet))
    }

    @Test
    fun fileToPlay() {
        fun t(vararg files: Pair<Int, Pair<String, Long>>) = TorrServerTorrent(hash = "h", fileStats = files.map { (id, f) -> TorrServerFile(id, f.first, f.second) })
        val batch = t(1 to ("S/ep01.ass" to 50L), 2 to ("S/ep01.mkv" to 900L), 3 to ("S/ep02.mkv" to 950L), 4 to ("S/cover.jpg" to 2_000L))
        // The file the extension asked for.
        assertEquals(2, TorrServerClient.pickIndex(batch, 2))
        // None or a wrong one: the biggest video, not the biggest file. TorrServer has no file 0.
        assertEquals(3, TorrServerClient.pickIndex(batch, null))
        assertEquals(3, TorrServerClient.pickIndex(batch, 0))
        assertEquals(1, TorrServerClient.pickIndex(t(1 to ("movie.mp4" to 10L)), null))
        assertEquals(1, TorrServerClient.pickIndex(TorrServerTorrent(hash = "h"), null))
    }

    @Test
    fun streamsAndStats() {
        val link = "http://127.0.0.1:8090/stream/ep%2001.mkv?link=abc&index=2&play"
        assertEquals("http://127.0.0.1:8090" to "abc", TorrServerClient.streamTarget(link))
        assertNull(TorrServerClient.streamTarget("https://cdn.example/1.m3u8"))
        assertTrue(TorrServerClient.isStream(okhttp3.HttpUrl.Builder().scheme("http").host("127.0.0.1").port(8090).addPathSegments("stream/x.mkv").addQueryParameter("link", "abc").addQueryParameter("index", "2").addQueryParameter("play", null).build()))
        assertFalse(TorrServerClient.isStream(okhttp3.HttpUrl.Builder().scheme("https").host("cdn.example").addPathSegments("stream/1.mp4").build()))
        val files = listOf(TorrServerFile(1, "ep01.mkv", 900))
        assertEquals("Раздающих: 23 · 1,2 МБ/с", TorrServerClient.statsText(TorrServerTorrent(fileStats = files, activePeers = 30, connectedSeeders = 23, downloadSpeed = 1.2 * 1_048_576)))
        // Before the file list nobody can tell who seeds: the connected peers are only connected.
        assertEquals("Подключено: 4 · 300 КБ/с", TorrServerClient.statsText(TorrServerTorrent(activePeers = 4, downloadSpeed = 300.0 * 1024)))
        assertNull(TorrServerClient.statsText(TorrServerTorrent()))
    }

    @Test
    fun dubsAndSubtitlesInFilesOfTheirOwn() {
        fun t(vararg paths: String) = TorrServerTorrent(hash = "h", fileStats = paths.mapIndexed { i, p -> TorrServerFile(i + 1, p, 100) })
        val batch = t(
            "[Moozzi2] Frieren [BD]/Fonts/Arial.ttf",
            "[Moozzi2] Frieren [BD]/Frieren - 01.mkv",
            "[Moozzi2] Frieren [BD]/Frieren - 02.mkv",
            "[Moozzi2] Frieren [BD]/Frieren - 10.mkv",
            "[Moozzi2] Frieren [BD]/RUS Sound/[AniLibria]/Frieren - 01.mka",
            "[Moozzi2] Frieren [BD]/RUS Sound/[AniLibria]/Frieren - 02.mka",
            "[Moozzi2] Frieren [BD]/RUS Sound/[JAM Club]/Frieren - 01.mka",
            "[Moozzi2] Frieren [BD]/RUS Sound/Frieren - 01.AniDUB.mka",
            "[Moozzi2] Frieren [BD]/RUS Sound/Frieren - 10.mka",
            "[Moozzi2] Frieren [BD]/Rus Subs/[Crunchyroll]/Frieren - 01.ass",
            "[Moozzi2] Frieren [BD]/Rus Subs/[Crunchyroll]/Frieren - 02.ass",
        )
        // The first episode: its own dubs and subtitles, not those of the second or the tenth.
        val (audio, subs) = TorrServerClient.companions(batch, 2)
        assertEquals(listOf(5 to "RUS Sound · AniLibria", 7 to "RUS Sound · JAM Club", 8 to "RUS Sound · AniDUB"), audio.map { it.id to it.label })
        assertEquals(listOf(10 to "Rus Subs · Crunchyroll"), subs.map { it.id to it.label })
        assertEquals(listOf(9), TorrServerClient.companions(batch, 4).first.map { it.id })
        // A film: every audio file goes with its only video.
        val film = t("Your Name/Your Name.mkv", "Your Name/Audio/Russian (MVO).mka", "Your Name/Your Name.rus.mka", "Your Name/Your Name.srt")
        val (filmAudio, filmSubs) = TorrServerClient.companions(film, 1)
        assertEquals(listOf("Audio · Russian (MVO)", "rus"), filmAudio.map { it.label })
        assertEquals(listOf(4 to ""), filmSubs.map { it.id to it.label })
        // A single file, or a file the torrent does not have: nothing to add.
        assertEquals(emptyList<TorrentTrackFile>() to emptyList<TorrentTrackFile>(), TorrServerClient.companions(t("movie.mkv"), 1))
        assertEquals(emptyList<TorrentTrackFile>() to emptyList<TorrentTrackFile>(), TorrServerClient.companions(batch, 99))
    }

    @Test
    fun theNumberOfTheEpisodeIsReadFromTheName() {
        // Said outright.
        assertEquals(5, TorrServerClient.episodeNumber("[SubsPlease] Frieren - S01E05"))
        assertEquals(5, TorrServerClient.episodeNumber("Frieren.E05"))
        assertEquals(5, TorrServerClient.episodeNumber("Frieren Ep 05 [1080p]"))
        assertEquals(5, TorrServerClient.episodeNumber("Фрирен серия 05"))
        // By the last number left once the quality, the codec, the season and the year are dropped.
        assertEquals(5, TorrServerClient.episodeNumber("[Group] Sousou no Frieren - 05"))
        assertEquals(5, TorrServerClient.episodeNumber("Frieren_05_AniLibria"))
        assertEquals(5, TorrServerClient.episodeNumber("Frieren - 05 [BDRip 1920x1080 x264 FLAC]"))
        assertEquals(5, TorrServerClient.episodeNumber("Frieren S2 - 05 (2024) [720p]"))
        assertEquals(105, TorrServerClient.episodeNumber("One Piece - 105 [480p]"))
        // Nothing that is a number of an episode.
        assertNull(TorrServerClient.episodeNumber("Frieren OP"))
        assertNull(TorrServerClient.episodeNumber("Opening [1080p]"))
    }

    @Test
    fun dubsNamedUnlikeTheVideoAreFoundByTheEpisode() {
        fun t(vararg paths: String) = TorrServerTorrent(hash = "h", fileStats = paths.mapIndexed { i, p -> TorrServerFile(i + 1, p, 100) })
        val mixed = t(
            "Frieren/[Erai-raws] Sousou no Frieren - 05 [1080p].mkv",
            "Frieren/[Erai-raws] Sousou no Frieren - 06 [1080p].mkv",
            "Frieren/Sound/Frieren_05_AniLibria.mka",
            "Frieren/Sound/Frieren_06_AniLibria.mka",
            "Frieren/Sound/Frieren_05_AniDUB.mka",
            "Frieren/Subs/Frieren_05_Crunchyroll.ass",
        )
        // The dub files are named nothing like the video, so they are taken by the episode in their names —
        // the fifth only, not the sixth.
        val (audio, subs) = TorrServerClient.companions(mixed, 1)
        assertEquals(listOf(3 to "Sound · Frieren_05_AniLibria", 5 to "Sound · Frieren_05_AniDUB"), audio.map { it.id to it.label })
        assertEquals(listOf(6 to "Subs · Frieren_05_Crunchyroll"), subs.map { it.id to it.label })
        assertEquals(listOf(4), TorrServerClient.companions(mixed, 2).first.map { it.id })

        // A release that names its files like the video is never mixed with the fallback: «Frieren - 01.mka» goes
        // with «Frieren - 01.mkv», and «Dub 1.mka» (which reads as episode 1 too) is left alone.
        val named = t(
            "F/Frieren - 01.mkv",
            "F/Frieren - 02.mkv",
            "F/Frieren - 01.mka",
            "F/Dub 1.mka",
        )
        assertEquals(listOf(3), TorrServerClient.companions(named, 1).first.map { it.id })
        // The video says no episode of its own: nothing is guessed for it.
        val unnumbered = t("F/Special.mkv", "F/Frieren - 02.mkv", "F/Frieren_05_AniLibria.mka")
        assertEquals(emptyList<TorrentTrackFile>(), TorrServerClient.companions(unnumbered, 1).first)
    }

    /** A fake TorrServer engine: «starts» on the port of the mock server. */
    private inner class FakeEngine : TorrEngine {
        var started = 0
        var stopped = 0
        var trackers = ""
        override fun start(port: String, path: String): Int {
            started++
            return server.port
        }
        override fun stop() {
            stopped++
        }
        override fun addTrackers(trackers: String) {
            this.trackers = trackers
        }
    }

    /**
     * Waits until the manager has asked the server [polls] more times — that is, its loop has run that often and
     * has seen whatever the test just changed. Waiting a fixed number of milliseconds instead makes the checks
     * below depend on how fast the machine is.
     */
    private fun afterPolls(polls: Int = 2) {
        fun asked() = synchronized(requests) { requests.count { it.url.encodedPath == "/torrents" } }
        val target = asked() + polls
        waitFor { asked() >= target }
    }

    private fun waitFor(timeoutMs: Long = 3_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() > end) fail("не дождались")
            Thread.sleep(10)
        }
    }

    @Test
    fun keptWhileSomeoneWatches() = runBlocking {
        val engine = FakeEngine()
        val now = java.util.concurrent.atomic.AtomicLong(0)
        val m = TorrServerManager(
            Files.createTempDirectory("torr").toFile(),
            { AppSettings(torrentMode = TorrentMode.BUILT_IN, torrentStopMinutes = 1) },
            TorrServerClient(OkHttpClient()),
            CoroutineScope(Dispatchers.Default),
            engine,
            pollMs = 20,
            clock = { now.get() },
        )
        // A player of another app reads a torrent: the server lists it as working, and it is kept however long.
        listBody = """[{"title":"Фрирен — Серия 5","hash":"0123","stat":3,"download_speed":1258291.2,"active_peers":12,"connected_seeders":5},
            {"title":"старый","hash":"4567","stat":5}]"""
        assertTrue(m.start().isSuccess)
        assertTrue(m.status.value.local)
        waitFor { m.active.value.isNotEmpty() }
        assertEquals(listOf("Фрирен — Серия 5"), m.active.value.map { it.title })
        now.addAndGet(10 * 60_000)
        afterPolls()
        assertTrue(m.status.value.running)
        // Nothing is read, but the player of Hikari is open: kept too.
        listBody = "[]"
        m.acquire()
        waitFor { m.active.value.isEmpty() }
        now.addAndGet(10 * 60_000)
        afterPolls()
        assertTrue(m.status.value.running)
        // The player closed: the server stops by itself a minute after, not before.
        m.release()
        afterPolls()
        now.addAndGet(59_000)
        afterPolls()
        assertTrue(m.status.value.running)
        now.addAndGet(2_000)
        waitFor { !m.status.value.running }
        assertEquals(1, engine.stopped)
        assertTrue(m.active.value.isEmpty())
        // «Нет»: never by itself.
        assertFalse(TorrServerManager.idleLongEnough(0, 0, Long.MAX_VALUE))
    }

    @Test
    fun torrentiosEpisodeOfABatchWithExternalDubs() {
        // A part of «Sousou no Frieren [RUS(ext)] BDRemux» of RuTracker as TorrServer lists it: the torrent's name
        // first, by path. Torrentio means the 5th episode by «index=602» — 602nd file of the torrent's own order.
        val paths = listOf(
            "Bonus/Preview/[anti-raws]Sousou no Frieren ep.05 preview[BDRemux].mkv",
            "RUS Sound/[AniLibria]/[anti-raws]Sousou no Frieren ep.04[BDRemux].AniLibria.mka",
            "RUS Sound/[AniLibria]/[anti-raws]Sousou no Frieren ep.05[BDRemux].AniLibria.mka",
            "RUS Sound/[Студийная Банда]/[anti-raws]Sousou no Frieren ep.05[BDRemux].Студийная Банда.mka",
            "RUS Subs/[Apostol]/[anti-raws]Sousou no Frieren Maru-Maru no Mahou ep.05[BDRemux].Apostol.ass",
            "RUS Subs/[Crunchyroll]/[anti-raws]Sousou no Frieren ep.05[BDRemux].Crunchyroll.ass",
            "RUS Subs/[Crunchyroll]/надписи/[anti-raws]Sousou no Frieren ep.05[BDRemux].Crunchyroll.надписи.ass",
            "Scans/Vol.1/001.jpg",
            "Specials/[anti-raws]Sousou no Frieren Maru-Maru no Mahou ep.05[BDRemux].mkv",
            "[anti-raws]Sousou no Frieren ep.04[BDRemux].mkv",
            "[anti-raws]Sousou no Frieren ep.05[BDRemux].mkv",
            "[anti-raws]Sousou no Frieren ep.06[BDRemux].mkv",
        )
        val files = paths.mapIndexed { i, p -> TorrServerFile(i + 1, "Sousou no Frieren/$p", if (p.endsWith(".mkv")) 2_000L else 100L) }
            .toMutableList()
        // Up to the 602nd file — scans, and the biggest video elsewhere: neither the number nor the size tells.
        files += (13..602).map { TorrServerFile(it, "Sousou no Frieren/Scans/Vol.2/%03d.jpg".format(it), 50L) }
        files[11] = files[11].copy(length = 9_000L)
        val torrent = TorrServerTorrent(hash = "ce494a5dd4d25f306ec73ff58ffe9720e689e66d", fileStats = files)
        val episode = TorrServerClient.pickIndex(torrent, wanted = null, file = "[anti-raws]Sousou no Frieren ep.05[BDRemux].mkv")
        assertEquals("Sousou no Frieren/[anti-raws]Sousou no Frieren ep.05[BDRemux].mkv", files.first { it.id == episode }.path)
        // The number alone would have been a scan.
        assertTrue(files.first { it.id == TorrServerClient.pickIndex(torrent, 602) }.path.endsWith(".jpg"))
        // A file in a folder, as Torrentio writes it.
        assertEquals(9, TorrServerClient.pickIndex(torrent, null, "Specials/[anti-raws]Sousou no Frieren Maru-Maru no Mahou ep.05[BDRemux].mkv"))
        // Its Russian dubs and subtitles, not those of the 4th episode or of the special.
        val (audio, subs) = TorrServerClient.companions(torrent, episode)
        assertEquals(listOf("RUS Sound · AniLibria", "RUS Sound · Студийная Банда"), audio.map { it.label })
        assertEquals(listOf("RUS Subs · Crunchyroll", "RUS Subs · Crunchyroll · надписи"), subs.map { it.label })
    }

    @Test
    fun torrentsNotWatchedAreClosed() = runBlocking {
        val m = manager(AppSettings(torrentMode = TorrentMode.BUILT_IN))
        assertTrue(m.start().isSuccess)
        fun drops() = synchronized(requests) { requests.filter { "\"action\":\"drop\"" in it.body?.utf8().orEmpty() }.map { it.body!!.utf8() } }
        // The player gave up on a torrent nobody seeds: it is closed, or the server would look for its peers forever.
        dead = true
        val gaveUp = kotlinx.coroutines.withTimeoutOrNull(1_500) { m.stream("magnet:?xt=urn:btih:0123", "Фрирен") }
        assertNull(gaveUp)
        assertEquals(1, drops().size)
        assertTrue(drops().single(), "0123456789abcdef0123456789abcdef01234567" in drops().single())
        // Another torrent plays: the one before is closed by its hash.
        dead = false
        val stream = m.stream("magnet:?xt=urn:btih:0123", "Фрирен")
        assertEquals("0123456789abcdef0123456789abcdef01234567", stream.hash)
        m.drop("feedface")
        assertTrue(drops().last(), "\"hash\":\"feedface\"" in drops().last())
        m.stop()
    }

    @Test
    fun theServerAnswersWhilePlayersStreamFromIt() = runBlocking {
        // Five streams of a player hold the common limit of requests to 127.0.0.1…
        val shared = OkHttpClient()
        repeat(5) { shared.newCall(okhttp3.Request.Builder().url("$base/hang").build()).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) {}
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) = response.close()
        }) }
        Thread.sleep(200)
        // …and the questions to TorrServer (the peers and speed under the spinner, the notification) still get answers.
        val answer = kotlinx.coroutines.withTimeoutOrNull(3_000) { TorrServerClient(shared).get(base, "0123") }
        assertTrue(answer?.hasInfo == true)
        shared.dispatcher.cancelAll()
    }

    @Test
    fun describesTheBuiltInServerNotification() {
        assertEquals("Ничего не качает · выключится через 5 мин", TorrServerService.describe(emptyList(), 5).first)
        assertEquals("Ничего не качает", TorrServerService.describe(emptyList(), 0).first)
        val watched = TorrServerTorrent(title = "Фрирен — Серия 5", downloadSpeed = 1.2 * 1_048_576, uploadSpeed = 40.0 * 1024, activePeers = 12, connectedSeeders = 5, stat = 3)
        val (line, details) = TorrServerService.describe(listOf(watched, TorrServerTorrent(title = "другой", stat = 3)), 5)
        assertEquals("↓ 1,2 МБ/с · ↑ 40 КБ/с · раздающих 5 · подключено 12 · Фрирен — Серия 5", line)
        assertEquals("Фрирен — Серия 5\n↓ 1,2 МБ/с · ↑ 40 КБ/с · раздающих 5 · подключено 12\nЕщё 1 торрент", details)
    }

    private fun manager(settings: AppSettings, engine: TorrEngine = FakeEngine()): TorrServerManager {
        val dir: File = Files.createTempDirectory("torr").toFile()
        return TorrServerManager(dir, { settings }, TorrServerClient(OkHttpClient()), CoroutineScope(Dispatchers.Unconfined), engine)
    }

    /** «Торренты через туннель»: the built-in server gets the proxy for all its traffic, and loses it when it is off. */
    @Test
    fun torrentsGoThroughTheProxy() = runBlocking {
        var proxy: String? = "socks5://127.0.0.1:41000"
        val m = TorrServerManager(
            Files.createTempDirectory("torr").toFile(),
            { AppSettings(torrentMode = TorrentMode.BUILT_IN) },
            TorrServerClient(OkHttpClient()),
            CoroutineScope(Dispatchers.Unconfined),
            FakeEngine(),
            proxyUrl = { proxy },
        )
        assertTrue(m.start().isSuccess)
        val on = settingsSet!!
        assertTrue(on, "\"EnableProxy\":true" in on && "\"ProxyURL\":\"socks5://127.0.0.1:41000\"" in on && "\"ProxyMode\":\"full\"" in on)
        proxy = null
        m.applySettings()
        val off = settingsSet!!
        assertTrue(off, "\"EnableProxy\":false" in off && "\"ProxyURL\":\"\"" in off)
        m.stop()
    }

    @Test
    fun builtInStartsWhenNeeded() = runBlocking {
        val engine = FakeEngine()
        val m = manager(AppSettings(torrentMode = TorrentMode.BUILT_IN, torrentTrackers = "udp://a\n\nudp://b", torrentCacheMb = 256, torrentUpload = false), engine)
        assertFalse(m.status.value.running)
        // The magnet comes without files: the stream waits for them and plays the file asked for.
        val stream = m.stream("magnet:?xt=urn:btih:0123&index=1", "Фрирен")
        val url = stream.url
        // The subtitles of the episode («Frieren/Frieren - 05.ass») are its second file.
        assertEquals(listOf("$base/stream/Frieren%20-%2005.ass?link=0123456789abcdef0123456789abcdef01234567&index=2&play"), stream.subtitles.map { it.url })
        assertTrue(stream.audio.isEmpty())
        assertTrue(url, url.startsWith("$base/stream/") && url.endsWith("&index=1&play"))
        assertEquals(1, engine.started)
        assertEquals("udp://a,\nudp://b", engine.trackers)
        // The cache and the upload of Hikari's settings went to the server.
        val sets = settingsSet!!
        assertTrue(sets, "\"action\":\"set\"" in sets && "268435456" in sets && "\"DisableUpload\":true" in sets && "\"ResponsiveMode\":true" in sets)
        // Without an index: the biggest video.
        assertTrue(m.stream("magnet:?xt=urn:btih:0123", "Фрирен").url.endsWith("&index=1&play"))
        assertTrue(m.status.value.running)
        assertEquals("MatriX.136", m.status.value.version)
        // Running already: not started again.
        m.info("magnet:?xt=urn:btih:0123", "Фрирен")
        assertEquals(1, engine.started)
        m.stop()
        assertEquals(1, engine.stopped)
        assertFalse(m.status.value.running)
    }

    @Test
    fun strictFileChoiceDoesNotFallBackToAnotherEpisode() = runBlocking {
        val m = manager(AppSettings(torrentMode = TorrentMode.BUILT_IN))
        val link = "magnet:?xt=urn:btih:0123"
        try {
            val stream = m.stream(link, "Серия 5", selectIndex = { files ->
                files.singleOrNull { it.path.endsWith(" - 05 (1080p).mkv") }?.id
            })
            assertTrue(stream.url, stream.url.endsWith("&index=1&play"))
            try {
                m.stream(link, "Серия 6", selectIndex = { files ->
                    files.singleOrNull { it.path.endsWith(" - 06 (1080p).mkv") }?.id
                })
                fail("A missing episode must not play the largest file")
            } catch (_: TorrentEpisodeMissingException) {
                assertTrue(synchronized(requests) {
                    requests.any { "\"action\":\"drop\"" in it.body?.utf8().orEmpty() }
                })
            }
        } finally {
            m.stop()
        }
    }

    @Test
    fun ownServerAndOff() = runBlocking {
        val remote = manager(AppSettings(torrentMode = TorrentMode.REMOTE, torrentAddress = "127.0.0.1:${server.port}"))
        // An extension asks what is inside: it gets the files even though «add» answered without them.
        val info: TorrentInfo = remote.info("magnet:?xt=urn:btih:0123", "Фрирен")
        assertEquals(2, info.files.size)
        val off = manager(AppSettings(torrentMode = TorrentMode.OFF))
        try {
            off.info("magnet:?xt=urn:btih:0123", "Фрирен")
            fail("torrents are off")
        } catch (e: TorrentsOffException) {
            assertTrue(e.message!!.contains("Торренты выключены"))
        }
        val noAddress = manager(AppSettings(torrentMode = TorrentMode.REMOTE, torrentAddress = ""))
        try {
            noAddress.info("magnet:?xt=urn:btih:0123", "Фрирен")
            fail("no address")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("адрес"))
        }
    }

    @Test
    fun extensionsOfBothKindsReachTheBackend() = runBlocking {
        val info = TorrentInfo("t", emptyList(), "hash", 1)
        TorrentUtils.backend = { _, _ -> info }
        try {
            assertEquals(info, TorrentUtils.getTorrentInfo("magnet:?xt=urn:btih:hash", "t"))
            // Extensions built for forks without suspend call the plain JVM method getTorrentInfo(String, String).
            val blocking = TorrentUtils::class.java.getMethod("getTorrentInfo", String::class.java, String::class.java)
            assertEquals(info, blocking.invoke(TorrentUtils, "magnet:?xt=urn:btih:hash", "t"))
        } finally {
            TorrentUtils.backend = null
        }
    }
}
