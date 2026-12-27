#!/usr/bin/env python3
"""Puts the brand kit's mark into the site page, which has no files to load (its policy allows only inline vectors and data: images).

Reads docs/brand/mark.svg and site/favicon.png (both written by tools/icon3d/round5.sh) and rewrites, in site/index.html, the
`<symbol id="mark">` that the header and the status figure draw, and the data: URI of the favicon. Run by round5.sh; safe to run again.
"""
import base64
import pathlib
import re

root = pathlib.Path(__file__).resolve().parents[2]
page = root / "site" / "index.html"
svg = (root / "docs" / "brand" / "mark.svg").read_text(encoding="utf-8")
inner = re.search(r"(<defs>.*</g>)\s*</svg>", svg, re.S)
if inner is None:
    raise SystemExit("docs/brand/mark.svg has no <defs> and group")
symbol = '<symbol id="mark" viewBox="18 18 72 72">' + inner.group(1) + "</symbol>"
favicon = "data:image/png;base64," + base64.b64encode((root / "site" / "favicon.png").read_bytes()).decode("ascii")

html = page.read_text(encoding="utf-8")
html, n_symbol = re.subn(r'<symbol id="mark".*?</symbol>', lambda _: symbol, html, count=1, flags=re.S)
html, n_icon = re.subn(r'(<link rel="icon" type="image/png" href=")data:image/png;base64,[A-Za-z0-9+/=]+(")', lambda m: m.group(1) + favicon + m.group(2), html, count=1)
if n_symbol != 1 or n_icon != 1:
    raise SystemExit(f"site/index.html: expected one mark symbol and one favicon, found {n_symbol} and {n_icon}")
page.write_text(html, encoding="utf-8")
print("site/index.html: mark symbol and favicon updated")
