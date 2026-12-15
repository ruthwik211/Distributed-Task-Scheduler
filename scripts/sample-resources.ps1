param([Parameter(Mandatory=$true)][string]$Manifest,[Parameter(Mandatory=$true)][string]$OutputFile)
$ErrorActionPreference='Stop'
while(Test-Path -LiteralPath $Manifest) {
 try {
  $config=Get-Content -Raw -LiteralPath $Manifest | ConvertFrom-Json
  $samples=@(foreach($id in $config.pids) {
   try {$process=[Diagnostics.Process]::GetProcessById([int]$id);[pscustomobject]@{pid=$id;cpuSeconds=$process.TotalProcessorTime.TotalSeconds;workingSetBytes=$process.WorkingSet64;privateBytes=$process.PrivateMemorySize64}} catch {}
  })
  [pscustomobject]@{at=[DateTime]::UtcNow.ToString('o');runId=$config.runId;processes=$samples} | ConvertTo-Json -Depth 5 -Compress | Add-Content -Encoding UTF8 -LiteralPath $OutputFile
 } catch {}
 Start-Sleep -Seconds 2
}
