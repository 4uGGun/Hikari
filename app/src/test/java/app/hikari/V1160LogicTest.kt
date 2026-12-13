package app.hikari

import app.hikari.catalog.ShikimoriAccount
import app.hikari.data.AppTab
import app.hikari.ui.activity.ActivityPage
import app.hikari.ui.activity.newPageTitle
import app.hikari.ui.activity.startPage
import app.hikari.ui.components.swipeResult
import app.hikari.ui.details.pickScore
import app.hikari.ui.details.scoreChipText
import app.hikari.ui.details.scoreLabel
import app.hikari.ui.player.nextUpKey
import app.hikari.ui.player.nextUpSeconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class V1160LogicTest {

    @Test
    fun oldTabsMoveToActivity() {
        val old = "HOME,FAVORITES,UPDATES,HISTORY,SETTINGS"
        assertEquals(AppTab.encode(AppTab.DEFAULT), AppTab.migrate(old))
        assertNull(AppTab.migrate(null))
        assertEquals("HOME,UPDATES,SETTINGS", AppTab.migrate("HOME,UPDATES,SETTINGS"))
    }

    @Test
    fun activityOpensNewWhenThereIsSomething() {
        assertEquals(ActivityPage.NEW, startPage(3, ActivityPage.HISTORY))
        assertEquals(ActivityPage.HISTORY, startPage(0, ActivityPage.HISTORY))
        assertEquals(ActivityPage.HISTORY, startPage(0, 7))
        assertEquals("Новое · 5", newPageTitle(5, ActivityPage.HISTORY))
        assertEquals("Новое · 99+", newPageTitle(150, ActivityPage.HISTORY))
        assertEquals("Новое", newPageTitle(5, ActivityPage.NEW))
        assertEquals("Новое", newPageTitle(0, ActivityPage.HISTORY))
    }

    @Test
    fun ratesKeepTheScore() {
        val rates = ShikimoriAccount.parseRates("""[{"id":7,"status":"on_hold","episodes":3,"score":8}]""")
        assertEquals(8, rates.single().score)
        val rate = ShikimoriAccount.parseRate("""{"id":9,"status":"completed","episodes":12,"score":10}""")
        assertEquals(ShikimoriAccount.Rate(9, "completed", 12, 10), rate)
    }

    @Test
    fun scorePicker() {
        assertEquals("Шедевр", scoreLabel(10))
        assertEquals("", scoreLabel(0))
        assertEquals("Поставить оценку", scoreChipText(0))
        assertEquals("Моя оценка: 10 · Шедевр", scoreChipText(10))
        assertEquals(0, pickScore(7, 7))
        assertEquals(9, pickScore(7, 9))
    }

    @Test
    fun swipePastTheThresholdOnly() {
        assertEquals("right", swipeResult(100f, 96f, "right", "left"))
        assertEquals("left", swipeResult(-100f, 96f, "right", "left"))
        assertNull(swipeResult(50f, 96f, "right", "left"))
        assertNull(swipeResult(100f, 96f, null, "left"))
    }

    @Test
    fun nextEpisodeCountdown() {
        assertNull(nextUpKey(true, true, 5L, null, false))
        assertEquals("ed:5:1300.5", nextUpKey(true, true, 5L, 1300.5, false))
        assertEquals("end:5", nextUpKey(true, true, 5L, 1300.5, true))
        assertNull(nextUpKey(false, true, 5L, 1300.5, true))
        assertNull(nextUpKey(true, false, 5L, 1300.5, true))
        assertNull(nextUpKey(true, true, null, 1300.5, true))
        assertEquals(5, nextUpSeconds(5000))
        assertEquals(5, nextUpSeconds(4900))
        assertEquals(1, nextUpSeconds(100))
        assertEquals(0, nextUpSeconds(0))
        assertEquals(0, nextUpSeconds(-50))
    }
}
