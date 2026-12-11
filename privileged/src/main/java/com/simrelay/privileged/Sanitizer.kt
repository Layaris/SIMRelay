package com.simrelay.privileged

import java.security.MessageDigest

/**
 * Rimozione di dati sensibili da testi diagnostici (log, dumpsys, report esportati).
 *
 * - Sequenze di 7 o più cifre (ICCID, IMSI, IMEI, numeri di telefono) vengono mascherate
 *   lasciando solo le prime 2 e le ultime 2 cifre.
 * - Numeri in formato internazionale (+39 333 ...) vengono mascherati allo stesso modo.
 * - EID (32 cifre) ricade nella stessa regola.
 *
 * Nessun filtro automatico è perfetto: i report vanno comunque condivisi con prudenza.
 */
object Sanitizer {

    // Cifre non adiacenti a caratteri esadecimali: le chiavi/impronte esadecimali (es. chiave
    // stabile della SIM) non vanno mascherate, numeri di telefono/ICCID/IMSI sì.
    private val longDigits = Regex("""(?<![0-9A-Fa-f])\d{7,}(?![0-9A-Fa-f])""")
    private val phoneLike = Regex("""\+\d[\d \-]{6,}\d""")
    private val iccidHex = Regex("""\b89[0-9A-Fa-f]{16,20}\b""")
    // Numeri nazionali scritti con separatori (333 123 4567, 333-1234567, 02 1234 5678): prima
    // restavano visibili 7 cifre su 10. Non colpisce date (2026-12-11), orari o versioni.
    private val phoneSeparated = Regex("""(?<![\d.\-])\d{2,4}[ .\-]\d{3,4}(?:[ .\-]?\d{2,4})(?![\d.\-])""")

    fun maskDigits(value: String): String =
        if (value.length <= 4) "•".repeat(value.length)
        else value.take(2) + "•".repeat(value.length - 4) + value.takeLast(2)

    /** Maschera tutte le cifre tranne le ultime 2, lasciando i separatori. */
    private fun maskKeepingSeparators(v: String): String {
        var keep = 2
        return v.reversed().map { c -> if (c.isDigit()) { if (keep > 0) { keep--; c } else '•' } else c }
            .joinToString("").reversed()
    }

    fun sanitize(text: String): String {
        var out = iccidHex.replace(text) { maskDigits(it.value) }
        out = phoneLike.replace(out) { m -> maskDigits(m.value.filter { it.isDigit() || it == '+' }) }
        out = phoneSeparated.replace(out) { m -> maskKeepingSeparators(m.value) }
        out = longDigits.replace(out) { maskDigits(it.value) }
        return out
    }

    /** Numero di telefono mostrabile in UI: solo ultime 3 cifre. */
    fun maskPhone(number: String?): String? {
        if (number.isNullOrBlank()) return null
        val digits = number.filter { it.isDigit() }
        if (digits.length < 4) return "•••"
        return "•••" + digits.takeLast(3)
    }

    /**
     * Chiave stabile non reversibile per identificare una SIM tra riavvii e cambi di
     * subscriptionId. Derivata dall'ICCID ma senza esporlo.
     */
    fun stableKey(iccid: String?, fallback: String, secret: ByteArray? = null): String {
        val src = if (!iccid.isNullOrBlank()) "iccid:$iccid" else "fallback:$fallback"
        return keyedHash(src, secret)
    }

    /**
     * HMAC-SHA256 con segreto per installazione (troncato a 64 bit) oppure SHA-256 se il segreto
     * manca. Con l'HMAC l'impronta non è invertibile senza il segreto, che resta sul dispositivo.
     */
    fun keyedHash(value: String, secret: ByteArray?): String {
        val digest = if (secret != null && secret.isNotEmpty()) {
            val mac = javax.crypto.Mac.getInstance("HmacSHA256")
            mac.init(javax.crypto.spec.SecretKeySpec(secret, "HmacSHA256"))
            mac.doFinal(value.toByteArray())
        } else {
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        }
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
