param (
    [string]$Versao = "",
    [switch]$Desinstalar
)

$ErrorActionPreference = "Stop"
[Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12

# =====================================================================
# CONFIGURACAO (sem credenciais: o motor e publicado em GitHub Releases)
# =====================================================================
$Repo        = "everson-junior/everywhere-code"
$Pacote      = "@deepseek-ai/dsh"
$Escopo      = "@deepseek-ai"
$NodeMinimo  = [version]"24.22.3"
$Porta       = 3080
$Tag         = if ($Versao) { "engine-v$Versao" } else { "engine-current" }
$ManifestUrl = "https://github.com/$Repo/releases/download/$Tag/engine-manifest.json"
$UserNpmrc   = Join-Path $HOME ".npmrc"

# Linhas legadas gravadas pelo script antigo com PAT do Azure Artifacts.
$LegacyPrefix = "//pkgs.dev.azure.com/totvstfs/VD-Plataforma/_packaging/npm-artifacts/npm/"

function Remove-LegacyNpmrc {
    if (-not (Test-Path $UserNpmrc)) { return }
    $linhas = @(Get-Content $UserNpmrc)
    $mantidas = @($linhas | Where-Object {
        $_ -notmatch "^$([regex]::Escape($Escopo)):registry=" -and
        $_ -notmatch "^$([regex]::Escape($LegacyPrefix))" -and
        $_ -notmatch "^always-auth="
    })
    if ($mantidas.Count -ne $linhas.Count) {
        Set-Content -Path $UserNpmrc -Value $mantidas -Encoding ASCII
        Write-Host "Removidas $($linhas.Count - $mantidas.Count) linha(s) legadas do Azure em $UserNpmrc." -ForegroundColor DarkGray
    }
}

function Stop-Motor {
    if (Get-Command Get-NetTCPConnection -ErrorAction SilentlyContinue) {
        $conexoes = Get-NetTCPConnection -LocalPort $Porta -State Listen -ErrorAction SilentlyContinue
        foreach ($conexao in $conexoes) {
            Stop-Process -Id $conexao.OwningProcess -Force -ErrorAction SilentlyContinue
        }
    }
}

function Assert-Comando([string]$Nome) {
    if (-not (Get-Command $Nome -ErrorAction SilentlyContinue)) {
        throw "O $Nome nao foi encontrado no PATH. Instale o Node.js $NodeMinimo ou superior (https://nodejs.org)."
    }
}

# =====================================================================
# DESINSTALACAO
# =====================================================================
if ($Desinstalar) {
    Write-Host "A encerrar o motor na porta $Porta..." -ForegroundColor Cyan
    Stop-Motor
    Write-Host "A desinstalar $Pacote..." -ForegroundColor Yellow
    npm uninstall -g $Pacote
    Remove-LegacyNpmrc
    Write-Host "Desinstalacao concluida!" -ForegroundColor Green
    exit 0
}

# =====================================================================
# INSTALACAO
# =====================================================================
$TempDir = Join-Path ([IO.Path]::GetTempPath()) ("ewh-engine-" + [guid]::NewGuid().ToString("N"))
try {
    Assert-Comando "node"
    Assert-Comando "npm"
    $nodeVersao = [version]((node --version).Trim().TrimStart("v"))
    if ($nodeVersao -lt $NodeMinimo) {
        throw "Node.js $NodeMinimo ou superior e necessario (encontrado $nodeVersao)."
    }

    Write-Host "[1/4] A obter manifesto ($Tag)..." -ForegroundColor Cyan
    New-Item -ItemType Directory -Path $TempDir | Out-Null
    $manifest = Invoke-RestMethod -Uri $ManifestUrl -UseBasicParsing
    Write-Host "Versao publicada: $($manifest.version)" -ForegroundColor DarkGray

    Write-Host "[2/4] A transferir e verificar $($manifest.main.file)..." -ForegroundColor Cyan
    $pacoteLocal = Join-Path $TempDir $manifest.main.file
    Invoke-WebRequest -Uri $manifest.main.url -OutFile $pacoteLocal -UseBasicParsing
    $hash = (Get-FileHash $pacoteLocal -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($hash -ne $manifest.main.sha256.ToLowerInvariant()) {
        throw "SHA-256 do pacote nao confere (esperado $($manifest.main.sha256), obtido $hash)."
    }

    Write-Host "[3/4] A preparar o ambiente..." -ForegroundColor Cyan
    Remove-LegacyNpmrc
    Stop-Motor

    Write-Host "[4/4] A instalar $Pacote@$($manifest.version)..." -ForegroundColor Green
    $npmHelp = npm install --help 2>&1 | Out-String
    if ($npmHelp -match "--allow-scripts") {
        npm install -g $pacoteLocal --force "--allow-scripts=$($manifest.allowScripts)"
    } else {
        npm install -g $pacoteLocal --force
    }
    if ($LASTEXITCODE -ne 0) { throw "Ocorreu um erro durante a instalacao via npm." }

    $instalada = (dsh --version | Out-String).Trim()
    Write-Host "`nInstalacao concluida com sucesso!" -ForegroundColor Green
    Write-Host "Versao instalada do dsh: $instalada" -ForegroundColor Cyan
}
catch {
    Write-Host "`n[ERRO] $_" -ForegroundColor Red
    exit 1
}
finally {
    Remove-Item $TempDir -Recurse -Force -ErrorAction SilentlyContinue
}
