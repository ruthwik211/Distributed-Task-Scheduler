param(
 [ValidateSet('recovery','horizontal','latency','delivery','vertical','index')]
 [string[]]$Phases=@('horizontal','latency','delivery','vertical','index'),
 [string]$ResumeFrom,
 [string]$K6Path
)
$ErrorActionPreference='Continue'
Set-Location (Split-Path $PSScriptRoot -Parent)
if($K6Path) {$env:K6=$K6Path}
if($ResumeFrom) {$env:BENCHMARK_RESUME_FROM=$ResumeFrom}
New-Item -ItemType Directory -Force .local | Out-Null
foreach($phase in $Phases) {
 $stamp=[DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss')
 Write-Output "Starting $phase at $stamp"
 if($phase -eq 'index') {
  foreach($line in Get-Content .env) {
   if($line -match '^([A-Z_]+)=(.*)$') {[Environment]::SetEnvironmentVariable($matches[1],$matches[2],'Process')}
  }
  $env:PGPASSWORD=$env:DB_PASSWORD
  $psql=if($env:PSQL){$env:PSQL}else{'C:/Program Files/PostgreSQL/17/bin/psql.exe'}
  & $psql -X -q -t -A -v ON_ERROR_STOP=1 -h $env:DB_HOST -p $env:DB_PORT -U $env:DB_USERNAME -d $env:DB_NAME -f benchmarks/index-experiment.sql -o benchmarks/results/index-experiment.json
 } else {
  & node benchmarks/final-experiments.mjs $phase *> ".local/final-$phase-$stamp.log"
 }
 $code=$LASTEXITCODE
 Remove-Item Env:BENCHMARK_RESUME_FROM -ErrorAction SilentlyContinue
 if($code -ne 0){throw "$phase exited $code; inspect .local logs and saved summary before retrying"}
 Write-Output "Finished $phase"
}
& powershell -NoProfile -ExecutionPolicy Bypass -File scripts/export-benchmark-evidence.ps1
if($LASTEXITCODE -ne 0){throw 'Evidence export failed'}
& node benchmarks/export-worker-counters.mjs
if($LASTEXITCODE -ne 0){throw 'Counter export failed'}
& node benchmarks/summarize-final.mjs
if($LASTEXITCODE -ne 0){throw 'Report generation failed'}
