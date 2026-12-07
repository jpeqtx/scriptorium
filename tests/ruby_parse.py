# -*- coding: utf-8 -*-
"""
Reference battery for Aozora ruby parsing for the vertical
editor (spec item 69). Mirrors Ruby.kt.

Notation:
  explicit  ｜base《ruby》
  implicit  KANJI-RUN《ruby》   (base = the kanji run just
                               before 《, Aozora convention)

A span records (base_start, base_end, ruby_start, ruby_end)
as character indices into the text; base_end is the index of
《 and ruby_end is one past 》. The notation marks (｜《》)
and the ruby characters are HIDDEN in the layout: they take
no row. The base characters stay visible as normal text.

Malformed notation (no closing 》, empty base or ruby) is
not a span at all: the characters render as ordinary text.
An explicit ｜ with no following 《...》 is ordinary text.
"""
import random

KANJI = set("一二三四五六七八九十百千万億兆年月日時分秒人山川田中小大上下左右前後本語文")
# (in the Kotlin port: Character.UnicodeBlock CJK checks)


def is_kanji(ch):
    return ch in KANJI or ("\u4e00" <= ch <= "\u9fff") or ch == "々"


MAX_BASE = 50
MAX_RUBY = 50


def parse(text):
    spans = []
    i = 0
    n = len(text)
    while i < n:
        ch = text[i]
        if ch == "《" and i + 1 < n and text[i + 1] == "《":
            # bouten: 《《base》》 — dots beside the base
            close = text.find("》》", i + 2)
            if close != -1:
                base = text[i + 2:close]
                if (base and len(base) <= MAX_BASE
                        and "\n" not in base
                        and "《" not in base and "》" not in base):
                    spans.append((i + 2, close, close, close + 1, "bouten"))
                    i = close + 2
                    continue
            i += 1
            continue
        if ch == "｜":
            close = text.find("》", i + 1)
            open_ = text.find("《", i + 1)
            if open_ != -1 and close != -1 and open_ < close:
                base = text[i + 1:open_]
                ruby = text[open_ + 1:close]
                if (base and ruby and len(base) <= MAX_BASE
                        and len(ruby) <= MAX_RUBY
                        and "\n" not in base and "\n" not in ruby
                        and "《" not in ruby):
                    spans.append((i + 1, open_, open_ + 1, close, "ruby"))
                    i = close + 1
                    continue
            i += 1
            continue
        if ch == "《":
            # implicit base: the kanji run ending at i
            j = i - 1
            while j >= 0 and is_kanji(text[j]):
                j -= 1
            base_start = j + 1
            close = text.find("》", i + 1)
            if close != -1 and base_start < i and i - base_start <= MAX_BASE:
                ruby = text[i + 1:close]
                if ruby and len(ruby) <= MAX_RUBY and "\n" not in ruby \
                        and "《" not in ruby:
                    # do not steal a base already claimed by an
                    # explicit span
                    if not spans or spans[-1][3] < base_start:
                        spans.append((base_start, i, i + 1, close, "ruby"))
                        i = close + 1
                        continue
            i += 1
            continue
        i += 1
    return spans


def hidden(text):
    h = set()
    for (bs, be, rs, re_, kind) in parse(text):
        if kind == "bouten":
            h.add(bs - 2)    # 《
            h.add(bs - 1)    # 《
            h.add(be)        # 》
            h.add(re_)       # 》
            continue
        # the ｜ before an explicit base
        if bs > 0 and text[bs - 1] == "｜":
            h.add(bs - 1)
        h.add(be)            # 《
        h.update(range(rs, re_))  # ruby chars
        h.add(re_)           # 》
    return h


cases = [
    ("｜漢字《かんじ》", [(1, 3, 4, 7, "ruby")]),
    ("漢字《かんじ》", [(0, 2, 3, 6, "ruby")]),
    ("｜東京《とうきょう》と大阪《おおさか》",
     [(1, 3, 4, 9, "ruby"), (11, 13, 14, 18, "ruby")]),
    ("ルビのない文", []),
    ("｜漢字《かんじ", []),          # unclosed
    ("｜《かんじ》", []),            # empty base
    ("｜漢字《》", []),              # empty ruby
    ("ひらがな《よみ》", []),        # no kanji base, no ｜
    ("｜漢字《かん\nじ》", []),      # newline inside ruby
    ("前｜山《やま》後", [(2, 3, 4, 6, "ruby")]),
    ("｜漢字《かんじ》｜川《かわ》", [(1, 3, 4, 7, "ruby"), (9, 10, 11, 13, "ruby")]),
    ("｜" + "漢" * 51 + "《かん》", []),   # base too long
    ("｜漢《" + "か" * 51 + "》", []),     # ruby too long
    ("《《漢字》》", [(2, 4, 4, 5, "bouten")]),
    ("前《《山川》》後", [(3, 5, 5, 6, "bouten")]),
    ("《《漢字》", []),              # bouten unclosed
    ("《《》》", []),                # bouten empty base
    ("《《漢\n字》》", []),          # bouten newline
    ("｜漢字《かんじ》と《《山》》",
     [(1, 3, 4, 7, "ruby"), (11, 12, 12, 13, "bouten")]),
    ("漢字《か《ん》じ》", []),        # 《 inside ruby text
]
for text, want in cases:
    got = parse(text)
    assert got == want, f"parse({text!r}) = {got}, want {want}"

h = hidden("｜漢字《かんじ》を読む")
assert h == {0, 3, 4, 5, 6, 7}, h
h2 = hidden("漢字《かんじ》")
assert h2 == {2, 3, 4, 5, 6}, h2

# random texts: spans never overlap, hidden chars are exactly
# the notation+ruby of the spans, bases stay visible
random.seed(7)
alphabet = list("漢字山川あいうえお｜《》、。")
for _ in range(3000):
    text = "".join(random.choice(alphabet) for _ in range(random.randint(0, 40)))
    spans = parse(text)
    for a, b in zip(spans, spans[1:]):
        assert a[3] < b[0], (text, spans)
    hh = hidden(text)
    for (bs, be, rs, re_, kind) in spans:
        for k in range(bs, be):
            assert k not in hh, (text, spans, k)
        assert be in hh and re_ in hh

print("ruby_parse: ALL PASS")
