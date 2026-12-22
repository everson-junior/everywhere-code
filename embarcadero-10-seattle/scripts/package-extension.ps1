# SPDX-License-Identifier: MIT
<#
.SYNOPSIS
    Cria o pacote de instalacao e distribuicao da extensao/plugin do Embarcadero RAD Studio.
#>
param(
    [ValidateSet('Win32')]
    [string]$Platform = 'Win32'
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$scriptDir = $PSScriptRoot
$appDir = Split-Path -Parent $scriptDir
$distDir = Join-Path $appDir 'build\artifacts'

if (-not (Test-Path $distDir)) {
    New-Item -ItemType Directory -Path $distDir -Force | Out-Null
}

$zipName = 'everywhere-embarcadero-10-seattle-win32.zip'
$zipPath = Join-Path $distDir $zipName

$stageDir = Join-Path $distDir "stage"
if (Test-Path $stageDir) {
    Remove-Item -Recurse -Force $stageDir
}
New-Item -ItemType Directory -Path $stageDir -Force | Out-Null

Write-Host "Copiando binarios e instalador..."
$binaryDir = Join-Path $appDir "build\$Platform"
$package = Join-Path $binaryDir 'EverywhereRAD.bpl'
$loader = Join-Path $binaryDir 'WebView2Loader.dll'
foreach ($file in @($package, $loader)) {
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) {
        throw "Arquivo obrigatorio ausente: $file. Execute scripts\build.ps1 primeiro."
    }
}
Copy-Item -LiteralPath $package, $loader -Destination $stageDir
Copy-Item -LiteralPath (Join-Path $binaryDir 'build-evidence.json') -Destination $stageDir
Copy-Item (Join-Path $scriptDir 'install.ps1') $stageDir
Copy-Item (Join-Path $appDir "README.md") $stageDir
Copy-Item (Join-Path $appDir "compatibility.json") $stageDir

# Copia docs
$docsStage = Join-Path $stageDir "docs"
New-Item -ItemType Directory -Path $docsStage -Force | Out-Null
Copy-Item (Join-Path $appDir "docs\*") $docsStage -Recurse

# Cria script de atalho e instrucoes
$installInstructions = @"
================================================================================
TOTVS V&D CODE - Extensao para Embarcadero RAD Studio (Delphi / C++Builder)
================================================================================

Nova funcionalidade adicionada:
- Botao "Debug": Permite selecionar a pasta raiz do projeto TOTVS V&D CODE
  (checkout com apps\cli\src\bin.ts) e executar o Harness diretamente em modo Debug
  via Node.js/tsx (identico a extensao do VS Code "Debug Harness in Project").

COMO INSTALAR NO DELPHI 10 SEATTLE:
--------------------------------------------------------------------------------
1. Instale o Microsoft Edge WebView2 Runtime Evergreen, caso ainda nao exista.
2. Feche todas as instancias do RAD Studio.
3. Clique com o botao direito em install.ps1 e execute com PowerShell, ou rode:
    powershell.exe -NoProfile -File .\install.ps1
4. Abra o Delphi 10 Seattle. Nao e necessario compilar o projeto.
5. O menu da IDE contera a opcao TOTVS V&D CODE (Help > TOTVS V&D CODE)
   e o painel acoplavel (Dockable Window) sera exibido com a barra de acoes:
   - ▶️ Iniciar   (Iniciar Harness no projeto ativo)
   - ▶️* Debug    (Debug Harness no projeto selecionado...)
   - Parar       (Parar o Harness deste painel)
   - 🔄 Reiniciar (Reiniciar Harness no projeto ativo)
   - 🌐 Navegador (Abrir no navegador externo)
   - Configurar
   - Instalar

PLAY / INICIAR:
--------------------------------------------------------------------------------
Instale Node.js/npm e reabra a IDE para atualizar o ambiente herdado.
O Play prioriza dsh --version e depois a instalacao gerenciada completa.
Somente se ausente ou incompleta, instala @everywhere-harness/ewh@latest pelo registry publico npm,
com --prefer-online, em %LOCALAPPDATA%\Everywhere\RADStudio\npm-runtime.
Apos sucesso, executa o ewh.cmd instalado: --profile web --no-open [--port <porta>]
O inicio automatico nunca instala pacotes. A instalacao npm requer rede.
Falha ou cancelamento da instalacao impede iniciar a aplicacao.
O diretorio de trabalho e o projeto Delphi/C++Builder ativo e salvo.
O botao Instalar permite escolher npm ou um .ps1 da pasta do usuario.

MODO DEBUG:
--------------------------------------------------------------------------------
Ao clicar no botao "Debug", uma janela de selecao de diretorio sera aberta.
Selecione a raiz do repositorio do TOTVS V&D CODE (ex: C:\engenharia\TOTVS-VeD-CODE\totvs-ved-code).
O plugin invocara:
node.exe --import tsx/esm apps\cli\src\bin.ts --profile <perfil> --no-open [--port <porta>]
com o diretorio de trabalho configurado para a raiz do projeto selecionado.
================================================================================
"@

$installInstructions | Set-Content (Join-Path $stageDir "LEIA-ME_INSTALACAO.txt") -Encoding UTF8

if (Test-Path $zipPath) {
    Remove-Item -Force $zipPath
}

Write-Host "Compactando pacote para $zipPath..."
Compress-Archive -Path (Join-Path $stageDir "*") -DestinationPath $zipPath -Force
Remove-Item -Recurse -Force $stageDir

Write-Host "Pacote criado com sucesso em: $zipPath"
