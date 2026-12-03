[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('stable', 'alpha')]
    [string]$Channel,

    [Parameter(Mandatory)]
    [string]$DirectoryRootPrivateKeyPemPath,

    [string]$ExistingIndexPath,

    [string]$AppSidecarJsonPath,
    [string]$AppApkPath,
    [string]$AppGitHubUrl,
    [string]$AppGiteeUrl,

    [string]$DebugAppSidecarJsonPath,
    [string]$DebugAppApkPath,
    [string]$DebugAppGitHubUrl,
    [string]$DebugAppGiteeUrl,

    [string]$PluginDirectoryJsonPath,
    [string]$PluginDirectorySignaturePath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ($PSVersionTable.PSVersion.Major -lt 7) {
    throw 'This script requires PowerShell 7 or newer.'
}

$maxApkBytes = 256MB
$maxSidecarBytes = 64KB
$maxDirectoryBytes = 512KB
$maxDirectorySignatureBytes = 1024
$maxIndexEnvelopeBytes = 4MB
$maxIndexPayloadBytes = 2MB
$maxIndexSignatureBytes = 1024
$maxArchiveBytes = 128MB
$identifierPattern = '^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$'
$tokenPattern = '^[A-Za-z0-9][A-Za-z0-9._+-]{0,79}$'
$abiPattern = '^[A-Za-z0-9][A-Za-z0-9._-]{0,39}$'
$sha256Pattern = '^[0-9a-fA-F]{64}$'
$assetNamePattern = '^[A-Za-z0-9][A-Za-z0-9._+-]{0,119}$'
$utf8Strict = [System.Text.UTF8Encoding]::new($false, $true)
$utf8NoBom = [System.Text.UTF8Encoding]::new($false)

function Get-RegularFile([string]$Path, [string]$Description, [long]$MaximumBytes) {
    $file = Get-Item -LiteralPath $Path -ErrorAction Stop
    if ($file.PSIsContainer -or
        ($file.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0 -or
        $file.Length -lt 1 -or $file.Length -gt $MaximumBytes
    ) {
        throw "$Description must be a regular, non-empty file within its size limit."
    }
    return $file
}

function Save-Snapshot([string]$SourcePath, [string]$DestinationPath, [long]$MaximumBytes, [string]$Description) {
    $source = Get-RegularFile $SourcePath $Description $MaximumBytes
    $beforeLength = [long]$source.Length
    $beforeWriteTime = $source.LastWriteTimeUtc
    $input = [System.IO.File]::Open(
        $source.FullName,
        [System.IO.FileMode]::Open,
        [System.IO.FileAccess]::Read,
        [System.IO.FileShare]::Read
    )
    $output = $null
    try {
        $output = [System.IO.File]::Open(
            $DestinationPath,
            [System.IO.FileMode]::CreateNew,
            [System.IO.FileAccess]::Write,
            [System.IO.FileShare]::None
        )
        $buffer = [byte[]]::new(64KB)
        $copied = [long]0
        while (($read = $input.Read($buffer, 0, $buffer.Length)) -gt 0) {
            if ($copied + $read -gt $MaximumBytes) { throw "$Description exceeds its size limit." }
            $output.Write($buffer, 0, $read)
            $copied += $read
        }
        $output.Flush($true)
        if ($copied -ne $beforeLength) { throw "$Description changed while its snapshot was being read." }
    } finally {
        if ($null -ne $output) { $output.Dispose() }
        $input.Dispose()
    }
    $after = Get-Item -LiteralPath $source.FullName
    if ($after.Length -ne $beforeLength -or $after.LastWriteTimeUtc -ne $beforeWriteTime) {
        throw "$Description changed while its snapshot was being read."
    }
    return Get-Item -LiteralPath $DestinationPath
}

function Read-BoundedFile([string]$Path, [long]$MaximumBytes, [string]$Description) {
    $file = Get-RegularFile $Path $Description $MaximumBytes
    return ,([System.IO.File]::ReadAllBytes($file.FullName))
}

function Assert-NoDuplicateJsonFields([System.Text.Json.JsonElement]$Element) {
    if ($Element.ValueKind -eq [System.Text.Json.JsonValueKind]::Object) {
        $seen = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        foreach ($property in $Element.EnumerateObject()) {
            if (-not $seen.Add($property.Name)) { throw 'JSON object repeats a field.' }
            Assert-NoDuplicateJsonFields $property.Value
        }
    } elseif ($Element.ValueKind -eq [System.Text.Json.JsonValueKind]::Array) {
        foreach ($item in $Element.EnumerateArray()) { Assert-NoDuplicateJsonFields $item }
    }
}

function Read-StrictJson([byte[]]$Bytes, [long]$MaximumBytes, [string]$Description) {
    if ($Bytes.Length -lt 1 -or $Bytes.Length -gt $MaximumBytes -or
        ($Bytes.Length -ge 3 -and $Bytes[0] -eq 0xEF -and $Bytes[1] -eq 0xBB -and $Bytes[2] -eq 0xBF)
    ) {
        throw "$Description has an invalid size or UTF-8 BOM."
    }
    $document = $null
    try {
        $text = $utf8Strict.GetString($Bytes)
        $options = [System.Text.Json.JsonDocumentOptions]::new()
        $options.AllowTrailingCommas = $false
        $options.CommentHandling = [System.Text.Json.JsonCommentHandling]::Disallow
        $options.MaxDepth = 32
        $document = [System.Text.Json.JsonDocument]::Parse($text, $options)
        Assert-NoDuplicateJsonFields $document.RootElement
        return [pscustomobject]@{ Text = $text; Document = $document }
    } catch {
        if ($null -ne $document) { $document.Dispose() }
        throw "$Description is not strict UTF-8 JSON or repeats a field."
    }
}

function Assert-Fields(
    [System.Text.Json.JsonElement]$Element,
    [string[]]$Required,
    [string[]]$Optional,
    [string]$Description
) {
    if ($Element.ValueKind -ne [System.Text.Json.JsonValueKind]::Object) { throw "$Description must be an object." }
    $seen = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $allowed = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($name in $Required) { [void]$allowed.Add($name) }
    foreach ($name in $Optional) { [void]$allowed.Add($name) }
    foreach ($property in $Element.EnumerateObject()) {
        if (-not $seen.Add($property.Name)) { throw "$Description repeats a field." }
        if (-not $allowed.Contains($property.Name)) { throw "$Description contains an unknown field." }
    }
    foreach ($name in $Required) {
        if (-not $seen.Contains($name)) { throw "$Description is missing a required field." }
    }
    return ,$seen
}

function Get-JsonString([System.Text.Json.JsonElement]$Element, [string]$Name, [string]$Description) {
    $value = $Element.GetProperty($Name)
    if ($value.ValueKind -ne [System.Text.Json.JsonValueKind]::String) { throw "$Description field has an invalid type." }
    return $value.GetString()
}

function Get-JsonLong([System.Text.Json.JsonElement]$Element, [string]$Name, [string]$Description) {
    $value = $Element.GetProperty($Name)
    $number = [long]0
    if ($value.ValueKind -ne [System.Text.Json.JsonValueKind]::Number -or -not $value.TryGetInt64([ref]$number)) {
        throw "$Description field must be an integer."
    }
    return $number
}

function Import-PublicRsa([byte[]]$Der, [string]$Description) {
    if ($Der.Length -lt 128 -or $Der.Length -gt 1024) { throw "$Description has an invalid size." }
    $rsa = [System.Security.Cryptography.RSA]::Create()
    try {
        $body = [Convert]::ToBase64String($Der, [Base64FormattingOptions]::InsertLineBreaks)
        $rsa.ImportFromPem("-----BEGIN PUBLIC KEY-----`n$body`n-----END PUBLIC KEY-----")
        if ($rsa.KeySize -lt 2048 -or $rsa.KeySize -gt 4096 -or
            [Convert]::ToBase64String($rsa.ExportSubjectPublicKeyInfo()) -cne [Convert]::ToBase64String($Der)
        ) {
            throw "$Description is not a canonical RSA SubjectPublicKeyInfo DER key."
        }
        return $rsa
    } catch {
        $rsa.Dispose()
        throw "$Description is not a supported RSA public key."
    }
}

function Assert-DownloadUrl([string]$Value, [string]$Source) {
    $uri = $null
    if ([string]::IsNullOrWhiteSpace($Value) -or $Value.Length -gt 2048 -or
        -not [Uri]::TryCreate($Value, [UriKind]::Absolute, [ref]$uri) -or
        $uri.Scheme -cne 'https' -or $uri.Port -ne 443 -or
        -not [string]::IsNullOrEmpty($uri.UserInfo) -or -not [string]::IsNullOrEmpty($uri.Fragment)
    ) {
        throw "$Source URL must be a direct HTTPS URL without user information or a fragment."
    }
    $hostName = $uri.IdnHost.ToLowerInvariant()
    if ($Source -ceq 'GitHub') {
        $allowed = $hostName -ceq 'github.com' -or $hostName.EndsWith('.github.com', [StringComparison]::Ordinal) -or
            $hostName -ceq 'githubusercontent.com' -or $hostName.EndsWith('.githubusercontent.com', [StringComparison]::Ordinal)
    } else {
        $allowed = $hostName -ceq 'gitee.com' -or $hostName.EndsWith('.gitee.com', [StringComparison]::Ordinal)
    }
    if (-not $allowed) { throw "$Source URL host is not accepted by the App parser." }
}

function Assert-DirectoryObject([System.Text.Json.JsonElement]$Directory) {
    [void](Assert-Fields $Directory @('formatVersion', 'plugins') @() 'Plugin directory')
    if ((Get-JsonLong $Directory 'formatVersion' 'Plugin directory') -ne 1) { throw 'Plugin directory version is unsupported.' }
    $plugins = $Directory.GetProperty('plugins')
    if ($plugins.ValueKind -ne [System.Text.Json.JsonValueKind]::Array -or
        $plugins.GetArrayLength() -lt 1 -or $plugins.GetArrayLength() -gt 128
    ) {
        throw 'Plugin directory release count is invalid.'
    }
    $keys = [System.Collections.Generic.List[string]]::new()
    foreach ($plugin in $plugins.EnumerateArray()) {
        $pluginFields = Assert-Fields $plugin @(
            'publisherId', 'pluginId', 'version', 'hostApi', 'abis', 'publisherPublicKey', 'package'
        ) @('minHostVersionCode', 'minHostVersionName') 'Plugin directory entry'
        $publisher = Get-JsonString $plugin 'publisherId' 'Plugin directory entry'
        $pluginId = Get-JsonString $plugin 'pluginId' 'Plugin directory entry'
        $version = Get-JsonString $plugin 'version' 'Plugin directory entry'
        $hostApi = Get-JsonString $plugin 'hostApi' 'Plugin directory entry'
        if ($publisher -cnotmatch $identifierPattern -or $pluginId -cnotmatch $identifierPattern -or
            $version -cnotmatch $tokenPattern -or $hostApi -cnotmatch $tokenPattern
        ) {
            throw 'Plugin directory identity is invalid.'
        }
        $keys.Add("$publisher$([char]0)$pluginId$([char]0)$version")

        $hasMinHostCode = $false
        if ($pluginFields.Contains('minHostVersionCode')) {
            if ((Get-JsonLong $plugin 'minHostVersionCode' 'Plugin directory entry') -le 0) {
                throw 'Plugin directory minHostVersionCode must be a positive integer.'
            }
            $hasMinHostCode = $true
        }
        if ($pluginFields.Contains('minHostVersionName')) {
            if (-not $hasMinHostCode) {
                throw 'Plugin directory minHostVersionName requires minHostVersionCode.'
            }
            $minHostNameValue = $plugin.GetProperty('minHostVersionName')
            if ($minHostNameValue.ValueKind -eq [System.Text.Json.JsonValueKind]::String) {
                $minHostName = $minHostNameValue.GetString()
                if ([string]::IsNullOrWhiteSpace($minHostName) -or $minHostName.Length -gt 80 -or
                    ($minHostName.ToCharArray() | Where-Object { [char]::IsControl($_) })
                ) {
                    throw 'Plugin directory minHostVersionName is invalid.'
                }
            } elseif ($minHostNameValue.ValueKind -ne [System.Text.Json.JsonValueKind]::Null) {
                throw 'Plugin directory minHostVersionName has an invalid type.'
            }
        }

        $abis = $plugin.GetProperty('abis')
        if ($abis.ValueKind -ne [System.Text.Json.JsonValueKind]::Array -or
            $abis.GetArrayLength() -lt 1 -or $abis.GetArrayLength() -gt 16
        ) {
            throw 'Plugin directory ABI list is invalid.'
        }
        $abiValues = [System.Collections.Generic.List[string]]::new()
        foreach ($abi in $abis.EnumerateArray()) {
            if ($abi.ValueKind -ne [System.Text.Json.JsonValueKind]::String) { throw 'Plugin directory ABI is invalid.' }
            $abiValue = $abi.GetString()
            if ($abiValue -cnotmatch $abiPattern) { throw 'Plugin directory ABI is invalid.' }
            $abiValues.Add($abiValue)
        }
        $sortedAbis = [string[]]$abiValues.ToArray()
        [Array]::Sort($sortedAbis, [StringComparer]::Ordinal)
        for ($index = 0; $index -lt $sortedAbis.Length; $index++) {
            if ($sortedAbis[$index] -cne $abiValues[$index] -or
                ($index -gt 0 -and $sortedAbis[$index] -ceq $sortedAbis[$index - 1])
            ) {
                throw 'Plugin directory ABI list is duplicated or not sorted.'
            }
        }

        $publisherKeyText = Get-JsonString $plugin 'publisherPublicKey' 'Plugin directory publisher key'
        try { $publisherKeyDer = [Convert]::FromBase64String($publisherKeyText) }
        catch { throw 'Plugin directory publisher key is invalid.' }
        if ([Convert]::ToBase64String($publisherKeyDer) -cne $publisherKeyText) { throw 'Plugin directory publisher key is not canonical.' }
        $publisherRsa = Import-PublicRsa $publisherKeyDer 'Plugin directory publisher key'
        $publisherRsa.Dispose()

        $package = $plugin.GetProperty('package')
        $packageFields = Assert-Fields $package @('size', 'sha256', 'githubUrl') @('giteeUrl') 'Plugin directory package'
        $size = Get-JsonLong $package 'size' 'Plugin directory package'
        $digest = Get-JsonString $package 'sha256' 'Plugin directory package'
        $githubUrl = Get-JsonString $package 'githubUrl' 'Plugin directory package'
        if ($size -lt 1 -or $size -gt $maxArchiveBytes -or $digest -cnotmatch $sha256Pattern) {
            throw 'Plugin directory package size or SHA-256 is invalid.'
        }
        Assert-DownloadUrl $githubUrl 'GitHub'
        if ($packageFields.Contains('giteeUrl')) {
            $giteeValue = $package.GetProperty('giteeUrl')
            if ($giteeValue.ValueKind -eq [System.Text.Json.JsonValueKind]::String) {
                Assert-DownloadUrl $giteeValue.GetString() 'Gitee'
            } elseif ($giteeValue.ValueKind -ne [System.Text.Json.JsonValueKind]::Null) {
                throw 'Plugin directory Gitee URL has an invalid type.'
            }
        }
    }
    $sortedKeys = [string[]]$keys.ToArray()
    [Array]::Sort($sortedKeys, [StringComparer]::Ordinal)
    for ($index = 0; $index -lt $sortedKeys.Length; $index++) {
        if ($sortedKeys[$index] -cne $keys[$index] -or
            ($index -gt 0 -and $sortedKeys[$index] -ceq $sortedKeys[$index - 1])
        ) {
            throw 'Plugin directory releases are duplicated or not in parser order.'
        }
    }
}

function Assert-AppRecord(
    [System.Text.Json.JsonElement]$App,
    [string]$Channel,
    [bool]$IsDebugApp = $false
) {
    $description = if ($IsDebugApp) { 'Debug App record' } else { 'App record' }
    $fields = Assert-Fields $App @('packageName', 'versionCode', 'versionName', 'size', 'sha256', 'githubUrl') @('giteeUrl') $description
    $packageName = Get-JsonString $App 'packageName' $description
    $packageMatches = if ($IsDebugApp) {
        $packageName -ceq 'com.elymbot.android.debug'
    } elseif ($Channel -ceq 'stable') {
        $packageName -ceq 'com.elymbot.android'
    } else {
        $packageName -cin @('com.elymbot.android', 'com.elymbot.android.alpha')
    }
    if (-not $packageMatches) { throw "$description packageName is invalid for its release channel." }
    if ((Get-JsonLong $App 'versionCode' $description) -le 0) { throw "$description versionCode is invalid." }
    $versionName = Get-JsonString $App 'versionName' $description
    if ([string]::IsNullOrWhiteSpace($versionName) -or $versionName.Length -gt 80 -or
        ($versionName.ToCharArray() | Where-Object { [char]::IsControl($_) })
    ) {
        throw "$description versionName is invalid."
    }
    $size = Get-JsonLong $App 'size' $description
    $digest = Get-JsonString $App 'sha256' $description
    if ($size -lt 1 -or $size -gt $maxApkBytes -or $digest -cnotmatch $sha256Pattern) {
        throw "$description size or SHA-256 is invalid."
    }
    Assert-DownloadUrl (Get-JsonString $App 'githubUrl' $description) 'GitHub'
    if ($fields.Contains('giteeUrl')) {
        Assert-DownloadUrl (Get-JsonString $App 'giteeUrl' $description) 'Gitee'
    }
}

function Assert-Payload([byte[]]$PayloadBytes, [string]$Description) {
    $payloadInfo = Read-StrictJson $PayloadBytes $maxIndexPayloadBytes $Description
    try {
        $payloadRoot = $payloadInfo.Document.RootElement
        [void](Assert-Fields $payloadRoot @('formatVersion', 'channels') @() $Description)
        if ((Get-JsonLong $payloadRoot 'formatVersion' $Description) -ne 1) { throw "$Description version is unsupported." }
        $channels = $payloadRoot.GetProperty('channels')
        if ($channels.ValueKind -ne [System.Text.Json.JsonValueKind]::Object) { throw "$Description channels must be an object." }
        $channelNames = [System.Collections.Generic.List[string]]::new()
        foreach ($channelProperty in $channels.EnumerateObject()) {
            if ($channelProperty.Name -cnotin @('stable', 'alpha')) { throw "$Description contains an unknown channel." }
            $channelNames.Add($channelProperty.Name)
            $channel = $channelProperty.Value
            $channelFields = Assert-Fields $channel @() @('app', 'debugApp', 'pluginDirectory') "$Description channel"
            if ($channelFields.Count -lt 1) { throw "$Description channel must contain a release block." }
            if ($channelFields.Contains('app')) {
                Assert-AppRecord $channel.GetProperty('app') $channelProperty.Name
            }
            if ($channelFields.Contains('debugApp')) {
                if ($channelProperty.Name -cne 'stable') { throw "$Description debugApp is supported only for stable." }
                Assert-AppRecord $channel.GetProperty('debugApp') $channelProperty.Name $true
            }
            if ($channelFields.Contains('pluginDirectory')) { Assert-DirectoryObject $channel.GetProperty('pluginDirectory') }
        }
        if ($channelNames.Count -lt 1) { throw "$Description must contain at least one channel." }
        return ConvertFrom-Json -InputObject $payloadInfo.Text -AsHashtable -Depth 32
    } finally {
        $payloadInfo.Document.Dispose()
    }
}

function Get-VerifiedAppReleaseRecord {
    param(
        [Parameter(Mandatory)]
        [string]$SidecarJsonPath,

        [Parameter(Mandatory)]
        [string]$ApkPath,

        [Parameter(Mandatory)]
        [string]$GitHubUrl,

        [string]$GiteeUrl,

        [Parameter(Mandatory)]
        [ValidateSet('release', 'debug')]
        [string]$Variant,

        [Parameter(Mandatory)]
        [ValidateSet('stable', 'alpha')]
        [string]$Channel,

        [Parameter(Mandatory)]
        [string]$WorkRoot
    )

    $isDebugApp = $Variant -ceq 'debug'
    $description = if ($isDebugApp) { 'Debug App' } else { 'App' }
    $sidecarDescription = "$description release sidecar"
    $snapshotPrefix = if ($isDebugApp) { 'debug-app' } else { 'app' }
    $expectedPackageName = if ($isDebugApp) {
        'com.elymbot.android.debug'
    } elseif ($Channel -ceq 'alpha') {
        'com.elymbot.android.alpha'
    } else {
        'com.elymbot.android'
    }

    $sidecarSnapshotPath = Join-Path $WorkRoot ('{0}-sidecar.json' -f $snapshotPrefix)
    $sidecarFile = Save-Snapshot $SidecarJsonPath $sidecarSnapshotPath $maxSidecarBytes $sidecarDescription
    $sidecarBytes = [System.IO.File]::ReadAllBytes($sidecarFile.FullName)
    $sidecarInfo = Read-StrictJson $sidecarBytes $maxSidecarBytes $sidecarDescription
    try {
        $sidecarRoot = $sidecarInfo.Document.RootElement
        [void](Assert-Fields $sidecarRoot @(
            'formatVersion', 'packageName', 'versionCode', 'versionName', 'apkAssetName', 'apkSha256'
        ) @() $sidecarDescription)
        $sidecarPackageName = Get-JsonString $sidecarRoot 'packageName' $sidecarDescription
        if ((Get-JsonLong $sidecarRoot 'formatVersion' $sidecarDescription) -ne 1 -or
            $sidecarPackageName -cne $expectedPackageName
        ) {
            throw "$sidecarDescription identity or version is unsupported."
        }
        $sidecarVersionCode = Get-JsonLong $sidecarRoot 'versionCode' $sidecarDescription
        $sidecarVersionName = Get-JsonString $sidecarRoot 'versionName' $sidecarDescription
        $apkAssetName = Get-JsonString $sidecarRoot 'apkAssetName' $sidecarDescription
        $sidecarDigest = Get-JsonString $sidecarRoot 'apkSha256' $sidecarDescription
        if ($sidecarVersionCode -le 0 -or [string]::IsNullOrWhiteSpace($sidecarVersionName) -or
            $sidecarVersionName.Length -gt 80 -or
            ($sidecarVersionName.ToCharArray() | Where-Object { [char]::IsControl($_) }) -or
            $apkAssetName -cnotmatch $assetNamePattern -or
            -not $apkAssetName.EndsWith('.apk', [StringComparison]::OrdinalIgnoreCase) -or
            $sidecarDigest -cnotmatch $sha256Pattern
        ) {
            throw "$sidecarDescription values do not match the supported APK metadata format."
        }
    } finally {
        $sidecarInfo.Document.Dispose()
    }

    $apkDescription = "Candidate $description APK"
    $apkSource = Get-RegularFile $ApkPath $apkDescription $maxApkBytes
    if ($apkSource.Name -cne $apkAssetName) {
        throw "$apkDescription name does not match its release sidecar."
    }
    $apkSnapshotPath = Join-Path $WorkRoot $apkAssetName
    $apkFile = Save-Snapshot $apkSource.FullName $apkSnapshotPath $maxApkBytes $apkDescription

    $sidecarVerifier = Join-Path $PSScriptRoot 'create-app-release-sidecar.ps1'
    $verifiedSidecar = & $sidecarVerifier -AppApkPath $apkFile.FullName -ApkAssetName $apkAssetName -ValidateOnly -Variant $Variant -ExpectedChannel $Channel
    if ($verifiedSidecar.ReleaseChannel -cne $Channel -or
        $verifiedSidecar.Variant -cne $Variant -or
        $verifiedSidecar.PackageName -cne $sidecarPackageName -or
        $verifiedSidecar.PackageName -cne $expectedPackageName -or
        [long]$verifiedSidecar.VersionCode -ne $sidecarVersionCode -or
        $verifiedSidecar.VersionName -cne $sidecarVersionName -or
        $verifiedSidecar.ApkAssetName -cne $apkAssetName -or
        $verifiedSidecar.ApkSha256 -cne $sidecarDigest.ToLowerInvariant() -or
        [long]$verifiedSidecar.Size -ne [long]$apkFile.Length
    ) {
        throw "Verified $description metadata or APK bytes do not match the supplied sidecar."
    }

    $githubUri = [Uri]::new($GitHubUrl, [UriKind]::Absolute)
    $githubLeaf = [Uri]::UnescapeDataString($githubUri.Segments[-1])
    if ($githubLeaf -cne $verifiedSidecar.ApkAssetName) {
        throw "$description GitHub URL leaf does not match the verified APK asset name."
    }

    if (-not [string]::IsNullOrWhiteSpace($GiteeUrl)) {
        $giteeUri = [Uri]::new($GiteeUrl, [UriKind]::Absolute)
        $giteeLeaf = [Uri]::UnescapeDataString($giteeUri.Segments[-1])
        if ($giteeLeaf -cne $verifiedSidecar.ApkAssetName) {
            throw "$description Gitee URL leaf does not match the verified APK asset name."
        }
    }

    $record = [ordered]@{
        packageName = $verifiedSidecar.PackageName
        versionCode = $sidecarVersionCode
        versionName = $sidecarVersionName
        size = [long]$verifiedSidecar.Size
        sha256 = $verifiedSidecar.ApkSha256
        githubUrl = $GitHubUrl
    }
    if (-not [string]::IsNullOrWhiteSpace($GiteeUrl)) { $record.giteeUrl = $GiteeUrl }
    return [pscustomobject]@{
        Record = $record
        VersionCode = $sidecarVersionCode
        VersionName = $sidecarVersionName
        Size = [long]$verifiedSidecar.Size
        Sha256 = $verifiedSidecar.ApkSha256
    }
}

function Assert-BuildDirectory([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) { New-Item -ItemType Directory -Path $Path -Force | Out-Null }
    $item = Get-Item -LiteralPath $Path
    if (-not $item.PSIsContainer -or ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) {
        throw 'A build output directory is not a normal directory.'
    }
    return $item.FullName
}

if ([string]::IsNullOrWhiteSpace($AppSidecarJsonPath) -xor [string]::IsNullOrWhiteSpace($AppApkPath) -or
    [string]::IsNullOrWhiteSpace($AppSidecarJsonPath) -xor [string]::IsNullOrWhiteSpace($AppGitHubUrl)
) {
    throw 'App sidecar, APK, and GitHub URL must be supplied together.'
}
if (-not [string]::IsNullOrWhiteSpace($AppGiteeUrl) -and [string]::IsNullOrWhiteSpace($AppSidecarJsonPath)) {
    throw 'An App Gitee URL requires App sidecar and APK inputs.'
}
$debugAppSidecarSupplied = -not [string]::IsNullOrWhiteSpace($DebugAppSidecarJsonPath)
$debugAppApkSupplied = -not [string]::IsNullOrWhiteSpace($DebugAppApkPath)
$debugAppGitHubUrlSupplied = -not [string]::IsNullOrWhiteSpace($DebugAppGitHubUrl)
$debugAppGiteeUrlSupplied = -not [string]::IsNullOrWhiteSpace($DebugAppGiteeUrl)
$debugAppInputsSupplied = $debugAppSidecarSupplied -or $debugAppApkSupplied -or
    $debugAppGitHubUrlSupplied -or $debugAppGiteeUrlSupplied
if (($debugAppSidecarSupplied -xor $debugAppApkSupplied) -or
    ($debugAppSidecarSupplied -xor $debugAppGitHubUrlSupplied)
) {
    throw 'Debug App sidecar, APK, and GitHub URL must be supplied together.'
}
if ($debugAppInputsSupplied -and $Channel -cne 'stable') {
    throw 'Debug App release records are supported only for the stable channel.'
}
if ($debugAppGiteeUrlSupplied -and -not $debugAppSidecarSupplied) {
    throw 'A Debug App Gitee URL requires Debug App sidecar and APK inputs.'
}
if ([string]::IsNullOrWhiteSpace($PluginDirectoryJsonPath) -xor [string]::IsNullOrWhiteSpace($PluginDirectorySignaturePath)) {
    throw 'Plugin directory JSON and signature must be supplied together.'
}
if ([string]::IsNullOrWhiteSpace($AppSidecarJsonPath) -and
    -not $debugAppSidecarSupplied -and [string]::IsNullOrWhiteSpace($PluginDirectoryJsonPath)
) {
    throw 'At least one App or plugin directory release block is required.'
}
if (-not [string]::IsNullOrWhiteSpace($AppGitHubUrl)) { Assert-DownloadUrl $AppGitHubUrl 'GitHub' }
if (-not [string]::IsNullOrWhiteSpace($AppGiteeUrl)) { Assert-DownloadUrl $AppGiteeUrl 'Gitee' }
if ($debugAppGitHubUrlSupplied) { Assert-DownloadUrl $DebugAppGitHubUrl 'GitHub' }
if ($debugAppGiteeUrlSupplied) { Assert-DownloadUrl $DebugAppGiteeUrl 'Gitee' }

$repoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$buildRoot = Assert-BuildDirectory (Join-Path $repoRoot 'build')
$workBase = Assert-BuildDirectory (Join-Path $buildRoot 'tmp')
$workBase = Assert-BuildDirectory (Join-Path $workBase 'release-index')
$workRoot = Join-Path $workBase ([Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $workRoot | Out-Null
$stageDirectory = Join-Path $workRoot 'release'
New-Item -ItemType Directory -Path $stageDirectory | Out-Null

$indexRoot = Join-Path $buildRoot 'outputs'
$indexRoot = Assert-BuildDirectory $indexRoot
$indexRoot = Assert-BuildDirectory (Join-Path $indexRoot 'release-index')
$finalDirectory = Join-Path $indexRoot ("$Channel-$([Guid]::NewGuid().ToString('N'))")
$rootRsa = [System.Security.Cryptography.RSA]::Create()
$createdOutput = $false

try {
    $rootKeyFile = Get-RegularFile $DirectoryRootPrivateKeyPemPath 'Directory root private key' 64KB
    $keyBeforeLength = [long]$rootKeyFile.Length
    $keyBeforeWriteTime = $rootKeyFile.LastWriteTimeUtc
    $keyText = [System.IO.File]::ReadAllText($rootKeyFile.FullName, $utf8Strict)
    $keyAfter = Get-Item -LiteralPath $rootKeyFile.FullName
    if ($keyAfter.Length -ne $keyBeforeLength -or $keyAfter.LastWriteTimeUtc -ne $keyBeforeWriteTime) {
        throw 'Directory root private key changed while it was being read.'
    }
    try { $rootRsa.ImportFromPem($keyText) }
    catch { throw 'The explicitly supplied directory root PEM is not a supported RSA key.' }
    $keyText = $null
    if ($rootRsa.KeySize -lt 2048 -or $rootRsa.KeySize -gt 4096) { throw 'Directory root key must be between 2048 and 4096 bits.' }

    $snapshots = [ordered]@{}
    if (-not [string]::IsNullOrWhiteSpace($AppSidecarJsonPath)) {
        $snapshots.App = Get-VerifiedAppReleaseRecord -SidecarJsonPath $AppSidecarJsonPath -ApkPath $AppApkPath -GitHubUrl $AppGitHubUrl -GiteeUrl $AppGiteeUrl -Variant release -Channel $Channel -WorkRoot $workRoot
    }

    if ($debugAppSidecarSupplied) {
        $snapshots.DebugApp = Get-VerifiedAppReleaseRecord -SidecarJsonPath $DebugAppSidecarJsonPath -ApkPath $DebugAppApkPath -GitHubUrl $DebugAppGitHubUrl -GiteeUrl $DebugAppGiteeUrl -Variant debug -Channel $Channel -WorkRoot $workRoot
    }

    if (-not [string]::IsNullOrWhiteSpace($PluginDirectoryJsonPath)) {
        $directorySnapshotPath = Join-Path $workRoot 'plugin-directory.json'
        $directorySignatureSnapshotPath = Join-Path $workRoot 'plugin-directory.sig'
        $directoryFile = Save-Snapshot $PluginDirectoryJsonPath $directorySnapshotPath $maxDirectoryBytes 'Plugin directory JSON'
        $directorySignatureFile = Save-Snapshot $PluginDirectorySignaturePath $directorySignatureSnapshotPath $maxDirectorySignatureBytes 'Plugin directory signature'
        $directoryBytes = [System.IO.File]::ReadAllBytes($directoryFile.FullName)
        $directorySignature = [System.IO.File]::ReadAllBytes($directorySignatureFile.FullName)
        if ($directorySignature.Length -ne [int][Math]::Ceiling($rootRsa.KeySize / 8.0) -or
            -not $rootRsa.VerifyData(
                $directoryBytes,
                $directorySignature,
                [System.Security.Cryptography.HashAlgorithmName]::SHA256,
                [System.Security.Cryptography.RSASignaturePadding]::Pkcs1
            )
        ) {
            throw 'Plugin directory signature does not match the supplied directory root key.'
        }
        $directoryInfo = Read-StrictJson $directoryBytes $maxDirectoryBytes 'Plugin directory JSON'
        try { Assert-DirectoryObject $directoryInfo.Document.RootElement }
        finally { $directoryInfo.Document.Dispose() }
        $directoryModel = ConvertFrom-Json -InputObject $utf8Strict.GetString($directoryBytes) -AsHashtable -Depth 32
        $snapshots.PluginDirectory = [pscustomobject]@{
            Record = $directoryModel
            PluginCount = @($directoryModel.plugins).Count
        }
    }

    $channels = [ordered]@{}
    if (-not [string]::IsNullOrWhiteSpace($ExistingIndexPath)) {
        $existingSnapshotPath = Join-Path $workRoot 'existing-release-index.json'
        $existingFile = Save-Snapshot $ExistingIndexPath $existingSnapshotPath $maxIndexEnvelopeBytes 'Existing release index'
        $existingBytes = [System.IO.File]::ReadAllBytes($existingFile.FullName)
        $envelopeInfo = Read-StrictJson $existingBytes $maxIndexEnvelopeBytes 'Existing release index'
        try {
            $envelope = $envelopeInfo.Document.RootElement
            [void](Assert-Fields $envelope @('payload', 'signature') @() 'Existing release index envelope')
            $payloadElement = $envelope.GetProperty('payload')
            if ($payloadElement.ValueKind -ne [System.Text.Json.JsonValueKind]::String) { throw 'Existing release index payload must be a Base64 string.' }
            $payloadText = $payloadElement.GetString()
            try { $existingPayloadBytes = [Convert]::FromBase64String($payloadText) }
            catch { throw 'Existing release index payload is not standard Base64.' }
            if ([Convert]::ToBase64String($existingPayloadBytes) -cne $payloadText -or
                $existingPayloadBytes.Length -lt 1 -or $existingPayloadBytes.Length -gt $maxIndexPayloadBytes
            ) {
                throw 'Existing release index payload is not canonical Base64 within the byte limit.'
            }
            $signatureText = Get-JsonString $envelope 'signature' 'Existing release index envelope'
            try { $existingSignature = [Convert]::FromBase64String($signatureText) }
            catch { throw 'Existing release index signature is not standard Base64.' }
            if ([Convert]::ToBase64String($existingSignature) -cne $signatureText -or
                $existingSignature.Length -ne [int][Math]::Ceiling($rootRsa.KeySize / 8.0)
            ) {
                throw 'Existing release index signature is not canonical Base64 for this root key.'
            }
            if (-not $rootRsa.VerifyData(
                    $existingPayloadBytes,
                    $existingSignature,
                    [System.Security.Cryptography.HashAlgorithmName]::SHA256,
                    [System.Security.Cryptography.RSASignaturePadding]::Pkcs1
                )
            ) {
                throw 'Existing release index signature does not match the supplied directory root key.'
            }
            $existingPayload = Assert-Payload $existingPayloadBytes 'Existing release index payload'
            foreach ($name in @('stable', 'alpha')) {
                if ($name -cne $Channel -and $existingPayload.channels.Contains($name)) {
                    $channels[$name] = $existingPayload.channels[$name]
                }
            }
        } finally {
            $envelopeInfo.Document.Dispose()
        }
    }

    $channelRecord = [ordered]@{}
    if ($snapshots.Contains('App')) { $channelRecord.app = $snapshots.App.Record }
    if ($snapshots.Contains('DebugApp')) { $channelRecord.debugApp = $snapshots.DebugApp.Record }
    if ($snapshots.Contains('PluginDirectory')) { $channelRecord.pluginDirectory = $snapshots.PluginDirectory.Record }
    if ($channelRecord.Count -eq 0) { throw 'The selected channel has no release records.' }
    $channels[$Channel] = $channelRecord
    $orderedChannels = [ordered]@{}
    foreach ($name in @('stable', 'alpha')) {
        if ($channels.Contains($name)) { $orderedChannels[$name] = $channels[$name] }
    }

    $payload = [ordered]@{ formatVersion = 1; channels = $orderedChannels }
    $payloadText = ConvertTo-Json -InputObject $payload -Depth 32 -Compress
    $payloadBytes = $utf8Strict.GetBytes($payloadText)
    if ($payloadBytes.Length -gt $maxIndexPayloadBytes) { throw 'Release index payload exceeds the size limit.' }
    [void](Assert-Payload $payloadBytes 'Generated release index payload')
    $indexSignature = $rootRsa.SignData(
        $payloadBytes,
        [System.Security.Cryptography.HashAlgorithmName]::SHA256,
        [System.Security.Cryptography.RSASignaturePadding]::Pkcs1
    )
    if (-not $rootRsa.VerifyData(
        $payloadBytes,
        $indexSignature,
        [System.Security.Cryptography.HashAlgorithmName]::SHA256,
        [System.Security.Cryptography.RSASignaturePadding]::Pkcs1
    )) {
        throw 'Generated release index signature did not verify.'
    }
    $payloadBase64 = [Convert]::ToBase64String($payloadBytes)
    $signatureText = [Convert]::ToBase64String($indexSignature)
    $envelopeBytes = $utf8Strict.GetBytes('{"payload":"' + $payloadBase64 + '","signature":"' + $signatureText + '"}')
    if ($envelopeBytes.Length -gt $maxIndexEnvelopeBytes) { throw 'Release index envelope exceeds the size limit.' }
    $stagePath = Join-Path $stageDirectory 'release-index.json'
    $stream = [System.IO.File]::Open($stagePath, [System.IO.FileMode]::CreateNew, [System.IO.FileAccess]::Write, [System.IO.FileShare]::None)
    try { $stream.Write($envelopeBytes, 0, $envelopeBytes.Length); $stream.Flush($true) }
    finally { $stream.Dispose() }

    if (Test-Path -LiteralPath $finalDirectory) { throw 'Release index output path already exists; refusing to replace it.' }
    [System.IO.Directory]::Move($stageDirectory, $finalDirectory)
    $createdOutput = $true

    [pscustomobject]@{
        Channel = $Channel
        IndexPath = Join-Path $finalDirectory 'release-index.json'
        VersionCode = if ($snapshots.Contains('App')) { $snapshots.App.VersionCode } elseif ($snapshots.Contains('DebugApp')) { $snapshots.DebugApp.VersionCode } else { $null }
        VersionName = if ($snapshots.Contains('App')) { $snapshots.App.VersionName } elseif ($snapshots.Contains('DebugApp')) { $snapshots.DebugApp.VersionName } else { $null }
        PluginReleaseCount = if ($snapshots.Contains('PluginDirectory')) { $snapshots.PluginDirectory.PluginCount } else { 0 }
        Signature = 'RSA PKCS#1 v1.5 with SHA-256; Base64'
        ExistingIndexVerified = -not [string]::IsNullOrWhiteSpace($ExistingIndexPath)
    }
} finally {
    $rootRsa.Dispose()
    if (Test-Path -LiteralPath $workRoot) {
        $allowedRoot = [System.IO.Path]::GetFullPath($workBase).TrimEnd([System.IO.Path]::DirectorySeparatorChar) + [System.IO.Path]::DirectorySeparatorChar
        $resolvedRoot = [System.IO.Path]::GetFullPath($workRoot)
        if (-not $resolvedRoot.StartsWith($allowedRoot, [StringComparison]::OrdinalIgnoreCase)) {
            throw 'Refusing to clean a temporary path outside the generated build directory.'
        }
        [System.IO.Directory]::Delete($resolvedRoot, $true)
    }
    if (-not $createdOutput -and (Test-Path -LiteralPath $finalDirectory)) {
        throw 'A failed release index run unexpectedly created an output directory.'
    }
}
