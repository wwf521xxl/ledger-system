# PostgreSQL semantic-layer contract, using psql only.
# Usage:
#   $env:PGPASSWORD = '...'
#   .\bench\contract_pg.ps1
# Optional: $env:PSQL = 'D:\PostgreSQL\bin\psql.exe'

$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Psql = if ($env:PSQL) { $env:PSQL } else { 'D:\PostgreSQL\bin\psql.exe' }
if (-not (Test-Path $Psql)) { throw "psql not found: $Psql" }
if (-not $env:PGPASSWORD) { throw '请先设置 $env:PGPASSWORD' }

$out = & $Psql -h 127.0.0.1 -p 5433 -U ledger -d ledger -v ON_ERROR_STOP=1 -t -A -f (Join-Path $Root 'db\contract_pg.sql')
$out | ForEach-Object { Write-Host $_ }

$mismatch = ($out | Where-Object { $_ -match '^(mismatch|period_vs_month_mismatch|latest_month_mismatch)=' }) |
    ForEach-Object { [int]($_ -replace '^[^=]+=', '') } |
    Measure-Object -Sum
if ($mismatch.Sum -ne 0) { throw "semantic contract failed: $($mismatch.Sum) mismatches" }
Write-Host 'PG semantic contract: PASS'
