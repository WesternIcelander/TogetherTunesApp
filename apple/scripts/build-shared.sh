#!/bin/sh
# Xcode build phase: builds the `shared` Kotlin framework for the current platform, SDK, architectures and
# configuration (Gradle reads SDK_NAME, ARCHS and CONFIGURATION from Xcode's environment) into
# shared/build/xcode-frameworks/<configuration>/<sdk>, where FRAMEWORK_SEARCH_PATHS finds it.
set -e

if [ "$OVERRIDE_KOTLIN_BUILD_IDE_SUPPORTED" = "YES" ] || [ "$TOGETHERTUNES_SKIP_GRADLE" = "YES" ]; then
    echo "Skipping the Gradle build of shared."
    exit 0
fi

# Xcode starts build phases with a minimal environment: find JDK 21 if JAVA_HOME isn't set.
if [ -z "$JAVA_HOME" ] && [ -x /usr/libexec/java_home ]; then
    JAVA_HOME="$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
    export JAVA_HOME
fi

cd "$SRCROOT/.."
# The AppStore configuration (TT_STORE_BUILD=YES, project.yml) builds the store build of shared (PLAN.md A12); a test
# build (TT_TEST_BUILD=YES on the command line) builds shared with the test builds' update check.
if [ "$TT_STORE_BUILD" = "YES" ] && [ "$TT_TEST_BUILD" = "YES" ]; then
    echo "error: TT_TEST_BUILD=YES can't be combined with the store build" >&2
    exit 1
elif [ "$TT_STORE_BUILD" = "YES" ]; then
    ./gradlew :shared:embedAndSignAppleFrameworkForXcode -Ptogethertunes.storeBuild=true
elif [ "$TT_TEST_BUILD" = "YES" ]; then
    ./gradlew :shared:embedAndSignAppleFrameworkForXcode -Ptogethertunes.testBuild=true
else
    ./gradlew :shared:embedAndSignAppleFrameworkForXcode
fi
