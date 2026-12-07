# -*- coding: utf-8 -*-
"""
Reference battery for the Aozora ruby -> HTML transform used
by the Markdown preview (spec item 67). Mirrors the Kotlin
code in PreviewActivity. Fenced code blocks are left alone.

  ｜漢字《かんじ》   -> <ruby>漢字<rt>かんじ</rt></ruby>
  漢字《かんじ》     -> same (implicit kanji base)
"""
import re

EXPLICIT = re.compile(r"｜([^《｜\n]{1,50})《([^》\n]{1,50})》")
BOUTEN = re.compile(r"《《([^《》\n]{1,50})》》")
IMPLICIT = re.compile(r"([一-龯々]+)《([^》\n]{1,50})》")


def transform(text):
    out = []
    in_fence = False
    for line in text.split("\n"):
        if line.lstrip().startswith("```"):
            in_fence = not in_fence
            out.append(line)
            continue
        if in_fence:
            out.append(line)
            continue
        line = BOUTEN.sub(
            r'<span style="text-emphasis: filled dot; '
            r'-webkit-text-emphasis: filled dot;">\1</span>', line)
        line = EXPLICIT.sub(r"<ruby>\1<rt>\2</rt></ruby>", line)
        line = IMPLICIT.sub(r"<ruby>\1<rt>\2</rt></ruby>", line)
        out.append(line)
    return "\n".join(out)


cases = [
    ("《《漢字》》を読む",
     '<span style="text-emphasis: filled dot; '
     '-webkit-text-emphasis: filled dot;">漢字</span>を読む'),
    ("｜漢字《かんじ》を読む", "<ruby>漢字<rt>かんじ</rt></ruby>を読む"),
    ("漢字《かんじ》を読む", "<ruby>漢字<rt>かんじ</rt></ruby>を読む"),
    ("｜東京《とうきょう》と大阪《おおさか》",
     "<ruby>東京<rt>とうきょう</rt></ruby>と<ruby>大阪<rt>おおさか</rt></ruby>"),
    ("ルビのない文", "ルビのない文"),
    ("```\n｜漢字《かんじ》\n```", "```\n｜漢字《かんじ》\n```"),
    ("ひらがな《よみ》は対象外", "ひらがな《よみ》は対象外"),
]
for src, want in cases:
    got = transform(src)
    assert got == want, f"{src!r}: got {got!r}, want {want!r}"
print("ruby_html: ALL PASS")
