# OpenPlayer — Architecture Analysis & Development Plan

## 1. Tech Stack Decision: Why Kotlin Multiplatform (KMP + Compose Multiplatform)

### Why KMP for Android, iOS, and Android Automotive OS (AAOS)

**Kotlin Multiplatform (KMP) + Compose Multiplatform** delivers native runtime performance and direct platform API access across all target form factors:

| Criteria | Kotlin Multiplatform (KMP) | Flutter | React Native |
| :--- | :--- | :--- | :--- |
| **Android Automotive OS (AAOS) Support** | **100% Native First-Class.** AAOS *is* Android (`Media3 MediaLibraryService`). Zero wrapper plugins, instant headless boot when the car starts, tiny APK size, zero Play Store automotive review issues. | **Workaround-heavy.** Flutter has no official AAOS support; requires custom Kotlin MethodChannels bridging back into `MediaLibraryService` and ships a heavy Flutter UI engine that AAOS isn't even allowed to render while driving. | **Poor.** JS bridge wakes up slowly on cold car boot, often failing AAOS strict 5-second `onGetRoot()` browse-tree timeouts. |
| **Audio DSP (ReplayGain, Crossfade, EQ)** | **Zero-overhead Native Access.** Direct Kotlin access to Android `Media3 ExoPlayer` `AudioProcessor` pipeline and iOS `AVAudioEngine` / `MTAudioProcessingTap` via Kotlin/Native interop. | Requires writing custom Kotlin/Swift plugin code anyway because `just_audio` doesn't natively support full crossfade + custom ReplayGain pre-amp + multi-band EQ out of the box. | Requires custom native C++/Kotlin/Obj-C modules. |
| **Runtime & Database Speed** | **Compiled to native machine code** (JVM bytecode on Android/AAOS, LLVM native binary on iOS). SQLDelight + Coroutines + Ktor handle 100k+ track library syncs without dropping UI frames. | Fast UI, but Dart isolate serialization across platform channels adds latency when syncing large media trees to CarPlay / Android Auto. | Bridge/JSI overhead on large SQLite queries. |
| **Android Auto & Apple CarPlay** | Direct access to `androidx.media3` and iOS `MPPlayableContent` / `CPTemplateApplicationSceneDelegate`. | Relies on 3rd-party community plugins that frequently lag behind iOS/Android OS updates. | Community packages frequently break on new CarPlay releases. |

### Recommended Build & Module Topology: One Repo, Two Thin Android Entrypoints (`:app-android` & `:app-automotive`)

According to Google Play Automotive rules and Android Automotive OS (AAOS) architecture, the project uses:
- **1 Single Repository & Shared Codebase** (90–95% of the code lives in `:shared:*`).
- **1 Application ID** (`org.openplayer`), published to the Phone/Tablet track and the Automotive OS track on Google Play.
- **2 Thin Android App Modules** (`:app-android` for Phone + Android Auto projection, and `:app-automotive` for native AAOS cars) plus **1 iOS App Module** (`:app-ios` for iPhone/iPad + CarPlay).

#### Why Two Separate App Modules Instead of One Combined APK?
1. **Google Play Manifest Requirements:** AAOS requires `<uses-feature android:name="android.hardware.type.automotive" android:required="true" />`. Putting `required="true"` in a single APK prevents phones from installing it, while Google Play's Automotive review rejects car media APKs that bundle general-purpose phone launcher UI activities.
2. **Lean Car Binary:** `:app-automotive` only ships the shared `OpenPlayerMediaLibraryService` and parked-only login/QR screens—omitting the phone UI, camera QR scanner, and phone permissions.
3. **100% Shared Car Service:** Both **Android Auto** (inside `:app-android`) and **Android Automotive OS** (inside `:app-automotive`) mount the exact same `OpenPlayerMediaLibraryService` class from `:shared:core-playback`.

#### Project Directory Structure (`open-player/`)

```text
open-player/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle/
│   └── libs.versions.toml              # Centralized dependency versions
│
├── app-android/                        # 📱 Android Phone/Tablet + Android Auto APK
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml         # Phone Launcher Activity + MediaLibraryService (for Android Auto)
│       └── kotlin/.../MainActivity.kt  # Mounts :shared:ui-mobile Compose UI
│
├── app-automotive/                     # 🚗 Native Android Automotive OS (AAOS) APK
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml         # <uses-feature automotive="true"/> + MediaLibraryService
│       ├── res/xml/automotive_app_desc.xml
│       └── kotlin/.../
│           ├── CarSignInActivity.kt    # Parked-only Login (QuickConnect + Server URL)
│           └── CarJamQrActivity.kt     # Parked-only QR display for Car Party Jam
│
├── app-ios/                            # 🍎 iOS + Apple CarPlay App (Xcode project wrapping KMP)
│   └── OpenPlayer/
│       ├── iOSApp.swift                # Mounts :shared:ui-mobile Compose UI
│       └── CarPlaySceneDelegate.swift  # Bridges :shared:core-playback to CarPlay templates
│
└── shared/                             # 🧠 95% of the code lives here (Kotlin Multiplatform)
    ├── core-model/                     # Pure Kotlin domain models (Track, Album, Artist, Playlist, Jam)
    ├── core-provider/                  # MusicServerProvider interface
    │   └── provider-jellyfin/          # Jellyfin REST + WebSocket + SyncPlay implementation
    ├── core-database/                  # SQLDelight tables, FTS5 search, Delta Sync engine
    ├── core-cache/                     # Rolling LRU Cache + Pinned Offline Downloader
    ├── core-playback/                  # Queue, Smart Shuffles, DSP (ReplayGain/Crossfade/EQ)
    │   ├── commonMain/                 # Platform-agnostic Queue, Shuffle & DSP state
    │   ├── androidMain/                # Media3 ExoPlayer + OpenPlayerMediaLibraryService (Used by BOTH Phone & AAOS!)
    │   └── iosMain/                    # AVAudioEngine + AVQueuePlayer implementation
    ├── core-jam/                       # Party Jam Coordinator (Host & Guest state machine + QR)
    └── ui-mobile/                      # Compose Multiplatform UI (Phone/Tablet screens for Android & iOS)
```

---

## 2. Core Architecture & Pluggable Server Provider

```mermaid
flowchart TD
    subgraph Entrypoints["Platform Entrypoints"]
        MobileApp["Android & iOS App (Compose Multiplatform + CarPlay / Android Auto)"]
        AAOSApp["Android Automotive OS App (Media3 LibraryService + Parked QR/Login UI)"]
    end

    subgraph Domain["Shared KMP Domain & Session Layer"]
        QueueMgr["Queue & Smart Shuffle Engine"]
        JamEngine["Party Jam Engine (Host Speaker + Guest Queue Control)"]
        SyncEngine["Incremental Library & Playlist Sync Engine"]
    end

    subgraph AudioData["Shared Playback, DSP & Storage Layer"]
        AudioEngine["Audio Engine + DSP (Gapless, Crossfade, ReplayGain, EQ)"]
        CacheMgr["Dual-Tier Cache (Rolling LRU + Pinned Offline Storage)"]
        LocalDB["SQLDelight + FTS5 Catalog (Tracks, Albums, Artists, Genres, Decades)"]
    end

    subgraph Providers["Pluggable Server Provider SPI"]
        SPI["MusicServerProvider Interface"]
        JF["Jellyfin Provider (REST + WebSockets)"]
        Future["Future: Subsonic / Navidrome / Plex"]
    end

    MobileApp --> QueueMgr
    MobileApp --> JamEngine
    AAOSApp --> QueueMgr
    AAOSApp --> JamEngine
    QueueMgr --> AudioEngine
    JamEngine --> QueueMgr
    AudioEngine --> CacheMgr
    QueueMgr --> LocalDB
    SyncEngine --> LocalDB
    SyncEngine --> SPI
    CacheMgr --> SPI
    SPI --> JF
    SPI -.-> Future
```

### `MusicServerProvider` Interface
All server communication is abstracted behind clean capabilities so Jellyfin is first, and Navidrome/Subsonic or Plex can be dropped in later:
1. **`AuthProvider`**: Username/password login, QuickConnect (ideal for car head units), token validation.
2. **`CatalogSyncProvider`**: Paginated & incremental delta fetch (`MinDateLastSaved`) of Artists, Albums, Tracks, Genres, Release Years, ReplayGain tags (`NormalizationGain`), Favorites, and Play Counts.
3. **`PlaylistProvider`**: Fetch playlists, create/rename/delete, add/remove/reorder tracks.
4. **`StreamProvider`**: Generates Direct Play or Universal Transcoding URLs (`/Audio/{Id}/universal`) with codec/bitrate parameters.
5. **`PlaybackReportingProvider`**: Reports playback start, progress, pause, and stop for accurate server play-count/scrobbling.
6. **`JamSessionProvider`**: Coordinates Host/Guest discovery and real-time queue commands.

---

## 3. Group Jams — Car Party & Home Party Mode

- **Mode:** **Party / Car Party Mode** — Only the **Host device** (e.g., the Android Automotive car head unit, or a phone connected to a speaker/car Bluetooth) plays the audio. Guests join from their own phones (using the OpenPlayer app and their own Jellyfin account) to see live playback and add/reorder/control tracks in the Host's queue.
- **Account Model:** Guests are authenticated with their own Jellyfin account on the same server.

### How Jellyfin Enables This Today (Tier 1)
Because both the Host and the Guests are authenticated users on the same Jellyfin instance, **your Jellyfin server itself acts as the session message broker**—meaning OpenPlayer works over both cellular (in a moving car) and Wi-Fi without needing any third-party cloud server.

### Planned Roadmap / TODO: Tier 2 Tokenless Relay (`jam.openplayer.org`)
To eliminate sharing the host's Jellyfin session token in `DisplayPreferences` altogether:
- **Transport:** Stateless WebSocket relay on **Cloudflare Workers Free Tier + SQLite-backed Durable Objects** (`jam.openplayer.org`).
  - Must use the **Durable Object WebSocket Hibernation API** so idle Party Jam rooms sleep between queue/transport commands and consume zero compute duration (`13,000 GB-s/day` free quota; `100,000 requests/day` with 20:1 incoming WebSocket message ratio, free outgoing broadcasts, `5 GB` storage, hard cutoff at `00:00 UTC` with zero overage charges).
- **End-to-End Encryption:** Generate an ephemeral 256-bit room key placed only in the QR URL `#fragment`. All queue snapshots and guest commands are E2E-encrypted client-side so the Cloudflare relay cannot read track metadata or server URLs, and the host's Jellyfin `accessToken` never leaves the host device.
- **Optional LAN Mode:** Direct local WebSocket connection when Host and Guests share the same Wi-Fi network or hotspot.

```mermaid
sequenceDiagram
    participant Host as Host Device (AAOS Car / Phone)
    participant JF as Jellyfin Server (WebSocket + SyncPlay/Session API)
    participant Guest as Guest Phone (OpenPlayer App)

    Host->>JF: 1. Start Jam Session (Register Host SessionId / SyncPlay Group)
    Host->>Host: 2. Display QR Code (ServerId + HostSessionId + JamToken)
    Guest->>Host: 3. Scan QR Code in OpenPlayer App
    Guest->>JF: 4. Join Jam (Subscribe to Host Session / SyncPlay Group)
    JF-->>Guest: 5. Push Live Queue, Current Track, Position & Play State
    Guest->>JF: 6. Add Track / Play Next / Skip / Pause Command
    JF-->>Host: 7. WebSocket Command Delivered Instantly
    Host->>Host: 8. Update Playback & Local Queue (Host outputs audio)
    Host->>JF: 9. Broadcast Updated Queue & State to All Guests
```

### Key Jam Features & UX
1. **QR Code Pairing (Phone & Car):**
   - **On Phone:** Tap the *Jam / Party* icon on the Now Playing screen $\rightarrow$ shows a QR code.
   - **On Android Automotive (AAOS):** While parked (or via a passenger-accessible QR card in the companion screen / phone app), displays the Jam QR code.
   - **QR Deep Link Architecture & Stability Invariants (DO NOT VIOLATE):**
     - **Required Web App Link:** Uses URL `#fragment` parameters so browsers never transmit session tokens to `openplayer.org` servers: `https://openplayer.org/jam#server={serverId}&group={groupId}&hostSession={sessionId}&relayToken={token}&hostDeviceId={deviceId}&payload={base64}`. Legacy `?` query parameters remain supported on decode for backwards compatibility.
     - **Invariant 1 — Separate Manifest Intent Filters (`app-android` & `app-automotive`):**
       - Web App Links (`https://openplayer.org/jam`, `http://openplayer.org/jam`, `https://www.openplayer.org/jam`, `http://www.openplayer.org/jam`) MUST be in their own `<intent-filter android:autoVerify="true">` block.
       - Custom schemes (`openplayer://jam` and `openplayer://*`) MUST be in separate `<intent-filter>` blocks without `autoVerify="true"`. Never mix `openplayer://` into the `https://` `<intent-filter>`, as Android merges `<data>` tags across schemes/paths and invalidates domain verification.
     - **Invariant 2 — Exact ADB `pm` Command Order for Local/Dev Installs:**
       - In Android 12+ (`DomainVerificationService`), executing `pm set-app-links --package org.openplayer 2 all` **wipes/resets** the per-user `Selection state` back to `Disabled`. Furthermore, Android's background `StatementService` runs asynchronously 1–3 seconds after APK installation and will overwrite domain verification state to `1024` if `assetlinks.json` is unreachable or signed with a local debug key.
       - However, if `Selection state` is `Enabled` (`set-app-links-user-selection`), Android routes `https://openplayer.org/jam#...` directly to `org.openplayer` **even if** `Domain verification state` is `1024`.
       - Therefore, `:app-android:build.gradle.kts`, `:app-automotive:build.gradle.kts`, `tools/build_mobile.sh`, and `tools/build_automotive.sh` MUST always execute the 3 `pm` commands in this **exact order**:
         1. `adb shell pm set-app-links --package org.openplayer 2 all` (**FIRST** — approves domain state, which resets user selection)
         2. `adb shell pm set-app-links-allowed --user cur --package org.openplayer true` (**SECOND** — enables app-link handling for current user)
         3. `adb shell pm set-app-links-user-selection --user cur --package org.openplayer true all` (**LAST** — sets `Selection state: Enabled` for `openplayer.org` and `www.openplayer.org`, persisting across background `StatementService` re-verification)
       - **Multi-Emulator (`finalizedBy`) Invariant:** When both the Phone emulator (`versionCode` 10xx) and AAOS Car emulator (`versionCode` 20xx) are running simultaneously, Gradle's `installDebug` task attempts to install onto all connected devices and throws `INSTALL_FAILED_VERSION_DOWNGRADE` on the car emulator (20xx > 10xx), which skips `doLast`. Therefore, `install*` tasks MUST use `finalizedBy(approveAppLinksTask)` so App Links approval always runs on the phone even if `installDebug` fails on the car emulator. In `tools/build_mobile.sh` and `tools/build_automotive.sh`, `--install` filters connected devices by `getprop ro.build.characteristics` (`automotive` vs non-automotive) so each APK only installs onto its matching device type.
     - **Invariant 3 — Non-Cancelling Compose Deep-Link Consumption (`MainActivity` & `OpenPlayerAppRoot`):**
       - `MainActivity` passes `initialJamUri` and `onJamUriConsumed` (which resets `jamDeepLinkUri.value = null` and resets `setIntent(Intent(Intent.ACTION_MAIN))` to prevent screen-rotation replays).
       - In `OpenPlayerAppRoot`, `LaunchedEffect(initialJamUri)` MUST delegate the async join work to `onJoinJamByLinkOrCode(uri)` which launches inside the persistent composition `scope.launch { ... }`, **NOT** directly inside `LaunchedEffect(initialJamUri, activeServerConfig)`. Calling `onJamUriConsumed()` or `ServerConfigRepository.shared.setServerConfig(guestConfig)` mutates `initialJamUri` and `activeServerConfig`; if the suspend call `joinJamFromQrUri()` ran directly inside `LaunchedEffect(initialJamUri, activeServerConfig)`, Compose would cancel the in-flight join coroutine on the next frame!
       - Always use `PartyJamCoordinator.shared` in `OpenPlayerAppRoot` and refresh `guestConfig` with `payload.relayToken` whenever joining a guest session so rotated host tokens never fail.
     - **Invariant 4 — Web Deep-Link Trampoline & Digital Asset Links (`assets/web/` & `openplayer.org`):**
       - `https://openplayer.org/.well-known/assetlinks.json` (and `www.openplayer.org`) serves `assets/web/assetlinks.json` with the release SHA-256 certificate fingerprint(s) for `org.openplayer`.
       - `https://openplayer.org/jam` serves `assets/web/jam.html` (`open-player-web/jam.html` and `jam/index.html`), which reads `window.location.hash` locally in JavaScript (never sent to the web server) and redirects Android browsers and Chrome Custom Tabs (including Google Lens) to `intent://jam?...#Intent;scheme=openplayer;package=org.openplayer;S.browser_fallback_url=...;end` (and `openplayer://jam?...`) with a bare fallback URL.
     - **Invariant 5 — Auto-Paste in UI:**
       - The "Join Jam" dialog automatically detects Jam URLs (`https://openplayer.org/jam#...`, `https://openplayer.org/jam?...`, `openplayer://jam...`, `intent://jam...`) from the device clipboard upon opening.
2. **Host-Only Audio Output:**
   - The Host is marked as the **Audio Output Master**.
   - When a Guest joins a Party Jam, OpenPlayer switches the Guest's app into **Jam Controller Mode**:
     - The Guest's bottom mini-player and Now Playing screen show a **"Controlling [Host's Car / Phone] Jam"** banner.
     - Audio does **not** play out of the Guest's phone speaker; instead, the Guest's seek bar, track artwork, and play/pause state stay synchronized in real time via Jellyfin WebSocket events.
3. **Full Library Browsing for Guests:**
   - Guests can browse/search the server library on their phone, use *Genre/Decade/Artist Best-Of* finders, and tap **"Add to Jam Queue"** or **"Play Next in Jam"**.
4. **Host Permissions & Controls:**
   - Host can toggle whether guests are allowed to **Skip/Pause** or **Add-to-Queue Only** (preventing backseat DJ chaos if desired), and can end the Jam or kick a participant at any time.

---

## 4. Playback Navigation & Smart Shuffles

All shuffles and navigation work both **Online** and **Offline** (using the local SQLDelight catalog):

1. **Album & Playlist Navigation:**
   - **Play All:** Queues tracks $1 \dots N$ in order and starts at track 1.
   - **Shuffle All:** Generates a shuffled index map over tracks $1 \dots N$.
   - **Start From Track $k$:** Tapping track $k$ in an album or playlist loads the full album/playlist into the active queue and begins playback immediately at index $k$ (with tracks $1 \dots k-1$ preserved before it, and $k+1 \dots N$ queued after it). If shuffle is already enabled or toggled on later, track $k$ remains the current anchor while the remaining tracks shuffle around it.
2. **Full Library Shuffle:**
   - Shuffles the entire library without loading 100k objects into memory using a seeded SQLite random cursor window.
3. **Genre Shuffle:**
   - Normalizes multi-genre tags (`Rock`, `Indie`, `Electronic`, etc.). Users can tap a Genre card (on phone or in the car UI) to immediately shuffle all tracks in that genre, or multi-select genres on mobile.
4. **Decade Shuffle:**
   - Automatically groups tracks by release year into `1950s`, `1960s`, `1970s`, `1980s`, `1990s`, `2000s`, `2010s`, `2020s` cards. One tap starts a decade radio shuffle.
5. **Artist "Best Of" & Artist Shuffle:**
   - **Play Best Of Artist:** Combines server metrics (`CommunityRating`, `UserData.PlayCount`, `IsFavorite`) into a weighted popularity rank for that artist/band, playing their top tracks from #1 downwards (or shuffled top 25/50).
   - **Shuffle Artist:** Shuffles the artist's entire discography (including tracks where they appear as a featured/album artist).

---

## 5. Audio DSP Pipeline (Gapless, ReplayGain, Crossfade, Equalizer)

Since lyrics are excluded (to stay 100% compliant with Android Automotive driver-distraction policies), v1 includes the complete **Audio Quality & DSP Suite**:

1. **Gapless Playback:**
   - Pre-buffers the next track in the queue into memory/disk cache so live albums and concept albums transition with zero sample gap.
2. **ReplayGain / Loudness Normalization:**
   - Reads `NormalizationGain` (LUFS / ReplayGain track & album tags) provided by Jellyfin's `MediaStreams` metadata (plus fallback ID3/Vorbis tag inspection).
   - Supports **Track Gain** (ideal for shuffles/playlists so every song has uniform volume in the car) and **Album Gain** (preserves intentional quiet/loud dynamics when playing an album in order), plus a configurable Pre-Amp boost/limiter.
3. **Crossfade:**
   - Configurable overlap duration (`Off`, `1s`–`12s`, plus **Smart Album-Aware Crossfade** which automatically disables crossfade when two consecutive tracks are sequential tracks from the same album!).
   - Implemented via dual-player instance handoff in `Media3` / `AVPlayer` with smooth equal-power volume curves.
4. **Equalizer & Car Audio Profiles:**
   - Multi-band parametric/graphic EQ + Bass Boost + Virtualizer using native Android `DynamicsProcessing` / `Equalizer` audio session effects and iOS `AVAudioUnitEQ`.
   - Can save separate EQ presets for **Phone Headphones**, **Bluetooth**, and **Android Automotive**.

---

## 6. Streaming Quality & Dual-Tier Offline Cache (Phone & Car)

Both the **Mobile App** (`:app-android`, `:app-ios`) and the **Android Automotive OS (AAOS) Car App** (`:app-automotive`) share the same on-device track caching engine (`:shared:core-cache`) backed by persistent local storage on the device filesystem and catalog metadata in `:shared:core-database`.

```mermaid
flowchart LR
    Req["Track Playback Request"] --> Pinned{"In Pinned Storage?"}
    Pinned -- Yes --> Local["Play Pinned File (Disk)"]
    Pinned -- No --> Rolling{"In Rolling LRU Cache?"}
    Rolling -- Yes --> Cached["Play Cached File & Update LRU Timestamp"]
    Rolling -- No --> OfflineCheck{"Offline Mode Active?"}
    OfflineCheck -- Yes --> Block["Reject Stream (Cached Media Only)"]
    OfflineCheck -- No --> Net{"Active Network"}
    Net -- Wi-Fi --> WiFiStream["Stream @ Wi-Fi Profile (e.g. Original FLAC / 320k)"]
    Net -- Cellular --> CellStream["Stream @ Cellular Profile (e.g. 128k / 192k Opus)"]
    WiFiStream --> WriteLRU["Tee Stream to Disk & Enforce Overall / Rolling Byte & Track Limits"]
    CellStream --> WriteLRU
```

### 1. Dual-Tier On-Device Storage Model
- **Tier 1: Rolling LRU Cache:**
  - Automatically caches streamed tracks to on-device storage as they play and pre-buffers upcoming tracks in the queue.
  - Bounded by **both** a user-configurable **Rolling Cache Storage Limit** (`rollingCacheMaxBytes`, e.g., `512 MB`–`50 GB`) and a **Maximum Number of Tracks in Rolling Cache** (`rollingCacheMaxTrackCount`, e.g., `25`, `50`, `100`, `250`, `500` tracks), plus the **Maximum Overall Storage Limit** (`maxOverallCacheBytes`).
  - Whenever adding a track exceeds the rolling track count limit, rolling byte limit, or overall storage cap, the least-recently-played (`lastAccessedEpochMs`) rolling tracks are automatically evicted from disk.
- **Tier 2: Pinned Offline Cache (Albums, Playlists & Favourites — Immediate Download on Confirmation):**
  - Stores tracks belonging to pinned **Albums**, **Playlists**, and **Favourites** permanently on device so they are protected from rolling LRU eviction.
  - **Immediate Background Download (Does Not Wait for Playback):** Unlike the Rolling LRU Cache (which caches tracks passively as they stream), selecting an Album, Playlist, or Favourites for offline availability **immediately starts downloading all tracks in that collection to device storage right after user confirmation**, without waiting for any track to be played or streamed.
  - Tracks that are already present in the Rolling LRU Cache are instantaneously promoted in-place to `PINNED_PERMANENT` without re-downloading over the network; all remaining uncached tracks are immediately fetched by the active download queue up to the **Maximum Overall Storage Limit** (`maxOverallCacheBytes`).
  - Reconciles changes automatically on subsequent catalog syncs when new tracks are added to pinned playlists or favourites on the server.
  - If a track belongs to multiple pinned collections (e.g., both a cached Album and a cached Playlist), its audio file is stored once on disk and reference-counted across active pins; unpinning one collection only demotes/removes tracks that are no longer referenced by any other pinned Album, Playlist, or active Favourites pin.

### 2. Album & Playlist View Offline Availability & Confirmation Flow
- **Direct Toggle + Confirmation in Album & Playlist Detail Views (Phone & Car):**
  - Every **Album Detail** view and **Playlist Detail** view includes an explicit **"Available Offline" / "Cache Offline"** action in the collection header alongside *Play All* and *Shuffle*.
  - Tapping to enable offline availability presents a **confirmation prompt** showing the collection name, track count, and estimated download size (compared against remaining capacity under `maxOverallCacheBytes`).
  - **Immediate Download After Confirmation:** Upon confirmation, OpenPlayer pins the Album or Playlist (`pinAlbum` / `pinPlaylist`) and **immediately dispatches an active download job** for all uncached tracks in the collection (`Downloading X / N tracks...` $\rightarrow$ `Available Offline • Y MB`), so the entire album or playlist is ready on disk before the user leaves Wi-Fi/coverage—without needing to play or stream the tracks first.
  - Toggling offline availability off from the Album/Playlist view (or clearing it from Settings) cancels any in-flight downloads for that collection, unpins it, and removes/demotes its unreferenced tracks from pinned storage.

### 3. Settings — Cache & Offline Mode Controls (Phone & Car)
All caching behavior is centrally managed from the **Settings** screen on both Phone and Car:
- **Offline Mode Switch (`offlineOnlyMode`):**
  - Dedicated toggle in **Settings** to turn **Offline Mode** On or Off.
  - When **Offline Mode** is enabled:
    - The player's UI filters library and navigation surfaces to display **only cached playlists** (along with cached albums and cached favourite tracks), hiding uncached server-only collections so the user can browse and play without dead links.
    - All network streaming and background sync requests are suspended; `DualTierCacheManager.resolvePlaybackSource()` serves exclusively local on-device files.
- **Storage & Rolling Cache Limits:**
  - **Maximum Overall Storage Limit (`maxOverallCacheBytes`):** Hard ceiling for total on-device cache usage (`Pinned Offline + Rolling LRU`, e.g., `1 GB`, `2 GB`, `5 GB`, `10 GB`, `20 GB`, `50 GB`).
  - **Maximum Rolling Cache Storage Limit (`rollingCacheMaxBytes`):** Maximum byte budget allocated to the rolling LRU cache (must be $\le$ Maximum Overall Storage Limit, e.g., `512 MB`, `1 GB`, `2 GB`, `5 GB`, `10 GB`).
  - **Number of Tracks Cached in Rolling Cache (`rollingCacheMaxTrackCount`):** Configurable cap on the maximum number of tracks kept in the rolling LRU cache (e.g., `25`, `50`, `100`, `200`, `500` tracks).
- **Favourites Caching Toggle (`pinFavoritesEnabled`):**
  - Turn On/Off automatic on-device caching of all **Favourites** tracks directly from Settings.
  - Turning it On pins and downloads all current and newly starred tracks; turning it Off unpins the Favourites collection and frees unreferenced tracks.
- **Cached Albums & Cached Playlists Management List:**
  - Settings displays the complete list of **Cached Playlists** and **Cached Albums**, showing each item's title, cached track count, and storage footprint on device.
  - Users can **Clear Individual Cached Playlists or Albums** (one-tap remove/unpin button per row) or use **"Clear All Cached Playlists"** / **"Clear All Cached Albums"** / **"Clear Rolling Cache"** actions to reclaim device storage immediately.
- **Independent Streaming & Download Quality Presets:**
  - **Wi-Fi Streaming Quality:** Original (Direct Play) / 320 kbps / 192 kbps / 128 kbps.
  - **Cellular / Car Streaming Quality:** Configurable bitrate (e.g., 192 kbps or 128 kbps Opus) for instant start and zero buffering in weak cellular coverage areas.
  - **Offline Download Quality:** Choose whether cached albums, playlists, and favourites download in Lossless or compressed preset (e.g., 320 kbps / 192 kbps Opus) to balance fidelity and disk space.

---

## 7. Android Automotive OS (AAOS) & Car UX Design Rules

To ensure seamless Google Play Automotive review approval and driver ergonomics, OpenPlayer strictly adheres to Google's **Android for Cars — Design for Driving** guidelines ([developers.google.com/cars/design](https://developers.google.com/cars/design)).

### Architectural Division of Responsibility
- **Vehicle OEM (Car Maker):** Renders the overarching driving UI (the media center framework, app bar, navigation tabs, now-playing screen, playback buttons, and instrument cluster/HUD integration). Media applications do **not** render custom UI windows or web views while the vehicle is in motion.
- **App Developer (OpenPlayer):** Responsible for the content structure exposed via `MediaLibraryService`, metadata tagging, playback session actions, and custom screens for **Settings** and **Sign-In** while parked.

### 1. Media Browse Tree Rules (Google Design for Driving)
Exposed via `OpenPlayerMediaLibraryService` (`androidx.media3`):
- **Maximum 4 Top-Level Tabs:** Google enforces a hard ceiling of 4 top-level tabs on AAOS to minimize driver cognitive load:
  - **Tab 1: Home (`tab_home`):** Tailored curated content (*Full Library Shuffle*, *Favorites Shuffle*, *Active Car Party Jam*, and *Last Played*). Uses Grid layout hint (`EXTRA_CONTENT_STYLE_BROWSABLE = 2`).
  - **Tab 2: Shuffles (`tab_shuffles`):** Discovery mix cards (*By Genre* and *By Decade* `1960s`–`2020s`). Uses Grid layout hint (`EXTRA_CONTENT_STYLE_BROWSABLE = 2`).
  - **Tab 3: Library (`tab_library`):** Hierarchical catalog (*Playlists*, *Artists* with Best-Of headers, *Albums*). Uses List layout hint (`EXTRA_CONTENT_STYLE_BROWSABLE = 1`).
  - **Tab 4: Offline (`tab_offline`):** Zero-connectivity filter displaying Pinned and Cached music for driving through cellular dead zones.
- **Content Style Hints:**
  - `android.media.browse.CONTENT_STYLE_BROWSABLE_HINT`: Grid (2) for collections/albums, List (1) for lists.
  - `android.media.browse.CONTENT_STYLE_PLAYABLE_HINT`: List (1) for playable track items.
- **Unauthenticated Error Resolution (`EXTRA_ERROR_RESOLUTION_ACTION_INTENT`):**
  - When the app is opened without a configured server, `onGetLibraryRoot()` injects:
    - `"android.media.extras.ERROR_RESOLUTION_ACTION_INTENT"` carrying a `PendingIntent` that routes to `CarSignInAndJamActivity`.
    - `"android.media.extras.ERROR_RESOLUTION_ACTION_LABEL"` set to `"Sign In"`.
  - This allows OEM dashboard media templates (Volvo, Polestar, GM, Renault) to display a native prompt directly inviting the driver to authenticate.

### 2. Custom Parked Screens (Sign-In & Settings) Design Rules
Implemented in `:app-automotive` (`CarSignInAndJamActivity.kt`):

| Rule | Requirement Level | Rationale & Specification | Implementation in OpenPlayer |
| :--- | :--- | :--- | :--- |
| **Top-Left Close Affordance** | **MUST** | Drivers must have a predictable, instant exit from any full-screen overlay back to the OEM media center. | Dedicated `Close` button at top-left ($96 \times 76\text{dp}$) invoking `finish()`. |
| **Minimum Touch Targets** | **MUST** | Touch targets must be at least **$76 \times 76\text{dp}$** to ensure reliable tapping while vehicle vibrations occur. | All buttons, text fields, and selection pills enforce `minHeight = 76dp` and square targets $\ge 76\text{dp}$. |
| **In-Car Typography Scale** | **MUST** | Dashboard screens are viewed at greater distance than phones: **$\ge 32\text{dp}$ for primary text**, **$\ge 24\text{dp}$ for secondary text**. | Section headers set to $32\text{sp}$, labels & inputs set to $24\text{sp}$–$26\text{sp}$, QuickConnect PIN set to $48\text{sp}$ monospace. |
| **Contrast Ratio** | **MUST** | Minimum **4.5:1** contrast ratio between foreground elements and background. | Dark theme (`#0B0F17`) with text (`#FFFFFF`, `#E2E8F0`) and primary buttons (`#4ADE80` with dark text) achieving $> 10:1$ contrast. |
| **Target Spacing** | **SHOULD** | At least **$24\text{dp}$** spacing between distinct interactive elements to prevent accidental mis-taps. | Inter-element spacing configured to $\ge 24\text{dp}$ across all forms and action groups. |
| **Dark Theme** | **SHOULD** | Use a dark theme across all custom screens to eliminate glaring light in low-light/night driving. | Default dark theme across all activities, dialogs, and overlays. |
| **String Conciseness** | **SHOULD** | Restrict text strings to $\le 120$ characters to maintain quick glanceability. | Clean step-by-step instructions (e.g. 3 concise steps for QuickConnect). |
| **Preferred Auth Flow** | **RECOMMENDED** | Phone sign-in / PIN code rather than typing credentials on the car screen. | **Jellyfin QuickConnect** displays a 6-digit code on the dashboard with background polling loop. |

### 3. Professional UI Styling & Tone
- **No Raw Unicode Emojis / AI Glyphs:** The interface strictly avoids decorative emoji icons (e.g. car symbols, warning symbols, generic unicode media symbols). Clean text labels (`Play`, `Pause`, `Prev`, `Next`, `Shuffle`, `Save`, `Favorite`) and native vector graphics maintain a production-grade, OEM-compatible aesthetic.
- **Custom MediaSession Controls on Car Now-Playing Screen:**
  - Favorite Toggle (syncs directly to server)
  - Shuffle Mode Toggle (anchor-preserving queue shuffle)
  - Repeat Mode Toggle (`OFF`, `REPEAT_ALL`, `REPEAT_ONE`)

---

## 8. Phased Implementation Roadmap

### Phase 1: KMP Repository Setup, Database & Jellyfin Provider
- Initialize Kotlin Multiplatform project (`:shared:*`, `:app-android`, `:app-automotive`, `:app-ios`).
- Implement `MusicServerProvider` interface and `JellyfinProvider` (Auth, QuickConnect, Paginated & Delta Catalog Sync, Playlists, Universal Audio Stream URLs, Scrobbling).
- Build SQLDelight schema + FTS5 search index for Tracks, Albums, Artists, Genres, Decades, and Playlists.

### Phase 2: Playback Engine, Smart Shuffles & DSP
- Build the shared Queue Manager (Play All, Shuffle, Play From Track $N$, anchor-preserving shuffle toggle).
- Implement Smart Shuffle generators (Full Library, Genre, Decade, Artist Best-Of & Artist Shuffle).
- Integrate `Media3` (Android/AAOS) and `AVAudioEngine`/`AVPlayer` (iOS) with **Gapless Playback**, **ReplayGain** (Track/Album modes), **Smart Crossfade**, and **Equalizer**.

### Phase 3: Dual-Tier Offline Cache & Streaming Quality
- Implement network-aware quality switching (Wi-Fi vs. Cellular vs. Download profiles) and persistent on-device audio file storage for both Phone and Car apps.
- Implement **Rolling LRU Cache** with configurable **Maximum Overall Storage Limit**, **Maximum Rolling Cache Storage Limit**, **Maximum Number of Cached Tracks in Rolling Cache**, and lookahead pre-buffering of upcoming queue tracks.
- Implement **Pinned Offline Downloads** for **Favourites** (toggled from Settings), **Playlists**, and **Albums** (toggled from Album/Playlist detail views with confirmation) that **immediately download all tracks to device storage upon confirmation** without waiting for playback/streaming, plus automatic delta reconciliation and reference-counted track cleanup.

### Phase 4: Mobile UI (Compose Multiplatform)
- Build responsive Library, Album, Playlist (with per-album and per-playlist offline availability toggle, confirmation dialog, and live download progress), Artist (with Best-Of header), Genre/Decade discovery cards, Search, Now Playing sheet, and Queue editor.
- Build comprehensive **Cache & Offline Settings**: Offline Mode switch (filtering player UI to show only cached playlists/collections), overall & rolling cache storage limits, rolling cache track count limit, Favourites caching toggle, and a full list of cached Albums & Playlists with individual and "Clear All" actions.

### Phase 5: Car Party / Group Jams (QR + Jellyfin WebSocket Sync)
- Implement Jam Host & Guest state machine over Jellyfin WebSockets / SyncPlay.
- Build QR Code generator (Host) and scanner/deep-link handler (Guest) + automatic "Host on Same Server" discovery banner.
- Build Guest "Jam Controller Mode" (live synced Now Playing + Queue addition/reordering while Host outputs the audio).

### Phase 6: Android Automotive OS (AAOS), Android Auto & CarPlay
- Expose `MediaLibraryService` browse tree with 4 car-optimized tabs (including Offline tab filtering) and custom `MediaSession` actions.
- Build the `:app-automotive` flavor with Parked Login (QuickConnect), Car Jam Host support, Album/Playlist caching toggles, and in-car Cache & Offline Mode Settings.
- Wire iOS `CPTemplateApplicationSceneDelegate` for Apple CarPlay parity.
