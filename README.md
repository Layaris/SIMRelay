# SIM Relay Android

Trasforma uno smartphone secondario (target iniziale: **Samsung Galaxy S24 Plus**) in un gateway
SMS a basso consumo:

- tiene le SIM fisiche ed eSIM **spente**;
- le accende a turno a orari pianificati;
- riceve gli SMS in attesa;
- li inoltra al telefono principale;
- le rispegne.

## Per iniziare

- **Provare l'app sul telefono (senza computer):** scarica `simrelay-poc.apk` da
  [Releases](https://github.com/Layaris/SIMRelay/releases/latest) e segui `docs/05-collaudo-telefono.md`.
- **Sviluppatori / agenti IA:** leggi `AGENTS.md` e `docs/STATO-SVILUPPO.md`.

## Stato attuale: fase 1–3 (ricerca + proof of concept, testata in simulazione)

| Fase | Stato |
|---|---|
| 1. Ricerca tecnica | ✅ [docs/01-ricerca-tecnica.md](docs/01-ricerca-tecnica.md) |
| 2. Analisi S24 Plus via ADB | ⏳ script pronto (`scripts/adb/diagnose.sh`), dispositivo non ancora collegato |
| 3. Proof of concept | ✅ compilata · ✅ 234 test automatici (API 30–37) · ✅ E2E su emulatore Android 16 (Android 17 parziale) · ⏳ test sul dispositivo reale: [docs/03-poc-piano-test.md](docs/03-poc-piano-test.md) · report: [docs/04-report-test.md](docs/04-report-test.md) |
| 4–6. Verifica controllo SIM, confronto motori, scelta architettura | 📝 preliminare: [docs/02-architettura.md](docs/02-architettura.md) |
| 7+. Inoltro, coda offline, interfaccia completa… | da iniziare dopo i test PoC |

**Nessuna funzionalità è stata ancora verificata su un dispositivo reale.** I test eseguiti
(JVM, Robolectric sui framework AOSP 30–37, emulatore Android 16) usano modem e SIM simulati e
non riproducono One UI né SIM/eSIM reali.

## Come funziona il controllo SIM (in sintesi)

Le API che spengono una singola linea, come il toggle del SIM Manager, sono riservate al sistema.
L'app le raggiunge tramite **[Shizuku](https://shizuku.rikka.app/)**, senza root:

1. Shizuku esegue un piccolo componente della nostra APK con l'identità dell'utente shell (ADB).
2. Quell'identità possiede `MODIFY_PHONE_STATE` e `WRITE_EMBEDDED_SUBSCRIPTIONS`.
3. Il componente chiama:
   - `ISub.setUiccApplicationsEnabled` (SIM fisiche ed eSIM);
   - `IEuiccController.switchToSubscription` (eSIM, senza mai cancellare il profilo);
   - `ITelephony.setSimPowerStateForSlot`.

Ogni operazione è seguita dalla **verifica dello stato reale**: subscription attiva, applicazioni
UICC, registrazione su rete cellulare. L'esito "ok" di un comando non basta.

## Struttura

```
privileged/   componente Shizuku (AIDL + UserService), modelli, sanitizzazione — riusabile dall'app finale
poc/          app proof of concept (Compose): dispositivo, SIM, test ciclo, diagnostica
scripts/adb/  diagnose / setup / doze-test / logcat (bash + PowerShell)
scripts/e2e/  test end-to-end: run-e2e (via Shizuku) e cli-e2e (servizio privilegiato via ADB, senza Shizuku)
.github/      CI: test JVM/Robolectric + E2E su emulatori API 34/35/36/37
docs/         ricerca, architettura, piano di test
```

## Compilare

Requisiti: JDK 17+ (testato con JDK 21) e Android SDK con platform 36.

```bash
./gradlew :poc:assembleDebug        # APK: poc/build/outputs/apk/debug/poc-debug.apk
./gradlew testDebugUnitTest          # 234 test: JVM + Robolectric su API 30-37
./gradlew :poc:assembleE2e           # build di collaudo minificata (comandi di test inclusi)
./gradlew :poc:assembleRelease       # build release minificata (firma di debug, solo per test)
scripts/e2e/run-e2e.sh --shizuku-apk shizuku.apk --with-cycle   # E2E su emulatore/telefono
```

## Regole di sicurezza del progetto

- Mai cancellare profili eSIM: il componente privilegiato **non espone** delete/erase.
- Nessun comando shell arbitrario: solo operazioni e diagnostiche in whitelist.
- Niente root, niente sblocco del bootloader, nessuna compromissione di Knox.
- Niente contenuti SMS, token, ICCID/IMSI/IMEI o numeri completi nei log e nei report.
- Da usare solo con SIM, dispositivi e messaggi propri o per cui si ha autorizzazione.
