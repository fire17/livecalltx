package com.fire17.livecalltx.secure

import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.stt.Endpoint
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** APIPlan src/enroll.ts (201: {key,id,label}). Pure shape/parsers are JVM tested. */
object Enrollment {
    fun request(device: String, installId: String, version: String): JSONObject = JSONObject()
        .put("app", "livecalltx").put("name", device).put("install_id", installId).put("version", version)
    fun key(response: String): Secret = Secret.of(JSONObject(response).getString("key"))
    fun message(status: Int, response: String = ""): String = when {
        status == 403 && runCatching { JSONObject(response).optJSONObject("error")?.optString("message")?.contains("closed") == true }.getOrDefault(false) -> "ההרשמה עוד לא פתוחה"
        status == 429 -> "יותר מדי ניסיונות, נסה שוב עוד רגע"
        status == 503 -> "השרת לא זמין"
        else -> "החיבור נכשל ($status)"
    }
}

class EnrollmentClient(private val store: DeviceStore) {
    /** One explicit request, no retries. UI disabled until reviewed release gate opens. */
    fun connect(host: String, device: String, version: String): String {
        if (!ReleaseGate.ENROLLMENT_ENABLED) return "ההרשמה עוד לא פתוחה"
        var connection: HttpsURLConnection? = null
        return try {
            val c = URL(Endpoint.enroll(host)).openConnection() as HttpsURLConnection; connection = c
            c.requestMethod = "POST"; c.instanceFollowRedirects = false; c.connectTimeout = 10000; c.readTimeout = 10000
            c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("Cache-Control", "no-store")
            c.doOutput = true
            val body = Enrollment.request(device, store.installId(), version).toString().toByteArray(Charsets.UTF_8)
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
            val status = c.responseCode
            val stream = if (status == 201) c.inputStream else c.errorStream
            val response = stream?.use { input ->
                val bytes = input.readBytesLimited(65536); String(bytes, Charsets.UTF_8)
            }.orEmpty()
            if (status == 201) { store.saveKey(Enrollment.key(response)); "מחובר" }
            else Enrollment.message(status, response)
        } catch (_: Exception) { "השרת לא זמין" }
        finally { connection?.disconnect() }
    }
    override fun toString() = "EnrollmentClient([redacted])"
}
private fun java.io.InputStream.readBytesLimited(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(); val chunk = ByteArray(4096)
    while (true) { val n = read(chunk); if (n < 0) break; require(out.size() + n <= limit); out.write(chunk, 0, n) }
    return out.toByteArray()
}
