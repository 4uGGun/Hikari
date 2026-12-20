package hikari.syncnet

import kotlin.math.*

/** Independent deterministic luma evidence for a LEARNED proposal, never a stand-alone
 * identity test. Experimental authorization only in actual sampled story spans.
 * Uncertainty is a phase/split diagnostic. It is not a calibrated probability. */
object V3QualityGate {
    enum class Verdict { VERIFIED_LOCAL, DIFFERENT_EDIT, AMBIGUOUS, INSUFFICIENT }
    enum class FrameSource { TARGET, DONOR }
    /** PTS in this verifier's inputs; a Wide caller must undo its donor-clock centering. */
    data class FrameDisagreement(
        val source:FrameSource,val targetPtsMs:Long,val sourcePtsMs:Long,val requestedOppositePtsMs:Long,
        val proposalMs:Int,val cost:Double,val threshold:Double,
    )
    data class Check(val verdict:Verdict,val reason:String,val offsetMs:Int?=null,
        val startMs:Long=0,val endExclusiveMs:Long=0,val diagnostics:String="",
        val frameDisagreement:FrameDisagreement?=null,val disagreeingRows:Int=0)
    private const val N=8
    private const val K=N*N
    private const val STEP=10
    private const val R=30
    private const val C=2*R+1
    private data class Geometry(val scale:Double,val dx:Double,val dy:Double)
    private data class F(val t:Long,val f:FloatArray)
    private data class Row(val t:Long,val sourcePtsMs:Long,val oppositePtsMs:Long,val c:DoubleArray,val minNear:Double,val motionFloor:Double)
    private data class Fit(val lag:Int,val width:Int,val contrast:Double,val shard:Int,val cost:Double){
        fun informative()=contrast>.0015 && width<=135 && shard<=90
    }
    private fun med(x:List<Double>):Double {if(x.isEmpty())return Double.NaN;val a=x.sorted();return (a[a.size/2]+a[(a.size-1)/2])*.5}
    private fun medI(x:List<Int>):Int=med(x.map{it.toDouble()}).roundToInt()
    private fun rank(x:List<Double>,p:Double)=x.sorted()[(p*(x.size-1)).roundToInt().coerceIn(0,x.lastIndex)]
    private fun bad(v:Verdict,r:String,debug:String="")=Check(v,r,diagnostics=debug)
    private fun valid(s:List<LumaWitness.Frame>):Boolean=s.size in 65..500 && s.all{
        it.width in listOf(32,64)&&it.height==it.width&&it.luma.size==it.width*it.height&&it.ptsMs in -1000000000L..1000000000L}&&
        s.zipWithNext().all{(a,b)->b.ptsMs>a.ptsMs}&&s.last().ptsMs-s.first().ptsMs<=48_000
    // Fixed geometry once per independently observed window. Low-pass samples on the central
    // 72% suppress letterboxes/subs; coarse global crop correction never warps time.
    private class MapXY(val idx:IntArray,val w:FloatArray)
    private fun map(n:Int,g:Geometry):MapXY{
        val ii=IntArray(K*16);val ww=FloatArray(K*16)
        for(y in 0 until N)for(x in 0 until N)for(sy in 0..1)for(sx in 0..1){
            val u=(.5+g.dx+g.scale*((x+(sx+.5)/2)/N-.5)*.72)*n-.5
            val v=(.5+g.dy+g.scale*((y+(sy+.5)/2)/N-.5)*.72)*n-.5
            val a=floor(u).toInt().coerceIn(0,n-2);val b=floor(v).toInt().coerceIn(0,n-2)
            val h=(u-a).coerceIn(0.0,1.0);val k=(v-b).coerceIn(0.0,1.0);val j=((y*N+x)*4+sy*2+sx)*4
            ii[j]=b*n+a;ii[j+1]=ii[j]+1;ii[j+2]=ii[j]+n;ii[j+3]=ii[j+2]+1
            ww[j]=((1-h)*(1-k)*.25).toFloat();ww[j+1]=(h*(1-k)*.25).toFloat()
            ww[j+2]=((1-h)*k*.25).toFloat();ww[j+3]=(h*k*.25).toFloat()
        }
        return MapXY(ii,ww)
    }
    private fun feat(fr:LumaWitness.Frame,m:MapXY):F{
        val z=FloatArray(K);var s=0.0;var ss=0.0
        for(i in 0 until K){var v=0f;for(j in (16*i) until (16*i+16))v+=(fr.luma[m.idx[j]].toInt() and 255)*m.w[j];z[i]=v;s+=v;ss+=v*v}
        val avg=(s/K).toFloat();val norm=(1/sqrt(max(7.0*7*K,ss-s*s/K))).toFloat()
        for(i in z.indices)z[i]=(z[i]-avg)*norm
        return F(fr.ptsMs,z)
    }
    private fun dist(x:F,y:F):Double{var s=0.0;for(i in 0 until K){val d=(x.f[i]-y.f[i]).toDouble();s+=d*d};return s*.5}
    private fun lower(ts:LongArray,v:Long):Int{var l=0;var r=ts.size;while(l<r){val m=(l+r) ushr 1;if(ts[m]<v)l=m+1 else r=m};return l}
    private fun describe(s:List<LumaWitness.Frame>,g:Geometry):List<F>{
        val m32=map(32,g);val m64=map(64,g);return s.map{feat(it,if(it.width==32)m32 else m64)}
    }
    private val id=Geometry(1.0,.0,.0)
    private fun choose(x:List<F>,raw:List<LumaWitness.Frame>,prop:Int):Geometry{
        val times=LongArray(raw.size){raw[it].ptsMs}
        val ps=(2 until x.size-2 step max(1,x.size/32)).mapNotNull{j->
            val t=x[j].t+prop;val k=lower(times,t);if(k<=0||k>=raw.size)null else j to if(t-times[k-1]<=times[k]-t) k-1 else k}
        if(ps.size<10)return id
        val maps=mutableMapOf<Pair<Int,Geometry>,MapXY>()
        fun test(g:Geometry)=med(ps.map{(a,b)->val n=raw[b].width;dist(x[a],feat(raw[b],maps.getOrPut(n to g){map(n,g)}))})
        var best=id;var cost=test(best)
        if(cost>.004){
            // Search scale then translation, not a per-frame free alignment.
            for(s in doubleArrayOf(.86,.93,1.07,1.15)){val g=Geometry(s,.0,.0);val c=test(g);if(c<cost*.975){cost=c;best=g}}
            val g0=best
            for(dx in doubleArrayOf(-.026,.0,.026))for(dy in doubleArrayOf(-.026,.0,.026)){
                val g=Geometry(g0.scale,dx,dy);val c=test(g);if(c<cost*.975){cost=c;best=g}
            }
        }
        return best
    }
    // Evaluate sub-sample temporal warps by interpolating squared Euclidean distances exactly.
    // Robust neighborhood score uses observed nearest before/after any cut and not virtual frames.
    private fun rows(a:List<F>,b:List<F>,p:Int,sign:Int,lo:Long,hi:Long,cad:Double,checkpoint:()->Unit):List<Row>{
        val bt=LongArray(b.size){b[it].t};val adj=DoubleArray(b.size-1){dist(b[it],b[it+1])}
        val ret=ArrayList<Row>(a.size)
        for(f in a){
            checkpoint();val tv=if(sign>0) f.t else f.t-p
            if(tv<lo||tv>=hi)continue
            val mid=f.t+sign*p;val l=max(0,lower(bt,mid-R*STEP)-1);val h=min(b.size-1,lower(bt,mid+R*STEP))
            if(l>=h)continue
            val d=DoubleArray(h-l+1){dist(f,b[l+it])};var near=Double.POSITIVE_INFINITY
            val rad=(cad*.90+55).roundToInt().coerceIn(65,195)
            for(j in l..h)if(abs(bt[j]-mid)<=rad)near=min(near,d[j-l])
            var j=l;val c=DoubleArray(C)
            for(i in 0 until C){val t=mid+(i-R)*STEP
                while(j+1<h && bt[j+1]<t)j++
                val v=((t-bt[j]).toDouble()/(bt[j+1]-bt[j])).coerceIn(0.0,1.0)
                c[if(sign>0)i else C-1-i]=max(0.0,(1-v)*d[j-l]+v*d[j-l+1]-v*(1-v)*adj[j]).coerceAtMost(1.5)
            }
            if(near.isFinite()){
                val jj=lower(bt,mid).coerceIn(1,b.lastIndex)
                val adjacent=listOfNotNull(adj.getOrNull(jj-2),adj.getOrNull(jj-1),adj.getOrNull(jj)).sorted()
                val motion=adjacent[adjacent.size/2]
                ret+=Row(tv,f.t,mid,c,near,motion)
            }
        }
        return ret
    }
    private fun fit(rows:List<Row>,lo:Long):Fit{
        val sums=Array(2){DoubleArray(C)};val n=IntArray(2)
        for(r in rows){val k=(((r.t-lo)/550)%2).toInt();n[k]++;for(j in 0 until C)sums[k][j]+=r.c[j]}
        if(n.minOrNull()!!<2)return Fit(0,300,0.0,600,2.0)
        val c=DoubleArray(C){(sums[0][it]+sums[1][it])/rows.size}
        val win=c.indices.minBy{c[it]};val lag=(win-R)*STEP
        val far=c.indices.filter{abs(it-win)>=15}.minOf{c[it]};val contrast=far-c[win]
        val thr=c[win]+max(.00006,max(contrast*.12,c[win]*.021))
        var l=win;var h=win;while(l>0&&c[l-1]<=thr)l--;while(h+1<C&&c[h+1]<=thr)h++
        return Fit(lag, max(win-l,h-win)*STEP,contrast,abs(sums[0].indices.minBy{sums[0][it]}-sums[1].indices.minBy{sums[1][it]})*STEP,c[win])
    }
    data class Cut(val index:Int,val lo:Long,val hi:Long,val m:Double)
    private fun edges(a:List<F>):List<Cut>{
        val d=a.zipWithNext().map{(x,y)->dist(x,y)};val threshold=max(.21,med(d)*10)
        return d.indices.filter{d[it]>=threshold&&(it==0||d[it]>=d[it-1])&&(it+1==d.size||d[it]>d[it+1])}.map{Cut(it,a[it].t,a[it+1].t,d[it])}
    }
    fun verify(video:List<LumaWitness.Frame>,donor:List<LumaWitness.Frame>,proposalMs:Int,checkpoint:()->Unit={}):Check{
        if(abs(proposalMs.toLong())>8000||!valid(video)||!valid(donor))return bad(Verdict.INSUFFICIENT,"input")
        val low=max(video.first().ptsMs,donor.first().ptsMs-proposalMs)
        val high=min(video.last().ptsMs,donor.last().ptsMs-proposalMs)
        if(high-low<12_000)return bad(Verdict.INSUFFICIENT,"short_overlap")
        for((s,sh) in listOf(video to 0,donor to proposalMs))
            if(s.zipWithNext().any{(a,b)->a.ptsMs-sh<high && b.ptsMs-sh>low && b.ptsMs-a.ptsMs>285})return bad(Verdict.INSUFFICIENT,"missing_sample_span")
        val cad=med((video.zipWithNext()+donor.zipWithNext()).map{(a,b)->(b.ptsMs-a.ptsMs).toDouble()})
        val x=describe(video,id);val g=choose(x,donor,proposalMs);val y=describe(donor,g)
        val lo=low+480;val hi=high-480
        val left=rows(x,y,proposalMs,1,lo,hi,cad,checkpoint);val right=rows(y,x,proposalMs,-1,lo,hi,cad,checkpoint)
        if(min(left.size,right.size)<60)return bad(Verdict.INSUFFICIENT,"few_rows")
        // A valid shared transition needs matching images on BOTH sides: do not infer a
        // change point merely because two arbitrary large movements occurred close in time.
        val qcuts=edges(y)
        val cutPairs=edges(x).filter{it.hi in lo until hi}.mapNotNull{a->
            val t=(a.lo+a.hi)/2+proposalMs
            val bl=qcuts.filter{abs((it.lo+it.hi)/2-t)<=310&&it.m/a.m in .36..2.8}
            if(bl.size!=1)null else {val b=bl[0]
                fun bestSide(k:Int,j:Int,step:Int):Double{
                    var h=Double.POSITIVE_INFINITY
                    for(dv in 0..1)for(dd in 0..1){val u=x.getOrNull(k+dv*step);val v=y.getOrNull(j+dd*step)
                        if(u!=null&&v!=null)h=min(h,dist(u,v))}
                    return h
                }
                if(bestSide(a.index,b.index,-1)<.23 && bestSide(a.index+1,b.index+1,1)<.23) a to b else null
            }
        }
        // A locally foreign single observed picture may be enough evidence to refuse. Compare
        // both directions in true raw pixels, not only a temporally trimmed average.
        var firstDisagreement:FrameDisagreement?=null
        var disagreeingRows=0
        for((source,sr) in listOf(FrameSource.TARGET to left,FrameSource.DONOR to right)){
            val costs=sr.map{it.minNear};val m=med(costs);val mad=med(costs.map{abs(it-m)})
            if(m>.15||rank(costs,.9)>.28)return bad(Verdict.AMBIGUOUS,"cross_source_appearance")
            for(i in sr.indices){if(i%16==0)checkpoint()
                // Local spatial distortion level excludes the frame itself and its close neighbours.
                val hood=sr.subList(max(0,i-15),min(sr.size,i+16)).map{it.minNear}
                val loc=med(hood);val tau=max(.065,max(m+max(.032,14*mad),loc*4.5+.028))+min(.21,sr[i].motionFloor*.81)
                if(costs[i]>tau){
                    // Near a corroborated two-sided shot boundary a sampling-phase mismatch is
                    // plausible; still refuse gross discord, and never forgive an unmatched flash.
                    val phasePlausible=costs[i]<min(.20,tau*2.2)&&cutPairs.any{(a,b)->
                        val from=min(a.lo,b.lo-proposalMs)-ceil(cad*.5).toLong()
                        val through=max(a.hi,b.hi-proposalMs)+ceil(cad*.5).toLong()
                        sr[i].t in from..through
                    }
                    if(!phasePlausible){
                        val row=sr[i]
                        disagreeingRows++
                        if(firstDisagreement==null)firstDisagreement=FrameDisagreement(
                            source,row.t,row.sourcePtsMs,row.oppositePtsMs,proposalMs,costs[i],tau)
                    }
                }
            }
        }
        firstDisagreement?.let{q->
            return Check(Verdict.AMBIGUOUS,"one_observed_frame_disagrees",
                diagnostics="t=${q.targetPtsMs},dist=${q.cost},tau=${q.threshold},rows=$disagreeingRows",
                frameDisagreement=q,disagreeingRows=disagreeingRows)
        }
        val all=(left+right).sortedBy{it.t};val global=fit(all,lo)
        // Interval-censored cut times: if interpolation blurs a hard cut, allow the entire
        // pair of actual decoder timestamps that bracket it instead of treating its phase as exact.
        val bounds=cutPairs.map{(a,b)->(b.lo-a.hi-15).toInt() to (b.hi-a.lo+15).toInt()}
        var cLo=Int.MIN_VALUE;var cHi=Int.MAX_VALUE
        if(bounds.size>=3){cLo=bounds.maxOf{it.first};cHi=bounds.minOf{it.second}
            if(cLo>cHi+15)return bad(Verdict.DIFFERENT_EDIT,"incompatible_observed_cut_intervals","$cLo..$cHi")}
        if(!global.informative() && !(bounds.size>=3 && cHi-cLo in 0..155))
            return bad(Verdict.AMBIGUOUS,"no_precise_timing_witness","contrast=${global.contrast},width=${global.width},cuts=${bounds.size}")
        var d=proposalMs+global.lag
        if(cLo<=cHi&&bounds.size>=3)d=d.coerceIn(cLo,cHi)
        if(abs(d-proposalMs)>max(80.0,cad*.8))return bad(Verdict.AMBIGUOUS,"network_pixel_disagreement")
        val h0=fit(all.filter{it.t<(lo+hi)/2},lo);val h1=fit(all.filter{it.t>=(lo+hi)/2},lo)
        fun uncertainty(a:Fit)=min(110,max(cad*.26,max(a.shard*.63,a.width*.40)).roundToInt())
        // No false precision: poor local profiles abstain; only sharp and mutually inconsistent
        // fits veto as an observed change. Separately require agreeing distant story regions.
        if(h0.informative()&&h1.informative()&&abs(h0.lag-h1.lag)>max(40,uncertainty(h0)+uncertainty(h1)))
            return bad(Verdict.DIFFERENT_EDIT,"early_late_lags","h0=$h0,h1=$h1")
        val nb=((hi-lo)/4300).toInt().coerceIn(3,10)
        val local=(0 until nb).map{k->fit(all.filter{(it.t-lo)*nb/(hi-lo)==k.toLong()},lo)}
        val inf=local.filter{it.informative()}
        if(inf.size<2 && bounds.size<3)return bad(Verdict.AMBIGUOUS,"uninformative_local_windows")
        for(i in inf.indices)for(j in i+1 until inf.size){
            val a=inf[i];val b=inf[j]
            if(abs(a.lag-b.lag)>max(90,uncertainty(a)+uncertainty(b)+20))return bad(Verdict.AMBIGUOUS,"window_lag_conflict","l=${local.map{it.lag}}")
        }
        val debug="cad=${cad.roundToInt()},cut=${bounds.size},g=${global.lag},w=${global.width},local=${local.map{it.lag}},geo=$g"
        return Check(Verdict.VERIFIED_LOCAL,"dual_direction_luma",d,lo,hi,debug)
    }
    fun combine(checks:List<Check>,proposals:List<Int>):Int?{
        if(checks.size !in 2..3||proposals.size!=checks.size||checks.any{it.verdict!=Verdict.VERIFIED_LOCAL||it.offsetMs==null})return null
        val q=checks.map{it.offsetMs!!}
        if(q.maxOrNull()!!-q.minOrNull()!!>40 || proposals.maxOrNull()!!-proposals.minOrNull()!!>65)return null
        return medI(q+proposals)
    }
}
