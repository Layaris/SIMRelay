# 05 — Collaudo sul telefono, passo passo (senza computer)

Valido per qualsiasi telefono Android 11+ (riferimento: Galaxy S24+). Durata: 20–40 minuti.
Serve una rete **Wi-Fi** (per avviare Shizuku senza computer).

## A. Installazione dell'app
1. Scarica l'APK: dall'ultima release (https://github.com/Layaris/SIMRelay/releases/latest, file
   `simrelay-poc.apk`) oppure dal file inviato dallo sviluppatore (`poc-debug.apk`).
2. Apri il file scaricato → se richiesto, consenti l'installazione da questa fonte → **Installa**.
3. **Android 15 o successivo** (S24 con One UI 7/8): Impostazioni → App → **SIM Relay PoC** → menu ⋮
   in alto a destra → **Consenti impostazioni con restrizioni** (senza questo il permesso SMS è bloccato).

## B. Avvio di Shizuku (una volta; da ripetere dopo ogni riavvio del telefono)
1. Installa **Shizuku** dal Play Store.
2. Attiva le Opzioni sviluppatore: Impostazioni → Info sul telefono → Informazioni software →
   tocca 7 volte **Numero build**.
3. Impostazioni → **Opzioni sviluppatore** → attiva **Debug wireless** (Wi-Fi connesso).
4. Apri Shizuku → **Abbinamento** (Pairing) → segui le istruzioni: in Debug wireless tocca
   **Abbina dispositivo con codice di abbinamento** e inserisci il codice nella notifica di Shizuku.
5. In Shizuku premi **Avvia**: deve comparire "Shizuku è in esecuzione".
6. Samsung: Impostazioni → Sicurezza e privacy → **Auto Blocker** deve essere disattivato se blocca il debug.

## C. Prima configurazione dell'app
1. Apri **SIM Relay PoC** → scheda **Dispositivo**.
2. **Concedi permesso** (Shizuku) → Consenti.
3. **Richiedi permessi** → consenti Telefono, SMS, Notifiche.
4. **Allarmi esatti** → attiva. **Batteria: senza restrizioni** → Consenti.
5. Samsung: Impostazioni → Batteria → Limiti utilizzo in background → **App mai in sospensione** → aggiungi SIM Relay PoC.
6. Verifica nella scheda Dispositivo: stato Shizuku "pronto", tutti i permessi ✓.

## D. Collaudo automatico
1. Scheda **Diagnostica** → sezione **Collaudo automatico (senza computer)**.
2. Prima prova (solo lettura): lascia gli interruttori spenti → **Avvia collaudo** → **Condividi report**
   → mandalo allo sviluppatore.
3. Seconda prova (completa): attiva **Test spegnimento/accensione SIM** e **Test modalità aereo** →
   **Avvia collaudo** → conferma. Tieni l'app aperta e lo schermo acceso fino al messaggio
   "Collaudo terminato" (pochi minuti per ogni SIM; durante il test le linee non ricevono chiamate/SMS;
   lo stato iniziale viene sempre ripristinato).
4. **Condividi report** → mandalo allo sviluppatore.

## E. Prova SMS reale (facoltativa)
1. Scheda SIM → su una SIM attiva tocca **Attiva e verifica** (se già attiva, salta).
2. Da un altro telefono invia un SMS a quel numero.
3. Scheda Diagnostica → **Eventi**: deve comparire `[sms] SMS da •••xyz su subId …` (senza testo).

## F. Prova ciclo con schermo spento (facoltativa)
1. Scheda SIM → spunta **Includi nel ciclo di test** su una SIM.
2. Scheda Test → **Permanenza dopo registrazione** = 1 (tasto −) → **Tra 2 min (schermo spento)** → spegni lo schermo e attendi 5 minuti.
3. Riaccendi: deve esserci la notifica "report ciclo". Esporta il report (Diagnostica → **Esporta report**) e invialo.

## Cosa inviare
I report del punto D (ed eventualmente F). Non contengono numeri completi, ICCID né testi degli SMS.
Il riepilogo in cima indica per ogni SIM e metodo "funziona / non funziona": è l'informazione chiave
per scegliere il metodo di controllo definitivo.
