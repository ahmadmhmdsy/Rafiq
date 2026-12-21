# Copies Robolectric's android-all-instrumented jars from the Maven cache into a flat
# directory so Robolectric can find them even when the Windows user profile path contains a
# space (Robolectric 4.16.1 URL-encodes user.home and then fails to load the native runtime).
#
# Usage:  pwsh -File scripts\robolectric-deps.ps1 [-OutDir <dir>] [-M2 <maven repo>]
param(
    [string]$OutDir = (Join-Path (Split-Path -Parent $PSScriptRoot) ".robolectric-deps"),
    [string]$M2 = (Join-Path $env:USERPROFILE ".m2\repository")
)

$source = Join-Path $M2 "org\robolectric\android-all-instrumented"
if (-not (Test-Path $source)) {
    Write-Error "Robolectric jars not found under '$source'. Run 'gradlew testDebugUnitTest' once so Gradle downloads them, then retry."
    exit 1
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$jars = Get-ChildItem -Path $source -Recurse -Filter "android-all-instrumented-*.jar"
if ($jars.Count -eq 0) {
    Write-Error "No android-all-instrumented jars under '$source'."
    exit 1
}
$jars | Copy-Item -Destination $OutDir -Force
Write-Host "Copied $($jars.Count) Robolectric jar(s) to $OutDir"
$jars | ForEach-Object { Write-Host "  $($_.Name)" }
