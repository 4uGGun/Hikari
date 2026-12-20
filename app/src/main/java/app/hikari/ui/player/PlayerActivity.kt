// Media3's player API is marked @UnstableApi: this file uses it knowingly, without passing the
// requirement on to its callers. Kotlin's own @OptIn does not apply to a Java marker like this one.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import app.hikari.BuildConfig

import app.hikari.player.QualityPick
import app.hikari.data.SettingsRepository
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Rational
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.Timeline
import app.hikari.torrent.TorrServerClient
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import app.hikari.player.HikariDecoderPreference
import app.hikari.player.HikariRenderersFactory
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.common.Format
import app.hikari.util.Diag
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.FilteringMediaSource
import androidx.media3.exoplayer.source.ClippingMediaSource
import app.hikari.R
import app.hikari.player.ExternalAudio
import app.hikari.player.ExternalAudioSource
import app.hikari.player.StreamProbe
import app.hikari.player.externalAudio
import app.hikari.player.ShortsClip
import app.hikari.player.ShortsClipPicker
import app.hikari.player.ShortsEpisode
import app.hikari.player.ShortsFeed
import app.hikari.container
import app.hikari.data.ThemeMode
import app.hikari.ui.player.subtitle.HikariSubtitleParserFactory
import app.hikari.ui.theme.HikariTheme
import app.hikari.ui.webview.WebViewActivity
import hikari.syncnet.bg.ShadowStop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import app.hikari.ui.shorts.captionAudio
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class PlayerActivity : ComponentActivity() {
    private val vm: PlayerViewModel by viewModels {
        viewModelFactory { initializer { PlayerViewModel(applicationContext.container) } }
    }
    private var mainPlayer by mutableStateOf<ExoPlayer?>(null)
    private var player: ExoPlayer
        get() = checkNotNull(mainPlayer)
        set(value) { mainPlayer = value }

    /** Rebuilds this exact prepared picture/mix with no source or rendition discovery. */
    private class PictureBinding(val token: Int, val build: () -> MediaSource)
    private var pictureBinding: PictureBinding? = null
    private var retiredVideoPlayer: ExoPlayer? = null
    private var resumePlaybackWhenBound = false
    private var inPip by mutableStateOf(false)
    private var preparedToken = -1
    private var current: Playback? = null
    private var separate by mutableStateOf<IncluderAudio?>(null)
    private var nativeReference: NativeSyncReference? = null
    private var transport: Job? = null
    private var appliedOffsetMs by mutableStateOf(0L)
    private var syncGeneration = 0
    private val durationAutoSync = DurationAutoSync()
    // Source callbacks run on Media3's looper; player and selection are inspected only on Main.
    private val durationCheckQueued = java.util.concurrent.atomic.AtomicBoolean(false)
    private var mergedVod: Pair<IncluderMix, ObservedVodSources>? = null
    private var activeSyncTrack: SyncTrackKey? = null
    private var restoreSyncTrack: SyncTrackKey? = null

    /** FFmpeg playback with any explicit, current-route fallbacks. */
    private lateinit var renderers: HikariRenderersFactory

    /** The playback whose chosen torrent dub was switched to. */
    private var selectedAudioFor = -1
    private var previousAudio: Format? = null
    private var triedAsHls = false
    private var videoAspect: Rational? = null
    private var shortsMode by mutableStateOf(false)
    private var shortsClipReady by mutableStateOf(false)
    private var shortsOrder: List<ShortsEpisode> = emptyList()
    private val shortsClips = mutableMapOf<ShortsEpisode, ShortsClip>()
    private var shortsIndex = -1
    private var shortsClip: ShortsClip? = null
    private var shortsPrimedToken = -1
    private var shortsClipToken = -1
    private var shortsFailureEpisode = -1L
    private var shortsConsecutiveFailures = 0

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(EXTRA_CONTROL, 0)) {
                CONTROL_PLAY_PAUSE -> {
                    durationAutoSync.handled(current?.token)
                    cancelQuickSyncForPlayIntent()
                    if (player.isPlaying) player.pause() else player.play()
                }
                // The step can be changed in the player, so it is read on every press.
                CONTROL_REWIND -> player.seekTo((player.currentPosition - seekStepMs()).coerceAtLeast(0))
                CONTROL_FORWARD -> player.seekTo(player.currentPosition + seekStepMs())
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()

        val c = applicationContext.container
        val settings = c.settings.current
        if (savedInstanceState == null && settings.incognito) {
            android.widget.Toast.makeText(this, "Инкогнито: серия не попадёт в историю", android.widget.Toast.LENGTH_SHORT).show()
        }
        val step = settings.seekStepSec.coerceAtLeast(1) * 1000L
        // The phone's own decoders first; what they cannot play (10-bit H.264, AC3, DTS, TrueHD…) goes to FFmpeg.
        renderers = HikariRenderersFactory(this)
        player = buildMainPlayer(step, step)
        player.setPlaybackSpeed(settings.defaultSpeed)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredTextLanguages("ru", "en")
            .build()
        player.addListener(listener)

        ContextCompat.registerReceiver(this, pipReceiver, IntentFilter(ACTION_PIP_CONTROL), ContextCompat.RECEIVER_NOT_EXPORTED)

        shortsMode = intent.getBooleanExtra(EXTRA_SHORTS, false)
        requestedOrientation = if (shortsMode) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        if (shortsMode) lifecycleScope.launch { startShorts() } else openFromIntent(intent)

        lifecycleScope.launch {
            vm.state.collect { s ->
                val pb = s.playback
                if (pb != null && pb.token != preparedToken) {
                    preparedToken = pb.token
                    shortsPrimedToken = -1
                    shortsClipToken = -1
                    shortsClipReady = false
                    shortsClip = null
                    shortsFailureEpisode = -1L
                    prepare(if (shortsMode) pb.copy(startPositionMs = 0) else pb, asHls = false)
                } else if (pb == null && current != null && current?.episodeId != s.episode?.id) {
                    current = null
                    clearIncluder()
                    clearPictureBinding()
                    player.stop()
                    player.clearMediaItems()
                }
                if (pb?.mix != null && s.status == null && s.error == null && durationAutoSync.pending(pb.token))
                    queueDurationSyncCheck()
                if (shortsMode && s.playback == null && s.error != null && s.episode?.id != null && shortsFailureEpisode != s.episode.id) {
                    shortsFailureEpisode = s.episode.id
                    lifecycleScope.launch {
                        delay(1_800)
                        if (shortsMode && vm.state.value.episode?.id == s.episode.id && vm.state.value.playback == null) nextShort(failed = true)
                    }
                }
            }
        }
        lifecycleScope.launch {
            vm.messages.collect { Toast.makeText(this@PlayerActivity, it, Toast.LENGTH_SHORT).show() }
        }
        lifecycleScope.launch {
            while (true) {
                delay(5_000)
                if (player.isPlaying) saveProgress()
            }
        }

        setContent {
            val appSettings by c.settings.state.collectAsStateWithLifecycle()
            val state by vm.state.collectAsStateWithLifecycle()
            HikariTheme(appSettings.copy(themeMode = ThemeMode.DARK, amoled = true), scaleUi = false) {
                PlayerScreen(
                    state = state,
                    player = player,
                    settings = appSettings,
                    inPip = inPip,
                    actions = actions,
                    shortsMode = shortsMode,
                    shortsReady = shortsClipReady,
                    onShortsSwipe = { next -> if (next) nextShort() else previousShort() },
                )
            }
        }
    }

    private fun buildMainPlayer(
        backMs: Long, forwardMs: Long, factory: HikariRenderersFactory = renderers,
    ): ExoPlayer =
        ExoPlayer.Builder(this, factory)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15_000, 50_000, 1_000, 2_000)
                    .build(),
            )
            .setSeekBackIncrementMs(backMs)
            .setSeekForwardIncrementMs(forwardMs)
            .build()
            .also { if (BuildConfig.DEBUG) watchHevcPlayback(it) }

    private fun bindPicture(pb: Playback, positionMs: Long, source: () -> MediaSource) {
        val media = source()
        val binding = PictureBinding(pb.token, source)
        pictureBinding = binding
        if (retiredVideoPlayer != null) resumePlaybackWhenBound = false
        player.setMediaSource(media, positionMs)
    }

    private fun clearPictureBinding() {
        pictureBinding = null
    }

    private val actions = object : PlayerActions {
        override fun onVideoOutputBound(bound: Player) {
            if (bound !== mainPlayer) return
            val retired = retiredVideoPlayer ?: return
            retiredVideoPlayer = null
            retired.release()
            val resume = resumePlaybackWhenBound
            resumePlaybackWhenBound = false
            if (resume && (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || isInPictureInPictureMode))
                bound.play()
        }
        override val separateAudio get() = separate?.audio
        override val syncing get() = quickRunning
        override val syncStatus get() = quickStatus
        override fun quickSynchronize() {
            durationAutoSync.handled(current?.token)
            startPlayingSync()
        }
        override val quickSyncAvailable get() = quickModelAvailable
        override val quickSyncing get() = quickRunning
        override fun beforeUserPlayPause() {
            durationAutoSync.handled(current?.token)
            cancelQuickSyncForPlayIntent()
        }
        override fun beforeAudioTrackChange() = cancelQuickSyncForRouteIntent()
        override val appliedAudioOffsetMs get() = appliedOffsetMs
        override fun back() = finish()
        override fun next() {
            cancelQuickSyncForRouteIntent()
            saveProgress()
            if (shortsMode) nextShort() else vm.playNext()
        }
        override fun prev() {
            cancelQuickSyncForRouteIntent()
            saveProgress()
            if (shortsMode) previousShort() else vm.playPrev()
        }
        override fun playEpisode(id: Long) {
            cancelQuickSyncForRouteIntent()
            saveProgress()
            vm.playEpisode(id)
        }
        override fun selectVideo(hoster: Int, video: Int) {
            cancelQuickSyncForRouteIntent()
            vm.selectVideo(hoster, video, player.currentPosition) { player.currentPosition.coerceAtLeast(0) to player.playWhenReady }
        }
        override fun selectVariants(variants: List<Pair<Int, Int>>, pick: QualityPick, byDub: Boolean) {
            cancelQuickSyncForRouteIntent()
            vm.selectVariants(variants, pick, byDub, player.currentPosition) {
                player.currentPosition.coerceAtLeast(0) to player.playWhenReady
            }
        }
        override fun loadHoster(hoster: Int) {
            vm.loadHoster(hoster, force = true)
        }
        override fun loadAllHosters() = vm.loadAllHosters()
        override fun findIncluder(refresh: Boolean) = vm.findIncluder(refresh)
        override fun applyIncluder(pair: IncluderPair?) {
            cancelQuickSyncForRouteIntent()
            vm.applyIncluder(pair) { player.currentPosition.coerceAtLeast(0) to player.playWhenReady }
        }
        override fun retry() {
            cancelQuickSyncForRouteIntent()
            vm.retry(player.currentPosition.coerceAtLeast(current?.startPositionMs ?: 0))
        }
        override fun refreshLink() {
            cancelQuickSyncForRouteIntent()
            vm.retry(
                player.currentPosition.coerceAtLeast(current?.startPositionMs ?: 0), refreshLink = true,
            )
        }
        override fun openWebView(url: String) {
            val s = vm.state.value
            startActivity(WebViewActivity.intent(this@PlayerActivity, url, s.sourceId, s.animeTitle))
        }
        override fun chooseExternalAudio(track: eu.kanade.tachiyomi.animesource.model.Track) {
            cancelQuickSyncForRouteIntent()
            vm.chooseExternalAudio(track, player.currentPosition.coerceAtLeast(0))
        }

        override fun keepOwnAudio() {
            cancelQuickSyncForRouteIntent()
            vm.keepOwnAudio()
        }

        override fun openExternal() {
            val s = vm.state.value
            val pb = s.playback ?: return
            if (pb.mediaSourceId?.let { !applicationContext.container.net.sourceWebViewAllowed(it) } == true) {
                Toast.makeText(this@PlayerActivity, "Внешний плеер не поддерживает маршрут источника Hikari.", Toast.LENGTH_SHORT).show()
                return
            }
            if (pb.mix != null || pb.restrictedClient != null) {
                Toast.makeText(this@PlayerActivity, "Этот источник воспроизводится только в Hikari", Toast.LENGTH_SHORT).show()
                return
            }
            val title = listOf(s.animeTitle, s.episodeTitle).filter { it.isNotBlank() }.joinToString(" — ")
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse(pb.video.videoUrl), "video/*")
                .putExtra("title", title)
                // MX Player, Just Player and others: start position (ms) and request headers as key/value pairs.
                .putExtra("position", player.currentPosition.coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
                .putExtra("headers", pb.headers.flatMap { (k, v) -> listOf(k, v) }.toTypedArray())
                .putExtra("secure_uri", true)
            saveProgress()
            player.pause()
            try {
                startActivity(Intent.createChooser(intent, "Открыть в плеере"))
            } catch (e: android.content.ActivityNotFoundException) {
                Toast.makeText(this@PlayerActivity, "Не найден подходящий видеоплеер", Toast.LENGTH_SHORT).show()
            }
        }
        override fun enterPip() {
            enterPipIfPossible()
        }
        override fun markEnding() = vm.markEnding(player.currentPosition)
        override fun resetSkip() = vm.resetSkipShift()
        override val pipSupported: Boolean
            get() = Build.VERSION.SDK_INT >= 26 && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        override fun setSubtitleScale(scale: Float) = applicationContext.container.settings.setSubtitleScale(scale)
        override fun editSettings(edit: (SettingsRepository) -> Unit) = edit(applicationContext.container.settings)
        override fun rotate() {
            @Suppress("DEPRECATION")
            val rotation = if (Build.VERSION.SDK_INT >= 30) display?.rotation else windowManager.defaultDisplay.rotation
            requestedOrientation = if (rotation == android.view.Surface.ROTATION_270) {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            } else {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            }
        }
        override var brightness: Float
            get() = window.attributes.screenBrightness
            set(value) {
                window.attributes = window.attributes.apply { screenBrightness = value }
            }
    }

    // All playback ownership stays on Main. The worker receives only immutable source inputs.
    private class QuickSyncRun(
        val key: hikari.syncnet.bg.ShadowKey,
        val playback: Playback,
        val pause: QuickSyncPause,
        val startedAt: Long,
        val routeMatches: () -> Boolean,
        val selectionMatches: () -> Boolean,
    )

    @Volatile private var quickInput: Pair<hikari.syncnet.bg.ShadowKey, PlayingStreams>? = null
    private var quickRun: QuickSyncRun? = null
    private var quickPulseJob: Job? = null
    private var quickStatus by mutableStateOf("")
    private var quickRunning by mutableStateOf(false)
    private val quickModelAvailable by lazy(LazyThreadSafetyMode.NONE) {
        runCatching { assets.open(hikari.syncnet.V4Default.ASSET).use { true } }.getOrDefault(false)
    }
    private var quickReader: hikari.syncnet.bg.ShadowPlayback<PlayingFinding>? = null
    private val quickPolicy = hikari.syncnet.bg.ShadowPolicy.pausedOneShot()

    private fun quickReader(): hikari.syncnet.bg.ShadowPlayback<PlayingFinding> =
        quickReader ?: hikari.syncnet.bg.ShadowPlayback<PlayingFinding>(
            work = { key, guard ->
                val input = quickInput?.takeIf { it.first == key }?.second
                    ?: throw CancellationException("route changed")
                runPlayingSync(key, guard, input)
            },
            policy = quickPolicy,
            onResult = ::receiveQuickFinding,
        ).also { quickReader = it }

    private fun receiveQuickFinding(key: hikari.syncnet.bg.ShadowKey, finding: PlayingFinding) {
        val run = quickRun?.takeIf { it.key == key } ?: return
        val picture = player
        val audio = separate?.audio ?: picture
        if (!fastSyncForeground() || !run.selectionMatches() || !run.pause.ownsPausedRoute(picture, audio)) {
            endPlayingSync("Воспроизведение изменилось. Сдвиг не изменён.")
            return
        }
        val elapsed = SystemClock.elapsedRealtime() - run.startedAt
        val offset = (OneTapOffsetDecision.chooseSingleWide(finding) as? OneTapOffsetDecision.Outcome.Apply)?.offsetMs
        Diag.i("Player", "HikariSyncNet: button mode=fast_paused, elapsedMs=$elapsed, startBufferWaitMs=0" +
            ", reads=" + quickReader?.stats()?.lastUsage?.seeks + ", result=" + finding.wideStatus.name)
        if (offset == null) {
            endPlayingSync(finding.text, resumeQuick = true)
            return
        }

        // Retire the capture lease before setMediaSource/seek emits a discontinuity. Validate
        // immediately before applying; nothing off the main looper can edit a renderer.
        endPlayingSync()
        val applied = run.selectionMatches() && fastSyncForeground() && run.pause.ownsPausedRoute(player, audio) &&
            applyPlaybackOffset(run.playback, offset.toLong())
        if (!run.routeMatches() || !fastSyncForeground()) return
        if (applied) {
            val value = when {
                offset > 0 -> "озвучка на ${offset} мс раньше"
                offset < 0 -> "озвучка на ${-offset} мс позже"
                else -> "звук совпадает, сдвиг 0 мс"
            }
            quickStatus = "Быстрая синхронизация: $value."
            Diag.i("Player", "HikariSyncNet: applied mode=fast_paused, ms=$offset, elapsedMs=$elapsed")
        } else {
            quickStatus = "Не удалось применить найденный сдвиг. Звук не изменён."
        }
        // Only the unchanged picture resumes. The donor follows its clock after a rebind.
        run.pause.restorePicture(player)
    }

    private fun fastSyncForeground(): Boolean =
        !inPip && !isInPictureInPictureMode && !isFinishing && !isDestroyed &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun cancelQuickSyncForPlayIntent() =
        endPlayingSync("Синхронизация отменена действием плеера. Сдвиг не изменён.")

    private fun cancelQuickSyncForRouteIntent(resumeOld: Boolean = true) {
        durationAutoSync.handled(current?.token)
        endPlayingSync("Изменилась серия, источник или дорожка. Сдвиг не изменён.", resumeQuick = resumeOld)
    }

    private fun endPlayingSync(note: String = "", resumeQuick: Boolean = false) {
        val run = quickRun ?: return
        val audio = separate?.audio ?: player
        val resume = resumeQuick && fastSyncForeground() && run.routeMatches() &&
            !player.isPlayingAd && !audio.isPlayingAd && run.pause.ownsPausedRoute(player, audio)
        quickRun = null
        quickInput = null
        quickReader?.invalidate()
        quickPulseJob?.cancel()
        quickPulseJob = null
        quickStatus = note
        quickRunning = false
        if (resume) run.pause.restorePicture(player)
    }

    private fun quickPeriod(p: Player): Any? {
        val timeline = p.currentTimeline
        if (!p.isCurrentMediaItemSeekable || p.isCurrentMediaItemLive || timeline.periodCount != 1 ||
            timeline.windowCount != 1 || p.currentPeriodIndex != 0) return null
        val window = timeline.getWindow(0, Timeline.Window())
        return timeline.getUidOfPeriod(0).takeUnless {
            window.isPlaceholder || window.isDynamic || window.positionInFirstPeriodUs != 0L
        }
    }

    private fun quickPulse() {
        val run = quickRun ?: return
        val picture = player
        val audio = separate?.audio ?: picture
        if (!fastSyncForeground()) {
            endPlayingSync("Плеер ушёл в фон. Сдвиг не изменён.")
            return
        }
        if (!run.selectionMatches()) {
            endPlayingSync("Изменилась серия, источник или дорожка. Сдвиг не изменён.", resumeQuick = true)
            return
        }
        if (!run.pause.ownsPausedRoute(picture, audio)) {
            cancelQuickSyncForPlayIntent()
            return
        }
        if (SystemClock.elapsedRealtime() - run.startedAt >= quickPolicy.timeoutMs) {
            endPlayingSync("Не хватило времени прочитать и сравнить кадры. Сдвиг не изменён.", resumeQuick = true)
            return
        }
        val activity = getSystemService(android.app.ActivityManager::class.java)
        val memory = android.app.ActivityManager.MemoryInfo()
        activity?.getMemoryInfo(memory)
        val heat = if (Build.VERSION.SDK_INT >= 29)
            getSystemService(android.os.PowerManager::class.java)?.currentThermalStatus ?: 0 else 0
        if (activity == null || memory.lowMemory || activity.isLowRamDevice || heat >= 2) {
            endPlayingSync("Для сравнения кадров не хватило ресурсов. Сдвиг не изменён.", resumeQuick = true)
            return
        }
        val reader = quickReader()
        // The user explicitly owns the pause. Never wait for the foreground player to buffer.
        reader.update(hikari.syncnet.bg.PlaybackPulse(run.key,
            isPlaying = picture.isPlaying || audio.isPlaying, ready = false, foreground = true,
            bufferMs = 0, isAd = picture.isPlayingAd || audio.isPlayingAd, explicitPause = true))
        if (quickRun !== run) return
        val stats = reader.stats()
        if (!stats.active && stats.attemptsForKey > 0) {
            Diag.i("Player", "HikariSyncNet: stop mode=fast_paused, reason=" + stats.lastStop?.name +
                ", reads=" + stats.lastUsage?.seeks)
            val note = when (stats.lastStop) {
                ShadowStop.PLAYBACK_RESUMED -> "Воспроизведение продолжилось."
                ShadowStop.IO_BUDGET, ShadowStop.DECODE_BUDGET, ShadowStop.LUMA_BUDGET,
                ShadowStop.SEEK_BUDGET, ShadowStop.DEADLINE -> "Не хватило времени или доступных кадров."
                else -> "Не удалось прочитать и сравнить кадры."
            }
            endPlayingSync("$note Сдвиг не изменён.", resumeQuick = true)
        }
    }

    /** Read no network data here: lengths are observations of the streams already used for playback. */
    private fun actualVodLengths(pb: Playback): VodLengths? {
        val link = separate
        return if (link != null) VodLengths.from(player.currentTimeline.finiteVodDurationMs(),
            link.audio.currentTimeline.finiteVodDurationMs())
        else mergedVod?.takeIf { it.first === pb.mix }?.second?.lengths()
    }

    private fun queueDurationSyncCheck() {
        if (!durationCheckQueued.compareAndSet(false, true)) return
        lifecycleScope.launch(Dispatchers.Main) {
            durationCheckQueued.set(false)
            val pb = current ?: return@launch
            if (quickRun != null || shortsMode || !fastSyncForeground() || !durationAutoSync.pending(pb.token) ||
                retiredVideoPlayer != null || restoreSyncTrack != null || !readyForQuickSync(pb) ||
                player.isPlayingAd || separate?.audio?.isPlayingAd == true) return@launch
            if (durationAutoSync.eligible(pb.token, actualVodLengths(pb))) startPlayingSync(automatic = true)
        }
    }

    private fun startPlayingSync(automatic: Boolean = false) {
        if (quickRun != null) return
        val startedAt = SystemClock.elapsedRealtime()
        fun unavailable(why: String) { if (!automatic) quickStatus = "$why Сдвиг не изменён." }
        if (!quickModelAvailable) return unavailable("Модель синхронизации не включена в эту сборку.")
        val pb = current ?: return unavailable("Видео ещё не готово.")
        val mix = pb.mix?.takeIf { it.audio !== it.picture }
            ?: return unavailable("Выберите озвучку из другого источника.")
        if (!pb.copy(selectAudioUrl = null).canMeasureFrames(null))
            return unavailable("У выбранной дорожки нет видео с общей шкалой времени.")
        val picture = player
        val link = separate
        val audio = link?.audio ?: picture
        if (shortsMode || !fastSyncForeground() || picture.isPlayingAd || audio.isPlayingAd ||
            !readyForQuickSync(pb))
            return unavailable("Дождитесь загрузки видео и озвучки.")
        val track = syncTrackNow() ?: return unavailable("Дорожка озвучки пока недоступна.")
        if (automatic && (activeSyncTrack != track || restoreSyncTrack != null)) return
        val format = track.probeFormat((audio as? ExoPlayer)?.audioFormat)
            ?: return unavailable("Не удалось однозначно определить дорожку озвучки.")
        // The actual selected native track, not a stale sidecar preference, must share
        // the donor's video timeline. No visual proof is possible for a separate audio file.
        if (!pb.copy(selectAudioUrl = null).canMeasureFrames(format.externalAudio?.url))
            return unavailable("У выбранной дорожки нет видео с общей шкалой времени.")
        val picturePeriod = quickPeriod(picture)
            ?: return unavailable("Для видео недоступна точная перемотка по кадрам.")
        val audioPeriod = quickPeriod(audio)
            ?: return unavailable("Для озвучки недоступна точная перемотка по кадрам.")
        val lengths = actualVodLengths(pb)
        val plan = WidePlayingPlan.buildFast(picture.currentPosition, lengths?.pictureMs ?: picture.duration,
            lengths?.donorMs ?: audio.duration)
            ?: return unavailable("Нет доступного участка для поиска в диапазоне ±60 секунд.")

        val generation = syncGeneration
        val baselineOffset = appliedOffsetMs
        val selection = audio.trackSelectionParameters
        val key = hikari.syncnet.bg.ShadowKey(java.util.UUID.randomUUID().toString(), generation.toLong())
        fun routeMatches(): Boolean {
            val state = vm.state.value
            val latest = state.playback ?: return false
            val pair = latest.mix ?: return false
            return player === picture && current?.token == pb.token && latest.token == pb.token &&
                state.status == null && state.error == null && latest.episodeId == pb.episodeId &&
                latest.selectAudioUrl == pb.selectAudioUrl && sameOpeningProbeRoute(mix.picture, pair.picture) &&
                sameOpeningProbeRoute(mix.audio, pair.audio)
        }
        fun selectionMatches(): Boolean = routeMatches() && separate === link && syncGeneration == generation &&
            (!automatic || actualVodLengths(pb) == lengths) && appliedOffsetMs == baselineOffset && audio.trackSelectionParameters == selection &&
            quickPeriod(picture) == picturePeriod && quickPeriod(audio) == audioPeriod &&
            !picture.isPlayingAd && !audio.isPlayingAd && syncTrackNow()?.let {
                it == track && sameProbeTrack(format, it.probeFormat((audio as? ExoPlayer)?.audioFormat))
            } == true

        val torrent = if (listOf(mix.picture, mix.audio).any { TorrServerClient.streamTarget(it.video.videoUrl) != null })
            vm.torrentStreamClient else null
        // No running reader sees this input until both renderers have received the pause.
        if (automatic) {
            // Claim before pause/setMediaSource can dispatch more playback events. The duration
            // difference only triggers the neural search; it is never passed in as a candidate.
            if (!selectionMatches() || !durationAutoSync.claim(pb.token, lengths)) return
            Diag.i("Player", "HikariSyncNet: trigger=duration_mismatch, pictureMs=" + lengths?.pictureMs +
                ", donorMs=" + lengths?.donorMs)
        }
        val pause = QuickSyncPause(picture, audio)
        pause.pause()
        quickRun = QuickSyncRun(key, pb, pause, startedAt, ::routeMatches, ::selectionMatches)
        quickInput = key to PlayingStreams(applicationContext, mix.picture, mix.audio,
            mix.picture.mime == null && triedAsHls,
            mix.audio.mime == null && format.containerMimeType == MimeTypes.APPLICATION_M3U8,
            torrent, emptyList(), pb.episodeId.toString(), fastWidePlan = plan)
        quickStatus = "Синхронизируем озвучку…"
        quickRunning = true
        // LAZY lets an immediate synchronous failure cancel the correct owner Job.
        val job = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            while (isActive && quickRun?.key == key) {
                quickPulse()
                delay(180)
            }
        }
        quickPulseJob = job
        job.start()
    }

    private fun reopenPictureWithDecoder(
        failed: ExoPlayer, binding: PictureBinding, positionMs: Long, wasPlaying: Boolean,
        factory: HikariRenderersFactory,
    ): Boolean {
        if (retiredVideoPlayer != null) return false
        val replacement = try {
            val source = binding.build()
            buildMainPlayer(failed.seekBackIncrement, failed.seekForwardIncrement, factory).also { p ->
                try {
                    p.trackSelectionParameters = failed.trackSelectionParameters
                    p.playbackParameters = failed.playbackParameters
                    p.volume = failed.volume
                    p.setMediaSource(source, positionMs)
                } catch (e: RuntimeException) {
                    p.release()
                    throw e
                }
            }
        } catch (_: RuntimeException) {
            return false
        }
        previousAudio = failed.currentTracks.selectedAudioFormat() ?: previousAudio
        if (separate == null) {
            selectedAudioFor = -1
            restoreSyncTrack = activeSyncTrack
        }
        // A verified result tied to the old renderer's period must never be published
        // to the replacement. Its applied offset and the donor player are not reset.
        endPlayingSync("Сменился декодер воспроизведения. Сдвиг не изменён.")
        failed.removeListener(listener)
        retiredVideoPlayer = failed
        resumePlaybackWhenBound = wasPlaying
        renderers = factory
        player = replacement
        separate?.rebindVideo(replacement)
        replacement.addListener(listener)
        replacement.prepare()
        // Compose will attach the surface, then release the old player and restore play intent.
        // Keeping the retired instance alive until detachment avoids PlayerView calls after release.
        return true
    }

    private fun restoreDefaultDecoderPreferences() {
        if (renderers.videoPreference == HikariDecoderPreference.FFMPEG_FIRST &&
            renderers.audioPreference == HikariDecoderPreference.FFMPEG_FIRST) return
        val old = player
        val factory = HikariRenderersFactory(this)
        val replacement = runCatching {
            buildMainPlayer(old.seekBackIncrement, old.seekForwardIncrement, factory).also {
                it.trackSelectionParameters = old.trackSelectionParameters
                it.playbackParameters = old.playbackParameters
                it.volume = old.volume
            }
        }.getOrNull() ?: return
        old.removeListener(listener)
        if (retiredVideoPlayer == null) retiredVideoPlayer = old else old.release()
        resumePlaybackWhenBound = false
        renderers = factory
        player = replacement
        replacement.addListener(listener)
    }

    private fun platformRendererCanHandle(target: ExoPlayer, format: Format): Boolean =
        (0 until target.rendererCount).any { index ->
            val renderer = target.getRenderer(index)
            renderer !is FfmpegVideoRenderer && renderer !is FfmpegAudioRenderer &&
                ((format.sampleMimeType?.startsWith("video/") == true && renderer.trackType == C.TRACK_TYPE_VIDEO) ||
                 (format.sampleMimeType?.startsWith("audio/") == true && renderer.trackType == C.TRACK_TYPE_AUDIO)) &&
                runCatching {
                    androidx.media3.exoplayer.RendererCapabilities.getFormatSupport(renderer.capabilities.supportsFormat(format)) ==
                        C.FORMAT_HANDLED
                }.getOrDefault(false)
        }

    private fun retryFfmpegFailure(error: PlaybackException, pb: Playback): Boolean {
        if (error.errorCode !in DECODER_ERRORS) return false
        val exoError = error as? ExoPlaybackException ?: return false
        if (exoError.type != ExoPlaybackException.TYPE_RENDERER) return false
        val format = exoError.rendererFormat ?: return false
        val index = exoError.rendererIndex
        val active = player
        if (index !in 0 until active.rendererCount || !platformRendererCanHandle(active, format)) return false
        val factory = when (active.getRenderer(index)) {
            is FfmpegVideoRenderer -> HikariRenderersFactory(this, videoPreference = HikariDecoderPreference.PLATFORM_ONLY,
                audioPreference = renderers.audioPreference)
            is FfmpegAudioRenderer -> HikariRenderersFactory(this, videoPreference = renderers.videoPreference,
                audioPreference = HikariDecoderPreference.PLATFORM_ONLY)
            else -> return false
        }
        val binding = pictureBinding?.takeIf { it.token == pb.token && it.token == vm.state.value.playback?.token } ?: return false
        val resume = active.playWhenReady || quickRun?.pause?.wasPlaying(active) == true
        val retry = pb.atDecoderFailure(active.currentPosition, resume)
        val restored = reopenPictureWithDecoder(active, binding, retry.startPositionMs, retry.resumePlaying,
            factory)
        if (restored) Diag.i("Player", "FFmpeg отказал; тот же поток повторяем системным декодером")
        return restored
    }

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) cancelQuickSyncForPlayIntent()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK && oldPosition.periodUid != null &&
                oldPosition.periodUid == newPosition.periodUid && oldPosition.positionMs != newPosition.positionMs)
                durationAutoSync.handled(current?.token)
            if (reason == Player.DISCONTINUITY_REASON_SEEK || oldPosition.periodUid != newPosition.periodUid) {
                endPlayingSync("Позиция видео изменилась. Сдвиг не изменён.", resumeQuick = true)
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_TRACKS_CHANGED) || events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                events.contains(Player.EVENT_TRACK_SELECTION_PARAMETERS_CHANGED) ||
                events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) refreshSyncTrack()
            if (quickRun != null) quickPulse()
        }

        // Restore the exact donor once, then let Media3 handle later user selections.
        override fun onTracksChanged(tracks: Tracks) {
            if (separate != null) return
            val pb = current ?: return
            if (selectedAudioFor == pb.token) return
            val wanted = pb.selectAudioUrl?.takeIf { pb.mix?.audio?.choice?.original != false }
            val restoring = restoreSyncTrack
            val selection = if (restoring == null) tracks.audioOverride(previousAudio, wanted)
                else pb.mix?.audio?.let { tracks.syncOverride(restoring, it.syncTrackLayout(merged = true)) }
            selection ?: return
            selectedAudioFor = pb.token
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .setOverrideForType(selection)
                .build()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && shortsMode && shortsClipToken != current?.token) {
                player.pause()
                return
            }
            if (isPlaying) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                saveProgress()
            }
            updatePipParams()
        }

        // The video it opened is ready to play: it has let go of whatever it was reading before, so the torrent
        // played before this one can be closed on TorrServer.
        override fun onRenderedFirstFrame() {
            current?.let { vm.streamReleased(it.token) }
            queueDurationSyncCheck()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                val pb = current
                if (pb?.mix != null) {
                    if (!player.currentTracks.isTypeSupported(C.TRACK_TYPE_VIDEO)) {
                        recoverMix(pb, "Нет доступного видео.")
                        return
                    }
                    if (separate == null && !player.currentTracks.hasIncluderTracks()) {
                        recoverMix(pb, "В выбранном потоке нет доступного звука.")
                        return
                    }
                }
                if (pb != null) {
                    if (triedAsHls) vm.confirmHls(pb.token, audio = false)
                    vm.prepareSkipTimes(pb, player.duration)
                }
                if (shortsMode) {
                    prepareShortClipWhenReady()
                    return
                }
                current?.let { vm.streamReleased(it.token) }
            }
            if (playbackState == Player.STATE_ENDED) {
                val pb = current ?: return
                if (shortsMode) {
                    nextShort()
                    return
                }
                val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
                // On screen the countdown card starts the next one; in the mini window or behind other apps — at once.
                vm.onEnded(duration, pb.episodeId, countdown = !inPip && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                val w = (videoSize.width * videoSize.pixelWidthHeightRatio).toInt().coerceAtLeast(1)
                val ratio = w.toFloat() / videoSize.height
                videoAspect = when {
                    ratio > 2.39f -> Rational(239, 100)
                    ratio < 1 / 2.39f -> Rational(100, 239)
                    else -> Rational(w, videoSize.height)
                }
                updatePipParams()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val pb = current ?: return
            if (retryFfmpegFailure(error, pb)) return
            endPlayingSync("Воспроизведение прервалось. Сдвиг не изменён.")
            // It did not start, so it is not reading the previous stream either: that torrent can be closed.
            vm.streamReleased(pb.token)
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                player.seekToDefaultPosition()
                player.prepare()
                return
            }
            // A server's answer: which file it was for — the video, or a subtitle or dub file of its own — is told in
            // the journal; such a file that did not load is left out, and the video goes on without it.
            failedRequest(error)?.let { e ->
                val url = e.dataSpec.uri.toString()
                val video = pb.video
                val what = when {
                    video.subtitleTracks.any { it.url == url } -> "субтитры"
                    video.audioTracks.any { it.url == url } -> "озвучка"
                    else -> "видео"
                }
                val size = e.headerFields.entries.firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }?.value?.firstOrNull()
                    ?.substringAfterLast('/')?.takeIf { it != "*" }
                Diag.w("Player", "Ответ ${e.responseCode} ($what): ${Uri.parse(url).lastPathSegment ?: url} с байта ${e.dataSpec.position}" + (size?.let { ", размер $it" } ?: ""))
                if (what != "видео" && pb.mix == null) {
                    vm.withoutBrokenTrack(url, player.currentPosition.coerceAtLeast(pb.startPositionMs))
                    return
                }
            }
            rendererFormat(error)?.let { f ->
                Diag.w("Player", "Не декодируется: ${f.sampleMimeType} ${f.codecs.orEmpty()} ${if (f.width > 0) "${f.width}x${f.height}" else "${f.channelCount} кан."} (${error.errorCodeName})")
            }
            // A decoder of the phone took the video and failed on it (10-bit H.264): again from here, with FFmpeg.
            val videoType = rendererFormat(error)?.sampleMimeType?.takeIf { it.startsWith("video/") }
            if (error.errorCode in DECODER_ERRORS && videoType != null && videoType !in renderers.softwareVideo &&
                renderers.videoPreference != HikariDecoderPreference.PLATFORM_ONLY &&
                io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary.supportsFormat(videoType)) {
                val retry = pb.atDecoderFailure(player.currentPosition, player.playWhenReady)
                renderers.softwareVideo = renderers.softwareVideo + videoType
                Diag.i("Player", "Декодер $videoType отказал (" + error.errorCodeName + "); повторяем тот же поток через FFmpeg")
                prepare(retry, asHls = triedAsHls)
                return
            }
            val parsing = error.errorCode in PARSING_ERRORS
            if (parsing && pb.canRetryHls(triedAsHls, separate != null)) {
                prepare(pb.copy(startPositionMs = player.currentPosition.coerceAtLeast(0), resumePlaying = player.playWhenReady), asHls = true)
                return
            }
            if (error.errorCode in UNEXPLAINED_ERRORS) {
                journalUnexpected(error)
            } else {
                Diag.w("Player", "Воспроизведение прервано (${error.errorCodeName}): ${describe(error)}")
            }
            if (shortsMode) {
                nextShort(failed = true)
                return
            }
            if (pb.mix != null) recoverMix(pb, "Видео · " + describe(error))
            else vm.onPlaybackError(playbackProblem(error), player.currentPosition.coerceAtLeast(pb.startPositionMs))
        }
    }

    /**
     * An error whose code says nothing — ERROR_CODE_FAILED_RUNTIME_CHECK is every IllegalStateException and
     * IllegalArgumentException the playback thread threw, whatever they were about.
     *
     * The player catches such an exception itself, so no crash report is written for it and the journal would
     * otherwise keep the code alone: the one thing that says where it came from — the exception and where it was
     * thrown — would be lost, and a report of it is impossible to act on.
     */
    private fun journalUnexpected(error: PlaybackException) {
        val root = generateSequence(error.cause ?: error) { it.cause }.last()
        val where = root.stackTrace.take(8).joinToString("") { "\n    at ${it.className}.${it.methodName}:${it.lineNumber}" }
        Diag.e("Player", "Воспроизведение прервано (${error.errorCodeName})$where", error)
    }

    private fun clearIncluder(keepSync: Boolean = false) {
        endPlayingSync("Изменилась серия, источник или дорожка. Сдвиг не изменён.")
        syncGeneration++
        nativeReference = null
        mergedVod = null
        if (!keepSync) {
            activeSyncTrack = null
            appliedOffsetMs = 0L
            quickStatus = ""
        }
        restoreSyncTrack = if (keepSync) activeSyncTrack else null
        transport?.cancel()
        separate?.release()
        separate = null
    }

    private fun syncTrackNow(): SyncTrackKey? {
        val mix = current?.mix?.takeIf { it.audio !== it.picture } ?: return null
        val link = separate
        return (link?.audio ?: player).currentTracks.selectedSyncTrack(mix.audio.syncTrackLayout(merged = link == null))
    }

    private fun readyForQuickSync(pb: Playback): Boolean {
        val mix = pb.mix ?: return false
        val sound = separate?.audio ?: player
        val state = vm.state.value
        return mix.audio !== mix.picture && state.playback?.token == pb.token &&
            state.status == null && state.error == null &&
            player.playbackState == Player.STATE_READY && sound.playbackState == Player.STATE_READY &&
            player.isCurrentMediaItemSeekable && sound.isCurrentMediaItemSeekable &&
            !player.isCurrentMediaItemLive && !sound.isCurrentMediaItemLive
    }

    private fun refreshSyncTrack() {
        val pb = current
        val mix = pb?.mix
        val sound = separate?.audio ?: player
        val ready = pb != null && mix != null && mix.audio !== mix.picture &&
            vm.state.value.playback?.token == pb.token && player.playbackState == Player.STATE_READY &&
            sound.playbackState == Player.STATE_READY
        val track = if (ready) syncTrackNow() else null
        if (!ready || pb == null || mix == null || track == null) return
        // An explicitly restored track may become selected one event *after* Media3 reports READY.
        // Do not mistake the momentary default track for a user change during that handoff.
        val restoring = restoreSyncTrack
        if (restoring != null && track != restoring) {
            val requested = sound.currentTracks.syncOverride(restoring, mix.audio.syncTrackLayout(merged = separate == null))
            if (requested != null && sound.trackSelectionParameters.overrides.values.any { it == requested }) return
        }
        restoreSyncTrack = null
        val previous = activeSyncTrack
        if (previous != track) {
            // The first track needs no shift. Later changes cannot inherit another track's correction.
            activeSyncTrack = track
            endPlayingSync("Озвучка изменилась. Сдвиг не перенесён на новую дорожку.", resumeQuick = true)
            syncGeneration++
            if (previous != null && appliedOffsetMs != 0L) {
                applyPlaybackOffset(pb, 0)
                quickStatus = ""
            }
        }
        if (durationAutoSync.pending(pb.token)) queueDurationSyncCheck()
    }

    private fun recoverMix(pb: Playback, reason: String) {
        val mix = pb.mix ?: return
        if (separate == null && mix.audio !== mix.picture) {
            Diag.w("Player", "Синхронизация · $reason Пробуем раздельное воспроизведение")
            startSeparate(pb, appliedOffsetMs, player.currentPosition, player.playWhenReady)
        } else {
            val failed = if (separate != null) FailedMixSide.Picture else null
            vm.includerFailed(pb.token, player.currentPosition, player.playWhenReady, reason, failed)
        }
    }

    private fun startSeparate(pb: Playback, offset: Long, position: Long, play: Boolean): Boolean {
        val mix = pb.mix ?: return false
        if (current?.token != pb.token || separate != null) return false
        val trackToRestore = activeSyncTrack ?: syncTrackNow()
        previousAudio = player.currentTracks.selectedAudioFormat() ?: previousAudio
        val sound = ExoPlayer.Builder(this, HikariRenderersFactory(this)).build()
        val link = IncluderAudio(player, sound, offset)
        separate = link
        mergedVod = null
        val a = mix.audio
        val v = mix.picture
        val layout = a.syncTrackLayout(merged = false)
        restoreSyncTrack = trackToRestore
        var retried = false
        var chosen = false
        fun openAudio() {
            chosen = false
            val source = mediaSource(a.video, a.headers, a.client, a.mime, retried, includeText = false, sourceId = a.choice.sourceId)
            sound.setMediaSource(FilteringMediaSource(source, C.TRACK_TYPE_AUDIO), (player.currentPosition + link.offsetMs).coerceAtLeast(0))
            sound.prepare()
        }
        sound.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (separate === link && (events.contains(Player.EVENT_TRACKS_CHANGED) ||
                    events.contains(Player.EVENT_TIMELINE_CHANGED) || events.contains(Player.EVENT_TRACK_SELECTION_PARAMETERS_CHANGED) ||
                    events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED))) refreshSyncTrack()
                if (quickRun != null) quickPulse()
            }
            override fun onTracksChanged(tracks: Tracks) {
                if (chosen || separate !== link) return
                val selection = if (trackToRestore == null) tracks.audioOverride(previousAudio, pb.selectAudioUrl?.takeIf { a.choice.original })
                    else tracks.syncOverride(trackToRestore, layout)
                selection ?: return
                chosen = true
                sound.trackSelectionParameters = sound.trackSelectionParameters.buildUpon().setOverrideForType(selection).build()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (separate !== link || playbackState != Player.STATE_READY) return
                if (!sound.currentTracks.isTypeSupported(C.TRACK_TYPE_AUDIO)) {
                    vm.includerFailed(pb.token, player.currentPosition, player.playWhenReady, "В потоке «${a.choice.label}» нет доступного звука.", FailedMixSide.Audio)
                } else if (retried) {
                    vm.confirmHls(pb.token, audio = true)
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                if (separate !== link) return
                endPlayingSync("Воспроизведение озвучки прервалось. Сдвиг не изменён.")
                if (!retried && a.mime == null && error.errorCode in PARSING_ERRORS) {
                    retried = true
                    openAudio()
                    return
                }
                vm.includerFailed(pb.token, player.currentPosition, player.playWhenReady, "Озвучка «${a.choice.label}» · " + describe(error), FailedMixSide.Audio)
            }
        })
        val hls = triedAsHls && v.mime == null
        bindPicture(pb, position.coerceAtLeast(0)) {
            val video = mediaSource(v.video, v.headers, v.client, v.mime, hls, includeAudio = false, sourceId = v.choice.sourceId)
            FilteringMediaSource(video, setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_TEXT))
        }
        player.prepare()
        player.playWhenReady = play
        openAudio()
        link.attach(positioned = true)
        transport = lifecycleScope.launch {
            while (isActive && separate === link) {
                delay(if (player.currentPosition + link.offsetMs < 0) 40 else 500)
                link.follow()
            }
        }
        return true
    }

    /** Hikari's signed shift is absolute donor PTS minus picture PTS, not a delta. */
    private fun applyPlaybackOffset(pb: Playback, shift: Long): Boolean {
        val mix = pb.mix?.takeIf { it.audio !== it.picture } ?: return false
        val latest = vm.state.value.playback ?: return false
        val pair = latest.mix ?: return false
        if (shift !in -WidePlayingPlan.RADIUS_MS..WidePlayingPlan.RADIUS_MS ||
            current?.token != pb.token || latest.token != pb.token || latest.episodeId != pb.episodeId ||
            latest.selectAudioUrl != pb.selectAudioUrl || !sameOpeningProbeRoute(mix.picture, pair.picture) ||
            !sameOpeningProbeRoute(mix.audio, pair.audio)) return false
        if (appliedOffsetMs == shift) return true
        val position = player.currentPosition.coerceAtLeast(0)
        val play = player.playWhenReady
        val link = separate
        if (link != null) {
            link.offsetMs = shift
            link.follow(true)
        } else if (shift < 0) {
            if (!startSeparate(pb, shift, position, play)) return false
        } else {
            previousAudio = player.currentTracks.selectedAudioFormat() ?: previousAudio
            selectedAudioFor = -1
            restoreSyncTrack = activeSyncTrack
            val hls = triedAsHls
            bindPicture(pb, position) { mergedSource(mix, hls, shift) }
            player.prepare()
            player.playWhenReady = play
        }
        appliedOffsetMs = shift
        return true
    }

    private fun mergedSource(mix: IncluderMix, asHls: Boolean, offsetMs: Long): MediaSource {
        val picture = mix.picture
        val audio = mix.audio
        val inputs = ObservedVodSources(
            mediaSource(picture.video, picture.headers, picture.client, picture.mime, asHls && picture.mime == null,
                includeAudio = false, sourceId = picture.choice.sourceId),
            mediaSource(audio.video, audio.headers, audio.client, audio.mime, false, includeText = false, sourceId = audio.choice.sourceId),
            ::queueDurationSyncCheck,
        )
        mergedVod = mix to inputs
        return inputs.merged(offsetMs)
    }

    private fun prepare(pb: Playback, asHls: Boolean, clip: ShortsClip? = null) {
        // Another video: the phone's decoders are tried first again (not when only its audio changed).
        if ((pb.mix?.picture?.video ?: pb.video).videoUrl != (current?.mix?.picture?.video ?: current?.video)?.videoUrl) renderers.softwareVideo = emptySet()
        val old = current
        previousAudio = if (old != null && old.episodeId == pb.episodeId && (old.mix != null || pb.mix != null) &&
            (old.mix?.audio?.video ?: old.video).videoUrl == (pb.mix?.audio?.video ?: pb.video).videoUrl &&
            old.selectAudioUrl == pb.selectAudioUrl) (separate?.audio ?: player).currentTracks.selectedAudioFormat() ?: previousAudio else null
        val nextPicture = pb.mix?.takeIf { it.audio !== it.picture }?.picture
        val nextReference = nextPicture?.let { picture ->
            val snapshot = if (old?.episodeId == pb.episodeId && separate == null && player.playbackState == Player.STATE_READY) {
                old.nativeSyncReference(picture, player.currentMediaItem?.localConfiguration?.uri?.toString(),
                    player.currentTracks, player.audioFormat, triedAsHls)
            } else null
            snapshot ?: nativeReference?.takeIf { it.matches(pb.episodeId, picture) }
        }
        val retry = old != null && old.token == pb.token && old.episodeId == pb.episodeId &&
            old.mix?.picture?.video === pb.mix?.picture?.video && old.mix?.audio?.video === pb.mix?.audio?.video &&
            old.selectAudioUrl == pb.selectAudioUrl
        val retrySeparate = retry && separate != null
        clearIncluder(keepSync = retry)
        if (old?.token != pb.token) restoreDefaultDecoderPreferences()
        selectedAudioFor = -1
        current = pb
        durationAutoSync.bind(pb.token)
        nativeReference = nextReference
        triedAsHls = asHls || (nextPicture?.mime == null && nextReference?.mime == MimeTypes.APPLICATION_M3U8)
        val mix = pb.mix
        if (retrySeparate && mix != null) {
            startSeparate(pb, appliedOffsetMs, pb.startPositionMs, pb.resumePlaying)
            return
        }
        val activeClip = clip ?: shortsClip?.takeIf { shortsMode && shortsClipToken == pb.token }
        val start = if (activeClip != null) pb.startPositionMs.coerceIn(0, activeClip.durationMs)
            else pb.startPositionMs.coerceAtLeast(0)
        val mixHls = triedAsHls
        val mixOffset = appliedOffsetMs
        bindPicture(pb, start) {
            val source = if (mix == null) {
                mediaSource(pb.video, pb.headers, pb.restrictedClient, pb.mimeType, asHls, sourceId = pb.mediaSourceId)
            } else if (mix.audio === mix.picture) {
                val stream = mix.picture
                mediaSource(stream.video, stream.headers, stream.client, stream.mime, asHls && stream.mime == null, sourceId = stream.choice.sourceId)
            } else {
                mergedSource(mix, mixHls, mixOffset)
            }
            if (activeClip == null) source
            else ClippingMediaSource(source, activeClip.startMs * 1_000L, activeClip.endMs * 1_000L)
        }
        player.prepare()
        player.playWhenReady = if (shortsMode) activeClip != null else pb.resumePlaying
    }

    private fun mediaSource(
        video: eu.kanade.tachiyomi.animesource.model.Video, headers: Map<String, String>, restricted: okhttp3.OkHttpClient?,
        mime: String?, asHls: Boolean, includeAudio: Boolean = true, includeText: Boolean = true,
        probeSidecar: ExternalAudio? = null, sniffHlsAudio: Boolean = !includeText,
        sourceId: Long? = null,
    ): MediaSource {
        val client = restricted ?: if (TorrServerClient.streamTarget(video.videoUrl) != null) {
            vm.torrentStreamClient
        } else {
            applicationContext.container.videoClientFor(sourceId)
        }
        val http = OkHttpDataSource.Factory(client).setDefaultRequestProperties(headers)
        // A restricted manifest must never fall back to another scheme. The same applies
        // to routed source sidecars while a filter is active (all network goes through OkHttp).
        val routed = restricted == null && sourceId != null && applicationContext.container.net.filteredSourceRouting()
        val dataSource = if (restricted != null || routed) http else DefaultDataSource.Factory(this, http)
        val factory = DefaultMediaSourceFactory(dataSource).setSubtitleParserFactory(HikariSubtitleParserFactory)
        val subtitles = if (includeText) subtitleConfigs(video.subtitleTracks) else emptyList()
        val item = MediaItem.Builder()
            .setUri(Uri.parse(video.videoUrl))
            .setMimeType(if (asHls) MimeTypes.APPLICATION_M3U8 else mime ?: guessMime(video.videoUrl))
            .setSubtitleConfigurations(subtitles)
            .build()
        var source: MediaSource = if (sniffHlsAudio && probeSidecar == null && item.localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8) {
            includerHlsAudio(dataSource, item)
        } else factory.createMediaSource(item)
        // Mirror the playback marker without merging another source. A sidecar can itself
        // contain several tracks; reading it by URL alone does not select the same rendition.
        if (probeSidecar != null) return ExternalAudioSource(source, probeSidecar)
        if (includeAudio && video.audioTracks.isNotEmpty()) {
            // Every dub file carries its own name into the player (ExternalAudioSource), so «Аудиодорожка» tells
            // these tracks from the video's own ones and names them without reading how Media3 merged the sources.
            //
            // Only the dub chosen is merged, so choosing another one opens the video again (a second of loading).
            // Media3 cannot add a source to a video already prepared — MergingMediaSource is fixed when it is
            // built — and merging every dub up front instead was weighed and turned down: ExoPlayer prepares all
            // of its children before playback starts, so the video would wait for the header of every dub file to
            // arrive from the swarm (up to MAX_TRACKS of them) at the very moment that is already the slowest.
            // It would also mean turning clipDurations off below, or one short dub would cut the episode short.
            val audio = video.audioTracks.mapIndexed { i, track ->
                val file = factory.createMediaSource(
                    MediaItem.Builder().setUri(Uri.parse(track.url)).setMimeType(guessMime(track.url)).build(),
                )
                ExternalAudioSource(file, ExternalAudio(track.url, track.lang.ifBlank { "Внешняя дорожка ${i + 1}" }))
            }
            source = MergingMediaSource(true, true, source, *audio.toTypedArray())
        }
        return source
    }

    private suspend fun startShorts() {
        val candidates = runCatching {
            withContext(Dispatchers.IO) { ShortsFeed.candidates(applicationContext.container) }
        }.getOrDefault(emptyList())
        if (candidates.isEmpty()) {
            Toast.makeText(this, "Нет серий из доступного видеoисточника", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        shortsOrder = candidates.shuffled()
        shortsClips.clear()
        shortsIndex = -1
        shortsConsecutiveFailures = 0
        nextShort()
    }

    private fun nextShort(failed: Boolean = false) {
        if (failed) {
            shortsConsecutiveFailures++
            if (shortsOrder.isNotEmpty() && shortsConsecutiveFailures >= shortsOrder.size) {
                Toast.makeText(this, "Не удалось запустить случайные фрагменты. Попробуй другой источник.", Toast.LENGTH_LONG).show()
                finish()
                return
            }
        }
        if (shortsOrder.isEmpty()) {
            lifecycleScope.launch { startShorts() }
            return
        }
        if (shortsIndex + 1 >= shortsOrder.size) {
            val previous = shortsOrder.getOrNull(shortsIndex)
            shortsOrder = shortsOrder.shuffled().let { shuffled ->
                if (shuffled.size > 1 && shuffled.first() == previous) shuffled.drop(1) + shuffled.first() else shuffled
            }
            shortsIndex = 0
        } else {
            shortsIndex++
        }
        openShortAtIndex()
    }

    private fun previousShort() {
        if (shortsIndex <= 0) return
        shortsIndex--
        openShortAtIndex()
    }

    private fun openShortAtIndex() {
        val target = shortsOrder.getOrNull(shortsIndex) ?: return
        shortsClip = shortsClips[target]
        shortsClipToken = -1
        shortsClipReady = false
        shortsPrimedToken = -1
        shortsFailureEpisode = -1L
        clearPictureBinding()
        player.stop()
        player.clearMediaItems()
        val sameEpisode = vm.state.value.animeId == target.animeId && vm.state.value.episode?.id == target.episodeId
        val activePlayback = current
        if (sameEpisode && activePlayback != null) {
            if (shortsClip == null) {
                prepare(activePlayback.copy(startPositionMs = 0), asHls = triedAsHls)
            } else {
                shortsClipToken = activePlayback.token
                shortsClipReady = true
                prepare(activePlayback.copy(startPositionMs = 0), asHls = triedAsHls, clip = shortsClip)
            }
        } else {
            current = null
            vm.open(target.animeId, target.episodeId, shortsMode = true)
        }
    }

    private fun prepareShortClipWhenReady() {
        if (!shortsMode) return
        val pb = current ?: return
        if (shortsClipToken == pb.token) {
            shortsConsecutiveFailures = 0
            player.playWhenReady = true
            vm.streamReleased(pb.token)
            return
        }
        if (shortsPrimedToken == pb.token) return
        shortsPrimedToken = pb.token
        val duration = player.duration
        if (duration <= 0 || duration == C.TIME_UNSET || !player.isCurrentMediaItemSeekable) {
            nextShort(failed = true)
            return
        }
        lifecycleScope.launch {
            val target = shortsOrder.getOrNull(shortsIndex) ?: return@launch
            val clip = shortsClips[target] ?: run {
                val marks = withContext(Dispatchers.IO) {
                    kotlinx.coroutines.withTimeoutOrNull(2_500L) { vm.shortsTimestamps(duration) }.orEmpty()
                }
                ShortsClipPicker.pick(duration, marks)
            }
            if (shortsMode && current?.token == pb.token && clip != null) {
                shortsClips[target] = clip
                shortsClip = clip
                shortsClipToken = pb.token
                shortsClipReady = true
                prepare(pb.copy(startPositionMs = 0), asHls = triedAsHls, clip = clip)
            } else if (shortsMode && current?.token == pb.token) {
                nextShort(failed = true)
            }
        }
    }

    private fun saveProgress() {
        if (shortsMode) return
        val pb = current ?: return
        val duration = player.duration
        if (duration == C.TIME_UNSET || duration <= 0) return
        if (player.playbackState == Player.STATE_IDLE) return
        vm.saveProgress(player.currentPosition, duration, pb.episodeId)
    }

    private fun openFromIntent(intent: Intent) {
        val animeId = intent.getLongExtra(EXTRA_ANIME, -1)
        val episodeId = intent.getLongExtra(EXTRA_EPISODE, -1)
        if (animeId < 0 || episodeId < 0) {
            finish()
            return
        }
        vm.open(animeId, episodeId)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        cancelQuickSyncForRouteIntent(resumeOld = false)
        saveProgress()
        shortsMode = intent.getBooleanExtra(EXTRA_SHORTS, false)
        requestedOrientation = if (shortsMode) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        if (shortsMode) lifecycleScope.launch { startShorts() } else openFromIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onPostResume() {
        super.onPostResume()
        queueDurationSyncCheck()
    }

    override fun onPause() {
        endPlayingSync("Плеер ушёл в фон. Сдвиг не изменён.")
        super.onPause()
    }

    override fun onStop() {
        endPlayingSync("Плеер ушёл в фон. Сдвиг не изменён.")
        super.onStop()
        saveProgress()
        if (!isInPictureInPictureMode) {
            resumePlaybackWhenBound = false
            player.pause()
        }
    }

    override fun onDestroy() {
        endPlayingSync()
        quickReader?.close()
        quickReader = null
        saveProgress()
        runCatching { unregisterReceiver(pipReceiver) }
        player.removeListener(listener)
        clearIncluder()
        clearPictureBinding()
        retiredVideoPlayer?.release()
        retiredVideoPlayer = null
        player.release()
        super.onDestroy()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (shortsMode) return
        if (Build.VERSION.SDK_INT in 26..30 && applicationContext.container.settings.current.autoPip && player.isPlaying) {
            enterPipIfPossible()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        if (inPip) endPlayingSync("Плеер открыт в режиме «Картинка в картинке». Сдвиг не изменён.")
        if (!isInPictureInPictureMode && lifecycle.currentState == Lifecycle.State.CREATED) {
            // The PiP window was dismissed by the user.
            player.pause()
            finish()
        }
    }

    private fun enterPipIfPossible() {
        if (shortsMode) return
        if (!actions.pipSupported || Build.VERSION.SDK_INT < 26) return
        runCatching { enterPictureInPictureMode(buildPipParams() ?: return) }
    }

    private fun updatePipParams() {
        if (!actions.pipSupported || Build.VERSION.SDK_INT < 26) return
        runCatching { setPictureInPictureParams(buildPipParams() ?: return) }
    }

    private fun buildPipParams(): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < 26) return null
        val builder = PictureInPictureParams.Builder()
        videoAspect?.let { builder.setAspectRatio(it) }
        val playing = player.isPlaying
        builder.setActions(
            listOf(
                remoteAction(R.drawable.ic_pip_rewind, "Назад", CONTROL_REWIND),
                if (playing) remoteAction(R.drawable.ic_pip_pause, "Пауза", CONTROL_PLAY_PAUSE)
                else remoteAction(R.drawable.ic_pip_play, "Смотреть", CONTROL_PLAY_PAUSE),
                remoteAction(R.drawable.ic_pip_forward, "Вперёд", CONTROL_FORWARD),
            ),
        )
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setAutoEnterEnabled(applicationContext.container.settings.current.autoPip && playing)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun remoteAction(@DrawableRes icon: Int, title: String, control: Int): RemoteAction {
        val intent = PendingIntent.getBroadcast(
            this,
            control,
            Intent(ACTION_PIP_CONTROL).setPackage(packageName).putExtra(EXTRA_CONTROL, control),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return RemoteAction(Icon.createWithResource(this, icon), title, title, intent)
    }

    private fun seekStepMs(): Long = applicationContext.container.settings.current.seekStepSec.coerceAtLeast(1) * 1000L

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).run {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    companion object {
        private const val EXTRA_ANIME = "anime_id"
        private const val EXTRA_EPISODE = "episode_id"
        private const val EXTRA_SHORTS = "shorts_mode"
        private const val ACTION_PIP_CONTROL = "app.hikari.PIP_CONTROL"
        private const val EXTRA_CONTROL = "control"
        private const val CONTROL_PLAY_PAUSE = 1
        private const val CONTROL_REWIND = 2
        private const val CONTROL_FORWARD = 3

        private val PARSING_ERRORS = setOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        )

        fun intent(context: Context, animeId: Long, episodeId: Long): Intent =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_ANIME, animeId)
                .putExtra(EXTRA_EPISODE, episodeId)

        fun shortsIntent(context: Context): Intent = Intent(context, PlayerActivity::class.java)
            .putExtra(EXTRA_SHORTS, true)

        fun guessMime(url: String): String? = StreamProbe.guessMime(url)

        fun subtitleMime(url: String): String {
            val path = url.lowercase().substringBefore('?').substringBefore('#')
            return when {
                path.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
                path.endsWith(".ass") || path.endsWith(".ssa") -> MimeTypes.TEXT_SSA
                path.endsWith(".ttml") || path.endsWith(".dfxp") || path.endsWith(".xml") -> MimeTypes.APPLICATION_TTML
                else -> MimeTypes.TEXT_VTT
            }
        }

        /** Extensions pass human readable labels ("English", "Русский [CR]"); guess an ISO code for track selection. */
        fun guessLanguage(label: String): String? {
            val l = label.lowercase()
            return when {
                l.startsWith("ru") || "рус" in l || "russian" in l -> "ru"
                l.startsWith("en") || "english" in l || "англ" in l -> "en"
                l.startsWith("ja") || "japanese" in l || "япон" in l -> "ja"
                l.startsWith("uk") || "ukrain" in l || "укр" in l -> "uk"
                "spanish" in l || "español" in l -> "es"
                "portugu" in l -> "pt"
                "french" in l || "français" in l -> "fr"
                "german" in l || "deutsch" in l -> "de"
                "arabic" in l -> "ar"
                "indonesia" in l -> "id"
                "italian" in l -> "it"
                else -> null
            }
        }

        fun subtitleConfigs(tracks: List<eu.kanade.tachiyomi.animesource.model.Track>): List<MediaItem.SubtitleConfiguration> {
            if (tracks.isEmpty()) return emptyList()
            val languages = tracks.map { guessLanguage(it.lang) }
            val default = languages.indexOf("ru").takeIf { it >= 0 } ?: languages.indexOf("en").takeIf { it >= 0 } ?: 0
            return tracks.mapIndexed { i, track ->
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(track.url))
                    .setId("ext-sub-$i")
                    .setMimeType(subtitleMime(track.url))
                    .setLabel(track.lang.ifBlank { "Субтитры ${i + 1}" })
                    .setLanguage(languages[i])
                    .setSelectionFlags(if (i == default) C.SELECTION_FLAG_DEFAULT else 0)
                    .build()
            }
        }

        private val DECODER_ERRORS = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED

        /** Codes that name no cause: whatever went wrong is only in the exception behind them. */
        private val UNEXPLAINED_ERRORS = setOf(
            PlaybackException.ERROR_CODE_UNSPECIFIED,
            PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
        )

        /** The answer of a server with an error code, when that is what failed. */
        fun failedRequest(error: PlaybackException): HttpDataSource.InvalidResponseCodeException? =
            generateSequence(error.cause) { it.cause }.firstNotNullOfOrNull { it as? HttpDataSource.InvalidResponseCodeException }

        /** The track a decoder failed on, when the error is a decoder's. */
        fun rendererFormat(error: PlaybackException): Format? =
            (error as? ExoPlaybackException)?.takeIf { it.type == ExoPlaybackException.TYPE_RENDERER }?.rendererFormat

        /** «H.264 10-bit», «HEVC», «DTS»: the codec of a track as people know it. */
        fun codecName(format: Format): String? {
            val codecs = format.codecs.orEmpty().lowercase()
            return when (format.sampleMimeType) {
                MimeTypes.VIDEO_H264 -> when (codecs.removePrefix("avc1.").removePrefix("avc3.").take(2)) {
                    "6e" -> "H.264 10-bit"
                    "7a", "f4" -> "H.264 4:2:2/4:4:4"
                    else -> "H.264"
                }
                MimeTypes.VIDEO_H265 -> if (Regex("""^(hvc1|hev1)\.2\.""").containsMatchIn(codecs)) "HEVC 10-bit" else "HEVC"
                MimeTypes.VIDEO_AV1 -> "AV1"
                MimeTypes.VIDEO_VP9 -> "VP9"
                MimeTypes.AUDIO_AC3 -> "AC3"
                MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "E-AC3"
                MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS, MimeTypes.AUDIO_DTS_X -> "DTS"
                MimeTypes.AUDIO_TRUEHD -> "TrueHD"
                MimeTypes.AUDIO_FLAC -> "FLAC"
                MimeTypes.AUDIO_OPUS -> "Opus"
                null -> null
                else -> format.sampleMimeType?.substringAfter('/')?.uppercase()
            }
        }

        internal fun playbackProblem(error: PlaybackException): PlaybackProblem {
            failedRequest(error)?.let { return videoHttpProblem(it.responseCode) }
            return when (error.errorCode) {
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> PlaybackProblem.VideoServerTimeout
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                    networkProblem(error.cause, PlaybackProblem.VideoServerTimeout) ?: PlaybackProblem.Network
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> PlaybackProblem.VideoServerUnavailable
                PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE, in PARSING_ERRORS -> PlaybackProblem.VideoFormat
                in DECODER_ERRORS -> {
                    if (rendererFormat(error)?.sampleMimeType?.startsWith("audio/") == true) PlaybackProblem.AudioCodec
                    else PlaybackProblem.VideoCodec
                }
                in PlaybackException.ERROR_CODE_DRM_UNSPECIFIED..PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED ->
                    PlaybackProblem.ProtectedVideo
                else -> networkProblem(error.cause, PlaybackProblem.VideoServerTimeout) ?: PlaybackProblem.Unknown
            }
        }

        /** Diagnostic description for the journal; the error card does not show raw HTTP codes. */
        fun describe(error: PlaybackException): String {
            val response = failedRequest(error)?.let { "HTTP ${it.responseCode}: " }.orEmpty()
            return response + playbackProblem(error).message
        }
    }
}

/** Plan extra reads around the same timestamp as the matcher, without touching the live transport. */
internal class PlayerSyncSchedule(
    durationMs: Long,
    lowRam: Boolean,
    processors: Int,
    torrent: Boolean,
    ready: Boolean,
) {
    // One random seek at a time on TorrServer; independent HTTP scenes can overlap on capable devices.
    val parallelism = if (torrent || lowRam || processors <= 2 || !ready) 1 else 2
    private val span = if (durationMs > 0) minOf(durationMs, IncluderSync.WINDOW_MS) else IncluderSync.WINDOW_MS
    // Keep at least six seconds of overlap at ±8s. Don't trim short clips or unknown-length streams.
    val pcmMs = if (durationMs >= IncluderSync.WINDOW_MS) minOf(14_000L, span) else span
    fun audioStart(startMs: Long) = startMs + (span - pcmMs) / 2
    fun frameStart(startMs: Long) = startMs + (span - SYNC_FRAME_WINDOW_MS).coerceAtLeast(0L) / 2

    // A seek or slow network must not start more traffic while the foreground player is waiting.
    // These waits count towards the same per-probe deadline as reading the media.
    suspend fun canRead(wanted: () -> Boolean, buffering: () -> Boolean): Boolean {
        while (wanted()) {
            if (!buffering()) return true
            delay(100)
        }
        return false
    }

    companion object {
        const val BUDGET_MS = 25_000L
        // Only wait on the existing lookup: timing out this join must not cancel AniSkip for the UI.
        suspend fun <T> opening(read: suspend () -> List<T>): List<T> = withTimeoutOrNull(350L) { read() }.orEmpty()
    }
}

/** Never measure an old selection, a guessed sidecar, or a track from another episode. */
internal fun IncluderStream.syncAudioInput(external: String?): eu.kanade.tachiyomi.animesource.model.Video? {
    if (external == null) return video
    if (video.audioTracks.none { it.url == external }) return null
    return video.copy(videoUrl = external)
}

private val syncAudioFiles = setOf("mka", "m4a", "flac", "aac", "mp3", "oga", "ogg", "opus", "wav")

/** Preserve the same input and client, allowing only Media3's same-stream HLS confirmation. */
internal fun sameOpeningProbeRoute(before: IncluderStream, now: IncluderStream): Boolean =
    before === now || (before.video === now.video && before.choice == now.choice &&
        before.client === now.client && before.headers == now.headers && before.torrentHash == now.torrentHash &&
        (before.mime == now.mime || (before.mime == null && now.mime == MimeTypes.APPLICATION_M3U8)))

/** A separate audio file has its own timeline: the donor's video cannot prove its offset. */
internal fun Playback.canMeasureFrames(selectedExternal: String?): Boolean {
    val pair = mix ?: return false
    if (pair.audio === pair.picture || selectedExternal != null || selectAudioUrl != null) return false
    if (pair.audio.mime?.startsWith("audio/", ignoreCase = true) == true) return false
    val path = pair.audio.video.videoUrl.substringBefore('?').substringBefore('#')
    return path.substringAfterLast('.', "").lowercase() !in syncAudioFiles
}

/** A merged failure is ambiguous: separate the two streams first. A shared stream needs no separation. */
internal fun Playback.canRetryHls(tried: Boolean, separate: Boolean): Boolean {
    if (tried) return false
    val pair = mix ?: return mimeType == null && StreamProbe.guessMime(video.videoUrl) == null
    return (separate || pair.audio === pair.picture) && pair.picture.mime == null
}

/** Preserve a successful format fallback when one half is replaced, without re-preparing playback. */
internal fun Playback.withConfirmedHls(audio: Boolean): Playback {
    val hls = MimeTypes.APPLICATION_M3U8
    val pair = mix ?: return if (!audio && mimeType == null) copy(mimeType = hls) else this
    val stream = if (audio) pair.audio else pair.picture
    if (stream.mime != null) return this
    val confirmed = stream.copy(mime = hls)
    return copy(
        mimeType = if (stream.choice.original) hls else mimeType,
        mix = pair.copy(
            audio = if (pair.audio === stream) confirmed else pair.audio,
            picture = if (pair.picture === stream) confirmed else pair.picture,
        ),
    )
}

internal const val MANUAL_SYNC_LIMIT_MS = 120_000L
internal fun manualSyncValue(offsetMs: Long) = offsetMs.coerceIn(-MANUAL_SYNC_LIMIT_MS, MANUAL_SYNC_LIMIT_MS)
internal fun acceptsSyncEdit(expectedToken: Int, token: Int?, expectedGeneration: Int, generation: Int, ready: Boolean) =
    ready && expectedToken == token && expectedGeneration == generation
internal fun acceptsAutoSync(generation: Int, now: Int, manual: Boolean) = generation == now && !manual
internal fun shouldReprobeAfterSeek(reason: Int, sameItem: Boolean, moved: Boolean, manual: Boolean, probing: Boolean) =
    reason == Player.DISCONTINUITY_REASON_SEEK && sameItem && moved && !manual && probing

internal fun Tracks.selectedAudioFormat(): Format? {
    val group = groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected } ?: return null
    return (0 until group.length).firstOrNull { group.isTrackSelected(it) }?.let(group::getTrackFormat)
}

internal fun Tracks.audioOverride(previous: Format?, url: String?): TrackSelectionOverride? {
    if (previous == null && url == null) return null
    for (group in groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        for (i in 0 until group.length) {
            val format = group.getTrackFormat(i)
            val matches = if (previous != null) format == previous else format.externalAudio?.url == url
            if (matches && group.isTrackSupported(i)) return TrackSelectionOverride(group.mediaTrackGroup, i)
        }
    }
    return null
}

// A master playlist can omit the muxed audio codec. Inspect a segment before filtering out video.
internal fun includerHlsAudio(factory: DataSource.Factory, item: MediaItem): MediaSource {
    val extractor = DefaultHlsExtractorFactory()
    return HlsMediaSource.Factory(factory).setAllowChunklessPreparation(false)
        .setExtractorFactory(HlsExtractorFactory { uri, format, captions, timestamps, headers, input, id ->
            // The TS extractor otherwise actively ignores AAC when CODECS only declares video.
            val sniff = if (format.codecs != null && MimeTypes.getAudioMediaMimeType(format.codecs) == null)
                format.buildUpon().setCodecs(null).build() else format
            extractor.createExtractor(uri, sniff, captions, timestamps, headers, input, id)
        }).createMediaSource(item)
}

internal fun includerSource(picture: MediaSource, audio: MediaSource, offsetMs: Long = 0L): MediaSource {
    // When the same event occurs later in the dub, trim its lead-in and let Media3 use one clock.
    val sound = FilteringMediaSource(audio, C.TRACK_TYPE_AUDIO)
    val aligned = if (offsetMs > 0) ClippingMediaSource.Builder(sound)
        .setStartPositionMs(offsetMs).setEnableInitialDiscontinuity(false).build() else sound
    return MergingMediaSource(
        offsetMs > 0, false,
        FilteringMediaSource(picture, setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_TEXT)), aligned,
    )
}

internal fun Tracks.hasIncluderTracks(): Boolean =
    listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO).all { type -> groups.any { it.type == type && it.isSupported } }

interface PlayerActions {
    fun onVideoOutputBound(bound: Player) {}
    val separateAudio: Player? get() = null
    val syncing: Boolean get() = false
    val syncStatus: String get() = ""
    fun quickSynchronize() {}
    val quickSyncAvailable: Boolean get() = false
    val quickSyncing: Boolean get() = false
    fun beforeUserPlayPause() {}
    fun beforeAudioTrackChange() {}
    val appliedAudioOffsetMs: Long get() = 0L
    fun back()
    fun next()
    fun prev()
    fun playEpisode(id: Long)
    fun selectVideo(hoster: Int, video: Int)

    /**
     * Plays the first working one of [variants] (hoster and video indexes) and keeps the quality [pick];
     * [byDub] — chosen in «Озвучка» (else in «Качество»).
     */
    fun selectVariants(variants: List<Pair<Int, Int>>, pick: QualityPick, byDub: Boolean) {}
    fun loadHoster(hoster: Int)
    fun loadAllHosters()
    fun findIncluder(refresh: Boolean = false) {}
    fun applyIncluder(pair: IncluderPair?) {}
    fun retry()
    fun refreshLink() = retry()
    fun openWebView(url: String)

    /** Hands the current video to another installed player. */
    fun openExternal() {}

    /** A dub of the torrent in a file of its own chosen in «Аудиодорожка»: the video opens again with it. */
    fun chooseExternalAudio(track: eu.kanade.tachiyomi.animesource.model.Track) {}

    /** A track of the video itself chosen in «Аудиодорожка»: the next episodes start without a torrent dub. */
    fun keepOwnAudio() {}

    fun markEnding() {}

    /** Drops the hand correction of the AniSkip marks for this dub. */
    fun resetSkip() {}
    fun enterPip()
    val pipSupported: Boolean
    fun setSubtitleScale(scale: Float)

    /** Changes player settings from the player itself; they are kept for the next videos. */
    fun editSettings(edit: (SettingsRepository) -> Unit) {}

    /** Turns the picture upside down (the other landscape side) and keeps it there. */
    fun rotate() {}

    /** Window brightness in 0..1, or a negative value for the system default. */
    var brightness: Float
}
