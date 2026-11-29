#!/usr/bin/env bash
# Forza il Doze profondo per verificare che il ciclo pianificato parta comunque.
#
# Uso:
#   1. Nell'app: Test → "Tra 15 min (Doze)" (oppure "Tra 2 min").
#   2. Spegni lo schermo.
#   3. scripts/adb/doze-test.sh enter      → batteria "scollegata" + Doze profondo forzato
#   4. Attendi l'orario pianificato, poi:   scripts/adb/doze-test.sh status
#   5. scripts/adb/doze-test.sh exit       → ripristina lo stato normale
#
# Con il telefono collegato via USB il sistema considera la batteria in carica: per questo
# lo script simula lo scollegamento. Ripristina SEMPRE con "exit".
source "$(dirname "$0")/_common.sh"
require_device

case "${1:-status}" in
  enter)
    sh_ dumpsys battery unplug
    sh_ dumpsys deviceidle enable
    sh_ dumpsys deviceidle force-idle deep
    echo "Doze forzato. Stato: $(sh_ dumpsys deviceidle get deep)"
    ;;
  status)
    echo "deep: $(sh_ dumpsys deviceidle get deep)  light: $(sh_ dumpsys deviceidle get light)"
    echo "allarmi pendenti dell'app:"
    sh_ dumpsys alarm | grep -A3 "$PKG" | head -40 || true
    echo "ultimi log app:"
    adb logcat -d -s SimRelayPoC | tail -30 | sanitize
    ;;
  exit)
    sh_ dumpsys deviceidle unforce
    sh_ dumpsys battery reset
    echo "Stato normale ripristinato."
    ;;
  *) die "uso: $0 enter|status|exit" ;;
esac
