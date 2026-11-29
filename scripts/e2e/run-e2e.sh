#!/usr/bin/env bash
# Test end-to-end della PoC su emulatore o dispositivo reale (build debug).
#
# Uso:
#   scripts/e2e/run-e2e.sh [--apk poc.apk] [--shizuku-apk path.apk] [--skip-install] [--with-cycle] [--with-doze] [--with-reboot]
#   (--apk: default build debug; consigliata la build di collaudo minificata: ./gradlew :poc:assembleE2e
#    → poc/build/outputs/apk/e2e/poc-e2e.apk)
#
# Prerequisiti: un solo dispositivo collegato (o ANDROID_SERIAL), APK debug compilato.
# Sul dispositivo reale: Shizuku installato; lo script lo avvia via ADB.
# ATTENZIONE: i test spengono e riaccendono la prima SIM disponibile e la modalità aereo.
set -uo pipefail
cd "$(dirname "$0")/../.."
ADB="${ADB:-adb}"
PKG=com.simrelay.poc
SHZ=moe.shizuku.privileged.api
APK=poc/build/outputs/apk/debug/poc-debug.apk
SHIZUKU_APK=""; SKIP_INSTALL=0; WITH_CYCLE=0; WITH_REBOOT=0; WITH_DOZE=0
while [ $# -gt 0 ]; do
  case "$1" in
    --shizuku-apk) SHIZUKU_APK="$2"; shift ;;
    --skip-install) SKIP_INSTALL=1 ;;
    --with-cycle) WITH_CYCLE=1 ;;
    --with-reboot) WITH_REBOOT=1 ;;
    --with-doze) WITH_DOZE=1 ;;
    --apk) APK="$2"; shift ;;
    *) echo "argomento sconosciuto: $1"; exit 2 ;;
  esac; shift
done

RESULTS=()
pass() { RESULTS+=("PASS  $1"); echo "  ✅ $1"; }
fail() { RESULTS+=("FAIL  $1 — $2"); echo "  ❌ $1 — $2"; }
note() { RESULTS+=("INFO  $1"); echo "  ℹ️  $1"; }
MODEM_OFF=1   # 0 se il modem non esegue lo spegnimento della SIM (capacità, non errore dell'app)
off_result() { # $1 = nome prova, $2 = esito toggle
  if [[ "$2" == VERIFIED* ]]; then pass "$1 verificato"
  elif [[ "$2" == *"✗ subscription non attiva"* ]]; then MODEM_OFF=0; note "$1: comando accettato ma NON eseguito dal modem (verifica corretta, nessun falso positivo)"
  else fail "$1" "$2"; fi
}
cycle_result() { # $1 = nome prova, $2 = stato ciclo
  if [[ "$2" == *"tutte le SIM gestite risultano disattivate"* ]]; then pass "$1: tutte le SIM spente e verificate"
  elif [ $MODEM_OFF -eq 0 ] && [[ "$2" == *"anomalie"* && "$2" == *"leftOn=1"* && "$2" == *"needsRecovery=true"* ]]; then
    pass "$1: anomalia rilevata e SIM tracciata per il recupero (modem senza spegnimento)"
  else fail "$1" "$2"; fi
}
info() { echo "==> $*"; }
sh_() { $ADB shell "$@" 2>&1 | tr -d '\r'; }

wait_boot() {
  $ADB wait-for-device
  until [ "$(sh_ getprop sys.boot_completed)" = "1" ]; do sleep 5; done
}

# Invia un comando debug e attende la riga "E2E|cmd|esito" nel logcat.
dbg() {
  local cmd="$1"; shift
  local timeout="${DBG_TIMEOUT:-300}"
  local extras=()
  while [ $# -gt 0 ]; do extras+=(--es "$1" "$2"); shift 2; done
  $ADB logcat -c >/dev/null 2>&1
  sh_ am broadcast -a $PKG.DEBUG -n $PKG/.debug.DebugCommandReceiver --es cmd "$cmd" "${extras[@]}" >/dev/null
  local t=0 line=""
  while [ $t -lt "$timeout" ]; do
    line=$($ADB logcat -d -s SimRelayPoC:I 2>/dev/null | tr -d '\r' | grep -m1 -oE "E2E\|$cmd\|.*") && break
    sleep 3; t=$((t+3))
  done
  echo "${line#E2E|$cmd|}"
}

tap_text() { # tocca il primo elemento con testo che corrisponde (regex, case-insensitive)
  local re="$1" xml bounds
  sh_ uiautomator dump /sdcard/ui.xml >/dev/null
  xml=$(sh_ cat /sdcard/ui.xml)
  bounds=$(echo "$xml" | grep -oiE "text=\"($re)\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]\"" | head -1 | grep -oE "\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]")
  [ -z "$bounds" ] && return 1
  read -r x1 y1 x2 y2 <<<"$(echo "$bounds" | sed 's/\]\[/ /; s/[][]//g; s/,/ /g')"
  sh_ input tap $(( (x1+x2)/2 )) $(( (y1+y2)/2 ))
}

info "Attesa dispositivo"
wait_boot
info "Dispositivo: $(sh_ getprop ro.product.model), Android $(sh_ getprop ro.build.version.release) (SDK $(sh_ getprop ro.build.version.sdk)), ABI $(sh_ getprop ro.product.cpu.abi)"

if [ $SKIP_INSTALL -eq 0 ]; then
  info "Installazione"
  [ -n "$SHIZUKU_APK" ] && { $ADB install -r "$SHIZUKU_APK" >/dev/null && pass "installazione Shizuku" || fail "installazione Shizuku" "adb install"; }
  $ADB install -r -g "$APK" >/dev/null && pass "installazione PoC" || { fail "installazione PoC" "adb install"; exit 1; }
fi
for p in android.permission.READ_PHONE_STATE android.permission.RECEIVE_SMS android.permission.POST_NOTIFICATIONS; do sh_ pm grant $PKG $p >/dev/null; done
sh_ appops set $PKG SCHEDULE_EXACT_ALARM allow >/dev/null
sh_ dumpsys deviceidle whitelist +$PKG >/dev/null

info "Avvio Shizuku"
if sh_ "ps -A -o NAME" | grep -q "^shizuku_server"; then
  echo "     server Shizuku già in esecuzione: non viene riavviato"
else
  DIR=$(sh_ pm path $SHZ | head -1 | sed 's/^package://; s#/base.apk$##')
  LIB=$(sh_ "ls $DIR/lib/*/libshizuku.so 2>/dev/null" | head -1)
  if [ -n "$LIB" ]; then sh_ "$LIB" | tail -2; else fail "avvio Shizuku" "libshizuku.so non trovato"; fi
  sleep 5
fi
# Processo dell'app Shizuku già attivo: il servizio privilegiato ottiene il binder dal suo
# content provider (su dispositivi lenti l'avvio a freddo può superare il timeout di sistema).
sh_ monkey -p $SHZ -c android.intent.category.LAUNCHER 1 >/dev/null; sleep 15
sh_ am start -n $PKG/.ui.MainActivity >/dev/null; sleep 8

info "Permesso Shizuku"
# Il primo collegamento avvia il processo privilegiato: può richiedere tempo, si riprova.
st=""
for i in 1 2 3 4; do
  st=$(dbg status)
  [[ "$st" == engine=* ]] && break
  echo "     (servizio privilegiato in avvio: $st)"
done
if [[ "$st" == engine=PERMISSION_REQUIRED* || "$st" == engine=PERMISSION_DENIED* ]]; then
  dbg perm >/dev/null
  for i in $(seq 1 20); do tap_text "Allow all the time|Allow|Consenti sempre|Consenti" && break; sleep 3; done
  sleep 5
  for i in 1 2 3; do st=$(dbg status); [[ "$st" == engine=READY* ]] && break; done
fi
[[ "$st" == engine=READY* ]] && pass "Shizuku pronto e permesso concesso" || fail "Shizuku pronto" "$st"
echo "     $st"
[[ "$st" == *uid=2000* ]] && pass "servizio privilegiato eseguito come shell (uid 2000)" || fail "identità shell" "$st"

KEY=$(echo "$st" | grep -oE "subs=[0-9a-f]{16}" | head -1 | cut -d= -f2)
if [ -z "$KEY" ]; then fail "SIM rilevata" "nessuna subscription"; else pass "SIM rilevata ($KEY)"; fi

if [ -n "$KEY" ]; then
  info "Disattivazione / attivazione SIM (Applicazioni UICC)"
  r=$(dbg toggle key "$KEY" enable false method UICC_APPS timeout 120); echo "     $r"
  off_result "disattivazione SIM (UICC)" "$r"
  r=$(dbg toggle key "$KEY" enable true method UICC_APPS timeout 240); echo "     $r"
  [[ "$r" == VERIFIED* ]] && pass "riattivazione + registrazione verificata" || fail "riattivazione SIM" "$r"

  info "Alimentazione SIM"
  r=$(dbg toggle key "$KEY" enable false method SIM_POWER timeout 120); echo "     $r"
  off_result "spegnimento card (alimentazione)" "$r"
  r=$(dbg toggle key "$KEY" enable true method SIM_POWER timeout 240); echo "     $r"
  [[ "$r" == VERIFIED* ]] && pass "riaccensione card verificata" || fail "riaccensione card" "$r"
fi

info "Modalità aereo"
r=$(dbg airplane enable true); echo "     $r"; [[ "$r" == *"stato=true"* ]] && pass "modalità aereo ON verificata" || fail "aereo ON" "$r"
r=$(dbg airplane enable false); echo "     $r"; [[ "$r" == *"stato=false"* ]] && pass "modalità aereo OFF verificata" || fail "aereo OFF" "$r"

if $ADB emu help >/dev/null 2>&1 && [ -n "$KEY" ]; then
  info "SMS (iniezione dal modem dell'emulatore)"
  DBG_TIMEOUT=240 dbg toggle key "$KEY" enable true method UICC_APPS timeout 240 >/dev/null
  $ADB logcat -c
  $ADB emu sms send 3331234567 "Test SIM Relay E2E" >/dev/null
  t=0; line=""
  while [ $t -lt 120 ]; do line=$($ADB logcat -d -s SimRelayPoC:I | grep -m1 "\[sms\]") && break; sleep 3; t=$((t+3)); done
  echo "     $line"
  [ -n "$line" ] && pass "SMS ricevuto e registrato (senza contenuto)" || fail "ricezione SMS" "nessun evento sms entro 120 s"
  echo "$line" | grep -q "Test SIM Relay" && fail "privacy SMS" "contenuto nel log" || pass "contenuto SMS assente dal log"
fi

if [ $WITH_CYCLE -eq 1 ] && [ -n "$KEY" ]; then
  info "Ciclo completo (permanenza 1 min)"
  dbg set_cycle keys "$KEY" hold 1 timeout 240 >/dev/null
  dbg run_cycle >/dev/null
  t=0; r=""
  while [ $t -lt 900 ]; do r=$(dbg cycle_state); [[ "$r" == finished=true* ]] && break; sleep 20; t=$((t+20)); done
  echo "     $r"
  cycle_result "ciclo completo" "$r"
  DBG_TIMEOUT=240 dbg toggle key "$KEY" enable true method UICC_APPS timeout 240 >/dev/null # ripristino
fi

if [ $WITH_DOZE -eq 1 ] && [ -n "$KEY" ]; then
  info "Ciclo pianificato con schermo spento e Doze profondo forzato"
  dbg set_cycle keys "$KEY" hold 1 timeout 240 >/dev/null
  dbg reset_state >/dev/null
  before_id=$(dbg cycle_state | grep -oE "id=[0-9a-z]+" | head -1)
  r=$(dbg schedule minutes 3); echo "     pianificazione: $r"
  sh_ input keyevent 223 >/dev/null            # schermo spento
  sh_ dumpsys battery unplug >/dev/null
  sh_ dumpsys deviceidle enable >/dev/null
  sh_ dumpsys deviceidle force-idle deep | tail -1
  echo "     stato Doze: $(sh_ dumpsys deviceidle get deep)"
  t=0; r=""
  while [ $t -lt 1200 ]; do
    r=$(DBG_TIMEOUT=120 dbg cycle_state)
    rid=$(echo "$r" | grep -oE "id=[0-9a-z]+" | head -1)
    [[ "$r" == finished=true* && "$r" == *"trigger=pianificato"* && "$rid" != "$before_id" ]] && break
    sleep 30; t=$((t+30))
  done
  echo "     $r"
  alarm=$($ADB shell run-as $PKG cat /data/user_de/0/$PKG/files/events.jsonl 2>/dev/null | grep -c 'Allarme ricevuto')
  sh_ dumpsys deviceidle unforce >/dev/null; sh_ dumpsys battery reset >/dev/null; sh_ input keyevent 224 >/dev/null
  [ "${alarm:-0}" -ge 1 ] && pass "allarme esatto consegnato in Doze" || fail "allarme in Doze" "nessun evento alarm"
  [[ "$r" == *"trigger=pianificato"* ]] && pass "ciclo pianificato avviato in Doze (servizio in primo piano da allarme)" || fail "ciclo in Doze" "$r"
  [[ "$r" == *"trigger=pianificato"* ]] && cycle_result "ciclo pianificato in Doze" "$r"
  DBG_TIMEOUT=240 dbg toggle key "$KEY" enable true method UICC_APPS timeout 240 >/dev/null
fi

if [ $WITH_REBOOT -eq 1 ]; then
  info "Riavvio"
  $ADB reboot; sleep 20; wait_boot; sleep 30
  boot=$($ADB shell run-as $PKG cat /data/user_de/0/$PKG/files/events.jsonl 2>/dev/null | grep -c '"type":"boot"')
  [ "${boot:-0}" -ge 1 ] && pass "eventi di avvio registrati ($boot)" || fail "eventi di avvio" "nessuno"
  st=$(dbg status); echo "     $st"
  [[ "$st" == engine=NOT_RUNNING* ]] && pass "Shizuku non attivo dopo il riavvio: rilevato" || echo "     (stato motore: $st)"
fi

echo
echo "================ RISULTATI ================"
printf '%s\n' "${RESULTS[@]}"
echo "PASS: $(printf '%s\n' "${RESULTS[@]}" | grep -c '^PASS')  FAIL: $(printf '%s\n' "${RESULTS[@]}" | grep -c '^FAIL')"
