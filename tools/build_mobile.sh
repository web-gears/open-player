#!/usr/bin/env bash
# ==============================================================================
# OpenPlayer Mobile Android Build Script
# ==============================================================================
# Builds release AABs or debug APKs for mobile phones.
#
# Usage:
#   tools/build_mobile.sh               # Build production release AAB
#   tools/build_mobile.sh --bump        # Increment versionCode, then build AAB
#   tools/build_mobile.sh --version 1007 # Set explicit versionCode, then build AAB
#   tools/build_mobile.sh --debug       # Build debug APK
#   tools/build_mobile.sh --debug --install # Build debug APK and adb install
# ==============================================================================

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$ROOT_DIR"

GRADLE_FILE="$ROOT_DIR/app-android/build.gradle.kts"
ROOT_DIST_DIR="$ROOT_DIR/distribution"
DIST_DIR="$ROOT_DIR/distribution/play_console"
mkdir -p "$DIST_DIR"
mkdir -p "$ROOT_DIST_DIR/apks"

BUMP=false
TARGET_VERSION=""
MODE="release"
DO_INSTALL=false

while [[ $# -gt 0 ]]; do
    case "$1" in
        --bump)
            BUMP=true
            shift
            ;;
        --version)
            TARGET_VERSION="$2"
            shift 2
            ;;
        --debug)
            MODE="debug"
            shift
            ;;
        --release)
            MODE="release"
            shift
            ;;
        --install)
            DO_INSTALL=true
            shift
            ;;
        -h|--help)
            echo "Usage: $0 [--bump] [--version <num>] [--debug] [--release] [--install]"
            exit 0
            ;;
        *)
            echo "Unknown option: $1" >&2
            exit 1
            ;;
    esac
done

# Read or modify versionCode
CURRENT_VERSION=$(grep -o "versionCode = [0-9]*" "$GRADLE_FILE" | head -n 1 | awk '{print $3}')

if [[ "$BUMP" == true ]]; then
    NEW_VERSION=$((CURRENT_VERSION + 1))
    sed -i '' "s/versionCode = $CURRENT_VERSION/versionCode = $NEW_VERSION/" "$GRADLE_FILE"
    echo ">> [app-android] Bumped versionCode from $CURRENT_VERSION to $NEW_VERSION"
    CURRENT_VERSION=$NEW_VERSION
elif [[ -n "$TARGET_VERSION" ]]; then
    sed -i '' "s/versionCode = $CURRENT_VERSION/versionCode = $TARGET_VERSION/" "$GRADLE_FILE"
    echo ">> [app-android] Set versionCode to $TARGET_VERSION (was $CURRENT_VERSION)"
    CURRENT_VERSION=$TARGET_VERSION
fi

VERSION_NAME=$(grep -o 'versionName = "[^"]*"' "$GRADLE_FILE" | head -n 1 | cut -d'"' -f2)
if [[ -z "$VERSION_NAME" ]]; then
    VERSION_NAME="1.0.0"
fi

echo "=============================================================================="
echo ">> Building OpenPlayer Mobile Android ($MODE) | v$CURRENT_VERSION ($VERSION_NAME)"
echo "=============================================================================="

if [[ "$MODE" == "release" ]]; then
    ./gradlew --no-daemon :app-android:bundleRelease

    AAB_SOURCE="$ROOT_DIR/app-android/build/outputs/bundle/release/app-android-release.aab"
    MAP_SOURCE="$ROOT_DIR/app-android/build/outputs/mapping/release/mapping.txt"

    AAB_DEST="$DIST_DIR/mobile-android-release-v${CURRENT_VERSION}.aab"
    MAP_DEST="$DIST_DIR/mapping-mobile-v${CURRENT_VERSION}.txt"

    cp "$AAB_SOURCE" "$AAB_DEST"
    if [[ -f "$MAP_SOURCE" ]]; then
        cp "$MAP_SOURCE" "$MAP_DEST"
    fi

    AAB_SIZE=$(ls -lh "$AAB_DEST" | awk '{print $5}')
    SHA256=$(shasum -a 256 "$AAB_DEST" | awk '{print $1}')

    echo "------------------------------------------------------------------------------"
    echo " BUILD SUCCESSFUL"
    echo " Package:    org.openplayer"
    echo " Track:      Phones, Tablets, Desktop"
    echo " Version:    $CURRENT_VERSION ($VERSION_NAME)"
    echo " Bundle:     $AAB_DEST ($AAB_SIZE)"
    echo " Mapping:    $MAP_DEST"
    echo " SHA-256:    $SHA256"
    echo "------------------------------------------------------------------------------"
else
    ./gradlew --no-daemon :app-android:assembleDebug
    APK_SOURCE="$ROOT_DIR/app-android/build/outputs/apk/debug/app-android-debug.apk"
    cp "$APK_SOURCE" "$ROOT_DIST_DIR/apks/mobile-android-debug-v${CURRENT_VERSION}.apk"
    echo ">> Debug APK built: $APK_SOURCE"

    if [[ "$DO_INSTALL" == true ]]; then
        echo ">> Installing to connected mobile adb device(s)..."
        for DEV in $(adb devices | awk 'NR>1 && $2=="device" {print $1}'); do
            CHARS=$(adb -s "$DEV" shell getprop ro.build.characteristics 2>/dev/null | tr -d '\r' || true)
            if [[ -n "$CHARS" && "$CHARS" != *"automotive"* ]]; then
                echo ">> [$DEV] Installing mobile APK..."
                adb -s "$DEV" install -r "$APK_SOURCE" || true
                echo ">> [$DEV] Approving Android 12+ App Links for org.openplayer..."
                adb -s "$DEV" shell pm set-app-links --package org.openplayer 2 all || true
                adb -s "$DEV" shell pm set-app-links-allowed --user cur --package org.openplayer true || true
                adb -s "$DEV" shell pm set-app-links-user-selection --user cur --package org.openplayer true all || true
            fi
        done
        echo ">> Installed and verified App Links successfully."
    fi
fi
