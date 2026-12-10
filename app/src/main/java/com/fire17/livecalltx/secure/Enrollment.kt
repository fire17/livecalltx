package com.fire17.livecalltx.secure

import org.json.JSONObject

/** APIPlan src/enroll.ts (201: {key,id,label}). Pure shape/parsers are JVM tested.
 * v0.3.1: the plain-HTTPS EnrollmentClient was REMOVED (it had no call site since 1e69d88). Keys now arrive only
 * as a sealed envelope v1 over the Genie Link (keyoffer/KeyOffer.kt); ENROLLMENT_ENABLED stays false. */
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
