# Test end-to-end della PoC (build debug) su emulatore o telefono collegato — versione Windows.
# Uso: .\scripts\e2e\run-e2e.ps1 [-ShizukuApk shizuku.apk] [-SkipInstall] [-WithCycle]
# ATTENZIONE: spegne e riaccende temporaneamente la prima SIM e la modalità aereo.
param([string]$ShizukuApk = '', [switch]$SkipInstall, [switch]$WithCycle)
$ErrorActionPreference = 'Continue'
Set-Location (Join-Path $PSScriptRoot '..\..')
$Pkg = 'com.simrelay.poc'; $Shz = 'moe.shizuku.privileged.api'
$Apk = 'poc\build\outputs\apk\debug\poc-debug.apk'
$Results = New-Object System.Collections.Generic.List[string]
function Pass($m) { $Results.Add("PASS  $m"); Write-Host "  OK  $m" -ForegroundColor Green }
function Fail($m, $why) { $Results.Add("FAIL  $m - $why"); Write-Host "  KO  $m - $why" -ForegroundColor Red }
function Sh([string]$c) { ((adb shell $c 2>&1) -join "`n").Replace("`r", '') }

function Dbg([string]$cmd, [hashtable]$extras = @{}, [int]$timeout = 300) {
    adb logcat -c | Out-Null
    $cmdline = "am broadcast -a $Pkg.DEBUG -n $Pkg/.debug.DebugCommandReceiver --es cmd $cmd"
    foreach ($k in $extras.Keys) { $cmdline += " --es $k $($extras[$k])" }
    Sh $cmdline | Out-Null
    $t = 0
    while ($t -lt $timeout) {
        $line = (adb logcat -d -s SimRelayPoC:I 2>$null) | Select-String -Pattern "E2E\|$cmd\|(.*)" | Select-Object -First 1
        if ($line) { return $line.Matches[0].Groups[1].Value.Trim() }
        Start-Sleep 3; $t += 3
    }
    return ''
}

Write-Host '==> Attesa dispositivo'
adb wait-for-device
while ((Sh 'getprop sys.boot_completed').Trim() -ne '1') { Start-Sleep 5 }
Write-Host "==> Dispositivo: $(Sh 'getprop ro.product.model') Android $(Sh 'getprop ro.build.version.release')"

if (-not $SkipInstall) {
    if ($ShizukuApk) { adb install -r $ShizukuApk | Out-Null; Pass 'installazione Shizuku' }
    adb install -r -g $Apk | Out-Null
    if ($LASTEXITCODE -eq 0) { Pass 'installazione PoC' } else { Fail 'installazione PoC' 'adb install'; exit 1 }
}
foreach ($p in 'android.permission.READ_PHONE_STATE','android.permission.RECEIVE_SMS','android.permission.POST_NOTIFICATIONS') { Sh "pm grant $Pkg $p" | Out-Null }
Sh "appops set $Pkg SCHEDULE_EXACT_ALARM allow" | Out-Null
Sh "dumpsys deviceidle whitelist +$Pkg" | Out-Null

Write-Host '==> Avvio Shizuku'
if ((Sh 'ps -A -o NAME') -match '(?m)^shizuku_server') { Write-Host '     già in esecuzione' }
else {
    $dir = ((Sh "pm path $Shz") -split "`n")[0] -replace '^package:', '' -replace '/base.apk$', ''
    $lib = ((Sh "ls $dir/lib/*/libshizuku.so 2>/dev/null") -split "`n")[0].Trim()
    if ($lib) { Sh $lib | Out-Null } else { Fail 'avvio Shizuku' 'libshizuku.so non trovato' }
    Start-Sleep 5
}
Sh "monkey -p $Shz -c android.intent.category.LAUNCHER 1" | Out-Null; Start-Sleep 15
Sh "am start -n $Pkg/.ui.MainActivity" | Out-Null; Start-Sleep 8

Write-Host '==> Stato motore'
$st = ''
for ($i = 0; $i -lt 4; $i++) { $st = Dbg 'status'; if ($st -like 'engine=*') { break } }
Write-Host "     $st"
if ($st -like 'engine=READY*') { Pass 'Shizuku pronto' } else { Fail 'Shizuku pronto' $st }
if ($st -like '*uid=2000*') { Pass 'servizio privilegiato come shell (uid 2000)' } else { Fail 'identità shell' $st }
$key = if ($st -match 'subs=([0-9a-f]{16})') { $Matches[1] } else { '' }

if ($key) {
    foreach ($m in 'UICC_APPS', 'SIM_POWER') {
        $r = Dbg 'toggle' @{ key = $key; enable = 'false'; method = $m; timeout = '120' }
        if ($r -like 'VERIFIED*') { Pass "spegnimento $m verificato" } else { Fail "spegnimento $m" $r }
        $r = Dbg 'toggle' @{ key = $key; enable = 'true'; method = $m; timeout = '240' }
        if ($r -like 'VERIFIED*') { Pass "accensione $m verificata" } else { Fail "accensione $m" $r }
    }
} else { Fail 'SIM rilevata' 'nessuna subscription' }

$r = Dbg 'airplane' @{ enable = 'true' };  if ($r -like '*stato=true*')  { Pass 'aereo ON' }  else { Fail 'aereo ON' $r }
$r = Dbg 'airplane' @{ enable = 'false' }; if ($r -like '*stato=false*') { Pass 'aereo OFF' } else { Fail 'aereo OFF' $r }

if ($WithCycle -and $key) {
    Dbg 'set_cycle' @{ keys = $key; hold = '1'; timeout = '240' } | Out-Null
    Dbg 'run_cycle' | Out-Null
    $t = 0; $r = ''
    while ($t -lt 900) { $r = Dbg 'cycle_state'; if ($r -like 'finished=true*') { break }; Start-Sleep 20; $t += 20 }
    if ($r -like '*tutte le SIM gestite risultano disattivate*') { Pass 'ciclo completo' } else { Fail 'ciclo completo' $r }
    Dbg 'toggle' @{ key = $key; enable = 'true'; method = 'UICC_APPS'; timeout = '240' } | Out-Null
}

Write-Host "`n================ RISULTATI ================"
$Results | ForEach-Object { Write-Host $_ }
Write-Host "PASS: $(($Results | Where-Object { $_ -like 'PASS*' }).Count)  FAIL: $(($Results | Where-Object { $_ -like 'FAIL*' }).Count)"
