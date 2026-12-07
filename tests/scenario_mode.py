# -*- coding: utf-8 -*-
"""
Reference battery for the scenario mode (spec item 64):
line classification into screenplay elements and the Tab
cycle that rewrites a line's notation. Mirrors ScenarioMode.kt.

Elements: SCENE / ACTION / CHARACTER / DIALOGUE / PAREN / TRANSITION
Cycle:    ACTION -> SCENE -> CHARACTER -> DIALOGUE -> PAREN
          -> TRANSITION -> ACTION

Notation (Fountain philosophy: the plain text IS the format,
plus the Japanese conventions the scenario checks already use):
  SCENE       line starts with ○ / ■ / ●, or 第N場, or INT./EXT.
  TRANSITION  line starts with ＞ or >, or is カット etc.
  PAREN       line starts with （ or (
  DIALOGUE    名前「…」 or 名前：… (name up to 16 chars)
  CHARACTER   a name-only line (short, no sentence punctuation)
  ACTION      everything else
"""
import re

SCENE, ACTION, CHARACTER, DIALOGUE, PAREN, TRANSITION = (
    "SCENE", "ACTION", "CHARACTER", "DIALOGUE", "PAREN", "TRANSITION")
ORDER = [ACTION, SCENE, CHARACTER, DIALOGUE, PAREN, TRANSITION]

SCENE_RE = re.compile(r"^\s*[○■●]")
SCENE_NUM_RE = re.compile(r"^第[0-9０-９一二三四五六七八九十百]+場")
DIALOGUE_RE = re.compile(r"^([^\s「」：:（(]{1,16})[「：:]")
TRANSITION_WORDS = {"カット", "フェードイン", "フェードアウト", "ディゾルブ"}


def classify(line):
    s = line.strip()
    if not s:
        return ACTION
    if SCENE_RE.match(line) or SCENE_NUM_RE.match(s) or s.startswith(("INT.", "EXT.")):
        return SCENE
    if line.lstrip().startswith(("＞", ">")) or s in TRANSITION_WORDS:
        return TRANSITION
    if s.startswith(("（", "(")):
        return PAREN
    if DIALOGUE_RE.match(s):
        return DIALOGUE
    if len(s) <= 16 and not re.search(r"[、。！？「」：:・…\s]", s):
        return CHARACTER
    return ACTION


def core_of(line):
    """The line's content with element notation stripped.
    Returns (core, speaker_or_None)."""
    s = line.strip()
    el = classify(line)
    if el == SCENE:
        core = re.sub(r"^\s*[○■●]\s*", "", line)
        core = SCENE_NUM_RE.sub("", core)
        return core.strip(), None
    if el == TRANSITION:
        return re.sub(r"^[＞>]\s*", "", s), None
    if el == PAREN:
        if (s.startswith("（") and s.endswith("）")) or (s.startswith("(") and s.endswith(")")):
            return s[1:-1], None
        return s.lstrip("（("), None
    if el == DIALOGUE:
        m = DIALOGUE_RE.match(s)
        name = m.group(1)
        rest = s[m.end():]
        if s[m.end() - 1] == "「":
            inner = rest[:-1] if rest.endswith("」") else rest
            return inner, name
        return rest, name
    return s, (s if el == CHARACTER else None)


def nearest_speaker(lines, idx):
    for j in range(idx - 1, -1, -1):
        if classify(lines[j]) == DIALOGUE:
            return DIALOGUE_RE.match(lines[j].strip()).group(1)
    for j in range(idx + 1, len(lines)):
        if classify(lines[j]) == DIALOGUE:
            return DIALOGUE_RE.match(lines[j].strip()).group(1)
    return None


def convert(line, target, lines, idx):
    """Rewrite `line` as the `target` element. Returns None
    when the conversion cannot be made (dialogue with no
    speaker anywhere)."""
    core, speaker = core_of(line)
    if target == DIALOGUE and classify(line) == CHARACTER:
        # A name-only line becomes that speaker with empty words.
        return core + "「」"
    if target == ACTION:
        return core
    if target == SCENE:
        return "○ " + core
    if target == CHARACTER:
        return speaker if speaker else core
    if target == DIALOGUE:
        name = speaker or nearest_speaker(lines, idx)
        if not name:
            return None
        return name + "「" + core + "」"
    if target == PAREN:
        return "（" + core + "）"
    if target == TRANSITION:
        return "＞ " + core
    raise AssertionError(target)


def cycle(line, lines, idx, backwards=False):
    el = classify(line)
    i = ORDER.index(el)
    target = ORDER[(i - 1 if backwards else i + 1) % len(ORDER)]
    return convert(line, target, lines, idx)


# ---------------- battery ----------------

cases_classify = [
    ("○ 港の倉庫　昼", SCENE),
    ("■ 司令室", SCENE),
    ("第十二場　甲板", SCENE),
    ("INT. 部屋 - 夜", SCENE),
    ("港の倉庫。錆びた扉が開く。", ACTION),
    ("田中", CHARACTER),
    ("田中（V.O.）", CHARACTER),  # name with a qualifier is a character line
    ("田中「行くぞ」", DIALOGUE),
    ("田中：行くぞ", DIALOGUE),
    ("（囁くように）", PAREN),
    ("＞ 次の朝", TRANSITION),
    ("カット", TRANSITION),
    ("", ACTION),
    ("長い説明文がここに入る。これはトキである。", ACTION),
]
for line, want in cases_classify:
    got = classify(line)
    assert got == want, f"classify({line!r}) = {got}, want {want}"

doc = [
    "○ 港の倉庫　昼",
    "錆びた扉が開く。",
    "田中「誰かいるのか」",
    "佐藤：いないようだ",
    "（風の音）",
]
# cycle: action -> scene
assert cycle(doc[1], doc, 1) == "○ 錆びた扉が開く。"
# cycle: scene -> character (core becomes the line; classify as-is)
assert cycle(doc[0], doc, 0) == "港の倉庫　昼"
# cycle: dialogue -> paren keeps the words, drops the name
assert cycle(doc[2], doc, 2) == "（誰かいるのか）"
# cycle: paren -> transition
assert cycle(doc[4], doc, 4) == "＞ 風の音"
# cycle: transition -> action
assert cycle("＞ 次の朝", ["＞ 次の朝"], 0) == "次の朝"
# action -> ... -> dialogue uses the nearest speaker (above first, then below)
line = "行くぞ、みんな"
assert nearest_speaker(doc, 1) == "田中"
assert convert(line, DIALOGUE, doc, 1) == "田中「行くぞ、みんな」"
# dialogue -> character yields the name
assert convert(doc[2], CHARACTER, doc, 2) == "田中"
# character -> dialogue keeps the name, empty words
assert convert("田中", DIALOGUE, doc, 2) == "田中「」"
# full round trip on a dialogue line: DIALOGUE->PAREN->TRANSITION->ACTION
x = doc[2]
x = cycle(x, doc, 2)
assert classify(x) == PAREN, x
x = cycle(x, doc, 2)
assert classify(x) == TRANSITION, x
x = cycle(x, doc, 2)
assert x == "誰かいるのか", x
# (A short bare line then reads back as CHARACTER — a name-only
# line and a short action line are indistinguishable in plain
# text; that ambiguity is inherent to the notation.)
# backwards cycle: action -> transition
assert cycle("錆びた扉が開く。", doc, 1, backwards=True) == "＞ 錆びた扉が開く。"
# colon dialogue core
core, sp = core_of("佐藤：いないようだ")
assert core == "いないようだ" and sp == "佐藤"

print("scenario_mode: ALL PASS")
