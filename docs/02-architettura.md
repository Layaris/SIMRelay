# 02 — Confronto architetture (preliminare)

> Stato: **scelta preliminare**, da confermare con i test della PoC sul Galaxy S24 Plus.
> La decisione definitiva verrà registrata qui, con i risultati reali, prima dello sviluppo
> dell'app completa.

## Criteri e valutazione

Scala: ●●● ottimo · ●● adeguato · ● debole · ✗ non soddisfa. La valutazione si basa su
`01-ricerca-tecnica.md`.

| Criterio | A. App autonoma (solo API pubbliche) | B. App + Tasker | C. App + MacroDroid/Automate | D. App + Shizuku (componente privilegiato) | E. Ibrida (D + adattatori opzionali) |
|---|---|---|---|---|---|
| Controllo per singola SIM | ✗ (API di sistema non accessibili) | ●● (solo tramite Shizuku/ADB dentro Tasker) | ●● (idem) | ●●● (chiamate binder dirette) | ●●● |
| Affidabilità | — | ● (due app e IPC in più, "Allow External Access") | ● | ●● (dipende dalla continuità di Shizuku) | ●● |
| Compatibilità S24+ | — | ●● | ●● | ●● (da validare) | ●● |
| Consumo energetico | ●●● | ●● (Tasker sempre attivo) | ●● | ●●● (processo privilegiato solo su richiesta) | ●●● |
| Telefono bloccato / schermo spento | ●●● | ●● | ●● | ●●● (nessuna UI necessaria) | ●●● |
| Senza computer acceso | ●●● | ●● | ●● | ●● (riavvio Shizuku: automatico su Android 13+ con Wi-Fi) | ●● |
| Intervento manuale minimo | ●●● | ● (import profilo e permessi Tasker) | ● | ●● | ●● |
| Sicurezza | ●●● | ● (superficie IPC ampia) | ● | ●● (whitelist di operazioni, niente shell arbitraria) | ●● |
| Manutenzione | ●●● | ● | ● | ●● (reflection su API nascoste) | ●● |
| Dipendenze | 0 | Tasker (a pagamento) + Shizuku | MacroDroid/Automate + Shizuku | Shizuku (gratuito, open source) | Shizuku (+ opzionali) |

**A** da sola non soddisfa il requisito fondamentale. **B** e **C** non aggiungono capacità: per
spegnere una SIM eseguirebbero comunque le stesse chiamate privilegiate via Shizuku, con più
dipendenze e configurazione manuale.

## Scelta preliminare: D, strutturata come E

- **App nativa** (Kotlin, Compose, Room, WorkManager, AlarmManager): interfaccia, configurazione,
  ricezione SMS, coda offline, inoltro, pianificazione, diagnostica.
- **Componente privilegiato** (Shizuku UserService, modulo `:privileged`). Espone **solo**
  operazioni in whitelist:
  - elenco delle subscription;
  - `setUiccApplicationsEnabled`;
  - `setSimPowerState`;
  - attivazione/disattivazione del profilo eSIM;
  - stato di rete;
  - modalità aereo;
  - diagnostica di sola lettura.

  Non contiene cancellazione di profili né shell arbitraria.
- **Adattatori sostituibili** dietro un'interfaccia comune, da introdurre nell'app completa:

```kotlin
interface SimControlEngine {
    val id: String
    suspend fun availability(): EngineAvailability      // installato, avviato, permessi, versione
    suspend fun listSubscriptions(): List<SubscriptionSnapshot>
    suspend fun setLineEnabled(sim: SimRef, enabled: Boolean, method: ControlMethod): OpResult
    suspend fun serviceState(sim: SimRef): ServiceStateSnapshot?
    suspend fun setAirplaneMode(enabled: Boolean): OpResult
}
```

  - `ShizukuEngine`: principale, già realizzato nella PoC come `PrivilegedClient`/`PrivilegedService`.
  - `TaskerEngine` (opzionale): invia task via `TaskerIntent` e riceve l'esito con un broadcast
    di ritorno. Utile solo se l'utente usa già Tasker con Shizuku/ADB.
  - `RootEngine` (opzionale, solo con autorizzazione esplicita): stesso servizio avviato da Shizuku in modalità root.

  La verifica dello stato (`StateVerifier`) resta **nell'app**, indipendente dal motore: un
  motore che risponde "ok" senza cambiare lo stato reale viene rilevato.

## Moduli previsti per l'app completa

| Modulo | Contenuto |
|---|---|
| `:app` | UI Compose, navigazione, procedura guidata |
| `:privileged` | Componente Shizuku (esistente) |
| `:core:sim` | `SimControlEngine`, `StateVerifier`, identità stabile delle SIM |
| `:core:automation` | Ciclo, stato persistente, watchdog, scheduler (AlarmManager) |
| `:core:sms` | Ricevitore, ricomposizione multipart, deduplica, riconciliazione |
| `:core:queue` | Coda offline (Room + SQLCipher o cifratura a campo con Keystore), WorkManager |
| `:core:delivery` | `DeliveryProvider` (Telegram, email, webhook, companion) |
| `:core:security` | Keystore, cifratura token, autenticazione locale, filtri OTP/segreti |
| `:core:diagnostics` | Report, snapshot, salute delle dipendenze |
| `:core:backup` | Esportazione/importazione cifrata |

## Selezione del metodo per SIM (emersa dai test)

Il metodo di spegnimento non è unico: dipende dal tipo di SIM e dalle capacità del modem. Sull'emulatore
Android 16 `setUiccApplicationsEnabled` aggiorna solo il database perché il modem non supporta lo
spegnimento dinamico (`canDisablePhysicalSubscription() == false`). L'app quindi:
1. legge le capacità (`canDisablePhysicalSubscription`, MEP, porte eUICC);
2. con il metodo **Automatico** sceglie: eSIM → cambio profilo; SIM fisica → applicazioni UICC se
   supportate, altrimenti alimentazione SIM;
3. verifica sempre lo stato reale, e in caso di verifica fallita il metodo successivo può essere
   provato (fase successiva: fallback automatico tra metodi, con memoria del metodo che funziona
   per ciascuna SIM).

## Cosa può far cambiare la scelta

| Esito PoC | Conseguenza |
|---|---|
| `setUiccApplicationsEnabled` funziona su SIM fisica ed eSIM | Metodo unico, architettura confermata |
| Funziona solo su SIM fisica | eSIM via `switchToSubscription` (metodo per tipo di SIM) |
| Bloccato da One UI (SecurityException) | Valutare `setSimPowerState` o un'API Samsung scoperta con `oem_services`; in ultima istanza la modalità aereo |
| Shizuku inaffidabile dopo il riavvio | Fork con watchdog e attesa del Wi-Fi; root solo con autorizzazione esplicita |
