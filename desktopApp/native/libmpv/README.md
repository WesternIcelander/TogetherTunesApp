# libmpv for the desktop installers

The Windows and Linux installers bundle libmpv (PLAN.md A11), so the app never depends on what is installed.
`:desktopApp:collectNativeHelpers` packs `windows-x64/` or `linux-<arch>/` (the current OS's) into the app's resources,
where `LibMpvLocator` finds it first; `checkBundledLibmpv` stops `packageMsi` / `packageLinuxDeb` / `packageLinuxRpm`
when it is missing. Nothing here but the scripts is committed.

- **Windows:** `fetch-windows.ps1` downloads a pinned shinchiro/mpv-winbuild-cmake `mpv-dev-x86_64` build (one
  self-contained `libmpv-2.dll`, about 120 MB) and checks its SHA-256. Those builds are daily and old ones disappear:
  `-Latest` takes the newest and prints its URL and hash to pin. That libmpv imports `vulkan-1.dll`, which only GPU
  drivers install (missing on VMs, with the basic display driver and on pre-Vulkan GPUs), so the script also puts
  Khronos' Vulkan loader next to it: `x64/vulkan-1.dll` and its licence (`vulkan-1-LICENSE.txt`, Apache-2.0 / MIT) from
  LunarG's pinned, hash-checked `VulkanRT-X64-<version>-Components.zip`. The app never renders with Vulkan; the loader
  only has to load. Windows finds it because JNA loads libmpv by absolute path with `LOAD_WITH_ALTERED_SEARCH_PATH`.
- **Linux:** `collect-linux.sh` copies the build machine's `libmpv.so.2` (Ubuntu 24.04's in `tools/linux-package.sh`)
  and every library it needs that a desktop may lack, with `RUNPATH=$ORIGIN`, and writes the packages' dependencies on
  the system libraries it leaves out (`deb-depends.txt`, `rpm-requires.txt`). About 200 MB unpacked, mostly FFmpeg
  and its codecs; a smaller, purpose-built libmpv is possible later.

Licences: the Windows libmpv-2.dll (mpv with its GPL parts, FFmpeg with `--enable-gpl --enable-version3`) is
GPL-3.0-or-later; Ubuntu's libmpv and FFmpeg are GPL-2.0-or-later; the Vulkan loader is Apache-2.0 (with MIT parts); the
other bundled libraries carry their own licences. The installers' `THIRD-PARTY-NOTICES.txt` describes them
(`desktopApp/packaging/notices/`; the Linux package list and copyright files from `collect-linux.sh`), with where the
corresponding source is: shinchiro's build scripts at the release's commit and the upstream sources, Ubuntu's source
packages. Handing the installers to others means making that source available (README "Third-party notices").
