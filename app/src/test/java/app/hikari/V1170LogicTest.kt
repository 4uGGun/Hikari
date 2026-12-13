package app.hikari

import app.hikari.data.AppTab
import app.hikari.ui.components.pagesTake
import app.hikari.ui.components.swipeTakes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V1170LogicTest {
    @Test
    fun pagesTakeTheWayTheyCanGo() {
        assertTrue(pagesTake(-5f, canForward = true, canBack = false))
        assertFalse(pagesTake(5f, canForward = true, canBack = false))
        assertTrue(pagesTake(5f, canForward = false, canBack = true))
        assertFalse(pagesTake(0f, true, true))
    }

    @Test
    fun cardGetsOnlyTheOtherWay() {
        // «Новое» is the first page: a drag to the left goes to «История», to the right — to the card.
        assertFalse(swipeTakes(-5f, hasStart = true, hasEnd = true, pagesTake = true))
        assertTrue(swipeTakes(5f, hasStart = true, hasEnd = true, pagesTake = false))
        assertFalse(swipeTakes(5f, hasStart = false, hasEnd = true, pagesTake = false))
    }

    @Test
    fun activitySplitsAndJoins() {
        val split = AppTab.split(AppTab.DEFAULT)
        assertEquals(listOf(AppTab.HOME, AppTab.FAVORITES, AppTab.UPDATES, AppTab.HISTORY, AppTab.SETTINGS), split)
        assertTrue(AppTab.isSplit(split))
        assertEquals(AppTab.DEFAULT, AppTab.join(split))
        val noHome = listOf(AppTab.SEARCH, AppTab.SOURCES, AppTab.FAVORITES, AppTab.ACTIVITY, AppTab.SETTINGS)
        assertFalse(AppTab.canSplit(noHome))
        assertEquals(noHome, AppTab.split(noHome))
        val room = listOf(AppTab.HOME, AppTab.ACTIVITY, AppTab.SETTINGS)
        assertEquals(listOf(AppTab.HOME, AppTab.UPDATES, AppTab.HISTORY, AppTab.SETTINGS), AppTab.split(room))
    }
}
