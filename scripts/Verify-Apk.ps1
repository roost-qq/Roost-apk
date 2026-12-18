# Requires PowerShell 7, JDK and Android SDK Build Tools 36.0.0.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Apk,
    [ValidatePattern('^[A-Fa-f0-9]{64}$')][string]$ExpectedCertificate,
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$ToolsVersion = '36.0.0'
)
$ErrorActionPreference = 'Stop'
$path = (Get-Item -LiteralPath $Apk -ErrorAction Stop).FullName
if (!$Sdk) { throw 'Specify -Sdk or ANDROID_HOME.' }
$tools = Join-Path $Sdk "build-tools/$ToolsVersion"
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java.exe' }

$badging = & "$tools/aapt2.exe" dump badging $path
if ($LASTEXITCODE) { throw 'Cannot inspect the APK manifest.' }
$requirements = @(
    "^package: name='io\.github\.roostqq\.mobile' versionCode='2' versionName='0\.1\.0-alpha\.2'",
    "^minSdkVersion:'29'",
    "^targetSdkVersion:'37'",
    "^application-label:'Roost'",
    "^launchable-activity: name='io\.github\.roostqq\.mobile\.MainActivity'"
)
foreach ($item in $requirements) {
    if (!($badging -match $item)) { throw "Missing expected release metadata $item" }
}
if ($badging -match 'application-debuggable|application-testOnly|native-code:|Roost Lab|\.mobile\.lab') {
    throw 'Expected a production APK without debug flags or ABI limits.'
}
$expected = @('INTERNET','ACCESS_NETWORK_STATE','POST_NOTIFICATIONS','FOREGROUND_SERVICE',
    'FOREGROUND_SERVICE_SPECIAL_USE','WAKE_LOCK') | ForEach-Object { "android.permission.$_" }
$actual = $badging | Where-Object { $_ -match "^uses-permission[^:]*: name='([^']+)'" } |
    ForEach-Object { ($_ -split "'")[1] }
if (Compare-Object $expected $actual) { throw 'Unexpected Android permissions.' }

$zip = [System.IO.Compression.ZipFile]::OpenRead($path)
try {
    if ($zip.Entries.FullName -match '(^lib/|\.so$|\.p12$|\.dpapi$|\.jks$|\.keystore$)') {
        throw 'Unexpected native library or private material.'
    }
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
    MinApi = 29
    TargetApi = 37
    Schemes = ($result -match '^Verified using v[23].*: true$') -join ', '
    SignerSHA256 = $digest
    SHA256 = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
}
