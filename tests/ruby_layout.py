# -*- coding: utf-8 -*-
"""
Layout battery for ruby in the vertical editor (spec item 69).

layout_h is layout_lib.layout2 (the windowed layout) plus two
rules, which the Kotlin port follows exactly:
  1. Hidden characters (ruby notation and ruby text) are
     skipped at the top of the loop: they take no row, form
     no unit, and never trigger kinsoku.
  2. A column's recorded start is always its first VISIBLE
     character: col_start assignments go through
     next_visible().

Properties checked:
  A. The visible columns of a ruby text equal the columns of
     the same text with the notation removed (indices mapped
     back) — ruby never disturbs the base typesetting.
  B. Windowed layout + extension == full layout.
  C. Localised re-layout after an edit == full layout.
"""
import random
from layout_lib import NO_START, NO_END, unit_length, run_crosses
from ruby_parse import parse, hidden


def layout_h(t, hidden_set, max_chars, frm=0, resync_at=None, limit=None):
    def next_visible(i):
        while i < len(t) and i in hidden_set:
            i += 1
        return i

    cols, starts = [], []
    col, units = [], []
    col_start = frm
    i = frm
    n = len(t)
    resync_index = None
    stopped_at = None

    def close_column():
        nonlocal col, units
        cols.append(col)
        starts.append(col_start)
        col, units = [], []

    while i < n:
        if i in hidden_set:
            i += 1
            continue
        if i > frm and not col and not units:
            if resync_at is not None:
                resync_index = resync_at(i)
                if resync_index is not None:
                    break
            if limit is not None and len(cols) >= limit:
                stopped_at = i
                break
        ch = t[i]
        if ch == "\n":
            close_column()
            i += 1
            col_start = next_visible(i)
            continue
        if len(units) >= max_chars:
            if unit_length(t, i) == 1 and ch in NO_START:
                col.append(i)
                units.append([i])
                i += 1
                close_column()
                col_start = next_visible(i)
                continue
            if col and t[col[-1]] in NO_END:
                moved = units.pop()
                for _ in moved:
                    col.pop()
                close_column()
                col = list(moved)
                units = [moved]
                col_start = moved[0]
                continue
            close_column()
            col_start = next_visible(i)
            continue
        ulen = unit_length(t, i)
        unit = list(range(i, i + ulen))
        col.extend(unit)
        units.append(unit)
        i += ulen
    if resync_index is None and stopped_at is None:
        close_column()
    return cols, starts, resync_index, stopped_at


def full_h(t, max_chars):
    h = hidden(t)
    cols, starts, _, _ = layout_h(t, h, max_chars)
    return cols, starts


def visible_text(t):
    h = hidden(t)
    keep = [i for i in range(len(t)) if i not in h]
    return "".join(t[i] for i in keep), keep


def windowed_h(t, max_chars, window):
    h = hidden(t)
    cols, starts, _, stopped = layout_h(t, h, max_chars, 0, None, window)
    return cols, starts, stopped is None, stopped if stopped is not None else len(t)


def extend_h(t, max_chars, cols, starts, frontier, window):
    h = hidden(t)
    c2, s2, _, stopped = layout_h(t, h, max_chars, frontier, None, window)
    return (cols + c2, starts + s2, stopped is None,
            stopped if stopped is not None else len(t))


def incremental_h(old, new, frm, removed, inserted_len, max_chars,
                  old_cols, old_starts):
    delta = len(new) - len(old)
    assert delta == inserted_len - removed
    restart_idx = 0
    for idx, s in enumerate(old_starts):
        if s <= frm:
            restart_idx = idx
    restart_idx = max(0, restart_idx - 1)
    restart_start = old_starts[restart_idx]
    old_start_set = {s: i for i, s in enumerate(old_starts)}
    edit_old_end = frm + removed

    def resync_at(pos):
        old_pos = pos - delta
        if old_pos < edit_old_end:
            return None
        if 0 < pos < len(new) and run_crosses(new[pos - 1], new[pos]):
            return None
        return old_start_set.get(old_pos)

    h = hidden(new)
    limit = len(old_starts) + 4
    seg_cols, seg_starts, resync_idx, stopped = layout_h(
        new, h, max_chars, restart_start, resync_at, limit)
    cols = old_cols[:restart_idx] + seg_cols
    starts = old_starts[:restart_idx] + seg_starts
    if resync_idx is not None:
        for k in range(resync_idx, len(old_cols)):
            cols.append([c + delta for c in old_cols[k]])
            starts.append(old_starts[k] + delta)
    return cols, starts


# ---------------- corpus ----------------

TEXTS = [
    "｜漢字《かんじ》を読む練習をする。",
    "漢字《かんじ》と｜日本《にほん》の文。",
    "｜東京《とうきょう》は日本の首都であり、多くの人が住んでいる。",
    "短い文。｜山《やま》、｜川《かわ》。",
    "ルビのない普通の文章がここにあります。",
    "｜複雑《ふくざつ》な｜事情《じじょう》があった。誰も知らない。",
    "彼は「｜不可能《ふかのう》だ」と言った。本当にそうだろうか。",
    "a｜b《x》c",
    "｜漢字《かんじ》",
    "行の途中から｜始《はじ》まる文章、続きは次の行へ行く。",
    "長い長い文章の中に｜埋《う》め込まれたルビがある場合の組版を確認する。",
]

random.seed(42)
WORDS = ["漢字", "日本", "東京", "文章", "練習", "山", "川", "電車", "学校", "先生"]
READINGS = ["かんじ", "にほん", "とうきょう", "ぶんしょう", "れんしゅう", "やま", "かわ", "でんしゃ", "がっこう", "せんせい"]
FILLER = list("あいうえおかきくけこさしすせそたちつてと、。")
for _ in range(60):
    parts = []
    for _ in range(random.randint(3, 14)):
        r = random.random()
        if r < 0.35:
            w, rd = random.choice(list(zip(WORDS, READINGS)))
            parts.append(("｜" if random.random() < 0.5 else "") + w + "《" + rd + "》")
        else:
            parts.append("".join(random.choice(FILLER) for _ in range(random.randint(1, 8))))
    TEXTS.append("".join(parts))

for t in TEXTS:
    for mc in (3, 5, 8, 13, 30):
        cols, starts = full_h(t, mc)
        h = hidden(t)
        # hidden chars never appear in any column
        for c in cols:
            for idx in c:
                assert idx not in h, (t, mc, idx)
        # A: visible equivalence
        vtext, keep = visible_text(t)
        from layout_lib import layout2
        vcols, _, _, _ = layout2(vtext, mc)
        mapped = [[keep[i] for i in c] for c in vcols]
        # trailing empty columns may differ in count only
        a = [c for c in cols if c]
        b = [c for c in mapped if c]
        assert a == b, (t, mc, a, b)
        # B: windowed + extend == full
        wc, ws, complete, frontier = windowed_h(t, mc, 3)
        while not complete:
            wc, ws, complete, frontier = extend_h(t, mc, wc, ws, frontier, 3)
        assert wc == cols and ws == starts, (t, mc, "windowed")
        # C: incremental edits == full
        for _ in range(6):
            pos = random.randint(0, len(t))
            ins = random.choice(["", "あ", "｜川《かわ》", "漢", "、《", "\n"])
            new = t[:pos] + ins + t[pos:]
            nc, ns = full_h(new, mc)
            ic, is_ = incremental_h(t, new, pos, 0, len(ins), mc, cols, starts)
            assert ic == nc and is_ == ns, (t, mc, pos, ins, "incremental")

print("ruby_layout: ALL PASS")
