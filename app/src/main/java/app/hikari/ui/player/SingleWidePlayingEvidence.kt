package app.hikari.ui.player

import app.hikari.util.Diag
import hikari.syncnet.AutoEvidence
import hikari.syncnet.LumaWitness
import hikari.syncnet.OnePassWideEvidence
import hikari.syncnet.V4Default
import hikari.syncnet.bg.ShadowGuard

/** Experimental Debug path. Read each scheduled physical fragment once, then release all
 * transport before scoring. The verifier never receives a reader nor either live Player. */
internal suspend fun runSingleWidePlaying(
    key:AutoEvidence.Key,
    g:ShadowGuard,
    plan:WidePlayingPlan.SinglePlan,
    model:V4Default,
    capture:suspend (isDonor:Boolean, startMs:Long, plan:SyncFrameCapturePlan)->List<VideoFrame>,
):PlayingFinding {
    val step=WidePlayingPlan.COARSE_STEP_MS
    val slots=(plan.picturePieces+plan.donorPieces).sumOf{(it.lengthMs-1L)/step+1L}
    val reserve=Math.toIntExact(64L*1024L+slots*1024L)
    val readStart=System.nanoTime()
    var readIssue:String?=null
    fun no(reason:String,status:WideFindingStatus=WideFindingStatus.INCONCLUSIVE)=
        PlayingFinding("Один широкий проход: $reason. Звук не изменён.",wideStatus=status)
    suspend fun collect(
        donor:Boolean, nominal:WidePlayingPlan.Span, pieces:List<WidePlayingPlan.Span>,
    ):List<LumaWitness.Frame>? {
        val role=if(donor) "donor" else "picture"
        val shown=if(donor) "источник озвучки" else "видео"
        val chunks=ArrayList<List<VideoFrame>>(pieces.size)
        for(part in pieces){
            g.yieldIfNeeded()
            g.seek()
            val started=System.nanoTime()
            val result=try {
                capture(donor,part.startMs,SyncFrameCapturePlan.shadowSparse(part.lengthMs))
            } catch(e:SyncProbeFailure) {
                g.check()
                readIssue="$shown: ${e.issue.label}"
                Diag.i("Player","HikariSyncNet OnePass: read rejected; side=$role, start=${part.startMs}" +
                    ", end=${part.endExclusiveMs}, count=not_retained, firstPts=null, lastPts=null" +
                    ", cause=${e.issue.name}, readMs=${(System.nanoTime()-started)/1_000_000L}")
                return null
            }
            g.check()
            Diag.i("Player","HikariSyncNet OnePass: read; side=$role, start=${part.startMs}, end=${part.endExclusiveMs}" +
                ", count=${result.size}, firstPts=${result.firstOrNull()?.timeMs}, lastPts=${result.lastOrNull()?.timeMs}" +
                ", readMs=${(System.nanoTime()-started)/1_000_000L}")
            chunks+=result
        }
        val frames=WidePlayingPlan.mergeSinglePassFrames(nominal,pieces,chunks)
        if(frames==null){
            readIssue="$shown: недостаточное покрытие или разрыв фактических PTS"
            Diag.i("Player","HikariSyncNet OnePass: coverage rejected; side=$role, start=${nominal.startMs}" +
                ", end=${nominal.endExclusiveMs}, reason=invalid_pts_or_seam")
            return null
        }
        return frames.map{LumaWitness.Frame(it.timeMs,it.width,it.height,it.luma)}
    }
    g.reserveLuma(reserve)
    try{
        val picture=collect(false,plan.picture,plan.picturePieces)
        val donor=if(picture==null)null else collect(true,plan.donorCoarse,plan.donorPieces)
        val readMs=(System.nanoTime()-readStart)/1_000_000L
        if(picture==null || donor==null){
            Diag.i("Player","HikariSyncNet OnePass: acquisitions=${g.usage().seeks}, readMs=$readMs, searchMs=0, result=read_failed")
            return no(readIssue ?: "не хватило фактических кадров")
        }
        val computeStart=System.nanoTime()
        val r=OnePassWideEvidence.measure(model.newEncoder(),picture,donor,
            minOffsetMs=plan.minCandidateMs.toInt(),maxOffsetMs=plan.maxCandidateMs.toInt(),
            cancelled={g.yieldIfNeeded();g.isCancelled()})
        g.check()
        val elapsed=(System.nanoTime()-computeStart)/1_000_000L
        val found=r.offsetMs?.takeIf{it.toLong() in plan.minCandidateMs..plan.maxCandidateMs}
        Diag.i("Player","HikariSyncNet OnePass: acquisitions=${g.usage().seeks}, readMs=$readMs, searchMs=$elapsed, status=${r.status}" +
            ", shift=$found, alternatives=${r.candidatesMs}, reason=${r.reason}, generation=${key.generation}")
        return when(r.status){
            OnePassWideEvidence.Status.UNIQUE -> if(found==null)no("сдвиг вне доступного диапазона")
                else PlayingFinding("Один широкий проход: найден сдвиг $found мс на разных участках.",
                    visualOffsetMs=found,v4Verified=true,wideStatus=WideFindingStatus.UNIQUE)
            OnePassWideEvidence.Status.MULTIPLE -> no("несколько близких кандидатов",WideFindingStatus.UNRESOLVED_AMBIGUITY)
            OnePassWideEvidence.Status.CONFLICT -> no("разные моменты требуют разных сдвигов",WideFindingStatus.CONFLICT)
            OnePassWideEvidence.Status.INSUFFICIENT -> no("не хватило разных сцен с надёжным совпадением")
        }
    } finally { g.releaseLuma(reserve) }
}
