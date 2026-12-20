package hikari.syncnet

import kotlin.math.*

/** Reference CPU matcher. All time arithmetic is on the decoder's PTS grid.
 * Not a release gate: output is never authorization to modify ExoPlayer. */
object EmbeddingMatcher {
    data class Frame(val ptsMs: Long, val embedding: FloatArray)
    enum class Status { SINGLE_IN_OBSERVED_WINDOWS, DIFFERENT_EDIT, AMBIGUOUS, INSUFFICIENT }
    data class Candidate(val offsetMs:Int,val score:Double)
    data class PairPTS(val videoPtsMs:Long,val donorPtsMs:Long,val localScore:Double)
    data class Support(val videoFirst:Long,val videoLast:Long,val predictedDonorFirst:Long,val predictedDonorLast:Long,val gridCount:Int)
    data class Block(val start:Long,val stopExclusive:Long,val score:Double,val observations:Int,val coverage:Double,val alternative:Candidate?)
    data class Result(val rawStatus:Status,val status:Status,val best:Candidate?=null,val second:Candidate?=null,
        val support:List<Support> = emptyList(),val pairs:List<PairPTS> = emptyList(),val blocks:List<Block> = emptyList(),
        val reasons:List<String> = emptyList(),val holeMs:Int=0,val lowFitMs:Int=0){
        val offsetMs:Int? get()=if(status==Status.SINGLE_IN_OBSERVED_WINDOWS)best?.offsetMs else null
        val autoApply:Boolean get()=false
    }
    private data class Y(val p:FloatArray,val v:FloatArray?,var cc:Double=0.0,var vc:Double=0.0)
    private data class Grid(val org:Long,val y:Array<Y?>,val n:Int)
    private data class Row(val d:Int,val s:FloatArray,val sum:DoubleArray,val cnt:IntArray)
    private data class Peak(val row:Row,val value:Double)
    private fun dot(a:FloatArray,b:FloatArray):Double {var z=0.0;for(k in 0..63)z+=a[k].toDouble()*b[k];return z}
    private fun unit(a:FloatArray):FloatArray? {val s=sqrt(dot(a,a));return if(s<1e-6)null else FloatArray(64){(a[it]/s).toFloat()}}
    private fun rounded(x:Double):Double=Math.round(x*1000)/1000.0
    private fun near(a:List<Frame>,t:Long):Frame{
        var l=0;var r=a.lastIndex;while(l<r){val m=(l+r) ushr 1;if(a[m].ptsMs<t)l=m+1 else r=m}
        return a[if(l>0&&abs(a[l-1].ptsMs-t)<abs(a[l].ptsMs-t))l-1 else l]
    }
    private fun prep(a:List<Frame>):Grid {
        if(a.isEmpty())return Grid(0,emptyArray(),0)
        val mu=DoubleArray(64)
        for(i in a.indices){val x=a[i];require(x.embedding.size==64 && (i==0||x.ptsMs>a[i-1].ptsMs))
            for(k in 0..63){val v=x.embedding[k];require(v.isFinite());mu[k]+=v.toDouble()/a.size}}
        require(a.last().ptsMs-a.first().ptsMs in 0L..300000L){"Split long sparse inputs into bounded windows"}
        val dev=a.map{f->DoubleArray(64){f.embedding[it]-mu[it]}}
        var spread=0.0;for(v in dev){var v2=0.0;for(q in v)v2+=q*q;spread+=v2/a.size}
        if(spread<1e-6)return Grid(a[0].ptsMs,emptyArray(),0)
        val org=ceil(a[0].ptsMs/100.0).toLong()*100L
        val n=max(0,floor((a.last().ptsMs-org)/100.0).toInt()+1)
        val x=arrayOfNulls<FloatArray>(n);var j=0
        for(i in 0 until n){val t=org+i*100L;while(j+1<a.size&&a[j+1].ptsMs<t)j++
            if(j+1<a.size&&a[j+1].ptsMs-a[j].ptsMs<=300){
              val f=(t-a[j].ptsMs).toDouble()/(a[j+1].ptsMs-a[j].ptsMs)
              x[i]=FloatArray(64){(dev[j][it]*(1-f)+dev[j+1][it]*f).toFloat()}}}
        val y=arrayOfNulls<Y>(n)
        for(i in 0 until n){val p=x[i]?.let{unit(it)}?:continue
            val l=x.getOrNull(i-2);val r=x.getOrNull(i+2);var v:FloatArray?=null
            if(l!=null&&r!=null){val z=FloatArray(64){r[it]-l[it]};if(dot(z,z)>max(1e-7,spread*.0005))v=unit(z)}
            y[i]=Y(p,v)}
        for(i in 0 until n-1){val b=y[i]?:continue;val c=y[i+1]?:continue;b.cc=dot(b.p,c.p)
            if(b.v!=null&&c.v!=null)b.vc=dot(b.v,c.v)}
        return Grid(org,y,y.count{it!=null})
    }
    private fun path(p:Grid,q:Grid,d:Int):Row {
        val n=p.y.size;val sh=(p.org+d-q.org)/100.0;val di=floor(sh).toInt();val f=sh-di
        val sum=DoubleArray(n+1);val cnt=IntArray(n+1);val s=FloatArray(n){-3f}
        for(i in 0 until n){sum[i+1]=sum[i];cnt[i+1]=cnt[i]
            val a=p.y[i]?:continue;val b=q.y.getOrNull(i+di)?:continue
            val c=if(f<.0000001)b else q.y.getOrNull(i+di+1)?:continue
            fun interp(x:FloatArray,y:FloatArray,z:FloatArray,cc:Double):Double{
                var v=dot(x,y)*(1-f);if(c!==b){v+=dot(x,z)*f;v/=sqrt(max(1e-9,(1-f)*(1-f)+f*f+2*f*(1-f)*cc))};return v}
            val sp=interp(a.p,b.p,c.p,b.cc)
            val v=if(a.v!=null&&b.v!=null&&c.v!=null).55*sp+.45*interp(a.v,b.v,c.v,b.vc) else sp
            s[i]=v.toFloat();sum[i+1]+=v;cnt[i+1]++}
        return Row(d,s,sum,cnt)
    }
    private fun score(o:Row,a:Int,b:Int,minimum:Int):Double{val n=o.cnt[b]-o.cnt[a];return if(n<minimum)-3.0 else (o.sum[b]-o.sum[a])/n}
    private fun rank(rows:List<Row>,a:Int,b:Int,min:Int):Peak? {var peak:Peak?=null;for(r in rows){val z=score(r,a,b,min);if(z> -3 && (peak==null||z>peak.value))peak=Peak(r,z)};return peak}
    private fun cand(p:Peak?):Candidate?=p?.let{Candidate(it.row.d,rounded(it.value))}
    private fun insufficient(why:String)=Result(Status.INSUFFICIENT,Status.INSUFFICIENT,reasons=listOf(why))
    /** Pass true only with independent provenance excluding a common opening. Default is safe.
     * Dense arrays in a single <=300 s window; typical inputs <=120s, 32x32 @ ~10Hz.
     * PTS origins must describe the player position on each source, not decoder-local rebases. */
    fun match(video:List<Frame>,donor:List<Frame>,nonOpVerified:Boolean=false,maxLagMs:Int=12000):Result{
        require(maxLagMs in 100..120000);val p=prep(video);val q=prep(donor)
        if(p.n<65||q.n<65)return insufficient("too_few_readable_spatial_variations")
        val n=p.y.size;val bnd=maxLagMs/100*100
        val rows=(-bnd..bnd step 100).map{path(p,q,it)}
        val nMin=max(65,ceil(min(p.n,q.n)*.55).toInt());var win=rank(rows,0,n,nMin)?:return insufficient("not_enough_overlap")
        val coarse=win.row.d;for(d in coarse-90..coarse+90 step 10){if(abs(d)>maxLagMs||d==coarse)continue
            val r=path(p,q,d);val v=score(r,0,n,nMin);if(v>win.value)win=Peak(r,v)}
        val d=win.row.d;val other=rank(rows.filter{abs(it.d-d)>=700},0,n,nMin)
        val lo=max(0,ceil((q.org-p.org-d)/100.0).toInt());val hi=min(n,floor((q.org+(q.y.size-1)*100L-p.org-d)/100.0).toInt()+1)
        val blocks=(0..2).map{s->
            val a=Math.round(lo+(hi-lo)*s/3.0).toInt();val b=Math.round(lo+(hi-lo)*(s+1)/3.0).toInt()
            val cnt=win.row.cnt[b]-win.row.cnt[a];val alt=rank(rows,a,b,max(24,ceil((b-a)*.7).toInt()))
            Block(p.org+a*100L,p.org+b*100L,rounded(score(win.row,a,b,max(16,floor((b-a)*.5).toInt()))),cnt,rounded(cnt.toDouble()/max(1,b-a)),cand(alt))}
        val spans=mutableListOf<Support>();val pairs=mutableListOf<PairPTS>();var first=0L;var last=0L;var count=0
        var miss=0;var low=0;var maxMiss=0;var maxLow=0;var prevT=0L
        fun end(){if(count>=4)spans.add(Support(first,last,first+d,last+d,count));count=0}
        for(i in lo until hi){val t=p.org+i*100L;val z=win.row.s[i].toDouble()
            if(z< -2){miss++;low=0}else{miss=0;low=if(z<.32)low+1 else 0}
            maxMiss=max(maxMiss,miss);maxLow=max(maxLow,low)
            if(z>=.52){if(count>0&&t-last>350)end();if(count==0)first=t;last=t;count++
                if(t-prevT>=550||pairs.isEmpty()){val v=near(video,t);val a=near(donor,t+d)
                    if(abs(v.ptsMs-t)<=150&&abs(a.ptsMs-t-d)<=150){pairs.add(PairPTS(v.ptsMs,a.ptsMs,rounded(z)));prevT=t}}
            }else if(count>0&&t-last>350)end()}
        end();val strong=blocks.filter{it.alternative!=null&&it.alternative.score>=.64}
        val conflict=strong.indices.any{i->(i+1 until strong.size).any{j->val a=strong[i];val b=strong[j]
            abs(a.alternative!!.offsetMs-b.alternative!!.offsetMs)>=300&&max(a.alternative.score-a.score,b.alternative.score-b.score)>=.08}}
        val reasons=mutableListOf<String>();if(win.value<.58)reasons+="weak_visual_fit"
        if(other!=null&&win.value-other.value<.065)reasons+="rival_shift"
        if(blocks.any{it.coverage<.82||it.score<.50})reasons+="missing_or_weak_third"
        if(maxMiss>=8)reasons+="coverage_hole";if(maxLow>=8)reasons+="sustained_low_fit"
        if(pairs.size<12||spans.isEmpty())reasons+="too_few_actual_pairs"
        val raw=when{conflict->Status.DIFFERENT_EDIT;reasons.isNotEmpty()->Status.AMBIGUOUS;else->Status.SINGLE_IN_OBSERVED_WINDOWS}
        val status=if(raw==Status.SINGLE_IN_OBSERVED_WINDOWS&&!nonOpVerified){reasons+="non_OP_not_independently_verified";Status.AMBIGUOUS}else raw
        return Result(raw,status,cand(win),cand(other),spans,pairs,blocks,reasons,maxMiss*100,maxLow*100)
    }
}
