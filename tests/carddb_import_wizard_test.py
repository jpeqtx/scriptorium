# Mirror of the import wizard's guesses (spec item 122):
# delimiter sniffing, column type guessing, and the date
# normalisation applied when a column is typed as date.

import re

NUM_RE = re.compile(r"^-?\d+(\.\d+)?$")
DATE_RE = re.compile(r"^\d{4}[-/]\d{1,2}[-/]\d{1,2}$")
SLASH_DATE_RE = re.compile(r"^(\d{4})/(\d{1,2})/(\d{1,2})$")


def sniff_delimiter(text):
    line = next((ln for ln in text.splitlines() if ln.strip()), "")
    tabs, semis, commas = line.count("\t"), line.count(";"), line.count(",")
    if tabs > 0 and tabs >= commas and tabs >= semis:
        return "\t"
    if semis > commas:
        return ";"
    return ","


def guess_type(values):
    vals = [v.strip() for v in values if v.strip()][:100]
    if not vals:
        return "text"
    if all(NUM_RE.match(v) for v in vals):
        return "number"
    if all(DATE_RE.match(v) for v in vals):
        return "date"
    return "text"


def normalise_date(v):
    m = SLASH_DATE_RE.match(v.strip())
    if m:
        return "%s-%02d-%02d" % (m.group(1), int(m.group(2)), int(m.group(3)))
    return v


# Delimiter sniffing.
assert sniff_delimiter("a,b,c\n1,2,3") == ","
assert sniff_delimiter("a\tb\tc\n1\t2\t3") == "\t"
assert sniff_delimiter("a;b;c\n1;2;3") == ";"
assert sniff_delimiter("") == ","

# Type guessing: numbers (incl. negative/decimal), dates in
# either separator, mixed or plain text, empty column.
assert guess_type(["880", "1320", ""]) == "number"
assert guess_type(["-3", "2.5", "0"]) == "number"
assert guess_type(["2026-11-27", "2026/1/5"]) == "date"
assert guess_type(["2026-11-27", "未定"]) == "text"
assert guess_type(["こころ", "雪国"]) == "text"
assert guess_type(["", ""]) == "text"
assert guess_type(["1,000"]) == "text"  # thousands separator stays text

# Date normalisation.
assert normalise_date("2026/11/27") == "2026-11-27"
assert normalise_date("2026/1/5") == "2026-01-05"
assert normalise_date("2026-11-27") == "2026-11-27"
assert normalise_date("未定") == "未定"

print("carddb_import_wizard_test: all OK")
