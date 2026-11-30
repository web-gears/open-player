# Contributing to OpenPlayer

Thank you for your interest in contributing to **OpenPlayer**!

## Development Prerequisites

- **JDK 17** (required for Kotlin Multiplatform & Android Gradle builds)
- **Android SDK** (compileSdk 36) for Android / Android Automotive targets
- **Xcode 15+** (macOS only) for iOS / Apple CarPlay targets

## Local Build & Verification

```bash
# Run all unit tests across shared KMP and Android modules
./gradlew testDebugUnitTest

# Build Android Phone/Tablet debug APK
./gradlew :app-android:assembleDebug

# Build Android Automotive OS debug APK
./gradlew :app-automotive:assembleDebug
```

## Pull Request Guidelines

1. Fork the repository and create a topic branch from `main`.
2. Keep changes focused and add or update unit tests in the relevant `:shared:*` or `:app-*` module.
3. Never commit signing keystores, `key.properties`, `local.properties`, real server URLs, or credentials/tokens in code or test fixtures.
4. Ensure `./gradlew testDebugUnitTest` passes before opening a pull request.

## Contributor Licensing & Store Distribution Agreement

OpenPlayer is licensed under the **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)** with the Section 7 Linking Exception described in [LICENSE](LICENSE).

By submitting a pull request or contribution to this repository, you agree that:

1. Your contribution is licensed under `GPL-3.0-or-later` with the Section 7 Linking Exception in [LICENSE](LICENSE).
2. You grant the OpenPlayer maintainers permission to distribute your contributions as part of OpenPlayer in official binary distributions, including on **Google Play** (Android & Android Automotive OS) and the **Apple App Store** (iOS & CarPlay).
