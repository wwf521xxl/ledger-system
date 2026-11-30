# Materialize the deployable L2 directory from the single source of truth.
# Run from any location:
#   powershell -ExecutionPolicy Bypass -File .\server-deploy\build-l2.ps1
param([string]$Destination = '')
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Src = Join-Path $Root 'l2-agent'
$Dst = if ($Destination) { [IO.Path]::GetFullPath($Destination) } else { Join-Path $PSScriptRoot 'l2-agent' }

if (-not (Test-Path (Join-Path $Src 'app\server.py'))) {
    throw "L2 source not found: $Src"
}
if (Test-Path $Dst) {
    Remove-Item -LiteralPath $Dst -Recurse -Force
}
New-Item -ItemType Directory -Path $Dst | Out-Null
Copy-Item -Path (Join-Path $Src '*') -Destination $Dst -Recurse -Force
# Do not ship local evaluation/demo databases, runtime traces, or secrets.
foreach ($name in @('data', '__pycache__', '.env')) {
    $p = Join-Path $Dst $name
    if (Test-Path $p) { Remove-Item -LiteralPath $p -Recurse -Force }
}
Write-Host "built $Dst from $Src"
Write-Host 'Copy .env.example to .env and set the production key before installing services.'
