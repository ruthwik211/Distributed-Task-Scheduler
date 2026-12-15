param([Parameter(Mandatory=$true)][int]$ProcessId,
      [Parameter(Mandatory=$true)][ValidateSet('Suspend','Resume')][string]$Action)
$ErrorActionPreference='Stop'
# Used only with a PID recorded by the benchmark's own Java child launcher.
Add-Type @'
using System;
using System.Runtime.InteropServices;
public static class BenchmarkProcessControl {
 [DllImport("kernel32.dll", SetLastError=true)] public static extern IntPtr OpenProcess(uint access, bool inherit, int id);
 [DllImport("kernel32.dll")] public static extern bool CloseHandle(IntPtr handle);
 [DllImport("ntdll.dll")] public static extern int NtSuspendProcess(IntPtr handle);
 [DllImport("ntdll.dll")] public static extern int NtResumeProcess(IntPtr handle);
}
'@
$handle=[BenchmarkProcessControl]::OpenProcess(0x0800,$false,$ProcessId)
if($handle -eq [IntPtr]::Zero){throw 'Cannot open the selected benchmark process'}
try {
 $status=if($Action -eq 'Suspend'){[BenchmarkProcessControl]::NtSuspendProcess($handle)}else{[BenchmarkProcessControl]::NtResumeProcess($handle)}
 if($status -ne 0){throw "Process operation failed with NTSTATUS $status"}
 [pscustomobject]@{pid=$ProcessId;action=$Action;at=[DateTime]::UtcNow.ToString('o')} | ConvertTo-Json -Compress
} finally {[BenchmarkProcessControl]::CloseHandle($handle) | Out-Null}
