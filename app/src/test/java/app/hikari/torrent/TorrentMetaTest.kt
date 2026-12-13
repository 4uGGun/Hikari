package app.hikari.torrent

import app.hikari.player.VideoChoices
import app.hikari.torrent.TorrentMeta.Companion.with
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import kotlin.concurrent.thread

class TorrentMetaTest {
    /** A tiny bencode writer for the tests. */
    private fun ben(v: Any): ByteArray = ByteArrayOutputStream().also { out ->
        fun w(x: Any) {
            when (x) {
                is Int -> out.write("i${x}e".toByteArray())
                is Long -> out.write("i${x}e".toByteArray())
                is String -> x.toByteArray().let { out.write("${it.size}:".toByteArray()); out.write(it) }
                is ByteArray -> { out.write("${x.size}:".toByteArray()); out.write(x) }
                is List<*> -> { out.write('l'.code); x.forEach { w(it!!) }; out.write('e'.code) }
                is Map<*, *> -> { out.write('d'.code); x.entries.sortedBy { it.key as String }.forEach { (k, value) -> w(k as String); w(value!!) }; out.write('e'.code) }
            }
        }
        w(v)
    }.toByteArray()

    @Test
    fun magnetOfNyaa() {
        val magnet = "magnet:?xt=urn:btih:0123456789ABCDEF0123456789ABCDEF01234567" +
            "&dn=%5BSubsPlease%5D%20Sousou%20no%20Frieren%20-%2005%20%281080p%29%20%5BHEVC%5D.mkv&xl=1503238553" +
            "&tr=http%3A%2F%2Fnyaa.tracker.wf%3A7777%2Fannounce&tr=udp%3A%2F%2Fopen.stealth.si%3A80%2Fannounce"
        val m = TorrentMeta.parse("Episode 5", magnet)
        assertEquals("0123456789abcdef0123456789abcdef01234567", m.hash)
        assertNull(m.site)
        assertEquals("SubsPlease", m.group)
        assertEquals(1503238553L, m.sizeBytes)
        assertEquals(listOf("1080p", "HEVC"), m.tags)
        assertEquals(2, m.trackers.size)
        assertFalse(m.peersChecked)
        assertEquals("1,4 ГБ", TorrentMeta.sizeText(m.sizeBytes!!))
    }

    @Test
    fun whatTheExtensionWrote() {
        val en = TorrentMeta.parse("[Erai-raws] Frieren - 05 [1080p][Multiple Subtitle] | Seeders: 125 | Leechers: 12 | 1.4 GiB", "https://nyaa.si/download/1.torrent")
        assertEquals(125, en.seeders)
        assertEquals(12, en.leechers)
        assertEquals((1.4 * (1L shl 30)).toLong(), en.sizeBytes)
        assertEquals("nyaa.si", en.site)
        assertEquals("Erai-raws", en.group)
        assertTrue(en.peersChecked)
        assertEquals("[Erai-raws] Frieren - 05 [1080p][Multiple Subtitle]", en.name)
        val ru = TorrentMeta.parse("[AniLibria.TV] Провожающая в последний путь Фрирен [WEBRip 1080p HEVC 10-bit] • Сиды: 45 • 1,2 ГБ", "https://anilibria.tv/upload/torrents/1.torrent")
        assertEquals(45, ru.seeders)
        assertEquals("anilibria.tv", ru.site)
        assertEquals("AniLibria", ru.group)
        assertEquals(listOf("1080p", "HEVC", "10-bit", "WEB"), ru.tags)
        // Base32 hashes of older magnets.
        assertEquals(40, TorrentMeta.hashOf("urn:btih:AERUKZ4JVPG66AJDIVTYTK6N54ASGRLH")!!.length)
    }

    @Test
    fun torrentioTitles() {
        // What Torrentio gives for «Your Name» (the extension puts the quality line first and the hash for «dn»).
        fun magnet(hash: String) = "magnet:?xt=urn:btih:$hash&dn=$hash&tr=http://nyaa.tracker.wf:7777/announce&tr=udp://open.stealth.si:80/announce&index=0"
        val ru = TorrentMeta.parse(
            "4k HDR\nТвоё имя / Kimi no Na wa. / Your Name. [Movie] [RUS(int) JAP+Sub] [2016 BDRip HDR10] [2160p]\n" +
                "[Beatrice-Raws] Kimi no Na wa [BDRip 3840x2160 HEVC HDR DTSHD].mkv\n👤 66 💾 18.07 GB ⚙️ Rutracker\n🇷🇺",
            magnet("a81404f2b3831175020bccfc57e1a27744c5f174"),
        )
        assertEquals("Твоё имя / Kimi no Na wa. / Your Name. [Movie] [RUS(int) JAP+Sub] [2016 BDRip HDR10] [2160p]", ru.name)
        assertEquals(66, ru.seeders)
        // The site counts only the seeders: the trackers are still asked who downloads.
        assertNull(ru.leechers)
        assertFalse(ru.peersChecked)
        assertEquals((18.07 * (1L shl 30)).toLong(), ru.sizeBytes)
        assertEquals("Rutracker", ru.site)
        assertTrue("2160p" in ru.tags)
        // The file is the line under the name; Torrentio's own `index` is not TorrServer's.
        assertEquals("[Beatrice-Raws] Kimi no Na wa [BDRip 3840x2160 HEVC HDR DTSHD].mkv", ru.file)
        assertFalse(ru.serverIndex)
        val episode = TorrentMeta.parse(
            "1080p\nФрирен провожающая в последний путь / Sousou no Frieren (ТВ-1) [TV+Special] [RUS(ext)] [2023 BDRemux] [1080p]\n" +
                "[anti-raws]Sousou no Frieren ep.05[BDRemux].mkv\n👤 12 💾 7.9 GB ⚙️ Rutracker\n🇷🇺",
            "magnet:?xt=urn:btih:ce494a5dd4d25f306ec73ff58ffe9720e689e66d&dn=ce494a5dd4d25f306ec73ff58ffe9720e689e66d&index=602",
        )
        assertEquals("[anti-raws]Sousou no Frieren ep.05[BDRemux].mkv", episode.file)
        val nyaa = TorrentMeta.parse(
            "1080p HDR\n[Beatrice-Raws] Kimi no Na wa / Your Name [BDRip 1920x1080 HEVC HDR]\n👤 56 💾 2.1 GB ⚙️ NyaaSi",
            magnet("6c74cf5467264b7ac7b8aa30e031823cd8335361"),
        )
        assertEquals("Beatrice-Raws", nyaa.group)
        // One file: none named.
        assertNull(nyaa.file)
        assertEquals("NyaaSi", nyaa.site)
        assertEquals(56, nyaa.seeders)
        // The site of the torrent, not of the first tracker the extension put into every magnet.
        assertEquals("1337x", TorrentMeta.parse("1080p\nYour Name (2016) [1080p]\n👤 8 💾 15.73 GB ⚙️ 1337x", magnet("3868a8cc3ed6678aeb13c27c86def7e16dfc28f8")).site)
        // A hash for the name is no name.
        val bare = TorrentMeta.parse("Серия 5", magnet("cf7375a5968d16bb4e24da0edfed669f411fc081"))
        assertEquals("Серия 5", bare.name)
        // Not Torrentio: the index is TorrServer's (an extension that asked it).
        assertTrue(bare.serverIndex)
        assertNull(bare.file)
    }

    /**
     * Torrentio changed its icons. The parse must not quietly start reading its index as TorrServer's — that
     * plays the wrong file of a batch. Losing the icons may cost the numbers; it must not cost the episode.
     */
    @Test
    fun aTorrentioFormatThatChangedStillDoesNotLoseTheEpisode() {
        val magnet = "magnet:?xt=urn:btih:ce494a5dd4d25f306ec73ff58ffe9720e689e66d&index=602"
        val name = "Фрирен провожающая в последний путь / Sousou no Frieren (ТВ-1) [TV+Special] [RUS(ext)] [2023 BDRemux] [1080p]"
        val file = "[anti-raws]Sousou no Frieren ep.05[BDRemux].mkv"

        // Different icons, same shape: the size and the seeders still mark the line.
        val swapped = TorrentMeta.parse("1080p\n$name\n$file\n👥 12 🗄 7.9 GB 🌐 Rutracker\n🇷🇺", magnet)
        assertEquals(name, swapped.name)
        assertEquals(file, swapped.file)
        assertEquals(12, swapped.seeders)
        assertFalse(swapped.serverIndex)

        // No icons at all, worded instead.
        val worded = TorrentMeta.parse("1080p\n$name\n$file\nSeeders: 12 · 7.9 GB · Rutracker\n🇷🇺", magnet)
        assertEquals(name, worded.name)
        assertEquals(file, worded.file)
        assertEquals(12, worded.seeders)
        assertEquals("Rutracker", worded.site)
        assertFalse(worded.serverIndex)

        // The worst case: the line is gone entirely. The numbers go with it, but the name, the file and — above
        // all — «the index is not TorrServer's» survive, because the title is still written in several lines.
        val gone = TorrentMeta.parse("1080p\n$name\n$file\n🇷🇺", magnet)
        assertEquals(name, gone.name)
        assertEquals(file, gone.file)
        assertFalse(gone.serverIndex)

        // An added line between the name and the stats does not hide the file either.
        val extra = TorrentMeta.parse("1080p\n$name\nRelease group: anti-raws\n$file\n👤 12 💾 7.9 GB ⚙️ Rutracker", magnet)
        assertEquals(file, extra.file)
    }

    @Test
    fun sourceLabelDoesNotNeedABuiltInSite() {
        val url = "https://downloads.example.org/1.torrent"
        assertEquals("Independent Archive", TorrentMeta.parse("Show\n👤 12 💾 7.9 GB ⚙️ Independent Archive", url).site)
        assertEquals("downloads.example.org", TorrentMeta.parse("Show\nSeeders: 12 - 7.9 GB", url).site)
    }

    @Test
    fun theNumbersAreReadFromTheStatsLineNotTheName() {
        // The name holds «S: 300» and a size of its own; the stats line is what counts.
        val m = TorrentMeta.parse(
            "1080p\nShow S: 300 [15.73 GB edition]\nShow - 05.mkv\n👤 8 💾 2.1 GB ⚙️ Nyaa",
            "magnet:?xt=urn:btih:3868a8cc3ed6678aeb13c27c86def7e16dfc28f8",
        )
        assertEquals(8, m.seeders)
        assertEquals((2.1 * (1L shl 30)).toLong(), m.sizeBytes)
    }

    @Test
    fun aSeasonIsNoSeeders() {
        // «S2» is the second season: not «2 раздают», and it stays in the name; the trackers are asked.
        val s2 = TorrentMeta.parse("[SubsPlease] Sousou no Frieren S2 - 05 (1080p)", "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567")
        assertNull(s2.seeders)
        assertFalse(s2.peersChecked)
        assertEquals("[SubsPlease] Sousou no Frieren S2 - 05 (1080p)", s2.name)
        assertNull(TorrentMeta.parse("Frieren L2 Edition", "https://nyaa.si/download/1.torrent").leechers)
        // With a colon the letters are what extensions write.
        val sl = TorrentMeta.parse("Frieren - 05 | S: 125 | L: 12", "https://nyaa.si/download/1.torrent")
        assertEquals(125, sl.seeders)
        assertEquals(12, sl.leechers)
        assertEquals(45, TorrentMeta.parse("Фрирен • Сиды: 45", "https://anilibria.tv/1.torrent").seeders)
        assertEquals(7, TorrentMeta.parse("Frieren ↑7 ↓2", "https://nyaa.si/download/1.torrent").seeders)
    }

    @Test
    fun torrentFileTellsTheFiles() {
        val info = mapOf(
            "name" to "Frieren",
            "piece length" to 262144,
            "pieces" to ByteArray(20),
            "files" to listOf(
                mapOf("length" to 1_000_000L, "path" to listOf("Frieren - 01.mkv")),
                mapOf("length" to 50_000L, "path" to listOf("RUS Sound", "[AniLibria]", "Frieren - 01.mka")),
            ),
        )
        val bytes = ben(mapOf("announce" to "http://tracker.anilibria.tv/announce", "info" to info))
        val file = TorrentFileInfo.parse(bytes)
        assertEquals(Bencode.sha1Hex(ben(info)), file.hash)
        assertEquals(listOf("Frieren/Frieren - 01.mkv", "Frieren/RUS Sound/[AniLibria]/Frieren - 01.mka"), file.files.map { it.first })
        assertEquals(1_050_000L, file.size)
        val meta = TorrentMeta.parse("Серия 1", "https://anilibria.tv/1.torrent").with(file)
        assertEquals(file.hash, meta.hash)
        assertEquals(2, meta.files)
        assertEquals(listOf("http://tracker.anilibria.tv/announce"), meta.trackers)
    }

    @Test
    fun trackersCountThePeers() = runBlocking {
        assertEquals("http://t.example:7777/scrape", TrackerScrape.scrapeUrl("http://t.example:7777/announce"))
        assertEquals("http://t.example/scrape.php?passkey=1", TrackerScrape.scrapeUrl("http://t.example/announce.php?passkey=1"))
        assertNull(TrackerScrape.scrapeUrl("http://t.example/tracker"))
        val hash = "0123456789abcdef0123456789abcdef01234567"
        val raw = TrackerScrape.hexToBytes(hash)!!
        // HTTP: the bencoded files → hash → complete / incomplete.
        val server = MockWebServer()
        server.enqueue(MockResponse.Builder().body(Buffer().write(ben(mapOf("files" to mapOf(String(raw, Charsets.ISO_8859_1) to mapOf("complete" to 125, "downloaded" to 900, "incomplete" to 12)))))).build())
        server.start()
        // UDP: a fake tracker on a local port that speaks BEP 15.
        val udp = DatagramSocket(0, InetAddress.getLoopbackAddress())
        val worker = thread {
            val buf = ByteArray(256)
            repeat(2) {
                val p = DatagramPacket(buf, buf.size)
                udp.receive(p)
                val req = ByteBuffer.wrap(buf, 0, p.length)
                val answer = if (p.length == 16) {
                    req.long; req.int
                    ByteBuffer.allocate(16).putInt(0).putInt(req.int).putLong(42L).array()
                } else {
                    req.long; req.int
                    ByteBuffer.allocate(20).putInt(2).putInt(req.int).putInt(300).putInt(5000).putInt(30).array()
                }
                udp.send(DatagramPacket(answer, answer.size, p.socketAddress))
            }
        }
        try {
            val scrape = TrackerScrape(OkHttpClient())
            assertEquals(Peers(125, 12), scrape.peers(hash, listOf(server.url("/announce").toString())))
            val request = server.takeRequest()
            assertEquals("/scrape", request.url.encodedPath)
            assertTrue(request.url.encodedQuery!!.startsWith("info_hash=%01%23%45%67"))
            assertEquals(Peers(300, 30), scrape.peers(hash, listOf("udp://127.0.0.1:${udp.localPort}/announce")))
            assertNull(scrape.peers(hash, listOf("magnet:nope")))
            // A tracker that never saw the torrent answers 0 and 0: that is «unknown», not «dead».
            server.enqueue(MockResponse.Builder().body(Buffer().write(ben(mapOf("files" to mapOf(String(raw, Charsets.ISO_8859_1) to mapOf("complete" to 0, "incomplete" to 0)))))).build())
            assertNull(scrape.peers(hash, listOf(server.url("/announce").toString())))
        } finally {
            worker.join(3_000)
            udp.close()
            server.close()
        }
    }

    @Test
    fun torrentsAreOneChoice() {
        fun v(title: String) = Video("magnet:?xt=urn:btih:${title.hashCode().toUInt().toString(16).padStart(40, '0')}&dn=${title.replace(" ", "%20")}", title)
        val choices = VideoChoices.of(
            listOf(
                "Nyaa" to listOf(
                    v("[SubsPlease] Frieren - 05 (1080p)"), v("[SubsPlease] Frieren - 05 (720p)"),
                    v("[Erai-raws] Frieren - 05 [1080p]"), v("[AniLibria.TV] Фрирен - 05 [1080p]"),
                ),
            ),
        )
        // No dub is guessed from a torrent: they are one list in «Видео», the audio track is chosen once it plays.
        assertEquals(1, choices.dubs.size)
        assertFalse(choices.multiDub)
        assertEquals(listOf(1080, 720), choices.dubs.single().qualities)
    }
}
