# SHA-256 for every APK plugin module, including the Android-only adapters.
function Get-PluginManifest {
    $manifest = [Collections.Generic.Dictionary[string,string]]::new([StringComparer]::Ordinal)
    foreach ($line in Get-Content -LiteralPath "$PSScriptRoot/plugins.sha256") {
        if ($line -cnotmatch '^([A-F0-9]{64})  ((?:official|mobile)/(?:[a-z-]+/)*[a-z-]+\.m?js)$') {
            throw "Invalid plugin manifest row $line"
        }
        $manifest.Add($Matches[2],$Matches[1])
    }
    if ($manifest.Count -ne 16 -or @($manifest.Keys -cmatch '^official/').Count -ne 11) {
        throw 'Incomplete plugin manifest.'
    }
    return $manifest
}
