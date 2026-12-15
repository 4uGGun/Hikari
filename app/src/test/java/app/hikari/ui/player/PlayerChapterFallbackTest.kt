package app.hikari.ui.player

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerChapterFallbackTest {
    private val recap = TimeStamp(0.0, 30.0, "Recap", ChapterType.Recap)
    private val op = TimeStamp(60.0, 150.0, "OP", ChapterType.Opening)
    private val mixed = TimeStamp(57.0, 149.0, "Mixed OP", ChapterType.MixedOp)
    private val ed = TimeStamp(1330.0, 1420.0, "ED", ChapterType.Ending)
    private val other = TimeStamp(300.0, 420.0, "Scene", ChapterType.Other)

    @Test fun genericChaptersDoNotSuppressAniSkip() {
        val scene = other.copy(start = 450.0, end = 480.0)
        val local = listOf(scene, other, other)
        assertTrue(needsAniSkip(local))
        assertEquals(
            listOf(recap, op, other, scene, ed),
            mergedChapters(local, listOf(ed, op, recap, other.copy(name = "Ignored"))),
        )
    }

    @Test fun eachSourceMarkWinsEvenWhenItsStartIsLater() {
        val all = listOf(recap, op, ed)
        for (mark in all) {
            val source = mark.copy(start = mark.start + 2, name = "Source")
            assertTrue(needsAniSkip(listOf(source)))
            assertEquals(all.map { if (it == mark) source else it }, mergedChapters(listOf(source), all))
        }
        assertFalse(needsAniSkip(all))
        assertTrue(needsAniSkip(listOf(op, ed)))
    }

    @Test fun mixedAndOrdinaryOpeningsShareOneFallbackSlot() {
        assertFalse(needsAniSkip(listOf(mixed, ed, recap)))
        assertEquals(listOf(mixed), mergedChapters(listOf(mixed), listOf(op)))
        assertEquals(listOf(op), mergedChapters(listOf(op), listOf(mixed)))
        assertEquals(listOf(mixed, ed), mergedChapters(emptyList(), listOf(mixed, op, ed, ed)))
    }

    @Test fun distinctNativeIntervalsSurviveEvenWithinTheSameKind() {
        val first = mixed.copy(start = 36.0, end = 50.0)
        val secondRecap = recap.copy(start = 180.0, end = 199.0)
        val local = listOf(op, first, recap, op, secondRecap)
        assertEquals(
            listOf(recap, first, op, secondRecap, ed),
            mergedChapters(local, listOf(mixed, ed, recap.copy(start = 1.0))),
        )
    }

    @Test fun invalidMarksNeitherBlockNorProvideFallback() {
        val broken = listOf(
            op.copy(start = Double.NaN), op.copy(end = Double.NaN),
            op.copy(start = Double.NEGATIVE_INFINITY), op.copy(end = Double.POSITIVE_INFINITY),
            op.copy(start = -1.0), op.copy(end = op.start), op.copy(end = op.start - 1),
            op.copy(end = op.start + 1), other.copy(end = Double.NaN),
        )
        val local = broken + listOf(recap, ed)
        assertTrue(needsAniSkip(local))
        assertEquals(listOf(recap, op, ed), mergedChapters(local, broken + op))
        assertTrue(mergedChapters(broken, broken).isEmpty())
    }

    @Test fun emptyOrDisabledAniSkipKeepsSourceOnly() {
        assertTrue(needsAniSkip(emptyList()))
        assertTrue(mergedChapters(emptyList(), emptyList()).isEmpty())
        assertEquals(listOf(mixed, other), mergedChapters(listOf(other, mixed), emptyList()))
    }
}
