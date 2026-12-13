package app.hikari.catalog

import app.hikari.catalog.ShikimoriAccount.Companion.planUpdate
import app.hikari.catalog.ShikimoriAccount.Plan
import app.hikari.catalog.ShikimoriAccount.Rate
import app.hikari.ui.DeepLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShikimoriAccountTest {
    @Test
    fun `a new title goes to watching, the last episode to completed`() {
        assertEquals(Plan("watching", 1), planUpdate(null, 1, 12))
        assertEquals(Plan("completed", 12), planUpdate(null, 12, 12))
        // Ongoing: the total is unknown.
        assertEquals(Plan("watching", 30), planUpdate(null, 30, 0))
    }

    @Test
    fun `the count only grows`() {
        assertNull(planUpdate(Rate(1, "watching", 5), 3, 12))
        assertNull(planUpdate(Rate(1, "completed", 12), 4, 12))
        assertEquals(Plan("watching", 6), planUpdate(Rate(1, "watching", 5), 6, 12))
    }

    @Test
    fun `planned and dropped titles start again`() {
        assertEquals(Plan("watching", 1), planUpdate(Rate(1, "planned", 0), 1, 12))
        assertEquals(Plan("watching", 4), planUpdate(Rate(1, "dropped", 3), 4, 12))
        assertEquals(Plan("rewatching", 4), planUpdate(Rate(1, "rewatching", 3), 4, 12))
        assertEquals(Plan("completed", 12), planUpdate(Rate(1, "rewatching", 11), 12, 12))
    }

    @Test
    fun `profile and list entries are parsed`() {
        val user = ShikimoriAccount.parseUser("""{"id":42,"nickname":"chumbik","image":{"x160":"a.png"}}""")
        assertEquals(ShikimoriAccount.User(42, "chumbik", "a.png"), user)
        assertNull(ShikimoriAccount.parseUser("null"))
        val rates = ShikimoriAccount.parseRates("""[{"id":7,"status":"on_hold","episodes":3,"score":0}]""")
        assertEquals(listOf(Rate(7, "on_hold", 3)), rates)
    }

    @Test
    fun `login link is recognised`() {
        val ok = DeepLink.parse("hikari://oauth?code=abc%2B1&state=s1") { null }
        assertEquals(DeepLink.ShikimoriLogin("abc+1", "s1", null), ok)
        val denied = DeepLink.parse("hikari://oauth?error=access_denied") { null }
        assertEquals(DeepLink.ShikimoriLogin(null, null, "access_denied"), denied)
    }
}
