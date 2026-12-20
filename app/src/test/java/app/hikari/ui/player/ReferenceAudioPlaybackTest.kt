@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.AppContainer
import app.hikari.TestApp
import app.hikari.player.HikariRenderersFactory
import app.hikari.player.externalAudio
import app.hikari.player.ShortsClip
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Dns
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Test the real Activity workflow; a fake video renderer and a deterministic input replace hardware PCM output. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class ReferenceAudioPlaybackTest {
    @Test fun audioOnlyDonorDoesNotStartAlternativeSyncOrChangePlayback() = checkReference(400)
    @Test fun anAudioOnlyDonorIsNotMatchedAgainstAnotherPicturesTimeline() = checkReference(-400, samePicture = false)

    private fun checkReference(lagMs: Int, samePicture: Boolean = true) {
        val audio = score()
        val files = readFixtures()
        files["/match.wav"] = wav(audio)
        files["/wrong.wav"] = wav(score(117))
        files["/donor.wav"] = wav(audio, lagMs)
        files["/other.mp4"] = files.getValue("/video.mp4")
        val trace = ConcurrentLinkedQueue<Pair<String, String?>>()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val bytes = files[request.url.encodedPath] ?: return MockResponse.Builder().code(404).build()
                    return response(bytes, request.headers["Range"])
                }
            }
            server.start()
            val address = InetAddress.getLoopbackAddress()
            val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(Dns { host ->
                check(host == "fixture.invalid")
                listOf(address)
            }).addInterceptor { chain ->
                // The bounded sync probe derives a new client with a 4 s deadline.
                // Regular player prepares (including the apply/handoff) do not count.
                val request = chain.request()
                if (chain.call().timeout().timeoutNanos() == TimeUnit.SECONDS.toNanos(4)) {
                    trace.add(request.url.encodedPath to request.header("Range"))
                }
                chain.proceed(request)
            }.build()
            fun url(path: String) = server.url(path).newBuilder().host("fixture.invalid").build().toString()
            val refUrl = url("/match.wav")
            val picture = Video(videoUrl = url("/video.mp4"), videoTitle = "Fixture picture",
                audioTracks = listOf(Track(url("/wrong.wav"), "ru"), Track(refUrl, "ru")))
            val targetPicture = if (samePicture) picture else picture.copy(videoUrl = url("/other.mp4"))
            val donor = Video(url("/donor.wav"), "Fixture donor")
            val v = IncluderStream(IncluderChoice(1, "Picture", "", "", "", "", 0, targetPicture, original = true),
                targetPicture, emptyMap(), MimeTypes.VIDEO_MP4, client)
            val a = IncluderStream(IncluderChoice(2, "Donor", "", "", "", "", 0, donor),
                donor, emptyMap(), MimeTypes.AUDIO_WAV, client)
            val original = Playback(1, 7L, picture, emptyMap(), START_MS, 0, 0,
                mimeType = MimeTypes.VIDEO_MP4, restrictedClient = client, resumePlaying = false, selectAudioUrl = refUrl)
            val mixed = original.copy(token = 2, mix = IncluderMix(a, v, remember = false))
            assertFalse(mixed.canMeasureFrames(null))

            val activity = Robolectric.buildActivity(PlayerActivity::class.java).get()
            val container = AppContainer(activity.application)
            val vm = ViewModelProvider(activity, viewModelFactory { initializer { PlayerViewModel(container) } })[PlayerViewModel::class.java]
            @Suppress("UNCHECKED_CAST")
            val state = vm.field("_state").get(vm) as MutableStateFlow<PlayerState>
            val player = ExoPlayer.Builder(activity, RenderersFactory { _, _, _, _, _ ->
                arrayOf(SampleReader(C.TRACK_TYPE_VIDEO), SampleReader(C.TRACK_TYPE_AUDIO))
            }).build()
            val listener = activity.field("listener").get(activity) as Player.Listener
            val actions = activity.field("actions").get(activity) as PlayerActions
            val prepare = activity.javaClass.getDeclaredMethod("prepare", Playback::class.java,
                Boolean::class.javaPrimitiveType, ShortsClip::class.java).apply { isAccessible = true }
            try {
                @Suppress("UNCHECKED_CAST")
                val playerState = activity.field("mainPlayer\$delegate").get(activity) as MutableState<ExoPlayer?>
                playerState.value = player
                activity.field("renderers").set(activity, HikariRenderersFactory(activity))
                player.addListener(listener)
                state.value = PlayerState(playback = original)
                prepare.invoke(activity, original, false, null)
                waitFor("ordinary reference playback", player) {
                    player.playbackState == Player.STATE_READY && player.currentTracks.selectedAudioFormat()?.externalAudio?.url == refUrl
                }
                trace.clear()
                state.value = PlayerState(playback = mixed)
                prepare.invoke(activity, mixed, false, null)
                waitFor("playback without background sync", player) {
                    player.playbackState == Player.STATE_READY && !actions.syncing
                }
                assertEquals("", actions.syncStatus)
                actions.quickSynchronize()
                shadowOf(Looper.getMainLooper()).idle()
                assertFalse(actions.syncing)
                assertTrue(actions.syncStatus, actions.syncStatus.contains("Сдвиг не изменён"))
                assertEquals(0L, actions.appliedAudioOffsetMs)
                assertTrue("An audio-only donor must not open auxiliary media reads: $trace", trace.isEmpty())
                assertEquals(START_MS, player.currentPosition)
                assertFalse(player.playWhenReady)
                assertEquals(mixed, state.value.playback)
            } finally {
                player.removeListener(listener)
                activity.javaClass.getDeclaredMethod("clearIncluder", Boolean::class.javaPrimitiveType)
                    .apply { isAccessible = true }.invoke(activity, false)
                player.release()
                activity.viewModelStore.clear()
                container.scope.cancel()
            }
        }
    }

    private fun response(bytes: ByteArray, range: String?): MockResponse {
        val spans = range?.removePrefix("bytes=")?.split('-', limit = 2)
        val start = spans?.get(0)?.toIntOrNull() ?: 0
        val end = spans?.getOrNull(1)?.toIntOrNull()?.coerceAtMost(bytes.lastIndex) ?: bytes.lastIndex
        if (start !in 0..end) return MockResponse.Builder().code(416)
            .addHeader("Content-Range", "bytes */${bytes.size}").build()
        return MockResponse.Builder().code(if (range == null) 200 else 206).apply {
            if (range != null) addHeader("Content-Range", "bytes $start-$end/${bytes.size}")
        }.body(Buffer().write(bytes, start, end - start + 1)).build()
    }

    private fun readFixtures(): MutableMap<String, ByteArray> =
        ZipInputStream(javaClass.getResourceAsStream("/includer/reference-runtime.zip")!!).use { zip ->
            buildMap {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    put("/${entry.name}", zip.readBytes())
                }
            }.toMutableMap()
        }

    private fun score(seed: Int = 37) = ShortArray(150 * RATE).also { pcm ->
        val rng = Random(seed)
        for ((start, stop) in listOf(4 to 23, 104 to 126)) {
            var pos = start * RATE
            while (pos < stop * RATE) {
                val n = minOf(rng.nextInt(1_200, 3_900), stop * RATE - pos)
                val f = 2 * PI * rng.nextInt(300, 2_800) / RATE
                val g = 2 * PI * rng.nextInt(500, 3_700) / RATE
                for (i in 0 until n) pcm[pos + i] =
                    ((1 - i.toDouble() / n) * (8_000 * sin(f * i) + 5_000 * sin(g * i))).roundToInt().toShort()
                pos += n
            }
        }
    }

    private fun wav(score: ShortArray, lagMs: Int = 0): ByteArray =
        ByteBuffer.allocate(44 + score.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".encodeToByteArray()); putInt(capacity() - 8); put("WAVEfmt ".encodeToByteArray())
            putInt(16); putShort(1); putShort(1); putInt(RATE); putInt(RATE * 2); putShort(2); putShort(16)
            put("data".encodeToByteArray()); putInt(score.size * 2)
            val delay = lagMs * RATE / 1_000
            for (i in score.indices) putShort(score.getOrElse(i - delay) { 0 })
        }.array()

    private fun waitFor(where: String, player: Player, predicate: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        // Let real playback and loopback HTTP threads finish a turn before advancing the Robolectric clock.
        repeat(1_500) {
            main.idleFor(10, TimeUnit.MILLISECONDS)
            player.playerError?.let { throw AssertionError(where, it) }
            if (predicate()) return
            Thread.sleep(10)
        }
        fail("$where did not finish (player state ${player.playbackState})")
    }

    private fun Any.field(name: String) = javaClass.getDeclaredField(name).apply { isAccessible = true }

    private class SampleReader(type: Int) : BaseRenderer(type) {
        private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        private val holder = FormatHolder()
        private var readAny = false
        override fun getName() = "FixtureSampleReader"
        override fun supportsFormat(format: Format) = RendererCapabilities.create(
            if (MimeTypes.getTrackType(format.sampleMimeType) == trackType) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE,
        )
        override fun isReady() = readAny || isSourceReady
        override fun isEnded() = hasReadStreamToEnd() && isCurrentStreamFinal
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            buffer.clear()
            if (readSource(holder, buffer, 0) == C.RESULT_BUFFER_READ && !buffer.isEndOfStream) readAny = true
        }
    }

    private companion object {
        const val RATE = 16_000
        const val START_MS = 18_000L
    }
}
