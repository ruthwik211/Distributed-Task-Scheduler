$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
foreach($line in Get-Content .env) {
 if($line -match '^([A-Z_]+)=(.*)$'){[Environment]::SetEnvironmentVariable($matches[1],$matches[2],'Process')}
}
$env:PGPASSWORD=$env:DB_PASSWORD
$sql=@'
SELECT json_agg(r) FROM (
 SELECT t.run_id,min(a.started_at) AS first_start,max(t.completed_at) AS last_completion,
 count(DISTINCT t.id) AS tasks,
 count(DISTINCT t.id) FILTER (WHERE t.status='SUCCEEDED') AS successful,
 count(DISTINCT t.id) FILTER (WHERE t.status IN ('PENDING','RUNNING')) AS unfinished
 FROM scheduler.tasks t LEFT JOIN scheduler.task_attempts a ON a.task_id=t.id
 WHERE starts_with(t.run_id,'final-')
 GROUP BY t.run_id
) r;
'@
$sql | & 'C:/Program Files/PostgreSQL/17/bin/psql.exe' -X -q -t -A -h $env:DB_HOST -p $env:DB_PORT -U $env:DB_USERNAME -d $env:DB_NAME -v ON_ERROR_STOP=1 -o benchmarks/results/final-windows.json
if($LASTEXITCODE -ne 0){throw 'Evidence export failed'}
