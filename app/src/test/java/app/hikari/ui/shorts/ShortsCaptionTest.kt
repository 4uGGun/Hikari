package app.hikari.ui.shorts

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShortsCaptionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun verifiedModelInstalledOnlyOnceComplete() = runBlocking {
        val model = File(folder.root, "model.bin")
        val data = ByteArray(160_000) { it.toByte() }
        val sha = MessageDigest.getInstance("SHA-256").digest(data).toHexString()
        val progress = mutableListOf<Int>()
        installModel(data.inputStream(), model, data.size.toLong(), sha) {
            assertFalse(model.exists())
            progress += it
        }
        assertEquals(100, progress.last())
        assertArrayEquals(data, model.readBytes())
        for (invalid in listOf(data.copyOf(900), ByteArray(data.size), data.copyOf(data.size + 1))) {
            try {
                installModel(invalid.inputStream(), model, data.size.toLong(), sha) {}
                fail("invalid model accepted")
            } catch (_: IOException) {}
            assertArrayEquals(data, model.readBytes())
        }
        assertEquals(1, folder.root.listFiles()!!.size)
    }

    @Test fun shortWordsHaveSeparateHighlightsAndClipOffsets() {
        val words = captionWords("0\t0\tТы\n0\t0\tменя\n180\t800\tслышишь?\n1800\t3000\tДа!".encodeToByteArray(), 12000, 2000)
        val lines = captionLines(words)
        assertEquals(2, lines.size)
        assertEquals(0, activeCaption(lines, 12020)?.index)
        assertEquals(1, activeCaption(lines, 12100)?.index)
        assertEquals(2, activeCaption(lines, 12500)?.index)
        assertNull(activeCaption(lines, 13000))
        assertEquals("Да!", activeCaption(lines, 13999)?.words?.single()?.text)
        assertNull(activeCaption(lines, 14000))
        assertNull(activeCaption(lines, 100))
    }

    @Test fun adjacentWindowsShareAudioButNotDisplayedWords() {
        val first = captionAudioRange(0L, 16_000L)
        val second = captionAudioRange(CAPTION_WINDOW, 16_000L)
        assertEquals(0L, first.startMs)
        assertTrue(second.startMs < CAPTION_WINDOW && first.endMs > CAPTION_WINDOW)
        assertEquals(16_000L, second.endMs)
        val words = listOf(CaptionWord("Ты", 7500, 7700), CaptionWord("меня", 7800, 8200),
            CaptionWord("слышишь?", 8200, 8600))
        val left = captionWindow(words, 0L)
        val right = captionWindow(words, CAPTION_WINDOW)
        assertEquals(words.map { it.text }, (left + right).map { it.text })
        assertEquals(CAPTION_WINDOW, right.first().start)
        assertTrue(left.all { it.end <= CAPTION_WINDOW })
    }

    @Test fun linesBreakAtFourWordsOrLongPauses() {
        val words = List(9) { CaptionWord("раз", it * 200L, it * 200L + 120) }
        assertEquals(listOf(4, 4, 1), captionLines(words).map { it.size })
        assertEquals(2, captionLines(listOf(words.first(), words.last())).size)
    }
}
