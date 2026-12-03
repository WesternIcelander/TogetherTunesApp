# Builds the desktop app's Windows installer (PLAN.md A11), on Windows: the media-controls helper
# (desktopApp\native\windows-smtc\build.ps1), libmpv and the Vulkan loader it imports
# (desktopApp\native\libmpv\fetch-windows.ps1, unless both are there already), then `gradlew :desktopApp:createDistributable
# :desktopApp:packageMsi` (Compose's jpackage: the trimmed runtime, libmpv and the helper in the
# app's resources, a per-user install). The MSI lands in desktopApp\build\compose\binaries\main\msi\.
# Needs JDK 21 (JAVA_HOME or the PATH), the WiX Toolset 3.14 on the PATH or in %WIX%\bin (jpackage builds the MSI with candle.exe and
# light.exe), and for the helper CMake 3.20+ and Visual Studio 2022 with "Desktop development with C++". No Android SDK.
# Afterwards it checks the app image (binaries\main\app\TogetherTunes, the same runtime, jars and resources the MSI is
# made from; packageMsi alone doesn't leave it there) has libmpv-2.dll, vulkan-1.dll and (unless -SkipHelper)
# tt_smtc.dll in app\resources, and runs its self-test (libmpv, playback, the trimmed runtime).
#   powershell -ExecutionPolicy Bypass -File tools\windows-package.ps1 [-SkipHelper] [-FetchLibmpv]
param([switch]$SkipHelper, [switch]$FetchLibmpv)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

if (-not $SkipHelper) {
    & powershell -ExecutionPolicy Bypass -File (Join-Path $root 'desktopApp\native\windows-smtc\build.ps1')
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
$libmpvDir = Join-Path $root 'desktopApp\native\libmpv\windows-x64'
if ($FetchLibmpv -or -not (Test-Path (Join-Path $libmpvDir 'libmpv-2.dll')) -or -not (Test-Path (Join-Path $libmpvDir 'vulkan-1.dll'))) {
    & powershell -ExecutionPolicy Bypass -File (Join-Path $root 'desktopApp\native\libmpv\fetch-windows.ps1')
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
# WiX 3.14's installer sets WIX (its folder) but doesn't add bin\ to the PATH, where jpackage looks for it.
if (-not (Get-Command candle.exe -ErrorAction SilentlyContinue) -and $env:WIX -and (Test-Path (Join-Path $env:WIX 'bin\candle.exe'))) {
    $env:PATH = (Join-Path $env:WIX 'bin') + ';' + $env:PATH
}
if (-not (Get-Command candle.exe -ErrorAction SilentlyContinue)) {
    throw 'WiX Toolset 3.14 not found (candle.exe, light.exe on the PATH or in %WIX%\bin): https://github.com/wixtoolset/wix3/releases'
}

& .\gradlew.bat --console=plain :desktopApp:createDistributable :desktopApp:packageMsi
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# The app image (createDistributable; packageMsi builds the MSI from its own copy): the native libraries in its
# resources, then its launcher's self-test. The GUI launcher has no console, so its output goes to a file.
$app = Join-Path $root 'desktopApp\build\compose\binaries\main\app\TogetherTunes'
$resources = Join-Path $app 'app\resources'
$expected = @('libmpv-2.dll', 'vulkan-1.dll')
if (-not $SkipHelper) { $expected += 'tt_smtc.dll' }
$missing = @($expected | Where-Object { -not (Test-Path (Join-Path $resources $_)) })
if ($missing.Count -gt 0) { throw "Missing from ${resources}: $($missing -join ', ')" }
Write-Host "App image resources: $($expected -join ', ')"
$log = Join-Path $env:TEMP 'togethertunes-self-test.txt'
$env:TOGETHERTUNES_APP_DATA = Join-Path $env:TEMP 'togethertunes-self-test-data'
$p = Start-Process -FilePath (Join-Path $app 'TogetherTunes.exe') -ArgumentList '--self-test' -Wait -PassThru -RedirectStandardOutput $log
Get-Content $log
Remove-Item Env:\TOGETHERTUNES_APP_DATA
if ($p.ExitCode -ne 0) { throw "Self-test failed (exit $($p.ExitCode))" }

Get-ChildItem (Join-Path $root 'desktopApp\build\compose\binaries\main\msi\*.msi') | ForEach-Object {
    Write-Host "Installer: $($_.FullName) ($([Math]::Round($_.Length / 1MB)) MB)"
}
