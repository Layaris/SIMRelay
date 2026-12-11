# Istruzioni per agenti IA (Claude, Codex, Gemini, …)

Leggi questo file per primo, poi `docs/STATO-SVILUPPO.md`. Contiene tutto il necessario per
riprendere il lavoro da una nuova sessione senza contesto precedente.

## Progetto
SIM Relay: app Android che tiene spente le SIM (fisiche ed eSIM), le accende a turno, riceve gli
SMS, li inoltra al telefono principale e le rispegne. Telefono di riferimento: Samsung Galaxy S24+,
ma il codice deve restare **generico** (qualsiasi produttore, numero e tipo di SIM).
Specifica completa del cliente: `docs/00-specifica.md`. Lingua di lavoro e documentazione: **italiano**.

## Regole di lavoro (obbligatorie)
1. **Qualità del codice prima della velocità.** Meglio impiegare più tempo che consegnare codice fragile.
2. **Risparmiare il piano (token/costo).** Usa **un solo subagente alla volta**. Più subagenti in
   parallelo solo quando è dimostrabile che si risparmia (es. ricerche indipendenti che altrimenti
   riempirebbero il contesto). Non usare 10 subagenti per dimezzare il tempo.
3. **Mai dichiarare funzionante ciò che non è verificato.** Distinguere sempre: test JVM, Robolectric,
   emulatore, dispositivo reale. L'esito "ok" di un comando non è mai prova: si verifica lo stato reale.
4. **Sicurezza SIM:** mai cancellare profili eSIM, mai shell arbitraria nel servizio privilegiato
   (solo operazioni in whitelist), mai root/bootloader/Knox. Invariante: una SIM accesa da un ciclo
   non deve restare accesa a tempo indefinito (vedi `leftOnKeys`, watchdog, recupero).
5. **Privacy:** niente contenuti SMS, token, ICCID/IMSI/IMEI o numeri completi in log e report
   (`Sanitizer`, HMAC con segreto per installazione).
6. **Ogni modifica:** test aggiornati (`./gradlew testDebugUnitTest` deve restare verde), commit
   piccoli con messaggio in italiano, push su `main` (CI GitHub esegue anche gli E2E su emulatori
   API 34–37). Aggiorna `docs/STATO-SVILUPPO.md` a fine sessione.
7. Non inventare API: le chiamate di sistema sono catalogate in `privileged/.../internal/SystemCalls.kt`
   e verificate per API 30–37 da `HiddenApiCompatTest`.

## Comandi
```bash
./gradlew testDebugUnitTest        # 247 test JVM + Robolectric (API 30-37)
./gradlew :poc:assembleDebug       # APK per il collaudo sul telefono
./gradlew :poc:assembleE2e         # build di collaudo per gli script E2E
scripts/e2e/run-e2e.sh --apk poc/build/outputs/apk/e2e/poc-e2e.apk --shizuku-apk shizuku.apk --with-cycle --with-doze
```
Requisiti: JDK 17+ (testato 21), Android SDK platform 36.

## Mappa del codice
- `privileged/` — servizio eseguito da Shizuku come shell (AIDL `IPrivilegedService`, `PrivilegedService`,
  `PrivilegedClient`, catalogo `SystemCalls`, `Sanitizer`, `InstallSecret`).
- `poc/` — app proof of concept: `sim/` (controllo + verifica stato reale), `cycle/` (ciclo, watchdog,
  allarmi, servizio), `sms/`, `boot/`, `diag/` (report, **collaudo automatico** `SelfTest`), `ui/`.
- `poc/src/debug/` — comandi di test via ADB (`DebugCommandReceiver`) e `PrivilegedCli`.
- `scripts/` — ADB (diagnosi, setup, Doze) ed E2E. `docs/` — ricerca, architettura, piani e report.
