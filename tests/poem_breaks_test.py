# Mirror tests for the break notation (spec item 134),
# mirroring PoemStore.hasBreak / splitSegments /
# stripBreaks / flattenBreaks.
SLASHES = ("／", "/")

def is_slash(c):
    return c in SLASHES

def has_break(s):
    i = 0
    while i < len(s):
        if is_slash(s[i]):
            if i + 1 < len(s) and s[i + 1] == s[i]:
                i += 2
                continue
            return True
        i += 1
    return False

def split_segments(s):
    out, cur, i = [], [], 0
    while i < len(s):
        if is_slash(s[i]):
            if i + 1 < len(s) and s[i + 1] == s[i]:
                cur.append(s[i])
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

def strip_breaks(s):
    return "".join(split_segments(s))

def flatten_breaks(s):
    return " ".join(split_segments(s)).strip()

# plain fixed-form text: no breaks, one segment
assert not has_break("古池や")
assert split_segments("古池や") == ["古池や"]
# a break
assert has_break("入れものがない／両手で受ける")
assert split_segments("入れものがない／両手で受ける") == ["入れものがない", "両手で受ける"]
# escaped slash is literal text, not a break
assert not has_break("Ａ／／Ｂ")
assert split_segments("Ａ／／Ｂ") == ["Ａ／Ｂ"]
# triple: escape + break
assert has_break("Ａ／／／Ｂ")
assert split_segments("Ａ／／／Ｂ") == ["Ａ／", "Ｂ"]
# leading / trailing / doubled breaks drop empty segments
assert split_segments("／あ") == ["あ"]
assert split_segments("あ／") == ["あ"]
assert split_segments("／") == []
assert split_segments("") == []
# across phrases, order is kept
segs = []
for ph in ["あ／い", "う", "え／お／か"]:
    segs += split_segments(ph)
assert segs == ["あ", "い", "う", "え", "お", "か"]
# search text: continuous, escapes unescaped
assert strip_breaks("入れものがない／両手で受ける") == "入れものがない両手で受ける"
assert strip_breaks("Ａ／／Ｂ") == "Ａ／Ｂ"
# anthology text: breaks become spaces
assert flatten_breaks("入れものがない／両手で受ける") == "入れものがない 両手で受ける"
assert flatten_breaks("古池や") == "古池や"
# halfwidth slash (item 149): a physical keyboard
# produces only this one, and it must break too
assert has_break("入れものがない/両手で受ける")
assert split_segments("入れものがない/両手で受ける") == ["入れものがない", "両手で受ける"]
assert not has_break("Ａ//Ｂ")
assert split_segments("Ａ//Ｂ") == ["Ａ/Ｂ"]
assert split_segments("Ａ///Ｂ") == ["Ａ/", "Ｂ"]
# the two widths may mix; each breaks on its own
assert split_segments("あ／い/う") == ["あ", "い", "う"]
print("poem_breaks_test: ALL OK")
