# Mirror of the item-159 font import naming and the
# FontGuard magic check (SettingsActivity.importFont,
# PoemPreviewActivity.FontGuard). The old import rule
# rewrote every non-ASCII character to "_", so a font
# named in kanji lost its name （楷書体.ttf -> ___.ttf);
# the new rule keeps the font's own name and replaces
# only the characters a file name cannot hold. A file
# whose bytes are not a font must be refused, because
# Typeface.createFromFile silently returns the
# platform gothic for an unloadable file.

FAILS = []


def check(cond, label):
    if not cond:
        FAILS.append(label)
        print("FAIL:", label)


def stored_name(display_name):
    lower = display_name.lower()
    if lower.endswith(".otf"):
        ext = ".otf"
    elif lower.endswith(".ttc"):
        ext = ".ttc"
    else:
        ext = ".ttf"
    safe = "".join(
        "_" if (ch < " " or ch in '\\/:*?"<>|') else ch
        for ch in display_name
    )
    for suf in (".ttf", ".otf", ".ttc", ".TTF", ".OTF", ".TTC"):
        if safe.endswith(suf):
            safe = safe[: -len(suf)]
            break
    if not safe.strip():
        safe = "custom"
    return safe + ext


def looks_like_font(b):
    if len(b) < 4:
        return False
    if b[0] == 0 and b[1] == 1 and b[2] == 0 and b[3] == 0:
        return True
    return b[:4] in (b"true", b"OTTO", b"ttcf", b"typ1")


# Kanji names survive import unchanged.
check(stored_name("楷書体.ttf") == "楷書体.ttf", "kanji ttf keeps name")
check(stored_name("源暎ちくご明朝.otf") == "源暎ちくご明朝.otf", "kanji otf keeps name")
check(stored_name("しっぽり明朝-Medium.ttf") == "しっぽり明朝-Medium.ttf",
      "mixed name keeps name")
# Two different kanji fonts no longer collide.
check(stored_name("楷書体.ttf") != stored_name("明朝体.ttf"),
      "different kanji fonts keep different names")
# ASCII behaviour is unchanged.
check(stored_name("KleeOne-Regular.ttf") == "KleeOne-Regular.ttf", "ascii name")
check(stored_name("font.TTC") == "font.ttc", "ttc normalised")
# Characters a file name cannot hold are replaced.
check(stored_name("a/b.ttf") == "a_b.ttf", "slash replaced")
check(stored_name("a:b.ttf") == "a_b.ttf", "colon replaced")
# A name with no usable base falls back to "custom".
check(stored_name(".ttf") == "custom.ttf", "blank base falls back")

# Magic bytes: real font signatures pass, others fail.
check(looks_like_font(b"\x00\x01\x00\x00" + b"x" * 8), "ttf magic")
check(looks_like_font(b"OTTO" + b"x" * 8), "otf magic")
check(looks_like_font(b"ttcf" + b"x" * 8), "ttc magic")
check(looks_like_font(b"true" + b"x" * 8), "true magic")
check(not looks_like_font(b"PK\x03\x04" + b"x" * 8), "zip refused")
check(not looks_like_font(b""), "empty refused")
check(not looks_like_font(b"\x00\x01"), "short refused")
check(not looks_like_font(b"<htm" + b"x" * 8), "html refused")

if FAILS:
    raise SystemExit(f"font_name_test: {len(FAILS)} FAILURES")
print("font_name_test: ALL OK")
