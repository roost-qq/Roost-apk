# Requires PowerShell 7, JDK and Android SDK Build Tools 36.0.0.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Apk,
    [ValidatePattern('^[A-Fa-f0-9]{64}$')][string]$ExpectedCertificate,
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$ToolsVersion = '36.0.0'
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/PluginManifest.ps1"
function Confirm-LoadAlignment([byte[]]$bytes) {
    if ([BitConverter]::ToUInt32($bytes, 0) -ne 0x464c457f -or $bytes[5] -ne 1) {throw 'Not a little-endian ELF binary.'}
    $wide = $bytes[4] -eq 2
    $start = if ($wide) {[BitConverter]::ToUInt64($bytes, 32)} else {[BitConverter]::ToUInt32($bytes, 28)}
    $offset = if ($wide) {54} else {42}
    $size = [BitConverter]::ToUInt16($bytes, $offset)
    $count = [BitConverter]::ToUInt16($bytes, $offset + 2)
    $loaded = 0
    for ($i=0; $i -lt $count; $i++) {
        $entry = [int]($start + $i * $size)
        if ([BitConverter]::ToUInt32($bytes, $entry) -ne 1) {continue}
        $loaded++
        $align = if ($wide) {[BitConverter]::ToUInt64($bytes, $entry + 48)} else {[BitConverter]::ToUInt32($bytes, $entry + 28)}
        if ($align -lt 16384) {throw 'ELF load segment is not 16 KiB compatible.'}
    }
    if (!$loaded) {throw 'Missing ELF load segment.'}
}
$path = (Get-Item -LiteralPath $Apk -ErrorAction Stop).FullName
if (!$Sdk) { throw 'Specify -Sdk or ANDROID_HOME.' }
$tools = Join-Path $Sdk "build-tools/$ToolsVersion"
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java.exe' }

$badging = & "$tools/aapt2.exe" dump badging $path
if ($LASTEXITCODE) { throw 'Cannot inspect the APK manifest.' }
$requirements = @(
    "^package: name='io\.github\.roostqq\.mobile' versionCode='9' versionName='0\.1\.0-alpha\.9'",
    "^minSdkVersion:'29'",
    "^targetSdkVersion:'37'",
    "^application-label:'Roost'",
    "^launchable-activity: name='io\.github\.roostqq\.mobile\.MainActivity'"
)
foreach ($item in $requirements) {
    if (!($badging -match $item)) { throw "Missing expected release metadata $item" }
}
if ($badging -match 'application-debuggable|application-testOnly|Roost Lab|\.mobile\.lab') {
    throw 'Expected a production APK without debug flags.'
}
$expected = @('INTERNET','ACCESS_NETWORK_STATE','ACCESS_LOCAL_NETWORK','CAMERA','POST_NOTIFICATIONS','FOREGROUND_SERVICE',
    'FOREGROUND_SERVICE_SPECIAL_USE','WAKE_LOCK','RECEIVE_BOOT_COMPLETED') | ForEach-Object { "android.permission.$_" }
$actual = $badging | Where-Object { $_ -match "^uses-permission[^:]*: name='([^']+)'" } |
    ForEach-Object { ($_ -split "'")[1] }
if (Compare-Object $expected $actual) { throw 'Unexpected Android permissions.' }

$zip = [System.IO.Compression.ZipFile]::OpenRead($path)
try {
    if ($zip.Entries.FullName -match '\.(p12|dpapi|jks|keystore)$') { throw 'Unexpected private material.' }
    $native = @{
        'lib/arm64-v8a/libquickjs.so' = 'C9F6B81E4A9D8DBA50F379A44862E4FCB429EBD5CFC781361D1D24F562ACE110'
        'lib/armeabi-v7a/libquickjs.so' = '29F93ADF097001D9AB7C7E515F281791AE941CF1DEA265C54298EA6B44806C03'
        'lib/x86/libquickjs.so' = '5EF312C4781D5B3372EABDED4B17C7734B29AE93E3B93875AA6B10EA17F869B7'
        'lib/x86_64/libquickjs.so' = 'C191135B7B18DCB09DDECCFB7E4C5D5A2894012BE4FDB34C48D0E70B613CC316'
    }
    $scripts = Get-PluginManifest
    foreach ($entry in $zip.Entries) {
        $name = $entry.FullName
        if ($name -match '^lib/|\.so$') {
            if ($name -cnotin $native.Keys) {throw "Unexpected ABI or library $name"}
            $stream = $entry.Open()
            $buffer = [IO.MemoryStream]::new()
            try {
                $stream.CopyTo($buffer)
                Confirm-LoadAlignment $buffer.ToArray()
                $buffer.Position = 0
                $hash = (Get-FileHash -InputStream $buffer -Algorithm SHA256).Hash
                if ($hash -cne $native[$name]) {throw "Native library changed $name"}
            } finally { $stream.Dispose(); $buffer.Dispose() }
            $native.Remove($name)
        } elseif ($name -match '^assets/plugins/|\.m?js$') {
            if (!$name.StartsWith('assets/plugins/', [StringComparison]::Ordinal)) {throw "Unexpected script $name"}
            $rel = $name.Substring('assets/plugins/'.Length)
            $stream = $entry.Open()
            try { $hash = (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash }
            finally { $stream.Dispose() }
            if ($scripts[$rel] -cne $hash -or !$scripts.Remove($rel)) {throw "Plugin mismatch $rel"}
        }
    }
    if ($native.Count -or $scripts.Count) {throw 'Missing native library or plugin assets.'}
    foreach ($notice in 'AGPL-3.0','Apache-2.0','DeepSeek-MIT','Roost-Personas-MIT','QuickJS-MIT') {
        if (!$zip.GetEntry("assets/$notice.txt")) {throw "Missing license $notice"}
    }
    # aapt2 shortens resource paths. Check the two raw JSON payloads by content.
    $expectedResources = @(
        '48A3CD4FEC216654D846A79F57D6B9342992B85C1130C7EB59194380A8ABDCF1',
        '351B4FB853BBEF7838807FD08F4EFE2D652D6AD2C2E65C14296216E5483C4030'
    )
    $foundResources = @(foreach ($entry in $zip.Entries) {
        if ($entry.FullName -notmatch '^res/.+\.json$') { continue }
        $stream = $entry.Open()
        try { (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash }
        finally { $stream.Dispose() }
    })
    if (Compare-Object $expectedResources $foundResources) { throw 'Unexpected persona resources.' }
    $dex = @($zip.Entries | Where-Object { $_.FullName -match '^classes[0-9]*\.dex$' })
    if (!$dex.Count) { throw 'DEX missing.' }
    foreach ($entry in $dex) {
        $reader = [System.IO.StreamReader]::new($entry.Open(), [Text.Encoding]::Latin1)
        try {
            if ($reader.ReadToEnd() -cmatch 'RoostIsolatedLab|io/github/roostqq/mobile/LabApp|io.github.roostqq.mobile.lab;') {
                throw 'The APK contains the simulated gateway.'
            }
        } finally { $reader.Dispose() }
    }
} finally { $zip.Dispose() }

& "$tools/zipalign.exe" -c -P 16 4 $path
if ($LASTEXITCODE) { throw 'Alignment check failed.' }
$result = & $java -jar "$tools/lib/apksigner.jar" verify --verbose --print-certs --min-sdk-version 29 $path
if ($LASTEXITCODE) { throw 'APK signature invalid.' }
$signer = @($result | Where-Object { $_ -match '^Signer #\d+ certificate SHA-256 digest:' })
if ($signer.Count -ne 1 -or !($result -match '^Verified using v[23] .*: true$')) {
    throw 'Expected one signer and APK signature scheme v2 or newer.'
}
$digest = ($signer[0] -split ': ')[-1].Trim()
if ($ExpectedCertificate -and $digest -ine $ExpectedCertificate) { throw 'Unexpected signing certificate.' }
[pscustomobject]@{
    File = [IO.Path]::GetFileName($path)
    Bytes = (Get-Item -LiteralPath $path).Length
    ZipAligned = $true
    QuickJS = '1.1.4, four verified ABIs, ELF alignment >= 16 KiB'
    PluginFiles = 16
    MinApi = 29
    TargetApi = 37
    Schemes = ($result -match '^Verified using v[23].*: true$') -join ', '
    SignerSHA256 = $digest
    SHA256 = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
}
