# PowerShell 7. Run only on a dedicated Roost SDK emulator with the requested APK already installed.
# Each launch terminates the emulator's app process. It never erases the app data or grants permissions.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]{4,5}$')][string]$Serial,
    [Parameter(Mandatory)][string]$Apk,
    [ValidateRange(1,10)][int]$Runs = 3,
    [ValidateSet('Wizard','Home')][string]$Page = 'Wizard',
    [ValidateRange(1024,65535)][int]$AdbPort = 5068,
    [string]$Sdk = $env:ANDROID_HOME
)
$ErrorActionPreference = 'Stop'
$packageName = 'io.github.roostqq.mobile'
$adb = Join-Path $Sdk 'platform-tools/adb.exe'
$apkHash = (Get-FileHash -LiteralPath $Apk -Algorithm SHA256).Hash.ToLowerInvariant()
$adbFlags = @('-P',"$AdbPort",'-s',$Serial)

function Invoke-RoostEmulator {
    $lines = & $adb @adbFlags @args
    if ($LASTEXITCODE) { throw "ADB failed on $Serial with exit code $LASTEXITCODE" }
    $lines
}

function Get-RoostPid {
    $p = & $adb @adbFlags shell pidof $packageName
    if ($LASTEXITCODE -eq 1) { return '' }
    if ($LASTEXITCODE) { throw 'Process check failed.' }
    return "$p".Trim()
}

function Test-RoostSurface {
    # Check actual user-visible controls. Never print the hierarchy or record field contents.
    $dump = (Invoke-RoostEmulator exec-out uiautomator dump /dev/tty) -join ''
    $start = $dump.IndexOf('<hierarchy')
    $end = $dump.LastIndexOf('</hierarchy>')
    if ($start -lt 0 -or $end -le $start) { return $false }
    [xml]$ui = $dump.Substring($start,$end-$start+'</hierarchy>'.Length)
    $labels = @($ui.SelectNodes('//node[@package="io.github.roostqq.mobile" and @password="false"]') |
        ForEach-Object { $_.text })
    if ($Page -eq 'Wizard') {
        return ('配置向导' -in $labels -and 'AppID' -in $labels -and '验证并继续' -in $labels)
    }
    return ('工作台' -in $labels -and '会话' -in $labels -and '插件' -in $labels -and
        '设置' -in $labels -and '手机独立版' -in $labels)
}

$api = (Invoke-RoostEmulator shell getprop ro.build.version.sdk).Trim()
$avd = Invoke-RoostEmulator emu avd name | Select-Object -First 1
if ($api -notmatch '^\d{2}$' -or $avd -cne "Roost$api" -or
    (Invoke-RoostEmulator shell getprop sys.boot_completed).Trim() -ne '1') {
    throw 'Use a fully booted test emulator named Roost followed by the Android API number.'
}
$location = (Invoke-RoostEmulator shell pm path $packageName).Trim() -replace '^package:', ''
if ($location -notmatch '^/data/app/[-A-Za-z0-9=._~/]+/base\.apk$') { throw 'Unexpected installation path.' }
$actualHash = ((Invoke-RoostEmulator shell toybox sha256sum $location) -split '\s+')[0]
if ($actualHash -ine $apkHash) { throw 'Installed APK differs from supplied APK.' }

$report = @()
for ($round = 1; $round -le $Runs; $round++) {
    $previous = Get-RoostPid
    $begin = (Invoke-RoostEmulator shell date '+%s').Trim()
    if ($begin -notmatch '^\d+$') { throw 'Device clock unavailable.' }
    # A launcher can report success even when onCreate immediately crashes.
    # Avoid "-W" because some Android 11 builds keep waiting after such a crash.
    Invoke-RoostEmulator shell am start -S -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$packageName/.MainActivity" | Out-Null
    Start-Sleep -Milliseconds 2500
    $screen = $false
    for ($probe = 0; $probe -lt 4; $probe++) {
        if ((Get-RoostPid) -and (Test-RoostSurface)) { $screen=$true; break }
        Start-Sleep -Milliseconds 600
    }
    $appPid = Get-RoostPid
    $front = Invoke-RoostEmulator shell dumpsys activity activities
    $activity = [bool]($front -match '(mResumedActivity|topResumedActivity|ResumedActivity|mFocusedActivity|Resumed:).*io[.]github[.]roostqq[.]mobile/')
    $events = Invoke-RoostEmulator logcat -d -b crash -t "$begin.000" -s AndroidRuntime:E
    $crashed = [bool]($events -match 'Process: io[.]github[.]roostqq[.]mobile,')
    $fresh = [bool]($appPid -match '^\d+$' -and $appPid -ne $previous)
    $ok = $fresh -and $screen -and $activity -and !$crashed
    $report += [pscustomobject]@{
        api = [int]$api
        round = $round
        sha256 = $apkHash
        at = Get-Date -Format o
        pid = $appPid
        fresh = $fresh
        foreground = $activity
        page = $Page
        visible = $screen
        fatal = $crashed
        pass = $ok
    }
    if (!$ok) {
        throw "Cold launch failed API=$api round=$round newProcess=$fresh foreground=$activity $Page=$screen crash=$crashed"
    }
}
$report
