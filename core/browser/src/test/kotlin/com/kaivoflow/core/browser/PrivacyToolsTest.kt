package com.kaivoflow.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyToolsTest {
    @Test fun `totp matches RFC 6238 vectors`() {
        val sha1 = Totp.Spec("12345678901234567890".toByteArray(), digits = 8)
        assertEquals("94287082", Totp.code(sha1, 59_000))
        assertEquals("07081804", Totp.code(sha1, 1_111_111_109_000))
        assertEquals("65353130", Totp.code(sha1, 20_000_000_000_000))
        val sha256 = Totp.Spec("12345678901234567890123456789012".toByteArray(), digits = 8, algorithm = "HmacSHA256")
        assertEquals("46119246", Totp.code(sha256, 59_000))
        assertEquals(1, Totp.secondsLeft(sha1, 59_000))
    }

    @Test fun `totp reads otpauth links and base32 secrets`() {
        val s = Totp.parse("otpauth://totp/Example%3Aalice%40mail.com?secret=JBSWY3DPEHPK3PXP&issuer=Example&digits=6&period=30")
        assertNotNull(s)
        assertEquals("Example", s!!.issuer); assertEquals("alice@mail.com", s.account)
        assertEquals("Hello!\u00de\u00ad\u00be\u00ef".toByteArray(Charsets.ISO_8859_1).toList(), s.secret.toList())
        assertNotNull(Totp.parse("jbsw y3dp ehpk 3pxp"))
        assertNull(Totp.parse("not a secret!"))
        assertNull(Totp.parse("otpauth://hotp/x?secret=JBSWY3DPEHPK3PXP"))
    }

    @Test fun `breach check sends only a hash prefix`() {
        assertEquals("5BAA6", PasswordBreach.prefix("password"))
        val response = "1E4C9B93F3F0682250B6CF8331B7EE68FD8:3861493\r\n0018A45C4D1DEF81644B54AB7F969B88D65:1"
        assertEquals(3861493, PasswordBreach.count("password", response))
        assertEquals(0, PasswordBreach.count("a much longer unusual passphrase 91!", response))
    }

    @Test fun `request otr list`() {
        val r = RequestOtr.parse("""[{"include":["https://www.loveisrespect.org/*"],"exclude":[]}]""")
        assertTrue(r.matches("https://www.loveisrespect.org/get-help/"))
        assertFalse(r.matches("https://example.com/"))
    }
}
