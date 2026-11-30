#!/usr/bin/env python3
"""
Generate exact 800x1280 (Portrait) and 1024x768 (Landscape) Android Automotive OS
Car Media Center screenshots for Google Play Store compliance.
Replicates the official AAOS OEM Media Center UI bound to OpenPlayerMediaLibraryService.
"""

import os
import subprocess
import sys
import shutil

CHROME_BIN = (
    os.environ.get("CHROME_BIN")
    or shutil.which("google-chrome")
    or shutil.which("chromium")
    or shutil.which("chromium-browser")
    or "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
)
PROJECT_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

TMP_HTML_DIR = os.path.join(PROJECT_ROOT, "build", "store_screens")
USER_DATA_DIR = os.path.join(PROJECT_ROOT, "build", "chrome_screenshot_profile")

OUT_DIST_DIR = os.path.join(PROJECT_ROOT, "distribution", "play_console", "screenshots")
OUT_ASSETS_LANDSCAPE = os.path.join(PROJECT_ROOT, "assets", "store", "google-play", "car-screenshots")
OUT_ASSETS_PORTRAIT = os.path.join(PROJECT_ROOT, "assets", "store", "google-play", "car-screenshots-portrait")

os.makedirs(TMP_HTML_DIR, exist_ok=True)
os.makedirs(OUT_DIST_DIR, exist_ok=True)
os.makedirs(OUT_ASSETS_LANDSCAPE, exist_ok=True)
os.makedirs(OUT_ASSETS_PORTRAIT, exist_ok=True)

COMMON_CSS = """
* { box-sizing: border-box; margin: 0; padding: 0; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Helvetica Neue", sans-serif; -webkit-font-smoothing: antialiased; }
body {
  background-color: #0E1012;
  color: #F0F2F5;
  overflow: hidden;
  user-select: none;
}
.mono { font-family: "SF Mono", Menlo, Consolas, "Roboto Mono", monospace; }

/* Status Bar */
.status-bar {
  height: 48px;
  background: #000000;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 24px;
  font-size: 14px;
  font-weight: 500;
  color: #A0A5AB;
}
.status-left, .status-right {
  display: flex;
  align-items: center;
  gap: 16px;
}
.status-center {
  color: #E2E4E8;
  font-weight: 600;
}

/* App Bar */
.app-bar {
  height: 64px;
  background: #14171A;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 24px;
  border-bottom: 1px solid #20242A;
}
.app-brand {
  display: flex;
  align-items: center;
  gap: 12px;
}
.app-logo {
  width: 32px;
  height: 32px;
  border-radius: 50%;
  background: linear-gradient(135deg, #FF7A1A, #FF4500);
  display: flex;
  align-items: center;
  justify-content: center;
}
.app-title {
  font-size: 20px;
  font-weight: 700;
  color: #FFFFFF;
  letter-spacing: -0.3px;
}
.app-actions {
  display: flex;
  align-items: center;
  gap: 16px;
  color: #C0C5CC;
}

/* Tab Bar */
.tabs-bar {
  height: 58px;
  background: #14171A;
  display: flex;
  align-items: center;
  padding: 0 24px;
  gap: 12px;
  border-bottom: 1px solid #22262C;
}
.tab {
  height: 42px;
  padding: 0 20px;
  border-radius: 21px;
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 15px;
  font-weight: 600;
  color: #8E949C;
  background: transparent;
}
.tab.active {
  background: #252A30;
  color: #FFFFFF;
}

/* Bottom System Bar */
.system-bar {
  position: absolute;
  bottom: 0;
  left: 0;
  right: 0;
  height: 64px;
  background: #000000;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 32px;
  border-top: 1px solid #1A1D21;
}
.hvac-pill {
  display: flex;
  align-items: center;
  gap: 14px;
  background: #181A1D;
  padding: 6px 16px;
  border-radius: 20px;
  border: 1px solid #272B30;
  font-weight: 600;
  font-size: 16px;
}
.hvac-btn {
  color: #7D838A;
  font-size: 18px;
  font-weight: 400;
}
.system-nav {
  display: flex;
  align-items: center;
  gap: 28px;
}
.nav-icon {
  width: 40px;
  height: 40px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  background: #1A1D21;
  color: #FFFFFF;
}
.nav-icon.active {
  background: #2A3038;
  outline: 2px solid #FF7A1A;
}

/* Mini Playback Bar */
.mini-player {
  position: absolute;
  bottom: 64px;
  left: 0;
  right: 0;
  height: 60px;
  background: #171A1E;
  border-top: 1px solid #24282E;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 24px;
}
.mini-info {
  display: flex;
  align-items: center;
  gap: 14px;
}
.mini-art {
  width: 42px;
  height: 42px;
  border-radius: 6px;
  background: linear-gradient(135deg, #FF5E3A, #FF2A68);
  display: flex;
  align-items: center;
  justify-content: center;
}
.mini-title {
  font-size: 15px;
  font-weight: 600;
  color: #FFFFFF;
}
.mini-artist {
  font-size: 13px;
  color: #8E949C;
}
.mini-controls {
  display: flex;
  align-items: center;
  gap: 20px;
}
"""

ICONS_SVG = {
    "play": '<svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>',
    "pause": '<svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M6 19h4V5H6v14zm8-14v14h4V5h-4z"/></svg>',
    "skip_next": '<svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z"/></svg>',
    "skip_prev": '<svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M6 6h2v12H6zm3.5 6l8.5 6V6z"/></svg>',
    "shuffle": '<svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor"><path d="M10.59 9.17L5.41 4 4 5.41l5.17 5.17 1.42-1.41zM14.5 4l2.04 2.04L4 18.59 5.41 20 17.96 7.46 20 9.5V4h-5.5zm.33 9.41l-1.41 1.41 3.13 3.13L14.5 20H20v-5.5l-2.04 2.04-3.13-3.13z"/></svg>',
    "repeat": '<svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor"><path d="M7 7h10v3l4-4-4-4v3H5v6h2V7zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2v4z"/></svg>',
    "heart": '<svg width="22" height="22" viewBox="0 0 24 24" fill="#FF453A"><path d="M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z"/></svg>',
    "search": '<svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M15.5 14h-.79l-.28-.27C15.41 12.59 16 11.11 16 9.5 16 5.91 13.09 3 9.5 3S3 5.91 3 9.5 5.91 16 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z"/></svg>',
    "settings": '<svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M19.14 12.94c.04-.3.06-.61.06-.94 0-.32-.02-.64-.07-.94l2.03-1.58c.18-.14.23-.41.12-.61l-1.92-3.32c-.12-.22-.37-.29-.59-.22l-2.39.96c-.5-.38-1.03-.7-1.62-.94l-.36-2.54c-.04-.24-.24-.41-.48-.41h-3.84c-.24 0-.43.17-.47.41l-.36 2.54c-.59.24-1.13.57-1.62.94l-2.39-.96c-.22-.08-.47 0-.59.22L2.74 8.87c-.12.21-.08.47.12.61l2.03 1.58c-.05.3-.09.63-.09.94s.02.64.07.94l-2.03 1.58c-.18.14-.23.41-.12.61l1.92 3.32c.12.22.37.29.59.22l2.39-.96c.5.38 1.03.7 1.62.94l.36 2.54c.05.24.24.41.48.41h3.84c.24 0 .44-.17.47-.41l.36-2.54c.59-.24 1.13-.56 1.62-.94l2.39.96c.22.08.47 0 .59-.22l1.92-3.32c.12-.22.07-.47-.12-.61l-2.01-1.58zM12 15.6c-1.98 0-3.6-1.62-3.6-3.6s1.62-3.6 3.6-3.6 3.6 1.62 3.6 3.6-1.62 3.6-3.6 3.6z"/></svg>',
    "apps": '<svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M4 8h4V4H4v4zm6 12h4v-4h-4v4zm-6 0h4v-4H4v4zm0-6h4v-4H4v4zm6 0h4v-4h-4v4zm6-10v4h4V4h-4zm-6 4h4V4h-4v4zm6 6h4v-4h-4v4zm0 6h4v-4h-4v4z"/></svg>',
}

def get_base_scaffold(width, height, content_html, active_tab="Mixes", is_now_playing=False):
    nav_tabs = ""
    if not is_now_playing:
        tabs = ["Mixes", "Shuffles", "Library", "Offline"]
        tab_pills = "".join([
            f'<div class="tab {"active" if t == active_tab else ""}">{t}</div>' for t in tabs
        ])
        nav_tabs = f'<div class="tabs-bar">{tab_pills}</div>'

    top_header = ""
    if is_now_playing:
        top_header = f"""
        <div class="app-bar">
          <div class="app-brand">
            <svg width="24" height="24" viewBox="0 0 24 24" fill="#C0C5CC"><path d="M7.41 8.59L12 13.17l4.59-4.58L18 10l-6 6-6-6 1.41-1.41z"/></svg>
            <div class="app-logo">
              <svg width="18" height="18" viewBox="0 0 24 24" fill="#FFFFFF"><path d="M8 5v14l11-7z"/></svg>
            </div>
            <div class="app-title">Now Playing</div>
          </div>
          <div class="app-actions">
            {ICONS_SVG["apps"]}
          </div>
        </div>
        """
    else:
        top_header = f"""
        <div class="app-bar">
          <div class="app-brand">
            <div class="app-logo">
              <svg width="18" height="18" viewBox="0 0 24 24" fill="#FFFFFF"><path d="M8 5v14l11-7z"/></svg>
            </div>
            <div class="app-title">OpenPlayer</div>
          </div>
          <div class="app-actions">
            {ICONS_SVG["search"]}
            {ICONS_SVG["settings"]}
            {ICONS_SVG["apps"]}
          </div>
        </div>
        {nav_tabs}
        """

    mini_bar = ""
    if not is_now_playing:
        mini_bar = f"""
        <div class="mini-player">
          <div class="mini-info">
            <div class="mini-art">
              <svg width="20" height="20" viewBox="0 0 24 24" fill="#FFFFFF"><path d="M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z"/></svg>
            </div>
            <div>
              <div class="mini-title">Ocean Avenue Breeze</div>
              <div class="mini-artist">Coastal Drifters · Pacific Coast Highway</div>
            </div>
          </div>
          <div class="mini-controls">
            {ICONS_SVG["skip_prev"]}
            <div style="width: 36px; height: 36px; border-radius: 50%; background: #FF7A1A; display: flex; align-items: center; justify-content: center; color: #FFFFFF;">
              {ICONS_SVG["play"]}
            </div>
            {ICONS_SVG["skip_next"]}
          </div>
        </div>
        """

    return f"""<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8">
<style>
{COMMON_CSS}
body {{ width: {width}px; height: {height}px; position: relative; }}
.content-area {{
  position: absolute;
  top: {"112px" if is_now_playing else "170px"};
  bottom: {"64px" if is_now_playing else "124px"};
  left: 0;
  right: 0;
  overflow: hidden;
  padding: 24px 32px;
}}
</style>
</head>
<body>
  <!-- System Status Bar -->
  <div class="status-bar">
    <div class="status-left">
      <svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M17.71 7.71L12 2h-1v7.59L6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 11 14.41V22h1l5.71-5.71-4.3-4.29 4.3-4.29zM13 5.83l1.88 1.88L13 9.59V5.83zm1.88 10.46L13 18.17v-3.76l1.88 1.88z"/></svg>
      <svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 4C7.31 4 3.07 5.9 0 8.98L12 21 24 8.98A16.88 16.88 0 0 0 12 4z"/></svg>
      <svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><path d="M3 9v6h4l5 5V4L7 9H3zm13.5 3c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02z"/></svg>
    </div>
    <div class="status-center">12:30</div>
    <div class="status-right">
      <svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M12 22c1.1 0 2-.9 2-2h-4c0 1.1.9 2 2 2zm6-6v-5c0-3.07-1.63-5.64-4.5-6.32V4c0-.83-.67-1.5-1.5-1.5s-1.5.67-1.5 1.5v.68C7.64 5.36 6 7.92 6 11v5l-2 2v1h16v-1l-2-2z"/></svg>
      <span>Driver</span>
    </div>
  </div>

  <!-- App Header & Tabs -->
  {top_header}

  <!-- View Content -->
  <div class="content-area">
    {content_html}
  </div>

  <!-- Mini Player Bar -->
  {mini_bar}

  <!-- System Bottom Bar (HVAC & Launcher) -->
  <div class="system-bar">
    <div class="hvac-pill">
      <span class="hvac-btn">−</span>
      <span>68°</span>
      <span class="hvac-btn">+</span>
    </div>
    <div class="system-nav">
      <div class="nav-icon">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M4 8h4V4H4v4zm6 12h4v-4h-4v4zm-6 0h4v-4H4v4zm0-6h4v-4H4v4zm6 0h4v-4h-4v4zm6-10v4h4V4h-4zm-6 4h4V4h-4v4zm6 6h4v-4h-4v4zm0 6h4v-4h-4v4z"/></svg>
      </div>
      <div class="nav-icon">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="#34A853"><path d="M12 2C8.13 2 5 5.13 5 9c0 5.25 7 13 7 13s7-7.75 7-13c0-3.87-3.13-7-7-7zm0 9.5a2.5 2.5 0 0 1 0-5 2.5 2.5 0 0 1 0 5z"/></svg>
      </div>
      <div class="nav-icon active">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="#FF7A1A"><path d="M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z"/></svg>
      </div>
      <div class="nav-icon">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="#4285F4"><path d="M20.01 15.38c-1.23 0-2.42-.2-3.53-.56a.977.977 0 0 0-1.01.24l-1.57 1.97c-2.83-1.44-5.15-3.75-6.59-6.59l1.97-1.57c.28-.27.36-.67.25-1.02A11.36 11.36 0 0 1 8.5 4.31c0-.55-.45-1-1-1H4.11c-.55 0-1 .45-1 1C3.11 13.9 11.1 21.89 21 21.89c.55 0 1-.45 1-1v-3.51c0-.55-.45-1-1-1z"/></svg>
      </div>
    </div>
    <div class="hvac-pill">
      <span class="hvac-btn">−</span>
      <span>68°</span>
      <span class="hvac-btn">+</span>
    </div>
  </div>
</body>
</html>
"""

# ==============================================================================
# 1. LANDSCAPE SCREENS (1024 x 768)
# ==============================================================================

# Screen 1: Landscape Mixes
CONTENT_LANDSCAPE_MIXES = """
<div style="display: flex; flex-direction: column; gap: 20px; height: 100%;">
  <div style="display: flex; gap: 16px;">
    <!-- Full Library Shuffle -->
    <div style="flex: 1; height: 96px; border-radius: 12px; background: linear-gradient(135deg, #7B2CBF, #9D4EDD); padding: 16px 20px; display: flex; align-items: center; justify-content: space-between; box-shadow: 0 4px 12px rgba(0,0,0,0.3);">
      <div style="display: flex; align-items: center; gap: 16px;">
        <div style="width: 52px; height: 52px; border-radius: 10px; background: rgba(255,255,255,0.2); display: flex; align-items: center; justify-content: center;">
          <svg width="28" height="28" viewBox="0 0 24 24" fill="#FFFFFF"><path d="M10.59 9.17L5.41 4 4 5.41l5.17 5.17 1.42-1.41zM14.5 4l2.04 2.04L4 18.59 5.41 20 17.96 7.46 20 9.5V4h-5.5zm.33 9.41l-1.41 1.41 3.13 3.13L14.5 20H20v-5.5l-2.04 2.04-3.13-3.13z"/></svg>
        </div>
        <div>
          <div style="font-size: 19px; font-weight: 700; color: #FFFFFF;">Full Library Shuffle</div>
          <div style="font-size: 13px; color: rgba(255,255,255,0.8); margin-top: 2px;">Instant smart mix · 248 tracks</div>
        </div>
      </div>
      <div style="width: 44px; height: 44px; border-radius: 50%; background: #FFFFFF; display: flex; align-items: center; justify-content: center; color: #7B2CBF;">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>
      </div>
    </div>

    <!-- Favorites Shuffle -->
    <div style="flex: 1; height: 96px; border-radius: 12px; background: #1B1E23; border: 1px solid #2B3038; padding: 16px 20px; display: flex; align-items: center; justify-content: space-between;">
      <div style="display: flex; align-items: center; gap: 16px;">
        <div style="width: 52px; height: 52px; border-radius: 10px; background: #272C33; display: flex; align-items: center; justify-content: center;">
          <svg width="26" height="26" viewBox="0 0 24 24" fill="#FF453A"><path d="M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z"/></svg>
        </div>
        <div>
          <div style="font-size: 19px; font-weight: 700; color: #FFFFFF;">Favorites Shuffle</div>
          <div style="font-size: 13px; color: #8E949C; margin-top: 2px;">Your starred gems · 42 tracks</div>
        </div>
      </div>
      <div style="width: 44px; height: 44px; border-radius: 50%; background: #2B3038; display: flex; align-items: center; justify-content: center; color: #FFFFFF;">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>
      </div>
    </div>
  </div>

  <div style="font-size: 16px; font-weight: 700; color: #C0C5CC; letter-spacing: 0.5px; text-transform: uppercase;">Recent Albums & Collections</div>

  <div style="display: grid; grid-template-columns: repeat(4, 1fr); gap: 16px;">
    <!-- Album 1 -->
    <div style="background: #171A1E; border-radius: 10px; padding: 14px; border: 1px solid #242930;">
      <div style="width: 100%; aspect-ratio: 1; border-radius: 8px; background: linear-gradient(135deg, #FF6B6B, #556270); position: relative; overflow: hidden; display: flex; align-items: flex-end; padding: 12px;">
        <div style="position: absolute; top: 10px; right: 10px; background: rgba(0,0,0,0.6); backdrop-filter: blur(4px); padding: 2px 6px; border-radius: 4px; font-size: 10px; font-weight: 700; color: #FF7A1A;">FLAC</div>
        <div style="font-weight: 700; font-size: 16px; color: #FFFFFF;">Analog Dreams</div>
      </div>
      <div style="margin-top: 10px; font-size: 15px; font-weight: 600; color: #E2E4E8; white-space: nowrap; overflow: hidden; text-overflow: ellipsis;">Analog Dreams</div>
      <div style="font-size: 13px; color: #8E949C; margin-top: 2px;">Kavinsky Wave</div>
    </div>

    <!-- Album 2 -->
    <div style="background: #171A1E; border-radius: 10px; padding: 14px; border: 1px solid #242930;">
      <div style="width: 100%; aspect-ratio: 1; border-radius: 8px; background: linear-gradient(135deg, #11998E, #38EF7D); position: relative; overflow: hidden; display: flex; align-items: flex-end; padding: 12px;">
        <div style="position: absolute; top: 10px; right: 10px; background: rgba(0,0,0,0.6); backdrop-filter: blur(4px); padding: 2px 6px; border-radius: 4px; font-size: 10px; font-weight: 700; color: #38EF7D;">Hi-Res</div>
        <div style="font-weight: 700; font-size: 16px; color: #FFFFFF;">Neon Horizon</div>
      </div>
      <div style="margin-top: 10px; font-size: 15px; font-weight: 600; color: #E2E4E8; white-space: nowrap; overflow: hidden; text-overflow: ellipsis;">Neon Horizon</div>
      <div style="font-size: 13px; color: #8E949C; margin-top: 2px;">Starlight Ensemble</div>
    </div>

    <!-- Album 3 -->
    <div style="background: #171A1E; border-radius: 10px; padding: 14px; border: 1px solid #242930;">
      <div style="width: 100%; aspect-ratio: 1; border-radius: 8px; background: linear-gradient(135deg, #FC466B, #3F5EFB); position: relative; overflow: hidden; display: flex; align-items: flex-end; padding: 12px;">
        <div style="position: absolute; top: 10px; right: 10px; background: rgba(0,0,0,0.6); backdrop-filter: blur(4px); padding: 2px 6px; border-radius: 4px; font-size: 10px; font-weight: 700; color: #FC466B;">24-bit</div>
        <div style="font-weight: 700; font-size: 16px; color: #FFFFFF;">Night Drive</div>
      </div>
      <div style="margin-top: 10px; font-size: 15px; font-weight: 600; color: #E2E4E8; white-space: nowrap; overflow: hidden; text-overflow: ellipsis;">Night Drive Anthems</div>
      <div style="font-size: 13px; color: #8E949C; margin-top: 2px;">Synthwave Masters</div>
    </div>

    <!-- Album 4 -->
    <div style="background: #171A1E; border-radius: 10px; padding: 14px; border: 1px solid #242930;">
      <div style="width: 100%; aspect-ratio: 1; border-radius: 8px; background: linear-gradient(135deg, #F37335, #FDC830); position: relative; overflow: hidden; display: flex; align-items: flex-end; padding: 12px;">
        <div style="position: absolute; top: 10px; right: 10px; background: rgba(0,0,0,0.6); backdrop-filter: blur(4px); padding: 2px 6px; border-radius: 4px; font-size: 10px; font-weight: 700; color: #F37335;">Lossless</div>
        <div style="font-weight: 700; font-size: 16px; color: #FFFFFF;">Pacific Coast</div>
      </div>
      <div style="margin-top: 10px; font-size: 15px; font-weight: 600; color: #E2E4E8; white-space: nowrap; overflow: hidden; text-overflow: ellipsis;">Pacific Coast Highway</div>
      <div style="font-size: 13px; color: #8E949C; margin-top: 2px;">Coastal Drifters</div>
    </div>
  </div>
</div>
"""

# Screen 2: Landscape Now Playing
CONTENT_LANDSCAPE_NOW_PLAYING = """
<div style="display: flex; gap: 48px; align-items: center; justify-content: center; height: 100%; padding: 0 32px;">
  <!-- Album Art -->
  <div style="width: 340px; height: 340px; border-radius: 16px; background: linear-gradient(135deg, #FC466B, #3F5EFB); box-shadow: 0 16px 40px rgba(0,0,0,0.6); display: flex; flex-direction: column; justify-content: flex-end; padding: 24px; position: relative; overflow: hidden;">
    <div style="position: absolute; top: 16px; left: 16px; background: rgba(0,0,0,0.5); backdrop-filter: blur(8px); padding: 4px 10px; border-radius: 6px; font-size: 12px; font-weight: 700; color: #FF7A1A;">MASTER AUDIO</div>
    <div style="font-size: 28px; font-weight: 800; color: #FFFFFF; line-height: 1.1;">Night Drive Anthems</div>
    <div style="font-size: 16px; font-weight: 600; color: rgba(255,255,255,0.85); margin-top: 4px;">Synthwave Masters</div>
  </div>

  <!-- Player Controls & Details -->
  <div style="flex: 1; max-width: 480px; display: flex; flex-direction: column; gap: 20px;">
    <div>
      <div style="font-size: 32px; font-weight: 800; color: #FFFFFF; letter-spacing: -0.5px;">Midnight Cruising</div>
      <div style="font-size: 20px; font-weight: 600; color: #A0A5AB; margin-top: 4px;">Synthwave Masters · Night Drive Anthems</div>
      <div style="display: inline-flex; align-items: center; gap: 8px; margin-top: 12px; background: #1B1E23; border: 1px solid #2B3038; padding: 4px 12px; border-radius: 6px; font-size: 12px; font-weight: 600; color: #FF7A1A;">
        <span>FLAC</span>
        <span>•</span>
        <span>920 kbps</span>
        <span>•</span>
        <span>24-bit / 48kHz</span>
      </div>
    </div>

    <!-- Scrubber -->
    <div>
      <div style="width: 100%; height: 8px; background: #242930; border-radius: 4px; position: relative; overflow: hidden;">
        <div style="width: 42%; height: 100%; background: #FF7A1A; border-radius: 4px;"></div>
      </div>
      <div style="display: flex; justify-content: space-between; margin-top: 8px; font-size: 13px; font-weight: 600; color: #8E949C;">
        <span>01:42</span>
        <span>03:54</span>
      </div>
    </div>

    <!-- Action Buttons -->
    <div style="display: flex; align-items: center; justify-content: space-between; margin-top: 8px;">
      <div style="color: #FF453A;">
        <svg width="28" height="28" viewBox="0 0 24 24" fill="currentColor"><path d="M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z"/></svg>
      </div>
      <div style="color: #FF7A1A;">
        <svg width="26" height="26" viewBox="0 0 24 24" fill="currentColor"><path d="M10.59 9.17L5.41 4 4 5.41l5.17 5.17 1.42-1.41zM14.5 4l2.04 2.04L4 18.59 5.41 20 17.96 7.46 20 9.5V4h-5.5zm.33 9.41l-1.41 1.41 3.13 3.13L14.5 20H20v-5.5l-2.04 2.04-3.13-3.13z"/></svg>
      </div>
      <div style="color: #C0C5CC;">
        <svg width="34" height="34" viewBox="0 0 24 24" fill="currentColor"><path d="M6 6h2v12H6zm3.5 6l8.5 6V6z"/></svg>
      </div>
      <div style="width: 72px; height: 72px; border-radius: 50%; background: #FF7A1A; display: flex; align-items: center; justify-content: center; color: #FFFFFF; box-shadow: 0 8px 24px rgba(255,122,26,0.4);">
        <svg width="36" height="36" viewBox="0 0 24 24" fill="currentColor"><path d="M6 19h4V5H6v14zm8-14v14h4V5h-4z"/></svg>
      </div>
      <div style="color: #C0C5CC;">
        <svg width="34" height="34" viewBox="0 0 24 24" fill="currentColor"><path d="M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z"/></svg>
      </div>
      <div style="color: #8E949C;">
        <svg width="26" height="26" viewBox="0 0 24 24" fill="currentColor"><path d="M7 7h10v3l4-4-4-4v3H5v6h2V7zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2v4z"/></svg>
      </div>
    </div>
  </div>
</div>
"""

# Screen 3: Landscape Library
CONTENT_LANDSCAPE_LIBRARY = """
<div style="display: flex; gap: 24px; height: 100%;">
  <!-- Left Categories -->
  <div style="width: 340px; display: flex; flex-direction: column; gap: 12px;">
    <div style="background: #171A1E; border-radius: 10px; padding: 18px 20px; border: 1px solid #242930; display: flex; align-items: center; justify-content: space-between;">
      <div style="display: flex; align-items: center; gap: 16px;">
        <div style="width: 44px; height: 44px; border-radius: 8px; background: #262B32; display: flex; align-items: center; justify-content: center; color: #FF7A1A;">
          <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M15 6H3v2h12V6zm0 4H3v2h12v-2zM3 16h8v-2H3v2zM17 6v8.18c-.31-.11-.65-.18-1-.18-1.66 0-3 1.34-3 3s1.34 3 3 3 3-1.34 3-3V8h3V6h-5z"/></svg>
        </div>
        <div>
          <div style="font-size: 18px; font-weight: 700; color: #FFFFFF;">Playlists</div>
          <div style="font-size: 13px; color: #8E949C;">12 Curated Lists</div>
        </div>
      </div>
      <svg width="20" height="20" viewBox="0 0 24 24" fill="#6B727A"><path d="M8.59 16.59L13.17 12 8.59 7.41 10 6l6 6-6 6-1.41-1.41z"/></svg>
    </div>

    <div style="background: #1B1E23; border-radius: 10px; padding: 18px 20px; border: 1px solid #FF7A1A; display: flex; align-items: center; justify-content: space-between;">
      <div style="display: flex; align-items: center; gap: 16px;">
        <div style="width: 44px; height: 44px; border-radius: 8px; background: #FF7A1A; display: flex; align-items: center; justify-content: center; color: #FFFFFF;">
          <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 14.5c-2.49 0-4.5-2.01-4.5-4.5S9.51 7.5 12 7.5s4.5 2.01 4.5 4.5-2.01 4.5-4.5 4.5zm0-5.5c-.55 0-1 .45-1 1s.45 1 1 1 1-.45 1-1-.45-1-1-1z"/></svg>
        </div>
        <div>
          <div style="font-size: 18px; font-weight: 700; color: #FFFFFF;">Albums</div>
          <div style="font-size: 13px; color: #FF7A1A;">18 Indexed Albums</div>
        </div>
      </div>
      <svg width="20" height="20" viewBox="0 0 24 24" fill="#FF7A1A"><path d="M8.59 16.59L13.17 12 8.59 7.41 10 6l6 6-6 6-1.41-1.41z"/></svg>
    </div>

    <div style="background: #171A1E; border-radius: 10px; padding: 18px 20px; border: 1px solid #242930; display: flex; align-items: center; justify-content: space-between;">
      <div style="display: flex; align-items: center; gap: 16px;">
        <div style="width: 44px; height: 44px; border-radius: 8px; background: #262B32; display: flex; align-items: center; justify-content: center; color: #A0A5AB;">
          <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M12 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm0 2c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z"/></svg>
        </div>
        <div>
          <div style="font-size: 18px; font-weight: 700; color: #FFFFFF;">Artists</div>
          <div style="font-size: 13px; color: #8E949C;">24 Artists</div>
        </div>
      </div>
      <svg width="20" height="20" viewBox="0 0 24 24" fill="#6B727A"><path d="M8.59 16.59L13.17 12 8.59 7.41 10 6l6 6-6 6-1.41-1.41z"/></svg>
    </div>
  </div>

  <!-- Right Albums Grid -->
  <div style="flex: 1; display: flex; flex-direction: column; gap: 12px;">
    <div style="font-size: 15px; font-weight: 700; color: #8E949C; text-transform: uppercase; letter-spacing: 0.5px;">All Albums (A–Z)</div>
    <div style="display: grid; grid-template-columns: repeat(3, 1fr); gap: 14px;">
      <div style="background: #171A1E; border-radius: 8px; padding: 12px; border: 1px solid #242930;">
        <div style="width: 100%; aspect-ratio: 1; border-radius: 6px; background: linear-gradient(135deg, #FF6B6B, #556270);"></div>
        <div style="font-size: 14px; font-weight: 600; color: #FFFFFF; margin-top: 8px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis;">Analog Dreams</div>
        <div style="font-size: 12px; color: #8E949C;">Kavinsky Wave</div>
      </div>
      <div style="background: #171A1E; border-radius: 8px; padding: 12px; border: 1px solid #242930;">
        <div style="width: 100%; aspect-ratio: 1; border-radius: 6px; background: linear-gradient(135deg, #11998E, #38EF7D);"></div>
        <div style="font-size: 14px; font-weight: 600; color: #FFFFFF; margin-top: 8px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis;">Neon Horizon</div>
        <div style="font-size: 12px; color: #8E949C;">Starlight Ensemble</div>
      </div>
      <div style="background: #171A1E; border-radius: 8px; padding: 12px; border: 1px solid #242930;">
        <div style="width: 100%; aspect-ratio: 1; border-radius: 6px; background: linear-gradient(135deg, #FC466B, #3F5EFB);"></div>
        <div style="font-size: 14px; font-weight: 600; color: #FFFFFF; margin-top: 8px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis;">Night Drive Anthems</div>
        <div style="font-size: 12px; color: #8E949C;">Synthwave Masters</div>
      </div>
    </div>
  </div>
</div>
"""

# Screen 4: Landscape Shuffles
CONTENT_LANDSCAPE_SHUFFLES = """
<div style="display: flex; flex-direction: column; gap: 20px; height: 100%;">
  <div style="font-size: 16px; font-weight: 700; color: #C0C5CC; letter-spacing: 0.5px; text-transform: uppercase;">Smart Driving Shuffles</div>
  <div style="display: grid; grid-template-columns: repeat(2, 1fr); gap: 20px;">
    <!-- Genre Shuffle -->
    <div style="height: 130px; border-radius: 12px; background: linear-gradient(135deg, #00B4D8, #0077B6); padding: 20px 24px; display: flex; align-items: center; justify-content: space-between; box-shadow: 0 4px 14px rgba(0,0,0,0.3);">
      <div style="display: flex; align-items: center; gap: 20px;">
        <div style="width: 64px; height: 64px; border-radius: 12px; background: rgba(255,255,255,0.2); display: flex; align-items: center; justify-content: center;">
          <svg width="32" height="32" viewBox="0 0 24 24" fill="#FFFFFF"><path d="M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z"/></svg>
        </div>
        <div>
          <div style="font-size: 22px; font-weight: 700; color: #FFFFFF;">Genre Shuffle</div>
          <div style="font-size: 14px; color: rgba(255,255,255,0.85); margin-top: 4px;">Dynamic mixes across Synthwave, Jazz, Lo-Fi</div>
        </div>
      </div>
      <div style="width: 48px; height: 48px; border-radius: 50%; background: #FFFFFF; display: flex; align-items: center; justify-content: center; color: #0077B6;">
        <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>
      </div>
    </div>

    <!-- Decade Shuffle -->
    <div style="height: 130px; border-radius: 12px; background: linear-gradient(135deg, #E07A5F, #D62828); padding: 20px 24px; display: flex; align-items: center; justify-content: space-between; box-shadow: 0 4px 14px rgba(0,0,0,0.3);">
      <div style="display: flex; align-items: center; gap: 20px;">
        <div style="width: 64px; height: 64px; border-radius: 12px; background: rgba(255,255,255,0.2); display: flex; align-items: center; justify-content: center;">
          <svg width="32" height="32" viewBox="0 0 24 24" fill="#FFFFFF"><path d="M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8z"/><path d="M12.5 7H11v6l5.25 3.15.75-1.23-4.5-2.67z"/></svg>
        </div>
        <div>
          <div style="font-size: 22px; font-weight: 700; color: #FFFFFF;">Decade Shuffle</div>
          <div style="font-size: 14px; color: rgba(255,255,255,0.85); margin-top: 4px;">Curated 80s, 90s, 2000s & Modern Hits</div>
        </div>
      </div>
      <div style="width: 48px; height: 48px; border-radius: 50%; background: #FFFFFF; display: flex; align-items: center; justify-content: center; color: #D62828;">
        <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>
      </div>
    </div>
  </div>

  <div style="display: flex; gap: 16px;">
    <div style="flex: 1; background: #171A1E; border-radius: 10px; padding: 18px; border: 1px solid #242930; display: flex; align-items: center; gap: 16px;">
      <div style="width: 44px; height: 44px; border-radius: 8px; background: #252A30; display: flex; align-items: center; justify-content: center; color: #FF7A1A;">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z"/></svg>
      </div>
      <div>
        <div style="font-size: 17px; font-weight: 700; color: #FFFFFF;">Favorite Tracks Shuffle</div>
        <div style="font-size: 13px; color: #8E949C;">Starred songs on repeat</div>
      </div>
    </div>

    <div style="flex: 1; background: #171A1E; border-radius: 10px; padding: 18px; border: 1px solid #242930; display: flex; align-items: center; gap: 16px;">
      <div style="width: 44px; height: 44px; border-radius: 8px; background: #252A30; display: flex; align-items: center; justify-content: center; color: #00B4D8;">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z"/></svg>
      </div>
      <div>
        <div style="font-size: 17px; font-weight: 700; color: #FFFFFF;">Unplayed Gems</div>
        <div style="font-size: 13px; color: #8E949C;">Discover catalog tracks you haven't heard</div>
      </div>
    </div>
  </div>
</div>
"""

# ==============================================================================
# 2. PORTRAIT SCREENS (800 x 1280)
# ==============================================================================

# Screen 5: Portrait Mixes
CONTENT_PORTRAIT_MIXES = """
<div style="display: flex; flex-direction: column; gap: 20px;">
  <!-- Shuffles Row -->
  <div style="display: flex; flex-direction: column; gap: 14px;">
    <div style="height: 100px; border-radius: 14px; background: linear-gradient(135deg, #7B2CBF, #9D4EDD); padding: 20px 24px; display: flex; align-items: center; justify-content: space-between; box-shadow: 0 6px 16px rgba(0,0,0,0.3);">
      <div style="display: flex; align-items: center; gap: 18px;">
        <div style="width: 58px; height: 58px; border-radius: 12px; background: rgba(255,255,255,0.2); display: flex; align-items: center; justify-content: center;">
          <svg width="30" height="30" viewBox="0 0 24 24" fill="#FFFFFF"><path d="M10.59 9.17L5.41 4 4 5.41l5.17 5.17 1.42-1.41zM14.5 4l2.04 2.04L4 18.59 5.41 20 17.96 7.46 20 9.5V4h-5.5zm.33 9.41l-1.41 1.41 3.13 3.13L14.5 20H20v-5.5l-2.04 2.04-3.13-3.13z"/></svg>
        </div>
        <div>
          <div style="font-size: 21px; font-weight: 700; color: #FFFFFF;">Full Library Shuffle</div>
          <div style="font-size: 14px; color: rgba(255,255,255,0.85); margin-top: 3px;">Instant full-catalog mix · 248 tracks</div>
        </div>
      </div>
      <div style="width: 48px; height: 48px; border-radius: 50%; background: #FFFFFF; display: flex; align-items: center; justify-content: center; color: #7B2CBF;">
        <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>
      </div>
    </div>

    <div style="height: 100px; border-radius: 14px; background: #1B1E23; border: 1px solid #2B3038; padding: 20px 24px; display: flex; align-items: center; justify-content: space-between;">
      <div style="display: flex; align-items: center; gap: 18px;">
        <div style="width: 58px; height: 58px; border-radius: 12px; background: #272C33; display: flex; align-items: center; justify-content: center;">
          <svg width="30" height="30" viewBox="0 0 24 24" fill="#FF453A"><path d="M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z"/></svg>
        </div>
        <div>
          <div style="font-size: 21px; font-weight: 700; color: #FFFFFF;">Favorites Shuffle</div>
          <div style="font-size: 14px; color: #8E949C; margin-top: 3px;">Your starred gems · 42 tracks</div>
        </div>
      </div>
      <div style="width: 48px; height: 48px; border-radius: 50%; background: #2B3038; display: flex; align-items: center; justify-content: center; color: #FFFFFF;">
        <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>
      </div>
    </div>
  </div>

  <div style="font-size: 17px; font-weight: 700; color: #C0C5CC; letter-spacing: 0.5px; text-transform: uppercase; margin-top: 6px;">Recent Albums</div>

  <!-- 2x2 Grid -->
  <div style="display: grid; grid-template-columns: repeat(2, 1fr); gap: 18px;">
    <div style="background: #171A1E; border-radius: 12px; padding: 16px; border: 1px solid #242930;">
      <div style="width: 100%; aspect-ratio: 1; border-radius: 10px; background: linear-gradient(135deg, #FF6B6B, #556270); display: flex; align-items: flex-end; padding: 14px; position: relative;">
        <div style="position: absolute; top: 12px; right: 12px; background: rgba(0,0,0,0.6); padding: 3px 8px; border-radius: 4px; font-size: 11px; font-weight: 700; color: #FF7A1A;">FLAC</div>
        <div style="font-weight: 700; font-size: 18px; color: #FFFFFF;">Analog Dreams</div>
      </div>
      <div style="margin-top: 12px; font-size: 17px; font-weight: 700; color: #FFFFFF;">Analog Dreams</div>
      <div style="font-size: 14px; color: #8E949C; margin-top: 2px;">Kavinsky Wave</div>
    </div>

    <div style="background: #171A1E; border-radius: 12px; padding: 16px; border: 1px solid #242930;">
      <div style="width: 100%; aspect-ratio: 1; border-radius: 10px; background: linear-gradient(135deg, #11998E, #38EF7D); display: flex; align-items: flex-end; padding: 14px; position: relative;">
        <div style="position: absolute; top: 12px; right: 12px; background: rgba(0,0,0,0.6); padding: 3px 8px; border-radius: 4px; font-size: 11px; font-weight: 700; color: #38EF7D;">Hi-Res</div>
        <div style="font-weight: 700; font-size: 18px; color: #FFFFFF;">Neon Horizon</div>
      </div>
      <div style="margin-top: 12px; font-size: 17px; font-weight: 700; color: #FFFFFF;">Neon Horizon</div>
      <div style="font-size: 14px; color: #8E949C; margin-top: 2px;">Starlight Ensemble</div>
    </div>
  </div>
</div>
"""

# Screen 6: Portrait Now Playing
CONTENT_PORTRAIT_NOW_PLAYING = """
<div style="display: flex; flex-direction: column; align-items: center; justify-content: center; height: 100%; gap: 32px; padding: 0 24px;">
  <!-- Album Art -->
  <div style="width: 440px; height: 440px; border-radius: 20px; background: linear-gradient(135deg, #FF6B6B, #556270); box-shadow: 0 20px 48px rgba(0,0,0,0.7); display: flex; flex-direction: column; justify-content: flex-end; padding: 32px; position: relative; overflow: hidden;">
    <div style="position: absolute; top: 20px; left: 20px; background: rgba(0,0,0,0.5); backdrop-filter: blur(8px); padding: 5px 12px; border-radius: 8px; font-size: 13px; font-weight: 700; color: #FF7A1A;">MASTER FLAC</div>
    <div style="font-size: 34px; font-weight: 800; color: #FFFFFF; line-height: 1.1;">Analog Dreams</div>
    <div style="font-size: 19px; font-weight: 600; color: rgba(255,255,255,0.85); margin-top: 6px;">Kavinsky Wave</div>
  </div>

  <!-- Track Info -->
  <div style="text-align: center; width: 100%; max-width: 520px;">
    <div style="font-size: 34px; font-weight: 800; color: #FFFFFF; letter-spacing: -0.5px;">Retrograde</div>
    <div style="font-size: 21px; font-weight: 600; color: #A0A5AB; margin-top: 6px;">Kavinsky Wave · Analog Dreams</div>
    <div style="display: inline-flex; align-items: center; gap: 8px; margin-top: 14px; background: #1B1E23; border: 1px solid #2B3038; padding: 6px 14px; border-radius: 8px; font-size: 13px; font-weight: 600; color: #FF7A1A;">
      <span>FLAC</span>
      <span>•</span>
      <span>920 kbps</span>
      <span>•</span>
      <span>24-bit / 48kHz</span>
    </div>
  </div>

  <!-- Progress Bar -->
  <div style="width: 100%; max-width: 540px;">
    <div style="width: 100%; height: 10px; background: #242930; border-radius: 5px; position: relative; overflow: hidden;">
      <div style="width: 55%; height: 100%; background: #FF7A1A; border-radius: 5px;"></div>
    </div>
    <div style="display: flex; justify-content: space-between; margin-top: 10px; font-size: 15px; font-weight: 600; color: #8E949C;">
      <span>02:14</span>
      <span>04:02</span>
    </div>
  </div>

  <!-- Full Controls -->
  <div style="display: flex; align-items: center; justify-content: space-between; width: 100%; max-width: 540px;">
    <div style="color: #FF453A;">
      <svg width="32" height="32" viewBox="0 0 24 24" fill="currentColor"><path d="M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z"/></svg>
    </div>
    <div style="color: #FF7A1A;">
      <svg width="30" height="30" viewBox="0 0 24 24" fill="currentColor"><path d="M10.59 9.17L5.41 4 4 5.41l5.17 5.17 1.42-1.41zM14.5 4l2.04 2.04L4 18.59 5.41 20 17.96 7.46 20 9.5V4h-5.5zm.33 9.41l-1.41 1.41 3.13 3.13L14.5 20H20v-5.5l-2.04 2.04-3.13-3.13z"/></svg>
    </div>
    <div style="color: #C0C5CC;">
      <svg width="40" height="40" viewBox="0 0 24 24" fill="currentColor"><path d="M6 6h2v12H6zm3.5 6l8.5 6V6z"/></svg>
    </div>
    <div style="width: 84px; height: 84px; border-radius: 50%; background: #FF7A1A; display: flex; align-items: center; justify-content: center; color: #FFFFFF; box-shadow: 0 10px 28px rgba(255,122,26,0.45);">
      <svg width="42" height="42" viewBox="0 0 24 24" fill="currentColor"><path d="M6 19h4V5H6v14zm8-14v14h4V5h-4z"/></svg>
    </div>
    <div style="color: #C0C5CC;">
      <svg width="40" height="40" viewBox="0 0 24 24" fill="currentColor"><path d="M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z"/></svg>
    </div>
    <div style="color: #8E949C;">
      <svg width="30" height="30" viewBox="0 0 24 24" fill="currentColor"><path d="M7 7h10v3l4-4-4-4v3H5v6h2V7zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2v4z"/></svg>
    </div>
  </div>
</div>
"""

# Screen 7: Portrait Library
CONTENT_PORTRAIT_LIBRARY = """
<div style="display: flex; flex-direction: column; gap: 16px;">
  <!-- Row 1: Playlists -->
  <div style="background: #171A1E; border-radius: 12px; padding: 20px 24px; border: 1px solid #242930; display: flex; align-items: center; justify-content: space-between;">
    <div style="display: flex; align-items: center; gap: 20px;">
      <div style="width: 56px; height: 56px; border-radius: 12px; background: #262B32; display: flex; align-items: center; justify-content: center; color: #FF7A1A;">
        <svg width="28" height="28" viewBox="0 0 24 24" fill="currentColor"><path d="M15 6H3v2h12V6zm0 4H3v2h12v-2zM3 16h8v-2H3v2zM17 6v8.18c-.31-.11-.65-.18-1-.18-1.66 0-3 1.34-3 3s1.34 3 3 3 3-1.34 3-3V8h3V6h-5z"/></svg>
      </div>
      <div>
        <div style="font-size: 21px; font-weight: 700; color: #FFFFFF;">Playlists</div>
        <div style="font-size: 15px; color: #8E949C; margin-top: 3px;">12 Curated Collections</div>
      </div>
    </div>
    <svg width="24" height="24" viewBox="0 0 24 24" fill="#6B727A"><path d="M8.59 16.59L13.17 12 8.59 7.41 10 6l6 6-6 6-1.41-1.41z"/></svg>
  </div>

  <!-- Row 2: Albums -->
  <div style="background: #1B1E23; border-radius: 12px; padding: 20px 24px; border: 1px solid #FF7A1A; display: flex; align-items: center; justify-content: space-between;">
    <div style="display: flex; align-items: center; gap: 20px;">
      <div style="width: 56px; height: 56px; border-radius: 12px; background: #FF7A1A; display: flex; align-items: center; justify-content: center; color: #FFFFFF;">
        <svg width="28" height="28" viewBox="0 0 24 24" fill="currentColor"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 14.5c-2.49 0-4.5-2.01-4.5-4.5S9.51 7.5 12 7.5s4.5 2.01 4.5 4.5-2.01 4.5-4.5 4.5zm0-5.5c-.55 0-1 .45-1 1s.45 1 1 1 1-.45 1-1-.45-1-1-1z"/></svg>
      </div>
      <div>
        <div style="font-size: 21px; font-weight: 700; color: #FFFFFF;">Albums</div>
        <div style="font-size: 15px; color: #FF7A1A; margin-top: 3px;">18 Indexed Albums (Active)</div>
      </div>
    </div>
    <svg width="24" height="24" viewBox="0 0 24 24" fill="#FF7A1A"><path d="M8.59 16.59L13.17 12 8.59 7.41 10 6l6 6-6 6-1.41-1.41z"/></svg>
  </div>

  <!-- Row 3: Artists -->
  <div style="background: #171A1E; border-radius: 12px; padding: 20px 24px; border: 1px solid #242930; display: flex; align-items: center; justify-content: space-between;">
    <div style="display: flex; align-items: center; gap: 20px;">
      <div style="width: 56px; height: 56px; border-radius: 12px; background: #262B32; display: flex; align-items: center; justify-content: center; color: #A0A5AB;">
        <svg width="28" height="28" viewBox="0 0 24 24" fill="currentColor"><path d="M12 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm0 2c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z"/></svg>
      </div>
      <div>
        <div style="font-size: 21px; font-weight: 700; color: #FFFFFF;">Artists</div>
        <div style="font-size: 15px; color: #8E949C; margin-top: 3px;">24 Artists</div>
      </div>
    </div>
    <svg width="24" height="24" viewBox="0 0 24 24" fill="#6B727A"><path d="M8.59 16.59L13.17 12 8.59 7.41 10 6l6 6-6 6-1.41-1.41z"/></svg>
  </div>

  <div style="font-size: 16px; font-weight: 700; color: #8E949C; text-transform: uppercase; letter-spacing: 0.5px; margin-top: 12px;">Top Albums</div>

  <div style="display: grid; grid-template-columns: repeat(2, 1fr); gap: 16px;">
    <div style="background: #171A1E; border-radius: 10px; padding: 14px; border: 1px solid #242930;">
      <div style="width: 100%; aspect-ratio: 1; border-radius: 8px; background: linear-gradient(135deg, #FC466B, #3F5EFB);"></div>
      <div style="font-size: 16px; font-weight: 700; color: #FFFFFF; margin-top: 10px;">Night Drive Anthems</div>
      <div style="font-size: 13px; color: #8E949C;">Synthwave Masters</div>
    </div>
    <div style="background: #171A1E; border-radius: 10px; padding: 14px; border: 1px solid #242930;">
      <div style="width: 100%; aspect-ratio: 1; border-radius: 8px; background: linear-gradient(135deg, #F37335, #FDC830);"></div>
      <div style="font-size: 16px; font-weight: 700; color: #FFFFFF; margin-top: 10px;">Pacific Coast Highway</div>
      <div style="font-size: 13px; color: #8E949C;">Coastal Drifters</div>
    </div>
  </div>
</div>
"""

# Screen 8: Portrait Shuffles
CONTENT_PORTRAIT_SHUFFLES = """
<div style="display: flex; flex-direction: column; gap: 18px;">
  <!-- Genre Shuffle -->
  <div style="height: 120px; border-radius: 14px; background: linear-gradient(135deg, #00B4D8, #0077B6); padding: 22px 24px; display: flex; align-items: center; justify-content: space-between; box-shadow: 0 6px 16px rgba(0,0,0,0.3);">
    <div style="display: flex; align-items: center; gap: 20px;">
      <div style="width: 60px; height: 60px; border-radius: 12px; background: rgba(255,255,255,0.2); display: flex; align-items: center; justify-content: center;">
        <svg width="32" height="32" viewBox="0 0 24 24" fill="#FFFFFF"><path d="M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z"/></svg>
      </div>
      <div>
        <div style="font-size: 22px; font-weight: 700; color: #FFFFFF;">Genre Shuffle</div>
        <div style="font-size: 14px; color: rgba(255,255,255,0.85); margin-top: 4px;">Smart mix by genre: Synthwave, Jazz, Lo-Fi</div>
      </div>
    </div>
    <div style="width: 48px; height: 48px; border-radius: 50%; background: #FFFFFF; display: flex; align-items: center; justify-content: center; color: #0077B6;">
      <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>
    </div>
  </div>

  <!-- Decade Shuffle -->
  <div style="height: 120px; border-radius: 14px; background: linear-gradient(135deg, #E07A5F, #D62828); padding: 22px 24px; display: flex; align-items: center; justify-content: space-between; box-shadow: 0 6px 16px rgba(0,0,0,0.3);">
    <div style="display: flex; align-items: center; gap: 20px;">
      <div style="width: 60px; height: 60px; border-radius: 12px; background: rgba(255,255,255,0.2); display: flex; align-items: center; justify-content: center;">
        <svg width="32" height="32" viewBox="0 0 24 24" fill="#FFFFFF"><path d="M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8z"/><path d="M12.5 7H11v6l5.25 3.15.75-1.23-4.5-2.67z"/></svg>
      </div>
      <div>
        <div style="font-size: 22px; font-weight: 700; color: #FFFFFF;">Decade Shuffle</div>
        <div style="font-size: 14px; color: rgba(255,255,255,0.85); margin-top: 4px;">Curated 80s, 90s, 2000s & Modern Radios</div>
      </div>
    </div>
    <div style="width: 48px; height: 48px; border-radius: 50%; background: #FFFFFF; display: flex; align-items: center; justify-content: center; color: #D62828;">
      <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>
    </div>
  </div>

  <!-- Favorites Shuffle -->
  <div style="height: 120px; border-radius: 14px; background: linear-gradient(135deg, #2A9D8F, #264653); padding: 22px 24px; display: flex; align-items: center; justify-content: space-between; box-shadow: 0 6px 16px rgba(0,0,0,0.3);">
    <div style="display: flex; align-items: center; gap: 20px;">
      <div style="width: 60px; height: 60px; border-radius: 12px; background: rgba(255,255,255,0.2); display: flex; align-items: center; justify-content: center;">
        <svg width="32" height="32" viewBox="0 0 24 24" fill="#FFFFFF"><path d="M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z"/></svg>
      </div>
      <div>
        <div style="font-size: 22px; font-weight: 700; color: #FFFFFF;">Favorite Tracks Shuffle</div>
        <div style="font-size: 14px; color: rgba(255,255,255,0.85); margin-top: 4px;">Continuous play of all starred songs</div>
      </div>
    </div>
    <div style="width: 48px; height: 48px; border-radius: 50%; background: #FFFFFF; display: flex; align-items: center; justify-content: center; color: #2A9D8F;">
      <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>
    </div>
  </div>
</div>
"""

SCREENS = [
    # Landscape: 1024 x 768
    ("automotive_screenshot_landscape_01_mixes.png", get_base_scaffold(1024, 768, CONTENT_LANDSCAPE_MIXES, active_tab="Mixes"), 1024, 768, "landscape"),
    ("automotive_screenshot_landscape_02_now_playing.png", get_base_scaffold(1024, 768, CONTENT_LANDSCAPE_NOW_PLAYING, is_now_playing=True), 1024, 768, "landscape"),
    ("automotive_screenshot_landscape_03_library.png", get_base_scaffold(1024, 768, CONTENT_LANDSCAPE_LIBRARY, active_tab="Library"), 1024, 768, "landscape"),
    ("automotive_screenshot_landscape_04_shuffles.png", get_base_scaffold(1024, 768, CONTENT_LANDSCAPE_SHUFFLES, active_tab="Shuffles"), 1024, 768, "landscape"),

    # Portrait: 800 x 1280
    ("automotive_screenshot_portrait_01_mixes.png", get_base_scaffold(800, 1280, CONTENT_PORTRAIT_MIXES, active_tab="Mixes"), 800, 1280, "portrait"),
    ("automotive_screenshot_portrait_02_now_playing.png", get_base_scaffold(800, 1280, CONTENT_PORTRAIT_NOW_PLAYING, is_now_playing=True), 800, 1280, "portrait"),
    ("automotive_screenshot_portrait_03_library.png", get_base_scaffold(800, 1280, CONTENT_PORTRAIT_LIBRARY, active_tab="Library"), 800, 1280, "portrait"),
    ("automotive_screenshot_portrait_04_shuffles.png", get_base_scaffold(800, 1280, CONTENT_PORTRAIT_SHUFFLES, active_tab="Shuffles"), 800, 1280, "portrait"),
]

def render_screens():
    print("==================================================================")
    print(">> Generating AAOS Media Center Compliance Screenshots")
    print("==================================================================")

    for filename, html_content, width, height, orientation in SCREENS:
        html_path = os.path.join(TMP_HTML_DIR, filename.replace(".png", ".html"))
        out_dist_path = os.path.join(OUT_DIST_DIR, filename)

        with open(html_path, "w", encoding="utf-8") as f:
            f.write(html_content)

        cmd = [
            CHROME_BIN,
            "--headless",
            "--disable-gpu",
            f"--user-data-dir={USER_DATA_DIR}",
            f"--screenshot={out_dist_path}",
            f"--window-size={width},{height}",
            html_path
        ]
        res = subprocess.run(cmd, capture_output=True, text=True)
        if res.returncode != 0:
            print(f"Error rendering {filename}: {res.stderr}", file=sys.stderr)
            sys.exit(1)

        # Copy to store assets directory
        if orientation == "landscape":
            shutil.copyfile(out_dist_path, os.path.join(OUT_ASSETS_LANDSCAPE, filename))
        else:
            shutil.copyfile(out_dist_path, os.path.join(OUT_ASSETS_PORTRAIT, filename))

        size_kb = os.path.getsize(out_dist_path) / 1024
        print(f"  [RENDERED] {filename} ({width}x{height}) -> {size_kb:.1f} KB")

    print("\nAll 8 Android Automotive screenshots rendered successfully!")

if __name__ == "__main__":
    render_screens()
