# Changelog

## 0.2.1-poc — 2026-12-11
### Corretto (audit del codice)
- Una SIM spenta su più livelli (es. applicazioni UICC + alimentazione, oppure profilo eSIM + UICC)
  veniva riaccesa solo con il metodo memorizzato e restava spenta per sempre: ora la riattivazione
  ripristina tutti i livelli (alimentazione → profilo eSIM → UICC).
- Collaudo automatico: se interrotto durante una verifica (uscita dall'app) il ripristino dello
  stato iniziale veniva saltato e una SIM poteva restare accesa; ora il ripristino è sempre eseguito.
- Collaudo interrotto anche con processo ucciso: lo stato da ripristinare è salvato su disco e
  ripristinato dal recupero automatico (watchdog, riavvio, ritorno di Shizuku).
- Test modalità aereo: ripristina lo stato iniziale invece di lasciare l'aereo attivo.
### Corretto (secondo audit)
- Privacy: numeri di telefono scritti con spazi o trattini ora mascherati nei report.
- SIM elencata due volte da Android: viene usata la voce attiva, non quella obsoleta.
- Ciclo e collaudo/comandi manuali non agiscono più sulle SIM contemporaneamente.
- Esiti eSIM tardivi non più attribuibili a richieste nuove; preferenze protette da accessi concorrenti.
- 258 test automatici (nuovi test di regressione).

## 0.2.0-poc — 2026-11-29
### Collaudo sul telefono
- Collaudo automatico senza computer (Diagnostica → Collaudo automatico → Condividi report).
- Guida passo passo: `docs/05-collaudo-telefono.md`. Regole per agenti IA: `AGENTS.md`, stato: `docs/STATO-SVILUPPO.md`.

### Test
- 234 test automatici: JVM + Robolectric sui framework AOSP API 30–37 (Android 11 → 17).
- Compatibilità delle API nascoste verificata su ogni livello API (catalogo unico delle chiamate).
- Dispositivo simulato (`FakePrivilegedService`) e ciclo verificato in tempo virtuale.
- SMS con PDU SMS-DELIVER reali (concatenati, UCS-2, mittenti alfanumerici, duplicati).
- E2E su emulatore Android 16 (TCG): chiamate privilegiate reali, SMS reali, modalità aereo.
- Android 17 su emulatore: boot, installazione e servizio privilegiato verificati; telefonia non
  completata per instabilità dell'emulazione software (affidata alla CI con KVM).
- Script `scripts/e2e/run-e2e.sh` (via Shizuku) e `scripts/e2e/cli-e2e.sh` (senza Shizuku), bash + PowerShell.
- CI GitHub Actions: unit test, build release/e2e, E2E su emulatori API 34/35/36/37.0.

### Corretto (33 problemi, dettagli in docs/04-report-test.md)
- Revisione indipendente: tracciamento di tutte le SIM accese, recupero che non si arrende,
  letture fallite mai considerate verifiche, binder di sistema riacquisiti, HMAC per le impronte.
- Crash all'avvio per race con il binder di Shizuku.
- Crash su Android 11 (`canScheduleExactAlarms`).
- Stato SIM e stato di rete non leggibili su Android 11–14.
- Watchdog inefficace con SIM rimasta accesa.
- Timeout e concorrenza nel collegamento al servizio privilegiato.
- Annullamento del ciclo intercettato per errore.
- Versione del servizio non aggiornata dopo un update dell'app.
- Timestamp mascherati nel registro, report post-riavvio fuorviante e altri.

### Aggiunto
- Rilevamento di `canDisablePhysicalSubscription` e metodo di controllo **Automatico** (predefinito).
- Build di collaudo `e2e` (R8) e build release minificata.
- `PrivilegedCli`: servizio privilegiato eseguibile da shell ADB per la diagnostica.

### Rimosso
- Dipendenza HiddenApiBypass (non necessaria nei processi `app_process`).

## 0.1.0-poc — 2026-11-29
### Aggiunto
- Ricerca tecnica (`docs/01`), confronto architetture preliminare (`docs/02`), piano di test PoC (`docs/03`).
- Modulo `:privileged`: Shizuku UserService con operazioni in whitelist (subscription, UICC apps,
  SIM power, switch profilo eSIM senza cancellazione, stato rete, modalità aereo, diagnostica di sola lettura).
- App `:poc`:
  - classificazione delle SIM;
  - attivazione/disattivazione con verifica dello stato reale;
  - ciclo sequenziale persistente con watchdog e recupero;
  - allarmi esatti;
  - ricezione SMS (solo metadati);
  - controllo post-riavvio;
  - report sanitizzato;
  - confronto snapshot con il SIM Manager Samsung.
- Script ADB (bash/PowerShell): diagnostica, setup, test Doze, logcat.
- 16 test unitari JVM.

### Non verificato
- Tutte le funzionalità sul dispositivo reale (Galaxy S24 Plus non ancora collegato).
- Script PowerShell non eseguiti (ambiente di sviluppo Linux).
