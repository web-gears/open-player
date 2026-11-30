#!/usr/bin/env bash
# ==============================================================================
# OpenPlayer Unified Build Runner
# ==============================================================================
# Single entrypoint to build Mobile Android or Android Automotive OS.
#
# Examples:
#   ./build.sh mobile             # Build Mobile release AAB
#   ./build.sh mobile --bump      # Bump versionCode and build Mobile release AAB
#   ./build.sh car                # Build Automotive release AAB
#   ./build.sh car --bump         # Bump versionCode and build Automotive release AAB
#   ./build.sh all --bump         # Bump & build both Android AABs
#   ./build.sh mobile --debug     # Build Mobile debug APK
#   ./build.sh car --debug        # Build Automotive debug APK
# ==============================================================================

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

show_help() {
    cat << EOF
OpenPlayer Unified Build System

Usage:
  ./build.sh <target> [options]

Targets:
  mobile       Android phone/tablet app (app-android)
  car          Android Automotive OS app (app-automotive)
  all          Build mobile and car together

Options:
  --bump       Increment versionCode in build.gradle.kts before building
  --version N  Set an explicit versionCode before building
  --debug      Build debug APK instead of release bundle
  --install    Install debug APK to connected adb device after building
  -h, --help   Show this help message

Output Directories:
  Android AABs & Mappings: distribution/play_console/
  Debug APKs:              distribution/apks/
EOF
}

if [[ $# -eq 0 ]]; then
    show_help
    exit 0
fi

TARGET="$1"
shift

case "$TARGET" in
    mobile|android|phone)
        exec "$SCRIPT_DIR/tools/build_mobile.sh" "$@"
        ;;
    car|aaos|automotive)
        exec "$SCRIPT_DIR/tools/build_automotive.sh" "$@"
        ;;
    all)
        echo "=============================================================================="
        echo ">> Building ALL OpenPlayer Targets (Mobile + Automotive)"
        echo "=============================================================================="
        "$SCRIPT_DIR/tools/build_mobile.sh" "$@"
        echo ""
        "$SCRIPT_DIR/tools/build_automotive.sh" "$@"
        echo ""
        echo "=============================================================================="
        echo ">> ALL BUILDS COMPLETED SUCCESSFULLY"
        echo "=============================================================================="
        ;;
    -h|--help)
        show_help
        exit 0
        ;;
    *)
        echo "Unknown target: $TARGET" >&2
        show_help
        exit 1
        ;;
esac
