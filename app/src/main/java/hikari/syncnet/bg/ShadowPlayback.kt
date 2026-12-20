package hikari.syncnet.bg

import java.io.InterruptedIOException
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

/** The host builds session from BOTH sources/edits, routes, periods, tracks and story set.
 * Increment generation on replacement; do not use a media title or reuse a selection revision. */
data class ShadowKey(val session:String, val generation:Long) {
    init { require(session.isNotBlank()) }
}

/** Snapshot produced on the Player application looper, never by polling Player on a worker.
 * bufferMs is buffered *playout* time (take the minimum for independently playing renderers).
 * hasCapacity=false if separate, bounded decode/network resources cannot be guaranteed. */
data class PlaybackPulse(
    val key:ShadowKey?, val isPlaying:Boolean, val ready:Boolean, val foreground:Boolean,
    val bufferMs:Long, val manualOverride:Boolean=false, val isAd:Boolean=false, val hasCapacity:Boolean=true,
    /** Set only while this click still owns the pause of the exact bound picture/donor players. */
    val explicitPause:Boolean=false,
)

data class ShadowPolicy(
    val startBufferMs:Long=12_000, val stopBufferMs:Long=6_000, val warmupMs:Long=1_500,
    val maxPulseGapMs:Long=1_250, val cooldownMs:Long=10_000, val maxStartsPerKey:Int=2,
    val timeoutMs:Long=90_000, val maxSourceBytes:Long=64L*1024*1024,
    val maxLumaBytes:Long=10L*1024*1024, val maxDecodedPictures:Int=32_000, val maxSeeks:Int=10,
    val readBytesPerSec:Long=1024L*1024, val maxReadChunk:Int=64*1024,
    val sliceMs:Long=8, val restMs:Long=4, val maxTransportTimeoutMs:Int=500,
    val retryOnlyTransientStops:Boolean=false,
    val pauseReadBelowMs:Long?=null,
    val requiresExplicitPause:Boolean=false,
) {
    companion object {
        /** One user-initiated automatic-wide pass: at most 2×(1 target + 4 sparse donor
         * pieces) + 2×2 fine + 2×2 optional native dense reads. No additional reader,
         * no higher instantaneous rate, no retry that doubles remote traffic after starvation.
         * Default/legacy policy remains unchanged. */
        fun wide():ShadowPolicy = ShadowPolicy(
            maxStartsPerKey=1, timeoutMs=150_000L, maxSourceBytes=96L*1024*1024,
            maxLumaBytes=10L*1024*1024, maxDecodedPictures=32_000, maxSeeks=18,
        )

        /** One retry after a transient playback interruption, never concurrent with the
         * previous reader. Give playback bandwidth back before reaching the hard stop. */
        fun oneTapWide():ShadowPolicy = wide().copy(
            cooldownMs=2_000, maxStartsPerKey=2, timeoutMs=225_000L, maxTransportTimeoutMs=1_000,
            retryOnlyTransientStops=true, pauseReadBelowMs=9_000L,
        )

        /** Explicit user pause: one immediate admission, no foreground buffer wait or
         * buffer-driven throttling, and no restart. Hard time/byte/seek/rate bounds remain. */
        fun pausedOneShot():ShadowPolicy = oneTapWide().copy(
            warmupMs=0L, cooldownMs=0L, maxStartsPerKey=1,
            retryOnlyTransientStops=false, pauseReadBelowMs=null, requiresExplicitPause=true,
        )
    }

    init {
        require(stopBufferMs>0 && startBufferMs>=stopBufferMs && warmupMs>=0 && maxPulseGapMs>0 &&
            cooldownMs>=0 && maxStartsPerKey in 1..16 && timeoutMs in 1..600_000)
        require(pauseReadBelowMs==null || pauseReadBelowMs in stopBufferMs until startBufferMs)
        require(!requiresExplicitPause || (maxStartsPerKey==1 && warmupMs==0L && cooldownMs==0L &&
            !retryOnlyTransientStops && pauseReadBelowMs==null))
        require(maxSourceBytes in 1..1024L*1024*1024 && maxLumaBytes in 1..128L*1024*1024 &&
            maxDecodedPictures in 1..200_000 && maxSeeks in 1..128)
        require(readBytesPerSec in 1..1024L*1024*1024 && maxReadChunk in 1..1024*1024 &&
            sliceMs in 1..1_000 && restMs in 1..100 && maxTransportTimeoutMs in 1..5_000)
    }
}

enum class ShadowStop {
    SOURCE_CHANGED, INVALIDATED, USER_SEEK, ROUTE_CHANGED, MANUAL, NOT_PLAYING, NOT_READY, NO_SOURCE,
    BACKGROUND, AD, NO_CAPACITY, LOW_BUFFER, STALE_PULSE, DEADLINE, IO_BUDGET, LUMA_BUDGET, DECODE_BUDGET,
    SEEK_BUDGET, BAD_ACCOUNTING, READER_INTERRUPTED, READER_VIDEO_STARTUP_TIMEOUT, INTERRUPTED, CLOSED, REJECTED, OWNER_THREAD, WORKER_FAILED, DELIVERY_FAILED,
    PLAYBACK_RESUMED,
}
/** Only owner playback conditions that can recover without changing the route or restarting a budget failure. */
fun ShadowStop?.canRetryOneTapWide():Boolean = when(this) {
    ShadowStop.NOT_READY, ShadowStop.NOT_PLAYING, ShadowStop.LOW_BUFFER,
    ShadowStop.NO_CAPACITY, ShadowStop.STALE_PULSE, ShadowStop.READER_INTERRUPTED,
    ShadowStop.READER_VIDEO_STARTUP_TIMEOUT -> true
    else -> false
}

data class ShadowUsage(val sourceBytes:Long,val peakLumaBytes:Long,val decoded:Int,val seeks:Int)
data class ShadowStats(val starts:Int,val published:Int,val discarded:Int,val active:Boolean,
    val lastStop:ShadowStop?,val lastUsage:ShadowUsage?,val attemptsForKey:Int=0,
    /** Same key and epoch may retry after warmup and cooldown; false once exhausted/invalidated. */
    val retryPending:Boolean=false,
    /** Auxiliary bandwidth is parked below the soft watermark, not a cancelled attempt. */
    val transportPaused:Boolean=false)

private fun elapsed(now:Long,then:Long):Long = (now-then).let { if(it<0) Long.MAX_VALUE else it }
private fun monotonicMs()=System.nanoTime()/1_000_000L

/** Only cooperative work can be bounded. A host must NOT start an uninterruptible data source/decoder
 * through this controller. Meters permit callbacks on helper I/O threads belonging to the single job;
 * the adapter must close/join its own transport in finally before returning a result.
 * Guard does not own Media3, player threads, file handles or network sockets. */
class ShadowGuard internal constructor(val policy:ShadowPolicy, private val clock:()->Long,
    private val sleep:(Long)->Unit, private val startMs:Long) {
    private val stop=AtomicReference<ShadowStop?>(null)
    @Volatile private var pulseMs=startMs
    private val meter=Any()
    @Volatile internal var transportPaused=false
        private set
    @Volatile private var sealed=false
    private var bytes=0L; private var retained=0L; private var peak=0L; private var pictures=0; private var seeks=0
    private var credit=policy.maxReadChunk.toLong()*1000; private var fillMs=startMs; private var sliceAt=startMs
    internal val reason:ShadowStop? get()=stop.get()
    internal fun stop(r:ShadowStop){ stop.compareAndSet(null,r) }
    private fun timeCheck(n:Long,beat:Long) {
        if(elapsed(n,startMs)>=policy.timeoutMs) stop(ShadowStop.DEADLINE)
        else if(elapsed(n,beat)>policy.maxPulseGapMs) stop(ShadowStop.STALE_PULSE)
    }
    internal fun checkExpiry(n:Long){ timeCheck(n,pulseMs) }
    internal fun heartbeat(n:Long,bufferMs:Long){
        checkExpiry(n)
        pulseMs=n
        val pauseAt=policy.pauseReadBelowMs ?: return
        // Admission and token debits are serialized against watermark transitions. A
        // previously admitted nonblocking/short socket call need not be interrupted here.
        synchronized(meter){
            if(bufferMs<pauseAt)transportPaused=true
            else if(bufferMs>=policy.startBufferMs)transportPaused=false
        }
    }
    internal fun seal() { sealed=true }
    internal fun usage()=synchronized(meter){ShadowUsage(bytes,peak,pictures,seeks)}
    private fun attemptStopped():Boolean {
        val beat=pulseMs;timeCheck(clock(),beat); return sealed || reason!=null
    }
    fun isCancelled():Boolean {
        if(Thread.currentThread().isInterrupted) stop(ShadowStop.INTERRUPTED)
        return attemptStopped()
    }
    fun check(){ if(isCancelled())throw CancellationException("shadow: "+reason?.name) }
    /** Media3 interrupts its own loader on a normal seek/reset/release. Stop that request,
     * not the job. An actual owner/guard cancellation always wins, even on an interrupted loader. */
    internal fun checkTransport() {
        if(attemptStopped())throw CancellationException("shadow: "+reason?.name)
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("auxiliary media load interrupted")
    }
    private fun abort(r:ShadowStop):Nothing { stop(r); throw CancellationException("shadow: "+r.name) }
    /** First picture read got a transient transport timeout before a single decoded frame.
     * The existing controller owns the only retry and its cooldown. A stale owner wins. */
    internal fun retryAfterVideoStartupTimeout():Nothing {
        check()
        abort(ShadowStop.READER_VIDEO_STARTUP_TIMEOUT)
    }
    /** Admission and upper bound for the next blocking socket/extractor operation.
     * Call outside transport locks, on the auxiliary decoder/loader only. The existing
     * hard deadline and owner freshness continue running while reads are parked. */
    fun ioTimeoutMs():Int {
        checkTransport()
        while(transportPaused)napTransport(25L)
        checkTransport()
        val beat=pulseMs;val n=clock()
        val rem=min(policy.timeoutMs-elapsed(n,startMs),policy.maxPulseGapMs-elapsed(n,beat)+1)
        if(rem<=0){checkTransport();abort(ShadowStop.DEADLINE)}
        return min(rem,policy.maxTransportTimeoutMs.toLong()).toInt()
    }
    private fun nap(ms:Long) {
        try { sleep(ms) } catch(_:InterruptedException){Thread.currentThread().interrupt();abort(ShadowStop.INTERRUPTED)}
        check()
    }
    private fun napTransport(ms:Long) {
        try { sleep(ms) } catch(_:InterruptedException){Thread.currentThread().interrupt()}
        checkTransport()
    }
    /** Call on the loader BEFORE each real compressed source read, including retry/seek preroll.
     * Reserve requested bytes conservatively (even a short read is charged). Split larger reads.
     * Token bucket is shared by both streams for this job, with a one-chunk initial burst. */
    fun chargeRead(bytes:Long) {
        checkTransport()
        if(bytes<=0 || bytes>policy.maxReadChunk)abort(ShadowStop.IO_BUDGET)
        val need=bytes*1000
        while(true){
            checkTransport()
            val waitMs=synchronized(meter){
                if(bytes>policy.maxSourceBytes-this.bytes)abort(ShadowStop.IO_BUDGET)
                if(transportPaused)return@synchronized 25L
                val now=clock();val dt=elapsed(now,fillMs)
                if(dt==Long.MAX_VALUE)abort(ShadowStop.STALE_PULSE)
                credit=min(policy.maxReadChunk.toLong()*1000,credit+min(dt,600_000L)*policy.readBytesPerSec)
                fillMs=now
                if(credit>=need){credit-=need;this.bytes+=bytes;return}
                (need-credit+policy.readBytesPerSec-1)/policy.readBytesPerSec
            }
            napTransport(min(25L,waitMs))
        }
    }
    /** BEFORE allocating/retaining a luma array; release only once it really stops being retained.
     * The accounting limit does not include Android codec surfaces/transport or model workspace. */
    fun reserveLuma(bytes:Int) {
        check();synchronized(meter) {
            if(bytes<=0 || bytes>policy.maxLumaBytes-retained)abort(ShadowStop.LUMA_BUDGET)
            retained+=bytes;if(peak<retained)peak=retained
        }
    }
    fun releaseLuma(bytes:Int) {
        synchronized(meter){
            if(bytes<=0 || bytes>retained)abort(ShadowStop.BAD_ACCOUNTING)
            retained-=bytes
        }
    }
    /** Count every output picture, including discarded/preroll pictures. */
    fun decoded(count:Int=1) {
        check();synchronized(meter) {
            if(count<=0 || count>policy.maxDecodedPictures-pictures)abort(ShadowStop.DECODE_BUDGET)
            pictures+=count
        }
    }
    /** Call before each seek on an INDEPENDENT reader. Never pass the active Player or seek its stream. */
    fun seek(){check();synchronized(meter){if(seeks>=policy.maxSeeks)abort(ShadowStop.SEEK_BUDGET);seeks++}}
    /** Incremental CPU/backpressure checkpoint on the inference/decoder worker; not a transport callback. */
    fun yieldIfNeeded() {
        check(); if(elapsed(clock(),sliceAt)>=policy.sliceMs){nap(policy.restMs);sliceAt=clock()}
    }
}

/** Owner-looper state machine. Does not expose a play/pause/seek/offset API. No timer/thread wakes
 * the Player. Call update from a ~250ms heartbeat plus Media3/lifecycle changes on the owner looper.
 * Result is delivered only on a fresh HEALTHY owner pulse, never directly from worker.
 * Optional executors/clocks exist for tests; an injected executor must dispatch off the owner and
 * its execute() must not block. The default owns one low-priority worker and never queues a rerun. */
class ShadowPlayback<R:Any>(
    private val work:(ShadowKey,ShadowGuard)->R,
    private val onResult:(ShadowKey,R)->Unit,
    private val policy:ShadowPolicy=ShadowPolicy(),
    private val clock:()->Long=::monotonicMs,
    private val sleep:(Long)->Unit={Thread.sleep(it)},
    executor:Executor?=null
) : AutoCloseable {
    private val owner=Thread.currentThread()
    private val pool=if(executor==null) Executors.newSingleThreadExecutor{r->Thread(r,"Hikari-shadow-sync").apply{
        isDaemon=true;priority=Thread.MIN_PRIORITY
    }} else null
    private val dispatch=executor?:pool!!
    private data class End<R>(val result:R?,val usage:ShadowUsage)
    private class Ticket<R>(val key:ShadowKey,val epoch:Long,val guard:ShadowGuard) {
        @Volatile var end:End<R>?=null
    }
    private var active:Ticket<R>?=null; private var key:ShadowKey?=null
    private var epoch=0L;private var nowLast:Long?=null;private var healthySince:Long?=null
    private var lastEnd:Long?=null;private var keyStarts=0;private var deliveredForKey=false;private var closed=false
    private var starts=0;private var publishes=0;private var discards=0
    private var lastStop:ShadowStop?=null;private var lastUsage:ShadowUsage?=null
    private var transientRetryAccepted=false;private var transientRetryVeto:ShadowStop?=null
    private fun ownerOnly(){check(Thread.currentThread()===owner){"call from Player application looper only"}}
    private fun cancel(r:ShadowStop){active?.guard?.stop(r)}
    private fun canRetryCurrentKey()=policy.retryOnlyTransientStops && key!=null && !closed &&
        transientRetryAccepted && transientRetryVeto==null && !deliveredForKey &&
        keyStarts in 1 until policy.maxStartsPerKey

    // The guard retains its first stop cause on all I/O threads. A hard owner transition
    // can still invalidate a pending retry even if that first cause was a temporary rebuffer.
    private fun vetoRetry(reason:ShadowStop){
        if(!policy.retryOnlyTransientStops || keyStarts==0 || deliveredForKey)return
        transientRetryAccepted=false
        if(transientRetryVeto==null)transientRetryVeto=reason
        if(active==null)lastStop=transientRetryVeto
    }
    /** Call on *every* discontinuity, route/track change, manual correction or loss of lifecycle;
     * invalidates a finished but not-yet-delivered result too. Does not block or join a slow worker. */
    fun invalidate(reason:ShadowStop=ShadowStop.INVALIDATED){
        ownerOnly(); if(closed)return
        vetoRetry(reason)
        epoch++; cancel(reason); healthySince=null;deliveredForKey=false
    }
    fun stats():ShadowStats {
        ownerOnly()
        return ShadowStats(starts,publishes,discards,active!=null,lastStop,lastUsage,
            keyStarts,active==null && canRetryCurrentKey(),
            active?.guard?.let{it.transportPaused && it.reason==null}==true)
    }
    private fun problem(p:PlaybackPulse):ShadowStop?=when{
        p.key==null -> ShadowStop.NO_SOURCE
        !p.foreground -> ShadowStop.BACKGROUND
        p.manualOverride -> ShadowStop.MANUAL
        p.isAd -> ShadowStop.AD
        // The owner resolved the exact route before taking the pause. The detached
        // reader can run even if a paused foreground player has no buffered media.
        policy.requiresExplicitPause -> when {
            !p.explicitPause || p.isPlaying -> ShadowStop.PLAYBACK_RESUMED
            !p.hasCapacity -> ShadowStop.NO_CAPACITY
            else -> null
        }
        !p.ready -> ShadowStop.NOT_READY
        !p.isPlaying -> ShadowStop.NOT_PLAYING
        !p.hasCapacity -> ShadowStop.NO_CAPACITY
        p.bufferMs<policy.stopBufferMs -> ShadowStop.LOW_BUFFER
        else -> null
    }
    fun update(p:PlaybackPulse) {
        ownerOnly();if(closed)return
        val now=clock()
        if(key!=p.key){
            invalidate(ShadowStop.SOURCE_CHANGED);key=p.key;keyStarts=0
            transientRetryAccepted=false;transientRetryVeto=null
        }
        // A long owner stall that also exceeded the job deadline is a time-budget failure,
        // not an excuse to retry. Check the deadline before labelling a stale heartbeat.
        if(policy.retryOnlyTransientStops || policy.requiresExplicitPause)active?.guard?.checkExpiry(now)
        if(nowLast?.let{elapsed(now,it)>policy.maxPulseGapMs}==true){
            cancel(ShadowStop.STALE_PULSE);healthySince=null
        }
        nowLast=now
        val problem=problem(p)
        if(problem!=null){
            cancel(problem);healthySince=null
            if(!problem.canRetryOneTapWide())vetoRetry(problem)
        } else if(!policy.requiresExplicitPause && p.bufferMs<policy.startBufferMs)healthySince=null
        else if(healthySince==null)healthySince=now

        val t=active
        if(t!=null){
            // Evaluate deadlines/old freshness BEFORE extending the lease with this pulse.
            if(problem==null && t.key==key && t.epoch==epoch)t.guard.heartbeat(now,p.bufferMs)
            val end=t.end ?:return  // even a cancelled worker still owns the only slot until it exits
            active=null;lastEnd=now;lastUsage=end.usage
            val stop=t.guard.reason
            if(problem==null && stop==null && t.key==key && t.epoch==epoch && end.result!=null){
                deliveredForKey=true;transientRetryAccepted=false
                try { onResult(t.key,end.result);publishes++;lastStop=null }
                catch (_:Exception){ discards++;lastStop=ShadowStop.DELIVERY_FAILED }
                return
            }
            discards++
            val sameKey=t.key==key
            lastStop=(transientRetryVeto.takeIf { sameKey })?:stop?:problem?:ShadowStop.INVALIDATED
            transientRetryAccepted=sameKey && t.epoch==epoch && transientRetryVeto==null &&
                lastStop.canRetryOneTapWide()
        }
        val present=p.key ?:return
        val stable=healthySince ?:return
        if(problem!=null || deliveredForKey || keyStarts>=policy.maxStartsPerKey ||
            (policy.retryOnlyTransientStops && keyStarts>0 && !canRetryCurrentKey()) ||
            elapsed(now,stable)<policy.warmupMs || lastEnd?.let{elapsed(now,it)<policy.cooldownMs}==true)return
        val next=Ticket<R>(present,epoch,ShadowGuard(policy,clock,sleep,now))
        active=next;keyStarts++;starts++;transientRetryAccepted=false
        try {
            dispatch.execute {
                var out:R?=null
                try {
                    if(Thread.currentThread()===owner)next.guard.stop(ShadowStop.OWNER_THREAD)
                    next.guard.check()
                    val r=work(next.key,next.guard)
                    next.guard.check()
                    out=r
                } catch (_:CancellationException) {
                    // A reader can cancel itself before the controller assigns a cause. Keep
                    // hard invalidation and real thread interruption non-retryable.
                    next.guard.stop(if (policy.retryOnlyTransientStops && !Thread.currentThread().isInterrupted)
                        ShadowStop.READER_INTERRUPTED else ShadowStop.INTERRUPTED)
                }
                  catch (_:InterruptedException) { Thread.currentThread().interrupt();next.guard.stop(ShadowStop.INTERRUPTED) }
                  catch (_:Exception) { next.guard.stop(ShadowStop.WORKER_FAILED) }
                  finally { next.guard.seal();next.end=End(out,next.guard.usage()) }
            }
        } catch (_:RejectedExecutionException) {
            next.guard.stop(ShadowStop.REJECTED);next.end=End(null,next.guard.usage())
        }
    }
    override fun close(){
        ownerOnly();if(closed)return
        closed=true;epoch++;cancel(ShadowStop.CLOSED);active=null;pool?.shutdown() // do not interrupt a blocking transport or join on the playback looper
    }
}
