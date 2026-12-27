[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [string]$Version,

    [Parameter(Mandatory)]
    [string]$SigningPrivateKeyPath,

    [switch]$Offline
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../../scripts/plugin-package-common.ps1')

New-ElymBotPluginPackage `
    -PluginId 'qq-official' `
    -PublisherId 'elymbot' `
    -Version $Version `
    -Abis @('arm64-v8a') `
    -EntryClass 'com.elymbot.android.plugins.qqofficial.QqOfficialPluginEntrypoint' `
    -GradleTask ':plugins:qq-official:packagePluginDex' `
    -PluginDirectory $PSScriptRoot `
    -SigningPrivateKeyPath $SigningPrivateKeyPath `
    -Offline:$Offline
