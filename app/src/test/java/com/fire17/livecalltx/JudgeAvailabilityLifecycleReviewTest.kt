package com.fire17.livecalltx

import com.fire17.livecalltx.shield.*
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.RealtimeTranscriber
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Deterministic reviewer-candidate reproductions; actual production adapter/Shield, raw fake server frames.
 * Latches/monitor barriers force the reviewed interleavings; no live socket or permanently blocked write.
 */
class JudgeAvailabilityLifecycleReviewTest {
    private class Wire : RealtimeTranscriber.Conn {
        val sent=CopyOnWriteArrayList<String>(); val inbox=LinkedBlockingQueue<String>()
        @Volatile var shut=false
        override fun sendBinary(b: ByteArray) { error("text only") }
        override fun sendText(s:String) { check(!shut); sent+=s }
        override fun read():String? { while(!shut) inbox.poll(5,TimeUnit.MILLISECONDS)?.let{return it};return null }
        override fun shutdown(){shut=true}
        fun push(j:JSONObject){inbox.put(j.toString())}
        fun event(t:String)=push(JSONObject().put("type",t))
        fun created(id:String)=push(JSONObject().put("type","response.created").put("response",JSONObject().put("id",id).put("status","in_progress")))
        fun done(id:String)=push(JSONObject().put("type","response.done").put("response",JSONObject().put("id",id).put("status","completed")))
        fun report(id:String,now:String="",score:Int=90)=push(JSONObject().put("type","response.function_call_arguments.done")
            .put("response_id",id).put("name","report").put("arguments",JSONObject().put("score",score).put("now",now).toString()))
        fun requests()=sent.map{JSONObject(it)}.count{it.optString("type")=="response.create"}
    }
    private val root=File(System.getProperty("lctx.project"))
    private val cfg=JudgeProtocol.Config.parse(File(root,"src/main/assets/shield/judge.json").readText())
    private val rules=File(root,"src/main/assets/shield/rules.json").readText()
    private val ctx=CallContext(direction=CallContext.Direction.INCOMING,known=false,kind=CallContext.NumberKind.LOCAL)
    private val now=AtomicLong(1_000_000)
    private val tasks=CopyOnWriteArrayList<Pair<Long,()->Unit>>()
    private val timer=LiveCall.Timer{ms,f->val e=ms to f;tasks+=e;{tasks.remove(e);Unit}}
    private val wires=CopyOnWriteArrayList<Wire>()
    private val adapters=CopyOnWriteArrayList<RealtimeJudgeAdapter>()
    private val afterCloseSummary=AtomicInteger()
    private val release=CountDownLatch(1)
    private fun await(label:String,f:()->Boolean){val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(!f()){if(System.nanoTime()>until)fail("timeout: $label");Thread.sleep(2)}}
    private fun fire(ms:Long)=tasks.filter{it.first==ms}.forEach{tasks.remove(it);it.second()}
    private fun source(a:RealtimeJudgeAdapter)=RealtimeJudgeAdapter::class.java.getDeclaredField("judge").let{it.isAccessible=true;it.get(a) as RealtimeJudge}
    private fun executor(a:RealtimeJudgeAdapter)=RealtimeJudgeAdapter::class.java.getDeclaredField("notifications").let{it.isAccessible=true;it.get(a) as ExecutorService}
    private fun observerDrain(a:RealtimeJudgeAdapter) {
        val e=RealtimeJudge::class.java.getDeclaredField("observer").let{it.isAccessible=true;it.get(source(a)) as ExecutorService}
        if(!e.isShutdown)e.submit{}.get(3,TimeUnit.SECONDS)
    }
    private fun barrier(a:RealtimeJudgeAdapter,w:Wire){
        val j=source(a);val m=if(j.lastServerEvent=="rate_limits_updated")"conversation.item.done" else "rate_limits.updated"
        w.event(m);await("reader"){j.lastServerEvent==JudgeProtocol.label(m)};observerDrain(a);executor(a).submit{}.get(3,TimeUnit.SECONDS)
    }
    @Before fun setup(){Shield.resetForTests();assertTrue(Shield.install(rules))}
    @After fun cleanup(){release.countDown();Shield.resetForTests();adapters.forEach{it.close()}}
    private fun start(legacyClosed:()->Boolean={false}):Pair<RealtimeJudgeAdapter,Wire>{
        Shield.attachJudge{l->RealtimeJudgeAdapter("wss://fake.invalid","FAKE",cfg,l,{v->
            if(legacyClosed())afterCloseSummary.incrementAndGet()
            Shield.onSummary(v.now,v.summary,v.asked,v.given)
        },RealtimeTranscriber.Dialer{_,_->RealtimeTranscriber.Dial.Ok(Wire().also{wires+=it})},timer=timer,clock={now.get()}).also{adapters+=it}}
        Shield.begin(ctx);Shield.onTurn(ShieldTurn("first",Speaker.FAR,"שלום",now.get()))
        val i=adapters.size-1;await("dial"){wires.size>i && wires[i].sent.isNotEmpty()}
        val a=adapters[i];val w=wires[i];w.event("session.updated");await("request"){w.requests()==1};barrier(a,w)
        return a to w
    }

    @Test fun unknownDoneThenLateUnseenCreatedMustNotManufactureHealthyB(){
        val(a,w)=start()
        Shield.onTurn(ShieldTurn("queuedB",Speaker.FAR,"עוד משפט",now.get()))
        w.done("unseen_A");barrier(a,w) // current code releases unknown A and pumps queued B
        w.created("unseen_A");w.report("unseen_A","OBSOLETE_A");barrier(a,w)
        println("LATE_UNSEEN requests=${w.requests()} health=${Shield.judgeAvailability.id} verdicts=${Shield.judgeVerdicts}")
        assertFalse("late unseen A must not manufacture healthy",Shield.json().getBoolean("judgeAvailable"))
        assertEquals(0,Shield.judgeVerdicts)
    }

    @Test fun eligibilityThenReconnectBeforeEnqueueMustNotRestoreHealthy(){
        val(a,w)=start();val j=source(a)
        val field=RealtimeJudge::class.java.getDeclaredField("listener").also{it.isAccessible=true}
        val actual=field.get(j) as RealtimeJudge.Listener
        val computed=CountDownLatch(1);val forwarded=CountDownLatch(1)
        field.set(j,object:RealtimeJudge.Listener{
            override fun onVerdict(v:JudgeProtocol.Verdict)=actual.onVerdict(v)
            override fun onSummary(s:JudgeProtocol.Summary)=actual.onSummary(s)
            override fun onRuntimeState(label:String,epoch:Int)=actual.onRuntimeState(label,epoch)
            override fun onAvailabilityState(label:String,stamp:JudgeStamp)=actual.onAvailabilityState(label,stamp)
            override fun onVerdictEvidence(v:JudgeProtocol.Verdict,stamp:JudgeStamp,eligible:Boolean){
                computed.countDown()
                while(true){try{if(release.await(3,TimeUnit.SECONDS))break else error("release timeout")}catch(_:InterruptedException){}}
                actual.onVerdictEvidence(v,stamp,eligible);forwarded.countDown()
            }
            override fun onSummaryEvidence(s:JudgeProtocol.Summary,stamp:JudgeStamp,eligible:Boolean)=actual.onSummaryEvidence(s,stamp,eligible)
            override fun onObservedVerdict(v:JudgeProtocol.Verdict,epoch:Int,eligible:Boolean){
                computed.countDown()
                while(true){try{if(release.await(3,TimeUnit.SECONDS))break else error("release timeout")}catch(_:InterruptedException){}}
                actual.onObservedVerdict(v,epoch,eligible);forwarded.countDown()
            }
        })
        try{
            w.created("A");w.report("A","OLD_ELIGIBLE")
            assertTrue(computed.await(3,TimeUnit.SECONDS))
            now.addAndGet(8_100);fire(1000)
            // The owned observer queue now orders enqueues atomically. Its blocked callback also holds later state
            // notifications, but health generation invalidates synchronously BEFORE that queue. Wait for the actual
            // transport invalidation, then release and assert zero stale contribution (assertions are unchanged).
            await("transport health invalidated"){j.watchdogResets==1}
            release.countDown();assertTrue(forwarded.await(3,TimeUnit.SECONDS))
            observerDrain(a)
            executor(a).submit{}.get(3,TimeUnit.SECONDS)
            println("ENQUEUE_RACE health=${Shield.judgeAvailability.id} verdicts=${Shield.judgeVerdicts}")
            assertFalse("eligible event from invalidated health generation restored available",Shield.json().getBoolean("judgeAvailable"))
            assertEquals("no old eligible report may contribute even transiently before the second reconnect notification",0,Shield.judgeVerdicts)
        }finally{release.countDown()}
    }

    @Test fun freshReportWithoutFreshSummaryMustNotResurrectDegradedCache(){
        val(a,w)=start();w.created("A");w.report("A","OLD_NOW");w.done("A");barrier(a,w)
        fire(20_000);await("summary request"){w.requests()==2}
        w.created("S");w.push(JSONObject().put("type","response.function_call_arguments.done").put("response_id","S")
            .put("name","summarize").put("arguments",JSONObject().put("summary","OLD_SUMMARY").put("now","OLD_NOW").toString()))
        w.done("S");barrier(a,w)
        assertEquals("OLD_SUMMARY",Shield.json().getString("summary"))
        w.push(JSONObject().put("type","error").put("error",JSONObject().put("code","item_not_found").put("param","item_id")))
        barrier(a,w);assertFalse(Shield.json().getBoolean("judgeAvailable"))
        Shield.onTurn(ShieldTurn("fresh",Speaker.FAR,"שלום שוב",now.get()))
        await("fresh request"){w.requests()==3};w.created("B");w.report("B","");barrier(a,w)
        println("CACHE summary=${Shield.json().getString("summary")} now=${Shield.json().getString("now")}")
        assertEquals("no fresh summary exists","",Shield.json().getString("summary"))
        assertFalse(Shield.json().getString("now").contains("OLD_NOW"))
    }

    @Test fun emptyFreshNowMustNotReusePriorHealthyExplanationOrClaimNoRiskAtHighScore(){
        val(a,w)=start();w.created("A");w.report("A","OLD_NOW");w.done("A");barrier(a,w)
        Shield.onTurn(ShieldTurn("next",Speaker.FAR,"שלום שוב",now.get()))
        await("B request"){w.requests()==2};w.created("B");w.report("B","");w.done("B");barrier(a,w)
        assertTrue(Shield.json().getBoolean("judgeAvailable"))
        assertTrue(Shield.json().getInt("score")>=25)
        assertFalse(Shield.json().getString("now").contains("OLD_NOW"))
        assertFalse(Shield.json().getString("now").contains("לא זוהה"))
    }

    @Test fun disabledAndNoKeyAreKnownAtBeginBeforeAnyTextOrDial(){
        val failures=ArrayList<String>()
        for(mode in listOf(JudgeAvailability.DISABLED,JudgeAvailability.NO_KEY,JudgeAvailability.UNAVAILABLE,JudgeAvailability.LOADING)){
            Shield.resetForTests();assertTrue(Shield.install(rules));var calls=0
            Shield.attachJudge(initialState={mode}){l->calls++;if(mode!=JudgeAvailability.LOADING){l.onState(mode,0);null}else object:Judge{
                override fun onTurn(turn:ShieldTurn,ctx:CallContext){};override fun close(){}}}
            Shield.begin(ctx)
            println("INITIAL expected=${mode.id} actual=${Shield.judgeAvailability.id} factoryCalls=$calls")
            if(Shield.judgeAvailability!=mode)failures+="expected ${mode.id} before text but was ${Shield.judgeAvailability.id}"
            assertEquals("no network factory before speech",0,calls)
        }
        assertEquals(JudgeAvailability.DISABLED,JudgeAvailability.configured(false,false,false))
        assertEquals(JudgeAvailability.NO_KEY,JudgeAvailability.configured(true,false,true))
        assertEquals(JudgeAvailability.LOADING,JudgeAvailability.configured(true,true,true))
        assertTrue(failures.joinToString("\n"),failures.isEmpty())
    }

    @Test fun workerPausedBeforeRollingCannotLeakAcrossCloseAndNewCall(){
        var closed=false
        val(old,w)=start{closed}
        val worker=executor(old).submit<Thread>{Thread.currentThread()}.get(3,TimeUnit.SECONDS)
        lateinit var expected:String
        synchronized(old.rolling){
            w.created("OLD");w.report("OLD","OLD_CROSS_CALL")
            await("worker blocked before rolling mutation"){
                worker.state==Thread.State.BLOCKED && worker.stackTrace.any{it.className.endsWith("RollingSummary")&&it.methodName=="onVerdict"}
            }
            closed=true;Shield.end() // clear() is reentrant on this monitor; shutdownNow does not release the blocked task
            val(next,current)=start()
            current.created("NEW");current.report("NEW","NEW_CALL_NOW");current.done("NEW");barrier(next,current)
            assertTrue(Shield.json().getBoolean("judgeAvailable"));expected=Shield.json().toString()
        }
        worker.join(3000)
        assertFalse("old task must finish in bounded time",worker.isAlive)
        println("CROSS_CALL afterCloseCallbacks=${afterCloseSummary.get()} now=${Shield.json().getString("now")}")
        assertEquals("closed adapter must not publish any summary",0,afterCloseSummary.get())
        assertEquals("old task must not alter new call state",expected,Shield.json().toString())
    }
}
