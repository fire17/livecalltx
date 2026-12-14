package com.fire17.livecalltx

import com.fire17.livecalltx.shield.*
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.RealtimeTranscriber
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicLong

/** Independent-review regressions, raw fake transport -> actual adapter -> Shield. No post-fault transcript,
 * network/host/key access or blocking write. Assertions preserve pending-B and newest logical replay invariants.
 */
class JudgeIgnoredIdAndReplayRegressionTest {
    private class Wire:RealtimeTranscriber.Conn {
        val sent=CopyOnWriteArrayList<String>();val inbox=LinkedBlockingQueue<String>()
        @Volatile var shut=false;@Volatile var failures=0
        @Volatile var failOnce:((JSONObject)->Boolean)?=null
        override fun sendBinary(b:ByteArray){error("text only")}
        override fun sendText(s:String){
            check(!shut);val j=JSONObject(s)
            if(failOnce?.invoke(j)==true){failOnce=null;failures++;throw java.io.IOException("synthetic item write failure")}
            sent+=s
        }
        override fun read():String?{while(!shut)inbox.poll(5,TimeUnit.MILLISECONDS)?.let{return it};return null}
        override fun shutdown(){shut=true}
        fun push(j:JSONObject){inbox.put(j.toString())}
        fun event(t:String)=push(JSONObject().put("type",t))
        fun created(id:String)=push(JSONObject().put("type","response.created").put("response",JSONObject().put("id",id)))
        fun args(id:String,score:Int=10)=push(JSONObject().put("type","response.function_call_arguments.done")
            .put("name","report").put("response_id",id).put("arguments",JSONObject().put("score",score).put("now","").toString()))
        fun done(id:String,spent:Boolean=false)=push(JSONObject().put("type","response.done").put("response",JSONObject()
            .put("id",id).put("status","completed").put("output",if(spent)JSONArray().put(JSONObject()
                .put("id","spent_fc_B").put("type","function_call")) else JSONArray())))
        fun requests()=sent.map{JSONObject(it)}.count{it.optString("type")=="response.create"}
        fun mutations()=sent.map{JSONObject(it)}.count{it.optString("type").startsWith("conversation.item.")}
        fun items()=sent.map{JSONObject(it)}.filter{it.optString("type")=="conversation.item.create"}.map{it.getJSONObject("item")}
        fun text(item:JSONObject)=item.getJSONArray("content").getJSONObject(0).getString("text")
    }
    private val root=File(System.getProperty("lctx.project"))
    private val cfg=JudgeProtocol.Config.parse(File(root,"src/main/assets/shield/judge.json").readText())
    private val now=AtomicLong(1_000_000)
    private val wires=CopyOnWriteArrayList<Wire>();private lateinit var adapter:RealtimeJudgeAdapter
    private val tasks=CopyOnWriteArrayList<Pair<Long,()->Unit>>()
    private val timer=LiveCall.Timer{ms,f->val e=ms to f;tasks+=e;{tasks.remove(e);Unit}}
    private val ctx=CallContext(direction=CallContext.Direction.INCOMING,known=false,kind=CallContext.NumberKind.LOCAL)
    private val source:RealtimeJudge get()=RealtimeJudgeAdapter::class.java.getDeclaredField("judge").let{it.isAccessible=true;it.get(adapter) as RealtimeJudge}
    private fun await(label:String,f:()->Boolean){val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);while(!f()){if(System.nanoTime()>end)fail("timeout: $label");Thread.sleep(2)}}
    private fun drain(){
        for(pair in listOf(source to "observer",adapter to "notifications")){
            val e=pair.first.javaClass.getDeclaredField(pair.second).let{it.isAccessible=true;it.get(pair.first) as ExecutorService}
            if(!e.isShutdown)e.submit{}.get(4,TimeUnit.SECONDS)
        }
    }
    private fun barrier(w:Wire){
        val m=if(source.lastServerEvent=="rate_limits_updated")"conversation.item.done" else "rate_limits.updated"
        w.event(m);await("reader marker"){source.lastServerEvent==JudgeProtocol.label(m)};drain()
    }
    private fun speak(id:String,speaker:Speaker,text:String)=Shield.onTurn(ShieldTurn(id,speaker,text,now.get()))
    private fun partial(text:String)=Shield.onPartial(ShieldTurn("live",Speaker.FAR,text,now.get()))
    @Before fun setup(){
        Shield.resetForTests();assertTrue(Shield.install(File(root,"src/main/assets/shield/rules.json").readText()))
        Shield.attachJudge{l->RealtimeJudgeAdapter("wss://fake.invalid","FAKE",cfg,l,
            dialer=RealtimeTranscriber.Dialer{_,_->RealtimeTranscriber.Dial.Ok(Wire().also{wires+=it})},timer=timer,clock={now.get()}).also{adapter=it}}
        Shield.begin(ctx);speak("initial",Speaker.FAR,"hello")
        await("dial"){wires.size==1&&wires[0].sent.isNotEmpty()}
    }
    @After fun close(){Shield.resetForTests()}
    private fun readyFirst():Wire {
        val w=wires[0];w.event("session.updated");await("request A"){w.requests()==1};barrier(w);return w
    }
    private fun finishA(w:Wire){w.created("A");w.args("A");w.done("A");barrier(w);assertTrue(Shield.json().getBoolean("judgeAvailable"))}
    private fun pendingClientId():String?=RealtimeJudge::class.java.getDeclaredField("inFlightEventId").let{it.isAccessible=true;it.get(source) as String?}
    private fun ignoredSchedule(beforeReady:Boolean){
        val w=wires[0];val expectedRequests:Int
        if(beforeReady){
            w.created("IGNORED_X");barrier(w)
            readyFirst();expectedRequests=1
        }else{
            readyFirst();finishA(w)
            w.push(JSONObject().put("type","error").put("error",JSONObject().put("code","item_not_found").put("param","item_id")))
            barrier(w);assertFalse(Shield.json().getBoolean("judgeAvailable"))
            assertEquals("idle",source.requestPhase)
            w.created("IGNORED_X");barrier(w)
            speak("B",Speaker.FAR,"hello again");await("request B"){w.requests()==2};expectedRequests=2
        }
        val b=pendingClientId();val verdicts=Shield.judgeVerdicts;val peak=Shield.scoreMax
        speak("queuedC",Speaker.ME,"queued committed turn")
        val before=w.mutations()
        w.created("IGNORED_X");w.args("IGNORED_X",90);w.done("IGNORED_X");barrier(w)
        val failures=ArrayList<String>()
        if(pendingClientId()!=b||source.requestPhase!="requested")failures+="B lost/rebound: expected requested $b; actual ${source.requestPhase}/${pendingClientId()}"
        if(w.requests()!=expectedRequests)failures+="C dispatched before matching done(B)"
        if(w.mutations()!=before)failures+="mutations escaped before matching done(B)"
        if(Shield.judgeVerdicts!=verdicts||Shield.scoreMax!=peak)failures+="ignored X contributed L1/history"
        if(Shield.json().getBoolean("judgeAvailable"))failures+="ignored X manufactured healthy"
        println("IGNORED beforeReady=$beforeReady requests=${w.requests()} phase=${source.requestPhase} verdicts=${Shield.judgeVerdicts} healthy=${Shield.json().getBoolean("judgeAvailable")}")
        w.created("CURRENT_B");w.args("CURRENT_B");w.done("CURRENT_B");barrier(w)
        if(w.requests()!=expectedRequests+1)failures+="matching current B failed to dispatch exactly one queued C"
        if(Shield.judgeVerdicts!=verdicts+1||!Shield.json().getBoolean("judgeAvailable"))failures+="current acknowledged B failed normal recovery"
        assertTrue(failures.joinToString("\n"),failures.isEmpty())
    }
    @Test fun createdWhileIdleMustNeverBecomeFreshAcknowledgementOfB()=ignoredSchedule(false)
    @Test fun createdBeforeSessionReadyMustNeverBecomeFreshAcknowledgementOfB()=ignoredSchedule(true)

    @Test fun ignoredCreatedHistoryIsBoundedByQuarantiningRatherThanForgettingIds(){
        val w=readyFirst();finishA(w)
        for(i in 0 until RealtimeJudge.MAX_TRACKED_RESPONSE_IDS)w.created("ignored_$i")
        await("bounded history quarantines connection"){
            w.shut&&source.openSessions==0&&tasks.any{it.first==RealtimeJudge.RECOVERY_BACKOFF_MS}
        }
        drain()
        assertEquals("correlation_history_full",source.lastError)
        assertEquals(1,source.recoveryAttempts)
        assertTrue(source.maxTrackedResponseIds<=RealtimeJudge.MAX_TRACKED_RESPONSE_IDS)
        assertFalse(Shield.json().getBoolean("judgeAvailable"))
        println("ID_HISTORY max=${source.maxTrackedResponseIds} recoveries=${source.recoveryAttempts}")
    }

    @Test fun oversizedOpaqueIdIsQuarantinedNotTruncatedOrStored(){
        val w=readyFirst()
        val oversized="X".repeat(RealtimeJudge.MAX_RESPONSE_ID_CHARS+1)
        w.created(oversized)
        await("invalid ID quarantines connection"){
            w.shut&&source.openSessions==0&&tasks.any{it.first==RealtimeJudge.RECOVERY_BACKOFF_MS}
        }
        drain()
        assertEquals("invalid_response_id",source.lastError)
        assertEquals(0,source.maxTrackedResponseIds)
        assertEquals(1,source.recoveryAttempts)
        assertFalse(Shield.json().getBoolean("judgeAvailable"))
    }

    private fun replayFault(mode:String,multipleSpeakers:Boolean=false){
        val old=readyFirst();finishA(old)
        partial("OLD_PARTIAL");await("report over old live item"){old.requests()==2}
        old.created("B");barrier(old)
        val oldLive=old.items().first{it.optString("id").startsWith("sh_p")}.getString("id")
        partial("NEW_LATEST_PARTIAL")
        speak("commitUser",Speaker.ME,"COMMITTED_USER") // committed STATE must survive a failed queued create
        if(multipleSpeakers)Shield.onPartial(ShieldTurn("meLive",Speaker.ME,"ME_LATEST_PARTIAL",now.get()))
        old.failOnce={j->
            when(mode){
                "live_delete"->j.optString("type")=="conversation.item.delete"&&j.optString("item_id")==oldLive
                "live_create"->j.optString("type")=="conversation.item.create"&&j.optJSONObject("item")?.let{
                    it.optString("id").startsWith("sh_p")&&old.text(it).contains("NEW_LATEST_PARTIAL")}==true
                "queued_create"->j.optString("type")=="conversation.item.create"&&j.optJSONObject("item")?.let{old.text(it).contains("COMMITTED_USER")}==true
                "output_delete"->j.optString("type")=="conversation.item.delete"&&j.optString("item_id")=="spent_fc_B"
                else->false
            }
        }
        old.args("B");old.done("B",spent=mode=="output_delete")
        await("exact item fault + recovery scheduled"){
            old.failures==1&&old.shut&&source.openSessions==0&&tasks.any{it.first==RealtimeJudge.RECOVERY_BACKOFF_MS}
        }
        assertEquals("send_failed",source.lastError);assertEquals(1,source.recoveryAttempts)
        // NO NEW TRANSCRIPT from here: reconnect must rebuild from latest logical STATE, not old socket/ops.
        tasks.filter{it.first==RealtimeJudge.RECOVERY_BACKOFF_MS}.forEach{tasks.remove(it);it.second()}
        await("new socket"){wires.size==2&&wires[1].sent.isNotEmpty()}
        val fresh=wires[1];fresh.event("session.updated");await("replayed request"){fresh.requests()==1};barrier(fresh)
        val live=fresh.items().filter{it.optString("id").startsWith("sh_p")}.map{fresh.text(it)}
        val committed=fresh.items().filter{it.optString("id").startsWith("sh_t")}.map{fresh.text(it)}
        val failures=ArrayList<String>()
        val expectedLive=if(multipleSpeakers)2 else 1
        if(live.size!=expectedLive||live.count{it.contains("NEW_LATEST_PARTIAL")}!=1)failures+="newest partial lost on $mode: $live"
        if(multipleSpeakers&&live.count{it.contains("ME_LATEST_PARTIAL")}!=1)failures+="other speaker's newest partial lost: $live"
        if(live.any{it.contains("OLD_PARTIAL")})failures+="old partial replayed on $mode"
        if(committed.none{it.contains("hello")}||committed.none{it.contains("COMMITTED_USER")})failures+="committed turns lost on $mode: $committed"
        if(fresh.sent.map{JSONObject(it)}.any{it.optString("type")=="conversation.item.delete"})failures+="stale delete on fresh session"
        if(Shield.json().getBoolean("judgeAvailable"))failures+="session ready marked healthy before a report"
        fresh.created("C");fresh.args("C");fresh.done("C");barrier(fresh)
        println("REPLAY mode=$mode newest=${live.any{it.contains("NEW_LATEST_PARTIAL")}} old=${live.any{it.contains("OLD_PARTIAL")}} committed=${committed.size} healthy=${Shield.json().getBoolean("judgeAvailable")}")
        if(!Shield.json().getBoolean("judgeAvailable"))failures+="valid report on correctly replayed input cannot restore health"
        assertTrue(failures.joinToString("\n"),failures.isEmpty())
    }
    @Test fun failedLiveDeleteDuringFlushMustReplayNewestWithoutAnyNewSpeech()=replayFault("live_delete")
    @Test fun failedLiveCreateDuringFlushMustReplayNewestAndCommittedTurns()=replayFault("live_create")
    @Test fun failedQueuedCreateBeforeFlushLiveMustNotLosePendingPartial()=replayFault("queued_create")
    @Test fun failedOutputDeleteBeforeFlushLiveMustNotLosePendingPartial()=replayFault("output_delete")
    @Test fun failedFirstSpeakerDeleteMustPreserveNewestPartialsForBothSpeakers()=replayFault("live_delete",true)
}
