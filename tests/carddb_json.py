#!/usr/bin/env python3
"""Card DB JSON records — reference implementation + battery.

A database's records may live in a JSON file instead of CSV:
a JSON array of objects, keys = field names. Duplicate field
names are disambiguated deterministically: the first column
uses the plain name, the second "名前 (2)", the third
"名前 (3)" — writer and reader compute the same keys from the
schema, so the app's own round-trip is exact.

Kotlin CardDbStore mirrors this file.
Run: python3 carddb_json.py
"""

import json
import random
import sys


def key_for(field_names, index):
    name = field_names[index]
    occurrence = field_names[:index + 1].count(name)
    if occurrence == 1:
        return name
    return f"{name} ({occurrence})"


def records_to_json(field_names, records):
    arr = []
    for row in records:
        obj = {}
        for i, name in enumerate(field_names):
            obj[key_for(field_names, i)] = row[i] if i < len(row) else ""
        arr.append(obj)
    return json.dumps(arr, ensure_ascii=False, indent=1)


def records_from_json(field_names, text):
    arr = json.loads(text)
    out = []
    for obj in arr:
        row = []
        for i in range(len(field_names)):
            value = obj.get(key_for(field_names, i), "")
            row.append(value if isinstance(value, str) else str(value))
        out.append(row)
    return out


def import_json(text):
    """A JSON file taken in as a new database: fields are the
    union of keys in first-appearance order; values stringified
    (numbers/bools as their JSON spelling, null as empty)."""
    arr = json.loads(text)
    fields = []
    for obj in arr:
        for key in obj.keys():
            if key not in fields:
                fields.append(key)
    records = []
    for obj in arr:
        row = []
        for name in fields:
            value = obj.get(name, "")
            if value is None:
                row.append("")
            elif isinstance(value, bool):
                row.append("true" if value else "false")
            elif isinstance(value, (int, float)):
                row.append(json.dumps(value))
            else:
                row.append(str(value))
        records.append(row)
    return fields, records


def main():
    failures = []

    def check(label, cond, extra=""):
        if cond:
            print(f"  ok  {label}")
        else:
            failures.append(label)
            print(f"  NG  {label} {extra}")

    print("== round trip ==")
    fields = ["名前", "値段", "メモ"]
    records = [
        ["りんご", "100", "甘い, 赤い"],
        ["みかん", "80", "「引用」と\n改行"],
        ["", "", ""],
    ]
    text = records_to_json(fields, records)
    check("round trip", records_from_json(fields, text) == records)
    check("is a JSON array of objects",
          text.lstrip().startswith("[") and '"名前"' in text)

    print("== duplicate field names ==")
    dup_fields = ["項目", "項目", "項目"]
    dup_records = [["a", "b", "c"], ["1", "2", "3"]]
    dup_text = records_to_json(dup_fields, dup_records)
    check("keys disambiguated",
          '"項目"' in dup_text and '"項目 (2)"' in dup_text and '"項目 (3)"' in dup_text,
          dup_text)
    check("dup round trip", records_from_json(dup_fields, dup_text) == dup_records)

    print("== fuzz round trip ==")
    rng = random.Random(42)
    alphabet = list("ab ,\"\n「」\\") + ["あ", "🍎"]
    ok = True
    for trial in range(500):
        nfields = rng.randint(1, 5)
        fnames = ["".join(rng.choice("xyz") for _ in range(rng.randint(1, 3)))
                  for _ in range(nfields)]
        nrec = rng.randint(0, 6)
        recs = [["".join(rng.choice(alphabet) for _ in range(rng.randint(0, 8)))
                 for _ in range(nfields)] for _ in range(nrec)]
        if records_from_json(fnames, records_to_json(fnames, recs)) != recs:
            ok = False
            print("  fuzz mismatch:", fnames, recs)
            break
    check("500 fuzz cases", ok)

    print("== missing keys and width ==")
    partial = '[{"名前": "x"}]'
    check("missing keys read empty",
          records_from_json(fields, partial) == [["x", "", ""]])
    short = records_to_json(fields, [["only"]])
    check("short rows padded", records_from_json(fields, short) == [["only", "", ""]])

    print("== import ==")
    src = '[{"名前": "a", "値段": 100}, {"名前": "b", "在庫": true, "値段": null}]'
    f2, r2 = import_json(src)
    check("import fields union order", f2 == ["名前", "値段", "在庫"], str(f2))
    check("import values",
          r2 == [["a", "100", ""], ["b", "", "true"]], str(r2))

    print()
    if failures:
        print(f"FAILED: {len(failures)} -> {failures}")
        return 1
    print("ALL PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
