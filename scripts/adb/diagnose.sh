#!/usr/bin/env bash
# Diagnostica di SOLA LETTURA del dispositivo per SIM Relay.
# Uso: scripts/adb/diagnose.sh [file_output]
# Non modifica nulla sul telefono. L'output è sanitizzato (ICCID/IMSI/IMEI/numeri mascherati).
source "$(dirname "$0")/_common.sh"
require_device
OUT="${1:-simrelay-diag-$(date +%Y%m%d-%H%M%S).txt}"

{
  echo "# SIM Relay — diagnostica ADB ($(date -Iseconds))"
  echo
  echo "## Dispositivo"
  for p in ro.product.model ro.product.device ro.build.version.release ro.build.version.sdk \
           ro.build.version.oneui ro.build.display.id ro.build.version.security_patch \
           ro.csc.sales_code gsm.version.baseband persist.radio.multisim.config \
           telephony.active_modems.max_count ro.boot.verifiedbootstate ro.boot.warranty_bit; do
    printf '%-40s %s\n' "$p" "$(sh_ getprop "$p")"
  done
  ONEUI=$(sh_ getprop ro.build.version.oneui)
  if [[ "$ONEUI" =~ ^[0-9]+$ ]]; then echo "One UI decodificata: $((ONEUI/10000)).$(((ONEUI%10000)/100))"; fi
  echo
  echo "## Permessi dell'utente shell rilevanti (granted=true atteso)"
  sh_ dumpsys package com.android.shell | grep -E "MODIFY_PHONE_STATE|READ_PRIVILEGED_PHONE_STATE|WRITE_EMBEDDED_SUBSCRIPTIONS|WRITE_SECURE_SETTINGS|NETWORK_SETTINGS" | sort -u || true
  echo
  echo "## Servizi di telefonia registrati"
  sh_ service list | grep -iE "isub|phone|econtroller|euicc|telephony|carrier|sem.*(tel|sim|phone)|sim" || true
  echo
  echo "## Shizuku"
  if sh_ pm list packages "$SHIZUKU_PKG" | grep -q "$SHIZUKU_PKG"; then
    sh_ dumpsys package "$SHIZUKU_PKG" | grep -E "versionName|WRITE_SECURE_SETTINGS" | sort -u
    echo "processo server: $(sh_ 'ps -A -o USER,PID,NAME | grep -i shizuku_server' || echo 'non in esecuzione')"
  else
    echo "Shizuku NON installato"
  fi
  echo
  echo "## App SIM Relay ($PKG)"
  if sh_ pm list packages "$PKG" | grep -q "$PKG"; then
    sh_ dumpsys package "$PKG" | grep -E "versionName|READ_PHONE_STATE|RECEIVE_SMS|POST_NOTIFICATIONS|SCHEDULE_EXACT_ALARM" | sort -u
    echo "standby bucket: $(sh_ am get-standby-bucket "$PKG")"
    echo "appops:"; sh_ cmd appops get "$PKG" | grep -iE "SCHEDULE_EXACT_ALARM|RUN_ANY_IN_BACKGROUND|RECEIVE_SMS|RESTRICTED" || true
    echo "whitelist batteria: $(sh_ dumpsys deviceidle whitelist | grep "$PKG" || echo 'no')"
  else
    echo "App non installata"
  fi
  echo
  echo "## Stato Doze / batteria"
  echo "deep: $(sh_ dumpsys deviceidle get deep)  light: $(sh_ dumpsys deviceidle get light)"
  sh_ dumpsys battery | grep -E "level|AC powered|USB powered|status" || true
  echo "modalità aereo: $(sh_ settings get global airplane_mode_on)"
  echo
  echo "## Impostazioni legate alle SIM"
  for ns in global system secure; do
    echo "-- $ns"; sh_ settings list "$ns" | grep -iE "sim|phone[0-9]|uicc|multi_?sim|esim|euicc|subscription|dual|slot|airplane" || true
  done
  echo
  echo "## Proprietà telefonia"
  sh_ getprop | grep -iE "gsm\.sim|gsm\.operator|ril\.|multisim|dsds|esim|euicc" || true
  echo
  echo "## cmd phone help (sottocomandi disponibili)"
  sh_ cmd phone help | head -120 || true
  echo
  echo "## dumpsys isub (estratto)"
  sh_ dumpsys isub | head -200 || true
} | sanitize > "$OUT"

echo "Diagnostica salvata in: $OUT"
echo "Controlla il file prima di condividerlo: la sanitizzazione automatica non è garantita al 100%."
