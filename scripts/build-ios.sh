#!/bin/bash
set -euo pipefail

# OpenPlayer iOS Build Script
# Usage:
#   ./scripts/build-ios.sh [--release] [--device]

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

CONFIGURATION="Debug"
SDK="iphonesimulator"
DESTINATION="generic/platform=iOS Simulator"

while [[ $# -gt 0 ]]; do
    case "$1" in
        --release)
            CONFIGURATION="Release"
            shift
            ;;
        --device)
            SDK="iphoneos"
            DESTINATION="generic/platform=iOS"
            shift
            ;;
        *)
            echo "Unknown option: $1"
            echo "Usage: $0 [--release] [--device]"
            exit 1
            ;;
    esac
done

echo "=================================================="
echo " Building OpenPlayer iOS Application ($CONFIGURATION, $SDK)"
echo "=================================================="

cd "$PROJECT_ROOT"

echo ">> 1. Building Kotlin Multiplatform Framework..."
if [[ "$SDK" == "iphonesimulator" ]]; then
    if [[ "$CONFIGURATION" == "Release" ]]; then
        ./gradlew --no-daemon :shared:ui-mobile:linkReleaseFrameworkIosSimulatorArm64
    else
        ./gradlew --no-daemon :shared:ui-mobile:linkDebugFrameworkIosSimulatorArm64
    fi
else
    if [[ "$CONFIGURATION" == "Release" ]]; then
        ./gradlew --no-daemon :shared:ui-mobile:linkReleaseFrameworkIosArm64
    else
        ./gradlew --no-daemon :shared:ui-mobile:linkDebugFrameworkIosArm64
    fi
fi

echo ">> 2. Compiling and Packaging iOS App via xcodebuild..."
xcodebuild \
    -project "$PROJECT_ROOT/app-ios/OpenPlayer.xcodeproj" \
    -scheme OpenPlayer \
    -configuration "$CONFIGURATION" \
    -destination "$DESTINATION" \
    -sdk "$SDK" \
    CODE_SIGNING_ALLOWED=NO \
    build

echo "=================================================="
echo " BUILD SUCCESSFUL!"
echo " OpenPlayer.app is ready in Xcode DerivedData."
echo " To open in Xcode: open app-ios/OpenPlayer.xcodeproj"
echo "=================================================="
