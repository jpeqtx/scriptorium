# Small-kana placement (item 157): the set of characters the
# vertical surfaces treat as small kana must be exactly the
# canonical small-kana set — every small kana in hiragana and
# katakana, and nothing else (full-size kana, the long-vowel
# mark and punctuation have their own placement rules).
# This reads the Kotlin source and checks the shared set
# (VerticalEditorView.SMALL_KANA) against the canonical list,
# and that BOTH vertical drawing surfaces use that one set:
# the editor's drawChar and the poem view's drawCell.
import re
import sys
from pathlib import Path

SRC = Path(__file__).resolve().parent.parent / \
    "app-project/android/app/src/main/java/jp/vwe/editor"

CANONICAL = set("ぁぃぅぇぉっゃゅょゎゕゖァィゥェォッャュョヮヵヶ")

fails = []


def check(cond, msg):
    if not cond:
        fails.append(msg)


editor = (SRC / "VerticalEditorView.kt").read_text(encoding="utf-8")
m = re.search(r'SMALL_KANA: Set<Char> =\s*"([^"]+)"\.toSet\(\)', editor)
check(m is not None, "SMALL_KANA definition not found in VerticalEditorView.kt")
if m:
    found = set(m.group(1))
    check(found == CANONICAL,
          f"SMALL_KANA differs: missing={sorted(CANONICAL - found)} "
          f"extra={sorted(found - CANONICAL)}")
check("SMALL_KANA.contains(ch)" in editor,
      "editor drawChar does not branch on SMALL_KANA")

poem = (SRC / "PoemPreviewActivity.kt").read_text(encoding="utf-8")
check("VerticalEditorView.SMALL_KANA.contains(ch)" in poem,
      "poem drawCell does not use the shared SMALL_KANA set")

# The placement rule itself: both surfaces centre the ink
# along the column and right-align it across the cell.
check("(charAdvance - inkH) / 2f" in editor,
      "editor small-kana branch does not centre by ink height")
check("textSizePx - bounds.right" in editor,
      "editor small-kana branch does not right-align by ink")
check("(cellSize - inkH) / 2f" in poem,
      "poem small-kana branch does not centre by ink height")
check("colRight - b.right" in poem,
      "poem small-kana branch does not right-align by ink")

if fails:
    print("FAIL")
    for f in fails:
        print(" -", f)
    sys.exit(1)
print("OK small_kana: set is canonical, both surfaces share it and the rule")
