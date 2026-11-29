package com.simrelay.poc.core

import android.content.Context
import com.simrelay.privileged.Sanitizer
import org.json.JSONObject
import java.io.File

/**
 * Registro eventi persistente (JSON lines) nello storage protetto del dispositivo,
 * scrivibile anche prima del primo sblocco (LOCKED_BOOT_COMPLETED).
 *
 * Non contiene mai: contenuto degli SMS, token, ICCID/IMSI in chiaro, numeri completi.
 * Tutti i messaggi passano dal Sanitizer.
 */
object EventLog {

    data class Event(
        val time: Long,
        val type: String,
        val message: String,
        val data: JSONObject,
    )

    private const val MAX_BYTES = 1_000_000L
    private lateinit var file: File
    private val lock = Any()

    fun init(context: Context) {
        val dir = context.createDeviceProtectedStorageContext().filesDir
        file = File(dir, "events.jsonl")
    }

    fun log(type: String, message: String, data: JSONObject = JSONObject()) {
        val line = JSONObject()
            .put("t", System.currentTimeMillis())
            .put("type", type)
            .put("msg", Sanitizer.sanitize(message))
            .put("data", JSONObject(Sanitizer.sanitize(data.toString())))
            .toString()
        synchronized(lock) {
            rotateIfNeeded()
            file.appendText(line + "\n")
        }
        android.util.Log.i("SimRelayPoC", "[$type] ${Sanitizer.sanitize(message)}")
    }

    fun read(limit: Int = 500, since: Long = 0L, type: String? = null): List<Event> = synchronized(lock) {
        if (!file.exists()) return emptyList()
        file.readLines().asSequence()
            .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
            .map { Event(it.optLong("t"), it.optString("type"), it.optString("msg"), it.optJSONObject("data") ?: JSONObject()) }
            .filter { it.time >= since && (type == null || it.type == type) }
            .toList()
            .takeLast(limit)
    }

    fun clear() = synchronized(lock) { if (::file.isInitialized) file.delete() }

    private fun rotateIfNeeded() {
        if (file.exists() && file.length() > MAX_BYTES) {
            val old = File(file.parentFile, "events.old.jsonl")
            old.delete()
            file.renameTo(old)
        }
    }
}
