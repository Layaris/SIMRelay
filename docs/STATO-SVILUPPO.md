# Stato dello sviluppo (per riprendere da una nuova sessione o da un'altra IA)

Ultimo aggiornamento: 2026-12-11 — versione **0.2.1-poc** (audit del codice: 2 bug gravi corretti, vedi `docs/04-report-test.md` #34–35).
Leggi prima `AGENTS.md` (regole), poi questo file. Specifica del cliente: `docs/00-specifica.md`.

## Dove siamo
| Fase (ordine della specifica §24) | Stato |
|---|---|
| Ricerca tecnica, analisi S24+ | ✅ `docs/01-ricerca-tecnica.md` |
| Confronto motori, architettura | ✅ `docs/02-architettura.md` (scelta: app + **Shizuku**, adattatori sostituibili) |
| PoC controllo SIM, ciclo, SMS, Doze, riavvio | ✅ codice + test simulati e su emulatore |
| **Collaudo su telefono reale** | ⏳ **in attesa dei report dell'utente** (`docs/05-collaudo-telefono.md`) |
| Comunicazione motore definitiva, SMS completo, coda offline, Telegram, UI completa, backup… | ❌ da fare (fasi 7+) |

## Cosa è verificato e dove
- **JVM + Robolectric (API 30–37):** 247 test verdi (`./gradlew testDebugUnitTest`).
- **Emulatori CI (API 34/35/36/37, KVM):** installazione, Shizuku, servizio uid 2000, rilevamento SIM,
  riattivazione con registrazione, modalità aereo, SMS ricevuto senza contenuto nei log, allarme esatto
  in Doze. Lo **spegnimento** della SIM non viene eseguito dal modem dell'emulatore (limite noto, non bug).
- **Dispositivo reale:** NIENTE ancora verificato. Non dichiarare funzionante lo spegnimento SIM su S24+
  finché il report del collaudo automatico non lo conferma.

## Decisioni chiave
- Servizio privilegiato via Shizuku (shell, uid 2000) con sole operazioni in whitelist; API nascoste
  catalogate in `SystemCalls.kt` e testate per livello API.
- Metodo di controllo **AUTO**: `setUiccApplicationsEnabled` → alternativa (`setSimPowerStateForSlot`
  per fisiche, `switchToSubscription` per eSIM); memorizza per SIM il metodo che ha funzionato.
- Ogni operazione è confermata leggendo lo **stato reale** (`StateVerifier`); lettura fallita ≠ verificato.
- Invariante di sicurezza: `CycleState.leftOnKeys` persistito + watchdog + recupero al boot.
- Privacy: `Sanitizer`, chiavi SIM e impronte SMS in HMAC con `InstallSecret`.

## Scoperte importanti
- Su alcuni modem `setUiccApplicationsEnabled` risponde ok ma la SIM resta accesa:
  si controlla `canDisablePhysicalSubscription` e si verifica lo stato.
- Shizuku uccide l'avvio del UserService dopo 30 s (problema solo su emulatori lenti).
- Android 15+: "impostazioni con restrizioni" per app installate da file (permesso SMS).

## Rischi residui noti (dall'audit 2026-12)
- Collaudo automatico: se il processo viene ucciso (non solo l'uscita dall'app) mentre una SIM è
  accesa dal collaudo, non c'è recupero persistente come per il ciclo. La guida chiede di tenere
  l'app aperta; da valutare un tracciamento persistente anche per il collaudo.
- Test modalità aereo della scheda Test: termina sempre con aereo ON (è il modo di riposo del fallback).

## Prossimi passi (in ordine)
1. Ricevere dall'utente i report del collaudo (`Diagnostica → Collaudo automatico → Condividi report`),
   analizzarli e correggere: metodo che funziona su S24+ per SIM fisica ed eSIM, tempi di registrazione.
2. Fase 7: coda offline persistente cifrata (Room + SQLCipher o Keystore), WorkManager per l'invio.
3. Inoltro Telegram (token in Keystore, filtro OTP/codici, messaggio di prova), poi destinazioni modulari.
4. Scheduling definitivo (orari locali, ora legale, intervalli), procedura guidata, UI completa IT/EN, backup.

## Rilasci
- APK di collaudo: GitHub Release `v0.2.0-poc` → `simrelay-poc.apk`, creata dal workflow
  `.github/workflows/release.yml` al push di un tag `v*`. Le sessioni cloud di Claude **non** possono creare release né fare push di tag
  (HTTP 403): il tag lo crea il titolare (GitHub → Releases → Draft a new release → tag `v0.2.0-poc`,
  oppure `git push origin v0.2.0-poc` da un PC). In alternativa l'APK è l'artifact `poc-apk` di ogni run CI.
  Ultimo APK consegnato all'utente: inviato direttamente in chat (build debug del commit corrente).

## Note di ambiente (sessioni cloud)
- `local.properties`: `sdk.dir=/opt/android-sdk` (non versionato). Maven Central può dare 429:
  esiste un mirror configurato in `settings.gradle.kts`.
- Emulatori locali senza KVM sono troppo lenti: usare la CI GitHub (`.github/workflows/ci.yml`).
