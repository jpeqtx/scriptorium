# Mirror of CardDbStore.recoverSchema (item 126): field
# names rebuilt from the records file itself.
import csv, io, json

def recover_csv(text):
    rows = list(csv.reader(io.StringIO(text)))
    if not rows:
        return []
    header = rows[0]
    if all(h == "" for h in header):
        return []
    return [h if h else "項目" for h in header]

def recover_json(text):
    arr = json.loads(text)
    for o in arr:
        if isinstance(o, dict):
            return list(o.keys())
    return []

# CSV header becomes the field names.
assert recover_csv("見出し,品詞,定義,同義語\n夜半,名詞,夜の12時,夜深\n") == \
    ["見出し", "品詞", "定義", "同義語"]
# A wiped file (blank lines only) recovers nothing.
assert recover_csv("\n\n") == []
assert recover_csv("") == []
# An empty header cell gets the fallback name.
assert recover_csv("a,,c\n1,2,3\n") == ["a", "項目", "c"]
# JSON: keys of the first object.
assert recover_json('[{"用語":"推敲","読み":"すいこう"},{"用語":"校正"}]') == ["用語", "読み"]
assert recover_json('[]') == []
# The save guard: never save when fields are empty but
# records remain.
def may_save(fields, records):
    return not (len(fields) == 0 and len(records) > 0)
assert may_save([], [["x"]]) is False
assert may_save([], []) is True
assert may_save(["a"], [["x"]]) is True
print("carddb_schema_recovery_test: all OK")
