package app.hikari.ui.shorts

import android.content.Context
import androidx.media3.common.Player
import app.hikari.AppContainer
import app.hikari.util.Diag
import app.hikari.player.ShortsClip
import app.hikari.ui.player.ShortsMediaSourceFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal const val CAPTION_WINDOW = 8_000L
private const val CONTEXT_MS = 800L

internal fun captionAudioRange(offset: Long, duration: Long) = ShortsClip(
    (offset - CONTEXT_MS).coerceAtLeast(0L), minOf(duration, offset + CAPTION_WINDOW + CONTEXT_MS),
)

// Include the neighbouring syllables as context, but give each word to exactly one window.
internal fun captionWindow(words: List<CaptionWord>, offset: Long): List<CaptionWord> = words.mapNotNull { word ->
    val end = offset + CAPTION_WINDOW
    if ((word.start + word.end) / 2 !in offset until end) null
    else word.copy(start = maxOf(word.start, offset), end = minOf(word.end, end))
}

internal data class CaptionKey(val model: CaptionModel, val mediaId: String, val offset: Long)
private data class CaptionTask(val key: CaptionKey, val prepared: ShortsPreparedClip, val owner: Int) {
    val range = captionAudioRange(key.offset, prepared.clip.durationMs)
}

/** One model and one decoder. Keep a lead on the current clip, then cover the next five openings. */
internal class ShortsCaptions(
    private val context: Context,
    private val container: AppContainer,
    private val session: StateFlow<ShortsSessionState>,
) {
    val lines = MutableStateFlow<Map<CaptionKey, List<List<CaptionWord>>>>(emptyMap())
    val status = MutableStateFlow<String?>(null)
    val error = MutableStateFlow<String?>(null)
    private val retryAfter = mutableMapOf<CaptionKey, Long>()

    private fun next(model: CaptionModel, pending: Set<CaptionKey>): CaptionTask? {
        val state = session.value
        val players = state.players ?: return null
        val index = players.activeIndex
        if (index < 0 || index in state.failed || players.active.playbackState == Player.STATE_IDLE) return null
        val position = players.active.currentPosition.coerceAtLeast(0)
        val now = android.os.SystemClock.elapsedRealtime()
        retryAfter.entries.removeAll { it.value <= now }
        fun task(i: Int, offset: Long): CaptionTask? {
            val prepared = state.prepared[i] ?: return null
            if (i in state.failed || offset >= prepared.clip.durationMs) return null
            val key = CaptionKey(model, prepared.mediaItem.mediaId, offset)
            if (key in pending || key in lines.value || now < (retryAfter[key] ?: 0)) return null
            return CaptionTask(key, prepared, index)
        }
        val start = position / CAPTION_WINDOW * CAPTION_WINDOW
        val current = state.prepared[index]?.let { CaptionKey(model, it.mediaItem.mediaId, start) }
        if (current !in retryAfter) error.value = null
        status.value = when (lines.value[current]?.isEmpty()) {
            true -> "В этой части ролика речь не распознана"
            false -> "Субтитры готовы"
            null -> if (current in pending) "Распознаём речь…" else "Получаем звук…"
        }
        task(index, start)?.let { return it }
        task(index, start + CAPTION_WINDOW)?.let { return it }
        val ahead = state.ahead(index)
        ahead.firstOrNull()?.let { task(it, 0L)?.let { opening -> return opening } }
        task(index, start + 2 * CAPTION_WINDOW)?.let { return it }
        for (i in ahead.drop(1)) task(i, 0L)?.let { return it }
        return null
    }

    private fun wanted(task: CaptionTask): Boolean {
        val state = session.value
        val players = state.players ?: return false
        val index = task.prepared.index
        if (index in state.failed || state.prepared[index]?.mediaItem?.mediaId != task.key.mediaId) return false
        val position = players.active.currentPosition.coerceAtLeast(0L)
        val offset = position / CAPTION_WINDOW * CAPTION_WINDOW
        if (players.activeIndex == index) {
            // Let a late window finish across the boundary. Drop distant work after a seek.
            return task.key.offset in (offset - CAPTION_WINDOW)..(offset + 2 * CAPTION_WINDOW)
        }
        if (players.activeIndex != task.owner) return false
        val active = state.prepared[players.activeIndex] ?: return false
        // A stalled future source must not hold up the current clip.
        val current = CaptionKey(task.key.model, active.mediaItem.mediaId, offset)
        return current in lines.value && (offset + CAPTION_WINDOW >= active.clip.durationMs ||
            current.copy(offset = offset + CAPTION_WINDOW) in lines.value || position - offset < CAPTION_WINDOW / 2)
    }

    private fun failed(task: CaptionTask, failure: Exception) {
        Diag.w("Shorts", "Субтитры " + task.key.model.title + " · " + failure.javaClass.simpleName +
            ((failure as? androidx.media3.common.PlaybackException)?.let { " · " + it.errorCodeName } ?: ""))
        retryAfter[task.key] = android.os.SystemClock.elapsedRealtime() + 5_000
        if (task.prepared.index == session.value.players?.activeIndex) {
            error.value = "Не удалось распознать звук. Повторяем попытку…"
        }
    }

    private suspend fun recognize(handle: Long, task: CaptionTask, samples: FloatArray) = coroutineScope {
        WhisperNative.resetCancellation(handle)
        val worker = async(Dispatchers.Default) {
            if (samples.none { kotlin.math.abs(it) > 0.008f }) return@async emptyList()
            val bytes = WhisperNative.recognize(handle, samples) ?: return@async null
            val words = captionWords(bytes, task.range.startMs, task.range.durationMs)
            captionLines(captionWindow(words, task.key.offset))
        }
        try {
            while (!worker.isCompleted && wanted(task)) delay(80)
            if (!worker.isCompleted) return@coroutineScope null
            val result = worker.await()
            if (wanted(task)) checkNotNull(result) else null
        } finally {
            if (!worker.isCompleted) WhisperNative.cancel(handle)
        }
    }

    // Keep just one extra PCM window in memory. All player and queue access stays on Main.
    private suspend fun process(model: CaptionModel, handle: Long) = coroutineScope {
        val pending = mutableSetOf<CaptionKey>()
        val queue = kotlinx.coroutines.channels.Channel<Pair<CaptionTask, FloatArray>>(capacity = 0)
        launch {
            while (isActive) {
                val task = next(model, pending)
                if (task == null || !wanted(task)) {
                    delay(120)
                    continue
                }
                val prepared = task.prepared
                val range = task.range
                val start = prepared.clip.startMs + range.startMs
                val clip = ShortsClip(start, start + range.durationMs)
                try {
                    val source = checkNotNull(ShortsMediaSourceFactory.create(context, container, prepared.playback,
                        asHls = session.value.players?.active?.currentMediaItem?.mediaId?.contains("-hls-") == true &&
                            session.value.players?.activeIndex == prepared.index, clip = clip))
                    val samples = captionAudio(context, source, start, clip.durationMs) { wanted(task) }
                    if (!wanted(task)) continue
                    check(samples.isNotEmpty())
                    pending.add(task.key)
                    queue.send(task to samples)
                } catch (failure: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (wanted(task)) failed(task, failure)
                }
            }
        }
        for ((task, samples) in queue) {
            try {
                if (!wanted(task)) continue
                val result = recognize(handle, task, samples) ?: continue
                val cached = lines.value.toMutableMap()
                if (cached.size >= 48) cached.remove(cached.keys.first())
                cached[task.key] = result
                lines.value = cached
                retryAfter.remove(task.key)
                if (task.prepared.index == session.value.players?.activeIndex) error.value = null
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (wanted(task)) failed(task, failure)
            } finally {
                pending.remove(task.key)
            }
        }
    }

    suspend fun run(model: CaptionModel) = engineLock.withLock {
        error.value = null
        status.value = "Загружаем модель " + model.title + "…"
        retryAfter.clear()
        var handle = 0L
        try {
            withContext(Dispatchers.Default) { handle = WhisperNative.open(container.shortsModels.file(model).path) }
            if (handle == 0L) {
                error.value = "Не удалось открыть модель распознавания"
                return@withLock
            }
            process(model, handle)
        } catch (_: LinkageError) {
            error.value = "Распознавание недоступно на этом устройстве"
        } finally {
            if (handle != 0L) withContext(NonCancellable + Dispatchers.Default) { WhisperNative.close(handle) }
        }
    }

    // A model switch or rotation must finish freeing the old native context before allocating another.
    private companion object { val engineLock = Mutex() }
}
