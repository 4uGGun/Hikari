package app.hikari.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The torrent of the video played before is closed when the player says it let its stream go — not on a timer,
 * and never while the player is still reading it.
 */
class TorrentHandoverTest {
    @Test
    fun theFirstTorrentLeavesNothingBehind() {
        val handover = TorrentHandover()
        assertNull(handover.handed(1, "a"))
        assertEquals(emptyList<String>(), handover.released(1))
    }

    @Test
    fun theTorrentPlayedBeforeIsClosedOnceThePlayerLetItGo() {
        val handover = TorrentHandover()
        handover.handed(1, "a")
        assertEquals("a", handover.handed(2, "b"))
        // Not before the player says so.
        assertEquals(listOf("a"), handover.released(2))
        // And only once.
        assertEquals(emptyList<String>(), handover.released(2))
    }

    /**
     * The video playing before reports itself in the moment between a new one being handed over and the player
     * taking it. Its word must not close the torrent it is still reading.
     */
    @Test
    fun theWordOfTheVideoPlayedBeforeDoesNotCount() {
        val handover = TorrentHandover()
        handover.handed(1, "a")
        handover.handed(2, "b")
        assertEquals(emptyList<String>(), handover.released(1))
        assertEquals(listOf("a"), handover.released(2))
    }

    @Test
    fun anotherEpisodeOfTheSameTorrentClosesNothing() {
        val handover = TorrentHandover()
        handover.handed(1, "a")
        assertNull(handover.handed(2, "a"))
        assertEquals(emptyList<String>(), handover.released(2))
    }

    @Test
    fun aVideoThatIsNoTorrentStillClosesTheOneBefore() {
        val handover = TorrentHandover()
        handover.handed(1, "a")
        assertEquals("a", handover.handed(2, null))
        assertEquals(listOf("a"), handover.released(2))
    }

    /** Back to the torrent it just left (an episode that failed, then the previous one again): it stays open. */
    @Test
    fun theTorrentCameBackBeforeThePlayerLetItGo() {
        val handover = TorrentHandover()
        handover.handed(1, "a")
        handover.handed(2, "b")
        handover.handed(3, "a")
        // «a» is being read again, so only the one it bounced through is closed.
        assertEquals(listOf("b"), handover.released(3))
        assertNull(handover.timedOut("a"))
    }

    /** Episodes switched faster than the player takes them: every torrent left behind is still closed. */
    @Test
    fun noTorrentIsLostWhenSwitchingFast() {
        val handover = TorrentHandover()
        handover.handed(1, "a")
        assertEquals("a", handover.handed(2, "b"))
        assertEquals("b", handover.handed(3, "c"))
        assertEquals(listOf("a", "b"), handover.released(3))
    }

    @Test
    fun aPlayerThatNeverSaysSoStillClosesIt() {
        val handover = TorrentHandover()
        handover.handed(1, "a")
        val waiting = handover.handed(2, "b")
        assertEquals("a", handover.timedOut(waiting!!))
        // Closed already: neither the failsafe nor the player closes it twice.
        assertNull(handover.timedOut("a"))
        assertEquals(emptyList<String>(), handover.released(2))
    }

    @Test
    fun theFailsafeOfAnOlderHandoverDoesNotTouchALaterOne() {
        val handover = TorrentHandover()
        handover.handed(1, "a")
        handover.handed(2, "b")
        assertEquals(listOf("a"), handover.released(2))
        // «b» is playing now and «c» is what waits: the failsafe armed for «a» finds nothing to close.
        handover.handed(3, "c")
        assertNull(handover.timedOut("a"))
        assertEquals(listOf("b"), handover.released(3))
    }
}
