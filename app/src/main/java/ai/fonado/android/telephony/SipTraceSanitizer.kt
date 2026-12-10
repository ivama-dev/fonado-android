package ai.fonado.android.telephony

/**
 * Pure port of iOS SIPTracePacket.sanitized. Called on the logging callback's
 * thread: only this restricted result may be queued or retained by the app.
 */
internal object SipTraceSanitizer {
    private const val MAX_BYTES = 65_536
    private const val HIDDEN = "[ausgeblendet]"
    data class Packet(val direction: String, val text: String)

    private val methods = setOf("REGISTER", "INVITE", "ACK", "BYE", "CANCEL", "OPTIONS", "INFO", "UPDATE", "PRACK", "SUBSCRIBE", "NOTIFY", "REFER", "MESSAGE", "PUBLISH")
    private val allowedHeaders = setOf("via", "v", "from", "f", "to", "t", "contact", "m", "call-id", "i", "cseq", "max-forwards", "expires", "min-expires", "route", "record-route", "allow", "supported", "k", "require", "unsupported", "user-agent", "server", "content-type", "c", "content-length", "l", "accept", "retry-after", "date", "allow-events", "event", "subscription-state", "refer-to", "referred-by", "replaces", "session-expires", "min-se")
    private val sdpPrefixes = listOf("v=", "o=", "s=", "c=", "t=", "m=", "a=rtpmap:", "a=fmtp:", "a=rtcp:", "a=sendrecv", "a=sendonly", "a=recvonly", "a=inactive", "a=ptime:", "a=maxptime:")
    private val uriPassword = Regex("(?i)(sips?:[^\\s<>:@]+):[^\\s<>@]*@")
    private val uriQuery = Regex("(?i)(sips?:[^\\s<>?]+)\\?[^\\s<>]*")
    private val embeddedSecret = Regex("""(?i)\b(password|passwd|pwd|token|access_token|refresh_token|api_key|api-key|nonce|response|authorization|ha1|ice-pwd|ice-ufrag|turn-password|turn_password)\s*[:=]\s*(?:"[^"]*"|'[^']*'|[^\s;,&<>]+)""")
    private val bearer = Regex("(?i)\\bBearer[ \\t]+[^\\s;,<>]+")
    private val headerName = Regex("[A-Za-z][A-Za-z0-9-]{0,63}")

    fun sanitized(raw: String): Packet? {
        if (raw.length > MAX_BYTES || raw.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
        if (raw.any { it.isISOControl() && it !in "\r\n\t" }) return null
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val start = lines.indexOfFirst { line ->
            line.startsWith("SIP/2.0 ") ||
                (line.substringBefore(' ') in methods && line.endsWith(" SIP/2.0"))
        }
        if (start < 0) return null
        val prefix = lines.take(start).joinToString(" ").lowercase()
        if (!prefix.contains("channel") || (!prefix.contains("received") && !prefix.contains("sent"))) return null
        val direction = if (prefix.contains("received")) "EMPFANGEN" else "GESENDET"
        val output = mutableListOf(hideUriSecrets(lines[start]))
        val headers = mutableListOf<Pair<String, String>>()
        var bodyStart = lines.size
        for (index in start + 1 until lines.size) {
            val line = lines[index]
            if (line.isEmpty()) { bodyStart = index + 1; break }
            if (line.startsWith(' ') || line.startsWith('\t')) {
                if (headers.isNotEmpty()) {
                    val last = headers.removeAt(headers.lastIndex)
                    headers += last.first to (last.second + " " + line.trim(' ', '\t'))
                }
            } else {
                val colon = line.indexOf(':')
                if (colon > 0) headers += line.substring(0, colon) to line.substring(colon + 1).trim(' ', '\t')
            }
        }
        var sdp = false
        for ((name, value) in headers) {
            val key = name.lowercase()
            if (key == "content-type" || key == "c") sdp = value.lowercase().startsWith("application/sdp")
            // Challenges, digests, tokens, keys and unknown extension headers are
            // deliberately reduced to their safe header name and a placeholder.
            if (!headerName.matches(name)) output += "[Header ausgeblendet]"
            else output += "$name: " + if (key in allowedHeaders) hideUriSecrets(value) else HIDDEN
        }
        if (bodyStart < lines.size && lines.drop(bodyStart).any(String::isNotEmpty)) {
            output += ""
            if (sdp) {
                for (line in lines.drop(bodyStart).filter(String::isNotEmpty)) {
                    if (line.startsWith("a=candidate:")) {
                        val fields = line.split(Regex("[ \\t]+")).filter(String::isNotEmpty)
                        // Extensions such as ufrag, pwd, generation and network-id
                        // never survive. Only the eight mandatory ICE fields do.
                        val valid = fields.size >= 8 && fields[6] == "typ" &&
                            fields[7] in setOf("host", "srflx", "prflx", "relay") &&
                            fields[2].uppercase() in setOf("UDP", "TCP") &&
                            fields[1].toUIntOrNull() != null && fields[3].toUIntOrNull() != null &&
                            fields[5].toIntOrNull()?.let { it in 0..65_535 } == true
                        output += if (valid) fields.take(8).joinToString(" ") else "[ICE-Kandidat ausgeblendet]"
                    } else {
                        output += if (sdpPrefixes.any(line::startsWith)) hideUriSecrets(line) else "[SDP-Zeile ausgeblendet]"
                    }
                }
            } else output += "[Nachrichteninhalt ausgeblendet]"
        }
        // Restrict retained output too: many tiny hidden lines must not expand a
        // source-sized packet into an unbounded diagnostic allocation.
        val text = output.joinToString("\n").take(MAX_BYTES)
        val bounded = if (text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) text else {
            val builder = StringBuilder()
            var bytes = 0
            var index = 0
            while (index < text.length) {
                val point = text.codePointAt(index)
                val width = when { point <= 0x7F -> 1; point <= 0x7FF -> 2; point <= 0xFFFF -> 3; else -> 4 }
                if (bytes + width > MAX_BYTES) break
                builder.appendCodePoint(point)
                bytes += width
                index += Character.charCount(point)
            }
            builder.toString()
        }
        return Packet(direction, bounded)
    }

    private fun hideUriSecrets(value: String): String {
        val uris = uriQuery.replace(uriPassword.replace(value) {
            it.groupValues[1] + ":$HIDDEN@"
        }) { it.groupValues[1] + "?$HIDDEN" }
        // A remote peer may place sensitive-looking parameters in a nominally
        // whitelisted extension value. Apply the same redaction there too.
        return bearer.replace(embeddedSecret.replace(uris) { it.groupValues[1] + "=$HIDDEN" }, "Bearer $HIDDEN")
    }

    /** No raw media/ICE log text is retained, only these application-owned labels. */
    fun mediaEvent(raw: String): String? {
        if (raw.length > MAX_BYTES || raw.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
        return mediaEvents.firstOrNull { raw.contains(it.first) }?.second
    }

    private val mediaEvents = listOf(
        "ice: Recv TURN allocate success response:" to "TURN: Relay-Zuweisung vom Server bestätigt.",
        "ice: Recv TURN create permission success response:" to "TURN: Freigabe für die Gegenstelle bestätigt.",
        "ice: Recv TURN channel bind success response:" to "TURN: Kanalbindung bestätigt.",
        "ice: Finished candidates gathering for check list" to "ICE: Ermittlung der Verbindungskandidaten abgeschlossen.",
        "ice: Gathering timeout for checklist" to "ICE: Zeitüberschreitung bei der Kandidatenermittlung.",
        "No auth info found for STUN auth request" to "STUN/TURN: Engine findet keine passenden Zugangsdaten.",
        "Failed to resolve STUN server for ICE gathering" to "STUN/TURN: Serverauflösung fehlgeschlagen.",
        "ICE mismatch for checklist" to "ICE: Gegenstelle und angebotene Medienadresse passen nicht zusammen.",
        "There are no selected valid remote candidates for RTP." to "ICE: Kein gültiger RTP-Kandidat der Gegenstelle ausgewählt."
    )
}
