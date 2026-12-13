package app.hikari.sora

import app.hikari.ui.DeepLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoraLinksTest {
    @Test
    fun parsesModuleLinks() {
        val url = "https://modules.example/ru/module.json"
        assertEquals(SoraLinks.Module(url), SoraLinks.parse("sora://module?url=$url"))
        assertEquals(SoraLinks.Module(url), SoraLinks.parse("  SORA://Module?url=$url  "))
        assertEquals(SoraLinks.Module(url), SoraLinks.parse("luna://module?url=https%3A%2F%2Fmodules.example%2Fru%2Fmodule.json"))
        assertEquals(SoraLinks.Module(url), SoraLinks.parse("shirox://addmodule?name=x&url=$url"))
        // A raw url keeps its own query.
        assertEquals(
            SoraLinks.Module("https://modules.example/get?id=1&v=2"),
            SoraLinks.parse("sora://module?url=https://modules.example/get?id=1&v=2"),
        )
    }

    @Test
    fun parsesLibraryLinks() {
        assertEquals(
            SoraLinks.Library("https://library.example/"),
            SoraLinks.parse("sora://default_page?url=https://library.example/"),
        )
        assertTrue(SoraLinks.isAppLink("sora://anything"))
        assertFalse(SoraLinks.isAppLink("https://library.example/"))
    }

    @Test
    fun rejectsOtherLinks() {
        assertNull(SoraLinks.parse("https://modules.example/module.json"))
        assertNull(SoraLinks.parse("sora://module"))
        assertNull(SoraLinks.parse("sora://module?url=javascript:alert(1)"))
        assertNull(SoraLinks.parse("sora://module?url=file:///sdcard/a.json"))
        assertNull(SoraLinks.parse("sora://settings?url=https://x.example/"))
        assertNull(SoraLinks.parse("tachiyomi://module?url=https://x.example/m.json"))
    }

    @Test
    fun deepLinks() {
        val none: () -> String? = { null }
        assertEquals(DeepLink.Repo("https://repo.example/index.min.json"), DeepLink.parse("aniyomi://add-repo?url=x") { "https://repo.example/index.min.json" })
        assertNull(DeepLink.parse("hikari://add-repo", none))
        assertEquals(DeepLink.Module("https://m.example/a.json"), DeepLink.parse("sora://module?url=https://m.example/a.json", none))
        assertEquals(DeepLink.Library("https://lib.example"), DeepLink.parse("sora://default_page?url=https://lib.example", none))
        assertNull(DeepLink.parse("https://example.com", none))
    }
}
