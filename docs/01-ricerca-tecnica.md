# 01 — Ricerca tecnica preliminare

> Stato: **completata lato documentale**, in attesa di verifica sul dispositivo reale.
> Data: 29/11/2026. Il Samsung Galaxy S24 Plus **non era collegato** durante questa fase:
> versione Android e One UI non sono state lette via ADB. Lo script `scripts/adb/diagnose.sh` e
> la scheda *Dispositivo* della PoC le rilevano al primo collegamento.

Legenda affidabilità: **[V]** verificato direttamente sul codice sorgente AOSP (branch `main`),
**[E]** evidenza esterna documentata (issue, changelog, documentazione), **[I]** inferenza da
confermare sul dispositivo.

---

## 1. Sintesi

1. Il toggle per singola SIM (non la sola connessione dati) è esposto in AOSP da
   `ISub.setUiccApplicationsEnabled(enabled, subId)`. È ciò che usa il toggle "Usa SIM" delle
   Impostazioni AOSP. Richiede **solo** `MODIFY_PHONE_STATE` **[V]**.
2. L'utente shell (`com.android.shell`, uid 2000) possiede `MODIFY_PHONE_STATE`,
   `READ_PRIVILEGED_PHONE_STATE` e `WRITE_EMBEDDED_SUBSCRIPTIONS` **[V]**. Un componente eseguito
   come shell tramite **Shizuku** può quindi chiamare le API di telefonia di sistema senza root.
3. Esiste una segnalazione reale su Samsung (Galaxy S25 Ultra, One UI 8.5, Android 16): la
   chiamata via Shizuku spegne e riaccende la linea. La SIM passa a "nessun servizio" e lo stato
   disabilitato **persiste ai riavvii** **[E]**. Non esiste ancora una verifica sull'S24 Plus.
4. Per le eSIM esistono due strade: lo stesso `setUiccApplicationsEnabled` oppure
   `IEuiccController.switchToSubscription[WithPort]`, che disattiva il profilo senza cancellarlo
   **[V]**. Il secondo metodo non risulta testato su Samsung da nessun progetto pubblico **[E]**.
5. Nessun motore di automazione (Tasker, MacroDroid, Automate) offre un'azione nativa per
   accendere o spegnere una singola SIM **[E]**. Userebbero comunque gli stessi comandi
   privilegiati via Shizuku/ADB. Sarebbero quindi una dipendenza in più senza capacità aggiuntive.
6. Il rischio principale è **Shizuku senza root**:
   - deve essere riavviato dopo ogni riavvio del telefono;
   - l'avvio automatico è possibile solo su Android 13+, con Wi-Fi attendibile e
     `WRITE_SECURE_SETTINGS`;
   - il server si arresta se il debug wireless si spegne, ad esempio al cambio di rete Wi-Fi **[E]**.

**Raccomandazione preliminare:** app nativa con componente privilegiato via Shizuku (architettura
D, vedi `02-architettura.md`). Il metodo principale è `setUiccApplicationsEnabled`;
`switchToSubscription` e `setSimPowerState` restano alternative da validare. La modalità aereo è
un fallback dichiarato. La scelta definitiva dipende dai test reali della PoC.

---

## 2. Meccanismi di controllo della linea

### 2.1 `ISub.setUiccApplicationsEnabled` — candidato principale

| Aspetto | Dettaglio |
|---|---|
| Interfaccia | `com.android.internal.telephony.ISub`, servizio `isub`, metodo `void setUiccApplicationsEnabled(boolean enabled, int subscriptionId)` **[V]** |
| Permesso | `enforcePermissions("setUiccApplicationsEnabled", MODIFY_PHONE_STATE)` in `SubscriptionManagerService` **[V]** |
| Effetto | Le applicazioni UICC (USIM/ISIM) della subscription vengono disabilitate: il modem si deregistra da quella linea, quindi niente chiamate, SMS né dati su quella SIM. Lo stato è salvato nel database delle subscription (`uicc_applications_enabled`) **[V]** |
| Persistenza | Sopravvive ai riavvii (verificato su S938B dopo 2 riavvii) **[E]**. Se il componente privilegiato si interrompe, la SIM resta nello stato in cui si trova. |
| eSIM | Accettato anche per subscription eSIM (il controllo AOSP è solo sull'esistenza del subId) **[V]**. Su S938B le Impostazioni Samsung mostravano il toggle eSIM ancora "acceso" con `areUiccApplicationsEnabled=0`. Il toggle Samsung potrebbe quindi non corrispondere esattamente al flag AOSP **[E/I]** |
| SIM fisica / eSIM | Entrambe |
| Lettura stato | `SubscriptionInfo.areUiccApplicationsEnabled()` (API pubblica 30+) |

### 2.2 `IEuiccController.switchToSubscription[WithPort]` — alternativa per eSIM

- Servizio `econtroller`. Metodi `switchToSubscription(cardId, subId, callingPackage, PendingIntent)`
  e, da Android 13 (MEP), `switchToSubscriptionWithPort(cardId, subId, portIndex, callingPackage, PendingIntent)` **[V]**.
- Con `subId = INVALID_SUBSCRIPTION_ID (-1)` **disattiva** il profilo attivo sulla porta senza
  attivarne un altro. Il profilo resta installato **[V]** (javadoc di `EuiccManager`).
- Permesso: `WRITE_EMBEDDED_SUBSCRIPTIONS`. Inoltre `AppOpsManager.checkPackage(callingUid, callingPackage)`
  impone `callingPackage = "com.android.shell"` quando si chiama come shell **[V]**.
- Esito asincrono su `PendingIntent` (`EMBEDDED_SUBSCRIPTION_RESULT_OK/RESOLVABLE_ERROR/ERROR`).
- Usato con Shizuku da `rabbiveesh/esim-tile` (testato solo su Pixel, Android 17) **[E]**.
- **Non usare mai** `deleteSubscription` né `eraseSubscriptions*`. Il componente privilegiato
  della PoC non li espone.

### 2.3 `ITelephony.setSimPowerStateForSlot` — alternativa di basso livello

- `void setSimPowerStateForSlot(int slotIndex, int state)`: 0 = DOWN, 1 = UP, 2 = UP_PASS_THROUGH,
  con permesso `MODIFY_PHONE_STATE` **[V]**.
- Spegne l'intera card nello slot: su eUICC spegne **tutti** i profili eSIM della card.
- Nel 2021 gli utenti Tasker segnalavano che la chiamata falliva silenziosamente su S21 Ultra e
  Note 10+ (Android 11) **[E]**. Nessuna evidenza su One UI 7/8.

### 2.4 Strade scartate

| Strada | Motivo |
|---|---|
| `cmd phone enable/disable-physical-subscription` | In `TelephonyShellCommand` è consentito solo con `uid == ROOT && !IS_USER` (build non di produzione) e rifiuta le eSIM **[E]** |
| `service call isub <codice>` | I codici di transazione cambiano a ogni versione e OEM: fragile, non verificabile |
| `settings put global multi_sim_*` | Cambia solo valori mostrati, non lo stato del modem **[E]** |
| Knox SDK (policy SIM) | Solo tramite MDM aziendale con licenza, non adatto a un'app consumer **[E]** |
| Accessibility Service sul SIM Manager Samsung | Richiede schermo acceso e sbloccato, è fragile a ogni aggiornamento One UI e in contrasto con le regole del progetto |
| Root / bootloader | Escluso dalle regole del progetto (Knox) |

### 2.5 Implementazione Samsung del SIM Manager

Non esiste documentazione pubblica su come il SIM Manager Samsung (`com.sec.android.app.simsettingmgr`)
implementi il toggle per SIM **[E]**. La PoC include due strumenti per scoprirlo sul dispositivo:

- **Confronto snapshot** (scheda Diagnostica):
  1. snapshot A;
  2. toggle manuale nel SIM Manager Samsung;
  3. snapshot B, con le differenze in impostazioni `global/system/secure`, proprietà di
     telefonia, flag delle subscription e stato di rete.
- **`oem_services`**: elenca i servizi binder Samsung legati a telefonia e SIM e i metodi delle
  loro interfacce, senza invocarli.

### 2.6 Fallback: modalità aereo

- `cmd connectivity airplane-mode enable|disable` funziona come shell, che possiede `NETWORK_SETTINGS` **[V]**.
- Un'app normale non può cambiare la modalità aereo da Android 4.2.
- Limite: agisce su **tutte** le linee insieme. Il Wi-Fi resta acceso se l'utente lo ha
  riattivato in modalità aereo (Android memorizza la preferenza) **[I]**. La PoC registra lo
  stato Wi-Fi prima e dopo.

---

## 3. Componente privilegiato: Shizuku, ADB, debug wireless

| Aspetto | Dettaglio |
|---|---|
| Upstream | `RikkaApps/Shizuku`, ultima release v13.6.0 (05/2025): supporto Android 16 QPR1 e avvio automatico senza root su Android 13+ con Wi-Fi attendibile. Attività recente ridotta **[E]** |
| Avvio automatico upstream | Al `BOOT_COMPLETED` serve `WRITE_SECURE_SETTINGS` concesso a Shizuku e l'ultimo avvio deve essere stato via ADB. Shizuku abilita `adb_wifi_enabled`, attende circa 3 s la porta mDNS e avvia il server. Serve Wi-Fi attendibile già connesso **[E]** |
| Fork mantenuto | `thedjchi/Shizuku` v13.7.0: supporto Android 17, avvio al boot che **attende il Wi-Fi**, watchdog, intent di start/stop per le automazioni **[E]**. Usa lo stesso package `moe.shizuku.privileged.api` **[I]** |
| Limite noto | Senza root il server nasce da `adbd`. Se il debug wireless si disattiva (cambio di rete), il server termina. Segnalato su S24 Ultra con Android 16 **[E]** |
| Samsung Auto Blocker | Blocca comandi USB e sideload. Su One UI 9 beta "Restrizioni massime" blocca del tutto le connessioni USB **[E]**. Va disattivato o configurato per la PoC |
| Integrazione nell'app | `Shizuku.bindUserService`: il codice della nostra APK gira in un processo `app_process` con uid shell e comunica via AIDL. Le chiamate binder di sistema partono con l'identità shell |

**Conseguenza progettuale:** la SIM disattivata resta disattivata anche senza Shizuku. Questo è il
default sicuro, perché il caso peggiore è non ricevere SMS fino al ripristino. Se però Shizuku si
interrompe con una SIM accesa, quella SIM resta accesa: servono watchdog, recupero e notifica
all'utente, tutti implementati nella PoC.

---

## 4. Motori di automazione

| Motore | Azione nativa SIM on/off | Integrazione da altra app | Valore aggiunto per noi |
|---|---|---|---|
| Tasker 6.6.x | No. Ha Shizuku per Run Shell, modalità aereo, dati mobili **[E]** | `TaskerIntent` / `net.dinglisch.android.tasker.ACTION_TASK`, permesso runtime `PERMISSION_RUN_TASKS`, "Allow External Access" da abilitare manualmente **[E]** | Nessuno per il controllo SIM: eseguirebbe gli stessi comandi via Shizuku. È a pagamento. |
| MacroDroid | No. Azione "Shell script" con opzione Shizuku **[E]** | Intent/webhook | Come sopra |
| Automate | No. "Subscription default set" cambia solo la SIM predefinita **[E]** | Intent | Come sopra |

**Conclusione:** i motori esterni non rendono possibile nulla che il componente Shizuku della
nostra app non faccia già. Aggiungerebbero dipendenze, costi, configurazioni manuali e punti di
guasto. Resteranno come **adattatori opzionali** dietro un'interfaccia `AutomationEngine`
(requisito di sostituibilità), non come dipendenza obbligatoria.

---

## 5. Vincoli della piattaforma Android 14–17

| Tema | Vincolo | Scelta nella PoC |
|---|---|---|
| Foreground service | Tipo obbligatorio da Android 14. `systemExempted` è consentito alle app con `SCHEDULE_EXACT_ALARM`/`USE_EXACT_ALARM`. `specialUse` richiede una giustificazione su Play. Su Android 15 `dataSync` ha un limite di 6 h/24 h **[E]** | Servizio attivo solo durante il ciclo, tipo `systemExempted` con fallback `specialUse` |
| Avvio da BOOT_COMPLETED | Android 15 vieta `dataSync`, `camera`, `mediaPlayback`, `phoneCall`, `mediaProjection` e `microphone` **[E]** | Non usati |
| Allarmi esatti | `SCHEDULE_EXACT_ALARM` è negato di default per le nuove installazioni con target 33+. `USE_EXACT_ALARM` è ammesso su Play solo per sveglie e calendari **[E]** | `SCHEDULE_EXACT_ALARM` richiesto all'utente (o via `appops` nello script), più l'esclusione dall'ottimizzazione batteria |
| WorkManager | Non garantisce l'orario esatto | Solo per la coda di inoltro (fasi successive), mai per l'orario del ciclo |
| Impostazioni con restrizioni | Android 15 estende il blocco ai permessi SMS per le app installate da file **[E]** | Guida "Consenti impostazioni con restrizioni" + `appops set … ACCESS_RESTRICTED_SETTINGS allow` nello script |
| SMS_RECEIVED | Ancora consegnato su Android 16. **Android 17 (target 37):** gli SMS con OTP vengono trattenuti per 3 h verso le app non esenti **[E]** | Target 36. Coerente con la regola di non inoltrare OTP |
| Play Store | I permessi SMS sono soggetti alla policy "SMS e registro chiamate": l'app non è una categoria ammessa | Distribuzione via APK (sideload) |
| Hidden API | Android 17 blocca anche la scrittura via reflection di campi `static final` | Il componente usa solo invocazioni di metodi, in un processo `app_process` |

---

## 6. Samsung Galaxy S24 Plus

- **Dual eSIM / MEP:** l'S24 supporta due eSIM attive (Mishaal Rahman) **[E]**. Gli utenti
  riportano al massimo **2 linee attive** in totale (fisica + eSIM o eSIM + eSIM) **[E]**.
  Conseguenza: con 3 o più SIM la modalità sequenziale è obbligatoria; quella simultanea vale per
  al massimo 2 linee.
- **Profili salvabili:** "fino a 20 profili eSIM" (FAQ Samsung generica, non specifica per l'S24) **[E]**.
- **Gestione batteria One UI:** "app in sospensione" e "app in sospensione profonda". L'app va
  messa in "Mai in sospensione" (guidato dall'app e dallo script).
- Versione Android/One UI attesa a fine 2026: One UI 8.x su Android 16 **[I]** (da leggere con
  `diagnose.sh`).

---

## 7. Classificazione delle SIM (come la PoC le distingue)

| Categoria | Fonte | Note |
|---|---|---|
| Note al sistema | `ISub.getAllSubInfoList` | Include SIM rimosse in passato ("storiche") |
| Rilevabili / disponibili | `ISub.getAvailableSubscriptionInfoList` | SIM fisiche presenti e profili eSIM scaricati, anche se inattivi. Richiede privilegi |
| Visibili senza privilegi | `SubscriptionManager.getActiveSubscriptionInfoList` con `READ_PHONE_STATE` | Solo subscription attive |
| Attive | `ISub.getActiveSubscriptionInfoList` | In uso dal modem |
| Registrate sulla rete | `ITelephony.getServiceStateForSlot` → `NetworkRegistrationInfo` WWAN `isRegistered()` | IWLAN (chiamate Wi-Fi) escluso volutamente |
| Disattivate | `areUiccApplicationsEnabled == false` / profilo eSIM non attivo | |
| Profili eSIM non accessibili | Profili presenti sull'eUICC ma non nel database delle subscription | Da verificare: dipende da come l'LPA Samsung popola il database **[I]** |

Identificatore stabile: hash SHA-256 troncato dell'ICCID (mai esposto in chiaro), perché il
`subscriptionId` può cambiare.

---

## 8. Rischi principali e mitigazioni

| Rischio | Mitigazione |
|---|---|
| One UI blocca le chiamate shell (permesso rimosso o firma AIDL diversa) | Le firme vengono risolte via reflection per nome e numero di argomenti, e la diagnostica `signatures` mostra quelle reali. In alternativa si passa a `switchToSubscription`, `setSimPowerState` o alla modalità aereo |
| Il toggle Samsung non corrisponde al flag AOSP | La verifica si basa sullo stato reale (attiva, registrata), non sul flag. Il confronto snapshot rileva cosa cambia Samsung |
| Shizuku non attivo dopo il riavvio | Controllo post-avvio fino a 5 min, notifica guidata, avvio automatico Shizuku (13.6+ / fork) con `WRITE_SECURE_SETTINGS` |
| Shizuku si arresta durante un ciclo | Stato persistente scritto prima di ogni azione, watchdog con allarme esatto e recupero sicuro al ritorno del motore |
| SIM accesa indefinitamente | Watchdog per SIM, limite di tempo per tentativo, spegnimento in `finally` non annullabile |
| Doze / sospensione Samsung | Allarmi `setExactAndAllowWhileIdle`/`setAlarmClock`, esclusione batteria, test Doze forzato |
| Il modem cerca comunque la rete per le emergenze | Registrato come avviso: comportamento del modem non controllabile dall'app |

---

## 9. Fonti

**Codice AOSP (letto direttamente, branch `main`)**
- `frameworks/base/packages/Shell/AndroidManifest.xml`: permessi dell'utente shell (righe 40, 66, 257).
- `frameworks/opt/telephony/.../subscription/SubscriptionManagerService.java`: `setUiccApplicationsEnabled`.
- `frameworks/base/telephony/java/com/android/internal/telephony/ISub.aidl`, `ITelephony.aidl`, `euicc/IEuiccController.aidl`.
- `frameworks/base/telephony/java/android/telephony/euicc/EuiccManager.java`: semantica di disattivazione con `INVALID_SUBSCRIPTION_ID`.
- `frameworks/opt/telephony/.../euicc/EuiccController.java`: `callerCanWriteEmbeddedSubscriptions`, `checkPackage`.
- Indice: https://android.googlesource.com/

**Progetti e segnalazioni**
- https://github.com/Ritel-T/SamsungRegionOverride/issues/2 (S938B, One UI 8.5: disabilitazione via ISub verificata)
- https://github.com/rabbiveesh/esim-tile (`switchToSubscriptionWithPort` via Shizuku)
- https://github.com/ryuya0124/sim-pilot · https://github.com/iusmac/7SIM · https://github.com/Mygod/DataSimTile
- https://github.com/jordansbc/simswitch-android (Shizuku e cambio di rete su S24 Ultra)
- https://groups.google.com/g/tasker/c/GCmrDfdxBYY · https://groups.google.com/g/tasker/c/7wAEYKgQhLk

**Shizuku**
- https://github.com/RikkaApps/Shizuku/releases/tag/v13.6.0 · https://shizuku.rikka.app/guide/setup/
- https://github.com/thedjchi/Shizuku · https://github.com/thedjchi/Shizuku/releases

**Motori di automazione**
- https://tasker.joaoapps.com/changes/changes6.6.html · https://tasker.joaoapps.com/invoketasks.html
- https://tasker.joaoapps.com/changes/changes6.1.html · https://groups.google.com/g/automate-user/c/ONMpKOO1SUI

**Piattaforma Android**
- https://developer.android.com/about/versions/15/behavior-changes-15
- https://developer.android.com/develop/background-work/services/fgs/service-types
- https://developer.android.com/about/versions/14/changes/schedule-exact-alarms
- https://developer.android.com/about/versions/17/behavior-changes-17
- https://9to5google.com/2024/09/12/android-15-sideloaded-apps-restrictions/

**Samsung**
- https://www.samsung.com/ae/support/mobile-devices/what-is-the-maximum-number-of-esim-profiles-for-my-galaxy-device/
- https://www.samsung.com/ae/support/mobile-devices/how-many-esims-can-i-use-on-my-samsung-galaxy
- https://t.me/s/MishaalAndroidNews/1498
- https://www.samsung.com/us/support/answer/ANS10003636 (Auto Blocker)
- https://docs.samsungknox.com/admin/knox-platform-for-enterprise/knox-service-plugin/configure-advanced-policies/allow-dual-sim-operation
