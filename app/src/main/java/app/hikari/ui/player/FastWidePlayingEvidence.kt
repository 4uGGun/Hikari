package app.hikari.ui.player

import app.hikari.util.Diag
import hikari.syncnet.AutoEvidence
import hikari.syncnet.LumaWitness
import hikari.syncnet.OnePassWideEvidence
import hikari.syncnet.V4Default
import hikari.syncnet.bg.ShadowGuard

/** A paused, one-shot search. The worker has no player, offset setter, retry or second scene. */
internal suspend fun runFastWidePlaying(
    key: AutoEvidence.Key,
    g: ShadowGuard,
    plan: WidePlayingPlan.SinglePlan,
    model: V4Default,
    capture: suspend (isDonor: Boolean, startMs: Long, plan: SyncFrameCapturePlan) -> List<VideoFrame>,
): PlayingFinding {
    val step = WidePlayingPlan.COARSE_STEP_MS
    val slots = (plan.picturePieces + plan.donorCoarse).sumOf { (it.lengthMs - 1L) / step + 1L }
    val reserve = Math.toIntExact(64L * 1024L + slots * 1024L)
    val opened = System.nanoTime()
    var issue: String? = null
    fun no(reason: String) = PlayingFinding("Быстрая синхронизация: " + reason + ". Сдвиг не изменён.")
    if (!g.policy.requiresExplicitPause || plan.picturePieces.size != 1 ||
        plan.donorCoarse.lengthMs != WidePlayingPlan.FAST_DONOR_CORRIDOR_MS ||
        plan.donorCoarse.startMs != plan.picture.startMs - WidePlayingPlan.RADIUS_MS ||
        plan.donorCoarse.endExclusiveMs != plan.picture.endExclusiveMs + WidePlayingPlan.RADIUS_MS)
        return no("нет допустимого коридора")

    suspend fun read(donor: Boolean, p: WidePlayingPlan.Span): List<LumaWitness.Frame>? {
        val side = if (donor) "источник озвучки" else "видео"
        val cfg = if (donor) SyncFrameCapturePlan.sequentialFastDonor(p.lengthMs)
            else SyncFrameCapturePlan.shadowSparse(p.lengthMs)
        g.yieldIfNeeded()
        g.seek()
        val t = System.nanoTime()
        val got = try {
            capture(donor, p.startMs, cfg)
        } catch (e: SyncProbeFailure) {
            g.check()
            issue = side + ": " + e.issue.label
            Diag.i("Player", "HikariSyncNet Fast: side=" + side + ", start=" + p.startMs +
                ", end=" + p.endExclusiveMs + ", issue=" + e.issue.name +
                ", readMs=" + (System.nanoTime() - t) / 1_000_000L)
            return null
        }
        g.check()
        Diag.i("Player", "HikariSyncNet Fast: side=" + side + ", start=" + p.startMs +
            ", end=" + p.endExclusiveMs + ", frames=" + got.size + ", firstPts=" + got.firstOrNull()?.timeMs +
            ", lastPts=" + got.lastOrNull()?.timeMs + ", readMs=" + (System.nanoTime() - t) / 1_000_000L)
        if (got.isEmpty()) {
            issue = side + ": нет кадров"
            return null
        }
        val real = if (donor) WidePlayingPlan.singleFastDonorFrames(p, got)
            else WidePlayingPlan.mergeCoarseDonorFrames(p, listOf(p), listOf(got))
        if (real == null) {
            issue = side + ": не подтверждено покрытие фактических кадров"
            return null
        }
        return real.map { LumaWitness.Frame(it.timeMs, it.width, it.height, it.luma) }
    }

    g.reserveLuma(reserve)
    try {
        val picture = read(false, plan.picture)
        val donor = if (picture == null) null else read(true, plan.donorCoarse)
        val readMs = (System.nanoTime() - opened) / 1_000_000L
        if (picture == null || donor == null) {
            Diag.i("Player", "HikariSyncNet Fast: reads=" + g.usage().seeks + ", readMs=" + readMs +
                ", searchMs=0, result=read_failed")
            return no(issue ?: "не прочитались кадры")
        }
        val t = System.nanoTime()
        val r = OnePassWideEvidence.measureBest(model.newEncoder(), picture, donor,
            minOffsetMs = plan.minCandidateMs.toInt(), maxOffsetMs = plan.maxCandidateMs.toInt(),
            cancelled = { g.yieldIfNeeded(); g.isCancelled() })
        g.check()
        val ms = r.offsetMs?.takeIf { it.toLong() in plan.minCandidateMs..plan.maxCandidateMs }
        val usage = g.usage()
        Diag.i("Player", "HikariSyncNet Fast: reads=" + usage.seeks + ", readMs=" + readMs +
            ", decoded=" + usage.decoded + ", meteredBytes=" + usage.sourceBytes + ", searchMs=" + (System.nanoTime() - t) / 1_000_000L + ", candidate=" + ms +
            ", pairedFrames=" + r.pairedFrames + ", score=" + r.score +
            ", competingLag=" + r.competingOffsetMs + ", scoreLead=" + r.scoreLead +
            ", reason=" + r.reason + ", generation=" + key.generation)
        return when {
            ms != null -> PlayingFinding("Быстрая синхронизация: найден сдвиг " + ms + " мс.",
                visualOffsetMs = ms, v4Verified = true, wideStatus = WideFindingStatus.UNIQUE)
            r.reason == "ambiguous_learned_fit" -> no("модель нашла неоднозначное совпадение")
                .copy(wideStatus = WideFindingStatus.UNRESOLVED_AMBIGUITY)
            else -> no("модель не нашла подходящий сдвиг")
        }
    } finally { g.releaseLuma(reserve) }
}
