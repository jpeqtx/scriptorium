#!/usr/bin/env python3
"""Item 170 mirror: half-width characters in vertical writing.

Letters rotate 90 degrees clockwise; digit pairs and !? pairs are
tate-chu-yoko (one shared cell, never rotated); a single digit stands
upright in its own cell. Mirrors VerticalEditorView.unitLengthAt +
isRotated and PoemView.cellsOf + isRotated.
"""

ROTATE_EXTRA = set("（）「」『』【】〈〉《》〔〕｛｝［］‘’“”ー…‥：；―—–‐－〜")


def is_rotated(ch: str) -> bool:
    return ch in ROTATE_EXTRA or ("a" <= ch <= "z") or ("A" <= ch <= "Z")


def unit_length(text: str, i: int) -> int:
    if i + 1 >= len(text):
        return 1
    ch, nx = text[i], text[i + 1]
    if ch.isdigit() and nx.isdigit():
        run = 0
        j = i - 1
        while j >= 0 and text[j].isdigit():
            run += 1
            j -= 1
        return 2 if run % 2 == 0 else 1
    if ch in "!?" and nx in "!?":
        return 2
    return 1


def cells(text: str):
    """(cell_text, rotated) per typeset cell."""
    out = []
    i = 0
    while i < len(text):
        ulen = unit_length(text, i)
        if ulen == 2:
            out.append((text[i:i + 2], False))  # tate-chu-yoko: never rotated
            i += 2
        else:
            out.append((text[i], is_rotated(text[i])))
            i += 1
    return out


# Letters rotate, one cell each.
assert cells("ABCabcd") == [(c, True) for c in "ABCabcd"]
# Digit pairs are tate-chu-yoko; the run aligns from its head.
assert cells("2025") == [("20", False), ("25", False)]
assert cells("123") == [("12", False), ("3", False)]
assert cells("7") == [("7", False)]
# !? pairs share a cell.
assert cells("!?") == [("!?", False)]
assert cells("!") == [("!", False)]
# A letter next to digits does not pair with them.
assert cells("A1") == [("A", True), ("1", False)]
assert cells("v2") == [("v", True), ("2", False)]
# Brackets keep rotating, as before.
assert cells("（あ）") == [("（", True), ("あ", False), ("）", True)]
# Mixed sentence.
assert cells("第3話ABC") == [
    ("第", False), ("3", False), ("話", False),
    ("A", True), ("B", True), ("C", True),
]

print("vertical_halfwidth_test: OK")
