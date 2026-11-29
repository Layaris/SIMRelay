# Configurazione iniziale via ADB. Vedi setup.sh per i dettagli.
# Uso: .\scripts\adb\setup.ps1 [-Apk percorso.apk] [-StartShizuku] [-ShizukuAutostart]
param([string]$Apk = '', [switch]$StartShizuku, [switch]$ShizukuAutostart)
. "$PSScriptRoot\_common.ps1"
Require-Device

$default = Join-Path $PSScriptRoot '..\..\poc\build\outputs\apk\debug\poc-debug.apk'
if (-not $Apk -and (Test-Path $default)) { $Apk = $default }
if ($Apk) { Write-Host "==> Installazione $Apk"; adb install -r -g $Apk }

Write-Host '==> Permessi runtime'
foreach ($p in 'android.permission.READ_PHONE_STATE','android.permission.RECEIVE_SMS','android.permission.POST_NOTIFICATIONS') {
    Sh "pm grant $Pkg $p" | Out-Null; Write-Host "  $p"
}
Sh "appops set $Pkg ACCESS_RESTRICTED_SETTINGS allow" | Out-Null
Write-Host '==> Allarmi esatti e batteria'
Sh "appops set $Pkg SCHEDULE_EXACT_ALARM allow" | Out-Null
Sh "dumpsys deviceidle whitelist +$Pkg" | Out-Null
Sh "appops set $Pkg RUN_ANY_IN_BACKGROUND allow" | Out-Null
Write-Host '  NOTA Samsung: Impostazioni > Batteria > Limiti utilizzo in background > app MAI in sospensione.'

if ($ShizukuAutostart) {
    Sh "pm grant $ShizukuPkg android.permission.WRITE_SECURE_SETTINGS" | Out-Null
    Write-Host '==> WRITE_SECURE_SETTINGS concesso a Shizuku (avvio automatico)'
}
if ($StartShizuku) {
    $apkPath = ((Sh "pm path $ShizukuPkg") -split "`n" | Select-Object -First 1) -replace '^package:', ''
    if (-not $apkPath) { throw 'Shizuku non installato' }
    $dir = $apkPath.Substring(0, $apkPath.LastIndexOf('/'))
    $lib = ((Sh "ls $dir/lib/*/libshizuku.so 2>/dev/null") -split "`n" | Select-Object -First 1).Trim()
    if ($lib) { Sh $lib } else { Sh "sh /storage/emulated/0/Android/data/$ShizukuPkg/start.sh" }
}
Write-Host "`nFatto. Apri SIM Relay PoC > Dispositivo e concedi il permesso Shizuku all'app."
