param([ValidateSet('api','receiver','worker')][string]$Role='api',[int]$Count=1)
$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
if(Test-Path .env) {
 foreach($line in Get-Content .env) {
  if($line -match '^([A-Z_]+)=(.*)$') { [Environment]::SetEnvironmentVariable($matches[1],$matches[2],'Process') }
 }
}
foreach($name in 'DB_HOST','DB_NAME','DB_USERNAME','DB_PASSWORD') {
 if(-not [Environment]::GetEnvironmentVariable($name)) { throw "Missing $name" }
}
New-Item -ItemType Directory -Force .local | Out-Null
if($Role -eq 'worker') {
 foreach($port in 8080,8081) {
  $health=Invoke-RestMethod "http://127.0.0.1:$port/actuator/health"
  if($health.status -ne 'UP') { throw "Service on $port is not ready" }
 }
}
for($i=0;$i -lt $Count;$i++) {
 $name="$Role-$([Guid]::NewGuid().ToString('N'))"
 $module=if($Role -eq 'receiver') {'receiver'} else {'scheduler'}
 $arguments=@('-jar',"$module/target/$module-1.0.0.jar")
 if($Role -ne 'receiver') { $arguments+="--spring.profiles.active=$Role" }
 $process=Start-Process -FilePath (Get-Command java).Source -ArgumentList $arguments -WindowStyle Hidden -PassThru -RedirectStandardOutput ".local/$name.log" -RedirectStandardError ".local/$name.err"
 [pscustomobject]@{role=$Role;pid=$process.Id;log=".local/$name.log";startedAt=[DateTime]::UtcNow.ToString('o')} | ConvertTo-Json -Compress | Add-Content .local/launched-processes.jsonl
 Write-Output "$Role PID=$($process.Id) log=.local/$name.log"
}
