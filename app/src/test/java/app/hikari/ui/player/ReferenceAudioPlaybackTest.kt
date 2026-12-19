@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import android.os.Looper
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
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** First open the original video (when there is an active selection), then run Hikari's real mixed playback. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class)
class ReferenceAudioPlaybackTest {
    @Test fun priorSelectedSidecarIsTheReferenceEvenWhenTwoHaveSameLabel() = checkReference(Reference.SELECTED_SIDECAR)
    @Test fun soleDeclaredSidecarRescuesVideoOnlyReference() = checkReference(Reference.SOLE_SIDECAR)
    @Test fun ordinaryHlsProbesNativeAlternateWithoutApplyingAnUnprovedOffset() = checkReference(Reference.HLS)

    private enum class Reference { SELECTED_SIDECAR, SOLE_SIDECAR, HLS }

    private fun checkReference(kind: Reference) {
        val audio = score()
        val files = readFixtures()
        files["/match.wav"] = wav(audio)
        files["/wrong.wav"] = wav(score(117))
        files["/donor.wav"] = wav(audio, LAG_MS)
        if (kind == Reference.HLS) {
            files["/master.m3u8"] = """
                #EXTM3U
                #EXT-X-VERSION:7
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="sound",NAME="Reference",DEFAULT=YES,AUTOSELECT=YES,LANGUAGE="ru",URI="audio.m3u8"
                #EXT-X-STREAM-INF:BANDWIDTH=400000,CODECS="avc1.64000a,ipcm",RESOLUTION=16x16,AUDIO="sound"
                video.m3u8
            """.trimIndent().plus("\n").encodeToByteArray()
            fillPcmFragments(files.getValue("/audio.m4s"), audio)
        }
        val trace = ConcurrentLinkedQueue<Pair<String, String?>>()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.url.encodedPath
                    val range = request.headers["Range"]
                    val bytes = files[path] ?: return MockResponse.Builder().code(404).build()
                    return response(bytes, range)
                }
            }
            server.start()
            // Map the fixture-only hostname to the loopback test server. No outside network,
            // and Hikari's own source client, timeout, and byte-range checks still run.
            val address = InetAddress.getLoopbackAddress()
            val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(Dns { host ->
                check(host == "fixture.invalid")
                listOf(address)
            }).addInterceptor { chain ->
                // The probe derives a new client with its four-second deadline; ordinary
                // playback is unbounded, so its HLS warmup doesn't satisfy this assertion.
                val request = chain.request()
                if (chain.call().timeout().timeoutNanos() == TimeUnit.SECONDS.toNanos(4)) {
                    trace.add(request.url.encodedPath to request.header("Range"))
                }
                chain.proceed(request)
            }.build()
            fun url(path: String) = server.url(path).newBuilder().host("fixture.invalid").build().toString()
            val refUrl = url("/match.wav")
            val picture = Video(videoUrl = url(if (kind == Reference.HLS) "/master.m3u8" else "/video.mp4"),
                videoTitle = "Fixture picture", audioTracks = when (kind) {
                    Reference.SELECTED_SIDECAR -> listOf(Track(url("/wrong.wav"), "ru"), Track(refUrl, "ru"))
                    Reference.SOLE_SIDECAR -> listOf(Track(refUrl, "ru"))
                    Reference.HLS -> emptyList()
                })
            val donor = Video(url("/donor.wav"), "Fixture donor")
            val pictureMime = if (kind == Reference.HLS) MimeTypes.APPLICATION_M3U8 else MimeTypes.VIDEO_MP4
            val v = IncluderStream(IncluderChoice(1, "Picture", "", "", "", "", 0, picture, original = true),
                picture, emptyMap(), pictureMime, client)
            val a = IncluderStream(IncluderChoice(2, "Donor", "", "", "", "", 0, donor),
                donor, emptyMap(), MimeTypes.AUDIO_WAV, client)
            val original = Playback(1, 7L, picture, emptyMap(), START_MS, 0, 0,
                mimeType = pictureMime, restrictedClient = client, resumePlaying = false,
                selectAudioUrl = refUrl.takeIf { kind == Reference.SELECTED_SIDECAR })
            val mixed = original.copy(token = 2, mix = IncluderMix(a, v, remember = false))
            assertFalse(mixed.canMeasureFrames(null)) // Audio-only donor: only reference PCM can establish a match.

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
                // Supply the player/model without starting unrelated app/catalogue UI. The
                // real prepare, onReady, sync decoding, matcher and offset operations run.
                activity.field("player").set(activity, player)
                activity.field("renderers").set(activity, HikariRenderersFactory(activity))
                player.addListener(listener)
                if (kind != Reference.SOLE_SIDECAR) {
                    state.value = PlayerState(playback = original)
                    prepare.invoke(activity, original, false, null)
                    waitFor("ordinary reference playback", player) {
                        if (player.playbackState != Player.STATE_READY) false else {
                            val selected = player.currentTracks.selectedAudioFormat()
                            if (kind == Reference.HLS) selected != null
                            else selected?.externalAudio?.url == refUrl
                        }
                    }
                }
                trace.clear()
                state.value = PlayerState(playback = mixed)
                prepare.invoke(activity, mixed, false, null)
                waitFor("automatic reference match", player) {
                    (actions.appliedAudioOffsetMs != 0L && player.playbackState == Player.STATE_READY) ||
                        (!actions.syncing && actions.syncStatus.contains("Сдвиг не изменён"))
                }
                // This master may not deliver enough probe PCM by its deadline (the old
                // and stock HLS factories both time out on it). A real offset must still
                // be right, and an inconclusive capture must not move playback at all.
                if (kind == Reference.HLS && actions.appliedAudioOffsetMs == 0L) {
                    assertTrue(actions.syncStatus, actions.syncStatus.contains("Сдвиг не изменён"))
                } else {
                    assertTrue("${kind.name}: ${actions.syncStatus}; requests=$trace",
                        abs(actions.appliedAudioOffsetMs - LAG_MS) <= 25L)
                }
                val refPath = if (kind == Reference.HLS) "/audio.m4s" else "/match.wav"
                assertTrue("The probe must actually read reference audio: $trace",
                    trace.any { it.first == refPath && it.second != null })
                assertTrue("The reference must not choose the other same-label sidecar: $trace",
                    trace.none { it.first == "/wrong.wav" })
                assertEquals(START_MS, player.currentPosition)
                assertFalse(player.playWhenReady)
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

    // The test resource contains only generated grey video and actual fMP4 PCM container
    // framing with a silence payload. Fill mdat without changing sample counts or byte ranges.
    private fun fillPcmFragments(fmp4: ByteArray, score: ShortArray) {
        val header = ByteBuffer.wrap(fmp4).order(ByteOrder.BIG_ENDIAN)
        val pcm = ByteBuffer.wrap(fmp4).order(ByteOrder.LITTLE_ENDIAN)
        var at = 0
        var sample = 0
        while (at < fmp4.size) {
            val length = header.getInt(at)
            require(length in 8..fmp4.size - at)
            if (header.getInt(at + 4) == 0x6d646174) {
                for (p in at + 8 until at + length step 2) pcm.putShort(p, score[sample++])
            }
            at += length
        }
        assertEquals(score.size, sample)
    }

    private fun score(seed: Int = 37) = ShortArray(150 * RATE).also { pcm ->
        val rng = Random(seed)
        for ((start, stop) in listOf(23 to 45, 104 to 126)) {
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
        const val START_MS = 30_000L
        const val LAG_MS = 400
    }
}
