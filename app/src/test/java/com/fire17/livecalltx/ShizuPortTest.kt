package com.fire17.livecalltx

import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.link.LinkStatus
import com.fire17.livecalltx.shizu.Attribution
import com.fire17.livecalltx.shizu.services.shell.ShellPolicy
import com.fire17.livecalltx.shizu.tap.LevelMeter
import com.fire17.livecalltx.shizu.tap.PcmFrames
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * v0.2.0 ShizuCallRecorder capture port: AIDL surface (capture only), pipe framing round trip with synthetic PCM,
 * RecordingSource -> AudioSource mapping, caller policy, attribution/GPL files and the local-only boundary.
 * (Pure JVM: Android classes in the port are checked by source scan, not executed.)
 */
class ShizuPortTest {
    private val project = File(System.getProperty("lctx.project"))
    private val repo = project.parentFile
    private val main = File(project, "src/main")
    private val shizu = File(main, "java/com/fire17/livecalltx/shizu")
    private val aidl = File(main, "aidl/com/fire17/livecalltx/shizu")

    @After fun clean() = DiagStore.reset()

    // ---------------- AIDL surface ----------------

    private fun aidlMethods(f: File): List<String> =
        Regex("""(?m)^\s*(?:oneway\s+)?[\w<>\[\]]+\s+(\w+)\s*\(""").findAll(f.readText().substringAfter("interface ")).map { it.groupValues[1] }.toList()

    @Test fun shellServiceAidlIsCaptureOnly() {
        val shell = File(aidl, "IShellService.aidl")
        assertEquals(listOf("startRecording", "stopRecording", "pauseRecording", "resumeRecording", "destroy"), aidlMethods(shell))
        val text = shell.readText()
        val code = text.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") || it.trimStart().startsWith("/*") }.joinToString("\n")
        listOf("grant", "Role", "role", "exec", "Exec", "Command", "command", "shell", "AppOp", "String path", "setLogCallback", "ILogCallback")
            .forEach { assertFalse("AIDL code mentions '$it'", code.contains(it)) }
        assertTrue(code.contains("in ParcelFileDescriptor pcmPipe"))
        assertTrue(code.contains("void destroy() = 16777114;"))
        assertFalse(File(aidl, "ILogCallback.aidl").exists())
        assertEquals(listOf("onRecordingFailure"), aidlMethods(File(aidl, "IRecordingCallback.aidl")))
        // Every AIDL file under the app: no grant/role/exec method anywhere.
        aidl.walkTopDown().filter { it.extension == "aidl" }.forEach { f ->
            aidlMethods(f).forEach { m -> assertFalse("${f.name}.$m", Regex("(?i)grant|role|exec|command|shell").containsMatchIn(m)) }
        }
    }

    @Test fun shellServiceImplementsOnlyTheCaptureSurfaceAndChecksTheCaller() {
        val svc = File(shizu, "services/shell/ShellService.kt").readText()
        val svcCode = svc.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") || it.trimStart().startsWith("/*") }.joinToString("\n")
        assertFalse(File(shizu, "services/shell/ShellCommandExecutor.kt").exists())
        listOf("grantAppOp", "grantRole", "ShellCommandExecutor", "Runtime.getRuntime().exec", "ProcessBuilder", "setLogCallback", "grant")
            .forEach { assertFalse("ShellService has $it", svcCode.contains(it)) }
        val overrides = Regex("""override fun (\w+)\(""").findAll(svc).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("startRecording", "stopRecording", "pauseRecording", "resumeRecording", "destroy"), overrides)
        // The caller uid is read before identity is cleared, in every capture method.
        assertTrue(svc.contains("val callingUid = Binder.getCallingUid() // read BEFORE clearIdentity hides it"))
        listOf("startRecording", "stopRecording", "pauseRecording", "resumeRecording").forEach { m ->
            val body = svc.substringAfter("override fun $m(").substringBefore("override fun ")
            assertTrue("$m enforces the caller first", body.indexOf("enforceOwnApp()") in 0 until body.indexOf("clearIdentity {"))
        }
        assertTrue(svc.contains("S_ISFIFO")) // only a pipe, never a file
        assertTrue(svc.contains("ShellPolicy.allows(plan)"))
        // Whole port: no process spawning anywhere.
        shizu.walkTopDown().filter { it.extension == "kt" }.forEach { f ->
            val s = f.readText()
            assertFalse(f.name, s.contains("Runtime.getRuntime().exec") || s.contains("ProcessBuilder"))
        }
    }

    @Test fun callerPolicy() {
        val own = 10_234
        assertTrue(ShellPolicy.isAllowedCaller(own, own, null))
        assertTrue(ShellPolicy.isAllowedCaller(1_010_234, own, arrayOf(ShellPolicy.OWN_PACKAGE))) // same app, user 10
        assertFalse(ShellPolicy.isAllowedCaller(10_999, own, arrayOf("com.other.app")))
        assertFalse(ShellPolicy.isAllowedCaller(10_999, own, null))
        assertFalse(ShellPolicy.isAllowedCaller(2000, own, arrayOf(ShellPolicy.OWN_PACKAGE))) // shell is not an app uid
        assertFalse(ShellPolicy.isAllowedCaller(0, own, null))
        assertFalse(ShellPolicy.isAllowedCaller(1000, -1, null)) // own uid unknown: fail closed
        assertFalse(ShellPolicy.isAllowedCaller(10_234, -1, null))
        assertTrue(ShellPolicy.isAllowedDestroyCaller(2000, own, null))
        assertTrue(ShellPolicy.isAllowedDestroyCaller(0, own, null))
        assertFalse(ShellPolicy.isAllowedDestroyCaller(10_999, own, null))
    }

    // ---------------- pipe framing ----------------

    @Test fun framingRoundTripKeepsBothSidesSeparate() {
        val me = ShortArray(320) { (it * 37 - 5000).toShort() }       // 20 ms synthetic tone, uplink
        val far = ShortArray(320) { (12_000 - it * 41).toShort() }     // 20 ms synthetic tone, downlink
        val edge = shortArrayOf(Short.MIN_VALUE, -1, 0, 1, Short.MAX_VALUE)
        val out = ByteArrayOutputStream()
        out.write(PcmFrames.encode(PcmFrames.SIDE_ME, 0, me))
        out.write(PcmFrames.encode(PcmFrames.SIDE_FAR, PcmFrames.FLAG_CLIENT_SILENCED, far))
        out.write(PcmFrames.encode(PcmFrames.SIDE_ME, 0, edge))
        out.write(PcmFrames.encode(PcmFrames.SIDE_FAR, 0, ShortArray(0)))
        val bytes = out.toByteArray()
        // Header layout: [u8 side][u8 flags][u32 BE length], payload little-endian.
        assertEquals(PcmFrames.SIDE_ME, bytes[0].toInt()); assertEquals(0, bytes[1].toInt())
        assertEquals(640, ByteBuffer.wrap(bytes, 2, 4).order(ByteOrder.BIG_ENDIAN).int)
        assertEquals(me[0], ByteBuffer.wrap(bytes, 6, 2).order(ByteOrder.LITTLE_ENDIAN).short)
        val r = PcmFrames.Reader(ByteArrayInputStream(bytes))
        val a = r.next()!!; val b = r.next()!!; val c = r.next()!!; val d = r.next()!!
        assertNull(r.next())
        assertEquals(PcmFrames.SIDE_ME, a.side); assertArrayEquals(me, a.samples); assertFalse(a.clientSilenced)
        assertEquals(PcmFrames.SIDE_FAR, b.side); assertArrayEquals(far, b.samples); assertTrue(b.clientSilenced)
        assertEquals(PcmFrames.SIDE_ME, c.side); assertArrayEquals(edge, c.samples)
        assertEquals(0, d.samples.size)
    }

    @Test fun shellSideHeaderMatchesTheReader() {
        // The shell writes the header with putHeader into a direct buffer and the PCM as native(LE) shorts.
        val pcm = ShortArray(160) { (it * 200 - 16_000).toShort() }
        val header = ByteBuffer.allocateDirect(PcmFrames.HEADER_BYTES)
        PcmFrames.putHeader(header, PcmFrames.SIDE_FAR, 0, pcm.size * 2); header.flip()
        val payload = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN); payload.asShortBuffer().put(pcm)
        val wire = ByteArray(PcmFrames.HEADER_BYTES + pcm.size * 2)
        header.get(wire, 0, PcmFrames.HEADER_BYTES); System.arraycopy(payload.array(), 0, wire, PcmFrames.HEADER_BYTES, pcm.size * 2)
        val f = PcmFrames.Reader(ByteArrayInputStream(wire)).next()!!
        assertEquals(PcmFrames.SIDE_FAR, f.side); assertArrayEquals(pcm, f.samples)
    }

    @Test fun corruptOrTruncatedStreamsAreRejected() {
        val good = PcmFrames.encode(PcmFrames.SIDE_ME, 0, ShortArray(10) { 7 })
        try { PcmFrames.Reader(ByteArrayInputStream(good.copyOf(good.size - 3))).next(); fail("truncated payload") }
        catch (e: EOFException) { assertTrue(PcmFrames.isTruncation(e)) }
        val badSide = good.copyOf(); badSide[0] = 9
        assertThrows(IllegalArgumentException::class.java) { PcmFrames.Reader(ByteArrayInputStream(badSide)).next() }
        val huge = good.copyOf(); huge[2] = 0x7F
        assertThrows(IllegalArgumentException::class.java) { PcmFrames.Reader(ByteArrayInputStream(huge)).next() }
        val odd = good.copyOf(); odd[5] = 3
        assertThrows(IllegalArgumentException::class.java) { PcmFrames.Reader(ByteArrayInputStream(odd)).next() }
        assertThrows(IllegalArgumentException::class.java) { PcmFrames.encode(5, 0, ShortArray(2)) }
    }

    @Test fun sidesFollowTheAudioSource() {
        assertEquals(PcmFrames.SIDE_ME, PcmFrames.sideOfAudioSource(2))   // VOICE_UPLINK
        assertEquals(PcmFrames.SIDE_FAR, PcmFrames.sideOfAudioSource(3))  // VOICE_DOWNLINK
        assertEquals(PcmFrames.SIDE_MIXED, PcmFrames.sideOfAudioSource(4)) // VOICE_CALL is mixed
        assertEquals(PcmFrames.SIDE_ME, PcmFrames.sideOfAudioSource(7))   // VOICE_COMMUNICATION (mic)
    }

    @Test fun levelMeterKeepsOnlyNumbers() {
        val m = LevelMeter(800)
        val levels = ArrayList<Pair<Double, Boolean>>()
        repeat(5) { i -> m.feed(ShortArray(320) { 1000 }, i == 1) { rms, s -> levels += rms to s } }
        assertEquals(2, levels.size) // 1600 of 1600 samples -> two 50 ms blocks
        assertEquals(1000.0, levels[0].first, 1e-9); assertTrue(levels[0].second); assertFalse(levels[1].second)
        assertEquals(setOf("blockSamples", "sumSquares", "count", "silenced"), LevelMeter::class.java.declaredFields.map { it.name }.toSet())
    }

    // ---------------- RecordingSource -> AudioSource ----------------

    @Test fun recordingSourceMapsToTheRightAudioSource() {
        val r = File(shizu, "services/recording/RecordingPlanResolver.kt").readText()
        val normal = r.substringAfter("private fun resolveNormalPlan(").substringBefore("private fun resolveVoIpPlan(")
        fun plan(name: String) = normal.substringAfter("RecordingSource.$name -> RecordingPlan(").substringBefore("\n            )")
        fun primary(name: String) = Regex("""primary = CapturePlan\.AudioRecord\(\s*MediaRecorder\.AudioSource\.(\w+)""").find(plan(name))!!.groupValues[1]
        fun secondary(name: String) = Regex("""secondary = CapturePlan\.AudioRecord\(\s*MediaRecorder\.AudioSource\.(\w+)""").find(plan(name))?.groupValues?.get(1)
        assertEquals("VOICE_DOWNLINK", primary("DOWNLINK")); assertNull(secondary("DOWNLINK"))
        assertEquals("VOICE_UPLINK", primary("UPLINK")); assertNull(secondary("UPLINK"))
        assertEquals("VOICE_CALL", primary("VOICE_CALL"))
        assertEquals("VOICE_UPLINK", primary("UPLINK_DOWNLINK")); assertEquals("VOICE_DOWNLINK", secondary("UPLINK_DOWNLINK"))
        assertEquals("VOICE_COMMUNICATION", primary("MIC_VOICE_COMMUNICATION_DOWNLINK")); assertEquals("VOICE_DOWNLINK", secondary("MIC_VOICE_COMMUNICATION_DOWNLINK"))
        assertEquals("VOICE_RECOGNITION", primary("MIC_VOICE_RECOGNITION_DOWNLINK")); assertEquals("VOICE_DOWNLINK", secondary("MIC_VOICE_RECOGNITION_DOWNLINK"))
        // The app asks for exactly the UPLINK_DOWNLINK plan.
        assertTrue(File(shizu, "tap/CallAudioTap.kt").readText().contains("RecordingPlanResolver.resolve(RecordingSource.UPLINK_DOWNLINK, isVoip, "))
        // MediaRecorder.AudioSource values used by the policy: VOICE_UPLINK=2, VOICE_DOWNLINK=3.
        assertEquals(2, ShellPolicy.VOICE_UPLINK); assertEquals(3, ShellPolicy.VOICE_DOWNLINK)
        val source = File(shizu, "data/recording/RecordingSource.kt").readText()
        listOf("VOICE_CALL", "UPLINK", "DOWNLINK", "MIC_VOICE_COMMUNICATION", "MIC_VOICE_RECOGNITION", "REMOTE_SUBMIX",
            "UPLINK_DOWNLINK", "MIC_VOICE_COMMUNICATION_DOWNLINK", "MIC_VOICE_RECOGNITION_DOWNLINK").forEach {
            assertTrue(it, source.contains("    $it(\n"))
        }
    }

    @Test fun shellCaptureKeepsUpstreamLoopAndSilenceReporting() {
        val e = File(shizu, "services/shell/recording/ShellRecordingEngine.kt").readText()
        listOf("emptyQueue.poll(5, TimeUnit.MILLISECONDS)", "isBufferSilent(pBuffer, primaryRead)", "SILENCE_FAILURE_INTERVAL_BLOCKS",
            "RecordingFailure.CAPTURE_IS_SILENT", "isCaptureSilenced()", "Process.THREAD_PRIORITY_AUDIO", "attachShutdownHook()")
            .forEach { assertTrue(it, e.contains(it)) }
        val code = e.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }.joinToString("\n")
        listOf("AudioEncoder", "MediaCodec", "MediaMuxer", "PcmProcessor", "mixMono", "interleaveStereo").forEach { assertFalse(it, code.contains(it)) }
        assertTrue(code.contains("writeFrame(primarySide, primarySilencedFlag"))
        assertTrue(code.contains("writeFrame(secondarySide, secondarySilencedFlag"))
        val capture = File(shizu, "services/shell/recording/capture/AudioRecordCapture.kt").readText()
        assertTrue(capture.contains("recorder?.activeRecordingConfiguration?.isClientSilenced == true"))
    }

    // ---------------- local only ----------------

    @Test fun portWritesNothingAndSendsNothing() {
        assertTrue(ReleaseGate.REAL_AUDIO_NETWORK_ENABLED) // v0.3.1: audio leaves only via TranscriberWiring -> pinned route
        val forbidden = listOf("java.net", "Socket", "HttpURLConnection", "okhttp", "com.fire17.livecalltx.stt", "openFileOutput",
            "FileWriter", "File(", "MediaMuxer", "MediaCodec", "android.util.Log", "getExternal")
        val files = shizu.walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(files.size >= 20)
        files.forEach { f ->
            val s = f.readText()
            forbidden.forEach { assertFalse("${f.name} contains $it", s.contains(it)) }
        }
        // FileOutputStream exists exactly once: wrapping the pipe descriptor the app handed over.
        val withFos = files.filter { it.readText().contains("FileOutputStream(") }
        assertEquals(listOf("ShellRecordingEngine.kt"), withFos.map { it.name })
        assertTrue(withFos[0].readText().contains("FileOutputStream(outputFile.fileDescriptor).channel"))
        val wiring = File(shizu, "tap/TranscriberWiring.kt").readText()
        assertTrue(wiring.contains("if (!ReleaseGate.REAL_AUDIO_NETWORK_ENABLED) { droppedWhileGated.incrementAndGet(); return }"))
        assertTrue(File(shizu, "tap/CallAudioTap.kt").readText().contains("TranscriberWiring.route(frame.side, frame.samples)"))
        assertEquals(1, main.walkTopDown().filter { it.extension == "kt" }.count { it.readText().contains("TranscriberWiring.route(") })
        val logger = File(shizu, "utils/AppLogger.kt").readText()
        assertFalse(logger.contains("import android")); assertTrue(logger.contains("AtomicLongArray"))
    }

    @Test fun diagStoreAndRecentCarryNumbersAndFixedLabelsOnly() {
        DiagStore.vizBegin(1)
        DiagStore.vizShizuku("CONNECTED"); DiagStore.vizPath("SHIZUKU_SHELL")
        DiagStore.vizTry(2); DiagStore.vizTry(3); DiagStore.vizOpened(2); DiagStore.vizOpened(3); DiagStore.vizChosen(3, true)
        repeat(1000) { DiagStore.vizSourceLevel(2, -30.0, false); DiagStore.vizSourceLevel(3, -20.0, it == 3) }
        DiagStore.vizShizukuEnd("+972541234567 secret")
        DiagStore.vizEnd(2)
        val viz = LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer")
        assertEquals("VOICE_DOWNLINK", viz.getString("chosen_source"))
        assertEquals("SHIZUKU_SHELL", viz.getString("path")); assertEquals("CONNECTED", viz.getString("shizuku_state"))
        assertEquals("OTHER", viz.getString("shizuku_end")) // free text never passes
        val tried = viz.getJSONArray("sources_tried")
        assertEquals(listOf("VOICE_UPLINK" to true, "VOICE_DOWNLINK" to true),
            (0 until tried.length()).map { tried.getJSONObject(it).let { o -> o.getString("source") to o.getBoolean("opened") } })
        val per = viz.getJSONArray("per_source")
        assertEquals(2, per.length())
        assertEquals("VOICE_UPLINK", per.getJSONObject(0).getString("source")); assertEquals(1000, per.getJSONObject(0).getLong("blocks"))
        assertEquals(1, per.getJSONObject(1).getLong("client_silenced_blocks"))
        assertTrue(per.getJSONObject(1).getJSONArray("levels_db").length() <= DiagStore.MAX_SOURCE_LEVELS)
        assertFalse(viz.toString().contains("972"))
    }

    // ---------------- GPL / attribution ----------------

    @Test fun attributionAndLicenseArePresent() {
        assertEquals("This software is a fork of ShizuCallRecorder, available at https://github.com/kitsumed/ShizuCallRecorder", Attribution.CREDIT)
        assertTrue(Attribution.FORK_NOTICE.startsWith("FORK:"))
        assertTrue(Attribution.UI_TEXT.contains(Attribution.CREDIT)); assertTrue(Attribution.UI_TEXT.contains(Attribution.FORK_NOTICE))
        assertEquals("0205f73d92d91db3bc3572906e1899e717d7807d", Attribution.SOURCE_COMMIT)
        // v0.3.4 label move: the full attribution + FORK notice is in Settings → אודות.
        // v0.4.0 requirement change (owner: no license/tech text on the call screen): the tiny credit line left the call
        // screen; the FULL attribution (which contains CREDIT) stays in Settings → אודות, which satisfies GPL §7.
        assertTrue(File(main, "java/com/fire17/livecalltx/ui/SettingsActivity.kt").readText().contains("Attribution.UI_TEXT"))
        assertFalse(File(main, "java/com/fire17/livecalltx/call/CallScreenView.kt").readText().contains("Attribution.CREDIT"))
        assertTrue(File(main, "java/com/fire17/livecalltx/ui/MainActivity.kt").readText().contains("CallScreenView.build("))
        assertTrue(File(main, "java/com/fire17/livecalltx/viz/FarSideVisualizerActivity.kt").readText().contains("Attribution.UI_TEXT"))
        val license = File(repo, "LICENSE").readText()
        assertTrue(license.contains("GNU GENERAL PUBLIC LICENSE")); assertTrue(license.contains("Version 3, 29 June 2007"))
        assertTrue(license.contains("Additional Terms under GNU GPL version 3 Section 7"))
        assertTrue(license.contains("This software is a fork of ShizuCallRecorder, available at [Original URL]."))
        val notice = File(repo, "NOTICE").readText()
        assertTrue(notice.contains("0205f73d92d91db3bc3572906e1899e717d7807d")); assertTrue(notice.contains("https://github.com/kitsumed/ShizuCallRecorder"))
        // The app is never named after the original project; the package id is ours.
        val manifest = File(main, "AndroidManifest.xml").readText()
        // v0.4.0 requirement change: the app is "מגן שיחות" (label from strings.xml), still never the upstream name.
        assertTrue(manifest.contains("android:label=\"@string/app_name\""))
        assertTrue(File(main, "res/values/strings.xml").readText().contains("<string name=\"app_name\">מגן שיחות</string>")); assertFalse(manifest.contains("ShizuCallRecorder\""))
        assertFalse(File(project, "build.gradle.kts").readText().contains("com.kitsumed"))
        // Every file copied from upstream keeps its copyright header and says how it was modified.
        val ported = (shizu.walkTopDown().filter { it.extension == "kt" } + aidl.walkTopDown().filter { it.extension == "aidl" }).toList()
        ported.forEach { f ->
            val s = f.readText()
            assertTrue("${f.name} keeps the upstream copyright", s.contains("Copyright (C) 2026-present kitsumed (Med)"))
            assertTrue("${f.name} has a modification/new-file line", s.contains("Modified by fire17/livecalltx, 2026-12-09") || s.contains("New in fire17/livecalltx, 2026-12-09"))
            assertTrue("${f.name} names the license", s.contains("GNU General Public License v3 or later") || s.contains("GNU GPL v3 or later"))
            assertTrue("${f.name} lives in our package", s.contains("package com.fire17.livecalltx.shizu"))
        }
    }
}
