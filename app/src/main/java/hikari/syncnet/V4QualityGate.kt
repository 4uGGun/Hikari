package hikari.syncnet

import kotlin.math.*

/** A bounded second witness for *specific* phase-sensitive V3 timing vetoes. Never creates a
 * proposal, a story marker, audio evidence or playback scope. All hard pixel/input vetoes stand.
 * Do not interpret descriptive costs or interval widths as confidence probabilities. */
object V4QualityGate {
    private const val N=8
    private const val R=30
    private const val STEP=5
    private data class F(val t:Long,val y:FloatArray)
    private data class Geo(val s:Double=1.0,val x:Double=0.0,val y:Double=0.0)
    private data class Edge(val i:Int,val lo:Long,val hi:Long,val strength:Double)
    private data class Anchor(val t:Long,val lo:Long,val hi:Long)
    private data class Row(val t:Long,val c:DoubleArray,val dir:Int)
    private data class Fit(val lag:Int,val width:Int,val contrast:Double,val n:Int){
        fun strong()=n>=12&&width<=60&&contrast>=.00030&&abs(lag)<R*STEP
    }
    private fun med(q:List<Double>):Double {val s=q.sorted();return (s[(s.size-1)/2]+s[s.size/2])*.5}
    private fun low(s:LongArray,t:Long):Int{var a=0;var b=s.size;while(a<b){val m=(a+b) ushr 1;if(s[m]<t)a=m+1 else b=m};return a}
    private fun dist(a:F,b:F):Double{var s=0.0;for(i in a.y.indices){val x=(a.y[i]-b.y[i]).toDouble();s+=x*x};return s*.5}
    private fun feat(f:LumaWitness.Frame,g:Geo):F{
        val v=FloatArray(N*N);val n=f.width;var z=0.0;var ss=0.0
        for(j in 0 until N)for(i in 0 until N){var p=0.0
            for(dy in 0..1)for(dx in 0..1){
                val xx=((.5+g.x+g.s*.74*((i+(dx+.5)*.5)/N-.5))*n-.5).coerceIn(0.0,n-1.00001)
                val yy=((.5+g.y+g.s*.74*((j+(dy+.5)*.5)/N-.5))*n-.5).coerceIn(0.0,n-1.00001)
                val x=xx.toInt();val y=yy.toInt();val u=xx-x;val w=yy-y;val k=y*n+x
                fun px(k:Int)=(f.luma[k].toInt() and 255)
                p+=((1-u)*px(k)+u*px(k+1))*(1-w)+((1-u)*px(k+n)+u*px(k+n+1))*w
            };p*=.25;v[j*N+i]=p.toFloat();z+=p;ss+=p*p
        }
        val mean=z/v.size;val norm=1/sqrt(max(49.0*v.size,ss-z*mean))
        for(i in v.indices)v[i]=((v[i]-mean)*norm).toFloat();return F(f.ptsMs,v)
    }
    // One photometric mapping for the entire query. Never align a probe with different crops per frame.
    private fun geometry(a:List<F>,raw:List<LumaWitness.Frame>,p:Int):Geo{
        val ts=LongArray(raw.size){raw[it].ptsMs}
        val sample=(2 until a.size-2 step max(1,a.size/26)).mapNotNull{j->val t=a[j].t+p;val m=low(ts,t);if(m !in 1 until ts.size)null else j to if(t-ts[m-1]<ts[m]-t)m-1 else m}
        if(sample.size<12)return Geo();fun cost(g:Geo)=med(sample.map{(i,j)->dist(a[i],feat(raw[j],g))})
        var best=Geo();var c=cost(best)
        if(c>.002){fun tryG(g:Geo){val k=cost(g);if(k<c*.99){c=k;best=g}}
            for(s in listOf(.86,.92,.96,1.04,1.08,1.15))tryG(Geo(s));val x=best
            for(dx in listOf(-.026,-.013,0.0,.013,.026))for(dy in listOf(-.026,-.013,0.0,.013,.026))tryG(Geo(x.s,dx,dy))
        };return best
    }
    private fun edges(s:List<F>):List<Edge>{val d=s.zipWithNext{a,b->dist(a,b)};val q=max(.18,11*med(d));return d.indices.filter {d[it]>=q && (it==0 || d[it]>=d[it-1]) && (it==d.lastIndex || d[it]>d[it+1])}.map{Edge(it,s[it].t,s[it+1].t,d[it])}}
    private fun fit(r:List<Row>):Fit{
        if(r.size<12)return Fit(0,200,0.0,r.size)
        val c=DoubleArray(2*R+1);for(a in r)for(i in c.indices)c[i]+=a.c[i]/r.size
        val w=c.indices.minBy{c[it]};val far=c.indices.filter{abs(it-w)>=18};val ct=far.minOf{c[it]}-c[w]
        val eta=max(.00003,.12*ct);var l=w;var h=w;while(l>0&&c[l-1]<=c[w]+eta)l--;while(h<c.lastIndex&&c[h+1]<=c[w]+eta)h++
        return Fit((w-R)*STEP,max(w-l,h-w)*STEP,ct,r.size)
    }
    private fun smoothRows(a:List<F>,b:List<F>,ea:List<Edge>,eb:List<Edge>,p:Int,dir:Int,l:Long,h:Long,checkpoint:()->Unit):List<Row>{
        val bt=LongArray(b.size){b[it].t};val adj=b.zipWithNext{x,y->dist(x,y)};val rs=ArrayList<Row>()
        for(f in a){checkpoint();val t=if(dir>0)f.t else f.t-p;if(t !in l until h)continue
            val mid=f.t+dir*p
            if(ea.any{f.t in (it.lo-170)..(it.hi+170)}||eb.any{mid in (it.lo-170)..(it.hi+170)})continue
            val j0=low(bt,mid-R*STEP)-1;val j1=low(bt,mid+R*STEP);if(j0<0||j1>=b.size)continue
            // No shot or unusually fast jump used as a continuous curve; score on identical rows for every lag.
            if((j0 until j1).any{adj[it]>.16})continue
            val d=DoubleArray(j1-j0+1){dist(f,b[j0+it])};val c=DoubleArray(R*2+1);var j=j0
            for(i in c.indices){val v=mid+(i-R)*STEP;while(j+1<j1&&bt[j+1]<v)j++
                val u=(v-bt[j]).toDouble()/(bt[j+1]-bt[j]);c[if(dir>0)i else c.lastIndex-i]=max(0.0,(1-u)*d[j-j0]+u*d[j-j0+1]-u*(1-u)*adj[j])}
            rs+=Row(t,c,dir)
        };return rs
    }
    fun verify(video:List<LumaWitness.Frame>,donor:List<LumaWitness.Frame>,proposalMs:Int,checkpoint:()->Unit={}):V3QualityGate.Check {
        val old=V3QualityGate.verify(video,donor,proposalMs,checkpoint)
        if(old.reason !in setOf("early_late_lags","window_lag_conflict"))return old
        fun no(s:String)=old.copy(diagnostics=old.diagnostics+";v4="+s)
        val p=proposalMs;val x=video.map{feat(it,Geo())};val g=geometry(x,donor,p);val y=donor.map{feat(it,g)}
        val l=max(x.first().t,y.first().t-p)+480;val h=min(x.last().t,y.last().t-p)-480;val mid=l+(h-l)/2
        val ex=edges(x);val ey=edges(y);val ax=ex.filter{(it.lo+it.hi)/2 in l+270 until h-270};val by=ey.filter{(it.lo+it.hi)/2-p in l+270 until h-270}
        val as0=ArrayList<Anchor>();val used=HashSet<Int>()
        for(e in ax){val options=ey.filter{b->abs((e.lo+e.hi)/2+p-(b.lo+b.hi)/2)<=260 && b.strength/e.strength in .34..2.9};if(options.size!=1)return no("unpaired_target_edge")
            val b=options.first();if(!used.add(b.i))return no("ambiguous_assignment")
            fun side(i:Int,j:Int,step:Int):Double{var s=3.0;for(k in 0..1)for(m in 0..1){val a=x.getOrNull(i+k*step);val d=y.getOrNull(j+m*step);if(a!=null&&d!=null)s=min(s,dist(a,d))};return s}
            val ce=side(e.i,b.i,-1)+side(e.i+1,b.i+1,1)
            if(ce>.30 || ce>e.strength*.60 || ce>b.strength*.60)return no("edge_without_two_sided_picture")
            as0+=Anchor((e.lo+e.hi)/2,b.lo-e.hi-3,b.hi-e.lo+3)
        }
        if(by.any{it.i !in used}||as0.size<3||as0.none{it.t<mid}||as0.none{it.t>=mid})return no("insufficient_paired_edges:${as0.size}")
        val ll=as0.maxOf{it.lo};val hh=as0.minOf{it.hi};if(hh-ll !in 0L..148L)return no("incompatible_or_broad_cut_interval:$ll..$hh")
        val rows=(smoothRows(x,y,ex,ey,p,1,l,h,checkpoint)+smoothRows(y,x,ey,ex,p,-1,l,h,checkpoint)).sortedBy{it.t};val all=fit(rows)
        val half=(0..1).map{i->fit(rows.filter{(it.t<mid)==(i==0)})};val local=(0..3).map{i->fit(rows.filter{(it.t-l)*4/(h-l)==i.toLong()})}
        val dirs=listOf(1,-1).map{k->fit(rows.filter{it.dir==k})};val dbg="edges=${as0.size}:$ll..$hh;all=$all;halves=$half;quarters=$local;dirs=$dirs"
        if(!all.strong()||half.any{!it.strong()}||dirs.any{!it.strong()}||local.any{!it.strong()})return no("uninformative_smooth_motion;$dbg")
        if(abs(half[0].lag-half[1].lag)>45 || abs(dirs[0].lag-dirs[1].lag)>50 || local.maxOf{it.lag}-local.minOf{it.lag}>75)return no("inconsistent_smooth_motion;$dbg")
        val d=p+all.lag; if(d !in ll..hh || abs(d-p)>65 || local.any{abs(it.lag-all.lag)>55})return no("contradictory_motion_or_cut;$dbg")
        return V3QualityGate.Check(V3QualityGate.Verdict.VERIFIED_LOCAL,"bounded_cuts_and_smooth_motion",d,l,h,dbg)
    }
    fun combine(checks:List<V3QualityGate.Check>,proposals:List<Int>):Int?=V3QualityGate.combine(checks,proposals)
}
