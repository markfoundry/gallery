#!/usr/bin/env python3
"""Builds docs/brand/round5-colour-picker.html: one self-contained page (no network) for choosing a
tile and a glyph for icons 1, 2, 4 and 6.

    python3 tools/icon3d/round5-picker.py

Needs swiftc and cwebp. It renders every tile and glyph layer with tools/icon3d/round5.swift into
tmp/r5/combos (untracked), embeds them as WebP, and writes tmp/r5/contrast.md for ROUND5.md.
"""
import base64, json, os, subprocess, sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
WORK = os.path.join(ROOT, "tmp", "r5")
COMBOS = os.path.join(WORK, "combos")
WEB = os.path.join(WORK, "web")
OUT = os.path.join(ROOT, "docs", "brand", "round5-colour-picker.html")
PX = 576  # layer size in the page: the visible centre is 384 px

DEFAULTS = {"1": ["Persimmon", "White"], "2": ["Cream", "Warm"], "4": ["Persimmon", "White"], "6": ["Wine", "Amber"]}

# level "close": do not ship. level "note": allowed, with the distance written down.
FLAGS = [
    {"icons": ["1"], "tiles": ["Coral"], "glyphs": ["White", "Cream"], "level": "close",
     "text": "Too close to a known icon: Samsung Gallery (a pale flower on a red to orange tile). Do not ship this pair."},
    {"icons": ["1"], "tiles": ["Persimmon", "Amber"], "glyphs": ["White", "Cream"], "level": "note",
     "text": "Nearest known icon: Samsung Gallery. Held apart by five turning leaves, an open centre and no magenta or pink."},
    {"icons": ["2"], "tiles": ["Cream"], "glyphs": ["Warm", "Glow"], "level": "note",
     "text": "Nearest known icon: Apple Photos (petals on white). Held apart by seven tilted blades, an open centre and warm colours only."},
    {"icons": ["4"], "tiles": ["Teal"], "glyphs": ["White", "Cream"], "level": "note",
     "text": "Pale peaks on a cool tile: nearest are OPPO Photos and Xiaomi Gallery (blue, violet). Teal is about 50 degrees of hue from their blue, and the mark is one peak and a cut hill."},
    {"icons": ["1", "2", "4", "6"], "tiles": ["Teal"], "glyphs": None, "level": "note",
     "text": "Teal sits in the hue family of the Verdigris family mark (playbook K5)."},
]


def run(*cmd):
    subprocess.run(cmd, check=True, stdout=subprocess.DEVNULL)


def uri(png, lossless):
    name = os.path.splitext(os.path.basename(png))[0] + ".webp"
    dst = os.path.join(WEB, name)
    args = ["-lossless", "-z", "9"] if lossless else ["-q", "96", "-m", "6", "-sharp_yuv"]
    run("cwebp", "-quiet", *args, png, "-o", dst)
    with open(dst, "rb") as f:
        return "data:image/webp;base64," + base64.b64encode(f.read()).decode()


def main():
    os.makedirs(WEB, exist_ok=True)
    binary = os.path.join(WORK, "round5")
    src = os.path.join(ROOT, "tools", "icon3d", "round5.swift")
    if not os.path.exists(binary) or os.path.getmtime(binary) < os.path.getmtime(src):
        run("swiftc", "-O", src, "-o", binary)
    run(binary, "combos", str(PX), COMBOS)
    with open(os.path.join(COMBOS, "combos.json")) as f:
        icons = json.load(f)

    img = {"tiles": {"plain": {}, "hill": {}}, "glyphs": {}, "mono": {}}
    tiles = [t["name"] for t in icons["1"]["tiles"]]
    for kind in ("plain", "hill"):
        for t in tiles:
            img["tiles"][kind][t] = uri(os.path.join(COMBOS, f"tile-{kind}-{t}.png"), lossless=False)
    for n, icon in icons.items():
        img["glyphs"][n] = {g["name"]: uri(os.path.join(COMBOS, f"glyph-{n}-{g['name']}.png"), lossless=True) for g in icon["glyphs"]}
        img["mono"][n] = uri(os.path.join(COMBOS, f"mono-{n}.png"), lossless=True)

    data = {"icons": icons, "img": img, "flags": FLAGS, "defaults": DEFAULTS, "order": ["1", "2", "4", "6"]}
    with open(os.path.join(ROOT, "tools", "icon3d", "round5-picker.template.html")) as f:
        html = f.read()
    html = html.replace("/*__DATA__*/null", json.dumps(data, separators=(",", ":")))
    with open(OUT, "w") as f:
        f.write(html)

    # contrast tables for the docs
    md = []
    for n in data["order"]:
        icon = icons[n]
        names = [g["name"] for g in icon["glyphs"]]
        md.append(f"**Icon {n}, {icon['name']}** (glyph across, tile down)\n")
        md.append("| Tile | " + " | ".join(names) + " |")
        md.append("| --- |" + " ---: |" * len(names))
        for t in tiles:
            row = []
            for g in names:
                v = icon["contrast"][t][g]
                close = any(fl["level"] == "close" and n in fl["icons"] and t in fl["tiles"] and (fl["glyphs"] is None or g in fl["glyphs"]) for fl in FLAGS)
                row.append(("x " if close else "") + (f"{v:.1f} low" if v < 3 else f"{v:.1f}"))
            md.append(f"| {t} | " + " | ".join(row) + " |")
        md.append("")
    with open(os.path.join(WORK, "contrast.md"), "w") as f:
        f.write("\n".join(md))
    print(f"wrote {OUT} ({os.path.getsize(OUT) / 1e6:.2f} MB) and tmp/r5/contrast.md")


if __name__ == "__main__":
    sys.exit(main())
