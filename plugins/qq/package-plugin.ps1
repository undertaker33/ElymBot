[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [string]$Version,

    [Parameter(Mandatory)]
    [string]$SigningPrivateKeyPath,

    [Parameter(Mandatory)]
    [string]$RootfsPath,

    [switch]$Offline
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../../scripts/plugin-package-common.ps1')

New-ElymBotPluginPackage `
    -PluginId 'qq' `
    -PublisherId 'elymbot' `
    -Version $Version `
    -Abis @('arm64-v8a') `
    -EntryClass 'com.elymbot.android.plugins.qq.QqPluginEntrypoint' `
    -GradleTask ':plugins:qq:packagePluginDex' `
    -PluginDirectory $PSScriptRoot `
    -SigningPrivateKeyPath $SigningPrivateKeyPath `
    -ResourceFiles @{ 'runtime/ubuntu-rootfs.tar.xz' = $RootfsPath } `
    -ResourceSha256 @{ 'runtime/ubuntu-rootfs.tar.xz' = '91acaa786b8e2fbba56a9fd0f8a1188cee482b5c7baeed707b29ddaa9a294daa' } `
    -Offline:$Offline
