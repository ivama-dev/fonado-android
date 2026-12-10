package ai.fonado.android.telephony

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class IncomingWakeTest {
    private val now = 1_800_000_000L
    private fun payload() = mapOf(
        "version" to "2", "type" to "incoming_call", "event_id" to "event-1",
        "call_id" to "0123456789abcdef0123456789abcdef", "expires_at" to (now + 50).toString(),
        "wake_token" to "A".repeat(43), "tenant_id" to "test-firma",
        "device_id" to "ab78d69c-2e8d-42aa-834e-3e593e1b443f", "endpoint_id" to "d" + "f".repeat(32),
        "caller_number" to "+43123456789"
    )

    @Test fun validFlatEnvelopePreservesOnlyBoundedCallFields() {
        val parsed = IncomingWake.parse(payload(), now)
        assertNotNull(parsed)
        assertEquals(payload()["call_id"], parsed!!.callId)
        assertEquals(payload()["wake_token"], parsed.wakeToken)
        assertEquals("+43123456789", parsed.callerNumber)
        assertEquals(now + 50, parsed.expiresAt)
    }

    @Test fun expiredOrOverlongFutureWakeIsRejected() {
        for (expires in listOf(now - 1, now, now + 66, Long.MAX_VALUE)) {
            assertNull(IncomingWake.parse(payload() + ("expires_at" to expires.toString()), now))
        }
        assertNotNull(IncomingWake.parse(payload() + ("expires_at" to (now + 65).toString()), now))
    }

    @Test fun wrongVersionTypeAndMalformedBoundIdentifiersAreRejected() {
        val changes = listOf("version" to "1", "version" to "true", "type" to "message",
            "call_id" to "1".repeat(31), "call_id" to "A".repeat(32),
            "wake_token" to "short", "wake_token" to "a/b".repeat(20),
            "endpoint_id" to "f".repeat(32), "tenant_id" to "../other", "device_id" to "abc\n123",
            "event_id" to "event\n1", "expires_at" to "NaN")
        for (change in changes) assertNull("Accepted invalid ${change.first}", IncomingWake.parse(payload() + change, now))
    }

    @Test fun sharedNestedEnvelopeCanBeReadWithoutTrustingOtherKeys() {
        val nested = JSONObject(payload()).toString()
        val parsed = IncomingWake.parse(mapOf("fonoo" to nested, "caller_number" to "spoofed"), now)
        assertEquals("+43123456789", parsed!!.callerNumber)
        assertNull(IncomingWake.parse(mapOf("fonoo" to "{broken"), now))
    }

    @Test fun malformedCallerNumberIsRemovedWithoutDiscardingTheWake() {
        for (number in listOf("Alice", "+43\n123", "sip:100@example.org", "1".repeat(33))) {
            assertEquals("", IncomingWake.parse(payload() + ("caller_number" to number), now)!!.callerNumber)
        }
        assertEquals("", IncomingWake.parse(payload() - "caller_number", now)!!.callerNumber)
    }
}
