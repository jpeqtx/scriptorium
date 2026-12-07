#!/usr/bin/env python3
"""Item 171: the bundled font registry is consistent with the APK assets.

Parses BundledFonts.kt, checks that every registered asset file really
exists in assets/fonts (a registry entry pointing at a missing file
would silently fall back at runtime), that specs are unique, that the
standard serif / gothic are the faces YNGMT named, and that the item-169
fallback faces and the terminal Hack face exist.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
KT = ROOT / "app-project/android/app/src/main/java/jp/vwe/editor/BundledFonts.kt"
ASSETS = ROOT / "app-project/android/app/src/main/assets/fonts"

src = KT.read_text(encoding="utf-8")
consts = dict(re.findall(r'const val (\w+) = "([^"]+)"', src))
raw = re.findall(
    r'Entry\("([^"]+)",\s*(?:"([^"]+)"|(\w+)),\s*"([^"]+)",\s*Family\.(SERIF|SANS)\)',
    src,
)
entries = [
    (spec, asset or consts[token], label, family)
    for spec, asset, token, label, family in raw
]
assert len(entries) >= 7, f"expected at least 7 entries, got {len(entries)}"

specs = [e[0] for e in entries]
assert len(specs) == len(set(specs)), "duplicate specs"

for spec, asset, label, family in entries:
    p = ASSETS / Path(asset).name
    assert p.is_file() and p.stat().st_size > 100_000, f"{spec}: asset missing/small: {asset}"

by_spec = {e[0]: e for e in entries}
assert by_spec["bundled-serif"][1].endswith("ZenOldMincho-Regular.ttf"), "standard serif"
assert by_spec["bundled-sans"][1].endswith("ZenKakuGothicNew-Regular.ttf"), "standard gothic"
assert by_spec["bundled-serif"][3] == "SERIF"
assert by_spec["bundled-sans"][3] == "SANS"
assert by_spec["bundled-maru"][3] == "SANS"
# Brush / textbook / handwriting fall back to the Noto serif (item 169).
for spec in ("bundled-yuji", "bundled-klee", "bundled-kurenaido", "bundled-hina"):
    assert by_spec[spec][3] == "SERIF", spec

for name in ("NotoSerifCJKjp-Regular.otf", "NotoSansCJKjp-Regular.otf",
             "Hack-Regular.ttf", "Hack-Bold.ttf"):
    p = ASSETS / name
    assert p.is_file() and p.stat().st_size > 100_000, f"missing asset {name}"

# The rejected Kouzan faces must not be in the APK.
for f in ASSETS.iterdir():
    assert "Kouzan" not in f.name, f"rejected font bundled: {f.name}"
    assert "YujiBoku" not in f.name and "YujiMai" not in f.name, f.name
    assert "ZenAntique" not in f.name, f.name

print("bundled_fonts_test: OK", len(entries), "entries")
