package ai.fonado.android.telephony

import org.json.JSONObject

/** Flat FCM strings; nested fonoo JSON is accepted for the shared push envelope. */
internal data class IncomingWake(
    val callId: String, val wakeToken: String, val tenantId: String, val deviceId: String,
    val endpointId: String, val expiresAt: Long, val callerNumber: String
) {
    companion object {
        fun flatten(payload: Map<String, String>): Map<String, String> {
            val nested = payload["fonoo"] ?: return payload
            return runCatching {
                val json = JSONObject(nested)
                json.keys().asSequence().associateWith { json.optString(it) }
            }.getOrDefault(emptyMap())
        }

        fun parse(input: Map<String, String>, now: Long = System.currentTimeMillis() / 1000): IncomingWake? {
            val p = flatten(input)
            if (p["version"] != "2" || p["type"] != "incoming_call") return null
            val event = p["event_id"] ?: return null
            if (event.isEmpty() || event.length > 128 || event.any(Char::isISOControl)) return null
            val call = p["call_id"]?.takeIf { it.matches(Regex("[0-9a-f]{32}")) } ?: return null
            val token = p["wake_token"]?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{40,128}")) } ?: return null
            val tenant = p["tenant_id"]?.takeIf { it.matches(Regex("[a-z][a-z0-9-]{0,31}")) } ?: return null
            val device = p["device_id"]?.takeIf { it.length <= 128 && it.isNotBlank() && it.none(Char::isISOControl) } ?: return null
            val endpoint = p["endpoint_id"]?.takeIf { it.matches(Regex("d[0-9a-f]{32}")) } ?: return null
            val expires = p["expires_at"]?.toLongOrNull()?.takeIf { it > now && it <= now + 65 } ?: return null
            val number = p["caller_number"]?.takeIf { it.matches(Regex("\\+?[0-9]{2,32}")) }.orEmpty()
            return IncomingWake(call, token, tenant, device, endpoint, expires, number)
        }
    }
}
