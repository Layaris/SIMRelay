# Changelog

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
