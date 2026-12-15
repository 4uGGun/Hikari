package app.hikari.ui.details

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchVoiceMatchingTest {
    @Test
    fun libriaAndLibertyAreTheSameTeamInEitherDirection() {
        val labels = listOf(
            "AniLibria", "aniliberty", "AniLibria.TV", "AniLiberty.top", "АниЛибрия", "Анелибрия",
            "АниЛиберти", "Ani Libria", "Ани Либерти", "Kodik: AniLiberty (1080p)", "AniLibria Kodik",
            "Сервер №2 · Сибнет: АниЛибрия", "Плеер 1: AniLibria.TV [KODIK]", "AniLiberty · Player 2",
        )
        for (actual in labels) for (wanted in labels) assertTrue("$actual ≠ $wanted", sameVoice(actual, wanted))
    }

    @Test
    fun onlyAnExplicitLeadingDubCaptionCanBeRemoved() {
        assertTrue(sameVoice("Озвучка: AniLibria", "AniLibria"))
        assertTrue(sameVoice("Dub: Kodik AniLiberty", "AniLibria"))
        assertTrue(sameVoice(" ДУБЛЯЖ : AniDUB Online", "AniDUB Online"))
        assertTrue(sameVoice("Dubbing:AniDUB", "AniDUB"))
        assertFalse(sameVoice("Dub AniLibria", "AniLibria"))
        assertFalse(sameVoice("Other: AniLibria", "AniLibria"))
        assertFalse(sameVoice("AniLibria Dub:", "AniLibria"))
        val invalid = listOf("Озвучка: Subs", "Субтитры: Озвучка: AniLibria", "Dub: Субтитры: AniLibria")
        assertTrue(watchVoices(invalid, emptyMap()).isEmpty())
    }

    @Test
    fun onlyKnownWrappersAreStrippedAndNoStudioSuffixIsLost() {
        for ((first, second) in listOf(
            "AniDUB Online" to "AniDUB", "FreeDub Studio" to "FreeDub", "AniLibria Plus" to "AniLiberty",
            "AniLiberty Kids" to "AniLibria", "Studio Band" to "Band", "Team.TV" to "Team",
            "Other · AniLibria" to "AniLibria", "AniDUB · AniDUB Online" to "AniDUB",
        )) {
            assertFalse("$first = $second", sameVoice("Kodik: $first", second))
            assertFalse("$second = $first", sameVoice(second, "$first · Sibnet"))
        }
        assertTrue(sameVoice("Kodik: Studio-Band 720p", "Studio Band"))
        assertTrue(sameVoice("AniDub Online (Сервер 2)", "AniDUB Online"))
    }

    @Test
    fun numberedPlayersAndRussianSpellingsMatchOnlyTheirOwnTeam() {
        assertTrue(sameVoice("Kodik: AniDUB Online", "AniDUB Online"))
        assertFalse(sameVoice("Kodik: AniDUB Online", "AniDUB"))
        assertTrue(sameVoice("AniLibria (Kodik 2)", "Анелибрия"))
        assertTrue(sameVoice("Анелибрия", "Сервер №2: AniLiberty.top"))
        assertFalse(sameVoice("Kodik 2: Анелибрия Online", "AniLibria"))
    }

    @Test
    fun subtitlesAndBarePlayerLabelsAreNeverVoices() {
        val labels = listOf(
            "Субтитры: AniLiberty", "AniLibria.TV · Subs", "Kodik: Анилибрия (сабы)",
            "Плеер 2", "Kodik", "Видео · 720p", "1080p", "",
        )
        for (label in labels) {
            assertFalse(label, sameVoice(label, "AniLibria"))
            assertFalse(label, sameVoice(label, label))
        }
        assertTrue(watchVoices(emptyList(), mapOf(1L to WatchMeta(labels))).isEmpty())
    }

    @Test
    fun pickerKeepsTheCatalogSpellingAndOnlyTheAliasesOwnResolutions() {
        val tracks = linkedMapOf(
            "Kodik · AniLiberty" to listOf(720, 0), "АниЛибрия (Sibnet)" to listOf(1080, 720),
            "AniLibria Plus" to listOf(2160), "AniLiberty Subs" to listOf(480),
        )
        val meta = WatchMeta(voices = tracks.keys.toList(), heightsByVoice = tracks)
        val options = mapOf(1L to meta)
        assertTrue(meta.hasVoice("AniLibria.TV"))
        assertEquals(listOf(720, 1080), meta.heightsFor("AniLibria"))
        assertEquals(listOf(2160), meta.heightsFor("AniLibria Plus"))
        assertEquals(listOf("AniLibria", "AniLibria Plus"), watchVoices(listOf("AniLibria", "AniLiberty"), options))
        assertEquals(2, watchVoices(emptyList(), options).size)
    }
}
