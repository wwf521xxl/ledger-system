# Run on the OLD Windows server, as Administrator.
# Stops the Java service, dumps the database, copies uploads, then tells you the scp commands.

$ErrorActionPreference = 'Stop'
$Root = 'D:\LedgerServer'
$Nssm = Join-Path $Root 'tools\nssm.exe'
$Out  = 'D:\migrate'

New-Item -ItemType Directory -Force -Path $Out | Out-Null

$pg = 'C:\Program Files\PostgreSQL\18\bin'
if (-not (Test-Path (Join-Path $pg 'pg_dump.exe'))) { $pg = 'C:\Program Files\PostgreSQL\17\bin' }
if (-not (Test-Path (Join-Path $pg 'pg_dump.exe'))) { throw 'pg_dump.exe not found' }

Write-Host '[1/3] Stopping LedgerJava ...'
& $Nssm stop LedgerJava | Out-Null

Write-Host '[2/3] Dumping database ... (enter ledger_admin password)'
$sec = Read-Host 'ledger_admin password' -AsSecureString
$bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
try {
  $env:PGPASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
  & (Join-Path $pg 'pg_dump.exe') -h 127.0.0.1 -p 5433 -U ledger_admin -Fc -Z6 -d ledger -f (Join-Path $Out 'ledger.dump')
  if ($LASTEXITCODE -ne 0) { throw 'pg_dump failed' }
} finally {
  Remove-Item Env:PGPASSWORD -ErrorAction SilentlyContinue
  [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
}

Write-Host '[3/3] Copying uploads ...'
robocopy (Join-Path $Root 'data\uploads') (Join-Path $Out 'uploads') /MIR /NFL /NDL /NJH /NJS | Out-Null

Get-ChildItem $Out | Select-Object Name, Length | Format-Table -AutoSize

Write-Host ''
Write-Host 'Upload from your PC:'
Write-Host "  scp -r $Out\ledger.dump root@SERVER_IP:/tmp/"
Write-Host "  scp -r $Out\uploads     root@SERVER_IP:/opt/ledger/data/"
Write-Host ''
Write-Host 'Rollback (old server) if needed:'
Write-Host "  & '$Nssm' start LedgerJava"
