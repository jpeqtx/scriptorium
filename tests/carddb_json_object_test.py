# Mirror tests for top-level-object JSON import and
# export (spec item 136), mirroring CardDbStore.
# parseImportJsonObject / jsonValueOf / buildObjectJson.
import json, os

VALUE_TYPES = ["文字列", "数値", "真偽", "null", "配列", "オブジェクト"]

def import_cell(v):
    if v is None: return ("", "null")
    if isinstance(v, str): return (v, "文字列")
    if isinstance(v, bool): return ("true" if v else "false", "真偽")
    if isinstance(v, (int, float)): return (repr(v) if isinstance(v, float) else str(v), "数値")
    if isinstance(v, list): return (json.dumps(v, ensure_ascii=False, separators=(",", ":")), "配列")
    if isinstance(v, dict): return (json.dumps(v, ensure_ascii=False, separators=(",", ":")), "オブジェクト")
    return (str(v), "文字列")

def parse_import_object(text):
    try:
        root = json.loads(text)
    except Exception:
        return None
    if not isinstance(root, dict) or not root:
        return None
    top = list(root.keys())
    sections = any(isinstance(root[k], dict) for k in top)
    if not sections:
        fields = ["キー", "値", "型"]
        records = []
        for k in top:
            value, typ = import_cell(root[k])
            records.append([k, value, typ])
        return ("object", fields, records)
    fields = ["分類", "キー", "値", "型"]
    records = []
    for k in top:
        v = root[k]
        if isinstance(v, dict):
            if not v:
                records.append([k, "", "{}", "オブジェクト"])
                continue
            for sk in v:
                value, typ = import_cell(v[sk])
                records.append([k, sk, value, typ])
        else:
            value, typ = import_cell(v)
            records.append([k, "", value, typ])
    return ("sections", fields, records)

def json_value_of(value, typ):
    if typ == "数値":
        try: return int(value)
        except Exception: pass
        try: return float(value)
        except Exception: return value
    if typ == "真偽": return value == "true"
    if typ == "null": return None
    if typ == "配列":
        try: return json.loads(value)
        except Exception: return value
    if typ == "オブジェクト":
        try: return json.loads(value)
        except Exception: return value
    return value

def build_object_json(fields, records, shape):
    def col(name, pos):
        return fields.index(name) if name in fields else pos
    root = {}
    if shape == "sections":
        secC, keyC, valC, typeC = col("分類", 0), col("キー", 1), col("値", 2), col("型", 3)
        order = []
        for r in records:
            if r[secC] not in order: order.append(r[secC])
        for s in order:
            rows = [r for r in records if r[secC] == s]
            if len(rows) == 1 and rows[0][keyC] == "":
                root[s] = json_value_of(rows[0][valC], rows[0][typeC])
            else:
                sub = {}
                for r in rows:
                    if r[keyC] == "": continue
                    sub[r[keyC]] = json_value_of(r[valC], r[typeC])
                root[s] = sub
    else:
        keyC, valC, typeC = col("キー", 0), col("値", 1), col("型", 2)
        for r in records:
            if r[keyC] == "": continue
            root[r[keyC]] = json_value_of(r[valC], r[typeC])
    return root

def roundtrip(name, text):
    imp = parse_import_object(text)
    assert imp is not None, name
    shape, fields, records = imp
    rebuilt = build_object_json(fields, records, shape)
    assert rebuilt == json.loads(text), name
    return shape, records

# config-style: bools, ints, null, strings, an int array,
# and lookalike strings that must stay strings.
shape, recs = roundtrip("config", json.dumps({
    "USE_MQTT": True, "PORT": 1883, "NAME": "1883",
    "FLAG": "true", "NONE": None, "HOURS": [9, 12, 15],
    "TOPIC": "msh/JP/", "RATIO": 1.5}, ensure_ascii=False))
assert shape == "object"
types = {r[0]: r[2] for r in recs}
assert types == {"USE_MQTT": "真偽", "PORT": "数値", "NAME": "文字列",
                 "FLAG": "文字列", "NONE": "null", "HOURS": "配列",
                 "TOPIC": "文字列", "RATIO": "数値"}, types

# dictionary-style: sections of string maps, one nested
# object value, one scalar at the top level.
shape, recs = roundtrip("dict", json.dumps({
    "pref": {"北海道": "HOKKAIDO", "東京都": "TOKYO"},
    "river": {"天塩川": {"name": "Teshio", "len": 256}},
    "version": 3}, ensure_ascii=False))
assert shape == "sections"
assert ["version", "", "3", "数値"] in recs

# a JSON Lines text is not one object
assert parse_import_object('{"a": 1}\n{"a": 2}') is None
assert parse_import_object('{}') is None
assert parse_import_object('[1,2]') is None

# duplicate keys: last row wins
shape, fields, recs = parse_import_object('{"a": "x"}')
recs.append(["a", "y", "文字列"])
assert build_object_json(fields, recs, shape) == {"a": "y"}

# the real JPEQ files round-trip, when present
base = os.path.expanduser(
    "~/workspace/jpeq/github-upload-2026-11-11/jpeq-tx-system/data")
for fname in ("jpeq_dict.json", "config.example.json"):
    path = os.path.join(base, fname)
    if os.path.exists(path):
        with open(path, encoding="utf-8") as f:
            shape, recs = roundtrip(fname, f.read())
        print(f"{fname}: shape={shape} rows={len(recs)} round-trip OK")

print("carddb_json_object_test: ALL OK")
