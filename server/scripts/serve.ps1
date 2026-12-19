# Start the Rafiq server hidden at logon (Task Scheduler).
# Logs go to <data_dir>\server.log (default %USERPROFILE%\.rafiq\server.log).
# The server itself loads <data_dir>\.env; nothing secret is written here.

$ErrorActionPreference = "Stop"
$server = Split-Path -Parent $PSScriptRoot
$dataDir = if ($env:RAFIQ_DATA_DIR) { $env:RAFIQ_DATA_DIR } else { Join-Path $HOME ".rafiq" }
New-Item -ItemType Directory -Force -Path $dataDir | Out-Null
$log = Join-Path $dataDir "server.log"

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
    Add-Content -Path $log -Value "[$(Get-Date -Format o)] uv.exe not found on PATH; fix PATH or edit scripts\serve.ps1"
    exit 1
}

Set-Location $server
Add-Content -Path $log -Value "[$(Get-Date -Format o)] starting rafiq serve in $server"
& $uv run rafiq serve *>> $log
exit $LASTEXITCODE
