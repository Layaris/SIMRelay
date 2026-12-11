package com.simrelay.privileged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SanitizerTest {

    @Test fun masksIccidImsiAndPhoneNumbers() {
        val text = "iccid=8939104520001234567 imsi=222015551234567 num=+39 333 123 4567 pid=1234"
        val out = Sanitizer.sanitize(text)
        assertFalse(out.contains("8939104520001234567"))
        assertFalse(out.contains("222015551234567"))
        assertFalse(out.contains("333 123 4567"))
        assertTrue("numeri brevi non toccati", out.contains("pid=1234"))
        assertTrue(out.contains("89"))
    }

    @Test fun masksNumbersWrittenWithSeparators() {
        for (n in listOf("333 123 4567", "333-1234567", "333.123.4567", "02 1234 5678")) {
            val out = Sanitizer.sanitize("numero=$n fine")
            val visible = out.count { it.isDigit() }
            assertTrue("$n -> $out", visible <= 2)
        }
    }

    @Test fun datesTimesAndVersionsAreNotMasked() {
        val text = "2026-12-11 10:13:22 build UP1A.231005.007 Android 16 SDK 36"
        assertEquals(text, Sanitizer.sanitize(text))
    }

    @Test fun hexKeysAreNotMasked() {
        val out = Sanitizer.sanitize("subs=d45aeeed6312345667:SIM imsi=222015551234567")
        assertTrue(out, out.contains("d45aeeed6312345667"))
        assertFalse(out.contains("222015551234567"))
    }

    @Test fun maskPhoneShowsOnlyLastThreeDigits() {
        assertEquals("•••567", Sanitizer.maskPhone("+39 333 1234567"))
        assertEquals(null, Sanitizer.maskPhone(null))
        assertEquals("•••", Sanitizer.maskPhone("12"))
    }

    @Test fun stableKeyIsDeterministicAndHidesIccid() {
        val a = Sanitizer.stableKey("8939104520001234567", "sub:1")
        val b = Sanitizer.stableKey("8939104520001234567", "sub:7")
        assertEquals("stessa ICCID → stessa chiave anche se cambia il subId", a, b)
        assertEquals(16, a.length)
        assertFalse(a.contains("8939"))
        assertNotEquals(a, Sanitizer.stableKey(null, "sub:1"))
    }

    @Test fun keyedHashDependsOnInstallSecret() {
        val s1 = ByteArray(32) { 1 }
        val s2 = ByteArray(32) { 2 }
        val k1 = Sanitizer.stableKey("8939104520001234567", "x", s1)
        assertEquals(k1, Sanitizer.stableKey("8939104520001234567", "y", s1))
        assertNotEquals("segreti diversi → chiavi diverse", k1, Sanitizer.stableKey("8939104520001234567", "x", s2))
        assertNotEquals("HMAC diverso dall'hash semplice", k1, Sanitizer.stableKey("8939104520001234567", "x"))
    }
}
