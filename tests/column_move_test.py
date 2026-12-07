#!/usr/bin/env python3
"""Mirror of the item-154 adjacent-column caret movement
(VerticalEditorView.adjacentColumnTarget after the 0.3.68 fix),
built on the layout mirror in layout_lib.py.

Contract under test (from the user's premise: vertical writing
is horizontal writing rotated 90 degrees, so Left/Right are
COLUMN keys):
- Left (dir=+1) lands in the NEXT column at the same row;
  Right (dir=-1) in the PREVIOUS column at the same row.
- At the document's first/last column the result is None
  (the caret stays) — never a character move.
- A caret at a column's end (past its last row, or on the
  newline that ends it) lands at the adjacent column's end.
- Ruby bases (multi-char units) count as one row.
- On a windowed layout the lookup extends the typesetting
  first, so a caret in the last built column still moves.
"""
import sys
sys.path.insert(0, "tests")
from layout_lib import layout2, unit_length  # noqa: E402


def units_of(t, col):
    """Split a column's char list into units (contiguous runs
    whose lengths come from unit_length), as the Kotlin layout
    builds them."""
    units = []
    k = 0
    while k < len(col):
        ulen = unit_length(t, col[k])
        units.append(col[k:k + ulen])
        k += ulen
    return units


class Layout:
    def __init__(self, t, max_chars, window=None):
        cols, starts, _, stopped = layout2(t, max_chars, 0, None, window)
        self.t = t
        self.max_chars = max_chars
        self.cols = cols
        self.starts = starts
        self.units = [units_of(t, c) for c in cols]
        self.complete = stopped is None
        self.frontier = stopped if stopped is not None else len(t)

    def extend(self):
        c2, s2, _, stopped = layout2(
            self.t, self.max_chars, self.frontier, None,
            # Kotlin extends by one more window segment; the exact
            # budget only matters in that progress is made.
            10 ** 9)
        self.cols += c2
        self.starts += s2
        self.units += [units_of(self.t, c) for c in c2]
        self.complete = stopped is None
        self.frontier = stopped if stopped is not None else len(self.t)

    def ensure_through(self, pos):
        guard = 0
        while not self.complete and self.frontier <= pos and guard < 100000:
            before = self.frontier
            self.extend()
            if self.frontier == before:
                break
            guard += 1


def column_index_of(lay, pos):
    for ci in range(len(lay.cols)):
        st = lay.starts[ci] if ci < len(lay.starts) else 0
        en = st + len(lay.cols[ci])
        if st <= pos <= en:
            return ci
    return -1


def adjacent_target(lay, active, dir_):
    """The 0.3.68 Kotlin logic, step for step."""
    lay.ensure_through(active)
    col_idx = -1
    for ci, col in enumerate(lay.cols):
        if active in col:
            col_idx = ci
            break
    at_end = False
    if col_idx >= 0:
        units = lay.units[col_idx]
        row = -1
        for ri, u in enumerate(units):
            if active in u:
                row = ri
                break
        if row < 0:
            row = len(units) - 1
            at_end = True
    else:
        col_idx = column_index_of(lay, active)
        if col_idx < 0:
            return None
        row = len(lay.units[col_idx])
        at_end = True
    if dir_ > 0 and col_idx == len(lay.cols) - 1 and not lay.complete:
        lay.ensure_through(lay.frontier)
        if col_idx == len(lay.cols) - 1 and not lay.complete:
            return None
    target_idx = col_idx + dir_
    if target_idx < 0 or target_idx >= len(lay.cols) or not lay.cols[target_idx]:
        return None
    target_units = lay.units[target_idx]
    if not target_units:
        return None
    target = target_units[min(row, len(target_units) - 1)]
    return target[-1] + 1 if at_end else target[0]


FAILS = []


def check(name, got, want):
    if got != want:
        FAILS.append(f"{name}: got {got}, want {want}")
        print(f"FAIL {name}: got {got}, want {want}")
    else:
        print(f"ok   {name}")


# Plain text, 4 chars per column: columns are [0-3] [4-7] [8-11].
T = "あいうえおかきくけこさし"
lay = Layout(T, 4)
check("cols", [len(c) for c in lay.cols], [4, 4, 4])
# Caret before char 5 (column 1, row 1): Left -> column 2 row 1 = 9.
check("mid LEFT", adjacent_target(lay, 5, +1), 9)
# And Right returns to 5.
check("mid RIGHT back", adjacent_target(lay, 9, -1), 5)
# Caret at the very start: Right has no previous column -> stay.
check("first col RIGHT", adjacent_target(lay, 0, -1), None)
# Caret in the last column: Left has no next column -> stay.
check("last col LEFT", adjacent_target(lay, 10, +1), None)
# Caret at a column's end (position 4 = end of column 0 / start
# of column 1 in char terms): the char-list attribution puts it
# in column 1 row 0, so Left -> column 2 row 0 = 8.
check("boundary LEFT", adjacent_target(lay, 4, +1), 8)
# Caret at the document end (12): end of last column; Right ->
# previous column's end = 8.
check("doc end RIGHT", adjacent_target(lay, 12, -1), 8)

# Newlines: each line is a column. "あい\nうえ\nおか": the newline
# chars belong to no column's char list.
T2 = "あい\nうえ\nおか"
lay2 = Layout(T2, 10)
check("nl cols", [len(c) for c in lay2.cols], [2, 2, 2])
# Caret on the newline (position 2): end of column 0 -> Left
# lands at column 1's end = position 5 (the second newline).
check("newline LEFT", adjacent_target(lay2, 2, +1), 5)
# Caret at column 1 start (3): Right -> column 0 start = 0.
check("nl start RIGHT", adjacent_target(lay2, 3, -1), 0)

# Ruby: ｜漢字《かんじ》 is one unit of 7 chars (base 2 + notation).
# Text: あ + ruby + い + う..., 3 rows per column.
T3 = "あ｜漢字《かんじ》いうえおかき"
lay3 = Layout(T3, 3)
# Column 0 rows: あ(0), ruby(1..7), い(8). Caret before the ruby
# unit (1): Left -> next column's row 1 = char 10 (え? no—) the
# unit at row 1 of column 1.
c1 = lay3.cols[1]
u1 = units_of(T3, c1)
check("ruby LEFT", adjacent_target(lay3, 1, +1), u1[1][0])
check("ruby RIGHT back", adjacent_target(lay3, u1[1][0], -1), 1)

# Windowed layout: window of 2 columns over 4 columns of text.
# Caret in the last BUILT column (1) must still move Left after
# the layout extends.
lay4 = Layout(T, 4, window=2)
check("window cols before", len(lay4.cols), 2)
check("window LEFT extends", adjacent_target(lay4, 5, +1), 9)
check("window cols after", len(lay4.cols) >= 3, True)

print("FAILURES:", len(FAILS))
sys.exit(1 if FAILS else 0)
