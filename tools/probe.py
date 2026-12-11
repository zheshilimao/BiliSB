"""Probe the pixels of injected views from a uiautomator dump + screenshot.

Usage:
    python probe.py <ui.xml> <shot.png> [content-desc fragment ...]

Prints, for every node whose content-desc matches, its bounds, the pixel
colour histogram of that area, and a coarse ASCII rendering so the glyph
shape and its real colour can be judged without opening the image.
"""

import io
import sys
import xml.etree.ElementTree as ET
from collections import Counter

from PIL import Image

BOUNDS = "bounds"


def parse_bounds(text):
    # "[x1,y1][x2,y2]"
    parts = text.replace("][", ",").strip("[]").split(",")
    if len(parts) != 4:
        return None
    return tuple(int(v) for v in parts)


def walk(node, out):
    desc = node.get("content-desc", "")
    if desc:
        out.append((desc, parse_bounds(node.get(BOUNDS, "")), node.get("class", "")))
    for child in node:
        walk(child, out)


def art(px, box, step):
    x1, y1, x2, y2 = box
    lines = []
    for y in range(y1, y2, step):
        line = []
        for x in range(x1, x2, step):
            r, g, b = px[x, y][:3]
            luma = (r + g + b) / 3
            line.append("#" if luma > 170 else ("+" if luma > 80 else "."))
        lines.append("".join(line))
    return lines


def main():
    ui_path, shot_path = sys.argv[1], sys.argv[2]
    wanted = sys.argv[3:]

    root = ET.fromstring(io.open(ui_path, encoding="utf-8", errors="replace").read())
    nodes = []
    walk(root, nodes)

    image = Image.open(shot_path).convert("RGB")
    px = image.load()
    width, height = image.size
    print("screen: %dx%d" % (width, height))

    hits = [n for n in nodes if not wanted or any(w in n[0] for w in wanted)]
    if not hits:
        print("no matching content-desc; known ones:")
        for desc, _, _ in nodes:
            print("  ", desc)
        return

    for desc, box, cls in hits:
        if not box:
            continue
        x1, y1, x2, y2 = box
        x1, y1 = max(0, x1), max(0, y1)
        x2, y2 = min(width, x2), min(height, y2)
        if x2 <= x1 or y2 <= y1:
            print("\n== %s %s -> empty box" % (desc, box))
            continue
        crop = image.crop((x1, y1, x2, y2))
        colours = Counter(crop.getdata())
        pixels = list(crop.getdata())
        brightest = max(pixels, key=lambda p: sum(p))
        darkest = min(pixels, key=lambda p: sum(p))
        print("\n== %s  %s  %s  %dx%d" % (desc, cls.split(".")[-1], box, x2 - x1, y2 - y1))
        print("   top colours: %s" % (colours.most_common(5),))
        print("   brightest=%s darkest=%s" % (brightest, darkest))
        bright = sum(1 for p in pixels if min(p) > 200)
        print("   near-white pixels: %d / %d" % (bright, len(pixels)))
        for line in art(px, (x1, y1, x2, y2), 5):
            print("   " + line)


if __name__ == "__main__":
    main()
