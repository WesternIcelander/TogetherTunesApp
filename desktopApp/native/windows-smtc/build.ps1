# Builds tt_smtc.dll (Release, x64) into out/, where the desktop app's build picks it up
# (:desktopApp:collectNativeHelpers puts it in the packaged app's resources) and `gradlew :desktopApp:run` finds it.
# Needs Visual Studio 2022 (or its Build Tools) with "Desktop development with C++" (a Windows 10/11 SDK), and CMake
# 3.20+: the one on the PATH, else the one Visual Studio bundles ("C++ CMake tools for Windows"), found with vswhere,
# so this runs from a plain PowerShell as well as from Developer PowerShell.
#   powershell -ExecutionPolicy Bypass -File desktopApp\native\windows-smtc\build.ps1
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$build = Join-Path $here 'build'
$out = Join-Path $here 'out'

function Find-CMake {
    $onPath = Get-Command cmake -ErrorAction SilentlyContinue
    if ($onPath) { return $onPath.Source }
    $vswhere = Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio\Installer\vswhere.exe'
    if (Test-Path $vswhere) {
        $vs = & $vswhere -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
        if ($vs) {
            $bundled = Join-Path $vs 'Common7\IDE\CommonExtensions\Microsoft\CMake\CMake\bin\cmake.exe'
            if (Test-Path $bundled) { return $bundled }
        } else {
            throw "Visual Studio 2022 with C++ isn't installed. Install the Build Tools with 'Desktop development with C++':`n  winget install --id Microsoft.VisualStudio.2022.BuildTools -e --override `"--passive --wait --add Microsoft.VisualStudio.Workload.VCTools --includeRecommended`""
        }
    }
    throw "CMake wasn't found (not on the PATH, and not bundled with Visual Studio). Install it with:`n  winget install --id Kitware.CMake -e`nthen open a new PowerShell and run this script again."
}

$cmake = Find-CMake
Write-Host "Using $cmake"
& $cmake -S $here -B $build -A x64
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& $cmake --build $build --config Release
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
New-Item -ItemType Directory -Force -Path $out | Out-Null
Copy-Item (Join-Path $build 'Release\tt_smtc.dll') (Join-Path $out 'tt_smtc.dll') -Force
Write-Host "Built $(Join-Path $out 'tt_smtc.dll')"
