# Security Policy

## Reporting a Vulnerability

Please **do not** open public GitHub issues for security vulnerabilities.

Instead, report security issues privately using **GitHub Private Vulnerability Reporting** (under the **Security → Advisories** tab of `https://github.com/web-gears/open-player`).

When reporting an issue, please include:
- Affected component or module (`:app-android`, `:app-automotive`, `:app-ios`, `:shared:*`)
- Steps to reproduce or proof-of-concept
- Potential security impact and any suggested remediation

We aim to acknowledge reports within 72 hours and coordinate a fix before public disclosure.

## Supported Versions

Only the latest release on `main` receives security updates.

## Security Architecture Notes

- **Direct Self-Hosted Connections:** OpenPlayer communicates directly with the Jellyfin or Navidrome server URL configured by the user. There are no third-party analytics, ad SDKs, or telemetry backends.
- **Credential Storage:**
  - **Android / AAOS:** Server credentials and offline Pro entitlement state are encrypted at rest using Android Keystore (`AES/GCM/NoPadding`, fail-closed) and excluded from Android Auto Backup and device-to-device transfers.
  - **iOS:** Server credentials are stored in the iOS Keychain (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`).
- **Party Jam Deep Links:**
  - **Current (Tier 1):** Party Jam invite URLs (`https://openplayer.org/jam#...`) place session parameters inside the URL `#fragment`, which browsers do not transmit to `openplayer.org` servers. Because Jellyfin's `DisplayPreferences` channel requires host session authorization, hosts should only share Party Jam QR codes or links with trusted guests.
  - **Planned (Tier 2):** An end-to-end encrypted WebSocket relay (`jam.openplayer.org`) using ephemeral room keys so host Jellyfin tokens never leave the host device.
