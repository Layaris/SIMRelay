APK di collaudo del proof of concept (build debug con **collaudo automatico senza computer**).

**Istruzioni passo passo:** [docs/05-collaudo-telefono.md](https://github.com/Layaris/SIMRelay/blob/main/docs/05-collaudo-telefono.md)

Verificato: 235 test JVM/Robolectric (API 30–37) e E2E su emulatori API 34–37.
**Non ancora verificato su un telefono reale**: questo APK serve proprio a raccoglierne i dati.
Richiede Shizuku (Play Store). Non cancella mai profili eSIM; ripristina sempre lo stato iniziale delle SIM.

Nota: se è installata una versione precedente e l'aggiornamento viene rifiutato ("conflitto con un pacchetto
esistente"), disinstalla prima SIM Relay PoC (ogni build di collaudo può avere una firma diversa).
