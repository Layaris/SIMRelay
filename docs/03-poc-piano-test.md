# 03 — Proof of concept: installazione e piano di test

> **Nessun test è stato ancora eseguito su un dispositivo reale.** La PoC è coperta da 199 test
> automatici (JVM + Robolectric su API 30–37) e da test end-to-end su emulatore Android 16
> (vedi `04-report-test.md`). Ogni riga della matrice qui sotto resta **NON ESEGUITO** finché
> non viene provata sul Galaxy S24 Plus.

## 1. Prerequisiti

- Galaxy S24 Plus con almeno una SIM fisica e una eSIM (ideale: 2 eSIM).
- Un secondo telefono per inviare SMS di test a ciascuna linea.
- PC con [Android Platform Tools](https://developer.android.com/tools/releases/platform-tools) (adb).
- **Shizuku** installato ([pagina ufficiale](https://shizuku.rikka.app/download/), Play Store, oppure
  il fork mantenuto [thedjchi/Shizuku](https://github.com/thedjchi/Shizuku/releases)).
- Sul telefono:
  - Opzioni sviluppatore → **Debug USB** e **Debug wireless** attivi;
  - **Auto Blocker** disattivato durante la configurazione (Impostazioni → Sicurezza e privacy).

## 2. Installazione

1. Collega il telefono via USB ed esegui (Linux/macOS):
   ```bash
   scripts/adb/diagnose.sh
   ```
   (Windows: `.\scripts\adb\diagnose.ps1`.) Il file prodotto contiene modello, Android, One UI
   e i permessi dell'utente shell. **Inviamelo**: confermerà le ipotesi della ricerca.
2. Installa la PoC, concedi i permessi e avvia Shizuku:
   ```bash
   scripts/adb/setup.sh --start-shizuku --shizuku-autostart
   ```
   Lo script usa `poc/build/outputs/apk/debug/poc-debug.apk`, oppure passa il percorso dell'APK
   come argomento.
3. Apri **SIM Relay PoC** → *Dispositivo* → **Concedi permesso** (Shizuku).
4. Sempre in *Dispositivo* verifica che i permessi risultino concessi e, su Samsung:
   Impostazioni → Batteria → Limiti utilizzo in background → aggiungi la PoC a **App mai in sospensione**.

## 2b. Test automatici con un comando (opzionale)

Con il telefono collegato e la build debug installabile:
```bash
scripts/e2e/run-e2e.sh --with-cycle
```
Lo script avvia Shizuku, verifica l'identità shell, spegne e riaccende la prima SIM con due
metodi verificando lo stato reale, prova la modalità aereo ed esegue un ciclo completo di 1 minuto.
Stampa un riepilogo PASS/FAIL. **Attenzione:** interrompe temporaneamente la prima SIM.

### Collaudo delle chiamate privilegiate senza Shizuku

Con il solo cavo USB (o debug wireless) si può collaudare subito il cuore tecnico (lettura SIM,
spegnimento e accensione con verifica, modalità aereo) eseguendo il servizio privilegiato
dalla shell ADB, senza installare Shizuku:
```bash
./gradlew :poc:assembleE2e
scripts/e2e/cli-e2e.sh --power
```
L'esito "spegnimento non eseguito dal modem" non è un errore dell'app: indica che quel metodo
non è supportato dal modem (vedi `canDisablePhysicalSubscription` nel riepilogo).

## 3. Prima raccolta dati (senza modificare nulla)

1. *SIM* → controlla l'elenco: per ogni SIM sono indicati tipo, slot, porta, attiva, UICC
   abilitata, registrata e visibile senza privilegi.
2. *Diagnostica* → **Esporta report completo (dumpsys)** e inviamelo.
3. *Diagnostica* → **Snapshot A** → disattiva **manualmente** una SIM dal SIM Manager Samsung →
   **Snapshot B + differenze**. Ripeti con una eSIM. Le differenze mostrano cosa cambia Samsung.

## 4. Matrice dei test PoC

Per ogni test annota l'esito mostrato dall'app ("VERIFICATO" / "NON VERIFICATO" con i singoli
controlli ✓ ✗ ⚠ ?) e cosa mostra il SIM Manager Samsung.

| # | Test | Procedura | Risultato atteso (verificato dallo stato reale) | Esito |
|---|---|---|---|---|
| 1 | Attivazione SIM fisica | *SIM* → SIM fisica → metodo *Applicazioni UICC* → **Attiva e verifica** | subscription attiva ✓, UICC abilitata ✓, registrata ✓ | NON ESEGUITO |
| 2 | Disattivazione SIM fisica | Stessa SIM → **Disattiva e verifica** (conferma se è in uso) | non attiva ✓, UICC disabilitata ✓, non registrata ✓; Samsung mostra la SIM spenta? | NON ESEGUITO |
| 3 | Attivazione eSIM | eSIM → *Applicazioni UICC*, poi ripetere con *Profilo eSIM* | come test 1; per *Profilo eSIM* esito eUICC "OK" | NON ESEGUITO |
| 4 | Disattivazione eSIM | come test 2, con entrambi i metodi | come test 2; il profilo resta nell'elenco (mai cancellato) | NON ESEGUITO |
| 5 | Passaggio automatico | Includi 2–3 SIM nel ciclo, permanenza 1 min → *Test* → **Avvia ciclo ora** | report: ogni SIM attivata, registrata e spenta verificata; nessuna SIM resta accesa | NON ESEGUITO |
| 6 | Registrazione sulla rete | Ricavata dai test 1, 3 e 5: tempo di registrazione nel report | registrazione entro il timeout; tempo annotato | NON ESEGUITO |
| 7 | Ricezione SMS | Durante la permanenza invia un SMS dal secondo telefono alla SIM accesa | evento `sms` con il subId corretto; conteggio nel report del ciclo | NON ESEGUITO |
| 8 | Schermo spento | *Test* → **Tra 2 min** → spegni lo schermo | il ciclo parte all'orario, report in notifica | NON ESEGUITO |
| 9 | Telefono bloccato | come 8, con blocco sicuro (PIN/biometria) | come 8 | NON ESEGUITO |
| 10 | Senza computer | Avvia Shizuku, scollega il PC, ripeti 8 | come 8 | NON ESEGUITO |
| 11 | Riavvio | a) riavvia con un ciclo pianificato; b) riavvia durante la permanenza; c) riavvia dopo uno spegnimento via *Alimentazione SIM* | eventi `boot`; Shizuku disponibile o notifica; ciclo interrotto → SIM spenta dal recupero (anche quando Shizuku torna attivo più tardi); allarme ripianificato; c) SIM gestite rispente dopo il boot | NON ESEGUITO |
| 12 | Doze e risparmio energetico | **Tra 15 min**, schermo spento e telefono fermo, oppure `scripts/adb/doze-test.sh enter`; ripeti con risparmio energetico attivo | il ciclo parte all'orario (±1 min con `setAlarmClock`) | NON ESEGUITO |
| 13 | eSIM inattive accessibili | *SIM*: un profilo eSIM spento compare tra le "disponibili"? | elencato con `inAvailable` e non attivo | NON ESEGUITO |
| 14 | Metodo *Alimentazione SIM* e *Automatico* | Solo su SIM fisica: disattiva/attiva con *Alimentazione SIM*; poi con *Automatico* | stato verificato o "non eseguito dal modem" documentato; in *Automatico* il secondo tentativo usa il metodo alternativo | NON ESEGUITO |
| 15 | Fallback modalità aereo | *Test* → **Esegui test aereo** | modalità aereo comandata e verificata; stato Wi-Fi prima/dopo annotato | NON ESEGUITO |
| 16 | Watchdog | Avvia un ciclo, poi Impostazioni → App → PoC → **Arresto forzato** durante la permanenza; riapri l'app → *Recupera ciclo interrotto* | la SIM accesa dal ciclo viene spenta e verificata; esito "interrotto"; un nuovo ciclo non parte finché il recupero è in sospeso | NON ESEGUITO |
| 17 | Shizuku interrotto | Durante un ciclo disattiva il debug wireless | ciclo segnala errore, recupero rimandato con notifica; dopo il riavvio di Shizuku il recupero spegne la SIM | NON ESEGUITO |

Nota sul test 16: dopo un **arresto forzato** Android annulla gli allarmi dell'app e non le
consegna broadcast finché l'utente non la riapre. È un limite della piattaforma: il recupero
avviene alla riapertura o al riavvio successivo.

## 5. Cosa inviare dopo i test

- Il file di `diagnose.sh`.
- Il report completo esportato dall'app dopo i test (sanitizzato, senza testi SMS).
- Le differenze degli snapshot (test di confronto con il SIM Manager Samsung).
- Per ogni test della matrice: esito e osservazioni.

Con questi dati verrà fissata l'architettura definitiva (`02-architettura.md`) e si passerà alle
fasi successive: SMS, coda offline, inoltro Telegram, scheduling completo e interfaccia finale.
