package com.fire17.livecalltx.diag

import com.fire17.livecalltx.calibration.ProbeResult
import com.fire17.livecalltx.calibration.Summary
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * In-memory, numbers-only record of the LAST visualizer run and the LAST calibration + source probe,
 * read by the Genie Link's `recent` verb. Pure JVM (no Android types) so it is unit-tested.
 *
 * Holds ONLY: fixed source labels (mapped from MediaRecorder.AudioSource ints, never free text),
 * exception CLASS names (shape-checked), booleans, counts, timestamps and dB levels. Never samples,
 * never strings from the call, the transcript, settings or the key store. Nothing is written to disk.
 */
object DiagStore {
    const val MAX_LEVELS = 600
    private const val FLOOR_DB = -90.0

    /** MediaRecorder.AudioSource values -> fixed labels. Anything else is "OTHER". */
    /** v0.2.1: not a MediaRecorder source: the far side of a VoIP call, captured by the playback AudioPolicy. */
    const val SOURCE_PLAYBACK = 1000
    private val SOURCE_LABELS = mapOf(0 to "DEFAULT", 1 to "MIC", 2 to "VOICE_UPLINK", 3 to "VOICE_DOWNLINK",
        4 to "VOICE_CALL", 5 to "CAMCORDER", 6 to "VOICE_RECOGNITION", 7 to "VOICE_COMMUNICATION", 9 to "UNPROCESSED",
        SOURCE_PLAYBACK to "PLAYBACK_CAPTURE")
    fun sourceLabel(source: Int): String = SOURCE_LABELS[source] ?: "OTHER"

    private val CLASS_NAME = Regex("""^[A-Z][A-Za-z0-9]{0,62}(Exception|Error)$""")
    /** Only a plain Java-style exception class name passes; anything else becomes a fixed label. */
    fun errorClass(name: String?): String? = when {
        name == null -> null
        CLASS_NAME.matches(name) -> name
        else -> "OTHER_ERROR"
    }

    fun db(rms: Double): Double = if (!(rms > 0.0) || !rms.isFinite()) FLOOR_DB else (20 * log10(rms / 32768.0)).coerceIn(FLOOR_DB, 0.0)
    private fun round1(d: Double): Double = Math.round(d * 10.0) / 10.0

    /** Fixed upper-case labels only (path, Shizuku state, end reason); anything else becomes "OTHER". */
    private val FIXED = Regex("""^[A-Z][A-Z0-9_]{0,31}$""")
    fun fixedLabel(name: String?): String? = when {
        name == null -> null
        FIXED.matches(name) -> name
        else -> "OTHER"
    }

    // ---------------- visualizer ----------------
    data class VizAttempt(val source: String, val error: String?, val opened: Boolean)
    /** v0.2.0: one capture source's own level history (Shizuku path: VOICE_UPLINK = me, VOICE_DOWNLINK = far side). */
    data class VizSource(val source: String, val blocks: Long, val silencedBlocks: Long, val maxDb: Double?, val avgDb: Double?,
        val levelStride: Int, val levelsDb: List<Double>)
    data class VizRun(
        val startedAtMs: Long, val endedAtMs: Long?, val attempts: List<VizAttempt>, val chosen: String?, val farSide: Boolean,
        val blocks: Long, val silencedBlocks: Long, val maxDb: Double?, val avgDb: Double?, val levelStride: Int, val levelsDb: List<Double>,
        val path: String? = null, val shizukuState: String? = null, val shizukuEnd: String? = null,
        val perSource: List<VizSource> = emptyList(), val callKind: String? = null, val planShape: String? = null,
        val owner: String? = null, val viewer: String? = null, val endReason: String? = null, val engineActive: String? = null,
        /** v0.3.5 Live 1.1: fixed end label, the signaling HTTP status (a number), whether session.updated came. */
        val liveEndReason: String? = null, val liveHttpStatus: Int? = null, val liveUpdated: Boolean? = null,
        /** v0.3.6: each side's Live status (ME = uplink, FAR = downlink) + the first failure. Labels/numbers only. */
        val liveMe: LiveSide? = null, val liveFar: LiveSide? = null, val liveFirstFail: String? = null,
    )
    /** step: POST, SIDEBAND, UPDATE, ICE, OK. http: the signaling status. end: fixed reason. warn: SPOKE / NO_UPDATE. */
    data class LiveSide(val step: String?, val http: Int?, val end: String?, val warn: String?, val modality: String? = null,
        val engine: String? = null, val route: String? = null, val home: String? = null)

    /** Numbers-only level history: bucket means, stride doubles so at most [cap] values are kept. */
    private class Track(private val cap: Int) {
        var blocks = 0L; var silenced = 0L; var max = Double.NEGATIVE_INFINITY; var sum = 0.0
        val levels = ArrayList<Double>(); var stride = 1; var bucketSum = 0.0; var bucketN = 0
        fun add(levelDb: Double, isSilenced: Boolean) {
            val d = if (levelDb.isFinite()) levelDb.coerceIn(FLOOR_DB, 0.0) else FLOOR_DB
            blocks++; if (isSilenced) silenced++
            if (d > max) max = d
            sum += d; bucketSum += d; bucketN++
            if (bucketN >= stride) {
                levels += round1(bucketSum / bucketN); bucketSum = 0.0; bucketN = 0
                if (levels.size >= cap) {
                    val merged = levels.chunked(2).map { round1(it.average()) }
                    levels.clear(); levels.addAll(merged); stride *= 2
                }
            }
        }
        fun view(source: String) = VizSource(source, blocks, silenced, if (blocks > 0) round1(max) else null,
            if (blocks > 0) round1(sum / blocks) else null, stride,
            (levels + (if (bucketN > 0) listOf(round1(bucketSum / bucketN)) else emptyList())).takeLast(cap))
    }
    const val MAX_SOURCE_LEVELS = 300
    private val sourceTracks = LinkedHashMap<Int, Track>()
    private val vizOpenedSources = HashSet<Int>()
    private var vizPathLabel: String? = null
    private var vizShizukuState: String? = null
    private var vizShizukuEnd: String? = null
    private var vizCallKindLabel: String? = null
    private var vizOwnerLabel: String? = null
    private var vizEndReasonLabel: String? = null
    private var vizEngineLabel: String? = null
    private var vizLiveEndLabel: String? = null
    private var vizLiveHttp: Int? = null
    private var vizLiveUpdated: Boolean? = null
    private val vizLiveSides = HashMap<String, LiveSide>()
    /** v0.3.10: per side, every sideband frame counted: type histogram, transcripts, text length, roles. Numbers only. */
    class LiveFrames {
        var frames = 0; var transcripts = 0; var textChars = 0L; var replyDeltas = 0; var toolCalls = 0
        var ticks = 0; var windows = 0; var replacedChars = 0L
        var rollovers = 0; var reconnects = 0; var lastReconnect: String? = null; var sessionStartMs = 0L
        val errors = java.util.TreeMap<String, Int>()
        val types = java.util.TreeMap<String, Int>(); val roles = java.util.TreeMap<String, Int>()
    }
    private val vizLiveFrames = HashMap<String, LiveFrames>()
    /** v0.3.11: the person's instructions: their LENGTH and a fixed preset label only (never the text). */
    @Volatile var liveInstructionsLen: Int? = null; private set
    @Volatile var liveInstructionsPreset: String? = null; private set
    @Synchronized fun vizLiveInstructions(len: Int, preset: String) {
        liveInstructionsLen = len.coerceIn(0, 24_000)
        liveInstructionsPreset = if (preset in setOf("TRANSCRIBE", "DESCRIBE", "SUMMARIZE", "CUSTOM")) preset else "CUSTOM"
    }
    private var vizLiveFirstFail: String? = null
    private var vizViewerLabel: String? = null
    private var vizPlanShapeLabel: String? = null

    private var vizStarted = 0L
    private var vizEnded: Long? = null
    private val vizTried = ArrayList<Pair<Int, String?>>()
    private var vizChosenSource: Int? = null
    private var vizFar = false
    private var vizBlocks = 0L
    private var vizSilenced = 0L
    private var vizMax = Double.NEGATIVE_INFINITY
    private var vizDbSum = 0.0
    private val levels = ArrayList<Double>()
    private var stride = 1
    private var bucketSum = 0.0
    private var bucketN = 0
    private var hasViz = false

    /** v0.3.4: true while a run is open (begun and not ended): a call's own run must not be wiped by a later begin. */
    @Synchronized fun vizRunOpen(): Boolean = hasViz && vizEnded == null
    /** v0.3.4: opens a run unless one is already open for this call (keeps call_kind / engine_active recorded so far). */
    @Synchronized fun vizEnsure(now: Long = System.currentTimeMillis()) { if (!vizRunOpen()) vizBegin(now) }

    @Synchronized fun vizBegin(now: Long = System.currentTimeMillis(), call: Boolean = false) {
        // b5 (lead: the visualizer replaced the call run on Tami's phone): the last CALL run is kept aside, so the Genie
        // Link still shows what the call did after a visualizer run (numbers and fixed labels only, same as the run).
        if (hasViz && isCallRun()) lastCallRun = buildViz()
        vizIsCall = call
        hasViz = true; vizStarted = now; vizEnded = null; vizTried.clear(); vizChosenSource = null; vizFar = false
        sourceTracks.clear(); vizOpenedSources.clear(); vizPathLabel = null; vizShizukuState = null; vizShizukuEnd = null
        vizCallKindLabel = null; vizPlanShapeLabel = null; vizOwnerLabel = null; vizViewerLabel = null; vizEndReasonLabel = null; vizEngineLabel = null
        vizLiveEndLabel = null; vizLiveHttp = null; vizLiveUpdated = null; vizLiveSides.clear(); vizLiveFirstFail = null; vizLiveFrames.clear(); liveInstructionsLen = null; liveInstructionsPreset = null
        vizBlocks = 0; vizSilenced = 0; vizMax = Double.NEGATIVE_INFINITY; vizDbSum = 0.0
        levels.clear(); stride = 1; bucketSum = 0.0; bucketN = 0
    }
    @Synchronized fun vizTry(source: Int) { if (vizTried.size < 16) vizTried += source to null }
    @Synchronized fun vizError(source: Int, exceptionClass: String?) {
        val i = vizTried.indexOfLast { it.first == source }
        if (i >= 0) vizTried[i] = source to errorClass(exceptionClass)
    }
    @Synchronized fun vizChosen(source: Int, farSide: Boolean) { vizChosenSource = source; vizFar = farSide }
    /** v0.2.0: a source that delivered audio (the Shizuku path opens VOICE_UPLINK and VOICE_DOWNLINK together). */
    @Synchronized fun vizOpened(source: Int) { vizOpenedSources += source }
    /** v0.2.0: which capture path ran: SHIZUKU_SHELL or APP_FALLBACK. */
    @Synchronized fun vizPath(label: String) { vizPathLabel = fixedLabel(label) }
    /** v0.2.0: NOT_INSTALLED / NOT_RUNNING / PERMISSION_NEEDED / CONNECTED. */
    @Synchronized fun vizShizuku(state: String) { vizShizukuState = fixedLabel(state) }
    /** v0.2.0: why the Shizuku session ended (a RecordingFailure name or a fixed end label). */
    @Synchronized fun vizShizukuEnd(reason: String) { vizShizukuEnd = fixedLabel(reason) }
    /** v0.3.1: who owns the one capture session (WATCHER / VISUALIZER), and whether a viewer attached (VIEWER_ATTACHED). */
    @Synchronized fun vizOwner(owner: String) { vizOwnerLabel = fixedLabel(owner) }
    @Synchronized fun vizViewer(state: String) { vizViewerLabel = fixedLabel(state) }
    /** v0.3.1: why the call session ended (CALL_ENDED, STOP_TAP, NOT_THIS_CALL, VIEWER_PAUSE, BINDER_DIED, ...). */
    @Synchronized fun vizEndReason(reason: String) { vizEndReasonLabel = fixedLabel(reason) }
    /** v0.3.4: the transcription engine ACTUALLY running (REALTIME / LIVE, confirmed by the server). */
    @Synchronized fun vizEngine(engine: String) { vizEngineLabel = fixedLabel(engine) }
    /** v0.3.5: a Live 1.1 attempt starts (fresh live_* fields; live_updated = false until session.updated). */
    @Synchronized fun vizLiveBegin() { vizLiveEndLabel = null; vizLiveHttp = null; vizLiveUpdated = false; vizLiveSides.clear(); vizLiveFirstFail = null; vizLiveFrames.clear(); liveInstructionsLen = null; liveInstructionsPreset = null }
    /** v0.3.6: one side's Live status (side = ME / FAR). Only the given fields change. The first non-HUNG_UP end is
     * recorded as live_first_fail = "<SIDE>_<STEP>" (which step failed first). */
    @Synchronized fun vizLiveSide(side: String, step: String? = null, http: Int? = null, end: String? = null, warn: String? = null,
        modality: String? = null, engine: String? = null, route: String? = null, home: String? = null) {
        if (side != "ME" && side != "FAR") return
        val o = vizLiveSides[side] ?: LiveSide(null, null, null, null)
        val e = end?.let { fixedLabel(it) }
        vizLiveSides[side] = LiveSide(step?.let { fixedLabel(it) } ?: o.step, http?.coerceIn(0, 999) ?: o.http,
            if (o.end == null) e else o.end, warn?.let { fixedLabel(it) } ?: o.warn,
            modality?.takeIf { it == "text" || it == "audio" }?.uppercase() ?: o.modality,
            engine?.takeIf { it == "appserver" || it == "realtime21" || it == "4o_stream" }?.uppercase() ?: o.engine,
            route?.takeIf { it == "MAC" || it == "APIPLAN" } ?: o.route,
            home?.takeIf { it == "1" || it == "2" }?.let { "HOME_$it" } ?: o.home)
        if (e != null && e != "HUNG_UP" && vizLiveFirstFail == null) vizLiveFirstFail = fixedLabel("${side}_${vizLiveSides[side]?.step ?: "START"}")
    }
    /** The signaling POST's HTTP status: a number only (0 = no connection). */
    @Synchronized fun vizLiveHttp(status: Int) { vizLiveHttp = status.coerceIn(0, 999) }
    @Synchronized fun vizLiveUpdated(updated: Boolean) { vizLiveUpdated = updated }
    private val FRAME_TYPES = setOf("started", "transcript", "ended", "input_delta", "input_done", "output_transcript", "other",
        // v0.3.12 Realtime 2.1 event labels (fixed names from Realtime21Call)
        "session_created", "session_updated", "error", "input_audio_buffer_speech_started", "input_audio_buffer_speech_stopped",
        "input_audio_buffer_committed", "response_created", "response_done", "response_function_call_arguments_done",
        "reply_delta", "reply_done")
    /** v0.3.12: a per-side counter ("reply_deltas" / "tool_calls"). */
    @Synchronized fun vizLiveCount(side: String, what: String, n: Int = 1) {
        if (side != "ME" && side != "FAR") return
        val f = vizLiveFrames.getOrPut(side) { LiveFrames() }
        when (what) {
            "reply_deltas" -> f.replyDeltas++; "tool_calls" -> f.toolCalls++
            "ticks" -> f.ticks++; "windows" -> f.windows++; "replaced_chars" -> f.replacedChars += n.coerceIn(0, 99_999)
            "rollovers" -> f.rollovers++; "reconnects" -> f.reconnects++
        }
    }
    /** v0.3.14: why a side last reconnected (a fixed label). */
    @Synchronized fun vizLiveReconnectReason(side: String, reason: String) {
        if (side != "ME" && side != "FAR") return
        vizLiveFrames.getOrPut(side) { LiveFrames() }.lastReconnect = fixedLabel(reason) ?: "OTHER"
    }
    /** v0.3.14: the side's current upstream session started now (session_age_s is measured from here). */
    @Synchronized fun vizLiveSessionStart(side: String, now: Long = System.currentTimeMillis()) {
        if (side != "ME" && side != "FAR") return
        vizLiveFrames.getOrPut(side) { LiveFrames() }.sessionStartMs = now
    }

    /** v0.3.12: a provider error code as a fixed label (RT_<CODE>), counted per side. */
    @Synchronized fun vizLiveError(side: String, code: String) {
        if (side != "ME" && side != "FAR") return
        val f = vizLiveFrames.getOrPut(side) { LiveFrames() }
        val c = fixedLabel(code) ?: "OTHER"
        f.errors[c] = (f.errors[c] ?: 0) + 1
    }
    private val FRAME_ROLES = setOf("user", "assistant", "empty", "none", "other")
    /** v0.3.10: one sideband frame of [side]: its fixed type label, its role label and its text LENGTH (never the text). */
    @Synchronized fun vizLiveFrame(side: String, type: String, role: String, chars: Int) {
        if (side != "ME" && side != "FAR") return
        val f = vizLiveFrames.getOrPut(side) { LiveFrames() }
        val t = if (type in FRAME_TYPES) type else "other"
        f.frames++; f.types[t] = (f.types[t] ?: 0) + 1
        if (t == "transcript" || t == "input_delta" || t == "input_done" || t == "output_transcript" || t == "reply_delta" || t == "reply_done") {
            f.transcripts++; f.textChars += chars.coerceIn(0, 99_999)
            val r = if (role in FRAME_ROLES) role else "other"
            f.roles[r] = (f.roles[r] ?: 0) + 1
        }
    }
    @Synchronized fun liveFrames(side: String): LiveFrames? = vizLiveFrames[side]?.let { o ->
        LiveFrames().also { it.frames = o.frames; it.transcripts = o.transcripts; it.textChars = o.textChars; it.types.putAll(o.types); it.roles.putAll(o.roles)
            it.replyDeltas = o.replyDeltas; it.toolCalls = o.toolCalls; it.errors.putAll(o.errors)
            it.ticks = o.ticks; it.windows = o.windows; it.replacedChars = o.replacedChars
            it.rollovers = o.rollovers; it.reconnects = o.reconnects; it.lastReconnect = o.lastReconnect; it.sessionStartMs = o.sessionStartMs }
    }

    /** First end reason wins: GUARD_SPOKE, GUARD_NO_UPDATE, GUARD_CAP, HTTP_<code>, SIDEBAND_TIMEOUT, ICE_FAILED, HUNG_UP… */
    @Synchronized fun vizLiveEnd(reason: String) { if (vizLiveEndLabel == null) vizLiveEndLabel = fixedLabel(reason) }
    /** v0.2.1: CELLULAR or VOIP, and the plan shape (UPLINK_DOWNLINK / VOICE_COMMUNICATION_PLAYBACK). Fixed labels. */
    @Synchronized fun vizCall(kind: String, shape: String) { vizCallKindLabel = fixedLabel(kind); vizPlanShapeLabel = fixedLabel(shape) }
    /** v0.2.0: one 50 ms block level of ONE source. At most 4 sources are tracked. */
    @Synchronized fun vizSourceLevel(source: Int, levelDb: Double, silenced: Boolean) {
        val t = sourceTracks[source] ?: (if (sourceTracks.size >= 4) return else Track(MAX_SOURCE_LEVELS).also { sourceTracks[source] = it })
        t.add(levelDb, silenced)
    }
    /** One 50 ms block level. History is downsampled (bucket means, stride doubles) to at most [MAX_LEVELS] numbers. */
    @Synchronized fun vizLevel(levelDb: Double, silenced: Boolean) {
        val d = if (levelDb.isFinite()) levelDb.coerceIn(FLOOR_DB, 0.0) else FLOOR_DB
        vizBlocks++; if (silenced) vizSilenced++
        if (d > vizMax) vizMax = d
        vizDbSum += d
        bucketSum += d; bucketN++
        if (bucketN >= stride) {
            levels += round1(bucketSum / bucketN); bucketSum = 0.0; bucketN = 0
            if (levels.size >= MAX_LEVELS) {
                val merged = levels.chunked(2).map { round1(it.average()) }
                levels.clear(); levels.addAll(merged); stride *= 2
            }
        }
    }
    @Synchronized fun vizEnd(now: Long = System.currentTimeMillis()) { if (hasViz) vizEnded = now }

    // ---------------- calibration + source probe ----------------
    data class ProbeSource(
        val source: String, val buildError: String?, val initialized: Boolean, val startError: String?, val recording: Boolean,
        val clientSilenced: Boolean, val outcome: String, val maxDb: Double, val avgDb: Double?, val blocks: Int,
    )
    data class CalibrationRun(val atMs: Long, val summary: Summary?, val probes: List<ProbeSource>)

    private val probeSq = HashMap<Int, Double>()
    private val probeN = HashMap<Int, Int>()
    private var lastCalibration: CalibrationRun? = null

    @Synchronized fun probeBegin() { probeSq.clear(); probeN.clear() }
    /** RMS of one probe block (a number; the caller wipes its buffer right after). */
    @Synchronized fun probeLevel(source: Int, rms: Double) {
        if (!rms.isFinite()) return
        probeSq[source] = (probeSq[source] ?: 0.0) + rms * rms; probeN[source] = (probeN[source] ?: 0) + 1
    }
    @Synchronized fun calibrationDone(summary: Summary?, results: List<ProbeResult>, now: Long = System.currentTimeMillis()) {
        val probes = results.take(8).map { r ->
            val n = probeN[r.source] ?: 0
            ProbeSource(sourceLabel(r.source), errorClass(r.buildError), r.initialized, errorClass(r.startError), r.recording,
                r.silenced, r.outcome.name, round1(db(r.maxAbs.toDouble())), if (n > 0) round1(db(sqrt((probeSq[r.source] ?: 0.0) / n))) else null, n)
        }
        lastCalibration = CalibrationRun(now, summary, probes)
        probeBegin()
    }

    data class Snapshot(val viz: VizRun?, val calibration: CalibrationRun?, val lastCall: VizRun? = null)

    private var vizIsCall = false
    private var lastCallRun: VizRun? = null
    private fun isCallRun() = vizIsCall || vizOwnerLabel == "WATCHER" || vizCallKindLabel != null

    @Synchronized fun snapshot(): Snapshot {
        val viz = buildViz()
        // the current run IS the last call while it is one; else the one kept aside
        return Snapshot(viz, lastCalibration, if (hasViz && isCallRun()) viz else lastCallRun)
    }

    private fun buildViz(): VizRun? {
        return if (!hasViz) null else {
            val attempts = vizTried.map { (src, err) ->
                VizAttempt(sourceLabel(src), err, err == null && (src == vizChosenSource || src in vizOpenedSources)) }
            val partial = if (bucketN > 0) listOf(round1(bucketSum / bucketN)) else emptyList()
            VizRun(vizStarted, vizEnded, attempts, vizChosenSource?.let { sourceLabel(it) }, vizFar, vizBlocks, vizSilenced,
                if (vizBlocks > 0) round1(vizMax) else null, if (vizBlocks > 0) round1(vizDbSum / vizBlocks) else null,
                stride, (levels + partial).takeLast(MAX_LEVELS),
                vizPathLabel, vizShizukuState, vizShizukuEnd, sourceTracks.map { (src, t) -> t.view(sourceLabel(src)) },
                vizCallKindLabel, vizPlanShapeLabel, vizOwnerLabel, vizViewerLabel, vizEndReasonLabel, vizEngineLabel,
                vizLiveEndLabel, vizLiveHttp, vizLiveUpdated, vizLiveSides["ME"], vizLiveSides["FAR"], vizLiveFirstFail)
        }
    }

    /** Tests only. */
    @Synchronized fun reset() { hasViz = false; vizBegin(0); hasViz = false; lastCalibration = null; lastCallRun = null; probeBegin() }
}
