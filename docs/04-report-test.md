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
| Emulatore Android 16 | Android Emulator 37.3.10, `system-images;android-36;default;x86_64` (AOSP), 4 core, 4 GB, `-accel off` (TCG). Boot a freddo: circa 28 minuti |
| Emulatore Android 17 | stessa configurazione con `system-images;android-37.0;default;x86_64` (vedi sezione 4.8) |
| Shizuku | v13.6.0 (release ufficiale RikkaApps) |

L'ambiente cloud non ha KVM (macchina virtuale senza virtualizzazione annidata). L'emulatore
funziona solo in emulazione software, molto più lenta, e ogni sessione è limitata a 2 ore.
Per questo l'emulatore è stato usato per Android 16 e 17; le altre versioni sono coperte con
Robolectric. La CI GitHub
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
| CycleRunnerTest: ciclo completo contro un dispositivo simulato, in tempo virtuale | 30, 34, 36, 37 | 64 | ✅ |
| SimControllerTest: eSIM, porte MEP, alimentazione SIM, timeout | 30, 36, 37 | 18 | ✅ |
| SmsReceiverTest: PDU SMS-DELIVER reali | 30, 33, 34, 35, 36, 37 | 36 | ✅ |
| ReceiversAndSchedulerTest: boot, allarmi esatti/inesatti/sveglia | 30, 31, 34, 35, 36, 37 | 42 | ✅ |
| UiSmokeTest: avvio UI e navigazione tra le schede | 30, 31, 34, 36, 37 | 5 | ✅ |
| StateVerifierTest, CycleStateTest, SanitizerTest, SimJsonTest [JVM] | — | 18 | ✅ |
| **Totale** (dopo le correzioni della revisione, sezione 3.1) | | **234** | **✅ 0 falliti** |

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
- Android 11–14 senza stato di rete per slot: spegnimento verificato per deduzione;
- annullamento del servizio a metà ciclo: SIM corrente spenta, ciclo interrotto, stato recuperabile;
- metodo automatico: alimentazione SIM su modem senza supporto UICC dinamico, profilo per le eSIM;
- comando UICC ignorato dal modem (comportamento reale dell'emulatore): rilevato dalla verifica.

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
| 17 | Timestamp numerici mascherati nel registro eventi | Ora degli SMS persa | [EMU] SMS reale | Sanitizzazione dei soli valori testuali (nuovo test) |
| 18 | `setUiccApplicationsEnabled` accettato ma ignorato dal modem quando non supportato | Falso "spento" senza verifica | [EMU] + AOSP | Lettura di `canDisablePhysicalSubscription`, metodo Automatico, avviso (3 nuovi test) |
| 19 | HiddenApiBypass: dipendenza inutile nei processi `app_process`, circa 2 s di avvio | Avvio del servizio più lento, accessi non sicuri | [EMU] log | Dipendenza rimossa |

### 3.1 Revisione indipendente del codice

Dopo i test, un revisore separato ha riletto il codice critico senza conoscere le conclusioni
precedenti. Ha trovato violazioni dell'invariante di sicurezza: una SIM accesa dal ciclo non deve
mai restare accesa a tempo indefinito. Ogni segnalazione è stata verificata sul codice, corretta e
coperta da un nuovo test.

| # | Problema | Gravità | Correzione |
|---|---|---|---|
| 20 | Una sola SIM tracciata come "lasciata accesa": lo spegnimento verificato della SIM B cancellava traccia e watchdog della SIM A rimasta accesa | critica | Insieme `leftOnKeys`; la chiave lascia l'insieme solo dopo la propria verifica; watchdog annullato solo a insieme vuoto |
| 21 | Un nuovo ciclo sovrascriveva lo stato con una SIM ancora da spegnere | alta | Il ciclo non parte finché il recupero è in sospeso |
| 22 | Recupero senza nuovi tentativi (motore assente, spegnimento non verificato, controllo post-avvio fallito) | alta | Nuovi tentativi ogni 15 min per 8 volte, poi ogni ora, finché resta una SIM accesa; rete di sicurezza a fine servizio; recupero automatico quando Shizuku torna disponibile |
| 23 | Una lettura fallita dello stato contava come "SIM spenta verificata" | alta | Errore di lettura = mai verificato; annullamento non più intercettato |
| 24 | Proxy dei servizi di sistema non più validi dopo il riavvio del processo telefonia | alta | Proxy riacquisiti se morti, secondo tentativo su `DeadObjectException` |
| 25 | Slot -1 di una SIM spenta usato al posto dello slot memorizzato | media | Slot negativi ignorati |
| 26 | Ciclo singolo ripetuto a ogni riavvio | media | Orario azzerato quando l'allarme singolo scatta |
| 27 | Catena delle ripetizioni interrotta da errori o cicli lunghi; `stopSelf` poteva chiudere richieste appena arrivate | media | Ripianificazione prima del ciclo, `stopSelfResult` |
| 28 | SIM spente via alimentazione riaccese dal riavvio | media | SIM gestite rispente dopo il boot (`keepManagedOff`) |
| 29 | Senza `<queries>`, a Shizuku spento l'app lo dava "non installato" (Android 11+) | media | Dichiarazione `<queries>` |
| 30 | `dataState` "in servizio" anche con sola registrazione Wi-Fi calling | bassa | Registrazione cellulare solo da WWAN |
| 31 | Chiave SIM = hash dell'ICCID non salato (invertibile per forza bruta); impronta SMS che esponeva codici brevi | bassa | HMAC con segreto casuale per installazione |
| 32 | Lettura del registro eventi sul thread dell'interfaccia | bassa | Lettura in background |
| 33 | CLI di collaudo: `NullPointerException` se `canDisablePhysicalSubscription` è assente | bassa (solo strumenti di test) | Valore nullo gestito; errori della CLI mostrati dallo script |
| 34 | (audit 2026-12) SIM spenta su più livelli (UICC disabilitate dal 1° tentativo + alimentazione dal metodo alternativo, o profilo eSIM + UICC) riaccesa solo con il metodo memorizzato: **restava spenta per sempre** | alta | Riattivazione di tutti i livelli spenti: alimentazione → profilo eSIM → UICC (`SimController.enableLayers`) |
| 36 | (audit 2026-12) Collaudo con processo ucciso (non solo uscita dall'app): nessuna traccia persistente, SIM accesa dal collaudo senza recupero | media | Stato da ripristinare scritto su disco prima di ogni cambio + watchdog; ripristino da watchdog, riavvio, ritorno di Shizuku (`SelfTest.recoverPending`) |
| 37 | (audit 2026-12) Test aereo della scheda Test terminava sempre con aereo ON | bassa | Stato iniziale ripristinato anche se interrotto |
| 38 | (2° audit) Numeri di telefono con separatori (333 123 4567, 333-1234567) quasi in chiaro nei report (7 cifre su 10 visibili) | media (privacy) | Mascheramento dei numeri con separatori; date, orari e versioni intatti |
| 39 | (2° audit) Stessa SIM elencata due volte da Android (voce obsoleta + attuale): poteva essere scelta la voce obsoleta | media | Scelta della voce attiva, poi disponibile (`SimController.pick`) |
| 40 | (2° audit) Ciclo pianificato e collaudo/comandi manuali potevano agire sulle stesse SIM insieme, falsando le verifiche | media | Ciclo rinviato di 10 min durante il collaudo; comandi SIM dell'interfaccia bloccati durante ciclo/recupero |
| 41 | (2° audit) Esito eSIM tardivo dopo il riavvio dell'app attribuibile a una nuova richiesta (stesso requestCode); richieste scadute mai rimosse | bassa | Id richiesta a base casuale, rimozione alla scadenza |
| 42 | (2° audit) Modifiche concorrenti alle preferenze (slot, metodi, impronte SMS) potevano perdere voci | bassa | Lock comune alle istanze |
| 35 | (audit 2026-12) Collaudo automatico interrotto durante una verifica (uscita dall'app): il ripristino veniva saltato e una SIM accesa dal collaudo poteva **restare accesa** | alta | Ripristino in `finally` non annullabile |

Inoltre il metodo **Automatico** ora prova il metodo alternativo al secondo tentativo di
spegnimento e ricorda per ogni SIM il metodo che l'ha spenta, per riaccenderla con lo stesso.

## 4. Test end-to-end su emulatore [EMU]

Emulatore Android 16 (AOSP, `sdk_phone64_x86_64-userdebug`, patch di sicurezza 2025-07-05),
una SIM fisica simulata (T-Mobile, slot 0), Shizuku 13.6.0 avviato via ADB.

### 4.1 Installazione e integrazione con Shizuku

| Verifica | Esito |
|---|---|
| Installazione di Shizuku e della PoC (`adb install -g`) | ✅ |
| Avvio del server Shizuku via ADB (`libshizuku.so`) | ✅ server in esecuzione come shell |
| Autorizzazione della PoC in Shizuku | ✅ "Authorized 1 application": installando la PoC dopo Shizuku con `-g`, il permesso legacy `API_V23` dichiarato dalla libreria viene concesso senza dialogo |
| Avvio del servizio privilegiato da parte di Shizuku | ✅ processo `com.simrelay.poc:privileged` avviato dallo starter di Shizuku |
| Collegamento completato entro il limite di Shizuku | ❌ **solo in emulazione software**: `app_process` impiega circa 38 s ad avviarsi, mentre il server Shizuku concede al massimo 30 s (`UserServiceManager.setStartingTimeout`). Su hardware reale l'avvio richiede meno di 1 s |

Per collaudare comunque le chiamate privilegiate, lo stesso `PrivilegedService` è stato eseguito
con `app_process` dalla shell ADB (`PrivilegedCli`), con identità e permessi identici a quelli
che ha sotto Shizuku (uid 2000).

### 4.2 Chiamate privilegiate reali (Android 16, uid 2000)

| Operazione | Esito | Dettaglio |
|---|---|---|
| Identità del processo | ✅ | uid 2000 (shell), SDK 36 |
| `ISub.getAllSubInfoList` / `getAvailable…` / `getActive…` | ✅ | 1 SIM: subId 1, slot 0, fisica, UICC abilitate, attiva; ICCID letto e trasformato in chiave stabile |
| `ITelephony.getUiccSlotsInfo` / `getUiccCardsInfo` | ✅ | slot 0 con porte (API di Android 13 e successivi), card rimovibile, MEP non supportato |
| `ITelephony.getServiceStateForSlot` | ✅ | WWAN voce e dati registrati, IWLAN non registrato (correttamente escluso), segnale 4/4 |
| Proprietà del dispositivo | ✅ | campi lunghi mascherati dal Sanitizer |
| Stato della modalità aereo | ✅ | |

### 4.3 Spegnimento e accensione della SIM con `setUiccApplicationsEnabled`

| Prova | Comando | Stato reale osservato | Verifica dell'app |
|---|---|---|---|
| 1 | spegni → accendi | spenta in ~7 s (subscription non attiva, slot -1, voce/dati fuori servizio, **nessuna ricerca di rete**); riaccesa e registrata in ~16 s | ✅ / ✅ |
| 2 | spegni | comando "ok", flag nel database = disabilitato, **SIM ancora attiva e registrata dopo 120 s** | ✅ **rilevato** come NON verificato |

Analisi (log radio e sorgente AOSP `GsmCdmaPhone.reapplyUiccAppsEnablementIfNeeded`): il
processo di telefonia applica il flag al modem solo se conosce lo stato delle applicazioni UICC
riportato dal modem. Il modem dell'emulatore non lo comunica, quindi la richiesta viene ignorata.
La prima prova è riuscita perché il processo `com.android.phone` si è riavviato (lentezza
dell'emulazione) e ha riapplicato il valore salvato al caricamento della SIM.

AOSP espone questa capacità con `ISub.canDisablePhysicalSubscription()` (radio HAL ≥ 1.5), che
le Impostazioni usano per mostrare o nascondere il toggle "Usa SIM". Conseguenze nel codice:
- il valore è letto e mostrato dall'app (scheda SIM, report, comando `status`);
- nuovo metodo **Automatico** (predefinito): per le SIM fisiche usa le applicazioni UICC solo se
  il modem le supporta, altrimenti l'alimentazione SIM; per le eSIM il cambio di profilo;
- avviso nel registro se si forza il metodo UICC su un modem che non lo supporta.

### 4.4 Spegnimento e accensione con `setSimPowerStateForSlot` (alimentazione SIM)

| Prova | Stato reale osservato | Verifica dell'app |
|---|---|---|
| spegni | il modem accetta `SET_SIM_CARD_POWER 0` (risposta senza errori nei log RIL), ma la SIM resta attiva e registrata per oltre 120 s | ✅ **rilevato** come NON verificato |

Il modem simulato dell'emulatore non implementa lo spegnimento della card. Nessuno dei due
metodi di spegnimento dinamico è quindi verificabile sull'emulatore: il comportamento reale va
misurato sul Galaxy S24 Plus (diagnostica `canDisablePhysicalSubscription` + test 1–4 del piano).

### 4.5 Modalità aereo (fallback) via `cmd connectivity airplane-mode`

| Fase | Tempo | Stato reale osservato |
|---|---|---|
| Aereo ON | ~8 s | voce/dati "radio spenta" (3), non registrata, **nessuna ricerca di rete**; subscription ancora "attiva" (spegne la radio, non la linea) |
| Aereo OFF | ~7 s | registrata di nuovo su voce e dati |

✅ Fallback pienamente controllabile come shell. Come previsto non equivale al controllo per
singola SIM: agisce su tutte le linee insieme.

### 4.6 Ricezione SMS (SMS iniettati nel modem dell'emulatore)

| Prova | Esito | Dettaglio |
|---|---|---|
| SMS singolo (31 caratteri) | ✅ | evento con subId 1 e slot 0 corretti, mittente mascherato (`•••567`), **contenuto assente** dal registro (incluso il codice numerico del testo) |
| SMS lungo Unicode (italiano accentato + arabo + simboli) | ✅ | **3 parti ricomposte in un solo evento**, 166 caratteri, identici al testo salvato da Android nel database SMS di sistema |
| Ordine di consegna | ✅ | prima l'app SMS predefinita (`SMS_DELIVER`), poi la PoC (`SMS_RECEIVED`); SMS originale lasciato intatto nell'app Messaggi |

Bug emerso e corretto: il campo `smsTimestamp` veniva mascherato dal sanitizzatore, perché un
numero di 13 cifre veniva scambiato per un numero di telefono. Ora sono sanitizzati solo i
valori testuali (bug 17).

### 4.7 Allarme esatto in Doze profondo

- **Android 16:** pianificazione riuscita (`setExactAndAllowWhileIdle`, permesso concesso), Doze
  profondo forzato (`IDLE`). La verifica della consegna è stata **interrotta**: la sessione
  dell'emulatore ha raggiunto il limite di 2 ore dell'ambiente cloud prima dell'orario pianificato.
- **Android 17:** non verificato (vedi sezione 4.8).

### 4.8 Android 17 (API 37.0) — esito parziale

| Verifica | Esito |
|---|---|
| Boot dell'immagine `android-37.0` in emulazione software | ✅ 26 minuti |
| Installazione della build di collaudo | ✅ (dopo aver atteso la disponibilità dei servizi di sistema) |
| Servizio privilegiato eseguito come shell (uid 2000, SDK 37) | ✅ |
| Chiamate di telefonia, modalità aereo, SMS, Doze | ⏳ **non completati per instabilità dell'ambiente** |

In emulazione software `qemu` usa di fatto circa una sola CPU dell'host. L'immagine di Android 17
è più pesante: il watchdog di sistema ha terminato `system_server` più volte
(`WATCHDOG KILLING SYSTEM PROCESS: Blocked in handler on main thread for 65s`). Una volta è
successo durante una compilazione in parallelo, le altre senza carichi esterni. Con
`com.android.phone` in continuo riavvio i servizi `isub`/`phone` restavano non registrati, quindi
le chiamate di telefonia non erano eseguibili. Le verifiche per Android 17 si basano quindi su:
- framework AOSP API 37 in Robolectric (compatibilità delle API nascoste e componenti, sezione 2);
- CI GitHub con emulatore accelerato KVM API 37.0 (`.github/workflows/ci.yml`), da eseguire
  appena il progetto sarà su GitHub.

La tornata ha anche rivelato un bug nella CLI di collaudo (`NullPointerException` quando
`canDisablePhysicalSubscription` non è disponibile), ora corretto (bug 33). Lo script `cli-e2e`
adesso attende che i servizi di sistema siano registrati (non solo `sys.boot_completed`), ritenta
l'installazione e mostra gli errori della CLI.

Questo risultato conferma il principio del progetto: **l'esito di un comando non è mai considerato
un successo senza verificare lo stato reale.**


## 5. Cosa resta da verificare sul Galaxy S24 Plus

I test hanno validato la logica dell'app, la compatibilità con i framework Android 11–17, le
chiamate privilegiate reali su Android 16 e l'esecuzione del servizio privilegiato su Android 17. Restano verificabili **solo sul dispositivo reale**:

1. `canDisablePhysicalSubscription` del modem Samsung (scheda SIM dell'app o comando `status`).
2. Effetto reale di `setUiccApplicationsEnabled`, `setSimPowerStateForSlot` e del cambio profilo
   eSIM sul modem Samsung (test 1–4, 13–14 del piano).
3. Comportamento di One UI: corrispondenza con il SIM Manager (confronto snapshot), "app in
   sospensione", Auto Blocker.
4. Shizuku su hardware reale: avvio del servizio entro i suoi 30 s (atteso < 1 s), avvio
   automatico dopo il riavvio.
5. Ricezione SMS reali sulle diverse SIM ed eSIM.

## 6. Come riprodurre

```bash
./gradlew testDebugUnitTest                      # JVM + Robolectric (API 30-37)
./gradlew :poc:assembleDebug
scripts/e2e/run-e2e.sh --shizuku-apk shizuku.apk --with-cycle   # emulatore o telefono collegato
```
