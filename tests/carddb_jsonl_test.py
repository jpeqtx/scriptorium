# Mirror of CardDbStore.parseImportJsonLines (spec item 119):
# the field set is the key set most lines share; stray lines
# (license headers) and unparseable lines are skipped; array
# values are joined with 、 recursively.

import json


def stringify(v):
    if v is None:
        return ""
    if isinstance(v, str):
        return v
    if isinstance(v, list):
        return "、".join(stringify(x) for x in v)
    if isinstance(v, bool):
        return "true" if v else "false"
    return str(v)


def parse_import_json_lines(text):
    objs = []
    for line in text.splitlines():
        t = line.strip()
        if not t:
            continue
        try:
            objs.append(json.loads(t))
        except Exception:
            pass
    if not objs:
        return [], []
    counts = {}
    modal_keys, modal_count = [], -1
    for o in objs:
        keys = list(o.keys())
        sig = "\x01".join(sorted(keys))
        counts[sig] = counts.get(sig, 0) + 1
        if counts[sig] > modal_count:
            modal_count = counts[sig]
            modal_keys = keys
    modal_sig = "\x01".join(sorted(modal_keys))
    records = []
    for o in objs:
        if "\x01".join(sorted(o.keys())) != modal_sig:
            continue
        records.append([stringify(o.get(name)) for name in modal_keys])
    return modal_keys, records


SAMPLE = "\n".join([
    '{"author":"Someone","license":"long text","url":"https://example.org"}',
    '{"id":"w1","item":"夜半","pos":"n","glosses":["夜の12時。","夜中。"],'
    '"synonyms":["真夜中","深夜"],"synonyms2":[["真夜中"],["深夜"]]}',
    '{"id":"w2","item":"骨膜","pos":"n","glosses":["骨の表面の膜。"],'
    '"synonyms":[],"synonyms2":[[]]}',
    'this line is not json',
    '{"id":"w3","item":"応じる","pos":"v","glosses":["反応する。"],'
    '"synonyms":["応える"],"synonyms2":[["応える"]]}',
])

fields, records = parse_import_json_lines(SAMPLE)
assert fields == ["id", "item", "pos", "glosses", "synonyms", "synonyms2"], fields
assert len(records) == 3, records  # license line and junk line skipped
assert records[0] == ["w1", "夜半", "n", "夜の12時。、夜中。",
                      "真夜中、深夜", "真夜中、深夜"], records[0]
assert records[1][4] == "" and records[1][5] == ""
assert records[2][3] == "反応する。"

# Empty input yields no fields (the caller shows an error).
assert parse_import_json_lines("") == ([], [])
assert parse_import_json_lines('{"only":"one"}') == (["only"], [["one"]])

print("carddb_jsonl_test: all OK")
