# Product

## Platform

adaptive

## Users

Self-hosters and music enthusiasts who manage personal music libraries on Jellyfin or Navidrome/Subsonic servers, and demand high-fidelity, uncompromised music playback on their personal mobile devices and in their vehicles. They commute daily, embark on long road trips, and drive with passengers and friends.

## Product Purpose

OpenPlayer provides a fast, offline-first, native-feeling music player that bridges personal self-hosted music servers with mobile and automotive environments. It eliminates commercial streaming service lock-in and quality compromises by delivering bit-perfect streaming/caching, gapless playback, intelligent DSP, and synchronized group playback (Car Party Jams) seamlessly across phones and cars.

## Positioning

Unlike generic Subsonic/Jellyfin clients that are web ports or phone apps awkwardly scaled onto car screens, OpenPlayer is engineered with a native Android Automotive OS (AAOS) target strictly adhering to Google's Design for Driving specifications (>= 76dp touch targets, glanceable typography, parked-only setup screens with QR/QuickConnect), coupled with a first-of-its-kind Car Party Jam that turns friends' phones into collaborative queue controllers for the car's speakers without sharing passwords or physical cables.

## Operating Context

- Handheld mobile use: One-handed and two-handed touch navigation on Android and iOS devices.
- Driving in cars: Head unit displays in landscape, split between parked configuration (QuickConnect PIN pairing, Car Party Jam host QR code) and while-driving media center playback (rendered by vOEM or Android Auto/Apple CarPlay projection with steering wheel controls).
- Road trips and social gatherings: Host speaker mode running on the car head unit or home sound system, with passengers scanning the Host QR code to become Guest controllers adding and reordering tracks in real time.
- Offline and low-connectivity environments: Underground parking garages, mountain passes, and rural dead zones where playback relies on Tier 1 rolling LRU cache and Tier 2 permanently pinned offline media.

## Capabilities and Constraints

- Pluggable server backends: Jellyfin (REST, WebSockets, QuickConnect, adaptive transcoding) and Navidrome/OpenSubsonic (REST, ReplayGain, scrobbling).
- Standard Player Navigation:
  - Home: Hero shuffle, Recently Played collections (albums/playlists), Decade Radios (1960s–2020s), and Genre Mixes.
  - Library: Artists, Albums, Playlists, and Genres with full list controls (Play All, Shuffle Play) and drop-index track queuing.
  - Favourites: Instant access to starred tracks with play and shuffle controls.
  - Now Playing: Persistent bottom mini-bar across all tabs, expanding to full modal with artwork, heart toggle, scrubber, complete transport controls, and queue sheet.
- Audio DSP Pipeline: Gapless playback, ReplayGain (Track & Album mode with preamp and limiter), smart album-aware crossfade (bypasses crossfade between consecutive tracks of the same album), and multi-band EQ.
- Dual-Tier Cache: Rolling LRU cache for streamed music plus protected Pinned Offline Cache for pinned albums, playlists, and favorites.
- In-Car Design for Driving Constraints:
  - Minimum touch targets of 76x76dp for all interactive elements.
  - Typography scale >= 32dp for primary text and >= 24dp for secondary text.
  - Icon-only transport and favorite buttons (no text labels on icons).
  - Unified dark palette (#0A0B0E / #12141A) with > 10:1 contrast to prevent night glare.
  - Concise user-facing strings (<= 120 characters).
  - Parked-only custom UI activities with explicit top-left close/back affordance.

## Brand Commitments

- Name: OpenPlayer
- Tone: Focused, responsive, driver-safe, privacy-respecting, and distraction-free.
- Visual Language ("The Night Cockpit Studio"): Carbon Obsidian and Anodized Charcoal enclosures (#0A0B0E, #12141A, #1A1D26) with 1dp Specular Hairline borders (#262A36), paired with Signal Orange (#F97316 / #EA580C) primary actions and Instrument Amber (#FBBF24) accents. Crisp vector iconography and tabular numerals (`tnum`) without unicode emojis or decorative AI glyphs.

## Evidence on Hand

- Multiplatform repository structure in this repository with shared Kotlin Multiplatform modules (`core-model`, `core-billing`, `core-provider`, `core-database`, `core-cache`, `core-playback`, `core-jam`, `ui-mobile`), `app-android`, `app-automotive`, and `app-ios`.
- Formal architectural documentation in `ARCHITECTURE_PLAN.md` and `README.md`.
- Automated test suites passing for catalog synchronization, playback queue controller, smart shuffles, DSP models, and atomic snapshot persistence.

## Product Principles

1. *Driving Safety First*: Never compromise driver safety. In-car touch targets are unmissable (>= 76dp), text is glanceable (>= 24dp), and setup flows occur parked with QR and QuickConnect codes.
2. *Uninterrupted Audio*: Music must never stutter or halt when cellular connectivity drops; dual-tier local caching and resilient playback queues are non-negotiable.
3. *Zero-Friction Collaborative Jams*: Passengers should never have to pass around a phone or struggle with Bluetooth pairing; a quick QR scan gives guests synchronized queue control while the car remains the sole audio output.
4. *Audiophile Integrity with Smart Defaults*: True gapless playback, album-aware crossfade, and ReplayGain normalization must function out of the box without requiring manual audio engineering configuration.

## Accessibility & Inclusion

- Adheres strictly to Google's Android for Cars Design for Driving specifications (>= 76dp touch targets, high-contrast dark theme exceeding WCAG AAA standards).
- Accessible mobile Compose components with descriptive accessibility labels, full support for screen readers, and dynamic font scaling.
