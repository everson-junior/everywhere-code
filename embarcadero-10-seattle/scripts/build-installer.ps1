# SPDX-License-Identifier: MIT
<#
.SYNOPSIS
    Gera o instalador .exe (Inno Setup) do Connect EveryWhere para RAD Studio 10 Seattle.
    Execute scripts\build.ps1 antes para gerar build\Win32\EverywhereRAD.bpl.
#>
param(
    [string]$Version = '1.0.0',
    [string]$Iscc
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$appDir = Split-Path -Parent $PSScriptRoot
$repoDir = Split-Path -Parent $appDir
$buildDir = Join-Path $appDir 'build\Win32'
$outputDir = Join-Path $appDir 'build\artifacts'
$issFile = Join-Path $appDir 'installer\EverywhereRAD.iss'

foreach ($file in @('EverywhereRAD.bpl', 'WebView2Loader.dll')) {
    if (-not (Test-Path -LiteralPath (Join-Path $buildDir $file) -PathType Leaf)) {
        throw "Arquivo obrigatorio ausente: $buildDir\$file. Execute scripts\build.ps1 primeiro."
    }
}

if ([string]::IsNullOrWhiteSpace($Iscc)) {
    $candidates = @(
        (Join-Path $env:LOCALAPPDATA 'Programs\Inno Setup 6\ISCC.exe'),
        (Join-Path ${env:ProgramFiles(x86)} 'Inno Setup 6\ISCC.exe'),
        (Join-Path $env:ProgramFiles 'Inno Setup 6\ISCC.exe')
    )
    $Iscc = $candidates | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
    if (-not $Iscc) {
        $command = Get-Command ISCC.exe -ErrorAction SilentlyContinue
        if ($command) { $Iscc = $command.Source }
    }
}
if (-not $Iscc) {
    throw 'ISCC.exe nao encontrado. Instale com: winget install --id JRSoftware.InnoSetup -e'
}

New-Item -ItemType Directory -Path $outputDir -Force | Out-Null

# Gera um .ico (PNG embutido, 256x256) a partir do icone oficial do projeto.
$iconPng = Join-Path $repoDir 'assets\icon\icon-new.png'
$iconIco = Join-Path $outputDir 'setup.ico'
$defines = @("/DAppVersion=$Version", "/DBuildDir=$buildDir", "/DOutputDir=$outputDir")
if (Test-Path -LiteralPath $iconPng) {
    Add-Type -AssemblyName System.Drawing
    $source = [System.Drawing.Image]::FromFile($iconPng)
    try {
        $bitmap = New-Object System.Drawing.Bitmap 256, 256
        $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
        $graphics.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
        $graphics.DrawImage($source, 0, 0, 256, 256)
        $graphics.Dispose()
        $pngStream = New-Object System.IO.MemoryStream
        $bitmap.Save($pngStream, [System.Drawing.Imaging.ImageFormat]::Png)
        $bitmap.Dispose()
        $pngBytes = $pngStream.ToArray()
    } finally {
        $source.Dispose()
    }
    $writer = New-Object System.IO.BinaryWriter ([System.IO.File]::Create($iconIco))
    try {
        $writer.Write([UInt16]0); $writer.Write([UInt16]1); $writer.Write([UInt16]1)
        $writer.Write([Byte]0); $writer.Write([Byte]0); $writer.Write([Byte]0); $writer.Write([Byte]0)
        $writer.Write([UInt16]1); $writer.Write([UInt16]32)
        $writer.Write([UInt32]$pngBytes.Length); $writer.Write([UInt32]22)
        $writer.Write($pngBytes)
    } finally {
        $writer.Dispose()
    }
    $defines += "/DSetupIcon=$iconIco"
}

& $Iscc @defines $issFile
if ($LASTEXITCODE -ne 0) {
    throw "ISCC falhou com codigo $LASTEXITCODE."
}

$setup = Join-Path $outputDir "ConnectEveryWhere-RADStudio-10-Seattle-Setup-$Version.exe"
Write-Host "Instalador gerado: $setup"
