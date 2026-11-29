# 04 — Report dei test

> Data: 29/11/2026 · Versione: 0.2.0-poc
>
> **Distinzione obbligatoria:** nessun test è stato eseguito sul Galaxy S24 Plus né su altri
> telefoni reali. I risultati qui sotto provengono da:
> - **[JVM]** test unitari puri;
> - **[ROBO]** Robolectric, cioè il codice reale del framework AOSP eseguito sulla JVM, per
>   ogni livello API indicato, contro un dispositivo simulato;
> - **[EMU]** emulatore Android ufficiale (immagine AOSP x86_64) in emulazione software (TCG,
>   senza KVM), con modem e SIM simulati dall'emulatore.
>
> Nessuno di questi ambienti riproduce One UI, un modem Samsung, SIM fisiche o eSIM reali.

## 1. Ambienti

| Ambiente | Dettagli |
|---|---|
| JVM | OpenJDK 21, JUnit 4 |
| Robolectric | 4.18.1, framework AOSP per API **30, 31, 32, 33, 34, 35, 36, 37** (Android 11 → 17) |
| Emulatore | Android Emulator 37.3.10, immagine `system-images;android-36;default;x86_64` (Android 16, AOSP), 4 core, 4 GB, `-accel off` (TCG). Boot a freddo: circa 28 minuti |
| Shizuku | v13.6.0 (release ufficiale RikkaApps) |

L'ambiente cloud non ha KVM (macchina virtuale senza virtualizzazione annidata). L'emulatore
funziona solo in emulazione software, molto più lenta. Per questo l'emulatore è stato usato
per Android 16 e le altre versioni sono coperte con Robolectric. La CI GitHub
(`.github/workflows/ci.yml`) esegue gli stessi test E2E su emulatori accelerati API 34, 35,
36 e 37.0.

## 2. Risultati automatici

### 2.1 Compatibilità API nascoste [ROBO] — 32/32 superati

Per ogni livello API 30–37 si verifica, sulle classi reali del framework, che ogni chiamata
binder del servizio privilegiato trovi un overload compatibile e che i getter necessari esistano.

| Verifica | API 30 | 31 | 32 | 33 | 34 | 35 | 36 | 37 |
|---|---|---|---|---|---|---|---|---|
| Tutte le chiamate binder risolte | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Getter obbligatori presenti | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Stato di rete leggibile | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Stato SIM per slot leggibile | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |

### 2.2 Componenti dell'app [ROBO]

| Suite | Livelli API | Test | Esito |
|---|---|---|---|
| CycleRunnerTest: ciclo completo contro un dispositivo simulato, in tempo virtuale | 30, 34, 36, 37 | 48 | ✅ |
| SimControllerTest: eSIM, porte MEP, alimentazione SIM, timeout | 30, 36, 37 | 18 | ✅ |
| SmsReceiverTest: PDU SMS-DELIVER reali | 30, 33, 34, 35, 36, 37 | 36 | ✅ |
| ReceiversAndSchedulerTest: boot, allarmi esatti/inesatti/sveglia | 30, 31, 34, 35, 36, 37 | 42 | ✅ |
| UiSmokeTest: avvio UI e navigazione tra le schede | 30, 31, 34, 36, 37 | 5 | ✅ |
| StateVerifierTest, CycleStateTest, SanitizerTest, SimJsonTest [JVM] | — | 18 | ✅ |

Scenari coperti dal ciclo simulato:
- attivazione sequenziale con verifica della registrazione e della disattivazione, mai due SIM accese insieme;
- SIM che non si registra mai: tentativi aggiuntivi, poi passaggio alla successiva;
- comando che risponde "ok" senza cambiare lo stato: anomalia segnalata, watchdog ripianificato,
  nuovo tentativo riuscito; resa dopo 8 tentativi;
- motore non disponibile: nessuna SIM toccata;
- eccezione durante l'attivazione: spegnimento tentato comunque, ciclo proseguito;
- SIM rimossa dalla configurazione: segnalata, nessuna falsa anomalia;
- recupero dopo un crash o un riavvio con SIM accesa; recupero rimandato se Shizuku manca;
- conteggio SMS nella finestra di attività, duplicati esclusi;
- eSIM tramite cambio profilo, senza cancellazioni;
- Android 11–14 senza stato di rete per slot: spegnimento verificato per deduzione.

Scenari SMS con PDU reali:
- GSM 7-bit da numero internazionale (numero mascherato nel log);
- mittente alfanumerico con testo Unicode (arabo, accenti, simboli);
- messaggio concatenato in 2 parti ricomposto in un solo evento;
- duplicato segnalato;
- due mittenti nello stesso broadcast tenuti separati;
- azioni estranee ignorate.

Per tutti: contenuto e numero completo **mai** presenti nel registro.

### 2.3 Android Lint

Nessun errore `NewApi` dopo le correzioni. Avvisi residui intenzionali e documentati:
`commit()` sincrono per lo stato del ciclo, esclusione dall'ottimizzazione batteria.

## 3. Bug trovati e corretti grazie ai test

| # | Bug | Impatto | Trovato da | Correzione |
|---|---|---|---|---|
| 1 | `ITelephony.getSimStateForSlotIndex` non esiste su API 30–33 (era in `ISub`) | Stato SIM non leggibile su Android 11–13 | [ROBO] compatibilità | Scelta per capacità: `ITelephony` se presente, altrimenti `ISub` |
| 2 | `getServiceStateForSlot` esiste solo da API 35 (stimato 34) | Stato di rete non leggibile su Android 14 | [ROBO] compatibilità | Fallback a `getServiceStateForSubscriber` |
| 3 | Su Android 11–14 lo stato di rete è leggibile solo con una subscription attiva | Spegnimento mai "verificato" su queste versioni | Analisi del punto 2 | Deduzione esplicita: senza subscription attiva la SIM non può essere registrata |
| 4 | `UiccCardInfo.getPhysicalSlotIndex` solo da API 33 | Slot fisico mancante su Android 11–12 | [ROBO] compatibilità | Fallback a `getSlotIndex` |
| 5 | `AlarmManager.canScheduleExactAlarms()` solo da API 31 | **Crash all'avvio** su Android 11 | Revisione per i test API 30 + Lint | Controllo di versione |
| 6 | Impostazione "allarmi esatti" inesistente su Android 11 | Crash al tocco del pulsante | Revisione | Pulsante attivo solo da API 31 |
| 7 | Watchdog inefficace se il ciclo terminava con una SIM non spenta | **SIM accesa indefinitamente** | [ROBO] scenario "comando ok ma SIM accesa" | Recupero anche dei cicli terminati, watchdog ripianificato ogni 15 min (max 8) |
| 8 | Verifica finale segnalava come anomalia una SIM non più presente | Falso allarme nel report | Progettazione test | Verifica solo delle SIM presenti |
| 9 | Conteggio SMS dalla sola registrazione | SMS persi nel report | Progettazione test | Finestra dall'attivazione allo spegnimento, duplicati esclusi |
| 10 | Tipi di foreground service API 34 usati su API 30–33 | Avvio del servizio a rischio su Android 11–13 | Lint | Avvio senza tipo prima di Android 14 |
| 11 | **Crash all'avvio dell'app**: race tra l'arrivo del binder Shizuku (thread binder) e `checkSelfPermission()` nell'`Application.onCreate` (`IllegalStateException: binder haven't been received`) | Crash a ripetizione, tipicamente al boot quando Shizuku invia il binder | [EMU] logcat `FATAL EXCEPTION` | Stato del motore tollerante: errore transitorio = "non pronto", ricalcolato all'arrivo del binder |
| 12 | Timeout di 15 s per il collegamento al servizio privilegiato | Primo avvio dopo il boot o sotto carico: operazioni fallite | [EMU] `TimeoutCancellationException` | Timeout 90 s e nuovo tentativo al successivo utilizzo |
| 13 | Due richieste contemporanee avviavano due collegamenti: la prima restava in attesa per sempre | Blocchi del ciclo o della UI | Analisi del punto 12 | Collegamento in corso condiviso tra le richieste |
| 14 | `runCatching` intercettava l'annullamento della coroutine | Servizio fermato a metà: il ciclo proseguiva sulla SIM successiva | Revisione durante l'E2E | Annullamento propagato, SIM corrente spenta in modo non annullabile (nuovo test) |
| 15 | Controllo post-riavvio: "0 SIM disponibili" quando in realtà la lettura era fallita | Report non veritiero | [EMU] registro eventi | Errore di lettura riportato esplicitamente |
| 16 | Versione del servizio privilegiato fissa (1) | Dopo un aggiornamento dell'app Shizuku poteva riusare il servizio della versione precedente | [EMU] + sorgente Shizuku | Versione derivata dalla data di installazione dell'APK (raccomandazione Shizuku) |

## 4. Test end-to-end su emulatore [EMU]

(in compilazione — vedi sezione aggiornata sotto)

## 5. Come riprodurre

```bash
./gradlew testDebugUnitTest                      # JVM + Robolectric (API 30-37)
./gradlew :poc:assembleDebug
scripts/e2e/run-e2e.sh --shizuku-apk shizuku.apk --with-cycle   # emulatore o telefono collegato
```
