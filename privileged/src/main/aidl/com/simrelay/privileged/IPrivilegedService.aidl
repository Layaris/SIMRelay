package com.simrelay.privileged;

import android.app.PendingIntent;

/**
 * Interfaccia del componente privilegiato eseguito da Shizuku come utente shell (uid 2000).
 *
 * REGOLA DI SICUREZZA: questa interfaccia espone SOLO operazioni in whitelist.
 * Non esistono (e non devono essere aggiunti) metodi per cancellare profili eSIM,
 * resettare l'eUICC, eseguire comandi shell arbitrari o modificare configurazioni operatore.
 *
 * Tutti i metodi restituiscono JSON (stringa) per restare indipendenti dalle differenze
 * dei Parcelable di sistema tra versioni Android / One UI.
 */
interface IPrivilegedService {
    /** Codice riservato da Shizuku per terminare il processo del servizio. */
    void destroy() = 16777114;

    /** uid e pid del processo (atteso uid 2000 = shell, 0 = root). */
    String getIdentity() = 1;

    /** Elenco subscription: all / available / active, con campi e chiave stabile (hash ICCID). */
    String getSubscriptions() = 2;

    /** Abilita/disabilita le applicazioni UICC della subscription (equivalente al toggle "Usa SIM"). */
    String setUiccApplicationsEnabled(int subId, boolean enabled) = 3;

    /** Alimentazione della SIM per slot fisico: 0 = DOWN, 1 = UP, 2 = UP_PASS_THROUGH. */
    String setSimPowerState(int slotIndex, int state) = 4;

    /**
     * Attiva un profilo eSIM (subId valido) o disattiva il profilo attivo sulla porta
     * (subId = -1). NON cancella mai profili. Il risultato asincrono arriva su callback.
     */
    String switchEsimProfile(int cardId, int subId, int portIndex, in PendingIntent callback) = 5;

    /** Stato di registrazione di rete per slot logico (phoneId). */
    String getServiceState(int slotIndex) = 6;

    /** Modalità aereo tramite `cmd connectivity airplane-mode`. */
    String setAirplaneMode(boolean enabled) = 7;

    /** Proprietà del dispositivo in whitelist (modello, Android, One UI, baseband...). */
    String getDeviceInfo() = 8;

    /** Informazioni slot/card UICC (eUICC, porte, stato). */
    String getUiccInfo() = 9;

    /** Diagnostica di sola lettura, identificata da ID in whitelist. Output sanitizzato. */
    String runDiagnostic(String id) = 10;

    /** Stato modalità aereo. */
    String getAirplaneMode() = 11;

    /**
     * Segreto per installazione (esadecimale) usato per calcolare le chiavi stabili delle SIM
     * come HMAC dell'ICCID: senza segreto un hash dell'ICCID è invertibile per forza bruta.
     */
    void setKeySecret(String secretHex) = 12;
}
