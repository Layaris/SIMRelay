package com.simrelay.poc.esim

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.simrelay.poc.core.EventLog
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Esito asincrono di IEuiccController.switchToSubscription*. */
data class EuiccResult(val resultCode: Int, val detailedCode: Int) {
    /** EuiccManager.EMBEDDED_SUBSCRIPTION_RESULT_OK = 0, RESOLVABLE_ERROR = 1, ERROR = 2 */
    val ok get() = resultCode == 0
    fun label() = when (resultCode) {
        0 -> "OK"
        1 -> "errore risolvibile (richiede interazione utente)"
        2 -> "errore (dettaglio $detailedCode)"
        else -> "codice $resultCode / $detailedCode"
    }
}

class EuiccResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        deliver(intent.getIntExtra(EXTRA_REQ, -1), resultCode, intent.getIntExtra(EXTRA_DETAILED_CODE, 0))
    }

    companion object {
        private const val ACTION = "com.simrelay.poc.EUICC_RESULT"
        private const val EXTRA_REQ = "req"
        private const val EXTRA_DETAILED_CODE = "android.telephony.euicc.extra.EMBEDDED_SUBSCRIPTION_DETAILED_CODE"
        private val counter = AtomicInteger(100)
        private val waiters = ConcurrentHashMap<Int, CompletableDeferred<EuiccResult>>()

        /** Consegna l'esito alla richiesta in attesa (anche usato dai test con un eUICC simulato). */
        fun deliver(req: Int, resultCode: Int, detailedCode: Int) {
            val result = EuiccResult(resultCode, detailedCode)
            EventLog.log("esim", "Esito switch eSIM: ${result.label()}",
                JSONObject().put("req", req).put("resultCode", result.resultCode).put("detailed", result.detailedCode))
            waiters.remove(req)?.complete(result)
        }

        fun requestIdOf(intent: Intent): Int = intent.getIntExtra(EXTRA_REQ, -1)

        /** PendingIntent esplicito e MUTABLE: il sistema aggiunge gli extra con il dettaglio. */
        fun newRequest(context: Context): Pair<PendingIntent, CompletableDeferred<EuiccResult>> {
            val req = counter.incrementAndGet()
            val deferred = CompletableDeferred<EuiccResult>()
            waiters[req] = deferred
            val intent = Intent(context, EuiccResultReceiver::class.java)
                .setAction(ACTION).putExtra(EXTRA_REQ, req)
            val pi = PendingIntent.getBroadcast(context, req, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            return pi to deferred
        }
    }
}
