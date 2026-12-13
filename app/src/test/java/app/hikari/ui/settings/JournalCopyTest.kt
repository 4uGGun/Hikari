package app.hikari.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Copying the journal. A clipboard will not carry hundreds of kilobytes, so a long journal is shortened — but
 * from the old end, and never past the two lines that say which build the report came from. Cutting the tail
 * off the whole text, as this once did, threw away exactly those lines.
 */
class JournalCopyTest {
    private val about = "Hikari 1.21.0 (41) · a1b2c3d4\nAndroid 16 (SDK 36), Xiaomi 23122PCD1G"

    @Test
    fun aJournalThatFitsIsCopiedWhole() {
        val text = "$about\n\n11.11 17:35:41 I/Player: Запуск\n11.11 17:40:10 E/Player: Прервано\n"
        assertEquals(text, journalClip(about, text, max = 10_000))
    }

    @Test
    fun aLongJournalKeepsTheBuildAndTheNewestRecords() {
        val old = (1..4000).joinToString("\n") { "11.11 10:00:00 I/Player: старая запись $it" }
        val newest = "11.11 17:40:10 E/Player: Воспроизведение прервано (ERROR_CODE_FAILED_RUNTIME_CHECK)"
        val text = "$about\n\n$old\n$newest\n"
        val clip = journalClip(about, text, max = 2_000)

        assertTrue("буфер не должен превышать предел", clip.length <= 2_000)
        // The build and the phone: the first thing a report has to say, and what the old code dropped.
        assertTrue("шапка потеряна", clip.startsWith(about))
        assertTrue("нет пометки об обрезке", "старые записи опущены" in clip)
        // What happened last is what matters.
        assertTrue("свежая запись потеряна", newest in clip)
        assertTrue("старые записи должны были уйти", "старая запись 1\n" !in clip)
    }

    @Test
    fun anAbsurdlySmallLimitStillSaysWhichBuild() {
        val clip = journalClip(about, "x".repeat(5_000), max = 10)
        assertTrue(clip.startsWith(about))
    }
}
