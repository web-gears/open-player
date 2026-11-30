# Privacy Policy — OpenPlayer

**Last Updated:** November 30, 2026

OpenPlayer is a self-hosted music player client for Android, iOS, CarPlay, and Android Automotive OS (AAOS) that connects directly to a user-provided Jellyfin or Navidrome / OpenSubsonic server.

## 1. Data We Collect & Store
- **User-Configured Server Credentials:** When you sign in to your self-hosted Jellyfin or Navidrome server, OpenPlayer stores your server URL, username, user ID, and authentication token locally on your device. On Android, these credentials are encrypted at rest using the Android Keystore (`AES/GCM/NoPadding`) and are excluded from cloud backups and device-to-device transfers. On iOS, credentials are stored in the hardware-backed iOS Keychain (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`).
- **Music Catalog & Audio Cache:** Metadata (artists, albums, tracks, playlists, favorites) and cached audio files from your personal server are stored locally in app-private storage to enable offline playback and reduce mobile data usage.
- **Party Jam Sessions:** When you host or join a Party Jam session on Jellyfin, playback state and queue commands are exchanged directly through your configured self-hosted server. Party Jam web links encode session parameters in the URL `#fragment` (which browsers do not send to `openplayer.org` servers), and include a session relay token used to authorize guest queue updates against your Jellyfin server. Only share Party Jam QR codes or links with people you trust with your active session.
- **In-App Purchases & Subscriptions:** Optional OpenPlayer Pro subscriptions (monthly, annual, and lifetime unlocks) are processed exclusively by Google Play Billing. OpenPlayer does not collect, process, or store your payment card details; only your current Pro entitlement status is cached locally (encrypted on Android and excluded from cloud backups) for offline playback and vehicle synchronization.

## 2. How Data Is Shared
- **Zero Third-Party Analytics or Advertising:** OpenPlayer contains no advertising SDKs, no crash/telemetry trackers, and no third-party analytics services.
- **Direct Server Communication Only:** Your credentials, playback status, and library queries are transmitted solely between your device and the self-hosted server URL you explicitly configure.

## 3. Data Retention & Deletion
- You can delete all locally stored server credentials, cached catalog metadata, and offline audio files at any time using the **Sign Out / Disconnect Server** action in Settings (on both Phone and Android Automotive OS) or by uninstalling the application.

## 4. Contact
For privacy questions or open-source inquiries, visit `https://openplayer.org` or contact the maintainers via the project repository.
