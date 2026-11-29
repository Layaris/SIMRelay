# Collaudo delle chiamate privilegiate SENZA Shizuku (servizio eseguito da shell ADB, uid 2000).
# Uso: .\gradlew :poc:assembleE2e ; .\scripts\e2e\cli-e2e.ps1 [-Apk poc-e2e.apk] [-SkipInstall] [-NoToggle] [-Power]
# ATTENZIONE: il test di spegnimento interrompe temporaneamente la prima SIM; il test aereo tutte le linee.
param([string]$Apk = 'poc\build\outputs\apk\e2e\poc-e2e.apk', [switch]$SkipInstall, [switch]$NoToggle, [switch]$Power)
$ErrorActionPreference = 'Continue'
Set-Location (Join-Path $PSScriptRoot '..\..')
$Pkg = 'com.simrelay.poc'
$Results = New-Object System.Collections.Generic.List[string]
function Pass($m) { $Results.Add("PASS  $m"); Write-Host "  OK   $m" -ForegroundColor Green }
function Fail($m, $why) { $Results.Add("FAIL  $m - $why"); Write-Host "  KO   $m - $why" -ForegroundColor Red }
function Note($m) { $Results.Add("INFO  $m"); Write-Host "  INFO $m" -ForegroundColor Yellow }
function Sh([string]$c) { ((adb shell $c 2>&1) -join "`n").Replace("`r", '') }
function Cli([string]$a) { Sh "CLASSPATH=$script:ApkPath app_process /system/bin com.simrelay.poc.debug.PrivilegedCli $a" }
function Line([string]$out, [string]$label) {
    $m = ($out -split "`n") | Where-Object { $_ -like "CLI|$label|*" } | Select-Object -First 1
    if ($m) { return $m.Substring(("CLI|$label|").Length) } else { return '' }
}

Write-Host '==> Attesa dispositivo'
adb wait-for-device
while ((Sh 'getprop sys.boot_completed').Trim() -ne '1') { Start-Sleep 5 }
Write-Host "==> $(Sh 'getprop ro.product.model') - Android $(Sh 'getprop ro.build.version.release')"
if (-not $SkipInstall) {
    adb install -r -g $Apk | Out-Null
    if ($LASTEXITCODE -eq 0) { Pass 'installazione PoC (build di collaudo)' } else { Fail 'installazione' $Apk; exit 1 }
}
$script:ApkPath = ((Sh "pm path $Pkg") -split "`n")[0] -replace '^package:', ''

Write-Host '==> Fotografia dello stato'
$snap = Cli 'snapshot'
$id = Line $snap 'identity'
if ($id -like '*"uid":2000*') { Pass 'identità shell (uid 2000)' } else { Fail 'identità shell' $id }
$subs = Line $snap 'subs'
if ($subs -like '*"ok":true*') { Pass 'ISub: elenco subscription' } else { Fail 'ISub' $subs }
$subId = if ($subs -match '"subId":(\d+)') { $Matches[1] } else { '' }
$can = Line $snap 'canDisablePhysical'
Note "prima subId=$subId, canDisablePhysicalSubscription=$can"
if ((Line $snap 'ss0') -like '*"serviceState":{*') { Pass 'stato di rete slot 0' } else { Fail 'stato di rete' (Line $snap 'ss0') }

if (-not $NoToggle -and $subId) {
    $methods = @('uicc'); if ($Power) { $methods += 'power' }
    foreach ($m in $methods) {
        Write-Host "==> Spegnimento/accensione SIM: $m"
        $t = Cli "toggle $subId $m 90"
        if ($t -match 'CLI\|off-ok\|') { Pass "spegnimento $m verificato sullo stato reale" }
        else { Note "spegnimento $m non eseguito dal modem (verifica corretta, nessun falso positivo)" }
        if ($t -match 'CLI\|on-ok\|') { Pass "SIM attiva e registrata dopo $m" } else { Fail "riaccensione $m" 'non registrata entro il timeout' }
    }
}

Write-Host '==> Modalità aereo'
$a = Cli 'airplane'
if ($a -match 'CLI\|airplane-on-ok\|') { Pass 'aereo ON: radio spenta' } else { Fail 'aereo ON' 'stato non verificato' }
if ($a -match 'CLI\|airplane-off-ok\|') { Pass 'aereo OFF: SIM registrata' } else { Fail 'aereo OFF' 'stato non verificato' }

Write-Host "`n================ RISULTATI ================"
$Results | ForEach-Object { Write-Host $_ }
Write-Host "PASS: $(($Results | Where-Object { $_ -like 'PASS*' }).Count)  FAIL: $(($Results | Where-Object { $_ -like 'FAIL*' }).Count)  INFO: $(($Results | Where-Object { $_ -like 'INFO*' }).Count)"
