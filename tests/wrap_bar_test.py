#!/usr/bin/env python3
"""Mirror of WrapBar's line-breaking (spec item 182).

Children are (natural_width, flex, margin_total). A child is
measured at its natural width capped at the bar's available
width; children are placed left to right and wrap when the
next one does not fit; afterwards a flex child on a line
stretches by that line's leftover. The old LinearLayout gave
the title only (avail - sum of button widths), which is the
crush this item removes.
"""


def wrap(children, avail):
    lines = []
    line = []
    line_w = 0
    for (nat, flex, margin) in children:
        w = min(nat, avail)
        need = margin + w
        if line and line_w + need > avail:
            lines.append(line)
            line = []
            line_w = 0
        line.append([w, flex, margin])
        line_w += need
    if line:
        lines.append(line)
    out = []
    for line in lines:
        used = sum(margin + w for (w, flex, margin) in line)
        leftover = max(0, avail - used)
        flexes = [c for c in line if c[1]]
        if flexes and leftover > 0:
            share = leftover // len(flexes)
            for c in flexes:
                c[0] += share
        out.append([(w, flex) for (w, flex, margin) in line])
    return out


def old_linear_title_width(children, avail):
    buttons = sum(nat for (nat, flex, _m) in children if not flex)
    return max(0, avail - buttons)


PHONE = 360   # razr-class width in dp
WIDE = 536    # Bigme-class width in dp

# Meshtastic header: two-line title (flex), five buttons.
mesh = [(134, True, 0), (64, False, 0), (64, False, 0),
        (96, False, 0), (64, False, 0), (64, False, 0)]
lines = wrap(mesh, PHONE)
assert old_linear_title_width(mesh, PHONE) == 8, "old layout crushes to 8dp"
assert lines[0][0][0] >= 134, "title keeps at least its natural width"
assert all(sum(w for (w, _f) in line) <= PHONE for line in lines)
assert sum(len(line) for line in lines) == 6, "no child is lost"
lines = wrap(mesh, WIDE)
assert len(lines) == 1, "wide screen stays one line, as before"
assert lines[0][0][0] == WIDE - (64 + 64 + 96 + 64 + 64), "title fills leftover"

# Diary header: 7-char title (flex), four buttons.
diary = [(174, True, 0), (48, False, 0), (80, False, 0),
         (48, False, 0), (64, False, 0)]
lines = wrap(diary, PHONE)
assert lines[0][0][0] >= 174
assert all(sum(w for (w, _f) in line) <= PHONE for line in lines)
assert len(wrap(diary, WIDE)) == 1

# Biblio filter chips: no flex; the row must wrap, not clip.
chips = [(101, False, 8), (70, False, 8), (70, False, 8),
         (70, False, 8), (70, False, 8)]
lines = wrap(chips, PHONE)
assert len(lines) >= 2, "chips wrap instead of running off the edge"
assert all(sum(w + 8 for (w, _f) in line) <= PHONE for line in lines)
assert len(wrap(chips, WIDE)) == 1

# A title wider than the bar is capped, never negative.
lines = wrap([(900, True, 0), (64, False, 0)], PHONE)
assert lines[0][0][0] == PHONE

print("wrap_bar_test: all assertions passed")
