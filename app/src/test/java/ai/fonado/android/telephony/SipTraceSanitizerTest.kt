package ai.fonado.android.telephony

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SipTraceSanitizerTest {
    private fun packet(body: String) = "channel [test]: message sent to [TLS://pbx.example.org:5061]\n$body"
    private fun absent(text: String, vararg secrets: String) { secrets.forEach { assertFalse("Leaked synthetic secret $it", text.contains(it)) } }

    @Test fun foldedAuthenticationAndUnknownKeyHeadersNeverRetainCredentials() {
        val raw = packet("REGISTER sip:alice:uri-secret@pbx.example.org SIP/2.0\r\n" +
            "Via: SIP/2.0/TLS 192.0.2.1:5061\r\nCSeq: 2 REGISTER\r\n" +
            "Authorization: Digest username=alice, nonce=nonce-secret,\r\n\tresponse=digest-secret\r\n" +
            "Proxy-Authorization: Bearer bearer-secret\r\nX-API-Key: api-secret\r\n" +
            "Contact: <sips:alice:contact-secret@pbx.example.org?token=query-secret>\r\nContent-Length: 0\r\n\r\n")
        val value = SipTraceSanitizer.sanitized(raw)!!
        assertEquals("GESENDET", value.direction)
        assertTrue(value.text.contains("CSeq: 2 REGISTER"))
        assertTrue(value.text.contains("Authorization: [ausgeblendet]"))
        assertTrue(value.text.contains("Via: SIP/2.0/TLS 192.0.2.1:5061"))
        absent(value.text, "uri-secret", "nonce-secret", "digest-secret", "bearer-secret", "api-secret", "contact-secret", "query-secret")
    }

    @Test fun receivedChallengePreservesProtocolStatusWithoutNonceOrOpaqueData() {
        val value = SipTraceSanitizer.sanitized("channel [test]: message received\nSIP/2.0 401 Unauthorized\n" +
            "WWW-Authenticate: Digest realm=example, nonce=private-nonce,\n opaque=private-opaque\n" +
            "CSeq: 7 REGISTER\n\n")!!
        assertEquals("EMPFANGEN", value.direction)
        assertTrue(value.text.startsWith("SIP/2.0 401 Unauthorized"))
        assertTrue(value.text.contains("WWW-Authenticate: [ausgeblendet]"))
        absent(value.text, "private-nonce", "private-opaque")
    }

    @Test fun secretAssignmentsInsideOtherwiseWhitelistedValuesAreRedacted() {
        val value = SipTraceSanitizer.sanitized(packet("INVITE sip:101@pbx.example.org SIP/2.0\n" +
            "User-Agent: remote nonce=private-extra-nonce Bearer private-extra-bearer\n" +
            "Content-Type: application/sdp\n\na=fmtp:111 minptime=10;ice-pwd=private-extra-ice\n"))!!.text
        absent(value, "private-extra-nonce", "private-extra-bearer", "private-extra-ice")
        assertTrue(value.contains("minptime=10"))
    }

    @Test fun sdpKeepsCodecAndMandatoryCandidateFieldsButDropsSrtpAndIceSecrets() {
        val raw = packet("INVITE sip:101@pbx.example.org SIP/2.0\nContent-Type: application/sdp\n\n" +
            "v=0\nm=audio 7078 RTP/SAVP 0\na=rtpmap:0 PCMU/8000\n" +
            "a=crypto:1 AES_CM_128_HMAC_SHA1_80 inline:private-srtp-key\n" +
            "a=ice-pwd:private-ice-password\na=ice-ufrag:private-ice-user\n" +
            "a=candidate:1 1 UDP 123 203.0.113.1 45000 typ relay ufrag private-candidate-user\n")
        val value = SipTraceSanitizer.sanitized(raw)!!.text
        assertTrue(value.contains("a=rtpmap:0 PCMU/8000"))
        assertTrue(value.contains("a=candidate:1 1 UDP 123 203.0.113.1 45000 typ relay"))
        absent(value, "private-srtp-key", "private-ice-password", "private-ice-user", "private-candidate-user")
    }

    @Test fun malformedIceCandidatesAreHiddenEntirely() {
        for (candidate in listOf("a=candidate:1 1 UDP 123 203.0.113.1 65536 typ relay", "a=candidate:1 1 bad-secret 123 203.0.113.1 5000 typ host", "a=candidate:1 1 UDP -123 203.0.113.1 5000 typ host")) {
            val value = SipTraceSanitizer.sanitized(packet("INVITE sip:101@pbx.example.org SIP/2.0\nContent-Type: application/sdp\n\n$candidate\n"))!!.text
            assertTrue(value.contains("[ICE-Kandidat ausgeblendet]"))
            absent(value, candidate)
        }
    }

    @Test fun dtmfAndMessageBodiesAreHidden() {
        val info = SipTraceSanitizer.sanitized(packet("INFO sip:101@pbx.example.org SIP/2.0\nContent-Type: application/dtmf-relay\n\nSignal=7\nDuration=160\n"))!!.text
        absent(info, "Signal=7", "Duration=160")
        assertTrue(info.contains("[Nachrichteninhalt ausgeblendet]"))
        val message = SipTraceSanitizer.sanitized(packet("MESSAGE sip:101@pbx.example.org SIP/2.0\nContent-Type: text/plain\n\nprivate-message\n"))!!.text
        absent(message, "private-message")
    }

    @Test fun incidentalParserAuthAndUnsupportedNoiseAreRejected() {
        assertNull(SipTraceSanitizer.sanitized("Authentication password=private-password"))
        assertNull(SipTraceSanitizer.sanitized("parser received\nREGISTER sip:101@pbx.example.org SIP/2.0\n"))
        assertNull(SipTraceSanitizer.sanitized("channel configured\nREGISTER sip:101@pbx.example.org SIP/2.0\n"))
        assertNull(SipTraceSanitizer.sanitized("channel sent\nnot a SIP packet\n"))
    }

    @Test fun sourceAndRetainedOutputAreBoundedInUtf8Bytes() {
        assertNull(SipTraceSanitizer.sanitized("x".repeat(65_537)))
        assertNull(SipTraceSanitizer.sanitized(packet("SIP/2.0 200 OK\nUser-Agent: " + "ä".repeat(32_768))))
        val shortHiddenRows = packet("INVITE sip:101@pbx.example.org SIP/2.0\nContent-Type: application/sdp\n\n" + "a=x\n".repeat(12_000))
        val result = SipTraceSanitizer.sanitized(shortHiddenRows)
        assertNotNull(result)
        assertTrue(result!!.text.toByteArray(Charsets.UTF_8).size <= 65_536)
    }

    @Test fun mediaEventsExposeOnlyControlledDescriptions() {
        assertEquals("TURN: Relay-Zuweisung vom Server bestätigt.", SipTraceSanitizer.mediaEvent("ice: Recv TURN allocate success response: private-turn-address-and-token"))
        assertNull(SipTraceSanitizer.mediaEvent("password=private-turn-password"))
        absent(SipTraceSanitizer.mediaEvent("ice: Gathering timeout for checklist private-ip")!!, "private-ip")
    }
}
