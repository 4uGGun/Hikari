package app.hikari.ui.player

import app.hikari.ui.player.IncluderHybridSync.Modality
import app.hikari.ui.player.IncluderHybridSync.Observation
import app.hikari.ui.player.IncluderSync.Evidence
import app.hikari.ui.player.IncluderSync.Scene
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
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

private data class PcmMatch(val scene: Scene, val match: Evidence.Aligned)
private data class AudioWindow(val fingerprint: Observation?, val pcm: Evidence?)

/** The first window may be the opening. Never let a nearby second window replace a distant check. */
private fun windows(scenes: List<Scene>): List<Scene> {
    val ordered = scenes.filter { it.startMs >= 0 }.sortedByDescending { it.aniSkipOpening }.distinctBy { it.startMs }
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

private fun explain(decision: IncluderHybridSync.Decision, observations: List<Observation>): HybridResult {
    val status = when (decision) {
        IncluderHybridSync.Conflict -> "фрагменты не совпадают, возможен другой монтаж"
        is IncluderHybridSync.Drift -> "скорость видео и озвучки различается"
        IncluderHybridSync.Insufficient -> "нет надёжного совпадения"
        is IncluderHybridSync.Offset -> {
            val signals = observations.filter(IncluderHybridSync::isStrong).map { it.modality }.toSet()
            when {
                signals.size > 1 -> "Звук и кадры"
                Modality.VIDEO in signals -> "По кадрам"
                else -> "По звуку"
            }
        }
    }
    return HybridResult(decision, status)
}

/**
 * One sequential probe at a time: the player may already be using the device's only video decoder.
 * The landmark matcher and the older transient matcher share each PCM pair. No seek on the live player.
 */
internal suspend fun alignHybrid(
    scenes: List<Scene>,
    samples: suspend (startMs: Long, dub: Boolean) -> FloatArray,
    frames: (suspend (startMs: Long, dub: Boolean) -> List<VideoFrame>)? = null,
    wanted: () -> Boolean = { true },
    progress: (String) -> Unit = {},
    budgetMs: Long = 55_000L,
): HybridResult = coroutineScope {
    suspend fun active() {
        currentCoroutineContext().ensureActive()
        if (!wanted()) throw CancellationException("Сменился поток")
    }
    active()
    val targets = windows(scenes)
    if (targets.isEmpty()) return@coroutineScope unavailable("нет фрагментов для сравнения")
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
        withTimeoutOrNull(budgetMs.coerceAtMost(55_000L)) {
            val observations = mutableListOf<Observation>()
            val legacy = mutableListOf<PcmMatch>()
            var conflict = false
            val checked = mutableListOf<Long>()

            val audioFinished = withTimeoutOrNull(if (frames == null) 50_000L else 33_000L) {
                for ((i, scene) in targets.withIndex()) {
                    active()
                    progress("Звук · " + (i + 1) + "/" + targets.size + " · " + scene.label + "…")
                    val data = readWindow(12_000) {
                        val picture = samples(scene.startMs, false)
                        active()
                        if (picture.size < 96_000 || picture.none { abs(it) > 0.0001f }) return@readWindow null
                        val donor = samples(scene.startMs, true)
                        active()
                        if (donor.size < 96_000) return@readWindow null
                        withContext(Dispatchers.Default) {
                            val center = scene.startMs + IncluderSync.WINDOW_MS / 2
                            // CPU-only on the same immutable buffers. Decoder probes themselves stay sequential.
                            val pcm = async { IncluderSync.analyse(picture, donor) }
                            val fingerprint = IncluderAudioFingerprint.match(picture, donor)?.toObservation(center)
                            AudioWindow(fingerprint, pcm.await())
                        }
                    } ?: continue
                    checked += scene.startMs
                    data.fingerprint?.let { observations += it }
                    when (val pcm = data.pcm) {
                        is Evidence.Aligned -> legacy += PcmMatch(scene, pcm)
                        Evidence.Conflict -> conflict = true
                        null -> Unit
                    }
                }
                true
            } == true
            active()
            val preliminary = IncluderHybridSync.decide(observations)
            if (preliminary == IncluderHybridSync.Conflict || preliminary is IncluderHybridSync.Drift) {
                return@withTimeoutOrNull explain(preliminary, observations)
            }
            if (frames != null) {
                // Check the main cut first: two versions may share an identical opening but have different edits.
                val visual = targets.take(3).sortedBy { it.aniSkipOpening }
                withTimeoutOrNull(18_000L) {
                    for ((i, scene) in visual.withIndex()) {
                        active()
                        progress("Кадры · " + (i + 1) + "/" + visual.size + " · " + scene.label + "…")
                        val signal = readWindow(8_500L) {
                            val picture = frames(scene.startMs, false)
                            active()
                            if (picture.isEmpty()) return@readWindow null
                            // Centre only the donor capture on a reliable large lag. The matcher still sees
                            // the original presentation times, so the hint is never added to its result.
                            val center = scene.startMs + IncluderSync.WINDOW_MS / 2
                            val hint = observations.firstOrNull {
                                it.sceneMs == center && it.modality == Modality.AUDIO && IncluderHybridSync.isStrong(it)
                            }?.lagMs ?: legacy.firstOrNull { it.scene == scene && it.match.strong }?.match?.offset
                                ?: (preliminary as? IncluderHybridSync.Offset)?.offsetMs ?: 0L
                            val donorStart = if (abs(hint) >= 2_500L) (scene.startMs + hint).coerceAtLeast(0L) else scene.startMs
                            val donor = frames(donorStart, true)
                            active()
                            if (donor.isEmpty()) return@readWindow null
                            withContext(Dispatchers.Default) {
                                IncluderVisualFingerprint.match(picture, donor)
                                    ?.toObservation(scene.startMs + IncluderSync.WINDOW_MS / 2)
                            }
                        }
                        if (signal != null) observations += signal
                    }
                }
            }
            active()
            val decision = IncluderHybridSync.decide(observations)
            if (decision is IncluderHybridSync.Drift || decision == IncluderHybridSync.Conflict) {
                return@withTimeoutOrNull explain(decision, observations)
            }
            // Never use the first OP early. Strong disagreements are evidence of different cuts, not noise.
            val offsets = legacy.map { it.match.offset }
            if (conflict || (offsets.isNotEmpty() && offsets.max() - offsets.min() > 30L)) {
                return@withTimeoutOrNull explain(IncluderHybridSync.Conflict, observations)
            }
            if (decision is IncluderHybridSync.Offset) {
                val reliablePcm = legacy.filter { it.match.strong }
                if (reliablePcm.any { pcm -> observations.any { IncluderHybridSync.vetoes(it, pcm.match.offset) } }) {
                    return@withTimeoutOrNull explain(IncluderHybridSync.Conflict, observations)
                }
                if (reliablePcm.isNotEmpty() &&
                    observations.none { it.modality == Modality.AUDIO && IncluderHybridSync.isStrong(it) }
                ) {
                    return@withTimeoutOrNull HybridResult(IncluderHybridSync.Offset(reliablePcm.first().match.offset), "Звук и кадры")
                }
                return@withTimeoutOrNull explain(decision, observations)
            }

            val preferred = legacy.firstOrNull { !it.scene.aniSkipOpening } ?: legacy.firstOrNull()
            if (preferred != null) {
                val single = targets.size == 1 && !preferred.scene.aniSkipOpening && preferred.match.strong
                val gap = IncluderHybridSync.MIN_SCENE_GAP_MS
                val center = preferred.scene.startMs + IncluderSync.WINDOW_MS / 2
                val opening = preferred.scene.aniSkipOpening && preferred.match.uniqueOpening && audioFinished &&
                    (targets.size == 1 || observations.any {
                        abs(it.sceneMs - center) >= gap && IncluderHybridSync.isStrong(it) &&
                            !IncluderHybridSync.vetoes(it, preferred.match.offset)
                    })
                val spread = legacy.maxOf { it.scene.startMs } - legacy.minOf { it.scene.startMs }
                if (spread >= gap || single || opening) {
                    val offset = preferred.match.offset
                    if (observations.any { IncluderHybridSync.vetoes(it, offset) }) {
                        return@withTimeoutOrNull explain(IncluderHybridSync.Conflict, observations)
                    }
                    return@withTimeoutOrNull HybridResult(IncluderHybridSync.Offset(offset), preferred.scene.label)
                }
            }
            unavailable(if (checked.isEmpty() && observations.isEmpty()) "не удалось сопоставить фрагменты" else "нет надёжного совпадения")
        } ?: unavailable("истекло время подгонки")
    } finally {
        monitor.cancel()
    }
}
