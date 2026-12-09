// SYNTHETIC-ONLY two-run interop with APIPlan's seal-livecalltx-key.ts (run by APIPlan with a SYNTHETIC key + store).
// Every step is opt-in by argument, so a plain full run of the test APK never touches the interop state.
//   Run 1  i1_request : (-e interop request) generate the persistent test alias, print the phone request JSON + device fp, save the pending id.
//   Run 2  i2_import  : -e envelopePath <file name in this app's filesDir> -e senderSpkiB64 <synthetic sender SPKI>
//                       [-e origin https://host]  →  verify/decrypt, store in the synthetic vault, print ONLY the receipt.
//   Run 3  i3_cleanup : (-e cleanup true) delete the interop alias, the vault alias and the probe's prefs.
// The alias persists between runs; it is deleted ONLY by i3_cleanup. Never point this at a real key or real sender.
package com.fire17.livecalltx.cryptoprobe

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class InteropProbe {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private val alias = KeystoreDevice.INTEROP_ALIAS

    @Before fun report() = DeviceReport.install()

    @Test fun i1_request() {
        assumeTrue("i1_request runs only with -e interop request", args.getString("interop") == "request")
        val mgf1Applied = KeystoreDevice.generate(alias)            // replaces any earlier interop key under this TEST alias
        val spki = KeystoreDevice.spki(alias)
        val requestId = PhoneRequest.newRequestId()
        PrefsPendingRequests(ctx).set(requestId)
        val inbox = ctx.filesDir                                     // app-private; the debug build lets `run-as` write here
        DeviceReport.emit("cryptoprobe.interop.request_json", PhoneRequest.json(ctx.packageName, requestId, spki))
        DeviceReport.emit("cryptoprobe.interop.device_spki_sha256", Bytes.sha256Hex(spki))
        DeviceReport.emit("cryptoprobe.interop.security_level_observed", KeystoreDevice.describe(alias)["security_level_observed"]!!)
        DeviceReport.emit("cryptoprobe.interop.set_mgf1_digests_sha1_applied", mgf1Applied.toString())
        DeviceReport.emit("cryptoprobe.interop.envelope_inbox", inbox.absolutePath)
        assertTrue(KeystoreDevice.exists(alias))
    }

    @Test fun i2_import() {
        val path = args.getString("envelopePath")
        val pin = args.getString("senderSpkiB64")
        assumeTrue("i2_import needs -e envelopePath and -e senderSpkiB64", path != null || pin != null)
        if (path == null || pin == null) fail("i2_import needs BOTH -e envelopePath and -e senderSpkiB64")
        val outcome = try {
            check(KeystoreDevice.exists(alias)) { "run i1_request first" }
            val origin = args.getString("origin") ?: Wire.SYNTHETIC_ORIGIN
            val pinDer = Bytes.b64Strict(pin!!, 512)
            val expect = Expectations(ctx.packageName, origin, KeystoreDevice.spki(alias), pinDer)
            val raw = inboxFile(path!!).inputStream().use { Bytes.readCapped(it) }   // 16 384-byte cap BEFORE parsing
            val vault = SyntheticVault(ctx)
            val out = EnvelopeVerifier(expect, KeystoreDevice.unwrapper(alias), PrefsPendingRequests(ctx), vault).importEnvelope(raw)
            check(vault.has(out.keyId)) { "vault" }
            DeviceReport.emit("cryptoprobe.interop.receipt", out.receiptHex)     // the ONLY success output
            null
        } catch (e: EnvelopeRejected) { "REJECTED_${e.reason.name}" }
          catch (e: Exception) { "ERROR_${e.javaClass.simpleName}" }               // class name only, never a message
        if (outcome != null) { DeviceReport.emit("cryptoprobe.interop.result", outcome); fail(outcome) }
    }

    @Test fun i3_cleanup() {
        assumeTrue("i3_cleanup runs only with -e cleanup true", args.getString("cleanup") == "true")
        KeystoreDevice.delete(alias)
        SyntheticVault(ctx).wipe()
        PrefsPendingRequests(ctx).clearAll()
        ctx.filesDir.listFiles()?.filter { it.isFile && it.name.endsWith(".json") }?.forEach { it.delete() }
        DeviceReport.emit("cryptoprobe.cleanup", "interop_alias_deleted=${!KeystoreDevice.exists(alias)} vault_wiped=true")
    }

    /** Only files inside this app's own files dirs (relative = filesDir): the probe never reads arbitrary paths. */
    private fun inboxFile(p: String): File {
        val roots = listOfNotNull(ctx.filesDir, ctx.getExternalFilesDir(null)).map { it.canonicalFile }
        val f = (if (p.startsWith("/")) File(p) else File(roots.first(), p)).canonicalFile
        require(roots.any { f.path.startsWith(it.path + File.separator) }) { "path outside the probe inbox" }
        return f
    }
}
