# Equivalence test: localised re-typesetting (layoutFrom + resync splice)
# vs a full typeset, ported line-for-line from VerticalEditorView.kt.
import random, sys

NO_START = set("、。，．！？：；）」』】〉》ー…‥っゃゅょぁぃぅぇぉッャュョァィゥェォ・")
NO_END = set("（「『【〈《")
DIGITS = set("0123456789")

def unit_length(t, i):
    if i + 1 >= len(t): return 1
    ch, nx = t[i], t[i+1]
    if ch in DIGITS and nx in DIGITS:
        run = 0; j = i - 1
        while j >= 0 and t[j] in DIGITS:
            run += 1; j -= 1
        return 2 if run % 2 == 0 else 1
    if (ch in "!?") and (nx in "!?"): return 2
    return 1

def run_crosses(a, b):
    return (a in DIGITS and b in DIGITS) or ((a in "!?") and (b in "!?"))

def layout(t, max_chars, frm=0, resync_at=None):
    cols, starts = [], []
    col, units = [], []
    col_start = frm
    i = frm
    n = len(t)
    resync_index = None
    def close_column():
        nonlocal col, units
        cols.append(col); starts.append(col_start)
        col, units = [], []
    while i < n:
        if resync_at is not None and i > frm and not col and not units:
            resync_index = resync_at(i)
            if resync_index is not None: break
        ch = t[i]
        if ch == '\n':
            close_column(); i += 1; col_start = i; continue
        if len(units) >= max_chars:
            if unit_length(t, i) == 1 and ch in NO_START:
                col.append(i); units.append([i]); i += 1
                close_column(); col_start = i; continue
            if col and t[col[-1]] in NO_END:
                moved = units.pop()
                for _ in moved: col.pop()
                close_column()
                col = list(moved); units = [moved]
                col_start = moved[0]; continue
            close_column(); col_start = i; continue
        ulen = unit_length(t, i)
        unit = list(range(i, i + ulen))
        col.extend(unit); units.append(unit)
        i += ulen
    if resync_index is None: close_column()
    return cols, starts, resync_index

def full(t, max_chars):
    cols, starts, _ = layout(t, max_chars)
    return cols, starts

def incremental(old, new, frm, removed, inserted_len, max_chars):
    old_cols, old_starts = full(old, max_chars)
    delta = len(new) - len(old)
    assert delta == inserted_len - removed, "delta mismatch"
    restart_idx = 0
    for idx, s in enumerate(old_starts):
        if s <= frm: restart_idx = idx
    # One column further back: a column's closing decision reads
    # one character past its end (hanging punctuation), so the
    # column BEFORE the one holding the edit can also change.
    restart_idx = max(0, restart_idx - 1)
    restart_start = old_starts[restart_idx]
    old_start_set = {s: i for i, s in enumerate(old_starts)}
    edit_old_end = frm + removed
    def resync_at(pos):
        old_pos = pos - delta
        if old_pos < edit_old_end: return None
        if 0 < pos < len(new) and run_crosses(new[pos-1], new[pos]): return None
        return old_start_set.get(old_pos)
    seg_cols, seg_starts, resync_idx = layout(new, max_chars, restart_start, resync_at)
    cols = old_cols[:restart_idx] + seg_cols
    starts = old_starts[:restart_idx] + seg_starts
    if resync_idx is not None:
        for k in range(resync_idx, len(old_cols)):
            cols.append([c + delta for c in old_cols[k]])
            starts.append(old_starts[k] + delta)
    return cols, starts


# ---- Windowed layout (A3): layout with a per-call column limit,
# extension from the frontier, and incremental edits on a partial
# layout. Mirrors the design ported to VerticalEditorView.

def layout2(t, max_chars, frm=0, resync_at=None, limit=None):
    cols, starts = [], []
    col, units = [], []
    col_start = frm
    i = frm
    n = len(t)
    resync_index = None
    stopped_at = None
    def close_column():
        nonlocal col, units
        cols.append(col); starts.append(col_start)
        col, units = [], []
    while i < n:
        if i > frm and not col and not units:
            if resync_at is not None:
                resync_index = resync_at(i)
                if resync_index is not None: break
            if limit is not None and len(cols) >= limit:
                stopped_at = i
                break
        ch = t[i]
        if ch == '\n':
            close_column(); i += 1; col_start = i; continue
        if len(units) >= max_chars:
            if unit_length(t, i) == 1 and ch in NO_START:
                col.append(i); units.append([i]); i += 1
                close_column(); col_start = i; continue
            if col and t[col[-1]] in NO_END:
                moved = units.pop()
                for _ in moved: col.pop()
                close_column()
                col = list(moved); units = [moved]
                col_start = moved[0]; continue
            close_column(); col_start = i; continue
        ulen = unit_length(t, i)
        unit = list(range(i, i + ulen))
        col.extend(unit); units.append(unit)
        i += ulen
    if resync_index is None and stopped_at is None: close_column()
    return cols, starts, resync_index, stopped_at

def windowed(t, max_chars, window):
    cols, starts, _, stopped = layout2(t, max_chars, 0, None, window)
    complete = stopped is None
    frontier = stopped if stopped is not None else len(t)
    return cols, starts, complete, frontier

def extend(t, max_chars, cols, starts, frontier, window):
    c2, s2, _, stopped = layout2(t, max_chars, frontier, None, window)
    return (cols + c2, starts + s2, stopped is None,
            stopped if stopped is not None else len(t))

def incremental2(old, new, frm, removed, inserted_len, max_chars,
                 old_cols, old_starts, old_complete, old_frontier):
    delta = len(new) - len(old)
    assert delta == inserted_len - removed
    restart_idx = 0
    for idx, s in enumerate(old_starts):
        if s <= frm: restart_idx = idx
    restart_idx = max(0, restart_idx - 1)
    restart_start = old_starts[restart_idx]
    old_start_set = {s: i for i, s in enumerate(old_starts)}
    edit_old_end = frm + removed
    def resync_at(pos):
        old_pos = pos - delta
        if old_pos < edit_old_end: return None
        if 0 < pos < len(new) and run_crosses(new[pos-1], new[pos]): return None
        return old_start_set.get(old_pos)
    limit = len(old_starts) + 4
    seg_cols, seg_starts, resync_idx, stopped = layout2(
        new, max_chars, restart_start, resync_at, limit)
    cols = old_cols[:restart_idx] + seg_cols
    starts = old_starts[:restart_idx] + seg_starts
    if resync_idx is not None:
        for k in range(resync_idx, len(old_cols)):
            cols.append([c + delta for c in old_cols[k]])
            starts.append(old_starts[k] + delta)
        complete = old_complete
        frontier = len(new) if complete else old_frontier + delta
    elif stopped is not None:
        complete, frontier = False, stopped
    else:
        complete, frontier = True, len(new)
    return cols, starts, complete, frontier
