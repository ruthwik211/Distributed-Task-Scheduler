param([string]$Destination, [switch]$Force)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
Add-Type -AssemblyName System.IO.Compression
$root = [IO.Path]::GetFullPath((Split-Path $PSScriptRoot -Parent))
if (-not $Destination) { $Destination = Join-Path $root '.dist/Distributed-Task-Scheduler-source.zip' }
$destinationPath = [IO.Path]::GetFullPath($Destination)
if ((Test-Path -LiteralPath $destinationPath) -and -not $Force) { throw 'Destination exists; pass -Force to replace this generated archive.' }
$rootFiles = @('README.md','pom.xml','mvnw','mvnw.cmd','.gitattributes','.gitignore','.dockerignore','.env.example','Dockerfile','compose.yaml')
$files = @(Get-ChildItem -LiteralPath $root -Recurse -File -Force | Where-Object {
    $relative = $_.FullName.Substring($root.Length + 1).Replace('\','/')
    # Deliberate allowlist, independent of Git tracking and the caller's zip program.
    ($rootFiles -contains $relative) -or
    ($relative -eq '.mvn/wrapper/maven-wrapper.properties') -or
    ($relative -match '^(common|scheduler|receiver)/pom\.xml$') -or
    ($relative -match '^(common|scheduler|receiver)/src/(main|test)/(java/.+\.java|resources/.+\.(properties|yml|yaml|sql))$') -or
    ($relative -match '^docs/[^/]+\.md$') -or
    ($relative -match '^scripts/[^/]+\.ps1$') -or
    ($relative -match '^benchmarks/[^/]+\.(mjs|js|sql)$') -or
    ($relative -match '^benchmarks/results/[^/]+\.(json|txt)$') -or
    ($relative -match '^benchmarks/results/[^/]+/(summary\.json|resources\.jsonl|database-resources\.jsonl|suspend-resume\.txt|final-[^/]+-k6\.(json|txt))$')
})
$directory = Split-Path $destinationPath -Parent
[IO.Directory]::CreateDirectory($directory) | Out-Null
$temporary = Join-Path $directory ([IO.Path]::GetRandomFileName() + '.zip')
try {
    $archive = [IO.Compression.ZipFile]::Open($temporary, [IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($file in $files) {
            $entry = 'Distributed-Task-Scheduler/' + $file.FullName.Substring($root.Length + 1).Replace('\','/')
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $file.FullName, $entry) | Out-Null
        }
    } finally { $archive.Dispose() }
    $check = [IO.Compression.ZipFile]::OpenRead($temporary)
    try {
        if ($check.Entries.Count -ne $files.Count) { throw 'Archive count mismatch' }
        foreach ($entry in $check.Entries) {
            if ($entry.FullName -match '(^|/)(\.git|\.local|\.tools|target|\.m2)(/|$)|(^|/)\.env($|\.(?!example$))|\.(jar|class|log)$') {
                throw "Forbidden archive entry: $($entry.FullName)"
            }
        }
    } finally { $check.Dispose() }
    Move-Item -LiteralPath $temporary -Destination $destinationPath -Force
    [pscustomobject]@{Path=$destinationPath; Files=$files.Count; Bytes=(Get-Item -LiteralPath $destinationPath).Length; SHA256=(Get-FileHash -LiteralPath $destinationPath -Algorithm SHA256).Hash}
} finally {
    if (Test-Path -LiteralPath $temporary) { Remove-Item -LiteralPath $temporary }
}
