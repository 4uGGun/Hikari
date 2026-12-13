package app.hikari.browse

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import app.hikari.data.AppSettings
import app.hikari.ui.browse.BrowseContent
import app.hikari.ui.browse.ExtensionsState
import app.hikari.ui.browse.ModulesState
import app.hikari.ui.browse.SourceItem
import app.hikari.ui.browse.SourcesState
import app.hikari.ui.theme.HikariTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Pinned sources are rearranged by holding one and dragging it; a tap still opens it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w400dp-h900dp-xhdpi")
class PinnedReorderTest {
    @get:Rule
    val compose = createComposeRule()

    private val orders = mutableListOf<List<Long>>()
    private val opened = mutableListOf<Long>()

    private fun src(id: Long, name: String) =
        SourceItem(id, name, "ru", null, supportsLatest = false, pinned = true, configurable = false)

    private fun show(others: List<SourceItem> = emptyList()) {
        compose.setContent {
            HikariTheme(AppSettings()) {
                BrowseContent(
                    sources = SourcesState(pinned = listOf(src(1, "Kitsune"), src(2, "AnimeGO"), src(3, "Tanuki")), sources = others, loaded = true),
                    extensions = ExtensionsState(loaded = true),
                    modules = ModulesState(loaded = true),
                    tab = 0,
                    onTab = {}, onOpenSource = { id, _ -> opened += id }, onOpenSearch = {}, onTogglePin = {}, onQuery = {},
                    onInstall = {}, onUpdate = {}, onUpdateAll = {}, onTrust = {}, onUninstall = { _, _ -> },
                    onRefresh = {}, onOpenExtension = {}, onOpenRepos = {}, onLanguages = {}, onPickApk = {},
                    onPinnedOrder = { orders += it },
                    embedded = true,
                )
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun longPressAndDragMovesTheSource() {
        show()
        val first = compose.onNodeWithText("Kitsune")
        val from = first.fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithText("AnimeGO").fetchSemanticsNode().boundsInRoot
        val dy = (second.top - from.top) * 1.1f
        first.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        first.performTouchInput {
            repeat(10) { i -> moveTo(center.copy(y = center.y + dy * (i + 1) / 10f)) }
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(listOf(2L, 1L, 3L)), orders)
        assertEquals(emptyList<Long>(), opened)
    }

    @Test
    fun tapOpensWithoutMoving() {
        show()
        compose.onNodeWithText("AnimeGO").performClick()
        compose.waitForIdle()
        assertEquals(listOf(2L), opened)
        assertEquals(emptyList<List<Long>>(), orders)
    }

    @Test
    fun pinnedSourceStaysAmongThePinnedOnes() {
        val others = (1..12).map { SourceItem(100L + it, "Other $it", "ru", null, supportsLatest = false, pinned = false, configurable = false) }
        show(others)
        val first = compose.onNodeWithText("Kitsune")
        val from = first.fetchSemanticsNode().boundsInRoot
        val last = compose.onNodeWithText("Tanuki").fetchSemanticsNode().boundsInRoot
        val blockBottom = last.bottom
        first.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        // Pulled far down, over the other sources.
        first.performTouchInput { repeat(20) { i -> moveTo(center.copy(y = center.y + 1_200f * (i + 1) / 20f)) } }
        compose.mainClock.advanceTimeBy(300)
        val held = compose.onNodeWithText("Kitsune").fetchSemanticsNode().boundsInRoot
        // The row is held at the end of the pinned block (it is a bit bigger while lifted).
        assertTrue("row went to ${held.bottom}, block ends at $blockBottom", held.bottom <= blockBottom + from.height * 0.1f)
        first.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf(listOf(2L, 3L, 1L)), orders)
        assertEquals(emptyList<Long>(), opened)
    }
}
