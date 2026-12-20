package hikari.syncnet

import java.util.concurrent.CancellationException
import kotlin.math.*

/** Raw frames -> frozen FP32 embeddings -> constant-lag proposal -> two vetoes.
 * A confirmed estimate is LOCAL to listed, observed timeline intervals, never a global edit map. */
object AutoEvidence {
    data class Key(val videoId:String,val donorId:String,val episodeId:String,val periodId:String,val generation:Long)
    data class Span(val startMs:Long,val endExclusiveMs:Long) {
        init { require(startMs>=-1_000_000_000L && endExclusiveMs<=1_000_000_000L && startMs<endExclusiveMs) }
        fun contains(t:Long)=t>=startMs && t<endExclusiveMs
    }
    enum class Provenance { UNKNOWN, MANUAL_STORY, VERIFIED_EDITORIAL_STORY, AUTO_INTERIOR }
    /** Exact track/period markers. AUTO_INTERIOR is unlabelled sampling, not manual/editorial story proof. */
    data class Region(val key:Key,val id:String,val provenance:Provenance,val video:Span,val donor:Span)
    data class Probe(val region:Region,val video:List<LumaWitness.Frame>,val donor:List<LumaWitness.Frame>)
    class Request private constructor(val key:Key,internal val probes:List<Probe>) {
        companion object {
            /** Call on decoder/IO worker. Deep snapshots every packed plane before the decoder reuses it.
             * Bounds/dimensions/PTS violations throw; outer integration must leave offset untouched. */
            fun freeze(key:Key, probes:List<Probe>):Request{
                require(key.videoId.isNotBlank() && key.donorId.isNotBlank() && key.episodeId.isNotBlank() && key.periodId.isNotBlank())
                require(probes.size in 1..3)
                var total=0L;var frames=0
                fun copy(s:List<LumaWitness.Frame>):List<LumaWitness.Frame>{
                    require(s.size<=500);var last=Long.MIN_VALUE
                    val out=ArrayList<LumaWitness.Frame>(s.size)
                    for(f in s){
                        require(f.ptsMs in -1_000_000_000L..1_000_000_000L && f.ptsMs>last)
                        require((f.width==32||f.width==64)&&f.height==f.width&&f.luma.size==f.width*f.height)
                        last=f.ptsMs;total+=f.luma.size;frames++
                        require(total<=10L*1024*1024 && frames<=2700)
                        out.add(LumaWitness.Frame(f.ptsMs,f.width,f.height,f.luma.copyOf()))
                    }
                    require(out.isEmpty()||out.last().ptsMs-out.first().ptsMs<=48_000)
                    return out
                }
                return Request(key,probes.map {p->
                    require(p.region.key==key && p.region.id.isNotBlank())
                    Probe(p.region,copy(p.video),copy(p.donor))
                })
            }
        }
    }
    enum class Status { CONFIRMED_LOCAL_SCOPE, DIFFERENT_EDIT, AMBIGUOUS, INSUFFICIENT }
    data class PerProbe(val id:String,val learned:EmbeddingMatcher.Result,
                        val local:LocalLagVerifier.Check?,val pixels:LumaWitness.Check?)
    data class Report(val key:Key,val status:Status,val offsetMs:Int?,val scopedVideo:List<Span>,
                      val details:List<PerProbe>,val reasons:List<String>)
    private fun intersect(a:Span,b:Span):Span? {
        val l=max(a.startMs,b.startMs);val r=min(a.endExclusiveMs,b.endExclusiveMs)
        return if(r>l)Span(l,r) else null
    }
    private fun merge(s:List<Span>):List<Span>{
        val z=ArrayList<Span>()
        for(q in s.sortedBy{it.startMs}) {
            if(z.isNotEmpty()&&z.last().endExclusiveMs>=q.startMs){
                val p=z.removeAt(z.lastIndex);z.add(Span(p.startMs,max(p.endExclusiveMs,q.endExclusiveMs)))
            }else z.add(q)
        }
        return z
    }
    /** LocalLagVerifier partitions contiguous samples into disjoint time bins; adjacent supported
     * bins end/start at neighboring observed PTS. Bridge *only those* ordinary sample intervals,
     * capped at 150ms and with actual bracketing samples on both clocks no further apart than 150ms.
     * Raw/learned support and marker masks are intersected afterwards, never filled across gaps. */
    private fun mergeLocalBins(src:List<Span>,video:List<LumaWitness.Frame>,donor:List<LumaWitness.Frame>,offset:Int):List<Span>{
        fun covered(track:List<LumaWitness.Frame>,lo:Long,hi:Long):Boolean{
            val i=track.indexOfLast{it.ptsMs<=lo}
            if(i<0)return false
            var k=i
            while(track[k].ptsMs<hi){
                if(k>=track.lastIndex || track[k+1].ptsMs-track[k].ptsMs>150)return false
                k++
            }
            return true
        }
        val z=ArrayList<Span>()
        for(q in merge(src)){
            val prev=z.lastOrNull()
            if(prev!=null && q.startMs-prev.endExclusiveMs in 0L..150L &&
                covered(video,prev.endExclusiveMs-1,q.startMs) &&
                covered(donor,prev.endExclusiveMs-1+offset,q.startMs+offset)){
                z[z.lastIndex]=Span(prev.startMs,q.endExclusiveMs)
            }else z.add(q)
        }
        return z
    }
    private const val AUTO_INTERIOR_START_MS = 150_000L
    private const val REPEAT_SPAN_MS = 10_000L
    private const val REPEAT_SAMPLE_MS = 330L
    private const val REPEAT_SAMPLE_GAP_MS = 1_050L

    private data class TimedPicture(val ms: Long, val pattern: FloatArray)

    /**
     * Fail closed on a copied intro/recap visible in both probe windows, even at different
     * local positions and after a gain/brightness change. This is a veto, never positive
     * proof of story identity. Distinct changing content is needed to avoid counting stills.
     */
    private fun repeatsPicture(a: Probe, b: Probe, check: () -> Unit): Boolean {
        fun picture(probe: Probe): List<TimedPicture> {
            val result = mutableListOf<TimedPicture>()
            val region = probe.region.video
            for (frame in probe.video) {
                if (!region.contains(frame.ptsMs)) continue
                val at = frame.ptsMs - region.startMs
                if (result.lastOrNull()?.let { at - it.ms < REPEAT_SAMPLE_MS } == true) continue
                val w = frame.width
                val points = FloatArray(36)
                val left = w / 8
                val top = 5 * w / 32
                val width = 3 * w / 4
                val height = 18 * w / 32
                for (i in points.indices) {
                    var total = 0
                    var count = 0
                    for (y in top + (i / 6) * height / 6 until top + (i / 6 + 1) * height / 6) {
                        for (x in left + (i % 6) * width / 6 until left + (i % 6 + 1) * width / 6) {
                            total += frame.luma[y * w + x].toInt() and 255
                            count++
                        }
                    }
                    points[i] = total.toFloat() / count
                }
                val mean = points.average().toFloat()
                var energy = 0f
                for (i in points.indices) {
                    points[i] -= mean
                    energy += points[i] * points[i]
                }
                if (energy < 64f * points.size) continue
                val norm = sqrt(energy)
                for (i in points.indices) points[i] /= norm
                result += TimedPicture(at, points)
            }
            return result
        }
        fun similarity(x: TimedPicture, y: TimedPicture): Float {
            var dot = 0f
            for (i in x.pattern.indices) dot += x.pattern[i] * y.pattern[i]
            return dot
        }
        val first = picture(a)
        val second = picture(b)
        if (minOf(first.size, second.size) < 16) return false

        for (lag in -40_000L..40_000L step 200L) {
            check()
            var began = 0L
            var lastA = 0L
            var lastB = Long.MIN_VALUE
            var count = 0
            var changes = 0
            var distinct: TimedPicture? = null
            for (frame in first) {
                val target = frame.ms + lag
                val i = second.binarySearchBy(target, selector = TimedPicture::ms)
                val j = if (i >= 0) i else (-i - 1).coerceIn(0, second.lastIndex)
                val other = if (j > 0 && abs(second[j - 1].ms - target) < abs(second[j].ms - target)) second[j - 1]
                    else second[j]
                if (abs(other.ms - target) > 205 || other.ms <= lastB || similarity(frame, other) < 0.94f) continue
                if (count == 0 || frame.ms - lastA > REPEAT_SAMPLE_GAP_MS || other.ms - lastB > REPEAT_SAMPLE_GAP_MS) {
                    began = frame.ms
                    count = 0
                    changes = 0
                    distinct = frame
                }
                count++
                lastA = frame.ms
                lastB = other.ms
                val previous = distinct
                if (previous != null && similarity(frame, previous) < 0.90f) {
                    changes++
                    distinct = frame
                }
                if (frame.ms - began >= REPEAT_SPAN_MS && count >= 16 && changes >= 5) return true
            }
        }
        return false
    }

    /** No unbounded search: <=3 probes, <=500 frames/input/probe, ±8s shift. Cancellation checked
     * per encoding and between bounded match/veto stages; never publishes a cancelled result. */
    fun analyze(net:HikariSyncNet, request:Request, cancelled:()->Boolean={false}):Report{
        val evidence=ArrayList<PerProbe>();val scopes=ArrayList<Span>();val offsets=ArrayList<Int>()
        fun check(){if(Thread.currentThread().isInterrupted||cancelled())throw CancellationException("superseded")}
        fun stop(s:Status,why:String)=Report(request.key,s,null,emptyList(),evidence.toList(),listOf(why))
        check()
        val ps=request.probes.sortedBy{it.region.video.startMs}
        val automatic = ps.any { it.region.provenance == Provenance.AUTO_INTERIOR }
        if (automatic && (ps.size != 2 || ps.any {
                it.region.provenance != Provenance.AUTO_INTERIOR ||
                    it.region.video.startMs < 0L || it.region.donor.startMs < 0L
            } || ps.none {
                it.region.video.startMs >= AUTO_INTERIOR_START_MS && it.region.donor.startMs >= AUTO_INTERIOR_START_MS
            })) return stop(Status.INSUFFICIENT, "auto_requires_two_interior_story_ranges")
        if(ps.size<2 || ps.any{it.region.provenance==Provenance.UNKNOWN})return stop(Status.INSUFFICIENT,"missing_independent_story_evidence")
        if(ps.distinctBy{it.region.id}.size!=ps.size ||
           ps.zipWithNext().any{(a,b)->b.region.video.startMs-a.region.video.endExclusiveMs<10_000 ||
                                      b.region.donor.startMs-a.region.donor.endExclusiveMs<10_000})
            return stop(Status.INSUFFICIENT,"non_independent_or_reordered_story_ranges")
        if (automatic && repeatsPicture(ps[0], ps[1], ::check)) return stop(Status.AMBIGUOUS, "auto_repeated_story_content")
        val ws=HikariSyncNet.Workspace()
        fun embed(s:List<LumaWitness.Frame>)=s.map {f->
            check();val e=FloatArray(HikariSyncNet.D);net.encode(f.luma,f.width,f.height,e,ws)
            EmbeddingMatcher.Frame(f.ptsMs,e)
        }
        for(p in ps){
            check();val reg=p.region
            val v=p.video.filter{reg.video.contains(it.ptsMs)}
            val d=p.donor.filter{reg.donor.contains(it.ptsMs)}
            if(v.size<65||d.size<65)return stop(Status.INSUFFICIENT,"too_few_observed_frames:"+reg.id)
            val ve=embed(v);val de=embed(d);check()
            val m=EmbeddingMatcher.match(ve,de,nonOpVerified=true,maxLagMs=8000);check()
            val shift=m.offsetMs
            if(shift==null){evidence.add(PerProbe(reg.id,m,null,null))
                return stop(when(m.status){
                    EmbeddingMatcher.Status.DIFFERENT_EDIT->Status.DIFFERENT_EDIT
                    EmbeddingMatcher.Status.INSUFFICIENT->Status.INSUFFICIENT
                    else->Status.AMBIGUOUS
                },"learned_proposal_rejected:"+reg.id)}
            val local=LocalLagVerifier.verify(ve,de,shift);check()
            val pix=LumaWitness.verify(v,d,shift);check()
            evidence.add(PerProbe(reg.id,m,local,pix))
            if(local.verdict==LocalLagVerifier.Verdict.DIFFERENT_EDIT||pix.verdict==LumaWitness.Verdict.DIFFERENT_EDIT)
                return stop(Status.DIFFERENT_EDIT,"local_edit_or_drift:"+reg.id)
            val l=local.offsetMs;val r=pix.offsetMs
            if(local.verdict!=LocalLagVerifier.Verdict.VERIFIED_LOCAL || pix.verdict!=LumaWitness.Verdict.VERIFIED_LOCAL || l==null || r==null)
                return stop(if(local.verdict==LocalLagVerifier.Verdict.INSUFFICIENT||pix.verdict==LumaWitness.Verdict.INSUFFICIENT)
                    Status.INSUFFICIENT else Status.AMBIGUOUS,"witness_did_not_verify:"+reg.id)
            offsets.addAll(listOf(shift,l,r))
            if(offsets.maxOrNull()!!-offsets.minOrNull()!!>80)return stop(Status.DIFFERENT_EDIT,"lags_disagree_across_verified_probes")
            // No convex hull across gaps. Only the intersection of real support of all three
            // methods, both verified markers, actual donor extent translated by candidate +/-80ms.
            val safeDonor=Span(max(reg.donor.startMs,d.first().ptsMs)-shift+80,
                                min(reg.donor.endExclusiveMs,d.last().ptsMs+1)-shift-80)
            var si=merge(m.support.map{Span(it.videoFirst,it.videoLast+1)}).mapNotNull{intersect(it,reg.video)}.mapNotNull{intersect(it,safeDonor)}
            val ls=mergeLocalBins(local.support.filter{it.lastPtsMs>=it.firstPtsMs}.map{Span(it.firstPtsMs,it.lastPtsMs+1)},v,d,shift)
            val rs=merge(pix.support.filter{it.lastPtsMs>=it.firstPtsMs}.map{Span(it.firstPtsMs,it.lastPtsMs+1)})
            si=merge(si.flatMap {a->ls.mapNotNull{b->intersect(a,b)}})
            si=merge(si.flatMap {a->rs.mapNotNull{b->intersect(a,b)}}).filter{it.endExclusiveMs-it.startMs>=500}
            if(si.isEmpty())return stop(Status.INSUFFICIENT,"no_joint_observed_lease_span:"+reg.id)
            scopes.addAll(si)
        }
        check()
        val sorted=offsets.sorted();val n=sorted.size;val estimate=if(n%2==1)sorted[n/2] else Math.round((sorted[n/2-1]+sorted[n/2])/2.0).toInt()
        return Report(request.key,Status.CONFIRMED_LOCAL_SCOPE,estimate,merge(scopes),evidence.toList(),emptyList())
    }
}
