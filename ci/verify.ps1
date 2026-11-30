# One-command local verification. No production data is written.
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

$Mvn = Join-Path $Root 'tools\apache-maven-3.9.9\bin\mvn.cmd'
if (-not (Test-Path $Mvn)) { $Mvn = 'mvn' }
$Repo = Join-Path $Root 'tools\m2'
$Py = if (Test-Path 'D:\Anaconda\envs\llm_conda\python.exe') {
    'D:\Anaconda\envs\llm_conda\python.exe'
} elseif (Test-Path 'D:\Anaconda\python.exe') {
    'D:\Anaconda\python.exe'
} else {
    'python'
}

Write-Host '== Java =='
& $Mvn -f (Join-Path $Root 'ledger-java\pom.xml') "-Dmaven.repo.local=$Repo" test
if ($LASTEXITCODE -ne 0) { throw 'Java tests failed' }

Write-Host '== Python regression =='
foreach ($script in @(
    'bench\test_period_derivation.py',
    'bench\test_plan_enforcement.py',
    'bench\test_trace_rotation.py'
)) {
    & $Py $script
    if ($LASTEXITCODE -ne 0) { throw "failed: $script" }
}

if ($env:PGPASSWORD) {
    Write-Host '== PostgreSQL semantic contract =='
    & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Root 'bench\contract_pg.ps1')
    if ($LASTEXITCODE -ne 0) { throw 'PG contract failed' }
} else {
    Write-Host 'PG contract skipped (PGPASSWORD not set)'
}

Write-Host 'ALL VERIFY PASS'
exit 0
