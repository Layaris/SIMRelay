# Doze forzato. Uso: .\scripts\adb\doze-test.ps1 enter|status|exit  (vedi doze-test.sh)
param([ValidateSet('enter','status','exit')][string]$Action = 'status')
. "$PSScriptRoot\_common.ps1"
Require-Device
switch ($Action) {
    'enter'  { Sh 'dumpsys battery unplug' | Out-Null; Sh 'dumpsys deviceidle enable' | Out-Null
               Sh 'dumpsys deviceidle force-idle deep' | Out-Null
               Write-Host "Doze forzato: $(Sh 'dumpsys deviceidle get deep')" }
    'status' { Write-Host "deep: $(Sh 'dumpsys deviceidle get deep')"
               Write-Host (Sanitize (((adb logcat -d -s SimRelayPoC) | Select-Object -Last 30) -join "`n")) }
    'exit'   { Sh 'dumpsys deviceidle unforce' | Out-Null; Sh 'dumpsys battery reset' | Out-Null
               Write-Host 'Stato normale ripristinato.' }
}
