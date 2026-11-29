package com.simrelay.poc

import android.app.Application
import android.content.Intent
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.sms.SmsReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

/**
 * Ricezione SMS con PDU SMS-DELIVER reali (3GPP TS 23.040), decodificati dal codice del
 * framework Android di ogni livello API.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 33, 34, 35, 36, 37])
class SmsReceiverTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before fun clear() = EventLog.clear()

    private fun intent(subId: Int, vararg pdus: ByteArray) = Intent(Telephony.Sms.Intents.SMS_RECEIVED_ACTION)
        .putExtra("pdus", arrayOf<Any>(*pdus))
        .putExtra("format", "3gpp")
        .putExtra("android.telephony.extra.SUBSCRIPTION_INDEX", subId)
        .putExtra("android.telephony.extra.SLOT_INDEX", 1)

    private fun smsEvents() = EventLog.read(type = "sms")

    @Test fun gsm7FromInternationalNumberIsLoggedWithMaskedSender() {
        SmsReceiver().onReceive(app, intent(3, Pdu.deliver("+393331234567", "Credito residuo 5 euro", ucs2 = false)))
        val e = smsEvents().single()
        assertEquals(3, e.data.getInt("subId"))
        assertEquals(1, e.data.getInt("parts"))
        assertEquals("Credito residuo 5 euro".length, e.data.getInt("length"))
        assertTrue(e.message, e.message.contains("•••567"))
        assertFalse("numero completo mai registrato", e.message.contains("3331234567"))
        assertFalse("contenuto mai registrato", e.toString().contains("Credito"))
        assertTrue("timestamp SMS conservato (numerico, non mascherato)", e.data.optLong("smsTimestamp") > 1_000_000_000_000L)
    }

    @Test fun alphanumericSenderWithUnicodeText() {
        val text = "تم تجديد باقتك. Il tuo piano è stato rinnovato ✓"
        SmsReceiver().onReceive(app, intent(5, Pdu.deliver("Etisalat", text, ucs2 = true)))
        val e = smsEvents().single()
        assertTrue(e.message, e.message.contains("Etisalat"))
        assertTrue(e.data.getBoolean("alphanumericSender"))
        assertEquals(text.length, e.data.getInt("length"))
    }

    @Test fun concatenatedMessageIsReassembledAsOneEvent() {
        val part1 = "Prima parte di un messaggio lungo che supera i limiti di un singolo SMS, "
        val part2 = "seconda parte con caratteri àèìòù."
        SmsReceiver().onReceive(app, intent(3,
            Pdu.deliver("+393331234567", part1, ucs2 = true, concat = Triple(0x2A, 2, 1)),
            Pdu.deliver("+393331234567", part2, ucs2 = true, concat = Triple(0x2A, 2, 2)),
        ))
        val e = smsEvents().single()
        assertEquals(2, e.data.getInt("parts"))
        assertEquals((part1 + part2).length, e.data.getInt("length"))
    }

    @Test fun duplicateDeliveryIsFlagged() {
        val pdu = Pdu.deliver("+393331234567", "Messaggio", ucs2 = false)
        SmsReceiver().onReceive(app, intent(3, pdu))
        SmsReceiver().onReceive(app, intent(3, pdu))
        val events = smsEvents()
        assertEquals(2, events.size)
        assertFalse(events[0].data.getBoolean("duplicate"))
        assertTrue(events[1].data.getBoolean("duplicate"))
        assertTrue(events[1].message.contains("DUPLICATO"))
    }

    @Test fun twoSendersInSameBroadcastAreSeparated() {
        SmsReceiver().onReceive(app, intent(3,
            Pdu.deliver("+393331234567", "uno", ucs2 = false),
            Pdu.deliver("+393339876543", "due", ucs2 = false),
        ))
        assertEquals(2, smsEvents().size)
    }

    @Test fun otherActionsAreIgnored() {
        SmsReceiver().onReceive(app, Intent("android.provider.Telephony.WAP_PUSH_RECEIVED"))
        assertTrue(smsEvents().isEmpty())
    }
}

/** Costruttore minimale di PDU SMS-DELIVER per i test. */
object Pdu {

    /**
     * @param concat (riferimento, totale parti, numero parte) per SMS concatenati (UDH IEI 00).
     */
    fun deliver(sender: String, text: String, ucs2: Boolean, concat: Triple<Int, Int, Int>? = null): ByteArray {
        require(ucs2 || concat == null) { "Nel test i concatenati usano UCS-2" }
        val out = ByteArrayOutputStream()
        out.write(0x00) // nessun SMSC
        out.write(0x04 or (if (concat != null) 0x40 else 0)) // SMS-DELIVER, MMS, UDHI
        writeAddress(out, sender)
        out.write(0x00) // PID
        out.write(if (ucs2) 0x08 else 0x00) // DCS
        out.write(byteArrayOf(0x62, 0x11, 0x92.toByte(), 0x01, 0x51, 0x03, 0x61)) // 29/11/26 10:15:30 +04:00
        if (ucs2) {
            val udh = concat?.let { (ref, total, seq) -> byteArrayOf(0x05, 0x00, 0x03, ref.toByte(), total.toByte(), seq.toByte()) }
                ?: ByteArray(0)
            val body = text.toByteArray(Charsets.UTF_16BE)
            out.write(udh.size + body.size)
            out.write(udh)
            out.write(body)
        } else {
            val septets = text.map { gsm7(it) }.toIntArray()
            out.write(septets.size)
            out.write(pack7(septets))
        }
        return out.toByteArray()
    }

    private fun writeAddress(out: ByteArrayOutputStream, sender: String) {
        if (sender.startsWith("+") || sender.all { it.isDigit() }) {
            val digits = sender.removePrefix("+")
            out.write(digits.length)
            out.write(if (sender.startsWith("+")) 0x91 else 0x81)
            val padded = if (digits.length % 2 == 1) digits + "F" else digits
            for (i in padded.indices step 2) {
                val lo = padded[i].digitToInt(16)
                val hi = padded[i + 1].digitToInt(16)
                out.write((hi shl 4) or lo)
            }
        } else {
            val packed = pack7(sender.map { gsm7(it) }.toIntArray())
            out.write((sender.length * 7 + 3) / 4) // semi-ottetti utili
            out.write(0xD0) // alfanumerico
            out.write(packed)
        }
    }

    /** Alfabeto GSM di base: per lettere, cifre e punteggiatura comune coincide con ASCII. */
    private fun gsm7(c: Char): Int {
        require(c.isLetterOrDigit() && c.code < 128 || c in " .,!?:") { "carattere non supportato nel test: $c" }
        return c.code
    }

    private fun pack7(septets: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        var acc = 0
        var bits = 0
        for (s in septets) {
            acc = acc or ((s and 0x7F) shl bits)
            bits += 7
            while (bits >= 8) {
                out.write(acc and 0xFF)
                acc = acc ushr 8
                bits -= 8
            }
        }
        if (bits > 0) out.write(acc and 0xFF)
        return out.toByteArray()
    }
}
