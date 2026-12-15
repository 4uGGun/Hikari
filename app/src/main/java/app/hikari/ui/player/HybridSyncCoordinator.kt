package app.hikari.ui.player

import app.hikari.ui.player.IncluderHybridSync.Decision
import app.hikari.ui.player.IncluderHybridSync.Modality
import app.hikari.ui.player.IncluderHybridSync.Observation
import app.hikari.ui.player.IncluderHybridSync.Pcm
import app.hikari.ui.player.IncluderSync.Evidence
import app.hikari.ui.player.IncluderSync.Scene
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

internal data class HybridResult(val decision: IncluderHybridSync.Decision, val status: String)

internal fun IncluderAudioFingerprint.Match.toObservation(sceneMs: Long) =
    Observation(Modality.AUDIO, sceneMs, offsetMs, confidence, coverage, margin, resolutionMs)

internal fun VisualMatch.toObservation(sceneMs: Long) =
    Observation(Modality.VIDEO, sceneMs, offsetMs, confidence, coverage, margin, resolutionMs)

private val Scene.center get() = startMs + IncluderSync.WINDOW_MS / 2
private val Scene.opening get() = aniSkipOpening || isOpening
private data class AudioWindow(val fingerprint: Observation?, val pcm: Evidence?)

/** Keep the planner’s story-first order. A nearby sample must not replace a distant check. */
private fun windows(scenes: List<Scene>): List<Scene> {
    val ordered = scenes.filter { it.startMs in 0..Long.MAX_VALUE - IncluderSync.WINDOW_MS }.distinctBy { it.startMs }
    val distant = mutableListOf<Scene>()
    for (scene in ordered) {
        if (distant.none { abs(it.startMs - scene.startMs) < IncluderHybridSync.MIN_SCENE_GAP_MS }) distant += scene
    }
    return (distant + ordered).distinct().take(4)
}

private suspend fun <T> readWindow(timeoutMs: Long, read: suspend () -> T): T? = try {
    withTimeoutOrNull(timeoutMs) { read() }
} catch (_: TimeoutCancellationException) {
    // A decoder may have its own shorter deadline. Do not swallow cancellation of the entire measurement.
    currentCoroutineContext().ensureActive()
    null
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

private fun unavailable(reason: String) = HybridResult(IncluderHybridSync.Insufficient, reason)

private fun explain(decision: Decision, observations: List<Observation>, hasPcm: Boolean): HybridResult {
    val status = when (decision) {
        IncluderHybridSync.Conflict -> "фрагменты не совпадают, возможен другой монтаж"
        is IncluderHybridSync.Drift -> "скорость видео и озвучки различается"
        IncluderHybridSync.Insufficient -> "нет надёжного совпадения"
        is IncluderHybridSync.Offset -> {
            val signals = observations.filter(IncluderHybridSync::isStrong).map { it.modality }.toMutableSet()
            if (hasPcm) signals += Modality.AUDIO
            when {
                signals.size > 1 -> "Звук и кадры"
                Modality.VIDEO in signals -> "По кадрам"
                else -> "По звуку"
            }
        }
    }
    return HybridResult(decision, status)
}

/** Results live on the caller's dispatcher; workers return immutable samples, never mutate this list. */
private class Findings(targets: List<Scene>) {
    private val openings = targets.filter { it.opening }.mapTo(mutableSetOf()) { it.center }
    private val signals = mutableListOf<Observation>()
    private val pcm = mutableListOf<Pcm>()
    private val disputed = mutableSetOf<Long>()
    val checked = mutableSetOf<Long>()

    fun audio(scene: Scene, data: AudioWindow) {
        checked += scene.center
        data.fingerprint?.let { signals += it }
        when (val peak = data.pcm) {
            is Evidence.Aligned -> pcm += Pcm(scene.center, peak.offset, peak.strong)
            Evidence.Conflict -> disputed += scene.center
            null -> Unit
        }
    }

    fun video(signal: Observation) { signals += signal }

    fun hint(scene: Scene): Long =
        signals.firstOrNull { it.sceneMs == scene.center && IncluderHybridSync.isStrong(it) }?.lagMs
            ?: pcm.firstOrNull { it.sceneMs == scene.center && it.strong }?.lagMs
            ?: (decision() as? IncluderHybridSync.Offset)?.offsetMs ?: 0L

    fun decision(): Decision = IncluderHybridSync.decide(signals, pcm, openings)

    fun result(): HybridResult {
        val decision = decision()
        if (decision is IncluderHybridSync.Offset && disputed.isNotEmpty()) {
            // Different speaking voices can pull one legacy transient detector off the common
            // score. A local conflict needs independent, strong evidence including THAT window.
            val supported = signals.filter { IncluderHybridSync.isStrong(it) }.map { it.sceneMs } +
                pcm.filter { it.strong }.map { it.sceneMs }
            for (time in disputed) {
                if (time !in supported || supported.none { abs(it - time) >= IncluderHybridSync.MIN_SCENE_GAP_MS }) {
                    return explain(IncluderHybridSync.Conflict, signals, false)
                }
            }
        }
        if (checked.isEmpty() && signals.isEmpty()) return unavailable("не удалось сопоставить фрагменты")
        return explain(decision, signals, pcm.any { it.strong })
    }
}

/**
 * Probe at most two audio windows concurrently. Source callbacks inherit the player's dispatcher;
 * only CPU analysis runs on Default. A slow optional video check cannot discard a proven audio lag.
 */
internal suspend fun alignHybrid(
    scenes: List<Scene>,
    samples: suspend (startMs: Long, dub: Boolean) -> FloatArray,
    frames: (suspend (startMs: Long, dub: Boolean) -> List<VideoFrame>)? = null,
    wanted: () -> Boolean = { true },
    progress: (String) -> Unit = {},
    budgetMs: Long = 25_000L,
    parallelism: Int = 1,
): HybridResult = coroutineScope {
    suspend fun active() {
        currentCoroutineContext().ensureActive()
        if (!wanted()) throw CancellationException("Сменился поток")
    }
    active()
    val targets = windows(scenes)
    if (targets.isEmpty()) return@coroutineScope unavailable("нет фрагментов для сравнения")
    val limit = budgetMs.coerceIn(0L, 25_000L)
    val width = parallelism.coerceIn(1, 2)
    val findings = Findings(targets)
    val audioBudget = if (frames == null) limit * 95 / 100 else limit * 62 / 100
    val audioSlot = minOf(6_000L, audioBudget / if (width == 2) 2 else 3)

    suspend fun audio(scene: Scene): AudioWindow? = readWindow(audioSlot) {
        val picture = samples(scene.startMs, false)
        active()
        // Fingerprints can use a clipped source even when the transient matcher needs six seconds.
        if (picture.size < 48_000 || picture.none { abs(it) > 0.0001f }) return@readWindow null
        val donor = samples(scene.startMs, true)
        active()
        if (donor.size < 48_000) return@readWindow null
        withContext(Dispatchers.Default) {
            val pcm = async { IncluderSync.analyse(picture, donor) }
            val fingerprint = IncluderAudioFingerprint.match(picture, donor)?.toObservation(scene.center)
            AudioWindow(fingerprint, pcm.await())
        }
    }

    var next = 0
    suspend fun probeAudio() {
        while (next < targets.size) {
            active()
            // The first pair is independent. Probe a third on disagreement (drift vs cut)
            // or when there is no visual guard. Reserve a fourth for a missing/weak result.
            val count = if (next == 0) width.coerceAtMost(targets.size) else 1
            val batch = targets.subList(next, next + count)
            val replies = coroutineScope {
                batch.mapIndexed { i, scene ->
                    async {
                        active()
                        progress("Звук · " + (next + i + 1) + "/" + targets.size + " · " + scene.label + "…")
                        audio(scene)
                    }
                }.awaitAll()
            }
            active()
            batch.zip(replies).forEach { (scene, data) -> if (data != null) findings.audio(scene, data) }
            next += count
            val current = findings.decision()
            if (current is IncluderHybridSync.Drift || (current == IncluderHybridSync.Conflict && next >= 3)) break
            if (current is IncluderHybridSync.Offset && (frames != null || next >= 3)) break
        }
    }

    suspend fun probeVideo(proven: Boolean) {
        val capture = frames ?: return
        var checkedNewStory = false
        // Verify a different story scene where possible. Do not spend the full budget trying
        // every decoder again after an audio consensus, but never ignore a real visual veto.
        val visual = targets.sortedWith(compareBy<Scene> { it.opening }.thenBy { it.center in findings.checked }).take(3)
        val visualBudget = if (proven) minOf(2_500L, limit / 6) else minOf(8_500L, limit / 3)
        val slot = if (proven) visualBudget else visualBudget / 2
        withTimeoutOrNull(visualBudget) {
            for ((i, scene) in visual.withIndex()) {
                active()
                progress("Кадры · " + (i + 1) + "/" + visual.size + " · " + scene.label + "…")
                val signal = readWindow(slot) {
                    val picture = capture(scene.startMs, false)
                    active()
                    if (picture.isEmpty()) return@readWindow null
                    // A hint moves only the capture window. The actual timestamps already include this lag.
                    val hint = findings.hint(scene)
                    val donorStart = if (abs(hint) >= 2_500L) (scene.startMs + hint).coerceAtLeast(0L) else scene.startMs
                    val donor = capture(donorStart, true)
                    active()
                    if (donor.isEmpty()) return@readWindow null
                    withContext(Dispatchers.Default) {
                        IncluderVisualFingerprint.match(picture, donor)?.toObservation(scene.center)
                    }
                }
                active()
                if (signal != null) findings.video(signal)
                if (proven && !scene.opening && signal != null && IncluderHybridSync.isStrong(signal)) {
                    checkedNewStory = scene.center !in findings.checked
                    break
                }
                if (findings.decision() is IncluderHybridSync.Offset && !proven) break
            }
        }
        // Unsupported or slow video is not a veto. If only two audio windows were read, try a
        // bounded third story guard for an edit later in the episode. Timeout keeps the pair.
        if (proven && !checkedNewStory && next == 2 && findings.decision() is IncluderHybridSync.Offset) {
            val guard = targets.drop(next).firstOrNull { !it.opening } ?: return
            active()
            progress("Проверяем звук · " + guard.label + "…")
            withTimeoutOrNull(minOf(2_000L, limit / 6)) { audio(guard) }?.let { findings.audio(guard, it) }
        }
    }

    val owner = currentCoroutineContext()[kotlinx.coroutines.Job]!!
    val monitor = launch {
        while (isActive) {
            delay(200)
            if (!wanted()) {
                owner.cancel(CancellationException("Сменился поток"))
                break
            }
        }
    }
    try {
        withTimeoutOrNull(limit) {
            withTimeoutOrNull(audioBudget) { probeAudio() }
            active()
            val preliminary = findings.decision()
            if (preliminary != IncluderHybridSync.Conflict && preliminary !is IncluderHybridSync.Drift) {
                probeVideo(preliminary is IncluderHybridSync.Offset)
                active()
            }
            findings.result()
        } ?: unavailable("истекло время подгонки")
    } finally {
        monitor.cancel()
    }
}
