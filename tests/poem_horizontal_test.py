# Mirror of PoemView.drawBlockHorizontal (spec item 117).
# Char width is modelled as 1.0 * textSize (CJK fullwidth),
# which is what measureText returns for the bundled CJK
# fonts to within a few percent; the point of the test is
# the grouping and the fit, not the exact pixels.

def lines_of(kind, phrases, cols, author):
    lines = []
    if kind == "短歌":
        for col in sorted(set(cols)):
            s = "".join(ph for pi, ph in enumerate(phrases)
                        if (cols[pi] if pi < len(cols) else 0) == col)
            if s:
                lines.append((s, 1.0))
    else:
        for ph in phrases:
            lines.append((ph, 1.0))
    if author:
        lines.append((author, 0.5))
    return lines


def solve(w, h, lines):
    aw, ah = w * 0.88, h * 0.86
    max_w = max(len(t) * 100.0 * s for t, s in lines)
    height_units = sum(s for _, s in lines)
    size = min(aw * 100.0 / max_w, ah / (1.55 * height_units),
               h * 0.20, w * 0.30)
    block_w = max(len(t) * size * s for t, s in lines)
    total_h = size * 1.55 * height_units
    return size, block_w, total_h, aw, ah


def check(name, kind, phrases, cols, author, w=1072, h=1448):
    lines = lines_of(kind, phrases, cols, author)
    size, block_w, total_h, aw, ah = solve(w, h, lines)
    assert size > 0, name
    assert block_w <= aw + 0.01, (name, block_w, aw)
    assert total_h <= ah + 0.01, (name, total_h, ah)
    return lines


# Tanka, default columns (phrase 1 / rest of kami / shimo):
# three lines, phrases joined within a group.
lines = check("tanka-default", "短歌",
              ["あきのたの", "かりほのいほの", "とまをあらみ",
               "わがころもでは", "つゆにぬれつつ"],
              [0, 1, 1, 2, 2], "在原業平")
assert [t for t, _ in lines] == [
    "あきのたの", "かりほのいほのとまをあらみ",
    "わがころもではつゆにぬれつつ", "在原業平"], lines

# Tanka, one phrase per column: five lines.
lines = check("tanka-5col", "短歌",
              ["あ", "い", "う", "え", "お"], [0, 1, 2, 3, 4], "")
assert len(lines) == 5

# Haiku: one phrase per line, author last and smaller.
lines = check("haiku", "俳句",
              ["ふるいけや", "かわずとびこむ", "みずのおと"], [], "松尾芭蕉")
assert [t for t, _ in lines] == [
    "ふるいけや", "かわずとびこむ", "みずのおと", "松尾芭蕉"]
assert lines[-1][1] == 0.5

# A long tanka on the phone (narrow) still fits.
check("tanka-phone", "短歌",
      ["あきのたのかりほのいほのとまをあらみ", "わがころもでは",
       "つゆにぬれつつ", "はるのよの", "ゆめばかりなる"],
      [0, 1, 1, 2, 2], "作者", w=1080, h=2400)

# Landscape band (sequence view, half height) still fits.
check("haiku-landscape", "川柳", ["あ", "い", "う"], [], "作者",
      w=1448, h=724)

print("poem_horizontal_test: all OK")


# --- item 134: marker-driven (free-form) lines ---
def split_segments(s):
    out, cur, i = [], [], 0
    while i < len(s):
        if s[i] == "／":
            if i + 1 < len(s) and s[i + 1] == "／":
                cur.append("／")
                i += 2
                continue
            out.append("".join(cur))
            cur = []
            i += 1
            continue
        cur.append(s[i])
        i += 1
    out.append("".join(cur))
    return [x for x in out if x]


def lines_of_marked(phrases, author):
    lines = []
    for ph in phrases:
        for seg in split_segments(ph):
            lines.append((seg, 1.0))
    if author:
        lines.append((author, 0.5))
    return lines


def check_marked(name, phrases, author, w=1072, h=1448):
    lines = lines_of_marked(phrases, author)
    size, block_w, total_h, aw, ah = solve(w, h, lines)
    assert size > 0, name
    assert block_w <= aw + 0.01, (name, block_w, aw)
    assert total_h <= ah + 0.01, (name, total_h, ah)
    # the author is always smaller than the body
    assert lines[-1][1] == 0.5 and all(s == 1.0 for _, s in lines[:-1]), name
    return lines


# Many segments from breaks: still one screen.
lines = check_marked("marked-many",
                     ["あ／い／う", "え／お", "か／き／く／け"],
                     "作者の名前")
assert len(lines) == 3 + 2 + 4 + 1, lines
# One very long segment shrinks everything to fit.
lines = check_marked("marked-long",
                     ["あ" * 40 + "／" + "い" * 10], "作者")
assert len(lines) == 3, lines
# Phone band too.
lines = check_marked("marked-phone",
                     ["あ／い／う／え／お", "か／き"], "作者",
                     w=874, h=1900)
assert len(lines) == 5 + 2 + 1, lines
print("poem_horizontal_test: marked cases OK")

# Author-only poem (0.3.71): no phrases, only an author.
# The Kotlin draw used to return before the author was
# added and drew nothing at all.
lines = check("author-only", "短歌", [], [], "作者の名前")
assert lines == [("作者の名前", 0.5)], lines
lines = check("author-only-haiku", "俳句", [], [], "作者")
assert lines == [("作者", 0.5)], lines
# And a truly empty block still draws nothing.
assert lines_of("短歌", [], [], "") == []
print("poem_horizontal_test: author-only cases OK")
