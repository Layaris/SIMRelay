#!/usr/bin/env bash
# Configurazione iniziale via ADB (da eseguire una volta, telefono collegato).
#
# Uso:
#   scripts/adb/setup.sh [percorso.apk] [--start-shizuku] [--shizuku-autostart]
#
# Cosa fa:
#   1. installa l'APK della PoC (se fornito o se esiste la build debug);
#   2. concede i permessi runtime (telefono, SMS, notifiche) e sblocca le "impostazioni con restrizioni";
#   3. consente gli allarmi esatti ed esclude l'app dall'ottimizzazione batteria;
#   4. --start-shizuku: avvia il server Shizuku via ADB;
#   5. --shizuku-autostart: concede WRITE_SECURE_SETTINGS a Shizuku, necessario al suo avvio
#      automatico senza root dopo il riavvio (Shizuku 13.6+, Android 13+, Wi-Fi attendibile).
#
# Non cancella dati, non tocca profili eSIM, non modifica configurazioni operatore.
source "$(dirname "$0")/_common.sh"
require_device

APK=""; START_SHIZUKU=0; AUTOSTART=0
for a in "$@"; do
  case "$a" in
    --start-shizuku) START_SHIZUKU=1 ;;
    --shizuku-autostart) AUTOSTART=1 ;;
    *.apk) APK="$a" ;;
    *) die "argomento sconosciuto: $a" ;;
  esac
done
DEFAULT_APK="$(dirname "$0")/../../poc/build/outputs/apk/debug/poc-debug.apk"
[ -z "$APK" ] && [ -f "$DEFAULT_APK" ] && APK="$DEFAULT_APK"

if [ -n "$APK" ]; then
  echo "==> Installazione $APK"
  adb install -r -g "$APK"
fi

echo "==> Permessi runtime"
for p in android.permission.READ_PHONE_STATE android.permission.RECEIVE_SMS android.permission.POST_NOTIFICATIONS; do
  sh_ pm grant "$PKG" "$p" && echo "  $p concesso" || echo "  $p: non concesso (vedi messaggio)"
done
# Android 13+/15+: sblocca le impostazioni con restrizioni per app non installate da store
sh_ appops set "$PKG" ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1 && echo "  impostazioni con restrizioni: consentite" || true

echo "==> Allarmi esatti e batteria"
sh_ appops set "$PKG" SCHEDULE_EXACT_ALARM allow && echo "  SCHEDULE_EXACT_ALARM: allow"
sh_ dumpsys deviceidle whitelist +"$PKG" | head -1
sh_ appops set "$PKG" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true
echo "  NOTA Samsung: verifica anche Impostazioni → Batteria → Limiti utilizzo in background → app MAI in sospensione."

if [ "$AUTOSTART" -eq 1 ]; then
  echo "==> Shizuku: WRITE_SECURE_SETTINGS per avvio automatico"
  sh_ pm grant "$SHIZUKU_PKG" android.permission.WRITE_SECURE_SETTINGS && echo "  concesso a Shizuku"
fi

if [ "$START_SHIZUKU" -eq 1 ]; then
  echo "==> Avvio Shizuku"
  APKPATH=$(sh_ pm path "$SHIZUKU_PKG" | head -1 | sed 's/^package://')
  [ -n "$APKPATH" ] || die "Shizuku non installato"
  DIR=$(dirname "$APKPATH")
  LIB=$(sh_ "ls $DIR/lib/*/libshizuku.so 2>/dev/null" | head -1)
  if [ -n "$LIB" ]; then
    sh_ "$LIB"
  else
    sh_ sh /storage/emulated/0/Android/data/$SHIZUKU_PKG/start.sh
  fi
fi

echo
echo "Fatto. Apri SIM Relay PoC → Dispositivo e concedi il permesso Shizuku all'app."
