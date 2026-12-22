# SPDX-License-Identifier: MIT
[CmdletBinding()]
param(
    [ValidateSet('17.0')]
    [string]$BdsVersion = '17.0',
    [string]$Destination,
    [switch]$SkipRegistration,
    [switch]$AllowRunningIde
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$running = Get-Process bds -ErrorAction SilentlyContinue
if ($running -and -not ($SkipRegistration -and $AllowRunningIde)) {
    throw 'Feche todas as instancias do RAD Studio antes de instalar.'
}

$source = Split-Path -Parent $MyInvocation.MyCommand.Path
$package = Join-Path $source 'EverywhereRAD.bpl'
$loader = Join-Path $source 'WebView2Loader.dll'
foreach ($file in @($package, $loader)) {
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) {
        throw "Arquivo obrigatorio ausente: $file"
    }
}

if ([string]::IsNullOrWhiteSpace($Destination)) {
    $Destination = Join-Path $env:PUBLIC "Documents\Embarcadero\Studio\$BdsVersion\Bpl"
}
New-Item -ItemType Directory -Path $Destination -Force | Out-Null
Copy-Item -LiteralPath $package, $loader -Destination $Destination -Force

if (-not $SkipRegistration) {
    $knownPackages = "HKCU:\Software\Embarcadero\BDS\$BdsVersion\Known Packages"
    if (-not (Test-Path -LiteralPath $knownPackages)) {
        throw "RAD Studio $BdsVersion nao encontrado para o usuario atual. Use -SkipRegistration para apenas copiar os arquivos."
    }
    $installedPackage = Join-Path $Destination 'EverywhereRAD.bpl'
    New-ItemProperty -Path $knownPackages -Name $installedPackage -Value 'TOTVS EveryWhere' -PropertyType String -Force | Out-Null
}

Write-Host "TOTVS EveryWhere instalado em $Destination"
Write-Host 'Abra o RAD Studio para utilizar a extensao.'