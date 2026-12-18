@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import android.os.Looper
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import app.hikari.data.AppSettings
import app.hikari.data.db.EpisodeEntity
import app.hikari.ui.theme.HikariTheme
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w860dp-h400dp-land-xhdpi")
class IncluderTest {
    @get:Rule val compose = createComposeRule()
    private val ep = EpisodeEntity(id = 7, animeId = 1, url = "7", name = "Серия 7", episodeNumber = 7f)
    private val first = Video("https://a.example/7.mp4", "Studio A 720p", 720)
    private val second = IncluderChoice(2, "Плагин B", "series", "Видео", "Original", "original", 2160,
        Video("https://b.example/7.mp4", "Original 2160p", 2160))
    private val state = PlayerState(episode = ep, sourceId = 1, sourceName = "Плагин A", episodeTitle = ep.name,
        hosters = listOf(HosterItem("Видео", listOf(first))), status = null,
        playback = Playback(1, ep.id, first, emptyMap(), 800, 0, 0),
        includer = IncluderState(options = listOf(second), searched = true))

    @Test fun keepsTheSelectedDubWhenMedia3RenamesTheGroup() {
        val firstDub = Format.Builder().setSampleMimeType("audio/mp4a-latm").setId("1").build()
        val secondDub = firstDub.buildUpon().setId("2").build()
        fun audio(id: String, secondSelected: Boolean) = Tracks(listOf(Tracks.Group(
            TrackGroup(id, firstDub, secondDub), false, intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED),
            booleanArrayOf(!secondSelected, secondSelected),
        )))
        val chosen = audio("main", true).selectedAudioFormat()
        val merged = audio("1:main", false)
        val override = merged.audioOverride(chosen, null)
        assertEquals(merged.groups.single().mediaTrackGroup, override?.mediaTrackGroup)
        assertEquals(listOf(1), override?.trackIndices)
        assertNull(merged.audioOverride(null, null))
    }

    @Test fun picksExactEpisodeAndNeverGuessesByListPosition() {
        val episodes = listOf(8f, 7.5f, 7f, 6f).map { n -> SEpisode.create().apply { episode_number = n } }
        assertEquals(listOf(episodes[2]), matchingEpisodes(ep, false, episodes))
        assertTrue(matchingEpisodes(ep.copy(episodeNumber = -1f), false, episodes).isEmpty())
        assertTrue(matchingEpisodes(ep, true, listOf(episodes.first())).isEmpty())
    }

    @Test fun restoresNewEpisodeLinkAndNeverSubstitutesAnotherDub() {
        val next = second.copy(video = second.video.copy(videoUrl = "https://b.example/8.mp4"))
        val other = next.copy(dubKey = "other", height = 1080)
        assertEquals(next, listOf(other, next).restore(second, audio = true))
        assertNull(listOf(other).restore(second, audio = true))
        assertEquals(other, listOf(other).restore(second, audio = false))
        assertNull(listOf(next.copy(sourceId = 9)).restore(second, audio = false))
    }

    @Test fun anotherPluginCanOfferQualityWithoutTheChosenDub() = runBlocking {
        val src = object : AnimeSource {
            override val id = 2L
            override val name = "Плагин B"
            override suspend fun getSeasonList(anime: SAnime): List<SAnime> = emptyList()
            override suspend fun getVideoList(episode: SEpisode) = listOf(second.video)
        }
        val option = loadIncluderChoices(src, "series", SEpisode.create(), Semaphore(2)).single()
        assertEquals(2160, option.height)
        assertNotEquals(state.localChoices().single().dubKey, option.dubKey)
    }

    @Test fun bestForChosenSourceKeepsOriginalAudioAndDoesNotUseAnotherPluginsMaximum() {
        var selected: IncluderPair? = null
        val actions = object : PlayerActions {
            override fun applyIncluder(pair: IncluderPair?) { selected = pair }
            override fun back() = Unit
            override fun next() = Unit
            override fun prev() = Unit
            override fun playEpisode(id: Long) = Unit
            override fun selectVideo(hoster: Int, video: Int) = Unit
            override fun loadHoster(hoster: Int) = Unit
            override fun loadAllHosters() = Unit
            override fun retry() = Unit
            override fun openWebView(url: String) = Unit
            override fun enterPip() = Unit
            override val pipSupported = true
            override fun setSubtitleScale(scale: Float) = Unit
            override var brightness: Float = -1f
        }
        val other = second.copy(sourceId = 3, sourceName = "Плагин C", height = 4320,
            video = Video("https://c.example/7.mp4", "Original 4320p", 4320))
        val sources = listOf(second, other).map { IncluderSource(it.sourceId, it.sourceName, loading = false) }
        val current = state.copy(includer = IncluderState(options = listOf(second, other), sources = sources, searched = true))
        compose.setContent {
            HikariTheme(AppSettings()) {
                OtherSourcePanel(current, actions, audio = false, onBack = {}, onClose = {})
            }
        }
        compose.onNodeWithText(second.sourceName).performScrollTo().performClick()
        assertNull(selected)
        compose.onNodeWithText("Лучшее качество").performScrollTo().performClick()
        val pair = requireNotNull(selected)
        assertEquals(first, pair.audio.video)
        assertTrue(pair.audio.original)
        assertEquals(second, pair.picture)
        assertTrue(pair.best)
    }

    // Exercise track selection and read encoded samples on the playback thread, without hardware codecs.
    private class SampleReader(type: Int) : BaseRenderer(type) {
        @Volatile var samples = 0
        @Volatile var lastOffsetMs = -1L
        private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        private val holder = FormatHolder()
        override fun getName() = "SampleReader"
        override fun supportsFormat(format: Format) = RendererCapabilities.create(
            if (MimeTypes.getTrackType(format.sampleMimeType) == trackType) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE,
        )
        override fun isReady() = samples > 0 || isSourceReady
        override fun isEnded() = hasReadStreamToEnd() && isCurrentStreamFinal
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            buffer.clear()
            if (readSource(holder, buffer, 0) == C.RESULT_BUFFER_READ && !buffer.isEndOfStream) {
                if (holder.format?.sampleMimeType == MimeTypes.AUDIO_RAW) {
                    val pcmMs = buffer.data!!.order(ByteOrder.LITTLE_ENDIAN).getShort(0).toInt()
                    lastOffsetMs = pcmMs - (buffer.timeUs - streamOffsetUs) / 1000
                }
                samples++
            }
        }
    }

    @Test fun legacyLinkSurvivesResolutionCopy() {
        val link = Video("https://example.org/page", "1080p", null as String?, null, emptyList(), emptyList())
        val copy = link.copyForResolution()
        assertEquals("https://example.org/page", copy.url)
        copy.videoUrl = "https://example.org/resolved.mp4"
        assertEquals("null", link.videoUrl)
    }

    @Test fun separatePlayersFollowSeeksPauseSpeedAndMute() {
        val context = ApplicationProvider.getApplicationContext<TestApp>()
        fun makePlayer(type: Int, file: String): ExoPlayer {
            val readers = RenderersFactory { _, _, _, _, _ -> arrayOf(SampleReader(type)) }
            val bytes = javaClass.getResourceAsStream("/includer/$file.mp4")!!.use { it.readBytes() }
            val source = DefaultMediaSourceFactory(DataSource.Factory { ByteArrayDataSource(bytes) })
                .createMediaSource(MediaItem.fromUri("memory://test/$file.mp4"))
            return ExoPlayer.Builder(context, readers).build().apply { setMediaSource(source); prepare() }
        }
        val picture = makePlayer(C.TRACK_TYPE_VIDEO, "picture")
        val audio = makePlayer(C.TRACK_TYPE_AUDIO, "sound")
        val link = IncluderAudio(picture, audio, 300)
        try {
            link.attach()
            val main = shadowOf(Looper.getMainLooper())
            for (i in 0..300) {
                main.idleFor(20, TimeUnit.MILLISECONDS)
                if (picture.playbackState == Player.STATE_READY && audio.playbackState == Player.STATE_READY) break
                Thread.sleep(10)
            }
            assertEquals(Player.STATE_READY, picture.playbackState)
            assertEquals(Player.STATE_READY, audio.playbackState)
            picture.seekTo(700)
            main.idle() // Media3 delivers Player.Listener.onEvents on the application looper.
            assertEquals(1000L, audio.currentPosition)
            picture.seekTo(100)
            main.idle()
            assertEquals(400L, audio.currentPosition)
            picture.seekTo(850)
            picture.seekTo(700)
            main.idle()
            assertEquals(1000L, audio.currentPosition)
            picture.setPlaybackSpeed(1.5f)
            picture.volume = 0f
            main.idle()
            assertEquals(1.5f, audio.playbackParameters.speed)
            assertEquals(0f, audio.volume)
            // Absolute offsets, not accumulated deltas. Even the first 50ms step must seek.
            for (ms in listOf(-50L, 50L, 0L, -50L)) {
                link.offsetMs = manualSyncValue(ms)
                link.follow(true)
                assertEquals(700L + ms, audio.currentPosition)
            }
            link.offsetMs = -900
            link.follow(true)
            assertEquals(0L, audio.currentPosition)
            assertFalse(audio.playWhenReady)
            picture.seekTo(1200)
            main.idle()
            assertEquals(300L, audio.currentPosition)
            picture.play()
            for (i in 0..150) {
                main.idleFor(5, TimeUnit.MILLISECONDS)
                if (audio.playWhenReady) break
                Thread.sleep(5)
            }
            assertTrue(audio.playWhenReady)
            picture.pause()
            main.idle()
            assertFalse(audio.playWhenReady)
        } finally {
            link.release()
            picture.release()
        }
    }

    @Test fun offset4040UsesOneClockAndSurvivesForwardAndBackwardSeeks() = checkMergedPcm(4040)

    @Test fun firstManualStepAdvancesMergedPcmByFiftyMsAtEverySeek() =
        checkMergedPcm(manualSyncValue(50))

    private fun checkMergedPcm(offsetMs: Long) {
        // The sample value is its original time in ms, so the data and the shifted timestamps can be compared.
        val wav = ByteBuffer.allocate(44 + 12 * 16000).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(capacity() - 8); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(8000); putInt(16000); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(capacity() - 44)
            repeat(12 * 8000) { putShort((it / 8).toShort()) }
        }.array()
        val audio = SampleReader(C.TRACK_TYPE_AUDIO)
        val video = SampleReader(C.TRACK_TYPE_VIDEO)
        val readers = RenderersFactory { _, _, _, _, _ -> arrayOf(video, audio) }
        val player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<TestApp>(), readers).build()
        val main = shadowOf(Looper.getMainLooper())
        val factory = DataSource.Factory {
            ByteArrayDataSource { uri -> if (uri.lastPathSegment == "test.wav") wav else
                javaClass.getResourceAsStream("/includer/" + uri.lastPathSegment)!!.use { it.readBytes() } }
        }
        fun source(name: String) = DefaultMediaSourceFactory(factory).createMediaSource(MediaItem.fromUri("memory://test/$name"))
        try {
            player.setMediaSource(includerSource(source("sample.m3u8"), source("test.wav"), offsetMs), 200)
            player.prepare()
            for (target in listOf(200L, 2600L, 700L)) {
                val before = audio.samples
                if (target != 200L) player.seekTo(target)
                for (i in 0..300) {
                    main.idleFor(15, TimeUnit.MILLISECONDS)
                    player.playerError?.let { throw it }
                    if (player.playbackState == Player.STATE_READY && audio.samples > before) break
                    Thread.sleep(8)
                }
                assertEquals(Player.STATE_READY, player.playbackState)
                assertEquals(target, player.currentPosition)
                assertTrue(audio.samples > before)
                assertEquals(offsetMs, audio.lastOffsetMs)
            }
        } finally {
            player.release()
        }
    }

    @Test fun separatePlaybackDoesNotRepeatSeekWhenDubLags() {
        val context = ApplicationProvider.getApplicationContext<TestApp>()
        val picture = object : ForwardingPlayer(ExoPlayer.Builder(context).build()) {
            override fun getCurrentPosition() = 10_000L
            override fun isPlaying() = true
        }
        val sound = object : ForwardingPlayer(ExoPlayer.Builder(context).build()) {
            var seeks = 0
            var ms = 13_740L
            override fun getCurrentPosition() = ms
            override fun isPlaying() = true
            override fun getPlaybackState() = Player.STATE_READY
            override fun seekTo(positionMs: Long) { seeks++ }
        }
        val link = IncluderAudio(picture, sound, 4040)
        try {
            link.attach()
            repeat(20) { link.follow() }
            assertEquals(1, sound.seeks)
            assertTrue(sound.playbackParameters.speed > 1f)
            sound.ms = 14040L
            link.follow()
            assertEquals(1f, sound.playbackParameters.speed)
            link.offsetMs = -4040L
            link.follow(true)
            sound.ms = 6300L
            repeat(20) { link.follow() }
            assertEquals(2, sound.seeks)
            assertTrue(sound.playbackParameters.speed < 1f)
        } finally {
            link.release()
            picture.release()
        }
    }

    @Test fun delayedDubSeeksOnceWhenTheVideoPassesItsStartBetweenTicks() {
        val context = ApplicationProvider.getApplicationContext<TestApp>()
        val video = object : ForwardingPlayer(ExoPlayer.Builder(context).build()) {
            var ms = 100L
            override fun getCurrentPosition() = ms
        }
        val sound = object : ForwardingPlayer(ExoPlayer.Builder(context).build()) {
            val seeks = mutableListOf<Long>()
            override fun seekTo(positionMs: Long) { seeks += positionMs }
        }
        val link = IncluderAudio(video, sound, -900L)
        try {
            link.attach()
            repeat(3) { link.follow() }
            assertEquals(listOf(0L), sound.seeks)
            video.ms = 982L // timer tick, not an explicit user seek
            link.follow()
            video.ms = 1_060L
            repeat(3) { link.follow() }
            assertEquals(listOf(0L, 82L), sound.seeks)
        } finally {
            link.release()
            video.release()
        }
    }

    @Test fun shiftedHlsSeeksWithPicture() = checkPlayback("sample.m3u8", "incomplete.m3u8", 80, 32000, 950)
    @Test fun hlsWithMissingAudioCodecInMaster() = checkPlayback("sample.m3u8", "incomplete.m3u8", 80, 32000)
    @Test fun mp4PictureWithMp4Audio() = checkPlayback("picture.mp4", "sound.mp4", 64, 44100)
    @Test fun hlsPictureWithMp4Audio() = checkPlayback("sample.m3u8", "sound.mp4", 80, 44100)
    @Test fun mp4PictureWithHlsAudio() = checkPlayback("picture.mp4", "sample.m3u8", 64, 32000)
    @Test fun hlsPictureWithHlsAudio() = checkPlayback("sample.m3u8", "sample.m3u8", 80, 32000)

    private fun checkPlayback(picture: String, sound: String, width: Int, rate: Int, offset: Long = 0) {
        val factory = DataSource.Factory {
            ByteArrayDataSource { uri -> javaClass.getResourceAsStream("/includer/" + uri.lastPathSegment)!!.use { it.readBytes() } }
        }
        fun source(name: String) = DefaultMediaSourceFactory(factory).createMediaSource(MediaItem.fromUri("memory://test/$name"))
        val video = SampleReader(C.TRACK_TYPE_VIDEO)
        val audio = SampleReader(C.TRACK_TYPE_AUDIO)
        val renderers = RenderersFactory { _, _, _, _, _ -> arrayOf(video, audio) }
        val player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<TestApp>(), renderers).build()
        try {
            val main = shadowOf(Looper.getMainLooper())
            fun awaitReady() {
                for (i in 0..350) {
                    main.idleFor(20, TimeUnit.MILLISECONDS)
                    player.playerError?.let { throw it }
                    if (player.playbackState == Player.STATE_READY && video.samples > 0 && audio.samples > 0) return
                    Thread.sleep(10)
                }
                fail("state=${player.playbackState} video=${video.samples} audio=${audio.samples} tracks=${player.currentTracks.groups.map { it.type }}")
            }
            val soundSource = if (sound.endsWith(".m3u8")) {
                includerHlsAudio(factory, MediaItem.fromUri("memory://test/$sound"))
            } else source(sound)
            player.setMediaSource(includerSource(source(picture), soundSource, offset), 800L)
            player.prepare()
            awaitReady()
            val groups = player.currentTracks.groups
            assertTrue(player.currentTracks.hasIncluderTracks())
            assertEquals(width, groups.single { it.type == C.TRACK_TYPE_VIDEO }.getTrackFormat(0).width)
            assertEquals(rate, groups.single { it.type == C.TRACK_TYPE_AUDIO }.getTrackFormat(0).sampleRate)
            assertEquals(800L, player.currentPosition)
            player.seekTo(1600)
            awaitReady()
            assertEquals(1600L, player.currentPosition)
        } finally {
            player.release()
        }
    }
}
