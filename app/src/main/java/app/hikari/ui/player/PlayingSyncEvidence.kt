package app.hikari.ui.player

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import app.hikari.container
import app.hikari.util.Diag
import hikari.syncnet.AutoEvidence
import hikari.syncnet.LumaWitness
import hikari.syncnet.V4Default
import hikari.syncnet.V4WideVerifier
import hikari.syncnet.WideCoarse
import hikari.syncnet.bg.ShadowGuard
import hikari.syncnet.bg.ShadowKey
import kotlinx.coroutines.*
import kotlinx.coroutines.android.asCoroutineDispatcher
import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.nio.ByteBuffer
import kotlin.math.abs

/** Local only: the worker gets immutable decoder inputs, NEVER the active Player, Activity or offset port. */
internal data class PlayingStreams(val context:Context, val picture:IncluderStream, val donor:IncluderStream,
    val pictureHls:Boolean, val donorHls:Boolean, val torrent:OkHttpClient?,
    val starts:List<Long>, val episode:String, val verifiedDigests:List<String>?=null, val centre:Int=0,
    val widePlan:WidePlayingPlan.Plan?=null, val singleWidePlan:WidePlayingPlan.SinglePlan?=null,
    val fastWidePlan:WidePlayingPlan.SinglePlan?=null)
data class PlayingCard(val start:Long,val donorStart:Long,val digest:String,val strips:List<ByteArray>)
internal enum class WideFindingStatus { INCONCLUSIVE, UNIQUE, MULTIPLE, CONFLICT, UNRESOLVED_AMBIGUITY }
internal data class PlayingFinding(val text:String,val cards:List<PlayingCard> = emptyList(),
    val visualOffsetMs:Int? = null, val v4Verified:Boolean = false,
    val validOffsets:List<Int> = listOfNotNull(visualOffsetMs),
    val wideStatus:WideFindingStatus = WideFindingStatus.INCONCLUSIVE)

internal fun playingStarts(position:Long,duration:Long,centre:Int=0):List<Long>? {
    if(duration !in 280_000..86_400_000 || position !in 0 until duration || abs(centre)>60_000)return null
    // Select intervals only, not a drift estimate or a certificate of story provenance.
    val min=maxOf(150_000L,150_000L-centre)
    val max=minOf(duration-130_000,duration-130_000-centre)
    if(max-min<50_000)return null
    val first=(position-12_000).coerceIn(min,max)
    val next=listOf((duration/2-20_000).coerceIn(min,max),min,max)
        .firstOrNull{abs(it-first)>=50_000}?:return null
    return listOf(first,next).sorted()
}

internal fun completePlaying(start:Long,f:List<VideoFrame>)=f.size in 300..400 &&
    f.first().timeMs in start..start+300 && f.last().timeMs in start+39_700 until start+40_000 &&
    f.all{it.timeMs in start until start+40_000 && it.requestedTimeMs?.let{q->q in start until start+40_000}==true &&
        it.width==32 && it.height==32 && it.luma.size==1024} &&
    f.zipWithNext().all{(a,b)->b.timeMs-a.timeMs in 1..400}

private fun playingCard(start:Long,ds:Long,v:List<VideoFrame>,d:List<VideoFrame>):PlayingCard {
    val h=MessageDigest.getInstance("SHA-256")
    fun num(x:Long){h.update(ByteBuffer.allocate(8).putLong(x).array())}
    num(start);num(ds)
    val strips=ArrayList<ByteArray>(12)
    for(fs in listOf(v,d)){
        num(fs.size.toLong())
        for(f in fs){num(f.timeMs);h.update(f.luma)}
        repeat(6){strips+=fs[fs.lastIndex*(2*it+1)/12].luma.copyOf()}
    }
    return PlayingCard(start,ds,h.digest().joinToString(""){(it.toInt()and 255).toString(16).padStart(2,'0')},strips)
}
private fun signed(ms:Int)=if(ms>0) "+$ms" else ms.toString()

internal fun runPlayingSync(key:ShadowKey,g:ShadowGuard,s:PlayingStreams):PlayingFinding = runBlocking {
    // Drop suspended extractor/codec promptly when owner invalidates the cooperative guard.
    // Media3 owns a separate application looper, including prepare/release; never block the visible player on auxiliary release.
    val decoderThread = HandlerThread("Hikari-sync-reader", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
    val decoderDispatcher = Handler(decoderThread.looper).asCoroutineDispatcher("Hikari-sync-reader")
    val parent=currentCoroutineContext()[Job]!!
    val watcher=launch(Dispatchers.Default){while(isActive){delay(100);if(g.isCancelled()){parent.cancel();break}}}
    try {
        fun routedVideo(donor: Boolean) = s.context.container.videoClientFor(
            (if (donor) s.donor else s.picture).choice.sourceId,
        )
        val model=V4Default.load(s.context.assets.open(V4Default.ASSET))
        val ek=AutoEvidence.Key("v:"+key.session,"d:"+key.session,s.episode,"p:"+key.session,key.generation)
        s.fastWidePlan?.let { plan ->
            val wideBudget = SyncReadLimit(g.policy.maxSourceBytes, g)
            val pictureSegments = SyncSegmentReuse()
            val donorSegments = SyncSegmentReuse()
            return@runBlocking runFastWidePlaying(ek, g, plan, model) { donor, start, cfg ->
                captureSyncFrames(s.context, if (donor) s.donor else s.picture, routedVideo(donor),
                    if (donor) s.donorHls else s.pictureHls, start, torrentClient = s.torrent, limit = wideBudget,
                    reportProbeIssues = true, plan = cfg, shadowDispatcher = decoderDispatcher,
                    shadowPrerollMs = if (donor) 4_000L else 0L,
                    shadowPacedWallTime = true, singleWideSocketIdle = true,
                    segmentReuse = if (donor) donorSegments else pictureSegments)
            }
        }
        s.singleWidePlan?.let { plan ->
            val wideBudget=SyncReadLimit(g.policy.maxSourceBytes,g)
            val pictureSegments = SyncSegmentReuse()
            val donorSegments = SyncSegmentReuse()
            return@runBlocking try {
                runSingleWidePlaying(ek,g,plan,model) { donor,start,cfg ->
                captureSyncFrames(s.context,if(donor)s.donor else s.picture,routedVideo(donor),
                    if(donor)s.donorHls else s.pictureHls,start,torrentClient=s.torrent,limit=wideBudget,
                    reportProbeIssues=true,plan=cfg,shadowDispatcher=decoderDispatcher,
                    shadowPrerollMs=if (donor && cfg.shadowMode==ShadowFrameMode.SPARSE) 4_000L else 0L,
                    shadowPacedWallTime=true, singleWideSocketIdle=true,
                    segmentReuse=if (donor) donorSegments else pictureSegments)
                }
            } finally {
                Diag.i("Player", "HikariSyncNet OnePass: HLS cache; picture " + pictureSegments.counters() +
                    "; donor " + donorSegments.counters())
            }
        }
        s.widePlan?.let { plan ->
            val wideBudget=SyncReadLimit(g.policy.maxSourceBytes,g)
            return@runBlocking runWidePlaying(ek,g,plan,model) { donor,start,cfg ->
                captureSyncFrames(s.context,if(donor)s.donor else s.picture,routedVideo(donor),
                    if(donor)s.donorHls else s.pictureHls,start,torrentClient=s.torrent,limit=wideBudget,
                    reportProbeIssues=true,plan=cfg,shadowDispatcher=decoderDispatcher,
                    shadowPrerollMs=if (donor && cfg.shadowMode==ShadowFrameMode.SPARSE) 4_000L else 0L, shadowPacedWallTime=true)
            }
        }
        val width=40_000L
        val budget=SyncReadLimit(32L*1024*1024,g)
        // Four runs of <=400 Y8 images, immutable copies, thumbnails + coarse duplicates.
        // Pre-reservation takes place before any decoder starts, NOT after arrays were published.
        g.reserveLuma(4*1024*1024)
        suspend fun capture(start:Long,isDonor:Boolean):List<VideoFrame> {
            g.seek()
            val plan=SyncFrameCapturePlan(width,COARSE_SYNC_FRAME_STEP_MS,7_500L,lateOpening=true,lateStartMs=start)
            var f=emptyList<VideoFrame>()
            captureSyncFrames(s.context,if(isDonor)s.donor else s.picture,routedVideo(isDonor),
                if(isDonor)s.donorHls else s.pictureHls,start,torrentClient=s.torrent,limit=budget,
                reportProbeIssues=true, plan=plan,onOpeningDetails={f=it},shadowDispatcher=decoderDispatcher)
            g.check()
            return f
        }
        val cards=ArrayList<PlayingCard>(2)
        val probes=ArrayList<AutoEvidence.Probe>(2)
        for(start in s.starts){
            val ds=start+s.centre
            val v=capture(start,false);val d=capture(ds,true)
            if(!completePlaying(start,v)||!completePlaying(ds,d))
                return@runBlocking PlayingFinding("Не хватило полных кадров с реальными PTS. Звук не менялся.")
            val card=playingCard(start,ds,v,d)
            if(s.verifiedDigests!=null && s.verifiedDigests.getOrNull(cards.size)!=card.digest)
                return@runBlocking PlayingFinding("Повторное чтение дало другие кадры. Звук не менялся.")
            cards+=card
            fun frames(src:List<VideoFrame>)=src.map {
                // In explicit large-offset mode compare coordinates in a centred LOCAL timeline only.
                LumaWitness.Frame(it.timeMs,it.width,it.height,it.luma)
            }
            val p=if(s.verifiedDigests!=null)AutoEvidence.Provenance.MANUAL_STORY else AutoEvidence.Provenance.UNKNOWN
            val span=AutoEvidence.Span(start,start+width)
            val actualDonor=frames(d)
            val relativeDonor=if(s.centre==0)actualDonor else actualDonor.map{it.copy(ptsMs=it.ptsMs-s.centre)}
            probes+=AutoEvidence.Probe(AutoEvidence.Region(ek,"w"+start,p,span,span),frames(v),relativeDonor)
        }
        g.check()
        val req=AutoEvidence.Request.freeze(ek,probes)
        val cancel={g.yieldIfNeeded();g.isCancelled()}
        if(s.verifiedDigests==null){
            val x=model.observe(req,cancel).proposalMs
            PlayingFinding(if(x!=null && abs(s.centre+x)<=60_000)"Визуальный кандидат: ${signed(s.centre+x)} мс. Это не подтверждённый сдвиг звука."
                else "Надёжного визуального кандидата нет. Звук не менялся.",cards)
        } else {
            // Foreground audio timestamps are not proven by a pair of pictures. Never claim an audio lag.
            val report=model.analyze(req,cancel)
            val x=report.visualOffsetMs
            PlayingFinding(if(x!=null && abs(s.centre+x)<=60_000)"По двум сюжетным сценам: видео донора ${signed(s.centre+x)} мс. Сдвиг звука не проверен и не применён."
                else "Визуальный сдвиг не подтверждён (${report.status}). Звук не менялся.")
        }
    } catch (e: CancellationException) {
        val usage = g.usage()
        Diag.i("Player", "HikariSyncNet: reader cancelled; exception=" + e.javaClass.simpleName +
            ", cause=" + e.cause?.javaClass?.simpleName + ", guard=" + g.reason +
            ", threadInterrupted=" + Thread.currentThread().isInterrupted +
            ", readCount=" + usage.seeks + ", bytes=" + usage.sourceBytes + ", frames=" + usage.decoded)
        throw e
    }
      catch (e:SyncProbeFailure){ PlayingFinding("Фоновая проверка: ${e.issue.label}. Звук не менялся.") }
      catch (_:Exception){ PlayingFinding("Не удалось прочитать кадры или модель. Звук не менялся.") }
      finally { watcher.cancel(); decoderThread.quitSafely() }
}

/** The complete two-stage background pass. Inputs are absolute decoder PTS, never the active
 * renderer. The callback has no operation to pause, seek or otherwise modify either live Player.
 * A refined number describes *pictures* only. The owner must independently bind the exact
 * selected audio timeline before reusing its existing signed-offset apply path. */
internal suspend fun runWidePlaying(
    key:AutoEvidence.Key,
    g:ShadowGuard,
    plan:WidePlayingPlan.Plan,
    model:V4Default,
    capture:suspend (isDonor:Boolean, startMs:Long, plan:SyncFrameCapturePlan)->List<VideoFrame>,
):PlayingFinding = runWidePlayingImpl(key,g,plan,model,true,capture)

/** Retained for offline regressions only. The one-button Debug route never calls this verifier. */

internal suspend fun runLegacyWidePlaying(
    key:AutoEvidence.Key,
    g:ShadowGuard,
    plan:WidePlayingPlan.Plan,
    model:V4Default,
    capture:suspend (isDonor:Boolean, startMs:Long, plan:SyncFrameCapturePlan)->List<VideoFrame>,
):PlayingFinding = runWidePlayingImpl(key,g,plan,model,false,capture)

private suspend fun runWidePlayingImpl(
    key:AutoEvidence.Key,
    g:ShadowGuard,
    plan:WidePlayingPlan.Plan,
    model:V4Default,
    neuralOnly:Boolean,
    capture:suspend (isDonor:Boolean, startMs:Long, plan:SyncFrameCapturePlan)->List<VideoFrame>,
):PlayingFinding {
    val cancel = { g.yieldIfNeeded(); g.isCancelled() }
    val radius = WidePlayingPlan.RADIUS_MS.toInt()
    fun no(reason:String,status:WideFindingStatus=WideFindingStatus.INCONCLUSIVE) =
        PlayingFinding("Wide: $reason. Звук не изменён.",wideStatus=status)
    fun yes(ms:Int,dense:Boolean) = PlayingFinding(
        text=(if(neuralOnly) "HikariSyncNet" else if(dense) "V4/Wide 64×64" else "V4/Wide")+
            ": сдвиг кадров около "+signed(ms)+" мс на двух участках.",
        visualOffsetMs=ms,v4Verified=true,wideStatus=WideFindingStatus.UNIQUE,
    )
    fun bytes(span:WidePlayingPlan.Span,step:Long,side:Int):Int =
        Math.toIntExact(((span.lengthMs-1L)/step+1L)*side*side)

    var readIssue: String? = null
    var readingNanos = 0L
    // Each CPU capture emits a new Y plane at a distinct actual PTS. Reserve bytes before reading.
    suspend fun readRaw(span: WidePlayingPlan.Span, donor: Boolean, cfg: SyncFrameCapturePlan): List<VideoFrame>? {
        if (span.lengthMs != cfg.windowMs || span.startMs < 0L) return null
        g.yieldIfNeeded()
        g.seek() // independent decoder only, never the active Player
        val source = if (donor) "источник озвучки" else "видео"
        val before = System.nanoTime()
        val rows = try {
            capture(donor, span.startMs, cfg)
        } catch (e: SyncProbeFailure) {
            g.check()
            if (neuralOnly && !donor && cfg.shadowMode == ShadowFrameMode.SPARSE &&
                g.policy.retryOnlyTransientStops && g.usage().seeks == 1 &&
                e.issue == SyncProbeIssue.TIMEOUT && e.earlyEmptyTransportTimeout
            ) {
                // Capture has already released its loader and codec. Hand back to the single
                // owner retry, not an inline reopen, and never retry a later/partial read.
                Diag.i("Player", "HikariSyncNet: early transport timeout on first picture; start=" + span.startMs +
                    ", length=" + span.lengthMs + ", elapsedMs=" + (System.nanoTime()-before)/1_000_000L)
                g.retryAfterVideoStartupTimeout()
            }
            readIssue = "$source: " + e.issue.label
            return null
        } finally { readingNanos += System.nanoTime() - before }
        g.check()
        return rows
    }
    fun rawLuma(rows: List<VideoFrame>) = rows.map { LumaWitness.Frame(it.timeMs,it.width,it.height,it.luma) }
    suspend fun read(span: WidePlayingPlan.Span, donor: Boolean, cfg: SyncFrameCapturePlan, side: Int): List<LumaWitness.Frame>? {
        val rows = readRaw(span, donor, cfg) ?: return null
        val issue = widePlayingCoverageIssue(span.startMs, cfg.windowMs, cfg.stepMs, side, rows)
        if (issue != null) {
            readIssue = (if (donor) "источник озвучки: " else "видео: ") + issue
            Diag.i("Player", "HikariSyncNet: кадры не приняты; source=" + (if (donor) "donor" else "picture") +
                ", mode=" + cfg.shadowMode + ", start=" + span.startMs + ", length=" + span.lengthMs +
                ", count=" + rows.size + ", first=" + rows.firstOrNull()?.timeMs + ", last=" + rows.lastOrNull()?.timeMs +
                ", issue=" + issue)
            return null
        }
        return rawLuma(rows)
    }
    suspend fun coarse():WideCoarse.Result? {
        val chunks=plan.scenes.map { it.donorCoarse.coarseDonorChunks() }
        val reserve=64*1024+plan.scenes.indices.sumOf { i->
            bytes(plan.scenes[i].picture,WidePlayingPlan.COARSE_STEP_MS,32)+
                chunks[i].sumOf{bytes(it,WidePlayingPlan.COARSE_STEP_MS,32)}
        }
        g.reserveLuma(reserve)
        try {
            val views=ArrayList<WideCoarse.View>(plan.scenes.size)
            for((i,scene) in plan.scenes.withIndex()){
                val v=read(scene.picture,false,SyncFrameCapturePlan.shadowSparse(scene.picture.lengthMs),32)?:return null
                val donorChunks = ArrayList<List<VideoFrame>>(chunks[i].size)
                for (part in chunks[i]) {
                    val got = readRaw(part, true, SyncFrameCapturePlan.shadowSparse(part.lengthMs)) ?: return null
                    donorChunks += got
                }
                if (neuralOnly) {
                    for (n in 1 until donorChunks.size) {
                        val tail = donorChunks[n-1].lastOrNull()?.timeMs
                        // Adjacent to the previous kept tail, not simply the next chunk's
                        // first overlapping sample. Negative overlap is not a timeline gap.
                        val nextPts = tail?.let { t -> donorChunks[n].firstOrNull { it.timeMs > t }?.timeMs }
                        Diag.i("Player", "HikariSyncNet: donor seam scene=${i+1}, part=${n+1}" +
                            ", wanted=${chunks[i][n].startMs}, firstKept=${donorChunks[n].firstOrNull()?.timeMs}" +
                            ", previousTail=$tail, seamGapMs=${if (tail!=null && nextPts!=null) nextPts-tail else null}")
                    }
                }
                val merged = WidePlayingPlan.mergeCoarseDonorFrames(scene.donorCoarse, chunks[i], donorChunks)
                if (merged == null) {
                    readIssue = "источник озвучки: не удалось состыковать фактические кадры"
                    Diag.i("Player", "HikariSyncNet: разрыв в полосе донора; scene=" + (i + 1) +
                        ", chunks=" + chunks[i].zip(donorChunks).joinToString { (span, rows) ->
                            "start=" + span.startMs + ", length=" + span.lengthMs + ", count=" + rows.size +
                                ", first=" + rows.firstOrNull()?.timeMs + ", last=" + rows.lastOrNull()?.timeMs
                        })
                    return null
                }
                views += WideCoarse.View("wide-"+i, v, rawLuma(merged))
            }
            val before = System.nanoTime()
            val result = if (neuralOnly)
                WideCoarse.discoverForLearned(model.newEncoder(),views,maxLagMs=radius,cancelled=cancel)
            else WideCoarse.search(model.newEncoder(),views,maxLagMs=radius,cancelled=cancel)
            Diag.i("Player", "HikariSyncNet: startPts=" + plan.scenes.map{it.picture.startMs} +
                ", coarsePerScene=" + result.estimates.map{it.offsetMs} + ", readMs=" + readingNanos/1_000_000L +
                ", coarseComputeMs=" + (System.nanoTime()-before)/1_000_000L)
            return result
        } finally { g.releaseLuma(reserve) }
    }
    if(plan.scenes.size!=2)return no("нет двух независимых участков для поиска")
    val discovery=coarse()?:return no("не удалось собрать кадры для широкого поиска" + (readIssue?.let { " ($it)" } ?: ""))
    val hypotheses=discovery.candidates.map{it.offsetMs}
    Diag.i("Player", "HikariSyncNet: coarse=" + hypotheses + ", status=" + discovery.reason)
    if(hypotheses.isEmpty())return when {
        discovery.conflictingScenes -> no("на разных сценах получились несовместимые сдвиги",WideFindingStatus.CONFLICT)
        discovery.unresolvedCompetition -> no("не удалось разделить похожие сдвиги",WideFindingStatus.UNRESOLVED_AMBIGUITY)
        else -> no("сравнили обе сцены, но не подтвердили совпадение в пределах ±60 с")
    }
    // Full coarse acquisition uses ten reads; two shared fine target reads plus two fine donor
    // reads per candidate fit the eighteen-seek cap. A single hypothesis can spend the remaining
    // four reads on native 64×64 only if that resolves weak timing evidence, not an edit.
    val hasCompetition=hypotheses.size>1 || discovery.unresolvedCompetition
    val unresolvedStatus=if(hasCompetition)WideFindingStatus.UNRESOLVED_AMBIGUITY else WideFindingStatus.INCONCLUSIVE
    fun region(i:Int,v:WidePlayingPlan.Span,d:WidePlayingPlan.Span)=AutoEvidence.Region(
        key,"wide-"+i,AutoEvidence.Provenance.UNKNOWN,
        AutoEvidence.Span(v.startMs,v.endExclusiveMs),AutoEvidence.Span(d.startMs,d.endExclusiveMs))

    suspend fun denseRetry(fine:List<WidePlayingPlan.DenseScene>,observed:List<AutoEvidence.Probe>,
        seed:Int, dispute:V4WideVerifier.FrameDisagreement?):V4WideVerifier.VisualPreview? {
        // When one real observed frame triggered the veto, never trim the disputed scene.
        // Reacquire both 18-second clips. The old 14-second upgrade remains for phase-only vetoes.
        val len = if (dispute == null) 14_000L else WidePlayingPlan.WINDOW_MS
        val spans=fine.map { scene->
            val lo=maxOf(scene.picture.startMs,scene.donor.startMs-seed)
            val hi=minOf(scene.picture.endExclusiveMs,scene.donor.endExclusiveMs-seed)
            if(hi-lo<len)return null
            val pos = if (dispute == null) lo+(hi-lo-len)/2 else scene.picture.startMs
            if (pos < lo || pos+len > hi) return null
            WidePlayingPlan.Span(pos,pos+len) to WidePlayingPlan.Span(pos+seed,pos+seed+len)
        }
        val cfg=SyncFrameCapturePlan.shadowDense(len)
        val denseBytes=64*1024+spans.sumOf{(v,d)->bytes(v,cfg.stepMs,64)+bytes(d,cfg.stepMs,64)}
        g.reserveLuma(denseBytes)
        try {
            val dense=ArrayList<AutoEvidence.Probe>(2)
            for((i,pair) in spans.withIndex()){
                val (vs,ds)=pair
                val v=read(vs,false,cfg,64)?:return null
                val d=read(ds,true,cfg,64)?:return null
                dense+=AutoEvidence.Probe(region(i,vs,ds),v,d)
            }
            g.check()
            if(!V4WideVerifier.genuineDenseUpgrade(observed,dense,cancel))return null
            if (dispute != null) {
                val clip = dense.singleOrNull { it.region.id == dispute.probeId } ?: return null
                val isVideo = dispute.source == hikari.syncnet.V3QualityGate.FrameSource.TARGET
                val source = if (isVideo) clip.video else clip.donor
                val opposite = if (isVideo) clip.donor else clip.video
                // The raw bidirectional witness trims 480 ms. Leave additional margin for
                // the maximum permitted refinement and actual samples on either side.
                if (dispute.targetPtsMs !in clip.region.video.startMs + 650L until
                    clip.region.video.endExclusiveMs - 650L ||
                    source.none { it.ptsMs == dispute.sourcePtsMs } ||
                    opposite.none { it.ptsMs in dispute.requestedOppositePtsMs - 70L..dispute.requestedOppositePtsMs } ||
                    opposite.none { it.ptsMs in dispute.requestedOppositePtsMs..dispute.requestedOppositePtsMs + 70L }) return null
            }
            return V4WideVerifier.observe(model.newEncoder(),key,dense,seed,maxAbsMs=radius,cancelled=cancel)
        } finally { g.releaseLuma(denseBytes) }
    }

    val sharedBytes=64*1024+plan.scenes.sumOf{bytes(it.picture,WidePlayingPlan.FINE_STEP_MS,32)}
    g.reserveLuma(sharedBytes)
    try {
        val pictures=plan.scenes.map { s->
            read(s.picture,false,SyncFrameCapturePlan.shadowFine(s.picture.lengthMs),32)
                ?:return no("не хватило кадров видео с фактическими PTS для уточнения",unresolvedStatus)
        }
        val accepted=ArrayList<Int>(hypotheses.size)
        var usedDense=false
        var unresolved=discovery.unresolvedCompetition
        var conflict=false
        var lastReason:String?=null
        for(candidate in hypotheses){
            g.check()
            val fine=WidePlayingPlan.refine(plan,candidate.toLong())
            if(fine==null){unresolved=true;continue}
            val donorBytes=64*1024+fine.sumOf{bytes(it.donor,WidePlayingPlan.FINE_STEP_MS,32)}
            g.reserveLuma(donorBytes)
            try {
                val observed=ArrayList<AutoEvidence.Probe>(2)
                for((i,scene) in fine.withIndex()){
                    val d=read(scene.donor,true,SyncFrameCapturePlan.shadowFine(scene.donor.lengthMs),32)?:break
                    observed+=AutoEvidence.Probe(region(i,scene.picture,scene.donor),pictures[i],d)
                }
                if(observed.size!=fine.size){
                    unresolved=true
                    lastReason=readIssue?:"не удалось прочитать оба участка озвучки"
                    continue
                }
                if (neuralOnly) {
                    // Independent learned measurements on two fresh, non-overlapping target windows.
                    // A coarse peak only schedules these reads; it never becomes the output.
                    // Competing coarse centres are at least 1,400 ms apart. Allow a 1,500 ms
                    // fine agreement around a seed (±750 plus sparse quantization); a
                    // nearest/2 cut would incorrectly discard a valid pair near 1,400.
                    val residual = if (hypotheses.size > 1) 1_200 else 8_000
                    val proof = V4WideVerifier.observeLearned(model.newEncoder(),key,observed,candidate,
                        maxAbsMs=radius,residualLagMs=residual,cancelled=cancel,
                        minAbsOffsetMs=plan.minCandidateMs.toInt(),maxAbsOffsetMs=plan.maxCandidateMs.toInt())
                    g.check()
                    val found = proof.visualOffsetMs?.takeIf{it.toLong() in plan.minCandidateMs..plan.maxCandidateMs}
                    Diag.i("Player", "HikariSyncNet: neural seed=$candidate, sceneShifts=${proof.probeOffsetsMs}" +
                        ", result=$found, reason=${proof.reason}, readMs=${readingNanos/1_000_000L}" +
                        ", encodeMs=${proof.costs?.encodedNanos?.div(1_000_000L)}, matchMs=${proof.costs?.matchingNanos?.div(1_000_000L)}")
                    if (found != null) {
                        if(accepted.none{abs(it-found)<120})accepted+=found
                    } else {
                        // A model that examined both windows but found no match did not validate this
                        // hypothesis. Missing source evidence cannot produce a shift for this branch.
                        val why = proof.reason.substringBefore(':')
                        when (why) {
                            "learned_proposals_disagree" -> {
                                conflict = true
                                lastReason = "оценки на двух участках различаются больше чем на 1500 мс"
                            }
                            "learned_proposal_rejected", "visual_proposal_not_unique" ->
                                lastReason = "нейросеть не нашла однозначный сдвиг на обоих участках"
                            "learned_offset_outside_range", "verified_offset_outside_configured_range" ->
                                lastReason = "сдвиг выходит за проверенный диапазон"
                            else -> {
                                unresolved = true
                                lastReason = "не удалось получить две оценки на независимых участках"
                            }
                        }
                    }
                    continue
                }
                val first=if(hasCompetition){
                    // Local search intervals don't overlap: one branch must not report a rival
                    // merely because that rival falls inside the old 8-second fine radius.
                    val nearest=hypotheses.filter{it!=candidate}.minOfOrNull{abs(it-candidate)}?:2400
                    V4WideVerifier.observeCandidate(model.newEncoder(),key,observed,candidate,
                        maxAbsMs=radius,residualLagMs=(nearest/2-100).coerceIn(300,1200),cancelled=cancel)
                } else V4WideVerifier.observe(model.newEncoder(),key,observed,candidate,maxAbsMs=radius,cancelled=cancel)
                Diag.i("Player", "HikariSyncNet: fine candidate=" + candidate + ", reason=" + first.reason +
                    ", denseSeed=" + first.selectedMs + ", dispute=" + first.frameDisagreement)
                var proof=first
                var fromDense=false
                if(first.visualOffsetMs==null && !hasCompetition){
                    val seed=first.selectedMs
                    if(seed!=null && seed in -radius..radius && abs(seed-candidate)<=WidePlayingPlan.PAD_MS){
                        val dense=denseRetry(fine,observed,seed,first.frameDisagreement)
                        if(dense!=null){
                            proof=dense.copy(visualOffsetMs=dense.visualOffsetMs?.takeIf{abs(it-seed)<=80})
                            fromDense=proof.visualOffsetMs!=null
                        } else lastReason = if (first.frameDisagreement != null)
                            "не удалось заново подтвердить спорный кадр при плотной съёмке 64×64"
                        else "не хватило настоящих кадров для проверки 64×64"
                    }
                }
                g.check()
                val found=proof.visualOffsetMs?.takeIf{it in -radius..radius &&
                    abs(it.toLong()-candidate)<=WidePlayingPlan.PAD_MS}
                if(found!=null){
                    if(accepted.none{abs(it-found)<120})accepted+=found
                    usedDense=usedDense||fromDense
                } else {
                    if(!proof.contradicted)unresolved=true
                    if(proof.status==AutoEvidence.Status.DIFFERENT_EDIT ||
                        proof.reason=="inconsistent_cross_probe_lag")conflict=true
                    lastReason = lastReason ?: if (proof.reason.startsWith("one_observed_frame_disagrees:"))
                        "реальный кадр не совпал при точной сверке" else proof.reason
                }
            } finally { g.releaseLuma(donorBytes) }
        }
        return when {
            accepted.size>=2 -> PlayingFinding("Найдено несколько подходящих сдвигов. Выбери на слух.",
                v4Verified=true,validOffsets=accepted.toList(),wideStatus=WideFindingStatus.MULTIPLE)
            // A speculative or unread rival is not a second neural consensus. If the guard
            // aborted the attempt it has already thrown; no stale result can reach here.
            accepted.size==1 && (neuralOnly || !unresolved) -> yes(accepted[0],usedDense)
            hasCompetition -> no("не удалось подтвердить единственный вариант",WideFindingStatus.UNRESOLVED_AMBIGUITY)
                .copy(v4Verified=accepted.isNotEmpty(),validOffsets=accepted.toList())
            conflict -> no(if(neuralOnly) "оценки на двух участках различаются больше чем на 1500 мс"
                else "разные сцены требуют разных сдвигов",WideFindingStatus.CONFLICT)
            neuralOnly -> no(lastReason ?: "нейросеть не нашла сдвиг на двух независимых участках")
            else -> no("точная проверка не подтвердила совпадение"+(lastReason?.let{" ($it)"}?:""))
        }
    } finally { g.releaseLuma(sharedBytes) }
}

/** Coverage and clock checks are carried out on raw decoder PTS, including each corridor
 * fragment's two ends. A requested grid is recorded only to reject mislabelled captures. */
internal fun widePlayingCoverage(start:Long,width:Long,step:Long,side:Int,rows:List<VideoFrame>):Boolean =
    widePlayingCoverageIssue(start,width,step,side,rows) == null

internal fun widePlayingCoverageIssue(start:Long,width:Long,step:Long,side:Int,rows:List<VideoFrame>):String? {
    if (width !in 1_000L..40_000L || step !in listOf(40L,100L,400L) ||
        side != (if (step == 40L) 64 else 32) || start !in 0L..1_000_000_000L-width)
        return "некорректное окно чтения"
    val slots = 1L + (width - 1) / step
    val dense = step == 40L
    val requestSlack = when (step) { 40L -> 55L; 400L -> 150L; else -> 100L }
    val edge = if (dense) requestSlack else step + requestSlack
    if (rows.isEmpty() || rows.size > slots || rows.size * 100 < slots * (if (dense) 80 else 75))
        return "получено кадров: " + rows.size + " из " + slots
    val lead = rows.first().timeMs - start
    val tail = start + width - 1 - rows.last().timeMs
    if (lead !in 0L..edge) return "пропуск у начала фрагмента " + lead + " мс"
    if (tail !in 0L..edge) return "пропуск у конца фрагмента " + tail + " мс"
    val gap = when (step) { 40L -> 70L; 100L -> 300L; else -> 780L }
    var lastPts = Long.MIN_VALUE
    var lastRequested = Long.MIN_VALUE
    for (f in rows) {
        val q = f.requestedTimeMs ?: return "декодер не привязал кадр к запросу"
        if (q !in start until start + width || q <= lastRequested || (q - start) % step != 0L)
            return "нарушена сетка запросов кадров"
        if (f.timeMs !in start until start + width || abs(f.timeMs - q) > requestSlack)
            return "фактическая метка кадра вне допустимого окна"
        if (f.width != side || f.height != side || f.luma.size != side * side)
            return "неожиданный размер кадра"
        if (lastPts != Long.MIN_VALUE && f.timeMs - lastPts !in 1L..gap)
            return "разрыв между фактическими метками " + (f.timeMs - lastPts) + " мс"
        lastPts = f.timeMs
        lastRequested = q
    }
    // Native 29.97/30 fps sampled at 25 Hz can legitimately alternate 33/67 ms.
    if (dense && rows.size > 1) {
        val gaps = rows.zipWithNext { a,b -> b.timeMs - a.timeMs }.sorted()
        if (gaps[gaps.size / 2] > 50L) return "декодер не выдал плотные кадры"
    }
    return null
}
