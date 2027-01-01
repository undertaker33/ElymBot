[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [string]$Version,
    [Parameter(Mandatory)]
    [string]$SigningPrivateKeyPath,
    [switch]$Offline
)

$ErrorActionPreference = 'Stop'
$readScript = Join-Path $PSScriptRoot 'src/main/resources/heybox/read.js'
$expectedHash = '6AAD3239E0F0FA2091575DC9D7D5BBA68428CAC737BC36DEF90DBFE50B96B3A1'
if (-not (Test-Path -LiteralPath $readScript -PathType Leaf)) {
    throw 'The reviewed Heybox page script is missing or has changed.'
}
$utf8 = [System.Text.UTF8Encoding]::new($false, $true)
$crlf = [string][char]13 + [char]10
$lf = [string][char]10
$scriptText = [System.IO.File]::ReadAllText($readScript, $utf8).Replace($crlf, $lf)
$sha256 = [System.Security.Cryptography.SHA256]::Create()
try {
    $actualHash = [System.Convert]::ToHexString($sha256.ComputeHash($utf8.GetBytes($scriptText)))
} finally {
    $sha256.Dispose()
}
if ($actualHash -cne $expectedHash) { throw 'The reviewed Heybox page script is missing or has changed.' }
$resources = @(
    'heybox/read.js',
    'heybox/ui/values/strings.properties',
    'heybox/ui/values-en/strings.properties'
)
foreach ($resource in $resources) {
    if (-not (Test-Path -LiteralPath (Join-Path $PSScriptRoot "src/main/resources/$resource") -PathType Leaf)) {
        throw "Missing Heybox resource: $resource"
    }
}
. (Join-Path $PSScriptRoot '../../scripts/plugin-package-common.ps1')

$package = @{
    PluginId = 'heybox'
    PublisherId = 'elymbot'
    Version = $Version
    Abis = @('arm64-v8a')
    EntryClass = 'com.elymbot.android.plugins.heybox.HeyboxPluginEntrypoint'
    GradleTask = ':plugins:heybox:packagePluginDex'
    PluginDirectory = $PSScriptRoot
    SigningPrivateKeyPath = $SigningPrivateKeyPath
    Offline = $Offline
}
$output = @(New-ElymBotPluginPackage @package)
$packagePath = [string]$output[-1]
$outer = [System.IO.Compression.ZipFile]::OpenRead($packagePath)
$payloadBytes = [System.IO.MemoryStream]::new()
try {
    $payload = $outer.GetEntry('payload/plugin.jar')
    if ($null -eq $payload -or $payload.Length -gt 128MB) { throw 'Invalid Heybox plugin payload.' }
    $stream = $payload.Open()
    try { $stream.CopyTo($payloadBytes) } finally { $stream.Dispose() }
    $payloadBytes.Position = 0
    $inner = [System.IO.Compression.ZipArchive]::new(
        $payloadBytes, [System.IO.Compression.ZipArchiveMode]::Read, $true
    )
    try {
        foreach ($resource in $resources) {
            $entries = @($inner.Entries | Where-Object { $_.FullName -ceq $resource })
            if ($entries.Count -ne 1) { throw "Missing or duplicate packaged Heybox resource: $resource" }
            $source = Join-Path $PSScriptRoot "src/main/resources/$resource"
            $sourceStream = [System.IO.File]::OpenRead($source)
            $entryStream = $entries[0].Open()
            $digest = [System.Security.Cryptography.SHA256]::Create()
            try {
                $sourceHash = [System.Convert]::ToBase64String($digest.ComputeHash($sourceStream))
                $entryHash = [System.Convert]::ToBase64String($digest.ComputeHash($entryStream))
                if ($sourceHash -cne $entryHash) { throw "Changed packaged Heybox resource: $resource" }
            } finally {
                $digest.Dispose()
                $entryStream.Dispose()
                $sourceStream.Dispose()
            }
        }
    } finally { $inner.Dispose() }
} finally {
    $payloadBytes.Dispose()
    $outer.Dispose()
}
Write-Output $packagePath
