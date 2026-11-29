package com.simrelay.poc.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.core.Prefs
import com.simrelay.privileged.InstallSecret
import com.simrelay.privileged.Sanitizer
import org.json.JSONObject

/**
 * Ricezione SMS per la PoC (test 7). NON salva il contenuto: registra mittente (mascherato se
 * numerico), subscription di arrivo, numero di parti, lunghezza e un'impronta per i duplicati.
 * Gli SMS originali restano nell'app Messaggi (nessuna cancellazione).
 */
class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (messages.isEmpty()) return

        val subId = intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX",
            intent.getIntExtra("subscription", -1))
        val slot = intent.getIntExtra("android.telephony.extra.SLOT_INDEX", intent.getIntExtra("slot", -1))
        val prefs = Prefs(context)

        // Un intent contiene le parti di un messaggio concatenato; si raggruppa per mittente.
        messages.filterNotNull().groupBy { it.displayOriginatingAddress ?: it.originatingAddress ?: "?" }
            .forEach { (sender, parts) ->
                val body = parts.joinToString("") { it.displayMessageBody ?: it.messageBody ?: "" }
                val ts = parts.minOf { it.timestampMillis }
                // HMAC con segreto per installazione: un hash semplice di mittente+ora+testo
                // permetterebbe di ricavare per forza bruta codici brevi (OTP) dal registro.
                val hash = Sanitizer.keyedHash(sender + "|" + ts + "|" + body, InstallSecret.get(context))
                val dup = prefs.seenSmsHash(hash)
                val senderShown = if (sender.any { it.isLetter() }) sender else Sanitizer.maskPhone(sender) ?: "?"
                EventLog.log("sms",
                    "SMS ${if (dup) "DUPLICATO " else ""}da $senderShown su subId $subId (slot $slot), " +
                        "${parts.size} parti, ${body.length} caratteri",
                    JSONObject().put("subId", subId).put("slot", slot).put("parts", parts.size)
                        .put("length", body.length).put("hash", hash).put("duplicate", dup)
                        .put("smsTimestamp", ts).put("alphanumericSender", sender.any { it.isLetter() }))
            }
    }

}
