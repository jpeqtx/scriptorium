#!/usr/bin/env python3
"""Reference battery for the Prefs line format v2
(Prefs.kt Store.parse / persist / escape / unescape).

Format: one `key<TAB>value` per line. Values in the map are
the typed encodings ("S:...", "B:1", "SS:a\\u0001b", ...).
v1 wrote values raw, so a value holding a newline or tab
broke the line and its tail was silently dropped. v2 writes
a `#v2` header line and escapes values exactly like keys;
the parser unescapes values only when the header is there,
so existing v1 files keep reading exactly as they did.
"""
import sys

FORMAT_V2 = "#v2"
SET_SEP = "\u0001"


def escape(s):
    out = []
    for c in s:
        if c == "\\":
            out.append("\\\\")
        elif c == "\t":
            out.append("\\t")
        elif c == "\n":
            out.append("\\n")
        elif c == "\r":
            out.append("\\r")
        elif c == SET_SEP:
            out.append("\\u0001")
        else:
            out.append(c)
    return "".join(out)


def unescape(s):
    if "\\" not in s:
        return s
    out = []
    i = 0
    while i < len(s):
        c = s[i]
        if c == "\\" and i + 1 < len(s):
            n = s[i + 1]
            if n == "t":
                out.append("\t"); i += 2
            elif n == "n":
                out.append("\n"); i += 2
            elif n == "r":
                out.append("\r"); i += 2
            elif n == "\\":
                out.append("\\"); i += 2
            elif n == "u":
                if i + 5 < len(s) and s[i + 2:i + 6] == "0001":
                    out.append(SET_SEP); i += 6
                else:
                    out.append(c); i += 1
            else:
                out.append(c); i += 1
        else:
            out.append(c); i += 1
    return "".join(out)


def parse(text):
    m = {}
    v2 = False
    for line in text.split("\n"):
        if not line:
            continue
        if line == FORMAT_V2:
            v2 = True
            continue
        tab = line.find("\t")
        if tab <= 0:
            continue
        k = unescape(line[:tab])
        raw = line[tab + 1:]
        v = unescape(raw) if v2 else raw
        if k:
            m[k] = v
    return m


def persist(m):
    sb = [FORMAT_V2 + "\n"]
    for k in sorted(m):
        sb.append(escape(k) + "\t" + escape(m[k]) + "\n")
    return "".join(sb)


def run():
    fails = 0

    def check(name, cond):
        nonlocal fails
        if not cond:
            fails += 1
            print("FAIL", name)

    # Round trip: values with newline, tab, CR, backslash,
    # and the set separator survive v2 intact.
    m = {
        "font_path": "S:C:\\fonts\\new.ttf",
        "note": "S:line1\nline2\ttabbed\r\nend",
        "mesh_psk": "S:ab\\ncd",
        "tags": "SS:a" + SET_SEP + "b",
    }
    check("v2 round trip", parse(persist(m)) == m)

    # A v1 file reads raw: the backslash sequence in a path
    # is NOT reinterpreted.
    v1 = "font_path\tS:C:\\fonts\\new.ttf\nplain\tS:abc\n"
    got = parse(v1)
    check("v1 raw value", got.get("font_path") == "S:C:\\fonts\\new.ttf")
    check("v1 plain", got.get("plain") == "S:abc")

    # Migration is stable: v1 -> persist (v2) -> parse gives
    # the same map, backslashes included.
    check("v1->v2 stable", parse(persist(got)) == got)

    # In v2 a literal backslash-n in the value and a real
    # newline in another value stay distinct.
    m2 = {"a": "S:x\\ny", "b": "S:x\ny"}
    back = parse(persist(m2))
    check("escaped vs real newline", back == m2 and back["a"] != back["b"])

    # A value that is exactly the header text cannot forge
    # a v2 file: it sits after a tab on its own line.
    m3 = {"k": "S:#v2"}
    check("header as value", parse(persist(m3)) == m3)

    # Unknown escape sequences keep their backslash.
    check("unknown escape", unescape("a\\qb") == "a\\qb")
    check("trailing backslash", unescape("ab\\") == "ab\\")

    print("fails:", fails)
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(run())
