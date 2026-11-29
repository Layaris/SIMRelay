#!/usr/bin/env bash
# Funzioni comuni agli script ADB di SIM Relay.
set -euo pipefail

PKG="${SIMRELAY_PKG:-com.simrelay.poc}"
SHIZUKU_PKG="moe.shizuku.privileged.api"

die() { echo "ERRORE: $*" >&2; exit 1; }

require_device() {
  command -v adb >/dev/null || die "adb non trovato. Installa Android Platform Tools: https://developer.android.com/tools/releases/platform-tools"
  local n
  n=$(adb devices | awk 'NR>1 && $2=="device"' | wc -l | tr -d ' ')
  [ "$n" -ge 1 ] || die "Nessun dispositivo autorizzato. Collega il telefono, abilita Debug USB e accetta l'impronta RSA."
  [ "$n" -eq 1 ] || die "Più dispositivi collegati: imposta ANDROID_SERIAL=<seriale>."
}

sh_() { adb shell "$@" 2>&1 | tr -d '\r'; }

# Maschera sequenze di 7+ cifre (ICCID, IMSI, IMEI, numeri) lasciando prime/ultime 2.
sanitize() {
  sed -E 's/([0-9]{2})[0-9]{3,}([0-9]{2})/\1•••\2/g'
}
