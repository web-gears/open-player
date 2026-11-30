---
name: OpenPlayer
description: High-precision self-hosted music player for mobile and automotive cockpits
colors:
  primary: "#f97316"
  primary-deep: "#ea580c"
  secondary: "#fbbf24"
  tertiary: "#f43f5e"
  carbon-obsidian: "#0a0b0e"
  anodized-charcoal: "#12141a"
  machined-graphite: "#1a1d26"
  specular-hairline: "#262a36"
  phosphor-white: "#f8fafc"
  instrument-grey: "#94a3b8"
  etched-slate: "#64748b"
typography:
  display:
    fontFamily: "Inter, Roboto, SF Pro Display, system-ui, sans-serif"
    fontSize: "32px"
    fontWeight: 700
    lineHeight: 1.2
    letterSpacing: "-0.02em"
  headline:
    fontFamily: "Inter, Roboto, SF Pro Display, system-ui, sans-serif"
    fontSize: "24px"
    fontWeight: 700
    lineHeight: 1.25
    letterSpacing: "-0.015em"
  title:
    fontFamily: "Inter, Roboto, SF Pro Text, system-ui, sans-serif"
    fontSize: "18px"
    fontWeight: 700
    lineHeight: 1.3
    letterSpacing: "-0.01em"
  body:
    fontFamily: "Inter, Roboto, SF Pro Text, system-ui, sans-serif"
    fontSize: "15px"
    fontWeight: 500
    lineHeight: 1.45
    letterSpacing: "normal"
  label:
    fontFamily: "JetBrains Mono, Roboto Mono, SF Mono, monospace"
    fontSize: "12px"
    fontWeight: 600
    lineHeight: 1.2
    letterSpacing: "0.02em"
    fontFeature: "tnum"
rounded:
  sm: "8px"
  md: "12px"
  lg: "16px"
  xl: "24px"
  pill: "9999px"
spacing:
  xs: "6px"
  sm: "10px"
  md: "16px"
  lg: "24px"
  xl: "32px"
components:
  button-primary:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.carbon-obsidian}"
    typography: "{typography.body}"
    rounded: "{rounded.md}"
    padding: "14px 24px"
    height: "48px"
  button-primary-active:
    backgroundColor: "{colors.primary-deep}"
    textColor: "{colors.phosphor-white}"
    rounded: "{rounded.md}"
    padding: "14px 24px"
    height: "48px"
  button-automotive-primary:
    backgroundColor: "{colors.primary-deep}"
    textColor: "{colors.phosphor-white}"
    typography: "{typography.headline}"
    rounded: "{rounded.md}"
    padding: "18px 28px"
    height: "76px"
  button-secondary:
    backgroundColor: "{colors.machined-graphite}"
    textColor: "{colors.phosphor-white}"
    typography: "{typography.body}"
    rounded: "{rounded.md}"
    padding: "12px 20px"
    height: "48px"
  card-module:
    backgroundColor: "{colors.anodized-charcoal}"
    textColor: "{colors.phosphor-white}"
    rounded: "{rounded.md}"
    padding: "16px"
  mini-player-bar:
    backgroundColor: "{colors.machined-graphite}"
    textColor: "{colors.phosphor-white}"
    rounded: "{rounded.lg}"
    padding: "10px 14px"
    height: "68px"
---

# Design System: OpenPlayer

## Overview

**Creative North Star: "The Night Cockpit Studio"**

OpenPlayer merges tactile audiophile hardware precision with the glare-free clarity of a modern automotive instrument cluster. Inspired by Braun industrial design, Polestar cockpit instrumentation, and studio reference monitors, every surface feels machined rather than painted. Deep obsidian and charcoal enclosures recede in night-driving conditions, allowing album artwork and warm Signal Orange indicators to command immediate, effortless focus.

The interface rejects generic developer-dashboard slate palettes, fuzzy drop shadows, decorative glassmorphism, and unicode emoji clutter. Depth is established through stepped tonal anodized surfaces and crisp 1dp specular hairline borders. Whether operated one-handed on a phone or at arm's length on an Android Automotive head unit, controls present unmistakable boundaries, high-contrast typography, and tabular numerical readouts.

**Key Characteristics:**
- Glare-free Carbon Obsidian and Anodized Charcoal enclosures engineered for night driving and dim listening rooms.
- Signal Orange and Instrument Amber accents that guide eye movement to active transport controls without causing visual fatigue.
- Tactile 1dp specular hairline borders (`#262a36`) defining cards, inputs, and cockpit controls in place of diffuse drop shadows.
- Tabular numeral discipline (`tnum`) across all track numbers, scrubbers, bitrate readouts, and QuickConnect pairing codes.
- Adaptive dual-scale ergonomics: compact 48dp+ tactile density on handhelds paired with uncompromising 76dp+ targets on Android Automotive OS.

## Colors

The palette pairs light-absorbing carbon and graphite enclosures with high-visibility warm amber and signal orange instrumentation.

### Primary
- **Signal Orange** (`#f97316`): Primary transport triggers (Play, Shuffle All), active navigation states, and scrubber progress fills.
- **Burnt Amber** (`#ea580c`): High-contrast fill for large Android Automotive primary action buttons where white text requires >7:1 contrast, as well as pressed states on mobile.

### Secondary
- **Instrument Amber** (`#fbbf24`): Era and decade station highlights, audio DSP status indicators (ReplayGain, lossless badges), and active queue highlights.

### Tertiary
- **Crimson Pulse** (`#f43f5e`): Reserved strictly for Favorite heart toggles and destructive disconnect actions.

### Neutral
- **Carbon Obsidian** (`#0a0b0e`): Root application background across mobile and automotive viewports, eliminating LCD backlight bleed at night.
- **Anodized Charcoal** (`#12141a`): Standard container surface for collection cards, track rows, and list modules.
- **Machined Graphite** (`#1a1d26`): Elevated interactive surface for the persistent mini-player bar, hero shuffle deck, artwork wells, and secondary buttons.
- **Specular Hairline** (`#262a36`): Structural 1dp border stroke applied to cards, inputs, and tonal buttons to provide crisp hardware separation.
- **Phosphor White** (`#f8fafc`): Primary text and active icon tint, balanced to prevent halation against dark backgrounds.
- **Instrument Grey** (`#94a3b8`): Secondary metadata including artist names, album release years, and track counts.
- **Etched Slate** (`#64748b`): Technical captions, inactive tab icons, and empty-state guidance.

### Named Rules
**The Signal Discipline Rule.** Signal Orange (`#f97316`) and Burnt Amber (`#ea580c`) are reserved exclusively for playable triggers, active transport indicators, and primary CTAs—never for decorative backgrounds or static banners.
**The Crimson Exclusivity Rule.** Crimson Pulse (`#f43f5e`) appears only on Favorited hearts and destructive confirmations so a starred track is scannable at a glance.

## Typography

**Display Font:** Inter / Roboto / SF Pro Display (`system-ui, sans-serif`)
**Body Font:** Inter / Roboto / SF Pro Text (`system-ui, sans-serif`)
**Label/Mono Font:** JetBrains Mono / Roboto Mono / SF Mono (`monospace`) with `font-variant-numeric: tabular-nums` (`tnum`)

**Character:** Clean neo-grotesque proportions for immediate legibility at a glance, paired with tabular monospace precision for timecodes, track indices, and pairing PINs.

### Hierarchy
- **Display** (700 weight, 32px / 32sp, 1.2 line-height, -0.02em tracking): Automotive primary headers, full-screen Now Playing track titles, and QuickConnect pairing codes.
- **Headline** (700 weight, 24px / 24sp, 1.25 line-height, -0.015em tracking): Mobile screen titles, hero module headings, and Automotive card titles.
- **Title** (700 weight, 18px / 18sp, 1.3 line-height, -0.01em tracking): Section headers ("Recently Played", "Decade Radios", "Mix by Genre") and collection titles.
- **Body** (500 weight, 15px / 15sp on mobile, 20sp on automotive, 1.45 line-height): Track row titles, artist subtitles, and settings descriptions.
- **Label** (600 weight, 12px / 12sp on mobile, 18sp on automotive, 1.2 line-height, `tnum`): Scrubber timestamps, track numbers, codec/bitrate readouts, and count pills.

### Named Rules
**The Tabular Timecode Rule.** Every numerical readout that increments or aligns vertically—scrubber elapsed/remaining time, track list indices, and QuickConnect codes—must enable `tnum` (tabular numerals) so digits never jitter during playback.
**The No-Eyebrow Rule.** Section and card headings stand on their own weight without uppercase kicker labels above them; collection type and artist metadata belong in the subtitle below the title.

## Layout

OpenPlayer operates on an 8dp spatial grid with two adaptive density tiers governed by the target hardware:

- **Mobile Handheld Tier (Android & iOS):**
  - Outer screen padding: `16dp` horizontal, `12dp` vertical.
  - Section vertical rhythm: `24dp` between major home sections; `10dp` between a section header block and its content rail.
  - Card grids & horizontal rails: `12dp` gap between cards in `LazyRow` carousels (`156dp` card width for Recently Played and Decade modules).
  - Persistent bottom stack: Floating Machined Graphite mini-player bar (`68dp` height, `12dp` horizontal margin) docked above the 4-tab navigation bar.
- **Automotive Cockpit Tier (AAOS):**
  - Outer cockpit padding: `28dp` horizontal, `20dp` vertical.
  - Minimum touch target floor: `76dp x 76dp` on every interactive control, button, tab, and favorite toggle.
  - Target separation: Minimum `16dp`–`24dp` gap between adjacent interactive targets to prevent mis-taps under vehicle vibration.
  - Maximum 2-column grid for dashboard stations and Recently Played cards so titles remain legible without horizontal scrolling while driving.

## Elevation & Depth

OpenPlayer uses **stepped tonal layering with 1dp specular hairline borders** rather than drop shadows. In a dark cockpit environment, black drop shadows disappear against `#0a0b0e` backgrounds, whereas a `1dp` border in Specular Hairline (`#262a36`) catches the eye like a chamfered aluminum edge.

- **Level 0 (Canvas):** Carbon Obsidian (`#0a0b0e`) — base viewport.
- **Level 1 (Module):** Anodized Charcoal (`#12141a`) + `1dp` `#262a36` border — track rows, library cards, genre tiles.
- **Level 2 (Interactive Deck):** Machined Graphite (`#1a1d26`) + `1dp` `#262a36` border — Hero Shuffle deck, persistent mini-player bar, modal sheets, and active filter chips.

### Named Rules
**The Chamfered Edge Rule.** Every card, button container, and floating bar on dark surfaces carries a `1dp` stroke in Specular Hairline (`#262a36`) (or `#38261a` warm amber tint on primary-accented modules) instead of an ambient drop shadow.

## Shapes

The form language balances machined precision with approachable tactile ergonomics:

- **Hero & Floating Decks (`16dp` radius):** Used for the Home Library Shuffle hero module, persistent mini-player bar, and modal sheet top corners.
- **Collection Cards & Cockpit Buttons (`12dp` radius):** Standard corner radius for Recently Played cards, Decade Radio tiles, track rows, and Android Automotive buttons.
- **Framed Artwork Wells (`8dp` radius):** Inner container radius for album and playlist artwork thumbnails inside cards and rows.
- **Circular Transport Triggers (`9999px` pill/circle):** Primary Play/Pause and Shuffle trigger buttons use full circular geometry to distinguish immediate audio transport from navigation containers.

## Components

### Buttons
- **Character:** Hardware-inspired, unmistakable triggers with crisp borders and zero emoji clutter.
- **Shape:** `12dp` rounded rectangle for standard actions; full circle (`9999px`) for primary hero transport buttons.
- **Primary:** Signal Orange (`#f97316`) background with Carbon Obsidian (`#0a0b0e`) icon/text on mobile (`48dp`–`56dp`), and Burnt Amber (`#ea580c`) with Phosphor White (`#f8fafc`) text on Automotive (`76dp`–`84dp` height).
- **Secondary / Tonal:** Machined Graphite (`#1a1d26`) fill with `1dp` Specular Hairline (`#262a36`) border and Phosphor White text.

### Chips
- **Character:** Low-profile selector pills for library subcategories and genre stations.
- **Style:** Anodized Charcoal (`#12141a`) unselected with `1dp` `#262a36` border; Signal Orange (`#f97316`) fill with Carbon Obsidian bold text when selected.

### Cards / Containers
- **Character:** Precision-framed media modules with recessed artwork wells.
- **Corner Style:** `12dp` outer radius, `8dp` inner artwork well radius.
- **Background:** Anodized Charcoal (`#12141a`) with `1dp` Specular Hairline (`#262a36`) border.
- **Internal Padding:** `14dp` on mobile cards; `16dp`–`20dp` on Automotive cards.

### Inputs / Fields
- **Style:** Machined Graphite (`#1a1d26`) fill, `12dp` radius, `1dp` Specular Hairline (`#262a36`) border, Phosphor White text.
- **Focus:** `2dp` Signal Orange (`#f97316`) border stroke.

### Navigation
- **Mobile Navigation Bar:** Carbon Obsidian (`#0a0b0e`) bar with top `1dp` `#262a36` divider, 4 destinations (Home, Library, Favourites, Settings), active icon and label in Signal Orange (`#f97316`), inactive in Instrument Grey (`#94a3b8`).
- **Automotive Top Bar:** 4 high-contrast `76dp`-tall cockpit tab buttons in a horizontal rail; active tab filled with Signal Orange (`#f97316`) and dark text, inactive in Anodized Charcoal (`#12141a`) with `1dp` `#262a36` border.

### Persistent Mini-Player & Now Playing Deck
- **Character:** The signature instrument bar docked across all screens whenever a queue is active.
- **Structure:** Machined Graphite (`#1a1d26`) container with `16dp` radius and `1dp` `#262a36` border, displaying a `44dp` (`56dp` on car) framed artwork well, bold track title, secondary artist readout, and three pure vector icon controls: Favorite heart (`#f43f5e` when active), Play/Pause, and Skip Next. Tapping anywhere on the bar expands the full Now Playing studio modal.

## Do's and Don'ts

### Do:
- **Do** use pure vector drawables (`ImageButton` on Automotive, `Icon` on Compose) for all transport and favorite controls without text labels on icon buttons.
- **Do** frame all cards, Automotive buttons, and input fields with a `1dp` Specular Hairline (`#262a36`) border and `12dp`–`16dp` corner radius.
- **Do** enforce `>= 76dp x 76dp` touch targets and `>= 24sp` secondary / `>= 32sp` primary typography on all Android Automotive screens.
- **Do** apply tabular numerals (`tnum`) to all track numbers, durations, scrubbers, and QuickConnect codes.

### Don't:
- **Don't** use raw unicode emojis or symbol characters (`▶`, `🔀`, `♥`, `✓`) inside button labels or UI copy; use vector icons.
- **Don't** place uppercase kicker or eyebrow labels above card titles or section headings; let the title lead and place metadata in the subtitle below.
- **Don't** render unstyled sharp rectangular `setBackgroundColor` blocks on Android Automotive; always apply rounded `GradientDrawable` backgrounds with hairline borders.
- **Don't** use Signal Orange for non-interactive decoration; keep it as the unmistakable cue for playable and active controls.
