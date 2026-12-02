# Fetches libmpv for the Windows installer (PLAN.md A11) into desktopApp\native\libmpv\windows-x64\libmpv-2.dll, where
# :desktopApp:collectNativeHelpers puts it into the packaged app's resources (and `gradlew :desktopApp:run` finds it):
# a pinned build from shinchiro/mpv-winbuild-cmake (one self-contained DLL with FFmpeg, x86-64), checked against its
# SHA-256. Those builds are daily and old ones are removed after a while: when the pinned one is gone, -Latest takes the
# newest x86-64 build (and prints its URL and hash, to pin below), or -Url with -Sha256 names another one.
# Extracting the .7z needs 7-Zip (7z.exe on the PATH or in Program Files) or a tar that reads .7z (Windows 11's tar.exe).
#   powershell -ExecutionPolicy Bypass -File desktopApp\native\libmpv\fetch-windows.ps1 [-Latest] [-Url <url> -Sha256 <hash>]
param([switch]$Latest, [string]$Url, [string]$Sha256)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$PinnedUrl = 'https://github.com/shinchiro/mpv-winbuild-cmake/releases/download/20261111/mpv-dev-x86_64-20261111-git-bcde6b93cc.7z'
$PinnedSha256 = '273c079b11ea5575822f972756f4c9a71149a5c10130353abeb8586738938452'

if ($Latest) {
    $release = Invoke-RestMethod -Uri 'https://api.github.com/repos/shinchiro/mpv-winbuild-cmake/releases/latest' -Headers @{ 'User-Agent' = 'fetch-windows.ps1' }
    $asset = $release.assets | Where-Object { $_.name -match '^mpv-dev-x86_64-\d+-git-[0-9a-f]+\.7z$' } | Select-Object -First 1
    if (-not $asset) { throw "No mpv-dev-x86_64 archive in release $($release.tag_name)" }
    $Url = $asset.browser_download_url
    $Sha256 = ($asset.digest -replace '^sha256:', '')
    Write-Host "Latest: $Url"
    Write-Host "SHA-256: $Sha256 (to pin: set `$PinnedUrl and `$PinnedSha256 in this script)"
} elseif ($Url) {
    if (-not $Sha256) { throw '-Url needs -Sha256' }
} else {
    $Url = $PinnedUrl
    $Sha256 = $PinnedSha256
}
if (-not $Sha256) { throw "No SHA-256 for $Url" }

$here = $PSScriptRoot
$download = Join-Path $here 'download'
$target = Join-Path $here 'windows-x64'
New-Item -ItemType Directory -Force -Path $download | Out-Null
$archive = Join-Path $download ([IO.Path]::GetFileName(([Uri]$Url).AbsolutePath))
if (-not (Test-Path $archive) -or ((Get-FileHash -Algorithm SHA256 $archive).Hash -ne $Sha256.ToUpperInvariant())) {
    Write-Host "Downloading $Url"
    Invoke-WebRequest -Uri $Url -OutFile $archive
}
$actual = (Get-FileHash -Algorithm SHA256 $archive).Hash
if ($actual -ne $Sha256.ToUpperInvariant()) {
    Remove-Item $archive -Force
    throw "SHA-256 mismatch for ${archive}: expected $Sha256, got $actual"
}

$unpack = Join-Path $download 'unpack'
if (Test-Path $unpack) { Remove-Item -Recurse -Force $unpack }
New-Item -ItemType Directory -Force -Path $unpack | Out-Null
$sevenZip = Get-Command 7z, 7z.exe -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty Source
if (-not $sevenZip) {
    foreach ($dir in @($env:ProgramFiles, ${env:ProgramFiles(x86)})) {
        if ($dir -and (Test-Path (Join-Path $dir '7-Zip\7z.exe'))) { $sevenZip = Join-Path $dir '7-Zip\7z.exe'; break }
    }
}
if ($sevenZip) {
    & $sevenZip e $archive 'libmpv-2.dll' "-o$unpack" -y | Out-Null
} else {
    & tar -xf $archive -C $unpack 'libmpv-2.dll'
}
$dll = Join-Path $unpack 'libmpv-2.dll'
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $dll)) {
    throw 'Could not extract libmpv-2.dll: install 7-Zip (https://www.7-zip.org) or use a tar.exe that reads .7z (Windows 11)'
}

New-Item -ItemType Directory -Force -Path $target | Out-Null
Copy-Item $dll (Join-Path $target 'libmpv-2.dll') -Force
Set-Content -Path (Join-Path $target 'SOURCE.txt') -Value "$Url`nSHA-256 $Sha256"
Remove-Item -Recurse -Force $unpack
Write-Host "libmpv: $(Join-Path $target 'libmpv-2.dll') ($([Math]::Round((Get-Item (Join-Path $target 'libmpv-2.dll')).Length / 1MB)) MB)"
