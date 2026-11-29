# Diagnostica di SOLA LETTURA. Uso: .\scripts\adb\diagnose.ps1 [file_output]
param([string]$Out = "simrelay-diag-$(Get-Date -Format yyyyMMdd-HHmmss).txt")
. "$PSScriptRoot\_common.ps1"
Require-Device

$sb = New-Object System.Text.StringBuilder
function Add([string]$s) { [void]$sb.AppendLine($s) }

Add "# SIM Relay — diagnostica ADB ($(Get-Date -Format o))"
Add "`n## Dispositivo"
foreach ($p in 'ro.product.model','ro.product.device','ro.build.version.release','ro.build.version.sdk',
               'ro.build.version.oneui','ro.build.display.id','ro.build.version.security_patch',
               'ro.csc.sales_code','gsm.version.baseband','persist.radio.multisim.config',
               'telephony.active_modems.max_count','ro.boot.warranty_bit') {
    Add ("{0,-40} {1}" -f $p, (Sh "getprop $p").Trim())
}
$oneui = (Sh 'getprop ro.build.version.oneui').Trim()
if ($oneui -match '^\d+$') { $v = [int]$oneui; Add "One UI decodificata: $([math]::Floor($v/10000)).$([math]::Floor(($v%10000)/100))" }
Add "`n## Permessi dell'utente shell (granted=true atteso)"
Add ((Sh 'dumpsys package com.android.shell') -split "`n" | Select-String 'MODIFY_PHONE_STATE|READ_PRIVILEGED_PHONE_STATE|WRITE_EMBEDDED_SUBSCRIPTIONS|WRITE_SECURE_SETTINGS' | Sort-Object -Unique | Out-String)
Add "## Servizi di telefonia"
Add ((Sh 'service list') -split "`n" | Select-String -Pattern 'isub|phone|econtroller|euicc|telephony|carrier|sim' | Out-String)
Add "## Shizuku"
Add ((Sh "dumpsys package $ShizukuPkg") -split "`n" | Select-String 'versionName|WRITE_SECURE_SETTINGS' | Out-String)
Add "## App $Pkg"
Add ((Sh "dumpsys package $Pkg") -split "`n" | Select-String 'versionName|READ_PHONE_STATE|RECEIVE_SMS|POST_NOTIFICATIONS|SCHEDULE_EXACT_ALARM' | Out-String)
Add "standby bucket: $(Sh "am get-standby-bucket $Pkg")"
Add "whitelist batteria: $((Sh 'dumpsys deviceidle whitelist') -split "`n" | Select-String $Pkg)"
Add "`n## Doze / batteria"
Add "deep: $(Sh 'dumpsys deviceidle get deep')  aereo: $(Sh 'settings get global airplane_mode_on')"
Add "`n## Impostazioni legate alle SIM"
foreach ($ns in 'global','system','secure') {
    Add "-- $ns"
    Add ((Sh "settings list $ns") -split "`n" | Select-String -Pattern 'sim|phone[0-9]|uicc|multi_?sim|esim|euicc|subscription|dual|slot|airplane' | Out-String)
}
Add "## cmd phone help"
Add (((Sh 'cmd phone help') -split "`n" | Select-Object -First 120) -join "`n")
Add "`n## dumpsys isub (estratto)"
Add (((Sh 'dumpsys isub') -split "`n" | Select-Object -First 200) -join "`n")

Set-Content -Path $Out -Value (Sanitize $sb.ToString()) -Encoding UTF8
Write-Host "Diagnostica salvata in: $Out (controllala prima di condividerla)"
