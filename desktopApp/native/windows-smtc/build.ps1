# Builds tt_smtc.dll (Release, x64) into out/, where the desktop app's build picks it up
# (:desktopApp:collectNativeHelpers puts it in the packaged app's resources) and `gradlew :desktopApp:run` finds it.
# Needs CMake 3.20+ and Visual Studio 2022 with "Desktop development with C++" (a Windows 10/11 SDK).
#   powershell -ExecutionPolicy Bypass -File desktopApp\native\windows-smtc\build.ps1
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$build = Join-Path $here 'build'
$out = Join-Path $here 'out'
cmake -S $here -B $build -A x64
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
cmake --build $build --config Release
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
New-Item -ItemType Directory -Force -Path $out | Out-Null
Copy-Item (Join-Path $build 'Release\tt_smtc.dll') (Join-Path $out 'tt_smtc.dll') -Force
Write-Host "Built $(Join-Path $out 'tt_smtc.dll')"
