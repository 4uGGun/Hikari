package app.hikari.ui.player

import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.FakePlayer
import app.hikari.TestApp
import app.hikari.data.AppSettings
import app.hikari.data.PlayerControl
import app.hikari.data.PlayerLayout
import app.hikari.data.PlayerZone
import app.hikari.data.db.EpisodeEntity
import app.hikari.ui.theme.HikariTheme
import com.github.takahirom.roborazzi.captureRoboImage
import eu.kanade.tachiyomi.animesource.model.Video
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w860dp-h400dp-land-xhdpi")
class OtherSourcePanelTest {
    @get:Rule val compose = createComposeRule()

    private val current = EpisodeEntity(id = 7, animeId = 1, url = "7", name = "Серия 7", episodeNumber = 7f)
    private val video = Video("https://a.example/7.mp4", "Studio A 720p", 720)
    private val state = PlayerState(animeTitle = "Текущий тайтл", episode = current, episodeTitle = current.name,
        sourceId = 1, sourceName = "Плагин A", hosters = listOf(HosterItem("Видео", listOf(video))),
        playback = Playback(1, current.id, video, emptyMap(), 800, 0, 0), status = null)
    private val icon = object : ColorDrawable(0xFF427FAA.toInt()) {
        var drawn = false
        override fun draw(canvas: Canvas) {
            drawn = true
            super.draw(canvas)
        }
    }
    private val remote = IncluderSource(2, "Плагин B", icon = icon, loading = false)
    private val external = IncluderChoice(remote.id, remote.name, "series", "Видео", "AniDUB", "b", 2160,
        Video("https://b.example/7.mp4", "AniDUB 2160p", 2160))
    private val low = external.copy(height = 480, video = Video("https://b.example/7-low.mp4", "AniDUB 480p", 480))
    private val another = IncluderSource(3, "Плагин C", loading = false)
    private val other = IncluderChoice(3, another.name, "series", "Видео", "AniLibria", "anilibria", 1080,
        Video("https://c.example/7.mp4", "AniLibria 1080p", 1080))
    private val ready = IncluderState(sources = listOf(remote), options = listOf(low, external), searched = true)
    private var scan by mutableStateOf(ready)
    private var panel by mutableStateOf<PlayerPanel?>(null)
    private val applied = mutableListOf<IncluderPair?>()
    private val searches = mutableListOf<Boolean>()
    private val link = "Выбрать из другого источника"

    private var canAdjust by mutableStateOf(true)
    private var trackGeneration by mutableStateOf(11)
    private var offset by mutableStateOf(0L)
    private var manual by mutableStateOf(false)
    private val offsets = mutableListOf<Triple<Int, Long, Int>>()
    private val autoResets = mutableListOf<Pair<Int, Int>>()

    private val actions = object : PlayerActions {
        override val canAdjustAudioSync get() = canAdjust
        override val audioSyncTrackGeneration get() = trackGeneration
        override val appliedAudioOffsetMs get() = offset
        override val manualAudioSync get() = manual
        override fun applyManualAudioOffset(token: Int, offsetMs: Long, trackGeneration: Int) {
            offsets += Triple(token, offsetMs, trackGeneration)
            offset = offsetMs
            manual = true
        }
        override fun resetManualAudioOffset(token: Int, trackGeneration: Int) {
            autoResets += token to trackGeneration
            offset = 0L
            manual = false
        }
        override fun findIncluder(refresh: Boolean) { searches += refresh }
        override fun applyIncluder(pair: IncluderPair?) { applied += pair }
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

    /** Exercise real controls and the production router without contacting a media server. */
    private fun open(
        control: PlayerControl,
        initial: IncluderState = ready,
        playback: PlayerState = state,
        otherSource: Boolean = true,
    ) {
        scan = initial
        val top = listOf(PlayerControl.Quality, PlayerControl.Dub)
        val settings = AppSettings(playerLayout = PlayerLayout(mapOf(PlayerZone.Top to top), iconOnly = top.toSet()))
        val snapshot = PlaybackSnapshot().apply { duration = 1_440_000; position = 800 }
        val player = FakePlayer(snapshot.duration, snapshot.position)
        compose.setContent {
            HikariTheme(settings) {
                val current = playback.copy(includer = scan)
                val env = ControlEnv(current, current.hosters.videoChoices(), snapshot, false, settings, "", false, actions,
                    onPlayPause = {}, onSeekBy = {}, onResize = {}, onPanel = { panel = it },
                    onLock = {}, onMute = {}, onRotate = {}, onToggleRemaining = {})
                val shown = panel
                if (shown == null) {
                    Controls(env, showCenter = true, onSeekTo = {}, onScrubbing = {})
                } else {
                    PanelContent(shown, env, current, snapshot, player, settings, actions,
                        onClose = { panel = null }, onOpen = { panel = it })
                }
            }
        }
        compose.onNodeWithContentDescription(control.title).performClick()
        compose.onNodeWithText("Инклудер").assertDoesNotExist()
        if (otherSource) tap(link)
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    private fun row(text: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
    }

    private fun tap(text: String) {
        row(text)
        compose.onNodeWithText(text).performClick()
        compose.waitForIdle()
    }

    private fun playing(audio: IncluderChoice, picture: IncluderChoice): PlayerState {
        fun stream(c: IncluderChoice) = IncluderStream(c, c.video, emptyMap(), null, null)
        val mix = IncluderMix(stream(audio), stream(picture), remember = true)
        return state.copy(playback = state.playback!!.copy(mix = mix))
    }

    @Test fun lookupRunsOnceAndPublishesTheActualIconAndMaximumWithoutATitleField() {
        open(PlayerControl.Quality, IncluderState())
        assertEquals(listOf(false), searches)
        compose.runOnIdle { scan = IncluderState(sources = listOf(remote.copy(loading = true)), searching = true) }
        row(remote.name)
        compose.onNodeWithText("Ищем серию…").assertExists()
        compose.onNodeWithText(remote.name).assertIsNotEnabled()
        compose.runOnIdle { scan = ready }
        row("до 2160p")
        compose.onNodeWithText("до 2160p").assertIsDisplayed()
        compose.onNodeWithText("до 480p").assertDoesNotExist()
        compose.onRoot().captureRoboImage("build/screenshots/08j_other_sources.png")
        assertTrue(icon.drawn)
        compose.onNodeWithContentDescription("Назад").performClick()
        tap(link)
        row(remote.name)
        assertEquals(listOf(false), searches)
        tap("Повторить поиск")
        assertEquals(listOf(false, true), searches)
    }

    @Test fun singleLocalDubCanChooseConfirmedAudioAcrossSourcesWithoutChangingVideo() {
        val subs = external.copy(dub = "Субтитры", dubKey = "subs",
            video = Video("https://b.example/7-sub.mp4", "Субтитры 2160p", 2160))
        val unnamed = external.copy(dub = "Сервер 2", dubKey = "server",
            video = Video("https://b.example/7-server.mp4", "1080p", 1080))
        open(PlayerControl.Dub, ready.copy(sources = listOf(remote, another),
            options = listOf(low, external, subs, unnamed, other)))
        row("AniDUB")
        compose.onNodeWithText("Субтитры").assertDoesNotExist()
        compose.onNodeWithText("Сервер 2").assertDoesNotExist()
        compose.onRoot().captureRoboImage("build/screenshots/08j_other_dubs.png")
        tap("AniLibria")
        assertTrue(searches.isEmpty())
        assertNull(panel)
        val pair = requireNotNull(applied.single())
        assertEquals(other, pair.audio)
        assertEquals(video, pair.picture.video)
        assertTrue(pair.picture.original)
    }

    @Test fun sourceBackThenExplicitQualityPreservesTheCurrentDubFromAnotherPlugin() {
        val playback = playing(other, state.localChoices().single())
        open(PlayerControl.Quality, ready.copy(sources = listOf(remote, another), options = listOf(low, external, other)), playback)
        tap(remote.name)
        compose.onNodeWithContentDescription("Назад").performClick()
        tap(remote.name)
        assertTrue(applied.isEmpty())
        compose.onRoot().captureRoboImage("build/screenshots/08j_other_qualities.png")
        tap("480p")
        val pair = requireNotNull(applied.single())
        assertEquals(other, pair.audio)
        assertEquals(low, pair.picture)
        assertFalse(pair.best)
        assertTrue(searches.isEmpty())
    }

    @Test fun aTorrentPictureShowsItsOwnMetadataAndKeepsTheOriginalAudio() {
        val url = "hikari-torrent:release"
        val torrent = external.copy(height = 1080,
            video = Video(url, "1080p\n[Team] Долгое путешествие, серия 7\nСиды: 0 · Пиры: 7 · 1,5 ГБ", 1080))
        // Two packages can reuse an opaque ID. Never leak another source's release into this row.
        val local = state.copy(torrentMeta = mapOf(url to app.hikari.torrent.TorrentMeta(name = "Другая раздача")))
        open(PlayerControl.Quality, ready.copy(options = listOf(torrent)), local)
        tap(remote.name)
        row("Долгое путешествие, серия 7")
        compose.onNodeWithText("Другая раздача").assertDoesNotExist()
        compose.onNodeWithText("Сиды: 0 · Пиры: 7", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("1,5 ГБ", useUnmergedTree = true).assertIsDisplayed()
        tap("Долгое путешествие, серия 7")
        val pair = requireNotNull(applied.single())
        assertEquals(torrent, pair.picture)
        assertTrue(pair.audio.original)
        assertTrue(searches.isEmpty())
    }

    @Test fun globalBestUsesHighestStreamRegardlessOfSourceOrder() {
        val extra = Video("https://a.example/7-dub.mp4", "Студия 2 1080p", 1080)
        val multi = state.copy(hosters = listOf(HosterItem("Видео", listOf(video, extra))))
        assertTrue(multi.hosters.videoChoices().multiDub)
        open(PlayerControl.Quality, ready.copy(sources = listOf(another, remote), options = listOf(other, low, external)), multi)
        tap("Лучшее качество")
        val pair = requireNotNull(applied.single())
        assertEquals(external, pair.picture)
        assertEquals(video, pair.audio.video)
        assertTrue(pair.best)
    }

    @Test fun manualSyncIsDraftOnlyUntilApplyThenCanReturnToAuto() {
        open(PlayerControl.Dub, playback = playing(external, state.localChoices().single()), otherSource = false)
        tap("Ручная подгонка")
        tap("Раньше на 1 с")
        tap("Позже на 50 мс")
        row("После применения: на 950 мс раньше")
        assertTrue(offsets.isEmpty())
        tap("Применить сдвиг")
        assertEquals(listOf(Triple(1, 950L, 11)), offsets)
        row("Вручную · на 950 мс раньше")
        tap("Вернуть автоподгонку")
        assertEquals(listOf(1 to 11), autoResets)
        row("Авто · без сдвига")
    }

    @Test fun manualSyncDiscardsTheOldTrackDraftEvenIfTheEpisodeAndOffsetAreUnchanged() {
        open(PlayerControl.Quality, playback = playing(other, external), otherSource = false)
        tap("Ручная подгонка")
        tap("Позже на 1 с")
        compose.runOnIdle { trackGeneration++ }
        compose.onNodeWithText("Применить сдвиг").assertDoesNotExist()
        tap("Ручная подгонка")
        row("После применения: без сдвига")
        assertTrue(offsets.isEmpty())
        tap("Позже на 50 мс")
        tap("Применить сдвиг")
        assertEquals(listOf(Triple(1, -50L, 12)), offsets)
    }

    @Test fun canKeepZeroOffsetInManualModeWithoutAnAdjustment() {
        open(PlayerControl.Dub, playback = playing(external, state.localChoices().single()), otherSource = false)
        tap("Ручная подгонка")
        tap("Применить сдвиг")
        assertEquals(listOf(Triple(1, 0L, 11)), offsets)
        row("Вручную · без сдвига")
        tap("Ручная подгонка")
        row("Применить сдвиг")
        compose.onNodeWithText("Применить сдвиг").assertIsNotEnabled()
    }

    @Test fun nonSeekableManualSyncExplainsWhyItCannotApply() {
        canAdjust = false
        open(PlayerControl.Dub, playback = playing(external, state.localChoices().single()), otherSource = false)
        tap("Ручная подгонка")
        row("Подгонка доступна после загрузки на дорожках с перемоткой.")
        compose.onNodeWithText("Применить сдвиг").assertDoesNotExist()
        assertTrue(offsets.isEmpty())
    }

    @Test fun restoringAudioWithOriginalPictureResetsTheMix() {
        val playback = playing(external, state.localChoices().single())
        open(PlayerControl.Dub, playback = playback, otherSource = false)
        tap("Вернуть исходную озвучку")
        assertNull(applied.single())
        assertNull(panel)
    }

    @Test fun restoringVideoDoesNotResetAnExternalDub() {
        open(PlayerControl.Quality, playback = playing(other, external), otherSource = false)
        tap("Вернуть исходное видео")
        val pair = requireNotNull(applied.single())
        assertEquals(other, pair.audio)
        assertEquals(video, pair.picture.video)
        assertTrue(pair.picture.original)
    }

    @Test fun unknownQualityDoesNotBorrowTheOriginalVideoHeight() {
        open(PlayerControl.Quality, ready.copy(options = listOf(external.copy(height = 0, video = Video("https://b.example/auto", "Studio B")))))
        row(remote.name)
        compose.onNodeWithText("Авто").assertExists()
        compose.onNodeWithText("Качество не указано").assertExists()
        compose.onNodeWithText("до 2160p").assertDoesNotExist()
    }

    @Test fun missingEpisodeAndFailedProviderStayVisibleButCannotBePicked() {
        val failed = IncluderSource(3, "Плагин C", loading = false, error = "Источник не ответил")
        open(PlayerControl.Quality, ready.copy(sources = listOf(remote, failed), options = emptyList(), failures = 1))
        row("Серия не найдена")
        compose.onNodeWithText(remote.name).assertIsNotEnabled()
        row("Источник не ответил")
        compose.onNodeWithText(failed.name).assertIsNotEnabled()
        assertTrue(searches.isEmpty())
        assertTrue(applied.isEmpty())
    }
}
