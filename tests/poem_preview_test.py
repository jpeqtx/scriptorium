#!/usr/bin/env python3
"""Reference battery for the poem appreciation view
(PoemPreviewActivity's PoemView mirrors this), spec
items 101/102.

The display area is slightly smaller than the band
(0.88 x 0.86, centred). Tanka phrases are grouped into
columns by the poem's own assignment (default: first
phrase / rest of the 上の句 / 下の句）, heads staggered
by half a cell per column in portrait unless the poem
aligns them; the author is a 0.5 column bottom-aligned
inside the area. Haiku/senryu phrases stand top /
centre / bottom across the area; the author is a
solved 0.5 column inside the area (item 133 — it
used to sit at a fixed position at the band's left
edge and collided with the last phrase column).
"""
import sys

ADV0 = 1.08
# Export (saved image): the original constants.
ADV_MAX, PITCH0, PITCH_MAX = 1.25, 1.5, 1.9
CAP_H, CAP_W = 0.20, 0.30
# On screen (item 160): the group fills the display —
# tighter pitch assumption, wider pour caps, higher
# size caps. The saved image keeps the export values.
ADV_MAX_S, PITCH0_S, PITCH_MAX_S = 1.9, 1.35, 2.4
CAP_H_S, CAP_W_S = 0.30, 0.45


def default_cols(split, count):
    raw = []
    for i in range(count):
        if i == 0:
            raw.append(0)
        elif i < split:
            raw.append(1)
        else:
            raw.append(2)
    used = sorted(set(raw))
    return [used.index(v) for v in raw]


def solve(aw, ah, band_w, band_h, cols, screen=False):
    """cols: (cells, scale, head_cells, placement).
    Returns (size, adv, pitch_px, block_w)."""
    if screen:
        adv_max, pitch0, pitch_max = ADV_MAX_S, PITCH0_S, PITCH_MAX_S
        cap_h, cap_w = CAP_H_S, CAP_W_S
    else:
        adv_max, pitch0, pitch_max = ADV_MAX, PITCH0, PITCH_MAX
        cap_h, cap_w = CAP_H, CAP_W
    n = len(cols)
    rows = 0.0
    for cells, scale, head, placement in cols:
        if placement in (1, 2):
            extent = cells * scale
        else:
            extent = head + cells * scale
        rows = max(rows, extent)
    size = min(
        (ah * 0.98) / (rows * ADV0) if rows > 0 else ah,
        (aw * 0.98) / ((n - 1) * pitch0 + 1.0) if n > 1 else aw,
        band_h * cap_h,
        band_w * cap_w,
    )
    if size <= 0:
        size = 1.0
    adv = ADV0
    if rows > 0:
        adv = max(ADV0, min(adv_max, (ah * 0.98) / (rows * size)))
    pitch_f = pitch0
    if n > 1:
        pitch_f = max(pitch0, min(pitch_max, ((aw * 0.98) - size) / ((n - 1) * size)))
    block_w = ((n - 1) * pitch_f + 1.0) * size
    return size, adv, pitch_f * size, block_w


def tops(ah, a_top, size, adv, cols):
    out = []
    for cells, scale, head, placement in cols:
        col_h = cells * (size * scale) * adv
        if placement == 1:
            out.append(a_top + (ah - col_h) / 2)
        elif placement == 2:
            out.append(a_top + ah - col_h)
        else:
            out.append(a_top + head * adv * size)
    return out


def run():
    fails = 0

    def check(name, cond):
        nonlocal fails
        if not cond:
            fails += 1
            print("FAIL:", name)

    # defaultCols (PoemStore mirror)
    check("split3", default_cols(3, 5) == [0, 1, 1, 2, 2])
    check("split1", default_cols(1, 5) == [0, 1, 1, 1, 1])
    check("split2", default_cols(2, 5) == [0, 1, 2, 2, 2])
    check("split4", default_cols(4, 5) == [0, 1, 1, 1, 2])

    # Tanka, B6 portrait band: phrases 5,7,5,7,7 grouped
    # [0,1,1,2,2] -> columns 5, 12, 14 + author 4.
    w, h = 571.0, 772.0
    aw, ah = w * 0.88, h * 0.86
    a_top = (h - ah) / 2
    cols = [
        (5, 1.0, 0.0, -1),
        (12, 1.0, 0.5, -1),
        (14, 1.0, 1.0, -1),
        (4, 0.5, 0.0, 2),
    ]
    size, adv, pitch, block_w = solve(aw, ah, w, h, cols)
    check("tanka size positive", size > 0)
    check("tanka block fits area width", block_w <= aw * 0.98 + size)
    ts = tops(ah, a_top, size, adv, cols)
    for (cells, scale, head, pl), top in zip(cols, ts):
        bottom = top + cells * size * scale * adv
        check("tanka column inside area", a_top - 0.01 <= top and bottom <= a_top + ah + 0.01)
    check("tanka author bottom = area bottom", abs(ts[3] + 4 * size * 0.5 * adv - (a_top + ah)) < 0.01)
    check("tanka stagger descends", ts[0] < ts[1] < ts[2])

    # On screen (item 160): the area nearly fills the
    # band, the size is at least the export size, the
    # block spans at least as wide, and every column
    # still fits inside the area.
    aw_s, ah_s = w * 0.97, h * 0.95
    a_top_s = (h - ah_s) / 2
    size_s, adv_s, pitch_s, block_w_s = solve(aw_s, ah_s, w, h, cols, screen=True)
    check("screen size >= export size", size_s >= size)
    check("screen block wider span", block_w_s >= block_w)
    check("screen block fits area width", block_w_s <= aw_s * 0.98 + size_s)
    ts_s = tops(ah_s, a_top_s, size_s, adv_s, cols)
    for (cells, scale, head, pl), top in zip(cols, ts_s):
        bottom = top + cells * size_s * scale * adv_s
        check("screen column inside area",
              a_top_s - 0.01 <= top and bottom <= a_top_s + ah_s + 0.01)

    # Aligned heads: all poem columns start at a_top.
    cols_aligned = [(c, s, 0.0, p) for (c, s, _, p) in cols]
    ts2 = tops(ah, a_top, size, adv, cols_aligned)
    check("aligned heads equal", ts2[0] == ts2[1] == ts2[2] == a_top)

    # Haiku: 5,7,5 top / centre / bottom.
    cols_h = [(5, 1.0, 0.0, 0), (7, 1.0, 0.0, 1), (5, 1.0, 0.0, 2)]
    size_h, adv_h, pitch_h, bw_h = solve(aw, ah, w, h, cols_h)
    ts_h = tops(ah, a_top, size_h, adv_h, cols_h)
    check("haiku first at top", abs(ts_h[0] - a_top) < 0.01)
    centre = ts_h[1] + 7 * size_h * adv_h / 2
    check("haiku middle centred", abs(centre - (a_top + ah / 2)) < 0.01)
    check("haiku last at bottom", abs(ts_h[2] + 5 * size_h * adv_h - (a_top + ah)) < 0.01)
    check("haiku block fits", bw_h <= aw * 0.98 + size_h)

    # Five single-phrase columns (max) + author fits.
    cols5 = [(7, 1.0, 0.5 * i, -1) for i in range(5)] + [(3, 0.5, 0.0, 2)]
    size5, adv5, pitch5, bw5 = solve(aw, ah, w, h, cols5)
    check("five columns fit width", bw5 <= aw * 0.98 + size5)
    ts5 = tops(ah, a_top, size5, adv5, cols5)
    for (cells, scale, head, pl), top in zip(cols5, ts5):
        bottom = top + cells * size5 * scale * adv5
        check("five-col inside area", bottom <= a_top + ah + 0.01)

    # Landscape band (sequence member): heads aligned.
    w2, h2 = 1098.0, 240.0
    aw2, ah2 = w2 * 0.88, h2 * 0.86
    size_l, adv_l, pitch_l, bw_l = solve(aw2, ah2, w2, h2, cols)
    check("landscape positive", size_l > 0 and bw_l <= aw2 * 0.98 + size_l)

    # Item 133 regression (the 2026-11-27 screenshot):
    # a haiku with an author on a tall phone band. The
    # author is now a solved column: inside the area,
    # bottom-aligned, and clear of the last phrase.
    w3, h3 = 874.0, 1900.0
    aw3, ah3 = w3 * 0.88, h3 * 0.86
    a_left3 = (w3 - aw3) / 2
    a_top3 = (h3 - ah3) / 2
    cols_b = [
        (3, 1.0, 0.0, 0),   # first phrase, top
        (5, 1.0, 0.0, 1),   # middle phrase, centre
        (3, 1.0, 0.0, 2),   # last phrase, bottom
        (4, 0.5, 0.0, 2),   # author, bottom
    ]
    size_b, adv_b, pitch_b, bw_b = solve(aw3, ah3, w3, h3, cols_b)
    ts_b = tops(ah3, a_top3, size_b, adv_b, cols_b)
    right0 = a_left3 + (aw3 + bw_b) / 2
    ranges = []
    for ci, ((cells, scale, head, pl), top) in enumerate(zip(cols_b, ts_b)):
        col_right = right0 - ci * pitch_b
        cell_left = col_right - size_b * scale
        bottom = top + cells * size_b * scale * adv_b
        ranges.append((cell_left, col_right))
        check("basho column inside area vertically",
              a_top3 - 0.01 <= top and bottom <= a_top3 + ah3 + 0.01)
    for i in range(len(ranges) - 1):
        check("basho columns do not overlap",
              ranges[i + 1][1] <= ranges[i][0] + 0.01)
    # The old fixed author position (band-left edge)
    # DID overlap the last phrase column at these
    # numbers — that was the bug. Recompute the old
    # scenario properly: three phrase columns only,
    # old spacing caps, author at the fixed position.
    g = globals()
    saved_caps = (g["ADV_MAX"], g["PITCH_MAX"])
    g["ADV_MAX"], g["PITCH_MAX"] = 1.45, 2.4
    size_o, adv_o, pitch_o, bw_o = solve(aw3, ah3, w3, h3, cols_b[:3])
    g["ADV_MAX"], g["PITCH_MAX"] = saved_caps
    right0_o = a_left3 + (aw3 + bw_o) / 2
    phrase2_right_o = right0_o - 2 * pitch_o
    phrase2_left_o = phrase2_right_o - size_o
    old_author_left = w3 * 0.035
    old_author_right = old_author_left + size_o * 0.8
    check("old author position overlapped (bug demo)",
          old_author_right > phrase2_left_o
          and old_author_left < phrase2_right_o)

    # Item 134: marker-driven columns (segments, all
    # from the top) plus the author column fit one
    # screen, on the phone band and the B6 band.
    seg_cols = [(3, 1.0, 0.0, -1), (5, 1.0, 0.0, -1),
                (2, 1.0, 0.0, -1), (6, 1.0, 0.0, -1),
                (4, 0.5, 0.0, 2)]
    for (bw, bh) in [(874.0, 1900.0), (1072.0, 1448.0)]:
        awx, ahx = bw * 0.88, bh * 0.86
        a_topx = (bh - ahx) / 2
        sx, ax, px, bwx = solve(awx, ahx, bw, bh, seg_cols)
        check("marked block fits width", bwx <= awx * 0.98 + sx)
        tsx = tops(ahx, a_topx, sx, ax, seg_cols)
        for (cells, scale, head, pl), top in zip(seg_cols, tsx):
            bottom = top + cells * sx * scale * ax
            check("marked column inside area",
                  a_topx - 0.01 <= top and bottom <= a_topx + ahx + 0.01)
    # Nine segments still fit (type just gets small).
    seg9 = [(4, 1.0, 0.0, -1)] * 9 + [(3, 0.5, 0.0, 2)]
    sx, ax, px, bwx = solve(aw3, ah3, w3, h3, seg9)
    check("nine segments fit width", bwx <= aw3 * 0.98 + sx)
    check("nine segments positive size", sx > 0)

    print("poem_preview_test:", "OK" if fails == 0 else f"{fails} FAILURES")
    return fails


if __name__ == "__main__":
    sys.exit(1 if run() else 0)
