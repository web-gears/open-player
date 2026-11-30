#!/bin/bash
set -euo pipefail

# OpenPlayer iOS Simulator Runner Script
# Usage:
#   ./scripts/run-ios-simulator.sh

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

echo ">> 1. Building iOS App..."
"$SCRIPT_DIR/build-ios.sh"

APP_PATH=$(find ~/Library/Developer/Xcode/DerivedData/OpenPlayer-*/Build/Products/Debug-iphonesimulator -name "OpenPlayer.app" 2>/dev/null | head -n 1)

if [[ -z "$APP_PATH" || ! -d "$APP_PATH" ]]; then
    echo "Error: OpenPlayer.app not found in DerivedData."
    exit 1
fi

echo ">> Found App at: $APP_PATH"

echo ">> 2. Locating or Booting iOS Simulator..."
DEVICE_ID=$(xcrun simctl list devices available | grep -E "iPhone|iPad" | head -n 1 | grep -oE "\([A-F0-9-]+\)" | tr -d "()" || true)

if [[ -z "$DEVICE_ID" ]]; then
    echo ">> Checking booted devices..."
    DEVICE_ID=$(xcrun simctl list devices | grep "Booted" | head -n 1 | grep -oE "\([A-F0-9-]+\)" | tr -d "()" || true)
fi

if [[ -n "$DEVICE_ID" ]]; then
    echo ">> Booting simulator $DEVICE_ID..."
    xcrun simctl boot "$DEVICE_ID" 2>/dev/null || true
    echo ">> Installing OpenPlayer.app on simulator..."
    xcrun simctl install "$DEVICE_ID" "$APP_PATH"
    echo ">> Launching OpenPlayer on simulator..."
    xcrun simctl launch "$DEVICE_ID" org.openplayer.ios
    echo ">> Successfully launched OpenPlayer on simulator $DEVICE_ID!"
else
    echo "=================================================="
    echo " Note: No active iOS Simulator runtime is currently loaded in CoreSimulator."
    echo " (CoreSimulator requires downloading the iOS Simulator runtime package via Xcode -> Settings -> Platforms)."
    echo " App was built successfully at:"
    echo "   $APP_PATH"
    echo " You can also open the project directly in Xcode:"
    echo "   open app-ios/OpenPlayer.xcodeproj"
    echo "=================================================="
fi
