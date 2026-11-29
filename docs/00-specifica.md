# 00 — Specifica del progetto (dal cliente)

Sintesi fedele dei requisiti forniti dal cliente. In caso di dubbio prevale questo documento.

## 1. Obiettivo
App Android nativa (inizialmente ottimizzata per Samsung Galaxy S24+) che trasforma uno smartphone
secondario in gateway SMS automatico a bassissimo consumo: SIM normalmente **disattivate**, attivate
periodicamente, SMS ricevuti e inoltrati al telefono principale, SIM di nuovo disattivate.
Supporto SIM fisiche ed eSIM (anche più eSIM). Deve funzionare con schermo spento, telefono bloccato,
app chiusa, senza Internet o segnale temporaneamente, dopo il riavvio, con le restrizioni energetiche
di Android/One UI. L'utente usa **solo la nostra app** come interfaccia, anche se internamente si
appoggia ad altri componenti.

## 2. Requisito fondamentale
Non basta disattivare i dati mobili: va disattivata **la singola linea**, come il toggle del SIM Manager
Samsung (nessuna registrazione di rete, niente chiamate/SMS, nessuna ricerca continua di rete, consumo
minimo). Mai cancellare profili eSIM, mai modificare permanentemente configurazioni operatore, niente
root/bootloader/Knox senza autorizzazione esplicita.

## 3. Proof of concept obbligatorio (prima della UI completa)
Verificare su dispositivo: attivazione/disattivazione SIM fisica ed eSIM, passaggio automatico, verifica
registrazione, ricezione SMS di test, schermo spento, telefono bloccato, senza computer dopo la
configurazione, riavvio, Doze/risparmio energetico, accesso a eSIM inattive. Distinguere SIM installate,
rilevabili, attive, registrate, disattivate, profili non accessibili. Non considerare riuscita un'operazione
solo perché il comando risponde ok: verificare lo stato reale.

## 4. Architettura
Valutare: A app autonoma; B app + Tasker; C app + MacroDroid/Automate; D app + Shizuku/ADB; E ibrida.
Criteri: affidabilità, compatibilità S24+, consumo minimo, funzionamento a telefono bloccato e senza PC,
minimo intervento manuale, sicurezza, manutenibilità, compatibilità futura, minimo di dipendenze.
Adattatori sostituibili per i motori di automazione.

## 5. Integrazione componenti esterni
Rilevare/installare/verificare dipendenze, generare e importare automazioni dove possibile, comunicazione
via Intent/Broadcast/IPC con conferme, parametri dinamici (SIM, durate, orari, timeout), backup e
ripristino delle configurazioni, mai installazioni silenziose presunte, rispetto di licenze/costi.

## 6. Procedura guidata iniziale
Analisi dispositivo → configurazione motore e permessi → test automatico SIM (con conferma prima di
interrompere una linea in uso) → configurazione inoltro (Telegram, prova, privacy) → automazione
(SIM, frequenza, durata, orari, sequenziale/simultanea) → riepilogo finale con limitazioni.

## 7. Gestione SIM
Per ogni SIM: nome, operatore, paese, numero (solo se recuperabile), tipo, slot, subId, stati
(attivazione, registrazione, segnale), ultima attivazione/SMS, prossima attivazione, errori. Non usare il
subId come identificatore permanente. Rinomina, selezione, attiva/disattiva manuale, controllo immediato,
orari, durata, ordine, sospensione, esclusione dalla disattivazione.

## 8. Automazione principale
Default: ogni 24 h, sequenziale, 10 minuti per SIM dopo la registrazione, tutte disattivate alla fine,
report e pianificazione successiva. Personalizzazione: 1/3/6/12/20/24/48 h o libero, orari fissi, giorni,
durata per SIM, sequenza, simultanea se supportata, timeout registrazione, tentativi. Gestire fuso orario
e ora legale (orario locale vs intervallo). Errori: timeout, tentativi, log, disattivare, passare alla
successiva, stato persistente per riprendere/terminare, protezione contro SIM accese indefinitamente.

## 9. Fallback modalità aereo
Se il controllo per SIM non è possibile: disattivare aereo, ricevere, riattivare aereo (mantenendo il
Wi-Fi). Presentarlo come alternativa, non equivalente.

## 10. SMS
Registrare mittente, contenuto, data, SIM, id, stato inoltro, tentativi, errori, consegna. Multipart,
alfanumerici, internazionali, offline, durante i passaggi di SIM, duplicati. Non cancellare gli SMS
originali. Riconciliazione se permesso. Permessi minimi; documentare limiti Play Store.

## 11. Telegram
Bot, token, chat/gruppo autorizzati, destinazioni per SIM, formato, notifiche, report; configurazione
guidata e messaggio di prova. Formato di esempio:
`📱 SIM: UAE / Operatore: Etisalat / Mittente / Data / Messaggio`. Inoltro immediato o differito,
filtri per mittente/contenuto/SIM, oscuramento dati sensibili. **Non inoltrare OTP, password, codici,
credenziali bancarie**; avvisare che i bot Telegram non sono cifrati end-to-end.

## 12. Destinazioni alternative
Sistema modulare: email, push, server personale, webhook autenticati, app companion, canale cifrato E2E.
Evitare server sempre acceso; niente Supabase/cloud senza necessità e autorizzazione.

## 13. Coda offline persistente (obbligatoria)
Salvataggio immediato (Room/SQLite, cifrato), regole privacy, coda, invio con WorkManager quando c'è rete,
"inviato" solo dopo conferma. Sopravvive a chiusura, kill, riavvio, rete assente, errori Telegram. Retry con
backoff; timeout, HTTP, rate limit, auth, token non valido, conferme perse; deduplicazione (no garanzia
exactly-once). Vista: inviati, in attesa, esclusi, falliti, tentativi, ultimo errore, reinvio manuale.

## 14. Consumo energetico
No polling continuo, wake lock permanenti, servizi inutili. Scheduling nativo, WorkManager, AlarmManager,
FGS solo quando serve. Gestire Doze, App Standby, risparmio Samsung, allarmi esatti. Opzioni Wi-Fi,
soglie batteria. Nessuna promessa di risparmio non misurato.

## 15. Riavvio
Ripristinare pianificazioni, coda, stato ultimo ciclo, verificare SIM/motore/permessi; prima e dopo il
primo sblocco; rilevare se Shizuku/ADB va riattivato e guidare l'utente; distinguere force-stop.

## 16. Manutenzione dipendenze
Rilevare motore assente/non attivo, permessi revocati, versioni incompatibili, task non eseguiti;
ripristino automatico quando possibile, istruzioni semplici, niente notifiche ripetute identiche.

## 17. Interfaccia (Kotlin, Compose, Material 3, chiaro/scuro, italiano/inglese)
Dashboard (stato, prossimo/ultimo ciclo, batteria, rete, SIM, SMS ricevuti/inoltrati/in coda, errori,
motore; pulsanti controllo ora, sospendi, riprendi, disattiva tutte, diagnostica), SIM Manager,
Automazioni, SMS (protetti da autenticazione locale), Report/statistiche, Diagnostica, Impostazioni.

## 18. Report automatico per ciclo
Solo dati verificati (SIM controllate/registrate, SMS ricevuti/inoltrati/in coda, batteria, durata,
stato finale, prossimo controllo).

## 19. Sicurezza e privacy
Keystore, archiviazione e database cifrati, token protetti, biometria/PIN opzionali, esportazioni
protette, nessun segreto nel codice o nei log, nessun endpoint pubblico, permessi minimi, nessun uso
di Accessibility per aggirare protezioni, stato ben visibile, sospensione immediata.

## 20. Backup e ripristino
Configurazioni, nomi SIM, automazioni, filtri, impostazioni; esportazione/importazione cifrata; niente
credenziali in chiaro.

## 21–24. Tecnologie, test, consegna, regole
Kotlin, Compose, Material 3, Room, Keystore, WorkManager, AlarmManager, coroutine, StateFlow, repository,
moduli separati, DI, test unitari/integrazione/strumentali. Test obbligatori su tutti i casi (SIM, eSIM,
rete, Doze, offline, SMS, Telegram, riavvio, permessi, fuso orario, batteria…), distinguendo dispositivo
reale e simulazione. Consegna: sorgenti, APK, script, guide (installazione, configurazione, Telegram,
riavvio), permessi, dipendenze, report test, funzionalità reali, limitazioni, changelog, build,
sostituzione del motore. Ordine: ricerca → analisi S24 → PoC → controllo SIM → confronto motori →
architettura → comunicazione motore → SMS → coda → inoltro → scheduling → recupero errori → UI → test →
ottimizzazione → APK → documentazione. Niente pulsanti dimostrativi finti, niente API inventate.
