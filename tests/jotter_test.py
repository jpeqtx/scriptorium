#!/usr/bin/env python3
"""Jotter — reference implementation + battery.

The jotter file is one plain-text file. Each fragment ("jot")
is a header line `# yyyy-MM-dd HH:mm` followed by its body;
fragments are stored chronologically (appended at the end).
A body line that starts with '#' but is not a full timestamp
header stays part of the body.

Kotlin JotterStore.kt mirrors this file.
Run: python3 jotter_test.py
"""

import re
import sys

HEADER = re.compile(r"^# (\d{4}-\d{2}-\d{2} \d{2}:\d{2})$")


def parse(text):
    """[(timestamp, body)] in file order. Text before the first
    header becomes a fragment with an empty timestamp."""
    fragments = []
    current_time = ""
    current_lines = None
    for line in text.split("\n"):
        m = HEADER.match(line)
        if m:
            if current_lines is not None:
                fragments.append((current_time, "\n".join(current_lines).strip("\n")))
            current_time = m.group(1)
            current_lines = []
        else:
            if current_lines is None:
                current_lines = []
            current_lines.append(line)
    if current_lines is not None:
        body = "\n".join(current_lines).strip("\n")
        if body or current_time:
            fragments.append((current_time, body))
    return [(t, b) for (t, b) in fragments if b != "" or t != ""]


def serialize(fragments):
    parts = []
    for ts, body in fragments:
        if ts:
            parts.append(f"# {ts}\n{body}")
        else:
            parts.append(body)
    return "\n\n".join(parts) + ("\n" if parts else "")


def append_jot(text, timestamp, body):
    fragments = parse(text)
    fragments.append((timestamp, body.strip("\n")))
    return serialize(fragments)


def bundle(fragments, indices):
    """Join chosen fragments (in file order) into one text."""
    chosen = [fragments[i] for i in sorted(indices)]
    return "\n\n".join(body for _, body in chosen)


def search(fragments, query):
    if not query:
        return list(range(len(fragments)))
    q = query.lower()
    return [i for i, (_, body) in enumerate(fragments) if q in body.lower()]


def main():
    failures = []

    def check(label, cond, extra=""):
        if cond:
            print(f"  ok  {label}")
        else:
            failures.append(label)
            print(f"  NG  {label} {extra}")

    print("== parse and serialize ==")
    sample = "# 2026-11-26 01:23\n最初の断片\n\n# 2026-11-26 01:25\n二つ目\n複数行ある\n"
    frags = parse(sample)
    check("two fragments", len(frags) == 2, str(frags))
    check("first", frags[0] == ("2026-11-26 01:23", "最初の断片"), str(frags[0]))
    check("second multiline", frags[1][1] == "二つ目\n複数行ある", str(frags[1]))
    check("round trip", parse(serialize(frags)) == frags)
    check("serialize shape", serialize(frags).startswith("# 2026-11-26 01:23\n"))

    print("== edge cases ==")
    check("empty file", parse("") == [])
    check("no header text kept",
          parse("ただのメモ\n") == [("", "ただのメモ")], str(parse("ただのメモ\n")))
    tricky = "# 2026-11-26 02:00\n本文\n# これは見出しではない\n続き\n"
    tf = parse(tricky)
    check("hash line in body stays", len(tf) == 1 and "見出しではない" in tf[0][1], str(tf))
    check("shape-valid header accepted as header",
          parse("# 2026-13-45 99:99\nx\n") == [("2026-13-45 99:99", "x")])
    appended = append_jot(sample, "2026-11-26 03:00", "三つ目")
    af = parse(appended)
    check("append keeps order", [f[1] for f in af][-1] == "三つ目" and len(af) == 3)

    print("== bundle and search ==")
    check("bundle order", bundle(frags, [1, 0]) == "最初の断片\n\n二つ目\n複数行ある")
    check("search hit", search(frags, "複数") == [1])
    check("search all on empty query", search(frags, "") == [0, 1])
    check("search none", search(frags, "存在しない") == [])

    print()
    if failures:
        print(f"FAILED: {len(failures)} -> {failures}")
        return 1
    print("ALL PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
