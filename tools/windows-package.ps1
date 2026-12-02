# Builds the desktop app's Windows installer (PLAN.md A11), on Windows: the media-controls helper
# (desktopApp\native\windows-smtc\build.ps1), libmpv (desktopApp\native\libmpv\fetch-windows.ps1, unless it is there
# already), then `gradlew :desktopApp:packageMsi` (Compose's jpackage: the trimmed runtime, libmpv and the helper in the
# app's resources, a per-user install). The MSI lands in desktopApp\build\compose\binaries\main\msi\.
# Needs JDK 21 (JAVA_HOME or the PATH), the WiX Toolset 3.14 on the PATH (jpackage builds the MSI with candle.exe and
# light.exe), and for the helper CMake 3.20+ and Visual Studio 2022 with "Desktop development with C++". No Android SDK.
# Afterwards it runs the packaged app's self-test (libmpv, the trimmed runtime) from the app image.
#   powershell -ExecutionPolicy Bypass -File tools\windows-package.ps1 [-SkipHelper] [-FetchLibmpv]
param([switch]$SkipHelper, [switch]$FetchLibmpv)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

if (-not $SkipHelper) {
    & powershell -ExecutionPolicy Bypass -File (Join-Path $root 'desktopApp\native\windows-smtc\build.ps1')
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
$libmpv = Join-Path $root 'desktopApp\native\libmpv\windows-x64\libmpv-2.dll'
if ($FetchLibmpv -or -not (Test-Path $libmpv)) {
    & powershell -ExecutionPolicy Bypass -File (Join-Path $root 'desktopApp\native\libmpv\fetch-windows.ps1')
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
if (-not (Get-Command candle.exe -ErrorAction SilentlyContinue)) {
    throw 'WiX Toolset 3.14 not found on the PATH (candle.exe, light.exe): https://github.com/wixtoolset/wix3/releases'
}

& .\gradlew.bat --console=plain :desktopApp:packageMsi
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# The app image the MSI was made from: its launcher's self-test. The GUI launcher has no console, so its output goes
# to a file.
$app = Join-Path $root 'desktopApp\build\compose\binaries\main\app\TogetherTunes'
$log = Join-Path $env:TEMP 'togethertunes-self-test.txt'
$env:TOGETHERTUNES_APP_DATA = Join-Path $env:TEMP 'togethertunes-self-test-data'
$p = Start-Process -FilePath (Join-Path $app 'TogetherTunes.exe') -ArgumentList '--self-test' -Wait -PassThru -RedirectStandardOutput $log
Get-Content $log
Remove-Item Env:\TOGETHERTUNES_APP_DATA
if ($p.ExitCode -ne 0) { throw "Self-test failed (exit $($p.ExitCode))" }

Get-ChildItem (Join-Path $root 'desktopApp\build\compose\binaries\main\msi\*.msi') | ForEach-Object {
    Write-Host "Installer: $($_.FullName) ($([Math]::Round($_.Length / 1MB)) MB)"
}
