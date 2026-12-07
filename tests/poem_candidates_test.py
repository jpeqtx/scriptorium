#!/usr/bin/env python3
"""Item 172 mirror: poem revision candidates in the file format,
the SNS share text, and the X weighted length.

Mirrors PoemStore.serialize/parse (candidate lines 候補N句M / 候補N読M),
PoemStore.shareText and PoemStore.xWeightedLength.
"""
import re

CANDIDATE_KEY = re.compile(r"^候補(\d+)(句|読)(\d+)$")
SEP = "――"


def one_line(s: str) -> str:
    return s.replace("\r", "").replace("\n", " ")


def serialize(phrases, note, tags, kind, candidates):
    lines = list(phrases)
    lines.append("")
    lines.append(SEP)
    lines.append(f"種別: {kind}")
    if tags:
        lines.append("タグ: " + ", ".join(one_line(t) for t in tags))
    for ci, (cphrases, creadings) in enumerate(candidates):
        for j, ph in enumerate(cphrases):
            lines.append(f"候補{ci + 1}句{j + 1}: {one_line(ph)}")
        for j, r in enumerate(creadings):
            if r:
                lines.append(f"候補{ci + 1}読{j + 1}: {one_line(r)}")
    if note:
        lines.append(f"自註: {note}")
    return "\n".join(lines) + "\n"


def parse(text):
    phrases, tags, note = [], [], ""
    cand_phrases, cand_readings = {}, {}
    in_meta = False
    note_started = False
    for line in text.replace("\r\n", "\n").split("\n"):
        if line.strip() == SEP:
            in_meta = True
            continue
        if in_meta:
            normalized = line.replace("：", ":")
            idx = normalized.find(":")
            key = normalized[:idx].strip() if idx > 0 else ""
            if idx > 0 and (not note_started or key in ("配置", "書体")
                            or key.startswith("候補")):
                value = normalized[idx + 1:].strip()
                if key == "タグ":
                    tags = [t.strip() for t in re.split(r"[,、]", value) if t.strip()]
                elif key in ("自註", "思い"):
                    note = value
                    note_started = True
                elif key.startswith("候補"):
                    m = CANDIDATE_KEY.match(key)
                    if m:
                        ci, pi = int(m.group(1)), int(m.group(3))
                        target = cand_readings if m.group(2) == "読" else cand_phrases
                        target.setdefault(ci, {})[pi] = value
            elif line.strip() and note_started:
                note += "\n" + line
        else:
            if line.strip():
                phrases.append(line)
    candidates = []
    for ci in sorted(cand_phrases):
        pm = cand_phrases[ci]
        count = max(pm) if pm else 0
        if count == 0:
            continue
        rm = cand_readings.get(ci, {})
        candidates.append((
            [pm.get(j, "") for j in range(1, count + 1)],
            [rm.get(j, "") for j in range(1, count + 1)],
        ))
    return phrases, tags, note, candidates


def flatten_breaks(s: str) -> str:
    # Simplified mirror: lone / or ／ is a break, doubled is literal.
    out, cur, i = [], "", 0
    while i < len(s):
        c = s[i]
        if c in "/／":
            if i + 1 < len(s) and s[i + 1] == c:
                cur += c
                i += 2
                continue
            out.append(cur)
            cur = ""
            i += 1
            continue
        cur += c
        i += 1
    out.append(cur)
    return " ".join(x for x in out if x).strip()


KIND_TAGS = {"短歌": ["tanka", "短歌"], "俳句": ["haiku", "俳句"], "川柳": ["senryu", "川柳"]}


def split_segments(s: str):
    out, cur, i = [], "", 0
    while i < len(s):
        c = s[i]
        if c in "/／":
            if i + 1 < len(s) and s[i + 1] == c:
                cur += c
                i += 2
                continue
            out.append(cur)
            cur = ""
            i += 1
            continue
        cur += c
        i += 1
    out.append(cur)
    return [x for x in out if x]


def has_break(s: str) -> bool:
    i = 0
    while i < len(s):
        if s[i] in "/／":
            if i + 1 < len(s) and s[i + 1] == s[i]:
                i += 2
                continue
            return True
        i += 1
    return False


def share_text(phrases, note, tags, kind, scriptorium_tag=True):
    live = [p for p in phrases if p.strip()]
    if any(has_break(p) for p in live):
        sb = "\n".join(seg for p in live for seg in split_segments(p))
    else:
        sb = " ".join(flatten_breaks(p) for p in live)
    if note.strip():
        sb += "\n" + note
    all_tags = KIND_TAGS.get(kind, []) + list(tags)
    if scriptorium_tag:
        all_tags += ["SCRIPTORIUM"]
    if all_tags:
        sb += "\n" + " ".join("#" + t for t in all_tags)
    return sb


def x_weighted_length(s: str) -> int:
    n = 0
    for ch in s:
        cp = ord(ch)
        n += 1 if (cp <= 0x10FF or 0x2000 <= cp <= 0x200D
                   or 0x2010 <= cp <= 0x201F or 0x2032 <= cp <= 0x2037) else 2
    return n


# --- round trip: candidates survive serialize/parse, note lines that
# look like metadata stay note text, candidate lines after the note
# are still read (the exemption).
phrases = ["あめつちの", "こえのすさびに", "なりにけり"]
cands = [
    (["あめつちの", "こえのすさびへ", "なりにけり"], ["", "こえのすさびへ", ""]),
    (["あめつちを", "こえのすさびに", "なりにけり"], [], ),
]
text = serialize(phrases, "季語: 雨\nという自註", ["雨", "初夏"], "俳句",
                 [(c[0], c[1]) for c in cands])
p2, t2, n2, c2 = parse(text)
assert p2 == phrases, p2
assert t2 == ["雨", "初夏"], t2
assert n2 == "季語: 雨\nという自註", n2
assert c2[0][0] == cands[0][0] and c2[0][1][1] == "こえのすさびへ", c2
assert c2[1][0] == cands[1][0] and c2[1][1] == ["", "", ""], c2

# A poem without candidates round-trips with none.
text = serialize(phrases, "", [], "短歌", [])
assert parse(text)[3] == []

# --- share text: poem, note, tags in that order.
st = share_text(["古池や／蛙飛び込む", "水の音"], "芭蕉の句", ["蛙"], "俳句")
assert st == "古池や\n蛙飛び込む\n水の音\n芭蕉の句\n#haiku #俳句 #蛙 #SCRIPTORIUM", st
st = share_text(["短歌の本文"], "", [], "短歌")
assert st == "短歌の本文\n#tanka #短歌 #SCRIPTORIUM", st
st = share_text(["短歌の本文"], "", [], "短歌", scriptorium_tag=False)
assert st == "短歌の本文\n#tanka #短歌", st
st = share_text(["古池や／／蛙"], "", [], "俳句", scriptorium_tag=False)
assert st == "古池や／蛙\n#haiku #俳句", st

# --- X weighting: Japanese weighs 2, ASCII and newline weigh 1.
assert x_weighted_length("あ") == 2
assert x_weighted_length("a") == 1
assert x_weighted_length("\n") == 1
assert x_weighted_length("短歌の本文\n#tanka #短歌") == 5 * 2 + 1 + 6 + 1 + 1 + 2 * 2
assert x_weighted_length("あ" * 140) == 280
assert x_weighted_length("あ" * 141) == 282

print("poem_candidates_test: OK")
