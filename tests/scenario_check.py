#!/usr/bin/env python3
"""Scenario checks — reference implementation + battery.

Checks a scenario manuscript (plain text) for:
- speaker-name variants (likely typos): names at edit distance 1
- scene-number gaps, duplicates, and regressions
- unbalanced dialogue brackets per line
- the cast list with line counts (informational)

Conventions recognised (the app's scenario writing is plain
text): a dialogue line is `名前「セリフ」` or `名前：セリフ` /
`名前: セリフ`; a scene heading is a line starting with ○ or ■,
or `第N場`, or `N-タイトル` at line start.

Kotlin ScenarioCheck.kt mirrors this file.
Run: python3 scenario_check.py
"""

import re
import sys

SPEAKER_KAGI = re.compile(r"^([^\s「」：:]{1,16})「")
SPEAKER_COLON = re.compile(r"^([^\s「」：:]{1,16})[：:]\s*\S")
SCENE_NUM_PREFIX = re.compile(r"^(\d+)\s*[-－ー]")
SCENE_DAI = re.compile(r"^第(\d+)場")
SCENE_MARK = re.compile(r"^[○■]")


def levenshtein(a, b):
    if a == b:
        return 0
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        prev = cur
    return prev[len(b)]


def speakers(lines):
    """name -> (count, first_line_index)"""
    found = {}
    for i, line in enumerate(lines):
        m = SPEAKER_KAGI.match(line) or SPEAKER_COLON.match(line)
        if m:
            name = m.group(1)
            if name in found:
                found[name] = (found[name][0] + 1, found[name][1])
            else:
                found[name] = (1, i)
    return found


def name_variants(names):
    """Pairs of distinct names at edit distance exactly 1,
    both at least 2 chars (1-char names are too noisy)."""
    pairs = []
    ordered = sorted(names)
    for i in range(len(ordered)):
        for j in range(i + 1, len(ordered)):
            a, b = ordered[i], ordered[j]
            if len(a) >= 2 and len(b) >= 2 and levenshtein(a, b) == 1:
                pairs.append((a, b))
    return pairs


def scene_numbers(lines):
    """[(number, line_index)] for numbered scene headings."""
    out = []
    for i, line in enumerate(lines):
        m = SCENE_NUM_PREFIX.match(line) or SCENE_DAI.match(line)
        if m:
            out.append((int(m.group(1)), i))
    return out


def scene_issues(scenes):
    issues = []
    seen = set()
    prev = None
    for num, line in scenes:
        if num in seen:
            issues.append(("duplicate", num, line))
        else:
            if prev is not None and num > prev + 1:
                issues.append(("gap", (prev + 1, num - 1), line))
            if prev is not None and num < prev:
                issues.append(("regression", num, line))
        seen.add(num)
        prev = num
    return issues


def bracket_issues(lines):
    """Lines where 「 and 」 counts differ."""
    out = []
    for i, line in enumerate(lines):
        if line.count("「") != line.count("」"):
            out.append(i)
    return out


def analyze(text):
    lines = text.split("\n")
    sp = speakers(lines)
    scenes = scene_numbers(lines)
    return {
        "speakers": sp,
        "variants": name_variants(list(sp.keys())),
        "scenes": scenes,
        "scene_issues": scene_issues(scenes),
        "bracket_lines": bracket_issues(lines),
        "dialogue_lines": sum(c for c, _ in sp.values()),
        "total_lines": len(lines),
    }


SAMPLE = """1-病院・待合室
医師「どうしました」
患者「頭が痛くて」
医者「いつからですか」
患者「昨日からです」

2-病院・診察室
医師「検査しましょう
患者「はい」

2-病院・診察室（重複）
医師「結果が出ました」

5-自宅
患者「ただいま」
"""


def main():
    failures = []

    def check(label, cond, extra=""):
        if cond:
            print(f"  ok  {label}")
        else:
            failures.append(label)
            print(f"  NG  {label} {extra}")

    print("== levenshtein ==")
    check("same", levenshtein("医師", "医師") == 0)
    check("one substitution", levenshtein("医師", "医者") == 1)
    check("one insertion", levenshtein("田中", "田中郎") == 1)
    check("two", levenshtein("医師", "患者") == 2)
    check("empty", levenshtein("", "あ") == 1)

    print("== sample analysis ==")
    r = analyze(SAMPLE)
    check("speakers found", set(r["speakers"]) == {"医師", "患者", "医者"},
          str(set(r["speakers"])))
    check("speaker count", r["speakers"]["医師"][0] == 3, str(r["speakers"]["医師"]))
    check("variant pair 医師/医者",
          ("医師", "医者") in r["variants"] or ("医者", "医師") in r["variants"],
          str(r["variants"]))
    check("no false variant 医師/患者",
          ("医師", "患者") not in r["variants"] and ("患者", "医師") not in r["variants"])
    kinds = [k for k, _, _ in r["scene_issues"]]
    check("duplicate scene found", "duplicate" in kinds, str(r["scene_issues"]))
    check("gap 3-4 found", "gap" in kinds, str(r["scene_issues"]))
    check("bracket line found", len(r["bracket_lines"]) == 1, str(r["bracket_lines"]))
    if r["bracket_lines"]:
        line_no = r["bracket_lines"][0]
        check("bracket line is the unclosed one",
              SAMPLE.split("\n")[line_no].startswith("医師「検査"), SAMPLE.split("\n")[line_no])

    print("== edge cases ==")
    r2 = analyze("")
    check("empty text", r2["speakers"] == {} and r2["scene_issues"] == [])
    r3 = analyze("ただの文章です。\n次の行です。")
    check("no speakers in prose", r3["speakers"] == {})
    r4 = analyze("第1場\n太郎「行くぞ」\n第2場\n太郎「着いた」")
    check("第N場 scenes", [n for n, _ in r4["scenes"]] == [1, 2], str(r4["scenes"]))
    check("clean scenes no issues", r4["scene_issues"] == [], str(r4["scene_issues"]))
    r5 = analyze("A「x」\nAB「y」")
    check("1-char names excluded from variants", r5["variants"] == [], str(r5["variants"]))

    print()
    if failures:
        print(f"FAILED: {len(failures)} -> {failures}")
        return 1
    print("ALL PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
