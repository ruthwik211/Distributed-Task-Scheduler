param([string]$MavenRepository)
$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
foreach($line in Get-Content .env) {
 if($line -match '^([A-Z_]+)=(.*)$') {
  [Environment]::SetEnvironmentVariable($matches[1],$matches[2],'Process')
 }
}
$env:RUN_EXISTING_DB_TESTS='true'
$arguments=@('-B','-ntp')
if($MavenRepository) {$arguments+="-Dmaven.repo.local=$MavenRepository"}
# Requires stopped project workers and a drained backlog. Tests assert this precondition.
& mvn @arguments verify
if($LASTEXITCODE -ne 0) {throw 'Final Maven verification failed'}
$tests=@(foreach($module in 'common','scheduler','receiver') {
 foreach($file in Get-ChildItem "$module/target/surefire-reports/TEST-*.xml") {
  [xml]$report=Get-Content -Raw $file.FullName
  [pscustomobject]@{
   suite=$report.testsuite.name
   tests=[int]$report.testsuite.tests
   failures=[int]$report.testsuite.failures
   errors=[int]$report.testsuite.errors
   skipped=[int]$report.testsuite.skipped
   seconds=[double]$report.testsuite.time
  }
 }
})
$tests | ConvertTo-Json -Depth 4 | Set-Content -Encoding UTF8 benchmarks/results/final-native-tests.json
$jars=@(foreach($module in 'scheduler','receiver') {
 $file="$module/target/$module-1.0.0.jar"
 [pscustomobject]@{file=$file;sha256=(Get-FileHash $file -Algorithm SHA256).Hash.ToLowerInvariant()}
})
[pscustomobject]@{createdAt=[DateTime]::UtcNow.ToString('o');jars=$jars} |
 ConvertTo-Json -Depth 4 | Set-Content -Encoding UTF8 benchmarks/results/final-build.json
