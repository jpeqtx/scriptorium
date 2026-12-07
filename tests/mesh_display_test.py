#!/usr/bin/env python3
"""Reference mirror for the monitor display rules (spec item 83):
packet-kind classification and its default visibility, reply
destination labels, and the serial console's per-line timestamp
stamping. Counterparts: MonitorService.kt (kindOf / replyLabel /
noteSender), MeshtasticActivity.kt (kindVisible defaults),
SerialActivity.kt (stampLines)."""

# ---- kind classification (MonitorHub) ----

def kind_of_portnum(portnum, has_data):
    if not has_data:
        return "other"          # encrypted / undecryptable
    return {1: "text", 4: "nodeinfo", 3: "position", 67: "telemetry"}.get(
        portnum, "other")

def kind_of_json(type_):
    return {"text": "text", "nodeinfo": "nodeinfo",
            "position": "position"}.get(type_, "other")

# ---- default visibility (MeshtasticActivity) ----

DEFAULTS = {"text": True, "nodeinfo": False, "position": False,
            "telemetry": False, "other": False}

def kind_visible(kind, switches=None):
    sw = dict(DEFAULTS)
    if switches:
        sw.update(switches)
    return sw[kind]

# ---- reply destination label ----

def reply_label(reply_id, packet_senders, node_names):
    target = packet_senders.get(reply_id)
    if target is None:
        return "#%08x" % reply_id
    return node_names.get(target, "!%08x" % target)

# ---- serial timestamp stamping (SerialActivity.stampLines) ----

class Stamper:
    def __init__(self, enabled, clock):
        self.enabled = enabled
        self.clock = clock      # callable returning "HH:mm:ss"
        self.at_start = True

    def feed(self, text):
        if not self.enabled:
            return text
        out = []
        at = self.at_start
        for c in text:
            if at and c not in "\n\r":
                out.append("[%s] " % self.clock())
                at = False
            out.append(c)
            if c == "\n":
                at = True
        self.at_start = at
        return "".join(out)

# ---- row composition (MeshtasticActivity.rowParts/rowView,
# items 88 + 180 + 184 + 208) ----

KNOWN_ELEMENTS = ("time", "channel", "sender")

def parse_order(stored):
    """Mirror of parseElemOrder: unknown keys dropped,
    missing elements appended in the default order."""
    picked = []
    for key in (stored or "").split(","):
        key = key.strip()
        if key in KNOWN_ELEMENTS and key not in picked:
            picked.append(key)
    return picked + [k for k in KNOWN_ELEMENTS if k not in picked]

def compose_row(row, timestamps=True, destination=True, kind_name=True,
                channel=True, name_short=False, avail=100, names=None,
                short_names=None, order=KNOWN_ELEMENTS):
    """Returns (mode, line1, line2). The header joins
    its elements (timestamp, [channel], sender) in the
    reader's chosen order (item 208; item 180's order
    is the default) and item 88's dynamic rule decides
    the shape: the header (every part before the body)
    is measured, and while it fits in 55% of the width
    the body flows on from it on the same line ("flow");
    past that the body drops below the header at the
    full width, rendered as ONE text block with a plain
    line break ("stack", item 208). Non-packet lines,
    and packet rows without a body, stay a single plain
    line ("plain"). The mirror measures in characters;
    the app measures in pixels."""
    from_text = row["from_text"]
    if row.get("from_num"):
        if name_short:
            from_text = (short_names or {}).get(
                row["from_num"],
                (names or {}).get(row["from_num"], from_text))
        elif names:
            from_text = names.get(row["from_num"], from_text)
    time_text = row["time"] if timestamps else ""
    channel_text = ""
    if channel and row["channel_text"]:
        channel_text = "[" + row["channel_text"] + "]"
    sender = ""
    if from_text:
        sender += from_text
        if destination and row["to_text"]:
            sender += " → " + row["to_text"]
        if kind_name and row["kind_name"]:
            sender += "　" + row["kind_name"]
    elements = {"time": time_text, "channel": channel_text,
                "sender": sender}
    header = "　".join(p for p in (elements[k] for k in order) if p)
    if not row["from_text"] or not row["body"]:
        joined = "　".join(p for p in (header, row["body"]) if p)
        return ("plain", joined, "")
    if not header:
        return ("flow", row["body"], "")
    if len(header) > avail * 0.55:
        return ("stack", header + "\n" + row["body"], "")
    return ("flow", header + "　" + row["body"], "")

ROW = {"time": "12:09:37", "from_text": "YN_3", "to_text": "ALL",
       "channel_text": "LongFast", "kind_name": "TEXT_MESSAGE_APP",
       "body": "テスト送信です"}
HDR = "12:09:37　[LongFast]　YN_3 → ALL　TEXT_MESSAGE_APP"
assert compose_row(ROW) == ("flow", HDR + "　テスト送信です", "")
assert compose_row(ROW, destination=False) == \
    ("flow", "12:09:37　[LongFast]　YN_3　TEXT_MESSAGE_APP　テスト送信です", "")
assert compose_row(ROW, kind_name=False) == \
    ("flow", "12:09:37　[LongFast]　YN_3 → ALL　テスト送信です", "")
assert compose_row(ROW, channel=False) == \
    ("flow", "12:09:37　YN_3 → ALL　TEXT_MESSAGE_APP　テスト送信です", "")
assert compose_row(ROW, timestamps=False, destination=False,
                   kind_name=False, channel=False) == \
    ("flow", "YN_3　テスト送信です", "")
STAT = {"time": "12:10:00", "from_text": "", "to_text": "",
        "channel_text": "", "kind_name": "", "body": "gw ゲートウェイ状態: online"}
assert compose_row(STAT) == ("plain", "12:10:00　gw ゲートウェイ状態: online", "")
assert compose_row(STAT, timestamps=False) == \
    ("plain", "gw ゲートウェイ状態: online", "")
# A name learned later renames earlier rows at display time.
NUMROW = dict(ROW, from_text="!1457070d", from_num=0x1457070d)
assert "!1457070d → ALL" in compose_row(NUMROW)[1]
assert "YN_3 → ALL" in compose_row(NUMROW, names={0x1457070d: "YN_3"})[1]
assert "!1457070d → ALL" in compose_row(NUMROW, names={})[1]
# Name style: short name wins in short style, long name is
# the fallback, the node id when neither is known.
assert "YN3 → ALL" in compose_row(
    NUMROW, name_short=True, names={0x1457070d: "YN_3"},
    short_names={0x1457070d: "YN3"})[1]
assert "YN_3 → ALL" in compose_row(
    NUMROW, name_short=True, names={0x1457070d: "YN_3"},
    short_names={})[1]
assert "!1457070d → ALL" in compose_row(NUMROW, name_short=True)[1]
# Item 88's threshold counts the whole header, not the
# sender alone: the same row stacks on a narrower display.
assert compose_row(ROW, avail=80) == ("stack", HDR + "\nテスト送信です", "")
assert compose_row(ROW, avail=100)[0] == "flow"
# A short header (few switches on) flows even when narrow.
assert compose_row(ROW, avail=40, timestamps=False, channel=False,
                   destination=False, kind_name=False) == \
    ("flow", "YN_3　テスト送信です", "")
# Item 208: the reader's order drives the header; the
# body still comes last, and switched-off elements drop
# out wherever they stood in the order.
assert compose_row(ROW, order=("sender", "channel", "time")) == \
    ("flow", "YN_3 → ALL　TEXT_MESSAGE_APP　[LongFast]　12:09:37"
     "　テスト送信です", "")
assert compose_row(ROW, order=("sender", "time", "channel"),
                   channel=False) == \
    ("flow", "YN_3 → ALL　TEXT_MESSAGE_APP　12:09:37　テスト送信です", "")
assert compose_row(ROW, avail=80, order=("sender", "channel", "time")) == \
    ("stack", "YN_3 → ALL　TEXT_MESSAGE_APP　[LongFast]　12:09:37"
     "\nテスト送信です", "")
# Item 208: a stored order can never lose an element.
assert parse_order(None) == ["time", "channel", "sender"]
assert parse_order("") == ["time", "channel", "sender"]
assert parse_order("sender,time") == ["sender", "time", "channel"]
assert parse_order("sender,sender,bogus") == ["sender", "time", "channel"]
assert parse_order(" channel , sender , time ") == \
    ["channel", "sender", "time"]

# ---- checks ----

assert kind_of_portnum(1, True) == "text"
assert kind_of_portnum(67, True) == "telemetry"
assert kind_of_portnum(3, True) == "position"
assert kind_of_portnum(4, True) == "nodeinfo"
assert kind_of_portnum(70, True) == "other"     # traceroute etc.
assert kind_of_portnum(1, False) == "other"    # encrypted
assert kind_of_json("text") == "text"
assert kind_of_json("telemetry") == "other"    # JSON path has no telemetry kind

# Default view: message text only.
assert kind_visible("text")
assert not kind_visible("telemetry")
assert not kind_visible("nodeinfo")
assert not kind_visible("position")
assert not kind_visible("other")
assert kind_visible("telemetry", {"telemetry": True})

# Reply labels: known sender by name, known sender by node id,
# unknown original by packet id.
senders = {0x1111: 0x1457070d}
names = {0x1457070d: "YN_3"}
assert reply_label(0x1111, senders, names) == "YN_3"
assert reply_label(0x1111, senders, {}) == "!1457070d"
assert reply_label(0x9999, senders, names) == "#00009999"

# Stamping: line heads only, state carries across chunks.
times = iter(["10:00:01", "10:00:02", "10:00:03"])
st = Stamper(True, lambda: next(times))
assert st.feed("abc") == "[10:00:01] abc"
assert st.feed("def\nxy") == "def\n[10:00:02] xy"
assert st.feed("z\n") == "z\n"
assert st.feed("\n") == "\n"                    # empty line: no stamp
assert st.feed("w") == "[10:00:03] w"
off = Stamper(False, lambda: "00:00:00")
assert off.feed("abc\ndef") == "abc\ndef"

print("mesh_display_test: all passed")
