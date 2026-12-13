@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.shorts

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class WhisperSmokeTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun russianSpeechThroughClippedMediaAndNativeBridge() {
        val dir = File("../build/shorts-check")
        val pcm = File(dir, "phrase.pcm")
        val available = CaptionModel.entries.filter { File(dir, it.fileName).isFile }
        assumeTrue(System.getProperty("java.library.path").orEmpty().split(File.pathSeparator).any {
            File(it, System.mapLibraryName("hikari_whisper")).isFile
        } && pcm.isFile && available.isNotEmpty())
        val data = ByteBuffer.wrap(pcm.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val audio = ByteBuffer.allocate(44 + 20 * 32000).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(capacity() - 8); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(16000); putInt(32000); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(capacity() - 44)
            position(44 + 4 * 32000)
            while (data.hasRemaining()) putShort((data.get() * 32767).toInt().toShort())
        }.array()
        val media = ProgressiveMediaSource.Factory { ByteArrayDataSource(audio) }
            .createMediaSource(MediaItem.fromUri("memory://shorts/speech.wav"))
        val duration = captionAudioRange(0L, 12_000L).durationMs
        val clip = ClippingMediaSource(media, 4_000_000, 4_000_000 + duration * 1000)
        val context = ApplicationProvider.getApplicationContext<TestApp>()
        val decoding = CoroutineScope(Dispatchers.Main.immediate).async { captionAudio(context, clip, 4000, duration) }
        try {
            for (i in 1..400) {
                shadowOf(Looper.getMainLooper()).idleFor(25, TimeUnit.MILLISECONDS)
                if (decoding.isCompleted) break
                Thread.sleep(10)
            }
            assertTrue(decoding.isCompleted)
        } finally {
            decoding.cancel()
        }
        val samples = runBlocking { decoding.await() }
        for (model in available) {
            val file = File(folder.root, model.fileName)
            File(dir, model.fileName).inputStream().use { input ->
                runBlocking { installModel(input, file, model.size, model.sha256) {} }
            }
            val engine = WhisperNative.open(file.absolutePath)
            assertTrue(engine != 0L)
            try {
                WhisperNative.cancel(engine)
                assertTrue(WhisperNative.recognize(engine, samples) == null)
                WhisperNative.resetCancellation(engine)
                val start = System.nanoTime()
                val words = captionWindow(captionWords(checkNotNull(WhisperNative.recognize(engine, samples)),
                    0, samples.size / 16L), 0L)
                println("$model: " + (System.nanoTime() - start) / 1_000_000 + " ms, " + words.joinToString(" ") { it.text })
                val lines = captionLines(words)
                val word = words.first { it.text.contains("погод") }
                val visible = requireNotNull(activeCaption(lines, word.start))
                assertTrue(visible.words[visible.index] == word)
                assertTrue(words.size > 4 && words.last().start > 2000 && words.any { it.text.contains("погод") })
            } finally {
                WhisperNative.close(engine)
            }
        }
    }
}
