# OpenPlayer

Cross-platform, self-hosted-first music player for **Android**, **iOS**, **Android Auto / Apple CarPlay**, and **Android Automotive OS (AAOS)**.

## Highlights
- **Pluggable Server Architecture (`:shared:core-provider`):**
  - **Jellyfin (`:provider-jellyfin`):** Username/password and passwordless **QuickConnect** authentication (for car dashboards), incremental and periodic catalog and playlist sync, `/Audio/{Id}/universal` direct play and configurable transcoding presets (with automatic fallback), favorites sync, and server-relayed **Party Jams**.
  - **Navidrome (`:provider-navidrome`):** Subsonic / OpenSubsonic REST API v1.16.1 provider with salted MD5 token authentication, OpenSubsonic `replayGain` tags, `getTopSongs` support, favorites sync, and `stream.view` direct play and transcoding presets.
- **One Repo, Multiple Platform Entrypoints:**
  - `:app-android`: Android Compose Multiplatform UI + **Android Auto** projection + **Google Cast**.
  - `:app-automotive`: Native **Android Automotive OS (AAOS)** car APK (`android.hardware.type.automotive`) with Parked QuickConnect login & Car Party Jam QR Host screen.
  - `app-ios`: Native **iOS** SwiftUI host + **Apple CarPlay** scene delegate.
  - Android and AAOS share the exact same `OpenPlayerMediaLibraryService` (`androidx.media3`) in `:shared:core-playback`.
- **Smart Shuffles & Navigation:**
  - **Full Library Shuffle**, **Favorites Shuffle**, **Genre Shuffle**, and **Decade Radios** (grouped by release year, with podcast/audiobook exclusion from music shuffles and sequential spoken-word playback).
  - **Artist "Best Of" & Artist Shuffle:** Composite ranking using Favorites, Star/Community Ratings, and Play Counts.
  - **Album & Playlist Navigation:** Play All, Shuffle All, or **Start From Track N** (preserving tracks $1 \dots N-1$ and $N+1 \dots \text{end}$ in the queue, with anchor-preserving dynamic shuffle toggling).
- **Dual-Tier Offline Cache (`:shared:core-cache`):**
  - **Tier 1 (Rolling LRU Cache):** Automatically caches streamed tracks up to configurable byte and track-count quotas.
  - **Tier 2 (Pinned Offline Cache):** Permanent offline storage for Favorites, selected Playlists, and Albums, protected from LRU eviction.
- **Audio DSP Pipeline (OpenPlayer Pro):**
  - **ReplayGain** (Track & Album loudness leveling with peak clipping protection) and **Smart Album-Aware Crossfade** (equal-power 3s/6s/10s transitions that automatically bypass crossfade between consecutive tracks of the same album).
- **Car Party / Group Jams (`:shared:core-jam`, Jellyfin only):**
  - **Host Speaker Mode (Pro):** Only the Host device (car head unit or party speaker phone) outputs physical audio.
  - **Guest Controller Mode (Free):** Friends scan the Host's QR code or open the invite link (`https://openplayer.org/jam#...`, keeping session parameters in the URL `#fragment`) to inspect the live queue, search the library, send tracks, and control playback without entering your server password.
  - **Planned (Tier 2 Roadmap):** E2E-encrypted WebSocket relay (`jam.openplayer.org` on Cloudflare Workers Free Tier + Durable Objects WebSocket Hibernation API) so host Jellyfin tokens never leave the host device.
- **OpenPlayer Pro (`:shared:core-billing`):**
  - Optional Pro entitlement via Google Play Billing supporting Party Jam hosting (Jellyfin), Smart Crossfade, ReplayGain, and Auto-Add to Queue across phone and vehicle.

---

## Automotive & Android for Cars Design Rules

OpenPlayer strictly follows Google's **Android for Cars — Design for Driving** guidelines ([developers.google.com/cars/design](https://developers.google.com/cars/design)).

### 1. Division of Design Responsibilities
- **Car Maker (vOEM):** Renders the driving media center UI (app bar, tabs, playback controls, queue sheet, steering wheel and cluster integration). Apps do **not** render custom media playback views while driving.
- **App Developer:** Supplies content metadata, browse trees, custom playback actions (Favorite, Shuffle, Repeat), and builds dedicated custom screens for **Sign-In** and **Settings** while parked.

### 2. Custom Parked Screens (Sign-In & Settings) Specifications
Applies to `:app-automotive` parked flows (`CarSignInAndJamActivity`):

| Rule | Requirement Level | Specification | Implementation in OpenPlayer |
| :--- | :--- | :--- | :--- |
| **Top-Left Close Affordance** | **MUST** | Provide an explicit Close affordance at the top-left to exit overlay/settings. | Dedicated `76x76dp` back/exit button (`ic_arrow_back`) at top-left returning to the Car Media Center (`exitToCarMediaCenter()`). |
| **Minimum Touch Targets** | **MUST** | Touch targets must be at least **$76 \times 76\text{dp}$**. | All buttons, text fields, and selection pills enforce `minHeight = 76dp` and square targets $\ge 76\text{dp}$. |
| **In-Car Typography Scale** | **MUST** | **$\ge 32\text{dp}$** for primary text, **$\ge 24\text{dp}$** for secondary text. | Section titles set to $32\text{sp}$, labels & inputs set to $24\text{sp}$–$26\text{sp}$, QuickConnect code at $48\text{sp}$. |
| **Contrast Ratio** | **MUST** | Minimum **4.5:1** contrast between text/icons and background. | High-contrast dark surfaces (`#0A0B0E` / `#12141A`) with `#F8FAFC` / `#94A3B8` text and `#F97316` / `#FBBF24` accents. |
| **Target Spacing** | **SHOULD** | At least **$24\text{dp}$** spacing between distinct interactive elements. | Spacing between all controls and buttons set to $\ge 24\text{dp}$. |
| **Dark Theme** | **SHOULD** | Unified dark theme across all custom views to eliminate driver glare at night. | Fully implemented dark palette across all activities and overlays. |
| **String Conciseness** | **SHOULD** | Keep text strings concise (recommended $\le 120$ characters) to minimize cognitive load. | Glanceable step-by-step instructions. |
| **Preferred Auth Flow** | **RECOMMENDED** | Phone sign-in / PIN code rather than typing credentials on the car screen. | **Jellyfin QuickConnect** displays a 6-digit code on the dashboard with background polling loop. |

### 3. Media Browse Tree Guidelines
Applies to `OpenPlayerMediaLibraryService` (`MediaLibraryService`):
- **Maximum 4 Top-Level Tabs:** Strictly enforced:
  1. `Mixes` (Shuffle All, Favorites Shuffle, Active Car Party Jam, and Last Played)
  2. `Shuffles` (By Genre and Decade)
  3. `Library` (Playlists, Artists, Albums)
  4. `Offline` (Pinned & Cached Music)
- **Content Style Hints:**
  - `EXTRA_CONTENT_STYLE_BROWSABLE = 2` (Grid) for collections, albums, and playlists.
  - `EXTRA_CONTENT_STYLE_PLAYABLE = 1` (List) for track rows.
- **Unauthenticated Error Resolution:**
  - When no server is configured, the service injects `EXTRA_ERROR_RESOLUTION_ACTION_INTENT` with a `PendingIntent` launching the parked setup screen, plus `EXTRA_ERROR_RESOLUTION_ACTION_LABEL = "Sign In"`.
- **UI Tone & Typography:**
  - Clean, professional text without raw unicode emojis or AI icon glyphs.

---

## Local Development & Testing

Requires **JDK 17** and Android SDK (`compileSdk = 36`).

### Running Unit Tests
```bash
# Run all unit tests across modules
./gradlew testDebugUnitTest

# Run core playback tests (smart shuffles, queue, ReplayGain, crossfade)
./gradlew :shared:core-playback:testDebugUnitTest
```

### Running Android Phone / Tablet App (`:app-android`)
```bash
./gradlew :app-android:installDebug
adb shell am start -n org.openplayer/org.openplayer.android.MainActivity
```
- First launch opens the **Server Setup Wizard** to connect your Jellyfin or Navidrome server.
- Optional demo mode (*"Explore with Sample Library"*) is available to preview the UI without live credentials.

### Running Android Automotive OS App (`:app-automotive`)
```bash
# Target an Android Automotive OS AVD (e.g. 1024p landscape)
./gradlew :app-automotive:installDebug
adb shell am start -n org.openplayer/org.openplayer.automotive.CarSignInAndJamActivity
```
- Displays the parked car setup screen (QuickConnect code generation and server pairing) meeting the 76dp touch target and 32dp/24dp typography standards.

### Testing Android Auto Projection (Desktop Head Unit)
```bash
adb forward tcp:5277 tcp:5277
~/Library/Android/sdk/extras/google/auto/desktop-head-unit
```

---

## Security & Contributing

- **Security Policy:** See [SECURITY.md](SECURITY.md) for private vulnerability reporting and security architecture details.
- **Contributing:** See [CONTRIBUTING.md](CONTRIBUTING.md) for PR guidelines and contributor licensing terms.

---

## License

This project is licensed under the **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)** with a Section 7 Linking Exception for Google Play Services / Billing / Cast and Apple iOS / CarPlay SDKs — see the [LICENSE](LICENSE) file for details.

