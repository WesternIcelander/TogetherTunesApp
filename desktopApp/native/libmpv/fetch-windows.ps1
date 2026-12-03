# Fetches libmpv for the Windows installer (PLAN.md A11) into desktopApp\native\libmpv\windows-x64\libmpv-2.dll, where
# :desktopApp:collectNativeHelpers puts it into the packaged app's resources (and `gradlew :desktopApp:run` finds it):
# a pinned build from shinchiro/mpv-winbuild-cmake (one self-contained DLL with FFmpeg, x86-64), checked against its
# SHA-256. Those builds are daily and old ones are removed after a while: when the pinned one is gone, -Latest takes the
# newest x86-64 build (and prints its URL and hash, to pin below), or -Url with -Sha256 names another one.
# Extracting the .7z needs 7-Zip (7z.exe on the PATH or in Program Files) or a tar that reads .7z (Windows 11's tar.exe).
# Also fetches the Vulkan loader (vulkan-1.dll, Khronos' official loader as LunarG's Vulkan Runtime ships it; Apache-2.0
# / MIT, its licence text as vulkan-1-LICENSE.txt) into the same folder: this libmpv imports vulkan-1.dll, which only GPU
# drivers install, so without it the DLL doesn't load on VMs, the basic display driver or pre-Vulkan GPUs. The app never
# renders with Vulkan; the loader only has to be loadable. Windows finds it next to libmpv-2.dll because JNA loads a DLL
# given by absolute path with LOAD_WITH_ALTERED_SEARCH_PATH (the DLL's own folder is searched for its imports).
#   powershell -ExecutionPolicy Bypass -File desktopApp\native\libmpv\fetch-windows.ps1 [-Latest] [-Url <url> -Sha256 <hash>]
param([switch]$Latest, [string]$Url, [string]$Sha256)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

# Re-pinning means updating desktopApp/packaging/notices/windows.txt too (the build's licence, its commits and where
# its source is); :desktopApp:checkBundledLibmpv refuses to package a libmpv that file doesn't name.
$PinnedUrl = 'https://github.com/shinchiro/mpv-winbuild-cmake/releases/download/20261111/mpv-dev-x86_64-20261111-git-bcde6b93cc.7z'
$PinnedSha256 = '273c079b11ea5575822f972756f4c9a71149a5c10130353abeb8586738938452'

# The Vulkan Runtime's components zip (x64 and x86 loaders and vulkaninfo, with .pdbs, and the licence), pinned.
$VulkanVersion = '1.4.363.0'
$VulkanUrl = "https://sdk.lunarg.com/sdk/download/$VulkanVersion/windows/VulkanRT-X64-$VulkanVersion-Components.zip"
$VulkanSha256 = 'a25a927aa8b9f0371048f1861cf88ac3b9bc9b1fb332c42d897c8ab32695769a'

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

# The Vulkan loader, next to libmpv-2.dll.
$vkArchive = Join-Path $download "VulkanRT-X64-$VulkanVersion-Components.zip"
if (-not (Test-Path $vkArchive) -or ((Get-FileHash -Algorithm SHA256 $vkArchive).Hash -ne $VulkanSha256.ToUpperInvariant())) {
    Write-Host "Downloading $VulkanUrl"
    Invoke-WebRequest -Uri $VulkanUrl -OutFile $vkArchive
}
$actual = (Get-FileHash -Algorithm SHA256 $vkArchive).Hash
if ($actual -ne $VulkanSha256.ToUpperInvariant()) {
    Remove-Item $vkArchive -Force
    throw "SHA-256 mismatch for ${vkArchive}: expected $VulkanSha256, got $actual"
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($vkArchive)
try {
    $wanted = @{
        "VulkanRT-X64-$VulkanVersion-Components/x64/vulkan-1.dll" = 'vulkan-1.dll'
        "VulkanRT-X64-$VulkanVersion-Components/VulkanRT-License.txt" = 'vulkan-1-LICENSE.txt'
    }
    foreach ($name in $wanted.Keys) {
        $entry = $zip.GetEntry($name)
        if (-not $entry) { throw "$name is not in $vkArchive" }
        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, (Join-Path $target $wanted[$name]), $true)
    }
} finally {
    $zip.Dispose()
}
Add-Content -Path (Join-Path $target 'SOURCE.txt') -Value "$VulkanUrl`nSHA-256 $VulkanSha256 (x64/vulkan-1.dll, VulkanRT-License.txt)"
Write-Host "Vulkan loader: $(Join-Path $target 'vulkan-1.dll') ($((Get-Item (Join-Path $target 'vulkan-1.dll')).VersionInfo.FileVersion))"
