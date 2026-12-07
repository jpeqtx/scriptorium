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

ALPHABET = list("あいうえおかきくけこさしすせそ") + list("0123456789") + \
    ["、", "。", "「", "」", "（", "）", "っ", "ゃ", "ー", "！", "？", "!", "?",
     "\n", "A", "B", "・", "…", "『", "』"]

def rand_text(rng, n):
    return "".join(rng.choice(ALPHABET) for _ in range(n))

def main():
    rng = random.Random(20261125)
    cases = 0
    for trial in range(4000):
        max_chars = rng.randint(3, 12)
        old = rand_text(rng, rng.randint(0, 120))
        # random edit
        op = rng.choice(["ins", "del", "rep"])
        pos = rng.randint(0, len(old))
        if op == "ins":
            ins = rand_text(rng, rng.randint(1, 8))
            new = old[:pos] + ins + old[pos:]
            frm, removed, ilen = pos, 0, len(ins)
        elif op == "del" and old:
            ln = rng.randint(1, min(8, len(old) - pos)) if pos < len(old) else 0
            if ln == 0: continue
            new = old[:pos] + old[pos+ln:]
            frm, removed, ilen = pos, ln, 0
        else:
            if pos >= len(old): continue
            ln = rng.randint(1, min(6, len(old) - pos))
            ins = rand_text(rng, rng.randint(0, 6))
            new = old[:pos] + ins + old[pos+ln:]
            frm, removed, ilen = pos, ln, len(ins)
        fc, fs = full(new, max_chars)
        ic, ist = incremental(old, new, frm, removed, ilen, max_chars)
        cases += 1
        if fc != ic or fs != ist:
            print("MISMATCH trial", trial, "max_chars", max_chars)
            print("old:", repr(old))
            print("new:", repr(new))
            print("edit: from", frm, "removed", removed, "ins", ilen)
            print("full starts:", fs)
            print("incr starts:", ist)
            for a, b in zip(fc, ic):
                if a != b: print("first differing col: full", a, "incr", b); break
            print("full cols:", len(fc), "incr cols:", len(ic))
            return 1
    print(f"OK: {cases} random edit cases, incremental == full in all")
    return 0

sys.exit(main())
