package ai.fonado.android.telephony

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PhoneNumberTest {
    @Test fun formattedInternationalAndInternalNumbersPreserveDialMeaning() {
        assertEquals("+431234567", FonadoTelephony.normalizedNumber(" +43 (1) 234-56/7 "))
        assertEquals("101", FonadoTelephony.normalizedNumber("101"))
        assertEquals("*21#", FonadoTelephony.normalizedNumber("*21#"))
    }

    @Test fun untrustedTelTargetsCannotInjectSipOrControlCharacters() {
        for (raw in listOf("", " ", "sip:101@example.org", "123@server", "++431234", "123\r\n456", "123;transport=udp", "1".repeat(33), "４３１２３")) {
            assertThrows("Accepted invalid number", Exception::class.java) { FonadoTelephony.normalizedNumber(raw) }
        }
    }
}
