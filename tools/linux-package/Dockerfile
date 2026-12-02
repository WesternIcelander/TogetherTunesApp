# The Linux build environment for the desktop packages (tools/linux-package.sh): Ubuntu 24.04 with JDK 21, the
# distribution's libmpv (bundled into the packages by desktopApp/native/libmpv/collect-linux.sh) and jpackage's tools
# for .deb (dpkg-deb, fakeroot) and .rpm (rpmbuild). The packages need glibc 2.39 or newer (Ubuntu 24.04, Debian 13,
# Fedora 40 and later).
FROM eclipse-temurin:21-jdk-noble
RUN apt-get update \
    && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
        libmpv2 patchelf binutils fakeroot rpm dpkg-dev file xdg-utils \
    && rm -rf /var/lib/apt/lists/*
