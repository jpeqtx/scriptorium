# Mirror tests for the card DB audit fixes (items 131/132).
# Pure decision logic only: rename maintenance, name-anchor
# resolution, backup fallback choice, sort remapping, and
# the format-conversion ordering invariant.

# --- rename: formulas follow, bracketed refs only ---
def rename_formula(f, old, new):
    return f.replace(f"[{old}]", f"[{new}]") if f"[{old}]" in f else f

assert rename_formula("[単価]*[数量]", "単価", "価格") == "[価格]*[数量]"
assert rename_formula("[単価2]+1", "単価", "価格") == "[単価2]+1"  # no partial hit
assert rename_formula("SUM([a],[b])", "a", "x") == "SUM([x],[b])"

# --- name-anchor resolution prefers the name ---
def key_index(link_key_name, link_key_field, t_fields):
    if link_key_name:
        return t_fields.index(link_key_name) if link_key_name in t_fields else -1
    return link_key_field

T = ["名前", "生年", "没年"]
assert key_index("没年", 0, T) == 2          # name wins over stale index
assert key_index("", 1, T) == 1             # index fallback (old schemas)
assert key_index("不明", 0, T) == -1         # named field gone -> no target
# target fields reordered: the name anchor still finds the column
T2 = ["没年", "名前", "生年"]
assert key_index("名前", 0, T2) == 1

# --- readBest: main file, else .bak when it parses ---
def read_best(primary, bak, parseable):
    if primary is not None and parseable(primary):
        return primary
    if bak is not None and parseable(bak):
        return bak
    return primary

import json
def json_ok(b):
    try:
        json.loads(b.decode("utf-8")); return True
    except Exception:
        return False

good = b'{"dbs": []}'
bad = b'{"dbs": ['
assert read_best(good, bad, json_ok) == good
assert read_best(bad, good, json_ok) == good      # truncated main -> backup
assert read_best(None, good, json_ok) == good     # missing main -> backup
assert read_best(bad, bad, json_ok) == bad        # nothing better available

# CSV completeness: our writer always ends with a newline
def csv_ok(b):
    t = b.decode("utf-8", "replace")
    return t == "" or t.endswith("\n")
assert csv_ok("a,b\n1,2\n".encode())
assert not csv_ok("a,b\n1,2".encode())            # cut short mid-write
assert read_best("a,b\n1,2".encode(), "a,b\n1,2\n".encode(), csv_ok) == "a,b\n1,2\n".encode()

# --- sort remap on field move/delete ---
def remap_swap(s, a, b):
    return b if s == a else (a if s == b else s)
def remap_delete(s, i):
    return -1 if s == i else (s - 1 if s > i else s)
assert remap_swap(2, 2, 3) == 3 and remap_swap(3, 2, 3) == 2 and remap_swap(0, 2, 3) == 0
assert remap_delete(2, 2) == -1 and remap_delete(3, 2) == 2 and remap_delete(1, 2) == 1

# --- conversion ordering: crash at any step stays consistent ---
# state: (registry_format, {files}); consistent = registry points at an existing file
def consistent(state):
    fmt, files = state
    return fmt in files
# NEW order: write new file -> flip registry -> delete old
s = ("csv", {"csv"})
s = (s[0], s[1] | {"json"}); assert consistent(s)   # crash after write
s = ("json", s[1]);          assert consistent(s)   # crash after flip
s = (s[0], s[1] - {"csv"});  assert consistent(s)   # done
# OLD order: flip registry -> write new file (the bug)
s = ("csv", {"csv"})
s = ("json", s[1]);          assert not consistent(s)  # crash here = empty DB

print("carddb_audit_test: ALL OK")
