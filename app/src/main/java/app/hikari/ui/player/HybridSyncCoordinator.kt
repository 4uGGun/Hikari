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
import kotlin.time.TimeSource

internal data class HybridResult(val decision: IncluderHybridSync.Decision, val status: String)

private enum class ProbeStage(val label: String) {
    PICTURE_AUDIO("звук видео"),
    DONOR_AUDIO("озвучка"),
    AUDIO_MATCH("сравнение звука"),
    PICTURE_FRAMES("кадры видео"),
    DONOR_FRAMES("кадры источника озвучки"),
    FRAME_MATCH("сравнение кадров"),
    AUDIO_PHASE("поиск по звуку"),
    VIDEO_PHASE("поиск по кадрам"),
}

private const val WINDOW_TIMEOUT = "истёк лимит проверки фрагмента"
private const val PHASE_TIMEOUT = "истёк лимит времени поиска"

internal fun IncluderAudioFingerprint.Match.toObservation(sceneMs: Long) =
    Observation(Modality.AUDIO, sceneMs, offsetMs, confidence, coverage, margin, resolutionMs)

internal fun VisualMatch.toObservation(sceneMs: Long) =
    Observation(Modality.VIDEO, sceneMs, offsetMs, confidence, coverage, margin, resolutionMs)

private val Scene.center get() = startMs + IncluderSync.WINDOW_MS / 2
private val Scene.opening get() = aniSkipOpening || isOpening
private data class AudioWindow(
    val fingerprint: Observation?, val pcm: Evidence?,
    val reference: FloatArray? = null, val sharedMs: Long = 0,
) {
    // A shifted read is a search hypothesis: don't use a weak peak or conflicting detectors to seed it.
    fun strongLag(): Long? {
        if (pcm == Evidence.Conflict) return null
        val spectral = fingerprint?.takeIf(IncluderHybridSync::isStrong)?.lagMs
        val transient = (pcm as? Evidence.Aligned)?.takeIf { it.strong }?.offset
        if (spectral != null && transient != null && abs(spectral - transient) > 40L) return null
        return spectral ?: transient
    }
}

/** An array returned by samples starts at the requested media time (the decoder validates PTS).
 * Its internal lag is relative to that request; add the origin difference exactly once. */
private suspend fun compareAudio(scene: Scene, picture: FloatArray, donor: FloatArray, delta: Long): AudioWindow =
    withContext(Dispatchers.Default) {
        val transient = async { IncluderSync.analyse(picture, donor) }
        val spectral = IncluderAudioFingerprint.match(picture, donor)?.toObservation(scene.center)
        val pcm = transient.await()
        AudioWindow(spectral?.copy(lagMs = spectral.lagMs + delta),
            if (pcm is Evidence.Aligned) pcm.copy(offset = pcm.offset + delta) else pcm)
    }


/** Keep the planner’s story-first order. A nearby sample must not replace a distant check. */
private fun windows(scenes: List<Scene>): List<Scene> {
    val ordered = scenes.filter { it.startMs in 0..Long.MAX_VALUE - IncluderSync.WINDOW_MS }.distinctBy { it.startMs }
    val distant = mutableListOf<Scene>()
    for (scene in ordered) {
        if (distant.none { abs(it.startMs - scene.startMs) < IncluderHybridSync.MIN_SCENE_GAP_MS }) distant += scene
    }
    return (distant + ordered).distinct().take(4)
}

private suspend fun <T> readWindow(
    timeoutMs: Long, onTimeout: () -> Unit = {}, read: suspend () -> T,
): T? = try {
    // A null read is not itself a timeout.
    val completed = withTimeoutOrNull(timeoutMs) { Unit to read() }
    if (completed == null) onTimeout()
    completed?.second
} catch (_: TimeoutCancellationException) {
    // A decoder may have its own shorter deadline. Do not swallow cancellation of the entire measurement.
    currentCoroutineContext().ensureActive()
    onTimeout()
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
    // Each pair reads two sources sequentially before comparison. The decoder already has its
    // own per-source deadline. Allow time for both reads and reserve part of the audio phase
    // for a second independent pair (or another batch if the first two run concurrently).
    val pairedAudioSlot = minOf(9_000L, if (width == 2) audioBudget * 2 / 3 else audioBudget / 2)
    val shiftedAudioSlot = minOf(6_000L, audioBudget / if (width == 2) 2 else 3)

    val failures = linkedMapOf<ProbeStage, String>()
    fun note(stage: ProbeStage, reason: String) {
        synchronized(failures) { failures.putIfAbsent(stage, reason) }
    }

    suspend fun <T> timedProbe(
        timeoutMs: Long, first: ProbeStage, read: suspend ((ProbeStage) -> Unit) -> T,
    ): T? {
        var stage = first
        return readWindow(timeoutMs, onTimeout = { note(stage, WINDOW_TIMEOUT) }) {
            read { stage = it }
        }
    }

    fun withReasons(answer: HybridResult): HybridResult {
        if (answer.decision != IncluderHybridSync.Insufficient) return answer
        val detail = synchronized(failures) {
            failures.entries.joinToString("; ") { (stage, reason) -> "${stage.label}: $reason" }
        }
        return if (detail.isEmpty()) answer else answer.copy(status = "${answer.status}; $detail")
    }

    suspend fun readSamples(start: Long, dub: Boolean): FloatArray? {
        active()
        val stage = if (dub) ProbeStage.DONOR_AUDIO else ProbeStage.PICTURE_AUDIO
        val data = try {
            samples(start, dub)
        } catch (e: SyncProbeFailure) {
            note(stage, e.issue.label)
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            note(stage, SyncProbeIssue.DECODE.label)
            return null
        }
        active()
        if (data.size < 48_000) {
            note(stage, SyncProbeIssue.SHORT.label)
            return null
        }
        if (data.none { abs(it) > 0.0001f }) {
            note(stage, "тишина")
            return null
        }
        return data
    }

    suspend fun audio(scene: Scene): AudioWindow? =
        timedProbe(pairedAudioSlot, ProbeStage.PICTURE_AUDIO) { stage ->
            val picture = readSamples(scene.startMs, false) ?: return@timedProbe null
            stage(ProbeStage.DONOR_AUDIO)
            val donor = readSamples(scene.startMs, true) ?: return@timedProbe null
            stage(ProbeStage.AUDIO_MATCH)
            compareAudio(scene, picture, donor, 0).copy(reference = picture, sharedMs = minOf(picture.size, donor.size) / 16L)
        }

    // Keep at most two short, non-overlapping story references. Never probe extra media just
    // because a source was unreadable, or to turn two copies of the theme into a consensus.
    val stories = linkedMapOf<Scene, AudioWindow>()
    fun remember(scene: Scene, data: AudioWindow) {
        if (scene.opening || stories.size >= 2 || data.reference == null ||
            data.reference.size > IncluderSync.WINDOW_MS * 16 ||
            stories.keys.any { abs(it.center - scene.center) < IncluderHybridSync.MIN_SCENE_GAP_MS }
        ) return
        stories[scene] = data
    }

    suspend fun probeShifted() {
        if (stories.size != 2 || findings.result().decision != IncluderHybridSync.Insufficient) return
        // At most three new donor seeks, sequentially, under the same byte and total time limits.
        // Prioritize an already measured strong lag over a blind search in either direction.
        val entries = stories.entries.sortedByDescending { it.value.strongLag() != null }
        val (first, original) = entries[0]
        val (second, guard) = entries[1]
        suspend fun shifted(scene: Scene, data: AudioWindow, delta: Long): AudioWindow? {
            if (delta == 0L || delta !in -18_000L..18_000L || scene.startMs + delta < 0L) return null
            val ref = data.reference ?: return null
            return timedProbe(shiftedAudioSlot, ProbeStage.DONOR_AUDIO) { stage ->
                val donor = readSamples(scene.startMs + delta, true) ?: return@timedProbe null
                stage(ProbeStage.AUDIO_MATCH)
                compareAudio(scene, ref, donor, delta)
            }
        }
        progress("Проверяем увеличенный сдвиг по двум сценам")
        val seed = original.strongLag()
        // The landmark matcher needs 3 seconds of real overlap. Preserve continuous coverage:
        // with 5s reads its local range is only ±2s, so move 4s rather than leaving a blind gap
        // between ±2s and ±8s. Normal 14s reads use 10s steps and can cover larger offsets.
        val localRange = (original.sharedMs - 3_000L).coerceIn(0L, 8_000L)
        val step = minOf(10_000L, 2 * localRange)
        if (seed == null && step == 0L) return
        val shifts = if (seed != null) listOf(0L) else listOf(step, -step)
        for (shift in shifts) {
            active()
            val candidate = if (shift == 0L) original else shifted(first, original, shift) ?: continue
            val lag = candidate.strongLag() ?: continue
            if (lag == 0L) return // the second unshifted window has already been checked
            val confirmation = shifted(second, guard, lag) ?: return
            confirmation.strongLag() ?: return
            // A well-supported different cut is a veto, not an invitation to try more guesses.
            if (shift != 0L) findings.audio(first, candidate)
            findings.audio(second, confirmation)
            return
        }
    }

    var next = 0
    var searched = false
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
            batch.zip(replies).forEach { (scene, data) ->
                if (data != null) {
                    findings.audio(scene, data)
                    remember(scene, data)
                }
            }
            next += count
            // Use the audio phase, not time left after video. Keep the existing visual reserve
            // and let any independent visual observation veto a proposed widened audio offset.
            if (!searched && stories.size == 2 && findings.result().decision == IncluderHybridSync.Insufficient) {
                searched = true
                if (withTimeoutOrNull(audioBudget / 2) { probeShifted(); true } == null) {
                    note(ProbeStage.AUDIO_PHASE, PHASE_TIMEOUT)
                }
            }
            val current = findings.decision()
            if (current is IncluderHybridSync.Drift || (current == IncluderHybridSync.Conflict && next >= 3)) break
            if (current is IncluderHybridSync.Offset && (frames != null || next >= 3)) break
        }
    }

    suspend fun probeVideo(proven: Boolean, remainingMs: Long) {
        val readFrames = frames ?: return
        suspend fun capture(start: Long, dub: Boolean): List<VideoFrame> = try {
            readFrames(start, dub)
        } catch (e: SyncProbeFailure) {
            note(if (dub) ProbeStage.DONOR_FRAMES else ProbeStage.PICTURE_FRAMES, e.issue.label)
            emptyList()
        }
        var checkedNewStory = false
        // Verify a different story scene where possible. Do not spend the full budget trying
        // every decoder again after an audio consensus, but never ignore a real visual veto.
        val visual = targets.sortedWith(compareBy<Scene> { it.opening }.thenBy { it.center in findings.checked }).take(3)
        val visualBudget = if (proven) minOf(2_500L, limit / 6) else {
            // Reserve two paired windows when time permits. Each can need two ~2.4 s captures
            // and then a comparison. Reuse unused audio time, but keep headroom to return
            // the combined decision before the unchanged overall deadline.
            val headroom = minOf(100L, limit / 20)
            minOf(10_400L, limit * 42 / 100, (remainingMs - headroom).coerceAtLeast(0L))
        }
        val slot = if (proven) visualBudget else visualBudget / 2
        val completed = withTimeoutOrNull(visualBudget) {
            for ((i, scene) in visual.withIndex()) {
                active()
                progress("Кадры · " + (i + 1) + "/" + visual.size + " · " + scene.label + "…")
                val signal = timedProbe(slot, ProbeStage.PICTURE_FRAMES) { stage ->
                    val picture = capture(scene.startMs, false)
                    active()
                    if (picture.isEmpty()) return@timedProbe null
                    // A hint moves only the capture window. The actual timestamps already include this lag.
                    val hint = findings.hint(scene)
                    val donorStart = if (abs(hint) >= 2_500L) (scene.startMs + hint).coerceAtLeast(0L) else scene.startMs
                    stage(ProbeStage.DONOR_FRAMES)
                    val donor = capture(donorStart, true)
                    active()
                    if (donor.isEmpty()) return@timedProbe null
                    stage(ProbeStage.FRAME_MATCH)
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
            true
        }
        if (completed == null) note(ProbeStage.VIDEO_PHASE, PHASE_TIMEOUT)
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
    val started = TimeSource.Monotonic.markNow()
    try {
        withTimeoutOrNull(limit) {
            if (withTimeoutOrNull(audioBudget) { probeAudio(); true } == null) {
                note(ProbeStage.AUDIO_PHASE, PHASE_TIMEOUT)
            }
            active()
            val preliminary = findings.decision()
            if (preliminary != IncluderHybridSync.Conflict && preliminary !is IncluderHybridSync.Drift) {
                val remainingMs = limit - started.elapsedNow().inWholeMilliseconds
                probeVideo(preliminary is IncluderHybridSync.Offset, remainingMs)
                active()
            }
            withReasons(findings.result())
        } ?: withReasons(unavailable("истекло время подгонки"))
    } finally {
        monitor.cancel()
    }
}
