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
            .put("t", AppClock.now())
            .put("type", type)
            .put("msg", Sanitizer.sanitize(message))
            .put("data", sanitizeStrings(data))
            .toString()
        synchronized(lock) {
            rotateIfNeeded()
            file.appendText(line + "\n")
        }
        android.util.Log.i("SimRelayPoC", "[$type] ${Sanitizer.sanitize(message)}")
    }

    /**
     * Sanitizza solo i valori testuali: i numeri (timestamp, contatori, id) restano intatti.
     * In precedenza l'intero JSON passava dal Sanitizer e i timestamp venivano mascherati.
     */
    internal fun sanitizeStrings(obj: JSONObject): JSONObject {
        val out = JSONObject()
        for (key in obj.keys()) {
            out.put(key, when (val v = obj.get(key)) {
                is String -> Sanitizer.sanitize(v)
                is JSONObject -> sanitizeStrings(v)
                is org.json.JSONArray -> org.json.JSONArray().also { arr ->
                    for (i in 0 until v.length()) {
                        val item = v.get(i)
                        arr.put(when (item) {
                            is String -> Sanitizer.sanitize(item)
                            is JSONObject -> sanitizeStrings(item)
                            else -> item
                        })
                    }
                }
                else -> v
            })
        }
        return out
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
