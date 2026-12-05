#!/usr/bin/env python3
"""
Compile MakeMeAHanzi graphics.txt into a compact binary stroke database
for YuRun offline Chinese handwriting recognition (~400 KB for 9,500+ Hanzi).

Binary format (Big-Endian):
  Header:
    4 bytes magic: b"YRHW"
    1 byte  version: 1
    2 bytes entry_count (uint16)
  Entries (repeated entry_count times):
    2 bytes unicode_bmp (uint16)
    1 byte  stroke_count (uint8, 1..32)
    stroke_count * 5 bytes:
      5 resampled points per stroke, each byte = (x << 4) | y where x, y in 0..15
      (0 = left/top, 15 = right/bottom matching Android screen coordinates)
"""
import json
import math
import os
import struct
import sys
import urllib.request

SOURCE_URL = "https://raw.githubusercontent.com/skishore/makemeahanzi/master/graphics.txt"
SAMPLES_PER_STROKE = 5


def resample_polyline(pts, n=SAMPLES_PER_STROKE):
    if not pts:
        return [(0.0, 0.0)] * n
    if len(pts) == 1:
        return [pts[0]] * n
    dists = [0.0]
    for i in range(1, len(pts)):
        dx = pts[i][0] - pts[i - 1][0]
        dy = pts[i][1] - pts[i - 1][1]
        dists.append(dists[-1] + math.hypot(dx, dy))
    total = dists[-1]
    if total <= 1e-6:
        return [pts[0]] * n
    out = []
    seg = 0
    for k in range(n):
        target = total * k / (n - 1)
        while seg + 1 < len(dists) - 1 and dists[seg + 1] < target:
            seg += 1
        d0, d1 = dists[seg], dists[seg + 1]
        span = d1 - d0
        t = 0.0 if span <= 1e-6 else (target - d0) / span
        x = pts[seg][0] + (pts[seg + 1][0] - pts[seg][0]) * t
        y = pts[seg][1] + (pts[seg + 1][1] - pts[seg][1]) * t
        out.append((x, y))
    return out


def compile_db(out_path):
    print(f"Downloading {SOURCE_URL} ...")
    req = urllib.request.Request(SOURCE_URL, headers={"User-Agent": "YuRun-Fcitx5-Build"})
    with urllib.request.urlopen(req, timeout=60) as resp:
        raw_lines = resp.read().decode("utf-8").splitlines()

    entries = []
    seen = set()
    for line in raw_lines:
        line = line.strip()
        if not line:
            continue
        try:
            obj = json.loads(line)
        except Exception:
            continue
        ch = obj.get("character", "")
        if len(ch) != 1:
            continue
        cp = ord(ch)
        # Focus on BMP CJK Unified Ideographs (covers all standard simplified & traditional Hanzi)
        if not (0x4E00 <= cp <= 0x9FFF) or cp in seen:
            continue
        medians = obj.get("medians") or []
        if not (1 <= len(medians) <= 32):
            continue

        all_x = []
        all_y = []
        valid_strokes = []
        for stroke in medians:
            pts = []
            for p in stroke:
                if isinstance(p, (list, tuple)) and len(p) >= 2:
                    px, py = float(p[0]), float(p[1])
                    pts.append((px, py))
                    all_x.append(px)
                    all_y.append(py)
            if pts:
                valid_strokes.append(pts)
        if not (1 <= len(valid_strokes) <= 32) or not all_x:
            continue

        min_x, max_x = min(all_x), max(all_x)
        min_y, max_y = min(all_y), max(all_y)
        w = max_x - min_x
        h = max_y - min_y
        side = max(w, h, 1.0)
        off_x = (side - w) * 0.5
        off_y = (side - h) * 0.5

        packed_strokes = bytearray()
        for pts in valid_strokes:
            # Flip Y: MakeMeAHanzi Y points UP, Android screen Y points DOWN
            norm = [((px - min_x + off_x) / side, (max_y - py + off_y) / side) for (px, py) in pts]
            sampled = resample_polyline(norm, SAMPLES_PER_STROKE)
            for (nx, ny) in sampled:
                qx = max(0, min(15, int(round(nx * 15.0))))
                qy = max(0, min(15, int(round(ny * 15.0))))
                packed_strokes.append((qx << 4) | qy)

        seen.add(cp)
        entries.append((cp, len(valid_strokes), bytes(packed_strokes)))

    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "wb") as f:
        f.write(b"YRHW")
        f.write(struct.pack(">BH", 1, len(entries)))
        for cp, sc, data in entries:
            f.write(struct.pack(">HB", cp, sc))
            f.write(data)

    size_kb = os.path.getsize(out_path) / 1024.0
    print(f"Compiled {len(entries)} Hanzi into {out_path} ({size_kb:.1f} KB)")


if __name__ == "__main__":
    target = sys.argv[1] if len(sys.argv) > 1 else "app/src/main/assets/yurun_handwrite.bin"
    compile_db(target)
