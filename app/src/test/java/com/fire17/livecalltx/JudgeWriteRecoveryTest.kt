package com.fire17.livecalltx

import com.fire17.livecalltx.shield.*
import com.fire17.livecalltx.link.LinkStatus
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.RealtimeTranscriber
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicLong

/** Bounded THROWN-write tests only. No permanently blocking write, real socket, key or provider call. */
class JudgeWriteRecoveryTest {
    private class Wire(private val failType: String? = null) : RealtimeTranscriber.Conn {
        val sent=CopyOnWriteArrayList<String>(); val inbox=LinkedBlockingQueue<String>()
        @Volatile var shut=false; @Volatile var failures=0
        override fun sendText(s:String) {
            check(!shut)
            if(JSONObject(s).optString("type")==failType && failures==0) {
                failures++; throw java.io.IOException("DO_NOT_EXPORT_PRIVATE_MESSAGE_OR_IDS")
            }
            sent+=s
        }
        override fun sendBinary(b:ByteArray){error("text only")}
        override fun read():String? {while(!shut)inbox.poll(5,TimeUnit.MILLISECONDS)?.let{return it};return null}
        override fun shutdown(){shut=true}
        fun event(t:String)=inbox.put(JSONObject().put("type",t).toString())
        fun requests()=sent.map{JSONObject(it)}.count{it.optString("type")=="response.create"}
        fun reject() {
            val id=sent.map{JSONObject(it)}.last{it.optString("type")=="response.create"}.getString("event_id")
            inbox.put(JSONObject().put("type","error").put("error",JSONObject()
                .put("code","conversation_already_has_active_response").put("event_id",id)).toString())
        }
        fun report(id:String,score:Int) {
            inbox.put(JSONObject().put("type","response.created").put("response",JSONObject().put("id",id)).toString())
            inbox.put(JSONObject().put("type","response.function_call_arguments.done").put("response_id",id).put("name","report")
                .put("arguments",JSONObject().put("score",score).put("now","").toString()).toString())
            inbox.put(JSONObject().put("type","response.done").put("response",JSONObject().put("id",id).put("status","completed")).toString())
        }
    }
    private val root=File(System.getProperty("lctx.project"))
    private val cfg=JudgeProtocol.Config.parse(File(root,"src/main/assets/shield/judge.json").readText())
    private val clock=AtomicLong(1_000_000)
    private val wires=CopyOnWriteArrayList<Wire>(); private val judges=CopyOnWriteArrayList<RealtimeJudge>()
    private val openAtDial=CopyOnWriteArrayList<Int>()
    private val tasks=CopyOnWriteArrayList<Pair<Long,()->Unit>>()
    private val timer=LiveCall.Timer{ms,f->val e=ms to f;tasks+=e;{tasks.remove(e);Unit}}
    private val reports=CopyOnWriteArrayList<Int>()
    private val plan=HashMap<Int,String>()
    private val dialer=RealtimeTranscriber.Dialer{_,_->
        openAtDial+=judges.sumOf{it.openSessions}
        RealtimeTranscriber.Dial.Ok(Wire(plan[wires.size]).also{wires+=it})
    }
    private val listener=object:RealtimeJudge.Listener {
        override fun onVerdict(v:JudgeProtocol.Verdict){reports+=v.score}
        override fun onSummary(s:JudgeProtocol.Summary){}
    }
    private fun await(label:String,f:()->Boolean){val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(!f()){if(System.nanoTime()>until)fail("timeout: $label");Thread.sleep(2)}}
    private fun fire(ms:Long)=tasks.filter{it.first==ms}.forEach{tasks.remove(it);it.second()}
    private fun source():RealtimeJudge=RealtimeJudge("wss://fake.invalid","FAKE",cfg,listener,dialer,timer,{clock.get()}).also{judges+=it;it.start()}
    private fun ready(i:Int):Wire {
        await("dial $i"){wires.size>i && wires[i].sent.isNotEmpty()}
        return wires[i].also{it.event("session.updated")}
    }
    private fun next(i:Int):Wire {
        await("only one recovery scheduled"){judges.all{it.openSessions==0} && tasks.any{it.first==RealtimeJudge.RECOVERY_BACKOFF_MS}}
        assertEquals(1,tasks.count{it.first==RealtimeJudge.RECOVERY_BACKOFF_MS})
        fire(RealtimeJudge.RECOVERY_BACKOFF_MS)
        return ready(i)
    }
    @After fun cleanup(){judges.forEach{assertTrue(it.maxLiveSessions<=1);it.close()};Shield.resetForTests();assertTrue(openAtDial.all{it==0})}

    @Test fun failedResponseCreateIsNotRecordedAsWrittenAndReplayResumes() {
        plan[0]="response.create"
        val j=source();val old=ready(0)
        j.onTurn(JudgeProtocol.Speaker.CALLER,"hello")
        await("failed response closes transport"){old.shut}
        assertEquals(1,j.errors);assertEquals("send_failed",j.lastError)
        assertEquals(0,j.responseCreatesWritten);assertEquals("idle",j.requestPhase)
        assertEquals(0,old.requests());assertEquals(1,j.recoveryAttempts)
        j.onPartial(JudgeProtocol.Speaker.USER,"newest partial")
        val fresh=next(1);await("replay report"){fresh.requests()==1}
        assertEquals(1,j.responseCreatesWritten)
        fresh.report("B",40);await("verdict resumes"){reports==listOf(40)}
        assertEquals(1,j.recoveryAttempts);assertEquals(1,j.errors)
    }

    @Test fun rejectionWriteFailureAndWatchdogShareOneThreeAttemptBudget() {
        plan[1]="response.create"
        val j=source();val a=ready(0)
        j.onTurn(JudgeProtocol.Speaker.CALLER,"hello");await("request A"){a.requests()==1}
        a.reject();await("rejection closes"){a.shut}
        val b=next(1);await("write failure closes"){b.shut}
        assertEquals(2,j.recoveryAttempts);assertEquals(2,j.errors);assertEquals("send_failed",j.lastError)
        assertEquals(1,j.responseCreatesWritten) // A wrote; B threw and must not be counted
        val c=next(2);await("C request"){c.requests()==1}
        clock.addAndGet(8_100);fire(1000);await("watchdog closes C"){c.shut}
        assertEquals(3,j.recoveryAttempts);assertEquals(1,j.watchdogResets)
        val d=next(3);await("D request"){d.requests()==1}
        d.reject();await("gave up"){j.gaveUp}
        await("D closed"){d.shut}
        assertEquals("gave_up",j.lastError);assertEquals(3,j.recoveryAttempts);assertEquals(3,j.reconnects)
        assertEquals(4,wires.size)
        assertFalse(tasks.any{it.first==RealtimeJudge.RECOVERY_BACKOFF_MS})
    }

    @Test fun failedSessionUpdateDoesNotHangBeforeReadyOrCreateAnotherRetryPath() {
        plan[0]="session.update"
        val j=source()
        await("failed handshake write"){wires.isNotEmpty() && wires[0].shut}
        j.onTurn(JudgeProtocol.Speaker.CALLER,"queued while disconnected")
        assertEquals(1,j.errors);assertEquals("send_failed",j.lastError)
        assertEquals(0,j.responseCreatesWritten);assertEquals(1,j.recoveryAttempts)
        val fresh=next(1);await("queued turn replayed"){fresh.requests()==1}
        fresh.report("fresh",10);await("resumed"){reports==listOf(10)}
    }

    @Test fun productionAdapterSurfacesWriteFailureAndOnlyFreshReportRestoresAvailable() {
        plan[0]="response.create"
        Shield.resetForTests();assertTrue(Shield.install(File(root,"src/main/assets/shield/rules.json").readText()))
        Shield.attachJudge{l->RealtimeJudgeAdapter("wss://fake.invalid","FAKE",cfg,l,dialer=dialer,timer=timer,clock={clock.get()})}
        Shield.begin(CallContext.NONE)
        Shield.onTurn(ShieldTurn("a",Speaker.FAR,"שלום, אני מהבנק",0L))
        ready(0) // actual session.updated permits the queued response.create to be attempted
        await("write failure visible"){Shield.judgeErrors==1 && Shield.judgeAvailability==JudgeAvailability.RECONNECTING}
        val sh=LinkStatus.shield()
        assertEquals("send_failed",sh.getString("shield_judge_last_error"))
        assertFalse(sh.getBoolean("shield_judge_available"));assertEquals("idle",sh.getString("shield_judge_request_phase"))
        assertFalse(sh.toString().contains("DO_NOT_EXPORT"))
        val peak=Shield.scoreMax;val l0=Shield.l0Peak
        await("recovery timer"){tasks.any{it.first==RealtimeJudge.RECOVERY_BACKOFF_MS}}
        fire(RealtimeJudge.RECOVERY_BACKOFF_MS)
        val fresh=ready(1);await("fresh request"){fresh.requests()==1}
        assertFalse("session ready is still not healthy",Shield.json().getBoolean("judgeAvailable"))
        fresh.report("accepted",10)
        await("fresh qualified report"){Shield.json().getBoolean("judgeAvailable")}
        assertEquals(l0,Shield.l0Peak);assertEquals(peak,Shield.scoreMax)
    }
}
