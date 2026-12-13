package app.hikari

import app.hikari.catalog.ShikimoriAccount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Own lists of shikimori.rip: what the site answers and what goes there. */
class CustomListsTest {
    @Test
    fun listsFromArray() {
        val lists = ShikimoriAccount.parseCustomLists(
            """[{"id":1281,"name":"котик","target_type":"Anime","is_status":true,"color":"#8e44ad"},
               {"id":5,"name":"Манга","target_type":"Manga"},{"name":"без id"}]""",
        )
        assertEquals(listOf(ShikimoriAccount.CustomList(1281, "котик")), lists)
    }

    @Test
    fun listsWrapped() {
        val lists = ShikimoriAccount.parseCustomLists("""{"custom_lists":[{"custom_list":{"id":7,"name":" На вечер "}}]}""")
        assertEquals(listOf(ShikimoriAccount.CustomList(7, "На вечер")), lists)
    }

    @Test
    fun notLists() {
        assertNull(ShikimoriAccount.parseCustomLists("<html></html>"))
        assertNull(ShikimoriAccount.parseCustomLists("""{"error":"nope"}"""))
    }

    @Test
    fun createdList() {
        assertEquals(1281L, ShikimoriAccount.parseCustomList("""{"id":1281,"name":"котик"}""")?.id)
        assertEquals(9L, ShikimoriAccount.parseCustomList("""{"custom_list":{"id":9,"name":"x"}}""")?.id)
        assertNull(ShikimoriAccount.parseCustomList("""{"errors":["name"]}"""))
    }

    @Test
    fun entryInOwnList() {
        val raw = """[
            {"id":276052596,"status":"custom","episodes":3,"custom_list_id":1281,"anime":{"id":61987,"name":"Kusuriya"}},
            {"id":2,"status":"planned","episodes":0,"anime":{"id":21,"name":"One Piece"}}
        ]"""
        val list = ShikimoriAccount.parseAnimeList(raw)
        assertEquals(2, list.size)
        assertEquals(ShikimoriAccount.CUSTOM_STATUS, list[0].status)
        assertEquals(1281L, list[0].customListId)
        assertNull(list[1].customListId)
    }

    @Test
    fun ownListFromV2() {
        // What shikimori.rip answers to /api/v2/user_rates?user_id=…&status=custom.
        val raw = """[
            {"id":276052596,"user_id":1815733,"target_id":61987,"target_type":"Anime","score":10,"status":"custom",
             "rewatches":0,"episodes":12,"custom_list_id":1281,"custom_duration":null},
            {"id":5,"user_id":1815733,"target_id":21,"target_type":"Anime","status":"planned","custom_list_id":null}
        ]"""
        assertEquals(mapOf(61987L to 1281L), ShikimoriAccount.parseCustomListIds(raw))
        assertEquals(emptyMap<Long, Long>(), ShikimoriAccount.parseCustomListIds("<html></html>"))
    }

    @Test
    fun v1EntryHasNoList() {
        // The v1 list (/api/users/…/anime_rates) gives `custom` without the list id.
        val raw = """[{"id":276052596,"score":10,"status":"custom","episodes":12,
            "anime":{"id":61987,"name":"Kusuriya no Hitorigoto 3rd Season","russian":"Монолог фармацевта 3",
            "url":"/animes/61987-kusuriya-no-hitorigoto-3rd-season","kind":"tv","episodes":12,"episodes_aired":6}}]"""
        val entry = ShikimoriAccount.parseAnimeList(raw).single()
        assertEquals(ShikimoriAccount.CUSTOM_STATUS, entry.status)
        assertNull(entry.customListId)
    }

    @Test
    fun watchingKeepsOwnList() {
        val rate = ShikimoriAccount.Rate(1, ShikimoriAccount.CUSTOM_STATUS, 3)
        assertEquals(ShikimoriAccount.Plan(ShikimoriAccount.CUSTOM_STATUS, 4), ShikimoriAccount.planUpdate(rate, 4, 12))
        assertEquals(ShikimoriAccount.Plan(ShikimoriAccount.CUSTOM_STATUS, 12), ShikimoriAccount.planUpdate(rate, 12, 12))
    }

    @Test
    fun colourIsStable() {
        val colour = ShikimoriAccount.colorFor("котик")
        assertEquals(colour, ShikimoriAccount.colorFor(" Котик "))
        assertTrue(colour.matches(Regex("#[0-9a-f]{6}")))
    }
}
