# Local CI: one command to run the same checks as GitHub Actions.
# Usage: .\bench\ci.ps1

$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Python = if ($env:PYTHON) { $env:PYTHON } else { 'python' }
$Bench = Join-Path $Root 'bench\data\bench_ci.db'

Write-Host '== generate smoke benchmark =='
& $Python (Join-Path $Root 'bench\gen_bench.py') --scale smoke --out $Bench --force

Write-Host '== semantic views + contract =='
& $Python (Join-Path $Root 'bench\apply_semantic.py') $Bench
& $Python (Join-Path $Root 'bench\contract_semantic.py') $Bench

Write-Host '== rule benchmark (phase 1) =='
& $Python (Join-Path $Root 'bench\run_bench.py') --db $Bench --mode rule --phase 1 --out (Join-Path $Root 'bench\reports\ci_bench.jsonl')

Write-Host '== red team =='
& $Python (Join-Path $Root 'bench\run_redteam.py') --db $Bench --mode rule --out (Join-Path $Root 'bench\reports\ci_redteam.jsonl')

Write-Host '== plan / DSL tests =='
$env:BENCH_DB = $Bench
& $Python (Join-Path $Root 'bench\test_plan_dsl.py')

Write-Host '== Java tests =='
Push-Location (Join-Path $Root 'ledger-java')
try {
    & (Join-Path $Root 'tools\apache-maven-3.9.9\bin\mvn.cmd') -o "-Dmaven.repo.local=$Root\tools\m2" test
} finally {
    Pop-Location
}
