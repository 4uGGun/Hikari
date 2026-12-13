package app.hikari.player

import app.hikari.data.AppSettings
import app.hikari.ui.player.autoSkipFlash
import app.hikari.ui.player.nextInLabel
import app.hikari.ui.player.autoSkips
import app.hikari.ui.player.canAutoSkip
import app.hikari.ui.player.skipLabel
import app.hikari.ui.player.skippedLabel
import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipPromptTest {
    @Test
    fun openingsAndEndingsHaveTheirOwnSwitch() {
        val openings = AppSettings(autoSkipOpening = true)
        assertTrue(autoSkips(ChapterType.Opening, openings))
        assertTrue(autoSkips(ChapterType.MixedOp, openings))
        // A recap at the start goes with the opening.
        assertTrue(autoSkips(ChapterType.Recap, openings))
        assertFalse(autoSkips(ChapterType.Ending, openings))
        val endings = AppSettings(autoSkipEnding = true)
        assertTrue(autoSkips(ChapterType.Ending, endings))
        assertFalse(autoSkips(ChapterType.Opening, endings))
        // Parts the source named itself are never skipped without a tap.
        assertFalse(autoSkips(ChapterType.Other, AppSettings(autoSkipOpening = true, autoSkipEnding = true)))
        assertFalse(canAutoSkip(ChapterType.Other))
    }

    @Test
    fun labels() {
        val op = TimeStamp(60.0, 150.0, "Opening", ChapterType.Opening)
        assertEquals("Пропустить опенинг", skipLabel(op))
        assertEquals("Опенинг пропущен", skippedLabel(op))
        assertEquals("Пропустить эндинг", skipLabel(op.copy(type = ChapterType.Ending)))
        assertEquals("Пропустить «Превью»", skipLabel(op.copy(type = ChapterType.Other, name = "Превью")))
        assertEquals("Автопропуск эндингов включён", autoSkipFlash(ChapterType.Ending, true))
        assertEquals("Автопропуск опенингов выключен", autoSkipFlash(ChapterType.Opening, false))
        assertEquals("Следующая серия через 5", nextInLabel(5_000))
        assertEquals("Следующая серия через 1", nextInLabel(40))
    }
}
