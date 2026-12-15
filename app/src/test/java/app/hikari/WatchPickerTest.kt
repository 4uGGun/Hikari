package app.hikari

import app.hikari.ui.details.FinderState
import app.hikari.ui.details.FoundSource
import app.hikari.ui.details.SourceOption
import app.hikari.ui.details.WatchMeta
import app.hikari.ui.details.WatchMetaProgress
import app.hikari.ui.details.needsWatchSource
import app.hikari.ui.details.sortedWatchOptions
import app.hikari.ui.details.WatchOrderUi
import app.hikari.ui.details.WatchSearchUi
import app.hikari.ui.details.pickerSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchPickerTest {
    private fun option(id: Long, source: Long = id) =
        SourceOption(id, source, "Source $source", "ru", loading = false)

    @Test
    fun manualEntriesJoinSortedRowsWithoutLosingPendingOrFailedSources() {
        val auto = FinderState(
            started = true,
            sources = listOf(
                FoundSource(1, "First", "ru", loading = false),
                FoundSource(2, "Pending", "ru"),
                FoundSource(3, "Failed", "ru", loading = false, error = "HTTP 503"),
            ),
        )
        val options = listOf(option(10, 1), option(50), option(60))
        val before = pickerSources(options, auto, selected = null, sorted = false)
        val sorted = pickerSources(options, auto, selected = null, sorted = true)
        assertEquals(listOf("x_50", "x_60", "s_2", "s_1", "s_3"), before.map { it.key })
        assertEquals(listOf("s_1", "x_50", "x_60", "s_2", "s_3"), sorted.map { it.key })
        assertEquals(before.map { it.key }.toSet(), sorted.map { it.key }.toSet())
    }

    @Test
    fun selectedSeasonIsKeptWhenAnotherSeasonOfSameSourceHasHigherPriority() {
        val source = FoundSource(7, "Multi", "ru", loading = false)
        val options = listOf(option(10, 7), option(20, 7))
        val row = pickerSources(options, FinderState(sources = listOf(source)), selected = 20, sorted = true).single()
        assertEquals(20L, row.option?.entryId)
    }

    @Test
    fun sourceCaptionUsesTheMatchingDubAndOnlyItsOwnQualities() {
        val sample = WatchMeta(
            voices = listOf("Other", "Kodik · AniDUB"),
            heights = listOf(2160, 720),
            heightsByVoice = mapOf("Other" to listOf(2160), "Kodik · AniDUB" to listOf(720, 720, 0)),
        )
        val order = WatchOrderUi(voice = "anidub", metadata = mapOf(10L to sample))
        assertEquals("720p · Kodik · AniDUB", order.describe(option(10)))
        assertNull(order.describe(option(11)))
        assertNull(order.copy(voice = "Absent").describe(option(10)))
    }

    @Test
    fun confirmedRowsCannotResurrectUnknownOrFailedSourcesFromTheFinder() {
        val auto = FinderState(
            started = true,
            sources = listOf(
                FoundSource(1, "Other", "ru", loading = false),
                FoundSource(2, "Pending", "ru"),
                FoundSource(3, "Failed", "ru", loading = false, error = "HTTP 503"),
                FoundSource(4, "Confirmed", "ru", loading = false),
            ),
        )
        val options = listOf(option(10, 1), option(20, 2), option(40, 4), option(50))
        val meta = mapOf(
            10L to WatchMeta(listOf("Other")),
            40L to WatchMeta(listOf("Kodik · AniDUB")),
            50L to WatchMeta(listOf("AniDUB")),
        )
        val confirmed = sortedWatchOptions(options, meta, "AniDUB", null)
        val rows = pickerSources(confirmed, auto, selected = 10, sorted = true, confirmedOnly = true)
        assertEquals(listOf(40L, 50L), rows.map { it.option?.entryId })
        assertTrue(pickerSources(emptyList(), auto, 10, sorted = true, confirmedOnly = true).isEmpty())
        assertEquals(5, pickerSources(options, auto, 10, sorted = false).size)
    }

    @Test
    fun activeDubCannotUseAllSourcesOrPlayAHiddenSelection() {
        val confirmed = listOf(option(22))
        assertTrue(needsWatchSource(true, showAll = true, linked = 22, options = confirmed))
        assertTrue(needsWatchSource(true, showAll = false, linked = 11, options = confirmed))
        assertTrue(needsWatchSource(true, showAll = false, linked = null, options = emptyList()))
        assertFalse(needsWatchSource(true, showAll = false, linked = 22, options = confirmed))
        assertFalse(needsWatchSource(false, showAll = true, linked = 11, options = confirmed))
    }

    @Test
    fun theStatusDistinguishesUnfinishedPartialAndExhaustedSearches() {
        val auto = FinderState(started = true)
        val pending = WatchOrderUi(voice = "AniDUB", progress = WatchMetaProgress(1, 3, 0))
        assertTrue(requireNotNull(pending.filterStatus(auto, emptyList())).checking)
        val first = requireNotNull(pending.filterStatus(auto, listOf(option(10))))
        assertTrue(first.checking)
        assertEquals(1, first.count)
        val partial = pending.copy(progress = WatchMetaProgress(3, 3, 1))
        val empty = requireNotNull(partial.filterStatus(auto, emptyList()))
        assertTrue(empty.partial)
        assertFalse(empty.checking)
        val complete = pending.copy(progress = WatchMetaProgress(3, 3, 0))
        assertFalse(requireNotNull(complete.filterStatus(auto, emptyList())).partial)
        assertNull(complete.copy(voice = null).filterStatus(auto, emptyList()))
    }

    @Test
    fun manualResultsDisappearForAnotherDraftOrWhenGoingBackToSources() {
        val results = FinderState(started = true, manualQuery = "Фрирен")
        val search = WatchSearchUi(query = " Фрирен ")
        assertTrue(search.shows(results))
        assertFalse(search.copy(query = "Фри").shows(results))
        assertFalse(search.copy(query = " ").shows(results))
        assertFalse(search.copy(manualVisible = false).shows(results))
        assertFalse(search.shows(FinderState()))
    }
}
