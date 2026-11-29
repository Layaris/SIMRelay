# Funzioni comuni agli script ADB di SIM Relay (Windows PowerShell 5+ / PowerShell 7).
$ErrorActionPreference = 'Stop'
$Pkg = if ($env:SIMRELAY_PKG) { $env:SIMRELAY_PKG } else { 'com.simrelay.poc' }
$ShizukuPkg = 'moe.shizuku.privileged.api'

function Require-Device {
    if (-not (Get-Command adb -ErrorAction SilentlyContinue)) {
        throw 'adb non trovato. Installa Android Platform Tools e aggiungilo al PATH.'
    }
    $devices = (adb devices) | Select-Object -Skip 1 | Where-Object { $_ -match "`tdevice$" }
    if (@($devices).Count -lt 1) { throw 'Nessun dispositivo autorizzato (abilita Debug USB e accetta la chiave RSA).' }
    if (@($devices).Count -gt 1) { throw 'Più dispositivi collegati: imposta $env:ANDROID_SERIAL.' }
}

function Sh([string]$cmd) { (adb shell $cmd 2>&1) -join "`n" }

# Maschera sequenze di 7+ cifre (ICCID, IMSI, IMEI, numeri).
function Sanitize([string]$text) { [regex]::Replace($text, '(\d{2})\d{3,}(\d{2})', '$1•••$2') }
