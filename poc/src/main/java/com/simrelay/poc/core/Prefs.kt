package com.simrelay.poc.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/** Preferenze in storage protetto del dispositivo (disponibili prima del primo sblocco). */
class Prefs(context: Context) {

    private val sp: SharedPreferences = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("poc", Context.MODE_PRIVATE)

    var cycleConfigJson: String?
        get() = sp.getString("cycle_config", null)
        set(v) = sp.edit().putString("cycle_config", v).apply()

    /**
     * Stato del ciclo in corso: scritto PRIMA di ogni azione per poter recuperare dopo un crash.
     * commit() sincrono intenzionale: la scrittura deve essere su disco prima di toccare la SIM.
     */
    @Suppress("ApplySharedPref")
    var cycleStateJson: String?
        get() = sp.getString("cycle_state", null)
        set(v) { sp.edit().putString("cycle_state", v).commit() }

    var nextAlarmAt: Long
        get() = sp.getLong("next_alarm_at", 0L)
        set(v) = sp.edit().putLong("next_alarm_at", v).apply()

    var lastBootCheckAt: Long
        get() = sp.getLong("last_boot_check", 0L)
        set(v) = sp.edit().putLong("last_boot_check", v).apply()

    /** Ultimo slot logico noto per chiave SIM (serve per riaccendere una SIM spenta con SIM power). */
    fun rememberSlot(key: String, slot: Int) {
        if (slot < 0) return
        val o = JSONObject(sp.getString("last_slots", "{}")!!)
        o.put(key, slot)
        sp.edit().putString("last_slots", o.toString()).apply()
    }

    fun lastSlot(key: String): Int? {
        val o = JSONObject(sp.getString("last_slots", "{}")!!)
        return if (o.has(key)) o.getInt(key) else null
    }

    /** Metodo con cui ciascuna SIM è stata spenta l'ultima volta (verificato). */
    fun rememberOffMethod(key: String, method: String) {
        val o = JSONObject(sp.getString("off_methods", "{}")!!)
        o.put(key, method)
        sp.edit().putString("off_methods", o.toString()).apply()
    }

    fun offMethod(key: String): String? {
        val o = JSONObject(sp.getString("off_methods", "{}")!!)
        return if (o.has(key)) o.getString(key) else null
    }

    /** Dopo un riavvio: SIM gestite da rispegnere appena il motore privilegiato è disponibile. */
    var enforceOffPending: Boolean
        get() = sp.getBoolean("enforce_off_pending", false)
        set(v) { sp.edit().putBoolean("enforce_off_pending", v).apply() }

    /** Hash SMS recenti (deduplicazione). Mantiene al massimo 500 voci. */
    fun seenSmsHash(hash: String): Boolean {
        val list = sp.getString("sms_hashes", "")!!.split(',').filter { it.isNotBlank() }.toMutableList()
        if (hash in list) return true
        list += hash
        sp.edit().putString("sms_hashes", list.takeLast(500).joinToString(",")).apply()
        return false
    }
}
