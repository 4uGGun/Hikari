package app.hikari

import app.hikari.ui.details.FinderState
import app.hikari.ui.details.FoundSource
import app.hikari.ui.details.SourceOption
import app.hikari.ui.details.WatchMeta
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
        assertFalse(order.copy(voice = "Absent").describe(option(10)).orEmpty().contains("2160p"))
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
