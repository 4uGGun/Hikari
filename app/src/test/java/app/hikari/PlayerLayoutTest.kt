package app.hikari

import app.hikari.data.PlayerControl
import app.hikari.data.PlayerLayout
import app.hikari.data.PlayerZone
import app.hikari.extension.SourceLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerLayoutTest {
    @Test
    fun defaultShowsTheOldPlayer() {
        val d = PlayerLayout.Default
        assertEquals(PlayerControl.PlayPause, d.items(PlayerZone.Center)[2])
        assertEquals(listOf(PlayerControl.Lock, PlayerControl.Mute, PlayerControl.Rotate, PlayerControl.External), d.hidden)
    }

    @Test
    fun encodeDecodeRoundTrip() {
        val l = PlayerLayout.Default
            .move(PlayerControl.Lock, PlayerZone.SeekStart)
            .move(PlayerControl.Mute, PlayerZone.SeekEnd)
            .move(PlayerControl.Lock, PlayerZone.BottomStart)
            .move(PlayerControl.Subtitles, null)
            .shift(PlayerControl.Next, -2)
        assertEquals(l, PlayerLayout.decode(l.encode()))
    }

    @Test
    fun decodeSkipsUnknownAndDuplicates() {
        val l = PlayerLayout.decode("top=lock,whatever,lock;center=play,lock;nowhere=next")
        // Saved before «Ещё» existed: the button is added at the end of the top bar.
        assertEquals(listOf(PlayerControl.Lock, PlayerControl.More), l.items(PlayerZone.Top))
        assertEquals(listOf(PlayerControl.PlayPause), l.items(PlayerZone.Center))
        assertTrue(PlayerControl.Next in l.hidden)
        assertEquals(PlayerLayout.Default, PlayerLayout.decode(""))
        assertEquals(PlayerLayout.Default, PlayerLayout.decode("garbage"))
    }

    @Test
    fun emptyZonesSurviveDecoding() {
        val empty = PlayerZone.entries.fold(PlayerLayout.Default) { l, z -> l.items(z).fold(l) { acc, c -> acc.move(c, null) } }
        assertEquals(0, empty.shownCount)
        assertEquals(0, PlayerLayout.decode(empty.encode()).shownCount)
    }

    @Test
    fun seekBarAnchorsAreOptionalAndPersist() {
        assertTrue(PlayerLayout.Default.items(PlayerZone.SeekStart).isEmpty())
        assertTrue(PlayerLayout.Default.items(PlayerZone.SeekEnd).isEmpty())

        val placed = PlayerLayout.Default
            .move(PlayerControl.Lock, PlayerZone.SeekStart)
            .move(PlayerControl.Mute, PlayerZone.SeekEnd)
        assertEquals(PlayerZone.SeekStart, placed.zoneOf(PlayerControl.Lock))
        assertEquals(PlayerZone.SeekEnd, placed.zoneOf(PlayerControl.Mute))
        assertEquals(placed, PlayerLayout.decode(placed.encode()))
        assertTrue(placed.encode().startsWith("v=4;"))
    }

    @Test
    fun oldLayoutsKeepTheirButtonsAndLeaveSeekBarAnchorsEmpty() {
        val old = PlayerLayout.decode("v=3;top=quality,dub,more;center=play;bottomStart=time;bottomEnd=")
        assertEquals(listOf(PlayerControl.Quality, PlayerControl.Dub, PlayerControl.More), old.items(PlayerZone.Top))
        assertEquals(PlayerControl.PlayPause, old.items(PlayerZone.Center).single())
        assertEquals(PlayerControl.Time, old.items(PlayerZone.BottomStart).single())
        assertTrue(old.items(PlayerZone.SeekStart).isEmpty())
        assertTrue(old.items(PlayerZone.SeekEnd).isEmpty())
    }

    @Test
    fun moreAndIconOnly() {
        val d = PlayerLayout.Default
        assertEquals(PlayerControl.More, d.items(PlayerZone.Top).last())
        assertEquals(d.hidden, d.overflow)
        // Hiding «Ещё» keeps it out of its own menu and survives saving.
        val noMore = d.move(PlayerControl.More, null).withIconOnly(PlayerControl.Speed, true).withIconOnly(PlayerControl.Prev, true)
        assertTrue(PlayerControl.More in noMore.hidden)
        assertFalse(PlayerControl.More in noMore.overflow)
        assertTrue(noMore.isIconOnly(PlayerControl.Speed))
        // Only chips have text to hide.
        assertFalse(noMore.isIconOnly(PlayerControl.Prev))
        val back = PlayerLayout.decode(noMore.encode())
        assertNull(back.zoneOf(PlayerControl.More))
        assertTrue(back.isIconOnly(PlayerControl.Speed))
        assertEquals(noMore.zones, back.zones)
    }

    @Test
    fun insertAtPlace() {
        val l = PlayerLayout.Default.insert(PlayerControl.Lock, PlayerZone.Center, 2)
        assertEquals(listOf(PlayerControl.Prev, PlayerControl.Rewind, PlayerControl.Lock, PlayerControl.PlayPause, PlayerControl.Forward, PlayerControl.Next), l.items(PlayerZone.Center))
        // Inside the same zone the index counts without the button itself.
        val moved = l.insert(PlayerControl.Prev, PlayerZone.Center, 5)
        assertEquals(PlayerControl.Prev, moved.items(PlayerZone.Center).last())
        assertEquals(6, moved.items(PlayerZone.Center).size)
        // Out of range goes to the edges; null sends to «Ещё».
        assertEquals(PlayerControl.Lock, l.insert(PlayerControl.Lock, PlayerZone.BottomEnd, -3).items(PlayerZone.BottomEnd).first())
        assertTrue(PlayerControl.Lock in l.insert(PlayerControl.Lock, null, 0).overflow)
    }

    @Test
    fun moveAndShift() {
        val l = PlayerLayout.Default.move(PlayerControl.Speed, PlayerZone.BottomEnd)
        assertEquals(PlayerZone.BottomEnd, l.zoneOf(PlayerControl.Speed))
        assertEquals(PlayerControl.Speed, l.items(PlayerZone.BottomEnd).last())
        assertFalse(PlayerControl.Speed in l.items(PlayerZone.Top))
        val shifted = l.shift(PlayerControl.Speed, -1)
        assertEquals(listOf(PlayerControl.Episodes, PlayerControl.Speed, PlayerControl.NextLabeled), shifted.items(PlayerZone.BottomEnd))
        assertFalse(shifted.canShift(PlayerControl.Episodes, -1))
        assertEquals(shifted, shifted.shift(PlayerControl.Episodes, -1))
        assertNull(l.move(PlayerControl.Speed, null).zoneOf(PlayerControl.Speed))
    }

    @Test
    fun linksAreSortedOut() {
        fun kind(s: String) = SourceLinks.classify(s)?.kind
        assertEquals(SourceLinks.Kind.Repo, kind("https://raw.githubusercontent.com/a/b/repo/index.min.json"))
        assertEquals(SourceLinks.Kind.Repo, kind("https://example.org/repo"))
        assertEquals(SourceLinks.Kind.Module, kind("https://example.org/modules/anime.json"))
        assertEquals(SourceLinks.Kind.Module, kind("sora://module?url=https://example.org/m.json"))
        assertEquals(SourceLinks.Kind.Library, kind("sora://default_page?url=https://example.org/lib"))
        val repo = SourceLinks.classify("aniyomi://add-repo?url=https%3A%2F%2Fexample.org%2Frepo")!!
        assertEquals(SourceLinks.Kind.Repo, repo.kind)
        assertEquals("https://example.org/repo", repo.url)
        assertTrue(repo.sure)
        assertEquals(listOf(SourceLinks.Kind.Library, SourceLinks.Kind.Repo), SourceLinks.classify("https://example.org/m.json")!!.fallbacks)
        assertEquals(SourceLinks.Kind.Library, kind("https://sora-modules.example/modules.json"))
        assertEquals(listOf(SourceLinks.Kind.Library, SourceLinks.Kind.Module), SourceLinks.classify("https://example.org/repo")!!.fallbacks)
        val page = SourceLinks.classify("sora://default_page?url=https%3A%2F%2Fsora-modules.example%2Fmodules%2F%3Fembed%3Dtrue")!!
        assertEquals(SourceLinks.Kind.Library, page.kind)
        assertEquals("https://sora-modules.example/modules/?embed=true", page.url)
        assertTrue(page.fallbacks.isEmpty())
        assertNull(SourceLinks.classify("просто текст"))
    }

    @Test
    fun severalLinksAtOnce() {
        val text = """
            Репо: https://example.org/repo/index.min.json,
            модуль "https://example.org/m.json"
            sora://module?url=https://example.org/x.json
        """.trimIndent()
        assertEquals(
            listOf("https://example.org/repo/index.min.json", "https://example.org/m.json", "sora://module?url=https://example.org/x.json"),
            SourceLinks.split(text),
        )
        assertEquals(listOf("example.github.io/repo"), SourceLinks.split("example.github.io/repo"))
    }

    @Test
    fun hideCompletely() {
        val d = PlayerLayout.Default
        val l = d.remove(PlayerControl.Speed).remove(PlayerControl.Lock)
        assertNull(l.zoneOf(PlayerControl.Speed))
        assertEquals(listOf(PlayerControl.Speed, PlayerControl.Lock), l.removed)
        assertFalse(PlayerControl.Speed in l.overflow)
        assertFalse(PlayerControl.Lock in l.overflow)
        assertTrue(PlayerControl.Mute in l.overflow)
        assertTrue(l.isRemoved(PlayerControl.Lock))

        val back = PlayerLayout.decode(l.encode())
        assertEquals(l.removed, back.removed)
        assertEquals(l.overflow, back.overflow)
        assertTrue("off=" in l.encode())

        // From hidden to «Ещё» and to the screen.
        val toMore = l.insert(PlayerControl.Lock, null, 0)
        assertTrue(PlayerControl.Lock in toMore.overflow)
        assertFalse(PlayerControl.Lock in toMore.removed)
        val restored = l.restore(PlayerControl.Speed)
        assertEquals(PlayerZone.Top, restored.zoneOf(PlayerControl.Speed))
        assertFalse(restored.isRemoved(PlayerControl.Speed))
        assertFalse("speed" in restored.encode().substringAfter("off=", ""))
    }

    @Test
    fun moreItselfIsHiddenNotInMore() {
        val l = PlayerLayout.Default.insert(PlayerControl.More, null, 0)
        assertTrue(PlayerControl.More in l.removed)
        assertFalse(PlayerControl.More in l.overflow)
        assertEquals(l.removed, PlayerLayout.Default.remove(PlayerControl.More).removed)
        // An old v2 layout without «off» keeps its hidden buttons in «Ещё».
        val old = PlayerLayout.decode("v=2;top=quality,more;center=play;bottomStart=;bottomEnd=")
        assertTrue(old.removed.isEmpty())
        assertTrue(PlayerControl.Lock in old.overflow)
        // A button on the screen is never «off», whatever the text says.
        assertTrue(PlayerLayout.decode("v=2;top=quality,more;center=play;off=quality,lock").removed == listOf(PlayerControl.Lock))
    }

    @Test
    fun retiringTheStandalonePickerPreservesTheOtherControls() {
        val old = PlayerLayout.decode("v=4;top=speed,includer,dub,quality,more;center=play;icons=includer,speed;off=includer,lock")
        assertEquals(listOf(PlayerControl.Speed, PlayerControl.Dub, PlayerControl.Quality, PlayerControl.More), old.items(PlayerZone.Top))
        assertEquals(listOf(PlayerControl.PlayPause), old.items(PlayerZone.Center))
        assertTrue(old.isIconOnly(PlayerControl.Speed))
        assertEquals(listOf(PlayerControl.Lock), old.removed)
        assertFalse("includer" in old.encode())
    }

    @Test
    fun retiringTheUpscalerKeepsTheRestOfTheSavedLayout() {
        val saved = "v=4;top=speed,upscaler,quality,more;center=play;seekStart=upscaler;" +
            "bottomEnd=episodes;icons=upscaler,quality;off=upscaler,lock"
        val layout = PlayerLayout.decode(saved)

        assertEquals(listOf(PlayerControl.Speed, PlayerControl.Quality, PlayerControl.More), layout.items(PlayerZone.Top))
        assertEquals(listOf(PlayerControl.PlayPause), layout.items(PlayerZone.Center))
        assertTrue(layout.items(PlayerZone.SeekStart).isEmpty())
        assertEquals(listOf(PlayerControl.Episodes), layout.items(PlayerZone.BottomEnd))
        assertTrue(layout.isIconOnly(PlayerControl.Quality))
        assertEquals(listOf(PlayerControl.Lock), layout.removed)
        assertNull(PlayerControl.of("upscaler"))
        assertFalse("upscaler" in layout.encode())
        assertEquals(layout.items(PlayerZone.Top), PlayerLayout.decode(layout.encode()).items(PlayerZone.Top))
    }

    @Test
    fun oldLayoutsGetTheDubButtonNextToQuality() {
        // Saved before «Озвучка»: it comes right after «Видео и качество».
        val onScreen = PlayerLayout.decode("v=2;top=speed,quality,audio,more;center=play;bottomStart=;bottomEnd=;icons=quality")
        assertEquals(
            listOf(PlayerControl.Speed, PlayerControl.Quality, PlayerControl.Dub, PlayerControl.Audio, PlayerControl.More),
            onScreen.items(PlayerZone.Top),
        )
        // «Только значок» of the quality is kept for the dub too.
        assertTrue(onScreen.isIconOnly(PlayerControl.Dub))
        // The quality in «Ещё»: the dub waits there as well.
        val inMore = PlayerLayout.decode("v=2;top=speed,more;center=play;bottomStart=;bottomEnd=")
        assertTrue(PlayerControl.Dub in inMore.overflow)
        // The quality hidden: so is the dub.
        val hidden = PlayerLayout.decode("v=2;top=speed,more;center=play;bottomStart=;bottomEnd=;off=quality")
        assertTrue(PlayerControl.Dub in hidden.removed)
        // A v3 layout is taken as it is: a dub moved away stays away.
        val moved = PlayerLayout.Default.move(PlayerControl.Dub, null)
        assertEquals(moved, PlayerLayout.decode(moved.encode()))
        assertEquals(PlayerControl.Dub, PlayerLayout.Default.items(PlayerZone.Top)[1])
    }
}
