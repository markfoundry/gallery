#!/usr/bin/env python3
"""Builds docs/brand/round5-colour-picker.html: one self-contained page (no network) that shows the
picks and lets the owner combine any tile with any glyph for icons 1, 2, 4 and 6.

    python3 tools/icon3d/round5-picker.py

Needs swiftc and cwebp. It renders every tile and glyph layer with tools/icon3d/round5.swift into
tmp/r5/combos (untracked), embeds them as WebP, scores and flags every pair, and writes
tmp/r5/systems.md for ROUND5.md. The flags, the scoring weights and the picks live in this file.
"""
import base64, json, os, subprocess, sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
WORK = os.path.join(ROOT, "tmp", "r5")
COMBOS = os.path.join(WORK, "combos")
WEB = os.path.join(WORK, "web")
OUT = os.path.join(ROOT, "docs", "brand", "round5-colour-picker.html")
PX = 480  # layer size in the page: the visible centre is 320 px
ORDER = ["1", "2", "4", "6"]
DEFAULTS = {"1": ["Persimmon", "White"], "2": ["Cream", "Warm"], "4": ["Persimmon", "White"], "6": ["Wine", "Amber"]}

# ---- distance: which pairs sit too near a known icon ("close": never in the picks) or need a note ----
PALE = {"White", "Cream", "Flat White", "Flat Cream", "Tint"}
PINK_ORANGE = {"Coral", "Flat Coral", "Blush", "Flat Rose", "Sorbet", "Dusk", "Ember"}
WARM = {"Persimmon", "Amber", "Flat Persimmon", "Flat Amber"}
BLUE_VIOLET = {"Sky", "Ocean", "Orchid", "Flat Blue", "Flat Sky", "Flat Violet", "Nebula"}
COOL_NOTE = {"Midnight", "Plum", "Aurora", "Teal", "Flat Teal"}
BLUE = {"Sky", "Ocean", "Flat Blue", "Flat Sky"}
SUNNY = {"Amber", "Flat Amber", "Sunset", "Citrus", "Cream", "Flat Cream", "Amber glow", "Flame"}
FULL_WHEEL = {"Spectrum", "Candy"}
TEXT = [
    "Too close to a known icon: Samsung Gallery (a pale flower on a pink or red to orange tile). Not in the picks.",
    "Nearest known icon: Samsung Gallery. Apart by five turning leaves, an open centre and no pink or magenta.",
    "Too close to known icons: a full colour wheel split over the petals is the Samsung Gallery rainbow variant and Google Photos territory. Not in the picks.",
    "Nearest known icons: Samsung Gallery (rainbow variant) and Google Photos. Apart by five turning leaves and a part of the wheel only.",
    "Too close to a known icon: Apple Photos (overlapping petals across the whole colour wheel). Not in the picks.",
    "Nearest known icon: Apple Photos. Apart by seven tilted blades, an open centre and a part of the wheel only.",
    "Too close to known icons: Xiaomi Gallery and OPPO Photos (pale or tone-on-tone peaks on a blue or violet tile). Not in the picks.",
    "Pale peaks on a cool tile: nearest are OPPO Photos and Xiaomi Gallery. Apart by hue (not their blue or violet) and by one peak with a cut hill.",
    "Too close to a known icon: OnePlus Gallery (a yellow sun on a blue horizon). Not in the picks.",
    "Nearest known icon: OnePlus Gallery. Apart by a bloom in place of the sun and a curved hill.",
    "Teal sits in the hue family of the Verdigris family mark (playbook K5).",
    "The colour wheel on the leaves leans towards Google Photos colours. Apart by five leaves and a hill.",
    "Nearest known icons: Google Photos and Apple Photos (many-coloured petals round a centre). Apart by five turning leaves, a hill, and a part of the wheel only: no green, no pure yellow, uneven steps.",
]


def flags(n, tile, tk, glyph, gk):
    """Returns [(level, text index)]."""
    f = []
    quiet = tk in ("neutral", "dark")
    if n == "1":
        if glyph in PALE and tile in PINK_ORANGE: f.append(("close", 0))
        elif glyph in PALE and tile in WARM: f.append(("note", 1))
        if glyph in FULL_WHEEL: f.append(("close", 2))
        elif gk == "multi" and quiet: f.append(("note", 3))
    if n == "2":
        if glyph in FULL_WHEEL or glyph == "Dusk": f.append(("close", 4))
        elif gk == "multi" and quiet: f.append(("note", 5))
    if n == "4":
        if glyph in PALE and tile in BLUE_VIOLET: f.append(("close", 6))
        elif (glyph in PALE and tile in COOL_NOTE) or (glyph == "Shade" and tile in BLUE_VIOLET): f.append(("note", 7))
    if n == "6":
        if tile in BLUE: f.append(("close", 8) if glyph in SUNNY else ("note", 9))
        if glyph == "Spectrum": f.append(("close", 2))
        elif glyph == "Candy": f.append(("note", 11))
        elif glyph in ("Daybreak", "Afterglow"): f.append(("note", 12))
    if tile in ("Teal", "Flat Teal"): f.append(("note", 10))
    return f


def style(tk, flat, gk):
    if gk == "multi" or tk == "multi": return "Multicolour"
    if gk == "tonal": return "Tonal"
    if tk == "dark": return "Dark"
    if flat and gk == "flat": return "Solid"
    return "Gradient"


# ---- scoring: seven criteria, each 0 to 1, weights add up to 100 ----
WEIGHTS = {"legibility": 25, "wallpaper": 15, "themed": 10, "distance": 15, "craft": 15, "fit": 10, "ownability": 10}
SMALL = {"1": 1.0, "2": 0.75, "4": 1.0, "6": 0.8}          # how well the shape survives 24 and 48 px
THEMED = {"1": 1.0, "2": 0.8, "4": 1.0, "6": 0.85}
AXES = {"1": 0.5, "2": 0.5, "4": 0.5, "6": 0.75}           # share of the four axes that differ from the nearest known icon
OWN = {"1": 0.6, "2": 0.85, "4": 0.4, "6": 0.8}
CRAFT = {                                                   # tile kind -> glyph kind: how finished the pairing looks
    "gradient": {"soft": 0.95, "flat": 0.8, "tonal": 0.8, "multi": 0.55},
    "solid": {"soft": 0.75, "flat": 0.9, "tonal": 0.8, "multi": 0.5},
    "multi": {"soft": 0.7, "flat": 0.7, "tonal": 0.65, "multi": 0.3},
    "neutral": {"soft": 0.8, "flat": 0.8, "tonal": 0.5, "multi": 0.95},
    "dark": {"soft": 0.9, "flat": 0.8, "tonal": 0.5, "multi": 0.95},
}
PALETTE = {"Warm": 1.0, "Glow": 1.0, "Dusk": 1.0, "Citrus": 0.9, "Garden": 0.9, "Candy": 0.85, "Spectrum": 0.8, "Daybreak": 0.95, "Afterglow": 0.95}
PALETTE_BLADES = {"Warm": 1.0, "Glow": 1.0, "Citrus": 0.85, "Garden": 0.7, "Dusk": 0.7, "Candy": 0.75, "Spectrum": 0.7}   # icon 2: some orders go muddy where blades cross
PERSIMMON_GLYPH = {"Ember": 1.0, "Flame": 1.0, "Rosehip": 0.7, "Amber glow": 0.6, "Persimmon": 1.0, "Flat Persimmon": 1.0, "Sunset": 1.0, "Warm": 1.0, "Glow": 1.0, "Dusk": 0.7, "Citrus": 0.7, "Amber": 0.6, "Flat Amber": 0.6}
PERSIMMON_TILE = {"Persimmon": 1.0, "Flat Persimmon": 1.0, "Ember": 0.9, "Amber": 0.6, "Flat Amber": 0.6, "Coral": 0.6, "Flat Coral": 0.6, "Dusk": 0.6}


def lum(hexs):
    def f(u):
        u /= 255
        return u / 12.92 if u <= 0.03928 else ((u + 0.055) / 1.055) ** 2.4
    r, g, b = (int(hexs[i:i + 2], 16) for i in (1, 3, 5))
    return 0.2126 * f(r) + 0.7152 * f(g) + 0.0722 * f(b)


def low(c, gk):
    return c < (2.0 if gk == "multi" else 3.0)


def score(n, tile, glyph, c, fl):
    tk, gk = tile["kind"], glyph["kind"]
    ce = c * 1.3 if gk == "multi" else c                    # a many-coloured glyph is also told apart by hue
    flat2 = n == "2" and gk == "flat"                       # the flat aperture is one bold shape
    leg = max(0.0, min(1.0, (ce - 1) / 2.5)) * (0.95 if flat2 else SMALL[n])   # 3.5:1 and up counts as fully clear
    lt = lum(tile["hex"])
    wall = max(0.0, min(1.0, min(1.05 / (lt + 0.05), (lt + 0.05) / 0.05) - 1))
    dist = max(0.0, min(1.0, AXES[n] + (-0.15 if any(l == "note" for l, _ in fl) else 0.15)))
    if any(l == "close" for l, _ in fl): dist = 0.25        # flagged pairs are never ranked; the score still shows the cost
    craft = CRAFT[tk][gk] * ((PALETTE_BLADES if n == "2" else PALETTE).get(glyph["name"], 1.0) if gk == "multi" else 1.0)
    if glyph["name"] in ("Ink", "Flat Ink", "Shade"): craft *= 0.8   # a dark glyph on colour is not the look of the reference icons
    hill = 1.0 if n == "6" and (tk in ("neutral", "dark") or tile["name"] in ("Wine", "Flat Wine")) else 0.0
    fit = max(0.3, PERSIMMON_TILE.get(tile["name"], 0), PERSIMMON_GLYPH.get(glyph["name"], 0), hill)
    own = min(1.0, OWN[n] + (0.1 if flat2 else 0))
    parts = {"legibility": leg, "wallpaper": wall, "themed": THEMED[n], "distance": dist, "craft": craft, "fit": fit, "ownability": own}
    return round(sum(WEIGHTS[k] * v for k, v in parts.items()), 1)


# ---- the picks: chosen by eye from the high scorers, one style each where it matters ----
HERO = {"icon": "1", "tile": "Persimmon", "glyph": "White",
        "why": "The tile is the app's own accent, the five turning leaves stay clear down to 24 px, the themed icon is the same shape, and it holds on light, dark and busy wallpapers.",
        "weak": "Weakest point: it is the nearest of the picks to a known icon (Samsung's white flower). Shape and colour differ; motif and layout do not."}
RUNNERS = [
    {"icon": "2", "tile": "Flat Persimmon", "glyph": "Flat Cream", "label": "Runner-up, solid",
     "why": "One flat colour on one flat colour, the way phone makers ship. The seven-blade aperture is the most ownable shape here, and the themed icon is identical.",
     "weak": "Weakest point: it can read as a shutter or a settings cog before it reads as photos."},
    {"icon": "1", "tile": "White", "glyph": "Dusk", "label": "Runner-up, multicolour",
     "why": "Five leaves from amber through rose to blue on white: the multicolour look of the big photo apps, on our shape, with half the wheel only.",
     "weak": "Weakest point: a white tile has no edge on a white wallpaper, and the amber leaf is pale at 24 px."},
]
TOP = {
    "1": [("Persimmon", "White", "Brand accent tile, strongest at small sizes."),
          ("White", "Dusk", "Multicolour on white, half the wheel, crisp leaves."),
          ("Wine", "Sunset", "Dark and warm: leaves glow from persimmon to gold.")],
    "2": [("Flat Persimmon", "Flat Cream", "Solid aperture, most ownable shape."),
          ("Cream", "Warm", "The round-5 look: warm blades that mix where they cross."),
          ("Ink", "Glow", "Luminous blades on near black.")],
    "4": [("Persimmon", "White", "The clearest pictures sign, in the brand accent."),
          ("Forest", "Sunset", "Cream peak, amber hill, gold sun on green: far from every blue icon."),
          ("Black", "Warm", "Persimmon peak and gold sun on black.")],
    "6": [("Wine", "Amber", "The round-5 look: amber bloom rising over a persimmon hill."),
          ("Ink", "Warm", "Warm multicolour bloom over a persimmon hill, on near black."),
          ("Flat Persimmon", "Flat Cream", "Solid version: cream bloom, dark hill, accent tile.")],
}


# ---- icon 6 on white and on black: a trial the owner asked for. Nothing here is applied. ----
BLOOM = [
    ("1", "Porcelain", "Ember", "White tile, wine hill, deep persimmon bloom: the strongest dark-on-light contrast of the warm ones.", "Two hues (wine and persimmon) on white is the busiest of the white set."),
    ("2", "Linen", "Wine", "Warm off-white tile, soft apricot hill, wine bloom: the calmest, highest bloom contrast.", "The pale hill gives the tile the weakest edge on a white wallpaper."),
    ("3", "Chalk", "Rosehip", "Neutral white tile, ink hill, rose to persimmon bloom: the hardest edge on white wallpapers.", "The ink hill is heavy and the bloom has the lowest contrast of the set."),
    ("4", "Onyx", "Amber glow", "Warm near-black tile, deep ember hill, amber bloom: the bloom is the only bright thing.", "The dark hill fades on a black wallpaper, so only the bloom is left."),
    ("5", "Jet", "Flame", "Pure black tile, red ember hill, persimmon to gold bloom: made for OLED black.", "On a black wallpaper the tile has no edge at all; the hill carries the shape."),
    ("6", "Coal", "Rose glow", "Wine-black tile, wine hill, rose bloom: the one cool-warm option.", "No Persimmon anywhere, so it is the furthest from the app's accent."),
    ("7 light", "Day", "Ember", "The pair, light half: white tile, persimmon hill, deep persimmon bloom.", "Hill and bloom share one hue, so it leans on lightness alone."),
    ("7 dark", "Night", "Amber glow", "The pair, dark half: the same persimmon hill on near black, bloom turned to amber light.", "The bloom changes colour between the halves; the hill is what ties them."),
]


# ---- the two pairs the owner pinned (flagged) and a safer sibling of each on the same tile. Nothing here is applied. ----
SPECTRUM = [
    ("A, as pinned", "Ink", "Spectrum", "Full colour wheel on near black, persimmon hill. The loudest of the four.", "Flagged: red, yellow, green, blue, violet in wheel order round a centre is the colour logic of the big photo apps."),
    ("B, as pinned", "Day", "Spectrum", "Full colour wheel on white, persimmon hill.", "Flagged, and the nearest of the four: full wheel on a white tile is exactly where the two biggest photo icons sit."),
    ("A2, safer", "Ink", "Afterglow", "Amber, coral, rose, lilac, aqua on near black: still many-coloured, no green, no primary red, yellow or blue.", "The tile has little edge on a black wallpaper; the hill and bloom carry it."),
    ("B2, safer", "Day", "Daybreak", "Amber, vermilion, magenta, violet, sea blue on white, deep enough to read.", "The amber leaf is the palest part on white, and a white tile has no edge on a white wallpaper."),
]


def run(*cmd):
    subprocess.run(cmd, check=True, stdout=subprocess.DEVNULL)


def uri(png, lossless):
    dst = os.path.join(WEB, os.path.splitext(os.path.basename(png))[0] + ".webp")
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
    for kind in ("plain", "hill"):
        for t in icons["1"]["tiles"]:
            img["tiles"][kind][t["name"]] = uri(os.path.join(COMBOS, f"tile-{kind}-{t['name']}.png"), lossless=False)
    for n, icon in icons.items():
        img["glyphs"][n] = {g["name"]: uri(os.path.join(COMBOS, f"glyph-{n}-{g['name']}.png"), lossless=True) for g in icon["glyphs"]}
        img["mono"][n] = uri(os.path.join(COMBOS, f"mono-{n}.png"), lossless=True)

    rows, flagmap, scores = [], {}, {}
    for n in ORDER:
        flagmap[n], scores[n] = {}, {}
        for t in icons[n]["tiles"]:
            scores[n][t["name"]] = {}
            for g in icons[n]["glyphs"]:
                c = icons[n]["contrast"][t["name"]][g["name"]]
                fl = flags(n, t["name"], t["kind"], g["name"], g["kind"])
                sc = score(n, t, g, c, fl)
                scores[n][t["name"]][g["name"]] = sc
                if fl: flagmap[n].setdefault(t["name"], {})[g["name"]] = [[l, i] for l, i in fl]
                rows.append({"n": n, "t": t["name"], "g": g["name"], "c": c, "s": sc, "close": any(l == "close" for l, _ in fl),
                             "note": any(l == "note" for l, _ in fl), "low": low(c, g["kind"]), "style": style(t["kind"], t["flat"], g["kind"])})
    ok = [r for r in rows if not r["close"]]
    rank = {}
    for n in ORDER:
        for i, r in enumerate(sorted((r for r in ok if r["n"] == n), key=lambda r: -r["s"])): rank[(n, r["t"], r["g"])] = i + 1
    byKey = {(r["n"], r["t"], r["g"]): r for r in rows}

    def pick(n, t, g, **more):
        r = byKey[(n, t, g)]
        assert not r["close"], f"pick {n}/{t}/{g} is flagged"
        return dict(icon=n, tile=t, glyph=g, score=r["s"], rank=rank[(n, t, g)], **more)

    picks = {"hero": pick(HERO["icon"], HERO["tile"], HERO["glyph"], why=HERO["why"], weak=HERO["weak"]),
             "runners": [pick(r["icon"], r["tile"], r["glyph"], label=r["label"], why=r["why"], weak=r["weak"]) for r in RUNNERS],
             "top": {n: [pick(n, t, g, why=w) for t, g, w in TOP[n]] for n in ORDER},
             "bloom": [pick("6", t, g, label=l, why=w, weak=k) for l, t, g, w, k in BLOOM],
             "spectrum": [dict(icon="6", tile=t, glyph=g, score=byKey[("6", t, g)]["s"], label=l, why=w, weak=k) for l, t, g, w, k in SPECTRUM]}

    data = {"icons": icons, "img": img, "flags": flagmap, "flagText": TEXT, "scores": scores, "picks": picks, "defaults": DEFAULTS, "order": ORDER}
    with open(os.path.join(ROOT, "tools", "icon3d", "round5-picker.template.html")) as f:
        html = f.read()
    html = html.replace("/*__DATA__*/null", json.dumps(data, separators=(",", ":")))
    with open(OUT, "w") as f:
        f.write(html)

    # ---- numbers and tables for ROUND5.md ----
    md = []
    perIcon = {n: len([r for r in rows if r["n"] == n]) for n in ORDER}
    md.append(f"Pairs: {len(rows)} in all ({', '.join(f'icon {n}: {perIcon[n]}' for n in ORDER)}). "
              f"Flagged too close: {sum(r['close'] for r in rows)}. With a distance note: {sum(r['note'] and not r['close'] for r in rows)}. "
              f"Low contrast: {sum(r['low'] for r in rows)}. Neither flagged nor low: {sum(not r['close'] and not r['low'] for r in rows)}.\n")
    styles = ["Solid", "Gradient", "Multicolour", "Tonal", "Dark"]
    md.append("| Style | Pairs | Too close | Low contrast | Best score |\n| --- | ---: | ---: | ---: | ---: |")
    for s in styles:
        rs = [r for r in rows if r["style"] == s]
        md.append(f"| {s} | {len(rs)} | {sum(r['close'] for r in rs)} | {sum(r['low'] for r in rs)} | {max(r['s'] for r in rs if not r['close']):.1f} |")
    md.append("\n**Picks, with score and rank among the unflagged pairs of the same icon**\n")
    md.append("| Pick | Pair | Style | Contrast | Score | Rank in icon | Rank in icon and style |\n| --- | --- | --- | ---: | ---: | ---: | ---: |")

    def line(label, p):
        r = byKey[(p["icon"], p["tile"], p["glyph"])]
        same = sorted((x for x in ok if x["n"] == p["icon"] and x["style"] == r["style"]), key=lambda x: -x["s"])
        md.append(f"| {label} | icon {p['icon']} / {p['tile']} / {p['glyph']} | {r['style']} | {r['c']:.1f} | {r['s']:.1f} | {p['rank']} of {len([x for x in ok if x['n'] == p['icon']])} | {same.index(r) + 1} of {len(same)} |")
    line("Designer's choice", picks["hero"])
    for p in picks["runners"]: line(p["label"], p)
    for n in ORDER:
        for i, p in enumerate(picks["top"][n]): line(f"Icon {n}, top {i + 1}", p)
    md.append("\n**Icon 6 on white and on black (trial)**\n")
    md.append("| # | Pair | Contrast | Score | Rank in icon 6 | Weakest point |\n| --- | --- | ---: | ---: | ---: | --- |")
    for p in picks["bloom"]:
        r = byKey[("6", p["tile"], p["glyph"])]
        md.append(f"| {p['label']} | {p['tile']} / {p['glyph']} | {r['c']:.1f} | {r['s']:.1f} | {p['rank']} of {len([x for x in ok if x['n'] == '6'])} | {p['weak']} |")
    md.append("\n**Icon 6, the pinned full-wheel pairs and their safer siblings (trial)**\n")
    md.append("| # | Pair | Contrast | Score | Flag | Weakest point |\n| --- | --- | ---: | ---: | --- | --- |")
    for p in picks["spectrum"]:
        r = byKey[("6", p["tile"], p["glyph"])]
        md.append(f"| {p['label']} | {p['tile']} / {p['glyph']} | {r['c']:.1f} | {r['s']:.1f} | {'too close' if r['close'] else 'note' if r['note'] else 'none'} | {p['weak']} |")
    md.append("\n**Ten highest scores per icon (unflagged)**\n")
    for n in ORDER:
        best = sorted((r for r in ok if r["n"] == n), key=lambda r: -r["s"])[:10]
        md.append(f"- Icon {n}: " + "; ".join(f"{r['t']} / {r['g']} {r['s']:.0f}" for r in best))
    md.append("\n**Too close, by rule**\n")
    for i, text in enumerate(TEXT):
        hit = [r for r in rows if any(l == "close" and k == i for l, k in flags(r["n"], r["t"], next(t["kind"] for t in icons[r["n"]]["tiles"] if t["name"] == r["t"]), r["g"], next(g["kind"] for g in icons[r["n"]]["glyphs"] if g["name"] == r["g"])))]
        if hit: md.append(f"- {len(hit)} pairs: {text}")
    with open(os.path.join(WORK, "systems.md"), "w") as f:
        f.write("\n".join(md) + "\n")
    print(f"wrote {OUT} ({os.path.getsize(OUT) / 1e6:.2f} MB); {len(rows)} pairs, {sum(r['close'] for r in rows)} too close")


if __name__ == "__main__":
    sys.exit(main())
