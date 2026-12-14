package com.fire17.livecalltx.link

import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.diag.DiagStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds EVERY reply the read-only Genie Link sends. Pure JVM (org.json only) so GenieLinkForbiddenFieldTest
 * can serialize each reply from fake data loaded with sentinel values.
 *
 * Inputs are typed facts: booleans, counts, timestamps, dB numbers and fixed labels. No reply ever carries
 * audio/PCM, transcript text, an API key or any credential, a phone number, a contact name, a caller label,
 * or the settings host. Free text from elsewhere (exception messages, unknown commands) is never echoed.
 */
object LinkStatus {
    const val APP = "livecalltx"
    val VERBS = listOf("ping", "status", "recent", "device_key", "key_offer", "key_status", "live_poll", "live_answer", "live_event")
    /** The read-only status verbs: every reply of these is built here from numbers and fixed labels only. */
    val READ_VERBS = listOf("ping", "status", "recent")
    /** device_key: PUBLIC key material only (SPKI, its hash, a request id). key_offer/key_status: KeyOffer. */
    val KEY_VERBS = listOf("device_key", "key_offer", "key_status")
    /** v0.3.7: the "Mac (Codex)" Live route (stt/MacRelay.kt): SDP offer/answer + transcript events, nothing else. */
    val LIVE_VERBS = listOf("live_poll", "live_answer", "live_event")
    private val VERSION = Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}$""")
    private val GENIE_ID = Regex("""^agent:[A-Za-z0-9._-]{1,72}$""")

    /** What `status` reports. Every field is a number, a boolean or a fixed label. */
    data class Facts(
        val versionName: String, val versionCode: Long,
        val recordAudio: Boolean, val readPhoneState: Boolean, val accessibilityBound: Boolean,
        /** TelephonyManager.CALL_STATE_* (0/1/2) or null when unreadable. Never the number. */
        val callState: Int?, val speakerphoneOn: Boolean, val linkUptimeMs: Long,
        /** v0.3.1: whether an APIPlan key is stored on the device. A boolean ONLY: never the key, length, prefix or host. */
        val apiplanKeyPresent: Boolean = false,
    )

    private fun version(v: String) = if (VERSION.matches(v)) v else "unknown"
    private fun genie(g: String?) = if (g != null && GENIE_ID.matches(g)) g else JSONObject.NULL
    fun callStateLabel(s: Int?): String = when (s) { 0 -> "IDLE"; 1 -> "RINGING"; 2 -> "OFFHOOK"; else -> "UNKNOWN" }
    private fun num(d: Double?): Any = if (d == null || !d.isFinite()) JSONObject.NULL else Math.round(d * 1000.0) / 1000.0
    private fun str(s: String?): Any = s ?: JSONObject.NULL

    fun gates(): JSONObject = JSONObject()
        .put("REAL_AUDIO_NETWORK_ENABLED", ReleaseGate.REAL_AUDIO_NETWORK_ENABLED)
        .put("ENROLLMENT_ENABLED", ReleaseGate.ENROLLMENT_ENABLED)
        .put("LOCAL_CALIBRATION_ENABLED", ReleaseGate.LOCAL_CALIBRATION_ENABLED)

    fun hello(versionName: String, versionCode: Long, genieId: String?): JSONObject = JSONObject()
        .put("ok", true).put("app", APP).put("version", version(versionName)).put("versionCode", versionCode)
        .put("genie", genie(genieId)).put("read_only", false).put("verbs", JSONArray(VERBS))

    fun ping(versionName: String, versionCode: Long, genieId: String?): JSONObject = JSONObject()
        .put("ok", true).put("app", APP).put("version", version(versionName)).put("versionCode", versionCode)
        .put("genie", genie(genieId)).put("read_only", false)

    fun status(f: Facts): JSONObject = JSONObject()
        .put("ok", true).put("app", APP).put("version", version(f.versionName)).put("versionCode", f.versionCode)
        .put("gates", gates())
        .put("permissions", JSONObject().put("RECORD_AUDIO", f.recordAudio).put("READ_PHONE_STATE", f.readPhoneState))
        .put("accessibility_bound", f.accessibilityBound)
        .put("call_state", callStateLabel(f.callState))
        .put("speakerphone_on", f.speakerphoneOn)
        .put("link_uptime_s", (f.linkUptimeMs / 1000).coerceAtLeast(0))
        .put("apiplan_key_present", f.apiplanKeyPresent)
        // b5: the shield chain is always on the link, with or without a diag run (numbers only, never words)
        .put("shield", shield())

    fun recent(s: DiagStore.Snapshot): JSONObject = JSONObject()
        .put("ok", true).put("app", APP)
        .put("visualizer", s.viz?.let { viz(it) } ?: JSONObject.NULL)
        // b5: the last CALL run, even after a visualizer run replaced "visualizer"
        .put("last_call", s.lastCall?.let { viz(it) } ?: JSONObject.NULL)
        // b10 (lead): the judge transport counters are also with the last call's run
        .also { o -> o.optJSONObject("last_call")?.let { lc -> shield().let { sh -> JUDGE_KEYS.forEach { k -> lc.put(k, sh.get(k)) } } } }
        .put("shield", shield())
        .put("calibration", s.calibration?.let { calibration(it) } ?: JSONObject.NULL)

    private fun viz(v: DiagStore.VizRun): JSONObject = JSONObject()
        .put("started_at_ms", v.startedAtMs).put("ended_at_ms", v.endedAtMs ?: JSONObject.NULL).put("running", v.endedAtMs == null)
        .put("sources_tried", JSONArray(v.attempts.map {
            JSONObject().put("source", it.source).put("error_class", str(it.error)).put("opened", it.opened)
        }))
        .put("chosen_source", str(v.chosen)).put("far_side", v.farSide)
        .put("blocks", v.blocks).put("block_ms", 50).put("client_silenced_blocks", v.silencedBlocks)
        .put("max_db", num(v.maxDb)).put("avg_db", num(v.avgDb))
        .put("level_stride_blocks", v.levelStride)
        .put("levels_db", JSONArray(v.levelsDb.takeLast(DiagStore.MAX_LEVELS).map { num(it) }))
        // v0.2.0 Shizuku capture: path, Shizuku state, end reason (fixed labels) and each source's own numbers.
        .put("path", str(v.path)).put("shizuku_state", str(v.shizukuState)).put("shizuku_end", str(v.shizukuEnd))
        .put("call_kind", str(v.callKind)).put("plan_shape", str(v.planShape))
        .put("owner", str(v.owner)).put("viewer", str(v.viewer)).put("end_reason", str(v.endReason)).put("engine_active", str(v.engineActive))
        // v0.3.5 Live 1.1: a fixed label, a number and a boolean. Never the key, the SDP, the call handle or any text.
        .put("live_end_reason", str(v.liveEndReason)).put("live_http_status", v.liveHttpStatus ?: JSONObject.NULL)
        .put("live_updated", v.liveUpdated ?: JSONObject.NULL)
        // v0.3.6: per side (me = uplink, far = downlink) + the first failure ("FAR_POST", "ME_SIDEBAND", …).
        .put("live_me_step", str(v.liveMe?.step)).put("live_me_http", v.liveMe?.http ?: JSONObject.NULL)
        .put("live_me_end", str(v.liveMe?.end)).put("live_me_warn", str(v.liveMe?.warn))
        .put("live_far_step", str(v.liveFar?.step)).put("live_far_http", v.liveFar?.http ?: JSONObject.NULL)
        .put("live_far_end", str(v.liveFar?.end)).put("live_far_warn", str(v.liveFar?.warn))
        .put("live_first_fail", str(v.liveFirstFail))
        // v0.3.7: the Mac route's output modality per side (TEXT or AUDIO), as the Mac host reported it.
        .put("live_me_modality", str(v.liveMe?.modality)).put("live_far_modality", str(v.liveFar?.modality))
        // v0.3.8: APPSERVER when srv2's 201 said x-apiplan-live-engine: appserver (protocol §8).
        .put("live_me_engine", str(v.liveMe?.engine)).put("live_far_engine", str(v.liveFar?.engine))
        // v0.3.9: each side's route (MAC / APIPLAN) and, on the Mac route, which Codex home served it (HOME_1 / HOME_2).
        .put("live_me_route", str(v.liveMe?.route)).put("live_far_route", str(v.liveFar?.route))
        .put("live_me_home", str(v.liveMe?.home)).put("live_far_home", str(v.liveFar?.home))
        // v0.3.10: sideband frame counters per side (numbers + fixed labels only; never text).
        .also { o -> listOf("me" to "ME", "far" to "FAR").forEach { (k, side) -> frames(o, k, DiagStore.liveFrames(side)) } }
        // v0.3.11: the person's instructions: a number and a fixed label only (never the text).
        .put("live_instructions_len", DiagStore.liveInstructionsLen ?: JSONObject.NULL)
        .put("live_instructions_preset", str(DiagStore.liveInstructionsPreset))
        // v0.4.0-b2: the shield chain, numbers only (never words): final turns that reached L0 per side + the top score.
        .also { o -> shield().let { sh -> sh.keys().forEach { k -> o.put(k, sh.get(k)) } } }
        .put("per_source", JSONArray(v.perSource.map {
            JSONObject().put("source", it.source).put("blocks", it.blocks).put("client_silenced_blocks", it.silencedBlocks)
                .put("max_db", num(it.maxDb)).put("avg_db", num(it.avgDb)).put("level_stride_blocks", it.levelStride)
                .put("levels_db", JSONArray(it.levelsDb.takeLast(DiagStore.MAX_SOURCE_LEVELS).map { l -> num(l) }))
        }))

    /** b5: the shield chain, numbers and fixed labels only (never words from the call). */
    /** b6 (lead): a category id on the link is ASCII [A-Za-z0-9_] only (never Hebrew or free text); blank = none, else OTHER. */
    fun shieldLabel(category: String): String {
        if (category.isBlank()) return "none"
        val c = category.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' }.take(32)
        return if (c.isEmpty()) "OTHER" else c
    }

    private val JUDGE_KEYS = listOf("shield_judge_errors", "shield_judge_last_error", "shield_judge_ws_reconnects",
        "shield_judge_watchdog_resets", "shield_judge_inflight_ms_max",
        "shield_judge_stall_last_event", "shield_judge_stall_silence_ms", "shield_judge_stall_mutations", "shield_judge_availability", "shield_judge_available", "shield_judge_request_phase", "shield_judge_recovery_attempts",
        "shield_judge_stall_request_phase", "shield_judge_stall_ack_seen")

    fun shield(): JSONObject {
        val sh = com.fire17.livecalltx.shield.Shield
        val a = sh.assessment
        return JSONObject()
            .put("shield_turns_far", sh.turnsFar).put("shield_turns_me", sh.turnsMe)
            .put("shield_partials_scored", sh.peeks)
            .put("shield_commits_by_timeout", sh.commitsByTimeout).put("shield_commits_by_next_item", sh.commitsByNextItem)
            .put("shield_score_max", sh.scoreMax).put("shield_l0_peak", sh.l0Peak)
            .put("shield_score", a.score).put("shield_level", a.level.id).put("shield_critical", a.critical)
            .put("shield_category", shieldLabel(a.category))
            .put("shield_judge_availability", sh.judgeAvailability.id)
            .put("shield_judge_available", sh.judgeAvailability == com.fire17.livecalltx.shield.JudgeAvailability.AVAILABLE)
            .put("shield_judge_request_phase", sh.judgeRequestPhase).put("shield_judge_recovery_attempts", sh.judgeRecoveryAttempts)
            .put("shield_judge_stall_request_phase", sh.judgeStallRequestPhase).put("shield_judge_stall_ack_seen", sh.judgeStallAckSeen)
            .put("shield_judge_verdicts", sh.judgeVerdicts).put("shield_judge_last_score", sh.judgeLastScore)
            .put("shield_judge_partials_sent", sh.judgePartialsSent).put("shield_judge_replacements", sh.judgeReplacements)
            // b10: the judge transport (counts, a duration and a fixed ASCII label only)
            .put("shield_judge_errors", sh.judgeErrors).put("shield_judge_last_error", sh.judgeLastError.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' }.take(48).ifEmpty { "none" })
            .put("shield_judge_ws_reconnects", sh.judgeWsReconnects).put("shield_judge_watchdog_resets", sh.judgeWatchdogResets)
            .put("shield_judge_inflight_ms_max", sh.judgeInflightMsMax)
            // b11: at the last watchdog trip (a fixed event-type label, ms, a count; "none"/-1 = no stall)
            .put("shield_judge_stall_last_event", sh.judgeStallLastEvent.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' }.take(48).ifEmpty { "none" })
            .put("shield_judge_stall_silence_ms", sh.judgeStallSilenceMs).put("shield_judge_stall_mutations", sh.judgeStallMutations)
    }

    private fun frames(o: JSONObject, k: String, f: DiagStore.LiveFrames?) {
        val types = JSONObject(); f?.types?.forEach { (t, n) -> types.put(t, n) }
        val roles = JSONObject(); f?.roles?.forEach { (r, n) -> roles.put(r, n) }
        o.put("live_${k}_frames", f?.frames ?: 0).put("live_${k}_transcripts", f?.transcripts ?: 0)
            .put("live_${k}_text_chars", f?.textChars ?: 0L).put("live_${k}_types", types).put("live_${k}_roles", roles)
            .put("live_${k}_reply_deltas", f?.replyDeltas ?: 0).put("live_${k}_tool_calls", f?.toolCalls ?: 0)
            .put("live_${k}_ticks", f?.ticks ?: 0).put("live_${k}_windows", f?.windows ?: 0).put("live_${k}_replaced_chars", f?.replacedChars ?: 0L)
            // v0.3.14: rollovers / reconnects (counts), the last reconnect reason (fixed label), the session's age.
            .put("live_${k}_rollovers", f?.rollovers ?: 0).put("live_${k}_reconnects", f?.reconnects ?: 0)
            .put("live_${k}_last_reconnect", f?.lastReconnect ?: JSONObject.NULL)
            .put("live_${k}_session_age_s", f?.sessionStartMs?.takeIf { it > 0 }?.let { ((System.currentTimeMillis() - it) / 1000).coerceAtLeast(0) } ?: JSONObject.NULL)
            .put("live_${k}_errors", JSONObject().also { e -> f?.errors?.forEach { (c, n) -> e.put(c, n) } })
    }

    private fun calibration(c: DiagStore.CalibrationRun): JSONObject {
        val o = JSONObject().put("at_ms", c.atMs)
        val s = c.summary
        o.put("summary", if (s == null) JSONObject.NULL else JSONObject()
            .put("blocks", s.blocks).put("voiced_threshold_rms", num(s.voicedThreshold))
            .put("client_silenced_r", s.silencedR).put("client_silenced_n", s.silencedN)
            .put("voiced_step1", s.voiced1).put("voiced_step2", s.voiced2).put("voiced_step3", s.voiced3)
            .put("median_step1_db", num(s.median1Db)).put("median_step2_db", num(s.median2Db))
            .put("threshold_db", num(s.thresholdDb)).put("median_gap_db", num(s.medianGapDb))
            .put("acc_step1", num(s.acc1)).put("acc_step2", num(s.acc2)).put("acc_combined", num(s.combined))
            .put("step3_me_share", num(s.step3Me)).put("verdict", s.verdict.name))
        o.put("sources", JSONArray(c.probes.map {
            JSONObject().put("source", it.source)
                .put("build_error_class", str(it.buildError)).put("initialized", it.initialized)
                .put("start_error_class", str(it.startError)).put("recording", it.recording)
                .put("client_silenced", it.clientSilenced).put("outcome", it.outcome)
                .put("max_db", num(it.maxDb)).put("avg_db", num(it.avgDb)).put("blocks", it.blocks)
        }))
        return o
    }

    /** Unknown verb: never echo what was sent. */
    fun unknownCommand(): JSONObject = JSONObject().put("error", "unknown_cmd").put("verbs", JSONArray(VERBS))

    /** Internal failure: the exception CLASS name only (shape-checked), never its message. */
    fun failure(t: Throwable): JSONObject = JSONObject().put("error", "internal")
        .put("class", DiagStore.errorClass(t.javaClass.simpleName) ?: "OTHER_ERROR")
}
