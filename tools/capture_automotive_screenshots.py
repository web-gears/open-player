#!/usr/bin/env python3
"""
Automated Android Automotive OS (AAOS) Car Media Center Screenshot Capture.
Captures official Google Play Console compliance screenshots directly from the AAOS emulator:
- 4 Landscape screenshots (1024x768)
- 4 Portrait screenshots (800x1280)

All screenshots are stored inside the project workspace:
- distribution/play_console/screenshots/
- assets/store/google-play/car-screenshots/
- assets/store/google-play/car-screenshots-portrait/
"""

import os
import subprocess
import time
import sys

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
PROJECT_ROOT = os.path.dirname(SCRIPT_DIR)

DIST_SCREENSHOTS = os.path.join(PROJECT_ROOT, "distribution", "play_console", "screenshots")
ASSETS_CAR_LANDSCAPE = os.path.join(PROJECT_ROOT, "assets", "store", "google-play", "car-screenshots")
ASSETS_CAR_PORTRAIT = os.path.join(PROJECT_ROOT, "assets", "store", "google-play", "car-screenshots-portrait")

os.makedirs(DIST_SCREENSHOTS, exist_ok=True)
os.makedirs(ASSETS_CAR_LANDSCAPE, exist_ok=True)
os.makedirs(ASSETS_CAR_PORTRAIT, exist_ok=True)

def adb_cmd(args):
    cmd = ["adb", "-s", "emulator-5554"] + args
    res = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    return res.stdout.strip()

def capture_screen(dest_path):
    remote_path = "/sdcard/screen_cap.png"
    adb_cmd(["shell", "screencap", "-p", remote_path])
    adb_cmd(["pull", remote_path, dest_path])
    adb_cmd(["shell", "rm", "-f", remote_path])
    if os.path.exists(dest_path):
        size = os.path.getsize(dest_path)
        print(f"  [SAVED] {os.path.basename(dest_path)} ({size:,} bytes)")
    else:
        print(f"  [ERROR] Failed to save {dest_path}")

def restart_media_center():
    adb_cmd(["shell", "am", "force-stop", "org.openplayer"])
    adb_cmd(["shell", "am", "force-stop", "com.android.car.media"])
    time.sleep(1)
    adb_cmd([
        "shell", "am", "start",
        "-n", "com.android.car.media/.MediaDispatcherActivity",
        "-a", "android.car.intent.action.MEDIA_TEMPLATE",
        "--es", "android.car.intent.extra.MEDIA_COMPONENT",
        "org.openplayer/org.openplayer.core.playback.android.OpenPlayerMediaLibraryService"
    ])
    time.sleep(2)

def capture_all():
    print("==================================================================")
    print(">> Capturing AAOS Car Media Center Screenshots for Google Play")
    print("==================================================================")

    # ------------------------------------------------------------------
    # 1. PORTRAIT MODE (800 x 1280, density 213)
    # ------------------------------------------------------------------
    print("\n--- Setting Portrait Mode (800x1280) ---")
    adb_cmd(["shell", "wm", "size", "800x1280"])
    adb_cmd(["shell", "wm", "density", "213"])
    time.sleep(2)
    restart_media_center()

    # 1.1 Mixes Tab (Home)
    print(">> 1. Portrait Mixes Tab...")
    p1 = os.path.join(DIST_SCREENSHOTS, "automotive_screenshot_portrait_01_mixes.png")
    capture_screen(p1)

    # 1.2 Shuffles Tab
    print(">> 2. Portrait Shuffles Tab...")
    # Shuffles tab is around (300, 237)
    adb_cmd(["shell", "input", "tap", "300", "237"])
    time.sleep(1)
    p2 = os.path.join(DIST_SCREENSHOTS, "automotive_screenshot_portrait_02_shuffles.png")
    capture_screen(p2)

    # 1.3 Library Tab
    print(">> 3. Portrait Library Tab...")
    # Library tab is around (500, 237)
    adb_cmd(["shell", "input", "tap", "500", "237"])
    time.sleep(1)
    p3 = os.path.join(DIST_SCREENSHOTS, "automotive_screenshot_portrait_03_library.png")
    capture_screen(p3)

    # 1.4 Now Playing Screen
    print(">> 4. Portrait Now Playing Screen...")
    # Tap Mixes tab (100, 237)
    adb_cmd(["shell", "input", "tap", "100", "237"])
    time.sleep(1)
    # Tap first album or shuffle to start playback
    adb_cmd(["shell", "input", "tap", "400", "350"])
    time.sleep(1)
    # If in album, tap first track to play
    adb_cmd(["shell", "input", "tap", "400", "180"])
    time.sleep(2)
    # If playback bar is at bottom, tap it to expand Now Playing
    adb_cmd(["shell", "input", "tap", "400", "1100"])
    time.sleep(1)
    p4 = os.path.join(DIST_SCREENSHOTS, "automotive_screenshot_portrait_04_now_playing.png")
    capture_screen(p4)

    # ------------------------------------------------------------------
    # 2. LANDSCAPE MODE (1024 x 768, density 160)
    # ------------------------------------------------------------------
    print("\n--- Setting Landscape Mode (1024x768) ---")
    adb_cmd(["shell", "wm", "size", "1024x768"])
    adb_cmd(["shell", "wm", "density", "160"])
    time.sleep(2)
    restart_media_center()

    # 2.1 Mixes Tab (Home)
    print(">> 5. Landscape Mixes Tab...")
    l1 = os.path.join(DIST_SCREENSHOTS, "automotive_screenshot_landscape_01_mixes.png")
    capture_screen(l1)

    # 2.2 Shuffles Tab
    print(">> 6. Landscape Shuffles Tab...")
    # Find bounds or tap shuffles tab
    adb_cmd(["shell", "input", "tap", "400", "140"])
    time.sleep(1)
    l2 = os.path.join(DIST_SCREENSHOTS, "automotive_screenshot_landscape_02_shuffles.png")
    capture_screen(l2)

    # 2.3 Library Tab
    print(">> 7. Landscape Library Tab...")
    adb_cmd(["shell", "input", "tap", "600", "140"])
    time.sleep(1)
    l3 = os.path.join(DIST_SCREENSHOTS, "automotive_screenshot_landscape_03_library.png")
    capture_screen(l3)

    # 2.4 Now Playing Screen
    print(">> 8. Landscape Now Playing Screen...")
    # Tap Mixes (150, 140)
    adb_cmd(["shell", "input", "tap", "150", "140"])
    time.sleep(1)
    # Tap first track / item
    adb_cmd(["shell", "input", "tap", "350", "300"])
    time.sleep(1)
    adb_cmd(["shell", "input", "tap", "350", "200"])
    time.sleep(2)
    # Tap bottom playback bar to expand Now Playing if needed
    adb_cmd(["shell", "input", "tap", "500", "650"])
    time.sleep(1)
    l4 = os.path.join(DIST_SCREENSHOTS, "automotive_screenshot_landscape_04_now_playing.png")
    capture_screen(l4)

    # Reset emulator size and density
    print("\n--- Resetting Emulator Screen Settings ---")
    adb_cmd(["shell", "wm", "size", "reset"])
    adb_cmd(["shell", "wm", "density", "reset"])

    # Sync to assets/store/google-play
    print("\n--- Copying to Store Assets Directories ---")
    subprocess.run(["cp", p1, os.path.join(ASSETS_CAR_PORTRAIT, "01_media_center_mixes_portrait.png")])
    subprocess.run(["cp", p2, os.path.join(ASSETS_CAR_PORTRAIT, "02_media_center_shuffles_portrait.png")])
    subprocess.run(["cp", p3, os.path.join(ASSETS_CAR_PORTRAIT, "03_media_center_library_portrait.png")])
    subprocess.run(["cp", p4, os.path.join(ASSETS_CAR_PORTRAIT, "04_media_center_now_playing_portrait.png")])

    subprocess.run(["cp", l1, os.path.join(ASSETS_CAR_LANDSCAPE, "01_media_center_mixes_landscape.png")])
    subprocess.run(["cp", l2, os.path.join(ASSETS_CAR_LANDSCAPE, "02_media_center_shuffles_landscape.png")])
    subprocess.run(["cp", l3, os.path.join(ASSETS_CAR_LANDSCAPE, "03_media_center_library_landscape.png")])
    subprocess.run(["cp", l4, os.path.join(ASSETS_CAR_LANDSCAPE, "04_media_center_now_playing_landscape.png")])

    print("\nCapture completed successfully!")

if __name__ == "__main__":
    capture_all()
