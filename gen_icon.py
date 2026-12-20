#!/usr/bin/env python3
"""生成应用图标：近黑底 + 荧光绿线框立方体（六边形轮廓 + 三条辐条）"""
import os
import math
from PIL import Image, ImageDraw

BG = (8, 8, 10, 255)
NEON = (216, 255, 62, 255)

SIZES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
HERE = os.path.dirname(os.path.abspath(__file__))

for density, size in SIZES.items():
    img = Image.new("RGBA", (size, size), BG)
    d = ImageDraw.Draw(img)
    cx = cy = size / 2.0
    r = size * 0.33
    width = max(2, int(size * 0.055))

    # 六边形（等轴测立方体的外轮廓）
    pts = []
    for i in range(6):
        ang = math.radians(30 + i * 60)
        pts.append((cx + r * math.cos(ang), cy + r * math.sin(ang)))
    d.polygon(pts, outline=NEON, width=width)

    # 中心到 3 个顶点（形成立方体的内棱）
    for i in (0, 2, 4):
        d.line([(cx, cy), pts[i]], fill=NEON, width=width)

    out = os.path.join(HERE, "app", "res", "mipmap-" + density, "ic_launcher.png")
    img.save(out)
    print("icon", density, size, "->", out)
