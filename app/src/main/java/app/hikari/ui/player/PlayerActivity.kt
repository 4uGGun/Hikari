// Media3's player API is marked @UnstableApi: this file uses it knowingly, without passing the
// requirement on to its callers. Kotlin's own @OptIn does not apply to a Java marker like this one.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.hikari.ui.player

import app.hikari.player.QualityPick
import app.hikari.data.SettingsRepository
import android.app.ActivityManager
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
import app.hikari.player.HikariRenderersFactory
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
import app.hikari.ui.theme.HikariTheme
import app.hikari.ui.webview.WebViewActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import app.hikari.ui.shorts.captionAudio
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class PlayerActivity : ComponentActivity() {
    private val vm: PlayerViewModel by viewModels {
        viewModelFactory { initializer { PlayerViewModel(applicationContext.container) } }
    }
    private lateinit var player: ExoPlayer
    private var inPip by mutableStateOf(false)
    private var preparedToken = -1
    private var current: Playback? = null
    private var separate by mutableStateOf<IncluderAudio?>(null)
    private var nativeReference: NativeSyncReference? = null
    private var alignment: Job? = null
    private var recheckAfterSeek: Job? = null
    private var transport: Job? = null
    private var appliedOffsetMs by mutableStateOf(0L)
    private var manualSync by mutableStateOf(false)
    private var syncEditable by mutableStateOf(false)
    private var syncGeneration by mutableStateOf(0)
    private var activeSyncTrack: SyncTrackKey? = null
    private var restoreSyncTrack: SyncTrackKey? = null
    private var aligning by mutableStateOf(false)
    private var alignmentStatus by mutableStateOf("")

    /** The decoders: the phone's, and FFmpeg for what they cannot play. */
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
                CONTROL_PLAY_PAUSE -> if (player.isPlaying) player.pause() else player.play()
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
        player = ExoPlayer.Builder(this, renderers)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setLoadControl(
                // Start as soon as a second of video is buffered instead of the default 2.5 s.
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15_000, 50_000, 1_000, 2_000)
                    .build(),
            )
            .setSeekBackIncrementMs(step)
            .setSeekForwardIncrementMs(step)
            .build()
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
                    player.stop()
                    player.clearMediaItems()
                }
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

    private val actions = object : PlayerActions {
        override val separateAudio get() = separate?.audio
        override val syncing get() = aligning
        override val syncStatus get() = alignmentStatus
        override fun realign() { current?.let { alignAudio(it) } }
        override val appliedAudioOffsetMs get() = appliedOffsetMs
        override val manualAudioSync get() = manualSync
        override val canAdjustAudioSync get() = syncEditable
        override val audioSyncTrackGeneration get() = syncGeneration
        override fun applyManualAudioOffset(token: Int, offsetMs: Long, trackGeneration: Int) =
            changeManualSync(token, trackGeneration, offsetMs)
        override fun resetManualAudioOffset(token: Int, trackGeneration: Int) =
            changeManualSync(token, trackGeneration, null)
        override fun back() = finish()
        override fun next() {
            saveProgress()
            if (shortsMode) nextShort() else vm.playNext()
        }
        override fun prev() {
            saveProgress()
            if (shortsMode) previousShort() else vm.playPrev()
        }
        override fun playEpisode(id: Long) {
            saveProgress()
            vm.playEpisode(id)
        }
        override fun selectVideo(hoster: Int, video: Int) =
            vm.selectVideo(hoster, video, player.currentPosition) { player.currentPosition.coerceAtLeast(0) to player.playWhenReady }
        override fun selectVariants(variants: List<Pair<Int, Int>>, pick: QualityPick, byDub: Boolean) =
            vm.selectVariants(variants, pick, byDub, player.currentPosition) {
                player.currentPosition.coerceAtLeast(0) to player.playWhenReady
            }
        override fun loadHoster(hoster: Int) {
            vm.loadHoster(hoster, force = true)
        }
        override fun loadAllHosters() = vm.loadAllHosters()
        override fun findIncluder(refresh: Boolean) = vm.findIncluder(refresh)
        override fun applyIncluder(pair: IncluderPair?) {
            vm.applyIncluder(pair) { player.currentPosition.coerceAtLeast(0) to player.playWhenReady }
        }
        override fun retry() = vm.retry(player.currentPosition.coerceAtLeast(current?.startPositionMs ?: 0))
        override fun refreshLink() = vm.retry(
            player.currentPosition.coerceAtLeast(current?.startPositionMs ?: 0), refreshLink = true,
        )
        override fun openWebView(url: String) {
            val s = vm.state.value
            startActivity(WebViewActivity.intent(this@PlayerActivity, url, s.sourceId, s.animeTitle))
        }
        override fun chooseExternalAudio(track: eu.kanade.tachiyomi.animesource.model.Track) =
            vm.chooseExternalAudio(track, player.currentPosition.coerceAtLeast(0))

        override fun keepOwnAudio() = vm.keepOwnAudio()

        override fun openExternal() {
            val s = vm.state.value
            val pb = s.playback ?: return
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

    private val listener = object : Player.Listener {
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            // Only a seek on the picture invalidates a probe of the scene the viewer left. Internal
            // source/track transitions or seeks issued to the separate audio player never enter here.
            if (!shouldReprobeAfterSeek(reason, oldPosition.mediaItemIndex == newPosition.mediaItemIndex,
                oldPosition.positionMs != newPosition.positionMs, manualSync,
                alignment?.isActive == true || recheckAfterSeek?.isActive == true)) return
            val pb = current ?: return
            stopAlignment()
            val generation = syncGeneration
            alignmentStatus = "Перемотка. Проверяем новую сцену…"
            val job = lifecycleScope.launch(start = CoroutineStart.LAZY) {
                delay(500) // Coalesce a scrub gesture; never start multiple wide searches during dragging.
                if (recheckAfterSeek !== coroutineContext[Job] || current?.token != pb.token ||
                    !acceptsAutoSync(generation, syncGeneration, manualSync)) return@launch
                recheckAfterSeek = null
                refreshSyncControls() // A buffering decoder instead restarts once on READY.
            }
            recheckAfterSeek = job
            job.start()
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_TRACKS_CHANGED) || events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                events.contains(Player.EVENT_TRACK_SELECTION_PARAMETERS_CHANGED) ||
                events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) refreshSyncControls()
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
            if (error.errorCode in DECODER_ERRORS && videoType != null && videoType !in renderers.softwareVideo) {
                renderers.softwareVideo = renderers.softwareVideo + videoType
                Diag.i("Player", "Видео $videoType играет FFmpeg: декодер телефона не справился")
                prepare(pb.copy(startPositionMs = player.currentPosition.coerceAtLeast(pb.startPositionMs)), asHls = triedAsHls)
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

    private fun stopAlignment() {
        syncGeneration++
        recheckAfterSeek?.cancel()
        recheckAfterSeek = null
        alignment?.cancel()
        alignment = null
        aligning = false
    }

    private fun clearIncluder(keepSync: Boolean = false) {
        stopAlignment()
        nativeReference = null
        syncEditable = false
        if (!keepSync) {
            activeSyncTrack = null
            manualSync = false
            appliedOffsetMs = 0L
            alignmentStatus = ""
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

    private fun readyToEdit(pb: Playback): Boolean {
        val mix = pb.mix ?: return false
        val sound = separate?.audio ?: player
        return mix.audio !== mix.picture && vm.state.value.playback?.token == pb.token &&
            player.playbackState == Player.STATE_READY && sound.playbackState == Player.STATE_READY &&
            player.isCurrentMediaItemSeekable && sound.isCurrentMediaItemSeekable &&
            !player.isCurrentMediaItemLive && !sound.isCurrentMediaItemLive
    }

    private fun refreshSyncControls() {
        val pb = current
        val mix = pb?.mix
        val sound = separate?.audio ?: player
        val ready = pb != null && mix != null && mix.audio !== mix.picture &&
            vm.state.value.playback?.token == pb.token && player.playbackState == Player.STATE_READY &&
            sound.playbackState == Player.STATE_READY
        val track = if (ready) syncTrackNow() else null
        syncEditable = pb != null && track != null && readyToEdit(pb)
        if (!ready || pb == null || mix == null || track == null) return
        // An explicitly restored track may become selected one event *after* Media3 reports READY.
        // Do not mistake the momentary default track for a user change during that handoff.
        val restoring = restoreSyncTrack
        if (restoring != null && track != restoring) {
            val requested = sound.currentTracks.syncOverride(restoring, mix.audio.syncTrackLayout(merged = separate == null))
            if (requested != null && sound.trackSelectionParameters.overrides.values.any { it == requested }) {
                syncEditable = false
                return
            }
        }
        restoreSyncTrack = null
        val previous = activeSyncTrack
        if (previous != track) {
            activeSyncTrack = track
            stopAlignment()
            manualSync = false
            alignmentStatus = ""
            if (previous != null && appliedOffsetMs != 0L) {
                // A new embedded track can have a different timeline even if its language and label match.
                applyPlaybackOffset(pb, 0)
                if (player.playbackState != Player.STATE_READY) return
            }
        }
        if (!manualSync && alignment == null) alignAudio(pb)
    }

    // Only the explicit Apply/Auto actions reach playback; editing the panel's draft never flushes the buffer.
    private fun changeManualSync(token: Int, generation: Int, value: Long?) {
        val pb = current ?: return
        if (!acceptsSyncEdit(token, pb.token, generation, syncGeneration, readyToEdit(pb)) ||
            activeSyncTrack == null || syncTrackNow() != activeSyncTrack) return
        stopAlignment()
        manualSync = value != null
        if (value != null) {
            val shift = manualSyncValue(value)
            alignmentStatus = when {
                shift > 0L -> "Вручную: звук раньше на ${shift} мс"
                shift < 0L -> "Вручную: звук позже на ${-shift} мс"
                else -> "Вручную: без сдвига"
            }
            applyPlaybackOffset(pb, shift)
        } else {
            // No old correction survives an inconclusive re-measurement after a reset.
            alignmentStatus = ""
            applyPlaybackOffset(pb, 0L)
            if (readyToEdit(pb)) alignAudio(pb)
        }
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

    private fun startSeparate(pb: Playback, offset: Long, position: Long, play: Boolean) {
        val mix = pb.mix ?: return
        if (current?.token != pb.token || separate != null) return
        val trackToRestore = activeSyncTrack ?: syncTrackNow()
        previousAudio = player.currentTracks.selectedAudioFormat() ?: previousAudio
        val sound = ExoPlayer.Builder(this, HikariRenderersFactory(this)).build()
        val link = IncluderAudio(player, sound, offset)
        separate = link
        val a = mix.audio
        val v = mix.picture
        val layout = a.syncTrackLayout(merged = false)
        restoreSyncTrack = trackToRestore
        var retried = false
        var chosen = false
        fun openAudio() {
            chosen = false
            val source = mediaSource(a.video, a.headers, a.client, a.mime, retried, includeText = false)
            sound.setMediaSource(FilteringMediaSource(source, C.TRACK_TYPE_AUDIO), (player.currentPosition + link.offsetMs).coerceAtLeast(0))
            sound.prepare()
        }
        sound.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (separate === link && (events.contains(Player.EVENT_TRACKS_CHANGED) ||
                    events.contains(Player.EVENT_TIMELINE_CHANGED) || events.contains(Player.EVENT_TRACK_SELECTION_PARAMETERS_CHANGED) ||
                    events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED))) refreshSyncControls()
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
                if (!retried && a.mime == null && error.errorCode in PARSING_ERRORS) {
                    retried = true
                    openAudio()
                    return
                }
                vm.includerFailed(pb.token, player.currentPosition, player.playWhenReady, "Озвучка «${a.choice.label}» · " + describe(error), FailedMixSide.Audio)
            }
        })
        val video = mediaSource(v.video, v.headers, v.client, v.mime, triedAsHls && v.mime == null, includeAudio = false)
        player.setMediaSource(FilteringMediaSource(video, setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_TEXT)), position.coerceAtLeast(0))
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
    }

    private fun alignAudio(pb: Playback) {
        val mix = pb.mix ?: return
        if (manualSync || mix.audio === mix.picture || alignment?.isActive == true || recheckAfterSeek?.isActive == true) return
        val generation = syncGeneration
        alignmentStatus = ""
        aligning = true
        // Set the owner before it runs. A cancelled measurement must not clear a newer one's indicator.
        val job = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                measureAlignment(pb, generation)
            } finally {
                if (alignment === coroutineContext[Job]) aligning = false
            }
        }
        alignment = job
        job.start()
    }

    private suspend fun measureAlignment(request: Playback, generation: Int) {
        val started = SystemClock.elapsedRealtime()
        val length = player.duration
        val opening = PlayerSyncSchedule.opening { vm.syncOpening(request, length) }
        val pb = vm.state.value.playback?.takeIf { it.token == request.token && it.episodeId == request.episodeId } ?: return
        val mix = pb.mix ?: return
        val link = separate
        val sound = link?.audio ?: player
        val layout = mix.audio.syncTrackLayout(merged = link == null)
        val selectedKey = sound.currentTracks.selectedSyncTrack(layout)

        fun wanted(): Boolean {
            if (!acceptsAutoSync(generation, syncGeneration, manualSync) || player.playbackState == Player.STATE_ENDED) return false
            val now = vm.state.value.playback ?: return false
            return current?.token == pb.token && now.token == pb.token && now.episodeId == pb.episodeId &&
                now.mix?.picture?.video === mix.picture.video && now.mix?.audio?.video === mix.audio.video &&
                now.selectAudioUrl == pb.selectAudioUrl && (separate?.audio ?: player) === sound
        }

        if (!wanted()) return
        val selected = selectedKey?.probeFormat((sound as? ExoPlayer)?.audioFormat)
        if (selected == null) {
            alignmentStatus = "Синхронизация не подтверждена: ${SyncProbeIssue.TRACK_CHANGED.label}. Сдвиг не изменён."
            return
        }
        val markedAudio = selected.externalAudio
        val external = markedAudio?.url
        val scenes = IncluderSync.syncScenes(player.currentPosition, length, mix.picture.video.timestamps, opening)
        val schedule = PlayerSyncSchedule(
            length, lowRam = getSystemService(ActivityManager::class.java)?.isLowRamDevice != false,
            processors = Runtime.getRuntime().availableProcessors(),
            torrent = listOf(mix.picture, mix.audio).any {
                it.torrentHash != null || it.choice.torrent || TorrServerClient.streamTarget(it.video.videoUrl) != null
            },
            ready = player.playbackState == Player.STATE_READY && sound.playbackState == Player.STATE_READY,
        )
        val limit = SyncReadLimit()
        fun buffering() = player.playWhenReady &&
            (player.playbackState == Player.STATE_BUFFERING || sound.playbackState == Player.STATE_BUFFERING)
        // The separate audio player may confirm an extensionless HLS URL after the picture is ready.
        // Re-read that exact playback's MIME; a selected track often reports TS/MP4 instead of HLS.
        fun probeStream(dub: Boolean): IncluderStream {
            val confirmed = vm.state.value.playback?.takeIf { it.token == pb.token }?.mix ?: mix
            return if (dub) confirmed.audio else confirmed.picture
        }
        fun asHls(dub: Boolean) = if (dub) selected.containerMimeType == MimeTypes.APPLICATION_M3U8 else triedAsHls

        val picture = probeStream(false)
        val native = nativeReference?.takeIf { it.matches(pb.episodeId, picture) }
        val reference = picture.planSyncReference(external ?: mix.audio.video.videoUrl, native?.preferred,
            if (triedAsHls) MimeTypes.APPLICATION_M3U8 else native?.mime)?.let(::SyncReferenceReader)

        suspend fun readSamples(start: Long, dub: Boolean, stream: IncluderStream, input: SyncReferenceInput): FloatArray {
            if (limit.exhausted) throw SyncProbeFailure(SyncProbeIssue.BUDGET)
            if (!schedule.canRead(::wanted, ::buffering)) throw SyncProbeFailure(SyncProbeIssue.TIMEOUT)
            val file = input.video
            val mime = if (input.sidecar == null) stream.mime ?: input.mime else input.mime
            val hls = mime == null && (dub || input.sidecar == null) && asHls(dub)
            val from = schedule.audioStart(start)
            suspend fun decode(client: okhttp3.OkHttpClient?): FloatArray {
                val source = mediaSource(file, stream.headers, client, mime, hls, includeAudio = false, includeText = false,
                    probeSidecar = input.sidecar, sniffHlsAudio = dub || input.sniffHlsAudio)
                val clip = ClippingMediaSource.Builder(source)
                    .setStartPositionMs(from).setEndPositionMs(from + schedule.pcmMs).build()
                return captionAudio(this@PlayerActivity, clip, from, schedule.pcmMs,
                    preferred = input.preferred, syncProbe = true, wanted = ::wanted, reportProbeIssues = true,
                    requireUniqueAudio = input.requireUniqueAudio)
            }

            val url = file.videoUrl.toHttpUrlOrNull()
            if (url == null) {
                val uri = Uri.parse(file.videoUrl)
                val local = uri.scheme == "content" || uri.scheme == "file"
                val media = mime?.startsWith("video/") == true || mime?.startsWith("audio/") == true ||
                    uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase() in syncAudioFiles
                return if (local && media && stream.client == null) decode(null) else throw SyncProbeFailure(SyncProbeIssue.SOURCE)
            }
            val client = if (stream.choice.torrent || stream.torrentHash != null) {
                val active = applicationContext.container.torrServer.status.value
                if (!active.running || !isSyncTorrent(stream, url, active.base, active.local)) throw SyncProbeFailure(SyncProbeIssue.SOURCE)
                vm.torrentStreamClient
            } else {
                if (!isSyncHttp(stream, url)) throw SyncProbeFailure(SyncProbeIssue.SOURCE)
                stream.client ?: applicationContext.container.videoClient
            }
            // The unscoped extension client must not follow a new sidecar or its HLS
            // subrequests to a different origin with the picture's request headers.
            val probeClient = if (!dub && input.sidecar != null && stream.client == null) {
                val origin = stream.video.videoUrl.toHttpUrlOrNull() ?: throw SyncProbeFailure(SyncProbeIssue.SOURCE)
                client.newBuilder().followRedirects(false).followSslRedirects(false).addInterceptor { chain ->
                    val target = chain.request().url
                    if (target.scheme != origin.scheme || target.host != origin.host || target.port != origin.port)
                        throw SyncProbeFailure(SyncProbeIssue.SOURCE)
                    chain.proceed(chain.request())
                }.build()
            } else client
            return FrameReadBudget.forAudio(file.videoUrl, limit).use { decode(it.attach(probeClient)) }
        }

        suspend fun samples(start: Long, dub: Boolean): FloatArray {
            if (!dub) return reference?.read { readSamples(start, false, probeStream(false), it) }
                ?: throw SyncProbeFailure(SyncProbeIssue.NO_TRACK)
            val stream = probeStream(true)
            val file = stream.syncAudioInput(external) ?: throw SyncProbeFailure(SyncProbeIssue.NO_TRACK)
            val mime = if (file === stream.video) stream.mime else guessMime(file.videoUrl)
            return readSamples(start, true, stream, SyncReferenceInput(file, mime, markedAudio, selected))
        }

        suspend fun frames(start: Long, dub: Boolean): List<VideoFrame> {
            if (limit.exhausted) throw SyncProbeFailure(SyncProbeIssue.BUDGET)
            if (!schedule.canRead(::wanted, ::buffering)) throw SyncProbeFailure(SyncProbeIssue.TIMEOUT)
            val stream = probeStream(dub)
            val torrent = if (TorrServerClient.streamTarget(stream.video.videoUrl) != null) vm.torrentStreamClient else null
            return captureSyncFrames(
                this@PlayerActivity, stream, applicationContext.container.videoClient,
                stream.mime == null && asHls(dub), schedule.frameStart(start), torrentClient = torrent, limit = limit, reportProbeIssues = true,
            )
        }

        val result = alignHybrid(
            scenes, ::samples, frames = if (pb.canMeasureFrames(external)) ::frames else null,
            wanted = ::wanted, progress = { if (wanted()) alignmentStatus = it },
            budgetMs = PlayerSyncSchedule.BUDGET_MS - (SystemClock.elapsedRealtime() - started),
            parallelism = schedule.parallelism,
        )
        currentCoroutineContext().ensureActive()
        if (!wanted() || player.playbackState == Player.STATE_ENDED) return
        val nowSelected = sound.currentTracks.selectedSyncTrack(layout)
        if (nowSelected != selectedKey || !sameProbeTrack(selected, nowSelected?.probeFormat((sound as? ExoPlayer)?.audioFormat))) {
            alignmentStatus = "Аудиодорожка изменилась. Подгоните озвучку заново."
            return
        }
        val match = result.decision as? IncluderHybridSync.Offset
        val elapsed = SystemClock.elapsedRealtime() - started
        if (match == null) {
            Diag.i("Player", "Синхронизация за $elapsed мс · " + result.status)
            alignmentStatus = "Синхронизация не подтверждена: " + result.status + ". Сдвиг не изменён."
            if (!inPip && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                Toast.makeText(this@PlayerActivity, alignmentStatus, Toast.LENGTH_LONG).show()
            }
            return
        }
        val shift = if (kotlin.math.abs(match.offsetMs) < 60) 0L else match.offsetMs
        val value = if (shift == 0L) "Звук совпадает" else (if (shift > 0) "+" else "") + shift + " мс"
        alignmentStatus = result.status + " · " + value
        Diag.i("Player", "Синхронизация за $elapsed мс · " + alignmentStatus)
        applyPlaybackOffset(pb, shift)
    }

    private fun applyPlaybackOffset(pb: Playback, shift: Long) {
        val mix = pb.mix ?: return
        if (appliedOffsetMs == shift) return
        val position = player.currentPosition.coerceAtLeast(0)
        val play = player.playWhenReady
        appliedOffsetMs = shift
        val link = separate
        if (link != null) {
            link.offsetMs = shift
            link.follow(true)
        } else if (shift < 0) {
            startSeparate(pb, shift, position, play)
        } else {
            previousAudio = player.currentTracks.selectedAudioFormat() ?: previousAudio
            selectedAudioFor = -1
            restoreSyncTrack = activeSyncTrack
            player.setMediaSource(mergedSource(mix, triedAsHls), position)
            player.prepare()
            player.playWhenReady = play
        }
    }

    private fun mergedSource(mix: IncluderMix, asHls: Boolean): MediaSource {
        val picture = mix.picture
        val audio = mix.audio
        return includerSource(
            mediaSource(picture.video, picture.headers, picture.client, picture.mime, asHls && picture.mime == null, includeAudio = false),
            mediaSource(audio.video, audio.headers, audio.client, audio.mime, false, includeText = false),
            appliedOffsetMs,
        )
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
        selectedAudioFor = -1
        current = pb
        nativeReference = nextReference
        triedAsHls = asHls || (nextPicture?.mime == null && nextReference?.mime == MimeTypes.APPLICATION_M3U8)
        val mix = pb.mix
        if (retrySeparate && mix != null) {
            startSeparate(pb, appliedOffsetMs, pb.startPositionMs, pb.resumePlaying)
            return
        }
        var source = if (mix == null) {
            mediaSource(pb.video, pb.headers, pb.restrictedClient, pb.mimeType, asHls)
        } else if (mix.audio === mix.picture) {
            val stream = mix.picture
            mediaSource(stream.video, stream.headers, stream.client, stream.mime, asHls && stream.mime == null)
        } else {
            mergedSource(mix, triedAsHls)
        }
        val activeClip = clip ?: shortsClip?.takeIf { shortsMode && shortsClipToken == pb.token }
        if (activeClip != null) source = ClippingMediaSource(source, activeClip.startMs * 1_000L, activeClip.endMs * 1_000L)
        player.setMediaSource(
            source,
            if (activeClip != null) pb.startPositionMs.coerceIn(0, activeClip.durationMs) else pb.startPositionMs.coerceAtLeast(0),
        )
        player.prepare()
        player.playWhenReady = if (shortsMode) activeClip != null else pb.resumePlaying
    }

    private fun mediaSource(
        video: eu.kanade.tachiyomi.animesource.model.Video, headers: Map<String, String>, restricted: okhttp3.OkHttpClient?,
        mime: String?, asHls: Boolean, includeAudio: Boolean = true, includeText: Boolean = true,
        probeSidecar: ExternalAudio? = null, sniffHlsAudio: Boolean = !includeText,
    ): MediaSource {
        val client = restricted ?: if (TorrServerClient.streamTarget(video.videoUrl) != null) {
            vm.torrentStreamClient
        } else {
            applicationContext.container.videoClient
        }
        val http = OkHttpDataSource.Factory(client).setDefaultRequestProperties(headers)
        // A Hikari manifest and its child playlists/tracks must use the same restricted HTTPS client.
        val dataSource = if (restricted != null) http else DefaultDataSource.Factory(this, http)
        val factory = DefaultMediaSourceFactory(dataSource)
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
        saveProgress()
        shortsMode = intent.getBooleanExtra(EXTRA_SHORTS, false)
        requestedOrientation = if (shortsMode) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        if (shortsMode) lifecycleScope.launch { startShorts() } else openFromIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onStop() {
        super.onStop()
        saveProgress()
        if (!isInPictureInPictureMode) player.pause()
    }

    override fun onDestroy() {
        saveProgress()
        runCatching { unregisterReceiver(pipReceiver) }
        player.removeListener(listener)
        clearIncluder()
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
    val separateAudio: Player? get() = null
    val syncing: Boolean get() = false
    val syncStatus: String get() = ""
    fun realign() {}
    val appliedAudioOffsetMs: Long get() = 0L
    val manualAudioSync: Boolean get() = false
    val canAdjustAudioSync: Boolean get() = false
    val audioSyncTrackGeneration: Int get() = 0
    fun applyManualAudioOffset(token: Int, offsetMs: Long, trackGeneration: Int) {}
    fun resetManualAudioOffset(token: Int, trackGeneration: Int) {}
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
