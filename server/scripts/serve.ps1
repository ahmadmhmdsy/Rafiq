# Start the RafiqSham server hidden at logon (Task Scheduler).
# Logs go to <data_dir>\server.log (default %USERPROFILE%\.rafiq\server.log).
# Works with Windows PowerShell 5.1 (powershell.exe) and PowerShell 7 (pwsh.exe).
# The server itself loads <data_dir>\.env; nothing secret is written here.

$ErrorActionPreference = "Stop"
$server = Split-Path -Parent $PSScriptRoot
$dataDir = if ($env:RAFIQ_DATA_DIR) { $env:RAFIQ_DATA_DIR } else { Join-Path $HOME ".rafiq" }
New-Item -ItemType Directory -Force -Path $dataDir | Out-Null
$log = Join-Path $dataDir "server.log"
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)

function Write-Log([string]$line) {
    $stamp = Get-Date -Format o
    [System.IO.File]::AppendAllText($log, "[$stamp] $line`r`n", $utf8NoBom)
}

$uv = (Get-Command uv -ErrorAction SilentlyContinue | Select-Object -First 1).Source
if (-not $uv) {
    foreach ($candidate in @(
        (Join-Path $HOME ".local\bin\uv.exe"),
        (Join-Path $env:APPDATA "Python\Scripts\uv.exe"),
        (Join-Path $env:LOCALAPPDATA "Programs\Python\Python313\Scripts\uv.exe")
    )) {
        if (Test-Path $candidate) { $uv = $candidate; break }
    }
}
if (-not $uv) {
    Write-Log "uv.exe not found on PATH; fix PATH or edit scripts\serve.ps1"
    exit 1
}

Set-Location $server
Write-Log "starting rafiqsham serve in $server"

# Windows PowerShell 5.1 turns redirected native stderr into a terminating error while
# $ErrorActionPreference is Stop (Uvicorn logs startup INFO to stderr), so keep the native
# call out of that mode and write both streams through an explicit UTF-8 writer.
$writer = New-Object System.IO.StreamWriter($log, $true, $utf8NoBom)
$writer.AutoFlush = $true
$code = 1
try {
    $ErrorActionPreference = "Continue"
    & $uv run rafiqsham serve 2>&1 | ForEach-Object { $writer.WriteLine("$_") }
    if ($null -ne $LASTEXITCODE) { $code = $LASTEXITCODE }
} finally {
    $writer.Dispose()
}
exit $code
