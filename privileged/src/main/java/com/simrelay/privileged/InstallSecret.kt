package com.simrelay.privileged

import android.content.Context
import java.security.SecureRandom

/**
 * Segreto casuale per installazione (32 byte) in storage protetto del dispositivo, usato per le
 * impronte HMAC (chiavi stabili delle SIM, deduplicazione SMS). Non lascia mai il dispositivo,
 * non viene esportato nei report. Nell'app finale sarà protetto con Android Keystore.
 */
object InstallSecret {
    @Volatile private var cached: ByteArray? = null

    fun get(context: Context): ByteArray {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val sp = context.createDeviceProtectedStorageContext()
                .getSharedPreferences("simrelay_secret", Context.MODE_PRIVATE)
            val hex = sp.getString("install_secret", null) ?: ByteArray(32)
                .also { SecureRandom().nextBytes(it) }
                .joinToString("") { "%02x".format(it) }
                .also { sp.edit().putString("install_secret", it).commit() }
            val bytes = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            cached = bytes
            return bytes
        }
    }

    fun hex(context: Context): String = get(context).joinToString("") { "%02x".format(it) }
}
