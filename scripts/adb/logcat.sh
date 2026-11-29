#!/usr/bin/env bash
# Log in tempo reale della PoC + eventi di sistema utili (sanitizzati).
source "$(dirname "$0")/_common.sh"
require_device
adb logcat -v time SimRelayPoC:I ShizukuService:I EuiccController:I SubscriptionManagerService:I \
  ActivityManager:W AlarmManager:W '*:S' | sanitize
