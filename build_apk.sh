#!/usr/bin/env bash
set -euo pipefail

# Always run from the project root (directory containing this script)
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

BUILD_TYPE="${1:-debug}"

case "$BUILD_TYPE" in
  debug)
    TASK="assembleDebug"
    APK_PATH="app/build/outputs/apk/debug/app-debug.apk"
    ;;
  release)
    TASK="assembleRelease"
    APK_PATH="app/build/outputs/apk/release/app-release-unsigned.apk"
    ;;
  *)
    echo "Usage: $0 [debug|release]"
    exit 1
    ;;
esac

if [ ! -x "./gradlew" ]; then
  chmod +x ./gradlew
fi

echo "Building $BUILD_TYPE APK..."
./gradlew "$TASK"

if [ "$BUILD_TYPE" = "release" ] && [ -f "app/build/outputs/apk/release/app-release.apk" ]; then
  APK_PATH="app/build/outputs/apk/release/app-release.apk"
fi

echo "Done! APK located at: $SCRIPT_DIR/$APK_PATH"
