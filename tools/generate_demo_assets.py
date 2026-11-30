#!/usr/bin/env python3
"""
Generates royalty-free offline demo assets for OpenPlayer:
- 8 synthesized ambient/synth chords OGG files (Opus at 32kbps, ~30s each)
- 9 sleek 512x512 PNG artwork covers with geometric gradients for albums, artists, playlists
Output directory: shared/core-playback/src/androidMain/assets/demo/
"""

import os
import shutil
import subprocess
import zlib
import struct
import math

FFMPEG_BIN = os.environ.get("FFMPEG_BIN") or shutil.which("ffmpeg") or "ffmpeg"

OUTPUT_DIR = os.path.abspath(
    os.path.join(os.path.dirname(__file__), "..", "shared", "core-playback", "src", "androidMain", "assets", "demo")
)
os.makedirs(OUTPUT_DIR, exist_ok=True)

# ---------------------------------------------------------------------------
# 1. Synthesize 8 Audio Tracks using ffmpeg
# ---------------------------------------------------------------------------
TRACKS = [
    # (id, frequencies in Hz, duration_sec, volume)
    ("demo-tr-1", [220, 277.18, 329.63, 440], 32, 0.75),      # A major chord (Neon Horizon)
    ("demo-tr-2", [174.61, 220, 261.63, 349.23], 30, 0.75),   # F major chord (Cyber Sunset)
    ("demo-tr-3", [196, 246.94, 293.66, 392], 35, 0.70),      # G major chord (Velvet Midnight)
    ("demo-tr-4", [146.83, 174.61, 220, 293.66], 31, 0.75),   # D minor chord (Silent Cascade)
    ("demo-tr-5", [164.81, 196, 246.94, 329.63], 28, 0.80),   # E minor chord (Midnight Pulse)
    ("demo-tr-6", [130.81, 164.81, 196, 261.63], 33, 0.75),   # C major chord (Subway Lights)
    ("demo-tr-7", [207.65, 261.63, 311.13, 415.3], 29, 0.70),  # Ab major chord (Starlight Velocity)
    ("demo-tr-8", [185, 220, 277.18, 369.99], 34, 0.75),      # F# minor chord (Cosmic Mirage)
]

for tr_id, freqs, duration, vol in TRACKS:
    out_path = os.path.join(OUTPUT_DIR, f"{tr_id}.ogg")
    inputs = []
    for f in freqs:
        inputs.extend(["-f", "lavfi", "-i", f"sine=frequency={f}:duration={duration}"])
    
    n = len(freqs)
    filter_in = "".join(f"[{i}]" for i in range(n))
    fade_out_start = duration - 2.5
    filter_graph = (
        f"{filter_in}amix=inputs={n}:dropout_transition=2,"
        f"volume={vol},"
        f"afade=t=in:ss=0:d=1.5,"
        f"afade=t=out:st={fade_out_start}:d=2.0"
    )
    
    cmd = [
        FFMPEG_BIN, "-y",
        *inputs,
        "-filter_complex", filter_graph,
        "-c:a", "libopus",
        "-b:a", "32k",
        "-application", "audio",
        out_path
    ]
    subprocess.run(cmd, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    print(f"Generated {out_path} ({os.path.getsize(out_path)} bytes)")

# ---------------------------------------------------------------------------
# 2. Pure-Python Minimal PNG Generator for 9 Album/Artist/Playlist Artworks
# ---------------------------------------------------------------------------
def write_png(filename, width, height, rgb_callback):
    """Writes an uncompressed 24-bit RGB PNG file."""
    raw_rows = []
    for y in range(height):
        row = bytearray(b"\x00")  # filter type 0 (None)
        for x in range(width):
            r, g, b = rgb_callback(x, y, width, height)
            row.extend((r, g, b))
        raw_rows.append(bytes(row))
    
    compressed_data = zlib.compress(b"".join(raw_rows), 6)
    
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff)

    png_bytes = (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
        + chunk(b"IDAT", compressed_data)
        + chunk(b"IEND", b"")
    )
    with open(filename, "wb") as f:
        f.write(png_bytes)

COVERS = [
    # (filename, base_color_rgb, accent_color_rgb, style)
    ("art_demo-alb-1.png", (28, 16, 48), (255, 107, 0), "concentric"),    # Neon Horizon: Deep purple + Orange
    ("art_demo-alb-2.png", (12, 28, 36), (0, 212, 255), "radial"),        # Velvet Midnight: Navy + Cyan
    ("art_demo-alb-3.png", (36, 24, 18), (255, 179, 0), "diamond"),       # Urban Drift: Charcoal + Amber
    ("art_demo-alb-4.png", (16, 32, 24), (76, 217, 100), "concentric"),   # Starlight Journey: Emerald + Mint
    ("art_demo-art-1.png", (20, 20, 28), (142, 68, 173), "rings"),        # Aura Drift: Violet rings
    ("art_demo-art-2.png", (32, 18, 18), (231, 76, 60), "rings"),         # Solaris Wave: Crimson rings
    ("art_demo-art-3.png", (18, 26, 32), (52, 152, 219), "rings"),        # Echo Pulse: Blue rings
    ("art_demo-pl-1.png", (24, 16, 32), (255, 64, 129), "disc"),          # Night Drive Mix: Pink neon
    ("art_demo-pl-2.png", (16, 24, 28), (0, 230, 118), "disc"),           # Cockpit Chillout: Neon green
]

SIZE = 256  # 256x256 is crisp, lightweight (~20KB per cover) and loads instantly in car UI

for filename, base_c, accent_c, style in COVERS:
    def make_pixel_shader(base, accent, st):
        def shader(x, y, w, h):
            cx, cy = w / 2.0, h / 2.0
            dx, dy = x - cx, y - cy
            dist = math.sqrt(dx * dx + dy * dy)
            max_dist = math.sqrt(cx * cx + cy * cy)
            norm_dist = min(1.0, dist / cx)
            
            # Background radial gradient
            t = norm_dist * 0.75
            r = int(base[0] * (1.0 - t * 0.3))
            g = int(base[1] * (1.0 - t * 0.3))
            b = int(base[2] * (1.0 - t * 0.3))
            
            # Style geometric overlay
            if st == "concentric":
                ring = int(dist / 14) % 2
                if ring == 0 and dist < cx * 0.85:
                    blend = 0.35 * (1.0 - dist / (cx * 0.85))
                    r = int(r * (1 - blend) + accent[0] * blend)
                    g = int(g * (1 - blend) + accent[1] * blend)
                    b = int(b * (1 - blend) + accent[2] * blend)
            elif st == "radial":
                angle = (math.atan2(dy, dx) + math.pi) / (2 * math.pi)
                sweep = abs((angle * 8) % 1.0 - 0.5) * 2.0
                if dist < cx * 0.8:
                    blend = sweep * 0.3 * (1.0 - dist / (cx * 0.8))
                    r = int(r * (1 - blend) + accent[0] * blend)
                    g = int(g * (1 - blend) + accent[1] * blend)
                    b = int(b * (1 - blend) + accent[2] * blend)
            elif st == "diamond":
                diamond_d = (abs(dx) + abs(dy)) / cx
                if diamond_d < 0.7:
                    blend = 0.4 * (1.0 - diamond_d / 0.7)
                    r = int(r * (1 - blend) + accent[0] * blend)
                    g = int(g * (1 - blend) + accent[1] * blend)
                    b = int(b * (1 - blend) + accent[2] * blend)
            elif st == "rings":
                if 25 < dist < 32 or 55 < dist < 62 or 85 < dist < 92:
                    blend = 0.7
                    r = int(r * (1 - blend) + accent[0] * blend)
                    g = int(g * (1 - blend) + accent[1] * blend)
                    b = int(b * (1 - blend) + accent[2] * blend)
            elif st == "disc":
                if dist < cx * 0.7:
                    disc_t = (dist / (cx * 0.7))
                    ring_mod = abs((dist / 6.0) % 1.0 - 0.5) * 0.2
                    blend = (1.0 - disc_t) * 0.5 + ring_mod
                    r = int(r * (1 - blend) + accent[0] * blend)
                    g = int(g * (1 - blend) + accent[1] * blend)
                    b = int(b * (1 - blend) + accent[2] * blend)
            
            return min(255, max(0, r)), min(255, max(0, g)), min(255, max(0, b))
        return shader

    target_path = os.path.join(OUTPUT_DIR, filename)
    write_png(target_path, SIZE, SIZE, make_pixel_shader(base_c, accent_c, style))
    print(f"Generated {target_path} ({os.path.getsize(target_path)} bytes)")

print("All offline demo assets generated successfully in:", OUTPUT_DIR)
