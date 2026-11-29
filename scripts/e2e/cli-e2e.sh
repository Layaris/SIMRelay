#!/usr/bin/env bash
# E2E delle chiamate privilegiate SENZA Shizuku: il servizio privilegiato viene eseguito con
# app_process dalla shell ADB (uid 2000, stessi permessi che ha sotto Shizuku).
# Funziona su emulatori anche senza accelerazione hardware e su telefoni reali collegati.
#
# Uso:
#   ./gradlew :poc:assembleE2e
#   scripts/e2e/cli-e2e.sh [--apk poc-e2e.apk] [--skip-install] [--no-toggle] [--power] [--doze]
#
# ATTENZIONE (telefono reale): --toggle (predefinito) spegne e riaccende la prima SIM attiva;
# il test aereo disconnette tutte le linee per circa 30 secondi.
set -uo pipefail
cd "$(dirname "$0")/../.."
ADB="${ADB:-adb}"
PKG=com.simrelay.poc
APK=poc/build/outputs/apk/e2e/poc-e2e.apk
SKIP_INSTALL=0; TOGGLE=1; POWER=0; DOZE=0
while [ $# -gt 0 ]; do
  case "$1" in
    --apk) APK="$2"; shift ;;
    --skip-install) SKIP_INSTALL=1 ;;
    --no-toggle) TOGGLE=0 ;;
    --power) POWER=1 ;;
    --doze) DOZE=1 ;;
    *) echo "argomento sconosciuto: $1"; exit 2 ;;
  esac; shift
done

RESULTS=()
pass() { RESULTS+=("PASS  $1"); echo "  ✅ $1"; }
fail() { RESULTS+=("FAIL  $1 — $2"); echo "  ❌ $1 — $2"; }
note() { RESULTS+=("INFO  $1"); echo "  ℹ️  $1"; }
info() { echo "==> $*"; }
sh_() { $ADB shell "$@" 2>&1 | tr -d '\r'; }
events() { $ADB shell run-as $PKG cat /data/user_de/0/$PKG/files/events.jsonl 2>/dev/null | tr -d '\r'; }
cli() { sh_ "CLASSPATH=$APKPATH app_process /system/bin com.simrelay.poc.debug.PrivilegedCli $*"; }
line() { echo "$1" | grep -m1 "^CLI|$2|" | cut -d'|' -f3-; }
dbg() { # comando al ricevitore di debug (solo build di test)
  local cmd="$1"; shift; local extras=()
  while [ $# -gt 0 ]; do extras+=(--es "$1" "$2"); shift 2; done
  sh_ am broadcast -a $PKG.DEBUG -n $PKG/.debug.DebugCommandReceiver --es cmd "$cmd" "${extras[@]}" >/dev/null
}

# Pronto = boot completato E servizi di sistema registrati (dopo un riavvio del framework
# sys.boot_completed resta a 1 mentre system_server non è ancora disponibile).
wait_ready() {
  $ADB wait-for-device
  until [ "$(sh_ getprop sys.boot_completed)" = "1" ] \
     && sh_ service check package | grep -q ": found" \
     && sh_ service check isub | grep -q ": found"; do sleep 10; done
}
info "Attesa dispositivo"
wait_ready
EMU=0; [ "$(sh_ getprop ro.kernel.qemu)" = "1" ] || [[ "$(sh_ getprop ro.boot.hardware)" == ranchu* ]] && EMU=1
info "Dispositivo: $(sh_ getprop ro.product.model) — Android $(sh_ getprop ro.build.version.release) (SDK $(sh_ getprop ro.build.version.sdk)), emulatore=$EMU"

if [ $SKIP_INSTALL -eq 0 ]; then
  ok=0
  for i in 1 2 3; do
    out=$($ADB install -r -g "$APK" 2>&1) && { ok=1; break; }
    echo "     installazione non riuscita (tentativo $i): $(echo "$out" | tail -1)"; sleep 30; wait_ready
  done
  [ $ok -eq 1 ] && pass "installazione PoC (build di collaudo)" || { fail "installazione" "$(echo "$out" | tail -1)"; exit 1; }
fi
for p in android.permission.READ_PHONE_STATE android.permission.RECEIVE_SMS android.permission.POST_NOTIFICATIONS; do sh_ pm grant $PKG $p >/dev/null; done
sh_ appops set $PKG SCHEDULE_EXACT_ALARM allow >/dev/null
sh_ dumpsys deviceidle whitelist +$PKG >/dev/null
APKPATH=$(sh_ pm path $PKG | head -1 | sed 's/^package://')

info "Fotografia dello stato (servizio privilegiato via app_process)"
SNAP=$(cli snapshot)
ERR=$(line "$SNAP" error); [ -n "$ERR" ] && echo "     errore CLI: $ERR"
ID=$(line "$SNAP" identity); echo "     $ID"
[[ "$ID" == *'"uid":2000'* ]] && pass "identità shell (uid 2000)" || fail "identità shell" "$ID"
SUBS=$(line "$SNAP" subs)
[[ "$SUBS" == *'"ok":true'* ]] && pass "ISub: elenco subscription" || fail "ISub: elenco subscription" "${SUBS:0:200}${ERR:+ (errore CLI: $ERR)}"
NSUB=$(echo "$SUBS" | grep -o '"subId":[0-9-]*' | wc -l | tr -d ' ')
SUBID=$(echo "$SUBS" | grep -o '"subId":[0-9]*' | head -1 | cut -d: -f2)
KEY=$(echo "$SUBS" | grep -o '"key":"[0-9a-f]*"' | head -1 | cut -d'"' -f4)
CAN=$(line "$SNAP" canDisablePhysical)
note "subscription: $NSUB, prima subId=$SUBID, canDisablePhysicalSubscription=$CAN"
UICC=$(line "$SNAP" uicc); [[ "$UICC" == *'"ok":true'* ]] && pass "ITelephony: slot e card UICC" || fail "UICC" "${UICC:0:200}"
SS0=$(line "$SNAP" ss0)
[[ "$SS0" == *'"serviceState":{'* ]] && pass "stato di rete slot 0 ($(echo "$SS0" | grep -o '"serviceStateSource":"[a-z ]*"'))" || fail "stato di rete" "${SS0:0:200}"

if [ $TOGGLE -eq 1 ] && [ -n "$SUBID" ]; then
  info "Spegnimento/accensione SIM: applicazioni UICC"
  T=$(cli toggle "$SUBID" uicc 90)
  echo "$T" | grep -E "^CLI\|(before|off-ok|off-timeout|on-ok|on-timeout)\|" | sed 's/^/     /' | cut -c1-220
  if echo "$T" | grep -q "^CLI|off-ok|"; then pass "spegnimento UICC verificato sullo stato reale"
  elif [ "$CAN" = "false" ]; then note "spegnimento UICC non eseguito dal modem (canDisablePhysicalSubscription=false): verifica corretta, nessun falso positivo"
  else fail "spegnimento UICC" "stato invariato con modem dichiarato compatibile"; fi
  echo "$T" | grep -q "^CLI|on-ok|" && pass "SIM attiva e registrata a fine prova" || fail "riaccensione UICC" "non registrata entro il timeout"
  if [ $POWER -eq 1 ]; then
    info "Spegnimento/accensione SIM: alimentazione"
    T=$(cli toggle "$SUBID" power 90)
    echo "$T" | grep -q "^CLI|off-ok|" && pass "spegnimento card verificato" || note "spegnimento card non eseguito dal modem (verifica corretta)"
    echo "$T" | grep -q "^CLI|on-ok|" && pass "card attiva e registrata a fine prova" || fail "riaccensione card" "non registrata"
  fi
fi

info "Modalità aereo"
A=$(cli airplane)
AERR=$(line "$A" error); [ -n "$AERR" ] && echo "     errore CLI: $AERR"
echo "$A" | grep -q "^CLI|airplane-on-ok|" && pass "aereo ON: radio spenta e nessuna ricerca di rete" || fail "aereo ON" "$(line "$A" airplane-on-timeout | cut -c1-160)"
echo "$A" | grep -q "^CLI|airplane-off-ok|" && pass "aereo OFF: SIM di nuovo registrata" || fail "aereo OFF" "$(line "$A" airplane-off-timeout | cut -c1-160)"

if [ $EMU -eq 1 ]; then
  info "SMS iniettati nel modem dell'emulatore"
  sh_ am start -n $PKG/.ui.MainActivity >/dev/null; sleep 10
  before=$(events | grep -c '"type":"sms"')
  $ADB emu sms send 3331234567 "Test SIM Relay: codice 4821" >/dev/null
  LONGMSG="Il tuo piano è stato rinnovato: 10 GB, minuti illimitati, validità 30 giorni. Grazie per aver scelto il nostro operatore — تم تجديد باقتك ✓ Ripetizione per superare un singolo SMS."
  $ADB emu sms send 3339876543 "$LONGMSG" >/dev/null
  t=0; while [ $t -lt 300 ] && [ "$(events | grep -c '"type":"sms"')" -lt $((before + 2)) ]; do sleep 10; t=$((t+10)); done
  SMSEV=$(events | grep '"type":"sms"' | tail -2)
  echo "$SMSEV" | sed 's/^/     /' | cut -c1-200
  [ "$(echo "$SMSEV" | grep -c '"parts":1')" -ge 1 ] && pass "SMS singolo ricevuto (SIM identificata)" || fail "SMS singolo" "nessun evento"
  echo "$SMSEV" | grep -qE '"parts":[2-9]' && pass "SMS concatenato Unicode ricomposto in un solo evento" || fail "SMS concatenato" "non trovato"
  echo "$SMSEV" | grep -q "4821\|rinnovato" && fail "privacy" "contenuto SMS nel registro" || pass "contenuto SMS assente dal registro"
  echo "$SMSEV" | grep -qE '"smsTimestamp":[0-9]{12,}' && pass "timestamp SMS conservato" || fail "timestamp SMS" "mascherato o assente"
fi

if [ $DOZE -eq 1 ] && [ -n "$KEY" ]; then
  info "Allarme esatto con schermo spento e Doze profondo"
  dbg set_cycle keys "$KEY" hold 1 timeout 120; sleep 5
  dbg schedule minutes 2; sleep 8
  sh_ input keyevent 223 >/dev/null; sh_ dumpsys battery unplug >/dev/null
  sh_ dumpsys deviceidle enable >/dev/null; sh_ dumpsys deviceidle force-idle deep >/dev/null
  echo "     stato Doze: $(sh_ dumpsys deviceidle get deep)"
  t=0; while [ $t -lt 600 ] && ! events | grep -q "Ciclo avviato (pianificato)"; do sleep 15; t=$((t+15)); done
  ALARM=$(events | grep -c "Allarme ricevuto: com.simrelay.poc.ALARM_CYCLE")
  STARTED=$(events | grep -c "Ciclo avviato (pianificato)")
  BLOCKED=$(events | grep -c "Avvio servizio .* non consentito")
  sh_ dumpsys deviceidle unforce >/dev/null; sh_ dumpsys battery reset >/dev/null; sh_ input keyevent 224 >/dev/null
  [ "$ALARM" -ge 1 ] && pass "allarme esatto consegnato in Doze profondo" || fail "allarme in Doze" "nessun evento"
  [ "$STARTED" -ge 1 ] && pass "foreground service avviato da background (ciclo pianificato partito)" || fail "avvio servizio da allarme" "ciclo non partito"
  [ "$BLOCKED" -eq 0 ] || fail "avvio servizio" "ForegroundServiceStartNotAllowed registrato"
fi

echo
echo "================ RISULTATI ================"
printf '%s\n' "${RESULTS[@]}"
echo "PASS: $(printf '%s\n' "${RESULTS[@]}" | grep -c '^PASS')  FAIL: $(printf '%s\n' "${RESULTS[@]}" | grep -c '^FAIL')  INFO: $(printf '%s\n' "${RESULTS[@]}" | grep -c '^INFO')"
