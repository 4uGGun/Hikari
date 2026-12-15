package app.hikari.ui.player

import app.hikari.torrent.TorrentMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OtherTorrentRowTest {
    @Test
    fun fullTitleProvidesTheNameAndCountsEvenWhenTheFirstLineIsOnlyQuality() {
        val meta = TorrentMeta.parse(
            "1080p\n[Team] Долгое путешествие, серия 7\nСиды: 0 · Пиры: 7 · 1,5 ГБ",
            "hikari-torrent:release",
        )
        assertEquals("Долгое путешествие, серия 7", displayName(meta))
        assertEquals("Сиды: 0 · Пиры: 7", picturePeersText(meta))
        assertEquals("1,5 ГБ", pictureSizeText(meta))
    }

    @Test
    fun anUnknownValueIsNeitherZeroNorAnEndlessTrackerLookup() {
        val meta = TorrentMeta.parse("Серия 3\n👤 8 💾 700 MB", "hikari-torrent:short")
        assertEquals("Сиды: 8 · Пиры: —", picturePeersText(meta))
        assertEquals("700 МБ", pictureSizeText(meta))
        assertEquals("Сиды: — · Пиры: —", picturePeersText(TorrentMeta()))
        assertEquals("Размер: —", pictureSizeText(TorrentMeta(sizeBytes = 0)))
    }

    @Test
    fun aPeerCountIsNotAlsoASeederCountButLegacyBareSeedersStillWork() {
        val url = "https://example.org/1.torrent"
        for (peers in listOf("Пиры: 7", "Leechers: 7", "Peers: 7", "↓7")) {
            val meta = TorrentMeta.parse("Серия 3\n$peers · 1 ГБ", url)
            assertNull(meta.seeders)
            assertEquals("Сиды: — · Пиры: 7", picturePeersText(meta))
        }
        assertEquals(12, TorrentMeta.parse("Серия 3\n👥 12 🗄 7.9 GB 🌐 Tracker", url).seeders)
    }
}
