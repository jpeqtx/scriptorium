#!/usr/bin/env python3
"""Bidirectional links — reference implementation + battery.

Wiki-style links in manuscripts: [[対象]] refers to a glossary
term or another manuscript by name. This module extracts links
with their line numbers, resolves them against the known names,
and computes backlinks across a corpus {name: text}.

Kotlin Links.kt mirrors this file.
Run: python3 links_test.py
"""

import re
import sys

LINK = re.compile(r"\[\[([^\[\]\n]{1,80})\]\]")


def extract_links(text):
    """[(target, line_index)] in order of appearance."""
    out = []
    for i, line in enumerate(text.split("\n")):
        for m in LINK.finditer(line):
            target = m.group(1).strip()
            if target:
                out.append((target, i))
    return out


def unique_targets(text):
    seen = []
    for target, _ in extract_links(text):
        if target not in seen:
            seen.append(target)
    return seen


def backlinks(corpus, name):
    """[(source_name, line_index)] of manuscripts linking to
    `name`. A manuscript does not count its own links."""
    out = []
    for source, text in corpus.items():
        if source == name:
            continue
        for target, line in extract_links(text):
            if target == name:
                out.append((source, line))
    return out


def resolve(target, glossary_terms, manuscript_names):
    """'glossary' | 'manuscript' | 'missing'"""
    if target in glossary_terms:
        return "glossary"
    if target in manuscript_names:
        return "manuscript"
    return "missing"


def main():
    failures = []

    def check(label, cond, extra=""):
        if cond:
            print(f"  ok  {label}")
        else:
            failures.append(label)
            print(f"  NG  {label} {extra}")

    print("== extraction ==")
    text = "彼は[[魔法剣]]を抜いた。\n[[王都]]へ向かう。[[魔法剣]]が光る。"
    links = extract_links(text)
    check("three links", len(links) == 3, str(links))
    check("order and lines",
          links == [("魔法剣", 0), ("王都", 1), ("魔法剣", 1)], str(links))
    check("unique targets", unique_targets(text) == ["魔法剣", "王都"])
    check("empty brackets ignored", extract_links("[[ ]] と [[]]") == [])
    check("unclosed ignored", extract_links("[[閉じていない") == [])
    check("single brackets ignored", extract_links("[通常] の括弧") == [])
    check("spaces trimmed", extract_links("[[ 王都 ]]") == [("王都", 0)])

    print("== backlinks ==")
    corpus = {
        "第一章": "[[魔法剣]]が登場。\n[[王都]]の描写。",
        "第二章": "[[第一章]]の続き。[[魔法剣]]再登場。",
        "設定メモ": "[[第一章]]への参照。",
    }
    bl = backlinks(corpus, "第一章")
    check("two backlinks", len(bl) == 2, str(bl))
    check("sources", sorted(s for s, _ in bl) == ["第二章", "設定メモ"], str(bl))
    check("self links excluded",
          backlinks({"第一章": "[[第一章]]"}, "第一章") == [])
    check("no backlinks", backlinks(corpus, "存在しない") == [])

    print("== resolve ==")
    check("glossary wins", resolve("魔法剣", {"魔法剣"}, {"魔法剣"}) == "glossary")
    check("manuscript", resolve("第一章", set(), {"第一章"}) == "manuscript")
    check("missing", resolve("未知", set(), set()) == "missing")

    print()
    if failures:
        print(f"FAILED: {len(failures)} -> {failures}")
        return 1
    print("ALL PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
