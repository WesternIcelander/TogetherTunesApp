#!/bin/bash
# Collects libmpv for the Linux packages (PLAN.md A11) into desktopApp/native/libmpv/linux-<arch>/: the system's
# libmpv.so.2 (client API 2.x, e.g. Ubuntu's libmpv2) and every library it needs that a desktop Linux may lack (FFmpeg,
# its codecs, libass, libplacebo, ...), each with its RUNPATH set to $ORIGIN so they find one another. Libraries every
# desktop has and that must match the running system (glibc, the graphics, sound, font and GLib stacks, X11/Wayland,
# systemd, TLS) are left out (EXCLUDE below); the .deb's dependencies list them, and the .rpm's are generated from them.
# For the third-party notices it also writes licenses/ (each bundled library's package's copyright file, and the
# common licence texts they refer to) and NOTICES-packages.txt (package, version, source package and licences), read by
# :desktopApp:generateThirdPartyNotices; without dpkg (not a Debian/Ubuntu build machine) it stops there.
# Run on the Linux that builds the packages (tools/linux-package.sh does it in Docker); needs libmpv2, patchelf, binutils (objdump) and ldd.
#   desktopApp/native/libmpv/collect-linux.sh [--lib /path/to/libmpv.so.2]
set -euo pipefail
cd "$(dirname "$0")"
if [ "${1:-}" = "--help" ]; then sed -n '2,8p' "$0"; exit 0; fi
LIB=
if [ "${1:-}" = "--lib" ]; then LIB=$2; fi
if [ -z "$LIB" ]; then
    LIB=$(/sbin/ldconfig -p | awk '/libmpv\.so\.2 / && /x86-64|AArch64|aarch64/ { print $NF; exit }')
fi
[ -n "$LIB" ] && [ -f "$LIB" ] || { echo "collect-linux: libmpv.so.2 not found (install libmpv2, or pass --lib)" >&2; exit 1; }
command -v patchelf >/dev/null || { echo "collect-linux: patchelf is missing" >&2; exit 1; }
case "$(uname -m)" in
    x86_64) ARCH=x64 ;;
    aarch64|arm64) ARCH=arm64 ;;
    *) echo "collect-linux: unsupported architecture $(uname -m)" >&2; exit 1 ;;
esac
OUT=linux-$ARCH

# Sonames (extended regular expressions, whole name) that stay with the system.
EXCLUDE=(
    # glibc and the compiler's runtime
    'ld-linux.*' 'libc\.so\..*' 'libm\.so\..*' 'libmvec\.so\..*' 'libdl\.so\..*' 'libpthread\.so\..*' 'librt\.so\..*'
    'libresolv\.so\..*' 'libutil\.so\..*' 'libanl\.so\..*' 'libstdc\+\+\.so\..*' 'libgcc_s\.so\..*' 'libatomic\.so\..*'
    'libgomp\.so\..*'
    # graphics: Mesa / the GPU driver's libraries must be the system's own
    'libGL.*' 'libEGL\.so\..*' 'libOpenGL\.so\..*' 'libgbm\.so\..*' 'libdrm.*' 'libvulkan\.so\..*'
    # X11 and Wayland
    'libX11.*' 'libxcb.*' 'libXau\.so\..*' 'libXdmcp\.so\..*' 'libXext\.so\..*' 'libXrender\.so\..*' 'libXfixes\.so\..*'
    'libXi\.so\..*' 'libwayland-.*' 'libxkbcommon.*'
    # sound servers' client libraries (must speak the running server's protocol)
    'libasound\.so\..*' 'libpulse.*' 'libpipewire-.*'
    # fonts and text: their configuration belongs to the system
    'libfontconfig\.so\..*' 'libfreetype\.so\..*' 'libharfbuzz.*' 'libexpat\.so\..*' 'libz\.so\..*' 'libpng16\.so\..*'
    'libgraphite2\.so\..*' 'libbrotli.*'
    # GLib, GTK's drawing stack and the image loaders they configure
    'libglib-2\.0\.so\..*' 'libgobject-2\.0\.so\..*' 'libgio-2\.0\.so\..*' 'libgmodule-2\.0\.so\..*'
    'libgthread-2\.0\.so\..*' 'libcairo.*' 'libpango.*' 'libgdk_pixbuf.*' 'librsvg-2\.so\..*' 'libpixman-1\.so\..*'
    'libthai\.so\..*' 'libdatrie\.so\..*' 'libffi\.so\..*' 'libpcre2-.*' 'libmount\.so\..*' 'libblkid\.so\..*'
    'libselinux\.so\..*'
    # system services and security
    'libsystemd\.so\..*' 'libudev\.so\..*' 'libdbus-1\.so\..*' 'libcap\.so\..*' 'libseccomp\.so\..*'
    'libssl\.so\..*' 'libcrypto\.so\..*' 'libgnutls\.so\..*' 'libnettle\.so\..*' 'libhogweed\.so\..*' 'libgmp\.so\..*'
    'libp11-kit\.so\..*' 'libidn2\.so\..*' 'libunistring\.so\..*' 'libtasn1\.so\..*' 'libgssapi_krb5\.so\..*'
    'libkrb5.*' 'libk5crypto\.so\..*' 'libcom_err\.so\..*' 'libkeyutils\.so\..*'
    # compression every distribution ships
    'liblzma\.so\..*' 'libzstd\.so\..*' 'liblz4\.so\..*'
)
excluded() {
    local name=$1 re
    for re in "${EXCLUDE[@]}"; do
        if [[ $name =~ ^${re}$ ]]; then return 0; fi
    done
    return 1
}

rm -rf "$OUT"
mkdir -p "$OUT"
# Where the system's loader finds each library of libmpv's closure (ldd lists all of it).
declare -A PATHS
while read -r name path; do PATHS[$name]=$path; done < <(ldd "$LIB" | awk '$2 == "=>" { print $1, $3 }')
# Walks the direct dependencies (DT_NEEDED) from libmpv, stopping at the system's libraries, so what only they need
# (e.g. PulseAudio's own helpers) stays out.
declare -A SEEN
ORIGINS=("$LIB")
queue=("$LIB")
kept=0
skipped=()
while [ ${#queue[@]} -gt 0 ]; do
    file=${queue[0]}
    queue=("${queue[@]:1}")
    for name in $(objdump -p "$file" | awk '$1 == "NEEDED" { print $2 }'); do
        [ -z "${SEEN[$name]:-}" ] || continue
        SEEN[$name]=1
        if excluded "$name"; then skipped+=("$name"); continue; fi
        path=${PATHS[$name]:-}
        [ -n "$path" ] && [ -f "$path" ] || { echo "collect-linux: $name not found" >&2; exit 1; }
        cp -L "$path" "$OUT/$name"
        ORIGINS+=("$path")
        kept=$((kept + 1))
        queue+=("$path")
    done
done
cp -L "$LIB" "$OUT/libmpv.so.2"
chmod 644 "$OUT"/*
for f in "$OUT"/*; do
    patchelf --set-rpath '$ORIGIN' "$f"
done

# Every bundled library must resolve (within the folder or on the system), and the bundled ones from the folder.
missing=$(cd "$OUT" && for f in *; do LD_LIBRARY_PATH= ldd "./$f" | grep 'not found' || true; done | sort -u)
if [ -n "$missing" ]; then echo "collect-linux: unresolved: $missing" >&2; exit 1; fi
leaked=$(LD_LIBRARY_PATH= ldd "$OUT/libmpv.so.2" | awk '$2 == "=>" { print $1, $3 }' | while read -r name path; do
    if [ -f "$OUT/$name" ] && [[ $path != "$(pwd)/$OUT/"* ]]; then echo "$name ($path)"; fi
done)
if [ -n "$leaked" ]; then echo "collect-linux: not taken from the bundle: $leaked" >&2; exit 1; fi

# The packages' dependencies on what was left to the system (jpackage's --linux-package-deps, read by
# :desktopApp:packageLinuxDeb / packageLinuxRpm): sonames for the .rpm (any RPM distribution resolves them), and the
# packages that hold them here for the .deb (Debian and Ubuntu names; where dpkg is missing, the .deb gets none).
printf '%s\n' "${skipped[@]}" | grep -v '^ld-linux' | sort -u | sed 's/$/()(64bit)/' | paste -sd, - | sed 's/,/, /g' \
    > "$OUT/rpm-requires.txt"
if command -v dpkg >/dev/null; then
    for name in "${skipped[@]}"; do
        [ -n "${PATHS[$name]:-}" ] || continue  # the dynamic loader itself
        path=$(readlink -f "${PATHS[$name]}")
        dpkg -S "$path" 2>/dev/null || dpkg -S "${path#/usr}" 2>/dev/null || dpkg -S "/usr$path" 2>/dev/null \
            || { echo "collect-linux: no package holds $path" >&2; exit 1; }
    done | cut -d: -f1 | sort -u | paste -sd, - | sed 's/,/, /g' > "$OUT/deb-depends.txt"
else
    : > "$OUT/deb-depends.txt"
fi
echo "collect-linux: .deb depends on $(cat "$OUT/deb-depends.txt")"

# The notices: which package each bundled library comes from, its source package (where the corresponding source is)
# and licences, and the package's copyright file. Without dpkg there is no way to tell, so the packaging stops.
command -v dpkg-query >/dev/null || { echo "collect-linux: dpkg is needed for the third-party notices" >&2; exit 1; }
mkdir -p "$OUT/licenses/common-licenses"
packages=$(for path in "${ORIGINS[@]}"; do
    real=$(readlink -f "$path")
    dpkg -S "$real" 2>/dev/null || dpkg -S "${real#/usr}" 2>/dev/null || dpkg -S "/usr$real" 2>/dev/null \
        || { echo "collect-linux: no package holds $real" >&2; exit 1; }
done | cut -d: -f1 | sort -u)
{
    echo "Bundled packages (Ubuntu 24.04): package version, source package version, licences (from its copyright file)"
    echo
    for pkg in $packages; do
        info=$(dpkg-query -W -f='${Package} ${Version} ${source:Package} ${source:Version}' "$pkg")
        read -r name version src srcversion <<< "$info"
        copyright=/usr/share/doc/$pkg/copyright
        [ -f "$copyright" ] || { echo "collect-linux: $copyright is missing" >&2; exit 1; }
        cp "$copyright" "$OUT/licenses/$pkg.copyright"
        # DEP-5 copyright files name their licences on License: lines; older ones don't.
        licences=$({ grep -h '^License:' "$copyright" || true; } | sed 's/^License:[[:space:]]*//' | sed 's/[[:space:]]*$//' | sort -u | paste -sd, - | sed 's/,/, /g')
        [ -n "$licences" ] || licences="see licenses/$pkg.copyright"
        echo "  $name $version (source: $src $srcversion): $licences"
        # The common licence texts it refers to (/usr/share/common-licenses/GPL-2 etc.), which other systems lack.
        { grep -o '/usr/share/common-licenses/[A-Za-z0-9.+_-]*' "$copyright" || true; } | sed 's/[.]$//' | sort -u | while read -r ref; do
            if [ -f "$ref" ]; then cp -L "$ref" "$OUT/licenses/common-licenses/"; fi
        done
    done
} > "$OUT/NOTICES-packages.txt"
echo "collect-linux: notices for $(echo "$packages" | wc -w) packages in $OUT/NOTICES-packages.txt and $OUT/licenses/"

size=$(du -sh "$OUT" | cut -f1)
echo "collect-linux: $LIB and $kept libraries in $(pwd)/$OUT ($size); left to the system: ${#skipped[@]}"
