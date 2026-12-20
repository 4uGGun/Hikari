package hikari.syncnet

import java.util.concurrent.CancellationException
import kotlin.math.*

/** Bounded visual WIDE-LAG DISCOVERY, never evidence to write a player offset.
 * Encoded descriptors are unit L2 / 64-D. All input/source/result clocks are real, global PTS.
 * Distinct input windows must already be selected by the caller; this code cannot establish
 * episode identity or story provenance. Holes are not bridged, and insufficient search
 * coverage does not count as evidence that an unobserved alternative is absent. */
object WideCoarse {
    data class View(val id:String,val target:List<LumaWitness.Frame>,val donor:List<LumaWitness.Frame>)
    data class Span(val id:String,val v0:Long,val v1:Long,val d0:Long,val d1:Long,val n:Int)
    data class Hit(val offsetMs:Int,val score:Double,val support:List<Span>)
    data class Result(
        val best:Hit?, val runner:Hit?, val reason:String, val estimates:List<Hit>,
        /** Distinct, two-scene hypotheses, never offsets to apply. Reacquire fresh fine pixels. */
        val candidates:List<Hit> = emptyList(),
        val conflictingScenes:Boolean = false,
        val unresolvedCompetition:Boolean = false,
    )
    private const val MIN_MODE_GAP_MS=1400
    private const val MAX_FINE_CANDIDATES=3
    private const val GRID=200
    private const val LAG_STEP=160
    private const val MAX_HOLE=780L
    private const val EPS=-9.0
    private data class Seq(val t:LongArray,val x:FloatArray,val hp:FloatArray,val strength:FloatArray)
    private data class Mat(val id:String,val a:Seq,val b:Seq,val sim:FloatArray)
    private fun dot(x:FloatArray,ix:Int,y:FloatArray,iy:Int):Float {
        var a=0f;var b=0f;var c=0f;var d=0f;var i=0
        while(i<64){a+=x[ix+i]*y[iy+i];b+=x[ix+i+1]*y[iy+i+1];c+=x[ix+i+2]*y[iy+i+2];d+=x[ix+i+3]*y[iy+i+3];i+=4}
        return (a+b)+(c+d)
    }
    private fun valid(s:List<LumaWitness.Frame>,cap:Int,span:Long):Boolean {
        if(s.size !in 18..cap) return false
        var prev=-1_000_000_001L
        for(f in s){if(f.ptsMs !in -1_000_000_000L..1_000_000_000L || f.ptsMs<=prev || (f.width!=32 && f.width!=64)||f.height!=f.width||f.luma.size!=f.width*f.height)return false;prev=f.ptsMs}
        return s.last().ptsMs-s.first().ptsMs<=span
    }
    // The ~760 ms motion descriptor must not connect different observed segments.
    // Called with sorted actual PTS of the occupied bins, never the requested capture grid.
    internal fun motionAnchors(t:LongArray):IntArray {
        val anchors=IntArray(t.size){-1}
        var q=0
        for(i in 1 until t.size){
            if(t[i]-t[i-1]>MAX_HOLE){q=i;continue}
            val goal=t[i]-760
            while(q+1<i && abs(t[q+1]-goal)<abs(t[q]-goal))q++
            if(t[i]-t[q] in 380..1180L)anchors[i]=q
        }
        return anchors
    }
    // One observed frame nearest each occupied absolute-time bin's centre; no synthetic image.
    private fun encode(s:List<LumaWitness.Frame>,e:V3Evidence.Encoder,check:()->Unit):Seq? {
        val f=ArrayList<LumaWitness.Frame>();var j=0
        while(j<s.size){val k=Math.floorDiv(s[j].ptsMs,GRID.toLong());val mid=k*GRID+GRID/2;var i=j++;while(j<s.size && Math.floorDiv(s[j].ptsMs,GRID.toLong())==k){if(abs(s[j].ptsMs-mid)<abs(s[i].ptsMs-mid))i=j;j++};f+=s[i]}
        val n=f.size;val x=FloatArray(n*64);val out=FloatArray(64);val hp=FloatArray(n*64);val strength=FloatArray(n);val t=LongArray(n){f[it].ptsMs};val anchors=motionAnchors(t)
        for(i in 0 until n){check();e.encode(f[i],out);val dst=i*64;val ss=dot(out,0,out,0);if(!ss.isFinite() || ss<.8 || ss>1.2)return null;out.copyInto(x,dst)
            val q=anchors[i];if(q<0)continue
            val last=q*64;var v=0f;for(z in 0..63){val d=x[dst+z]-x[last+z];hp[dst+z]=d;v+=d*d}
            if(v<.0001f)continue;val r=sqrt(v);strength[i]=r;for(z in 0..63)hp[dst+z]/=r
        }
        return Seq(t,x,hp,strength)
    }
    private fun matrix(id:String,a:Seq,b:Seq,check:()->Unit):Mat {
        val n=a.t.size;val m=b.t.size;val sim=FloatArray(n*m)
        for(i in 0 until n){check();val ii=i*64
            for(j in 0 until m){val jj=j*64;val level=dot(a.x,ii,b.x,jj);val motion=if(a.strength[i]>=.12f && b.strength[j]>=.12f) dot(a.hp,ii,b.hp,jj) else level
                sim[i*m+j]=level*.86f+motion*.14f
            }}
        return Mat(id,a,b,sim)
    }
    private class Thirds {
        private val expected=IntArray(3)
        private val matched=IntArray(3)
        private val weighted=DoubleArray(3)
        private val weight=DoubleArray(3)
        fun need(i:Int){expected[i]++}
        fun add(i:Int,s:Double,w:Double){matched[i]++;weighted[i]+=s*w;weight[i]+=w}
        fun sustained()=expected.indices.all { i->
            expected[i]>=4 && matched[i]*100>=expected[i]*65 &&
                weight[i]>0.0 && weighted[i]/weight[i]>=.53
        }
    }

    /** Matched-row span, count, and score; optionally insist on coverage and content throughout. */
    private fun score(m:Mat,lag:Int,out:MutableList<Span>?=null,thirds:Thirds?=null):Double {
        val t=m.a.t;val d=m.b.t;val cols=d.size;var j=0
        // Single binary seek, then linear forward walk in actual presentation timestamps.
        var lo=0;var hi=cols;val first=t[0]+lag
        while(lo<hi){val k=(lo+hi) ushr 1;if(d[k]<first)lo=k+1 else hi=k};j=lo
        var n=0;var moving=0;var weighted=0.0;var weights=0.0;var firstI=-1;var lastI=-1;var groupStart=-1;var groupLast=-2;var gD0=0L;var gD1=0L;var gN=0
        fun emit(){if(out!=null && groupStart>=0)out+=Span(m.id,t[groupStart],t[groupLast]+1,gD0,gD1+1,gN)}
        val fs=t.first();val duration=t.last()-fs+1L
        for(i in t.indices){val u=t[i]+lag;while(j<cols && d[j]<u)j++
            val part=if(thirds==null)0 else ((t[i]-fs)*3/duration).toInt().also{thirds.need(it)}
            if(j==cols || (j==0 && d[0]!=u))continue
            val k=if(d[j]==u)j else j-1;val gap=d[j]-d[k];if(gap>MAX_HOLE)continue
            val fraction=if(gap==0L)0.0 else (u-d[k]).toDouble()/gap
            val off=i*cols;val val0=m.sim[off+k]+fraction*(m.sim[off+j]-m.sim[off+k]);val w=if(m.a.strength[i]>.12f)1.0 else .60
            thirds?.add(part,val0,w)
            weighted+=w*val0;weights+=w;n++;if(m.a.strength[i]>.12f)moving++
            if(firstI<0)firstI=i;lastI=i;if(out!=null){if(i!=groupLast+1 || (groupStart>=0 && d[k]-gD1>MAX_HOLE)){emit();groupStart=i;gD0=d[k];gN=0};groupLast=i;gD1=d[j];gN++}
        }
        if(n<max(12,(t.size*.72).toInt()) || moving<max(5,n/12) || firstI<0 || t[lastI]-t[firstI]<7000)return EPS
        emit()
        return weighted/weights - .12*(1.0-n.toDouble()/t.size)
    }
    private fun combined(m:List<Mat>,d:Int):Double {var sum=0.0;var low=2.0;for(x in m){val s=score(x,d);if(s==EPS)return EPS;sum+=s;low=min(low,s)};return .60*low+.40*sum/m.size}
    private fun hit(m:List<Mat>,d:Int):Hit {val xs=ArrayList<Span>(m.size);for(x in m)score(x,d,xs);return Hit(d,combined(m,d),xs)}
    private data class Field(val peaks:List<Hit>,val coverage:Double) {
        val main:Hit? get()=peaks.firstOrNull()
        val alt:Hit? get()=peaks.getOrNull(1)
    }
    private fun sweep(m:List<Mat>,r:Int,check:()->Unit):Field {
        val grid=(0..(2*r+LAG_STEP-1)/LAG_STEP).map{min(r,-r+it*LAG_STEP)}
        val s=DoubleArray(grid.size){check();combined(m,grid[it])}
        val valid=s.count{it!=EPS};if(valid==0)return Field(emptyList(),0.0)
        val peaks=s.indices.filter{ s[it]!=EPS && (it==0 || s[it]>=s[it-1]) && (it==s.lastIndex || s[it]>=s[it+1]) }.sortedByDescending{s[it]}
        val bests=ArrayList<Hit>();for(k in peaks){check();val dc=grid[k];if(bests.any{abs(it.offsetMs-dc)<MIN_MODE_GAP_MS})continue
            var off=dc;var v=s[k];val start=max(-r,dc-LAG_STEP);val end=min(r,dc+LAG_STEP)
            for(d in start..end step 10){val t=combined(m,d);if(t>v){off=d;v=t}}
            if(bests.all{abs(it.offsetMs-off)>=MIN_MODE_GAP_MS})bests+=hit(m,off)
            if(bests.size>=12)break
        }
        return Field(bests.sortedByDescending{it.score},valid.toDouble()/grid.size)
    }
    private fun sustained(m:Mat,offset:Int):Boolean {
        val parts=Thirds()
        return score(m,offset,thirds=parts)>=.65 && parts.sustained()
    }

    /** Peaks have to be distinguishable from a flat ridge of nearly identical lag scores.
     * Ignore a shoulder outside the configured range, never label an unobserved one a trough. */
    private fun hasShoulders(m:Mat,offset:Int,maxLagMs:Int):Boolean {
        val at=score(m,offset)
        val sides=listOf(offset-700,offset+700).filter{it in -maxLagMs..maxLagMs}
            .map{score(m,it)}.filter{it!=EPS}
        return sides.isNotEmpty() && at-sides.max()>=.0175
    }

    /** Legacy [Result.best] is diagnostic. Only [Result.candidates] may be sent to independent
     * dense verification, including when two distinct hypotheses fit both scenes. Neither is
     * evidence of an episode ID, an edit map, nor permission to change audio. */
    fun search(enc:V3Evidence.Encoder,views:List<View>,maxLagMs:Int=60000,cancelled:()->Boolean={false}):Result =
        searchImpl(enc,views,maxLagMs,false,cancelled)

    /** Debug discovery. Scene-local peaks are allowed to schedule fresh fine observations even
     * when they do not have a sharp joint maximum at the exact same coarse lag. Never an apply. */
    fun discoverForLearned(enc:V3Evidence.Encoder,views:List<View>,maxLagMs:Int=60000,cancelled:()->Boolean={false}):Result =
        searchImpl(enc,views,maxLagMs,true,cancelled)

    private fun searchImpl(enc:V3Evidence.Encoder,views:List<View>,maxLagMs:Int,pairedSeeds:Boolean,
        cancelled:()->Boolean):Result {
        fun empty(s:String)=Result(null,null,s,emptyList())
        fun check(){if(cancelled()||Thread.currentThread().isInterrupted)throw CancellationException("stale_wide_search")}
        check();if(maxLagMs !in 1..90000 || views.size !in 2..3 || views.any{it.id.isEmpty()}||views.map{it.id}.distinct().size!=views.size)return empty("invalid_views_or_range")
        val mats=ArrayList<Mat>();var last=Long.MIN_VALUE
        for(v in views.sortedBy{it.target.firstOrNull()?.ptsMs?:Long.MIN_VALUE}){check();if(!valid(v.target,500,48000L)||!valid(v.donor,2000,235000L)) return empty("missing_or_invalid_pts")
            if(last!=Long.MIN_VALUE && v.target.first().ptsMs-last<10000L)return empty("non_independent_targets");last=v.target.last().ptsMs
            val a=encode(v.target,enc,::check)?:return empty("invalid_embedding");val b=encode(v.donor,enc,::check)?:return empty("invalid_embedding")
            if(a.t.size<18||b.t.size<18||a.t.zipWithNextTooFar()||a.t.last()-a.t.first()<8000L)return empty("insufficient_target_coverage")
            mats+=matrix(v.id,a,b,::check)
        }
        val own=mats.map{sweep(listOf(it),maxLagMs,::check)}
        val all=sweep(mats,maxLagMs,::check)
        val est=own.mapNotNull{it.main}
        val strongByScene=mats.indices.mapNotNull { i->
            val local=own[i];val h=local.main?:return@mapNotNull null
            val alt=local.alt
            h.takeIf{sustained(mats[i],it.offsetMs) && hasShoulders(mats[i],it.offsetMs,maxLagMs) &&
                (alt==null || it.score-alt.score>=.045)}
        }
        val disagree=strongByScene.indices.any { i->
            strongByScene.drop(i+1).any{abs(it.offsetMs-strongByScene[i].offsetMs)>=MIN_MODE_GAP_MS}
        }
        // A 400 ms sparse reader is not a precise arbiter of 1,500 ms agreement. When
        // both scenes independently have a strong unique mode, centre the two real peaks
        // only for acquisition (±1,200 ms available per fine donor window). Keep a small
        // grid allowance; fine uses the exact inclusive 1,500 ms threshold on actual PTS.
        val paired = if (pairedSeeds && mats.size==2 && strongByScene.size==2 &&
                own.all{it.coverage>=.80} && all.coverage>=.80 &&
                abs(strongByScene[0].offsetMs-strongByScene[1].offsetMs)<=1_500+2*GRID*2) {
            val center=Math.round(strongByScene.map{it.offsetMs}.average()).toInt()
            Hit(center,strongByScene.minOf{it.score},strongByScene.flatMap{it.support})
        } else null
        fun done(s:String, candidates:List<Hit> = emptyList(), conflict:Boolean = false, unresolved:Boolean = false):Result {
            if(paired==null)return Result(all.main,all.alt,s,est,candidates,conflict,unresolved)
            // Do not suppress real alternatives. A coarse-only unresolved result is not
            // allowed to displace two strong independent modes before fine actually runs.
            val alternatives=candidates.filter{abs(it.offsetMs-paired.offsetMs)>=MIN_MODE_GAP_MS}
            val seeds=(listOf(paired)+alternatives).take(MAX_FINE_CANDIDATES)
            return Result(all.main,all.alt,"paired_scene_proposal",est,seeds,false,
                alternatives.size+1>MAX_FINE_CANDIDATES || (candidates.isNotEmpty() && unresolved))
        }
        val p=all.main?:return done("insufficient_common_coverage",conflict=disagree)
        if(all.coverage<.80)return done("incomplete_wide_corridor",conflict=disagree)
        if(p.score<.65)return done("weak_similarity",conflict=disagree)

        val jointlySupported=all.peaks.filter { h->
            check()
            h.score>=p.score-.075 && mats.indices.all { i->
                val localWinner=own[i].main
                localWinner!=null && localWinner.score-score(mats[i],h.offsetMs)<=.090 &&
                    sustained(mats[i],h.offsetMs) && hasShoulders(mats[i],h.offsetMs,maxLagMs)
            }
        }
        if(jointlySupported.size>=2)return done("plausible_alternatives",
            jointlySupported.take(MAX_FINE_CANDIDATES),unresolved=jointlySupported.size>MAX_FINE_CANDIDATES)
        // Keep the established uniqueness checks; a candidate that only fits one scene must
        // never appear in the chooser, and a weak competing explanation must not authorize audio.
        val alt=all.alt
        if(alt!=null && p.score-alt.score<.040)
            return done("ambiguous_competing_lag",unresolved=true)
        if(jointlySupported.singleOrNull()==p)return done("proposal_only",listOf(p))
        if(own.any{f->f.main?.let{x->f.alt?.let{x.score-it.score<.018}}==true})
            return done("ambiguous_competing_lag",unresolved=true)
        if(est.size!=mats.size || mats.any{!sustained(it,p.offsetMs)})
            return done("weak_similarity",conflict=disagree)
        if(est.any{abs(it.offsetMs-p.offsetMs)>650})
            return done("inconsistent_probe_lags",conflict=disagree,unresolved=!disagree)
        return done("proposal_only",listOf(p))
    }
    private fun LongArray.zipWithNextTooFar():Boolean{for(i in 1 until size)if(this[i]-this[i-1]>MAX_HOLE)return true;return false}
}
