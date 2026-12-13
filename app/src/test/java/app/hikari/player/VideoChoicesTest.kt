package app.hikari.player

import eu.kanade.tachiyomi.animesource.model.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoChoicesTest {
    private fun v(title: String, resolution: Int? = null) = Video("https://cdn.example/${title.hashCode()}.m3u8", title, resolution)

    @Test
    fun qualityFromResolutionOrName() {
        assertEquals(1080, VideoChoices.heightOf(v("AniLibria", 1080)))
        assertEquals(720, VideoChoices.heightOf("AniLibria 720p"))
        assertEquals(1080, VideoChoices.heightOf("Kodik: AniDUB (1920x1080)"))
        assertEquals(1080, VideoChoices.heightOf("Studio Band · Full HD"))
        assertEquals(1080, VideoChoices.heightOf("FHD"))
        assertEquals(2160, VideoChoices.heightOf("4K HDR"))
        assertEquals(720, VideoChoices.heightOf("AniDUB HD"))
        assertEquals(480, VideoChoices.heightOf("SD"))
        assertEquals(360, VideoChoices.heightOf("Sibnet 360"))
        assertEquals(1080, VideoChoices.heightOf("1080p60"))
        assertEquals(0, VideoChoices.heightOf("Авто"))
        assertEquals(0, VideoChoices.heightOf("AniLibria"))
        // The server name tells the quality when the video does not.
        assertEquals(720, VideoChoices.heightOf(v("AniLibria"), "720p"))
    }

    @Test
    fun dubTitleKeepsTheWritingButNotTheQuality() {
        assertEquals("Kodik: AniLibria.TV", VideoChoices.dubTitle("Kodik: AniLibria.TV 1080p"))
        assertEquals("Studio Band", VideoChoices.dubTitle("Studio Band (720p, mp4)"))
        assertEquals("AniDUB", VideoChoices.dubTitle("[AniDUB] 1080p"))
        assertEquals("AniLibria Kodik", VideoChoices.dubTitle("AniLibria (Kodik 1080p)"))
        assertEquals("", VideoChoices.dubTitle("1080p"))
        assertEquals("", VideoChoices.dubTitle("Авто · HLS"))
    }

    @Test
    fun oneListOfDubsAndQualities() {
        // An old-style source: one list, the dub and the quality in the title.
        val choices = VideoChoices.of(
            listOf(
                "Видео" to listOf(
                    v("AniLibria 1080p"), v("AniLibria 720p"), v("AniDUB 720p"), v("AniDUB 480p"), v("Studio Band 1080p"),
                ),
            ),
        )
        assertTrue(choices.multiDub)
        assertEquals(listOf("AniLibria", "AniDUB", "Studio Band"), choices.dubs.map { it.name })
        assertEquals(listOf(1080, 720), choices.dub("anilibria")!!.qualities)
        // «Full HD» chosen: only the dubs that have it are left.
        assertEquals(listOf("AniLibria", "Studio Band"), choices.dubsWith(1080).map { it.name })
        // A dub chosen: its own qualities.
        assertEquals(listOf(720, 480), choices.qualities("anidub"))
        assertEquals(listOf(1080, 720, 480), choices.qualities(null))
        // 1080p picked while AniDUB plays: AniDUB has none, the first dub with it plays.
        assertEquals("anilibria", choices.dubWith(1080, "anidub")!!.key)
        assertEquals("studio band", choices.dubWith(1080, "studio band")!!.key)
        assertEquals(null, choices.dubWith(2160, "anidub"))
    }

    @Test
    fun serversAsDubs() {
        // A server per dub, videos named by quality only.
        val choices = VideoChoices.of(
            listOf(
                "AniLibria" to listOf(v("1080p"), v("720p")),
                "AniDUB" to listOf(v("720p")),
                "Loading" to null,
            ),
        )
        assertEquals(listOf("AniLibria", "AniDUB"), choices.dubs.map { it.name })
        assertEquals(listOf(1080, 720), choices.qualities("anilibria"))
        assertEquals("anidub", choices.variantAt(1, 0)!!.dubKey)
    }

    /**
     * A server per dub, only the first loaded (a source like YummyAnime): «Озвучка» and «Качество» are split from the
     * start, not once the other servers answer.
     */
    @Test
    fun serversStillLoadingSplitTheDubsAtOnce() {
        val loading = VideoChoices.of(
            listOf("AniLibria" to listOf(v("1080p"), v("720p")), "AniDUB" to null, "Studio Band" to null),
        )
        assertEquals(1, loading.dubs.size)
        assertTrue(loading.multiDub)
        // A server that failed is not waited for: one dub left, one list.
        val failed = VideoChoices.of(
            listOf("AniLibria" to listOf(v("1080p")), "AniDUB" to null),
            loading = listOf(false, false),
        )
        assertFalse(failed.multiDub)
        // Servers named after players, the dubs in the video names: nothing is guessed from «Sibnet».
        val players = VideoChoices.of(listOf("Kodik" to listOf(v("AniLibria 1080p")), "Sibnet" to null))
        assertFalse(players.multiDub)
        // Mirrors of one dub, the other still loading under the same name: one dub.
        val same = VideoChoices.of(listOf("AniLibria" to listOf(v("1080p")), "AniLibria" to null))
        assertFalse(same.multiDub)
    }

    @Test
    fun mirrorsShareTheirDubs() {
        // «Kodik» lists two dubs: the servers are mirrors, AniDUB on Kodik and on Sibnet is one dub.
        val choices = VideoChoices.of(
            listOf(
                "Kodik" to listOf(v("AniDUB 720p"), v("AniLibria 720p")),
                "Sibnet" to listOf(v("AniDUB 720p"), v("AniDUB 480p")),
            ),
        )
        assertEquals(listOf("AniDUB", "AniLibria"), choices.dubs.map { it.name })
        // Both servers are tried for AniDUB 720p.
        assertEquals(listOf(0 to 0, 1 to 0), choices.target("anidub", QualityPick.Height(720), null).map { it.hoster to it.video })
    }

    @Test
    fun serverWithOneDubKeepsBothNames() {
        // Each server has one dub: the server may be the dub itself, so nothing is merged or lost.
        val apart = VideoChoices.of(
            listOf(
                "AniLibria" to listOf(v("Kodik 1080p"), v("Kodik 720p")),
                "AniDUB" to listOf(v("Kodik 720p")),
            ),
        )
        assertEquals(listOf("AniLibria · Kodik", "AniDUB · Kodik"), apart.dubs.map { it.name })
        val servers = VideoChoices.of(listOf("Kodik" to listOf(v("AniLibria 1080p")), "Sibnet" to listOf(v("AniDUB 720p"))))
        assertEquals(listOf("Kodik · AniLibria", "Sibnet · AniDUB"), servers.dubs.map { it.name })
        // The server named after the dub adds nothing.
        val same = VideoChoices.of(listOf("AniLibria" to listOf(v("AniLibria 1080p")), "AniDUB" to listOf(v("AniDUB (720p)"))))
        assertEquals(listOf("AniLibria", "AniDUB"), same.dubs.map { it.name })
        // The unnamed server of a source without servers is not a dub.
        val unnamed = VideoChoices.of(listOf("Видео" to listOf(v("AniLibria 1080p")), "Резерв" to null))
        assertEquals(listOf("AniLibria"), unnamed.dubs.map { it.name })
    }

    @Test
    fun oneDubIsNotSplit() {
        val single = VideoChoices.of(listOf("Сервер 1" to listOf(v("1080p", 1080), v("720p", 720), v("480p", 480))))
        assertFalse(single.multiDub)
        assertEquals(listOf(1080, 720, 480), single.qualities(null))
        // A server that is still loading or failed adds no dub.
        val stillLoading = VideoChoices.of(listOf("Сервер 1" to listOf(v("1080p")), "Сервер 2" to null))
        assertFalse(stillLoading.multiDub)
    }

    @Test
    fun targetFollowsThePick() {
        val choices = VideoChoices.of(
            listOf(
                "Kodik" to listOf(v("AniLibria 1080p"), v("AniLibria 720p"), v("AniDUB 720p"), v("AniDUB 480p")),
            ),
        )
        fun target(dub: String?, pick: QualityPick, current: Int?) = choices.target(dub, pick, current).map { it.video }
        assertEquals(listOf(0), target("anilibria", QualityPick.Best, 720))
        assertEquals(listOf(1), target("anilibria", QualityPick.Height(720), 1080))
        // The dub has no such quality: its best.
        assertEquals(listOf(2), target("anidub", QualityPick.Height(1080), 1080))
        // Nothing chosen: the quality playing now, if the dub has it, else its best.
        assertEquals(listOf(2), target("anidub", QualityPick.Auto, 720))
        assertEquals(listOf(2), target("anidub", QualityPick.Auto, 1080))
        // No dub playing: every video in that quality.
        assertEquals(listOf(1, 2), target(null, QualityPick.Height(720), null))
    }

    @Test
    fun unknownQualityGoesLast() {
        val choices = VideoChoices.of(listOf("Видео" to listOf(v("AniLibria Авто"), v("AniLibria 480p"), v("AniDUB 720p"))))
        assertEquals(listOf(480, 0), choices.qualities("anilibria"))
        assertEquals(480, choices.dub("anilibria")!!.best)
        assertEquals("Авто", VideoChoices.qualityLabel(0))
        assertEquals("Full HD", VideoChoices.qualityName(1080))
    }

    @Test
    fun releasesOfATorrentPackageAreOneChoiceNotDubs() {
        // A torrent package: each release is picked in "Раздачи", its audio track once it plays.
        val choices = VideoChoices.of(
            listOf(
                "Тестовый источник" to listOf(
                    Video(videoUrl = "hikari-torrent:example-a", videoTitle = "[AniDUB] Show [1 из 12] 1080p\n↑ 5"),
                    Video(videoUrl = "hikari-torrent:example-b", videoTitle = "[AniLibria] Show 720p\n↑ 9"),
                ),
            ),
        )
        assertFalse(choices.multiDub)
        assertEquals(1, choices.dubs.size)
    }
}
