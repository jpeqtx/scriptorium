# Mirror of the scenario band label rule (item 165):
# VerticalEditorView.bandLabelFor in the app. The band
# over a column shows the label of the first dialogue,
# character or scene line that STARTS inside the
# column — the speaker name for dialogue, the name
# for a character line, the scene text for a scene
# heading — truncated to the band's capacity. A
# column where no such line starts stays blank.
# Classification is scenario_mode.py's, imported (its
# own battery runs first and must pass).

import scenario_mode as sm


def band_line(text, start, end, capacity=5):
    """(line start, label) or None — mirrors bandLineFor."""
    if start >= end or start >= len(text):
        return None
    ls = start if (start == 0 or text[start - 1] == "\n") else -1
    scan = start
    while True:
        if ls < 0:
            q = scan
            while q < end and q < len(text) and text[q] != "\n":
                q += 1
            if q >= end or q >= len(text):
                return None
            ls = q + 1
            if ls >= end:
                return None
            scan = ls
        le = ls
        while le < len(text) and text[le] != "\n":
            le += 1
        line = text[ls:le]
        el = sm.classify(line)
        label = None
        if el == sm.DIALOGUE:
            label = sm.core_of(line)[1]
        elif el in (sm.CHARACTER, sm.SCENE):
            label = sm.core_of(line)[0]
        if label:
            return (ls, label[:capacity])
        scan = le
        ls = -1


def band_label(text, start, end, capacity=5):
    r = band_line(text, start, end, capacity)
    return r[1] if r else None


def governing_column(text, column_starts, first, last, caret):
    """Mirror of governingBandColumn (item 166)."""
    gov = None
    for ci in range(first, last):
        if ci >= len(column_starts):
            break
        start = column_starts[ci]
        if start > caret:
            break
        end = column_starts[ci + 1] if ci + 1 < len(column_starts) else len(text)
        line = band_line(text, start, end)
        if line and line[0] <= caret:
            gov = ci
    return gov


fails = 0


def check(name, got, want):
    global fails
    ok = got == want
    print(("OK  " if ok else "FAIL") + f" {name}: got {got!r} want {want!r}")
    if not ok:
        fails += 1


text = "○自宅・夜\n母「ただいま」\nジョバンニ「ああ」\n"
# Column = exactly the scene line.
check("scene column", band_label(text, 0, 5), "自宅・夜")
# Column = exactly the first dialogue line (starts at 6).
check("dialogue column", band_label(text, 6, 13), "母")
# Column starting mid-dialogue (a continuation):
# no line starts inside it.
check("continuation column", band_label(text, 8, 12), None)
# Column where an action line starts first and a
# dialogue line starts later: the dialogue wins.
text2 = "二人は黙って歩いていた。やがて、駅に着いた。\n佐藤「はい」\n"
check(
    "action then dialogue",
    band_label(text2, 0, len(text2)),
    "佐藤",
)
# A bare character line lends its name.
text3 = "母\n「ただいま」\n"
check("character line", band_label(text3, 0, 2), "母")
# Long scene text truncates to the capacity.
text4 = "○会議室・昼・大勢の人々\n"
check("scene truncated", band_label(text4, 0, len(text4)), "会議室・昼")
# A column of pure action stays blank.
text5 = "二人は黙って歩いていた。やがて、駅に着いた。\n"
check("action only", band_label(text5, 0, len(text5)), None)

# --- The caret-sync governing column (item 166). ---
gtext = (
    "○自宅・夜\n"
    "母「ただいま」\n"
    "二人は黙って歩いていた。やがて、駅に着いた。\n"
    "佐藤「はい」\n"
)
starts = [0, 6, 14, 20, 36]
# Caret inside the mother's dialogue: her column governs.
check("gov in dialogue", governing_column(gtext, starts, 0, 5, 10), 1)
# Caret in the action columns after it: the dialogue
# label still governs (the last labelled line above).
check("gov across action", governing_column(gtext, starts, 0, 5, 30), 1)
# Caret inside Sato's dialogue: his column takes over.
check("gov next speaker", governing_column(gtext, starts, 0, 5, 40), 4)
# Scrolled so the governing label is off-screen:
# nothing is highlighted.
check("gov off-screen", governing_column(gtext, starts, 2, 5, 30), None)

print("fails:", fails)
