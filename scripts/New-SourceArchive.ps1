# PowerShell 7. Only include source inputs and checked-in build tooling.
[CmdletBinding()]
param([Parameter(Mandatory)][string]$Destination)
$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$archive = [IO.Path]::GetFullPath($Destination)
if ([IO.Path]::GetExtension($archive) -ine '.zip') { throw 'Expected a .zip output.' }
if (Test-Path -LiteralPath $archive) { throw 'Please use a new destination.' }
$fixed = @(
    '.gitignore','README.md','THIRD_PARTY_NOTICES.md',
    'settings.gradle','build.gradle','gradle.properties','app/build.gradle',
    'gradlew','gradlew.bat','gradle/wrapper/gradle-wrapper.jar','gradle/wrapper/gradle-wrapper.properties',
    'scripts/Verify-Apk.ps1','scripts/New-SourceArchive.ps1','scripts/Test-ColdLaunch.ps1',
    'docs/安装与手机验收.md','docs/验证记录.md',
    'LICENSES/AGPL-3.0.txt','LICENSES/Apache-2.0.txt','LICENSES/DeepSeek-MIT.txt'
)
$inputs = @($fixed)
foreach ($flavor in @('main','debug','test')) {
    $src = Join-Path $root "app/src/$flavor"
    foreach ($item in (Get-ChildItem -LiteralPath $src -File -Recurse -Force)) {
        if ($item.LinkType -or $item.Extension -notin @('.xml','.kt')) { throw "Unexpected source file $item" }
        $inputs += [IO.Path]::GetRelativePath($root,$item.FullName).Replace('\','/')
    }
}
$manifest = @{}
foreach ($rel in $inputs) {
    $item = Get-Item -LiteralPath (Join-Path $root $rel) -Force
    if ($item.LinkType -or $item.PSIsContainer -or $rel -match '(^|/)\.\.(/|$)|:|\\') { throw "Invalid input $rel" }
    $parent = $item.Directory
    while ($parent -and $parent.FullName -ne $root) {
        if ($parent.LinkType) { throw "Refusing linked directory $parent" }
        $parent = $parent.Parent
    }
    if (!$parent) { throw "Outside project $rel" }
    $path = "Roost-Android/$rel"
    if ($manifest.ContainsKey($path)) { throw "Duplicate input $path" }
    $manifest[$path] = (Get-FileHash -Algorithm SHA256 -LiteralPath $item.FullName).Hash
}
if ($manifest.Count -lt 20) { throw 'Incomplete input.' }
$writer = [IO.Compression.ZipFile]::Open($archive, [IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($rel in ($inputs | Sort-Object)) {
        $entry = [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($writer, (Join-Path $root $rel),
            "Roost-Android/$rel", [IO.Compression.CompressionLevel]::Optimal)
        if ($rel -ceq 'gradlew') { $entry.ExternalAttributes = 0x81ed0000 }
    }
} finally { $writer.Dispose() }
$zip = [IO.Compression.ZipFile]::OpenRead($archive)
try {
    if ($zip.Entries.Count -ne $manifest.Count) { throw 'ZIP file count differs from source.' }
    $matched = @{}
    foreach ($entry in $zip.Entries) {
        $path = $entry.FullName
        if (!$manifest.ContainsKey($path) -or $matched.ContainsKey($path) -or
            $path -match '(^|/)(\.signing|\.cache|\.checks|\.gradle|\.tools|build|local\.properties)(/|$)|\.(dpapi|p12|jks|keystore|apk|log)$') {
            throw "Unexpected ZIP file $path"
        }
        $stream = $entry.Open()
        try { $hash = (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash }
        finally { $stream.Dispose() }
        if ($hash -cne $manifest[$path]) { throw "Content mismatch $path" }
        $matched[$path] = $true
    }
} finally { $zip.Dispose() }
[pscustomobject]@{ Archive=$archive; FileCount=$manifest.Count; SHA256=(Get-FileHash -LiteralPath $archive).Hash }
