# Testes em Java puro do porte do diff (LineDiff) e do auxiliar de URL (DshUrls), sem Eclipse/OSGi.
# Uso: powershell -File eclipse\test\run-tests.ps1   (JAVA_HOME apontando para um JDK 21)
$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$eclipse = Split-Path -Parent $here
$out = Join-Path $eclipse 'target\plain-tests'
$bin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { '' }
$javac = if ($bin) { Join-Path $bin 'javac.exe' } else { 'javac' }
$java = if ($bin) { Join-Path $bin 'java.exe' } else { 'java' }

New-Item -ItemType Directory -Force $out | Out-Null
$sources = @(
    "$eclipse\src\com\deepseek\everywhere\livecoding\LineDiff.java",
    "$eclipse\src\com\deepseek\everywhere\service\DshUrls.java",
    "$here\com\deepseek\everywhere\livecoding\LineDiffTest.java",
    "$here\com\deepseek\everywhere\livecoding\DiffCrossCheck.java"
)
& $javac -encoding UTF-8 --release 21 -d $out @sources
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

& $java -cp $out com.deepseek.everywhere.livecoding.LineDiffTest
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# Comparação direta com vscode/src/liveCoding/diff.js, se o Node estiver disponível.
if (Get-Command node -ErrorAction SilentlyContinue) {
    $cases = Join-Path $out 'diff-cases.txt'
    & node "$here\crosscheck-diff.js" $cases 3000
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & $java -cp $out com.deepseek.everywhere.livecoding.DiffCrossCheck $cases
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} else {
    Write-Host 'node não encontrado: comparação com diff.js ignorada'
}