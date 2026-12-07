#!/usr/bin/env python3
"""Reference mirror of MeshSend.kt (spec item 202): the
transmit side of the Meshtastic MQTT monitor — a virtual
own node that builds ServiceEnvelope uplinks exactly as the
proven C++ implementation in MeshtastiQuest does
(meshsend.cpp): MeshPacket fields 1 from / 2 to (fixed32),
3 channel hash (varint), 5 encrypted (bytes), 6 id
(fixed32), 9 hop_limit = 3, 15 hop_start = 3; envelope
fields 1 packet, 2 channel_id = channel NAME, 3 gateway_id
= own node label; topic msh/<region>/2/e/<name>/<label>.

Verification is a round trip through the INDEPENDENT
receive mirror (meshtastic_test.py), which itself passes
against real captured traffic: what the encoder builds,
the decoder must read back field for field.
"""

import struct
import sys

sys.path.insert(0, ".")
import meshtastic_test as rx

DEFAULT_KEY = rx.DEFAULT_KEY

BROADCAST = 0xFFFFFFFF
TEXT_MESSAGE_APP = 1
NODEINFO_APP = 4
MAX_TEXT_BYTES = 200


# ---- protobuf writer (mirror of MeshSend.kt) ----

def put_varint(out: bytearray, value: int):
    while True:
        b = value & 0x7F
        value >>= 7
        if value:
            out.append(b | 0x80)
        else:
            out.append(b)
            return


def put_tag(out: bytearray, field: int, wire: int):
    put_varint(out, (field << 3) | (wire & 7))


def put_varint_field(out: bytearray, field: int, value: int):
    put_tag(out, field, 0)
    put_varint(out, value)


def put_fixed32_field(out: bytearray, field: int, value: int):
    put_tag(out, field, 5)
    out += struct.pack("<I", value & 0xFFFFFFFF)


def put_bytes_field(out: bytearray, field: int, data: bytes):
    put_tag(out, field, 2)
    put_varint(out, len(data))
    out += data


def put_string_field(out: bytearray, field: int, s: str):
    put_bytes_field(out, field, s.encode("utf-8"))


# ---- message builders ----

def encode_data(portnum: int, payload: bytes) -> bytes:
    out = bytearray()
    put_varint_field(out, 1, portnum)
    put_bytes_field(out, 2, payload)
    return bytes(out)


def encode_user(node_id: str, long_name: str, short_name: str) -> bytes:
    out = bytearray()
    put_string_field(out, 1, node_id)
    put_string_field(out, 2, long_name)
    put_string_field(out, 3, short_name)
    return bytes(out)


def node_label(num: int) -> str:
    return "!%08x" % (num & 0xFFFFFFFF)


def build_uplink(region, channel_name, key, from_num, data, packet_id):
    """Returns (topic, envelope bytes)."""
    cipher = rx.decrypt_packet_data(data, packet_id, from_num, key)
    h = rx.channel_hash(channel_name, key) & 0xFF
    packet = bytearray()
    put_fixed32_field(packet, 1, from_num)
    put_fixed32_field(packet, 2, BROADCAST)
    put_varint_field(packet, 3, h)
    put_bytes_field(packet, 5, cipher)
    put_fixed32_field(packet, 6, packet_id)
    put_varint_field(packet, 9, 3)   # hop_limit
    put_varint_field(packet, 15, 3)  # hop_start
    envelope = bytearray()
    put_bytes_field(envelope, 1, bytes(packet))
    put_string_field(envelope, 2, channel_name)
    put_string_field(envelope, 3, node_label(from_num))
    topic = "msh/%s/2/e/%s/%s" % (region, channel_name, node_label(from_num))
    return topic, bytes(envelope)


def build_text_uplink(region, channel_name, key, from_num, text, packet_id):
    raw = text.encode("utf-8")
    if len(raw) > MAX_TEXT_BYTES:
        raise ValueError("text too long: %d bytes" % len(raw))
    return build_uplink(region, channel_name, key, from_num,
                        encode_data(TEXT_MESSAGE_APP, raw), packet_id)


def build_nodeinfo_uplink(region, channel_name, key, from_num,
                          long_name, short_name, packet_id):
    user = encode_user(node_label(from_num), long_name, short_name)
    return build_uplink(region, channel_name, key, from_num,
                        encode_data(NODEINFO_APP, user), packet_id)


def region_of(topic: str) -> str:
    parts = topic.split("/")
    if len(parts) >= 2 and parts[0] == "msh" and parts[1]:
        return parts[1]
    return "JP"


def parse_node_id(text: str):
    """Mirror of Meshtastic.kt parseNodeId (item 206):
    "!" plus 8 hex digits, the "!" optional; the
    unsigned 32-bit node number, or None."""
    s = text.strip()
    if s.startswith("!"):
        s = s[1:]
    if len(s) != 8:
        return None
    if any(c not in "0123456789abcdefABCDEF" for c in s):
        return None
    v = int(s, 16)
    return v if 1 <= v <= 0xFFFFFFFF else None


def main():
    failures = []

    def check(label, cond, extra=""):
        print(("PASS " if cond else "FAIL ") + label + (" " + extra if extra and not cond else ""))
        if not cond:
            failures.append(label)

    from_num = 0x1A2B3C4D
    pid = 0x01020304

    # --- text uplink on the public channel ---
    topic, env = build_text_uplink("JP", "LongFast", DEFAULT_KEY,
                                   from_num, "テスト送信", pid)
    check("topic shape", topic == "msh/JP/2/e/LongFast/!1a2b3c4d", topic)
    keys = {rx.channel_hash("LongFast", DEFAULT_KEY): DEFAULT_KEY}
    dec = rx.decode_envelope(env, keys)
    check("envelope channel_id", dec["channel_id"] == "LongFast")
    check("envelope gateway_id", dec["gateway_id"] == "!1a2b3c4d")
    p = dec["packet"]
    check("packet from", p["from"] == from_num)
    check("packet to broadcast", p["to"] == BROADCAST)
    check("packet id", p["id"] == pid)
    check("packet hop_limit", p["hop_limit"] == 3)
    check("packet hop_start", p["hop_start"] == 3)
    check("packet channel hash", p["channel"] == rx.channel_hash("LongFast", DEFAULT_KEY))
    d = dec["data"]
    check("data decoded", d is not None)
    check("data portnum text", d is not None and d["portnum"] == TEXT_MESSAGE_APP)
    check("data text round trip",
          d is not None and d["payload"].decode("utf-8") == "テスト送信")

    # --- nodeinfo uplink ---
    topic2, env2 = build_nodeinfo_uplink("JP", "LongFast", DEFAULT_KEY,
                                         from_num, "SCRIPTORIUM 3c4d", "3C4D", pid + 1)
    dec2 = rx.decode_envelope(env2, keys)
    d2 = dec2["data"]
    check("nodeinfo portnum", d2 is not None and d2["portnum"] == NODEINFO_APP)
    user = rx.parse_user(d2["payload"]) if d2 else {}
    check("nodeinfo id", user.get("id") == "!1a2b3c4d")
    check("nodeinfo long", user.get("long_name") == "SCRIPTORIUM 3c4d")
    check("nodeinfo short", user.get("short_name") == "3C4D")

    # --- private channel with a shorthand PSK ---
    key_jpeq = rx.expand_psk(b"\x11")
    check("jpeq hash is 28", rx.channel_hash("JPEQ", key_jpeq) == 28)
    topic3, env3 = build_text_uplink("JP", "JPEQ", key_jpeq,
                                     from_num, "図書館から", pid + 2)
    check("jpeq topic", topic3 == "msh/JP/2/e/JPEQ/!1a2b3c4d", topic3)
    dec3 = rx.decode_envelope(env3, {28: key_jpeq})
    check("jpeq text round trip",
          dec3["data"] is not None and dec3["data"]["payload"].decode("utf-8") == "図書館から")
    dec3w = rx.decode_envelope(env3, keys)
    check("wrong key does not yield the text",
          dec3w["data"] is None or dec3w["data"]["payload"].decode("utf-8", "replace") != "図書館から")

    # --- text length guard counts BYTES, not characters ---
    try:
        build_text_uplink("JP", "LongFast", DEFAULT_KEY, from_num,
                          "あ" * 67, pid)  # 201 bytes
        check("201-byte text refused", False)
    except ValueError:
        check("201-byte text refused", True)
    try:
        build_text_uplink("JP", "LongFast", DEFAULT_KEY, from_num,
                          "あ" * 66, pid)  # 198 bytes
        check("198-byte text accepted", True)
    except ValueError:
        check("198-byte text accepted", False)

    # --- typed node id parsing (item 206) ---
    check("node id with bang", parse_node_id("!d73f1fb8") == 0xD73F1FB8)
    check("node id bare", parse_node_id("d73f1fb8") == 0xD73F1FB8)
    check("node id upper + spaces",
          parse_node_id("  !D73F1FB8 ") == 0xD73F1FB8)
    check("node id max", parse_node_id("!ffffffff") == 0xFFFFFFFF)
    check("node id zero refused", parse_node_id("!00000000") is None)
    check("node id short refused", parse_node_id("!d73f1fb") is None)
    check("node id long refused", parse_node_id("!d73f1fb80") is None)
    check("node id non-hex refused", parse_node_id("!d73f1fg8") is None)
    check("node id empty refused", parse_node_id("") is None)
    check("node id bang only refused", parse_node_id("!") is None)

    # --- region from the subscription topic ---
    check("region JP", region_of("msh/JP/#") == "JP")
    check("region EU_868", region_of("msh/EU_868/#") == "EU_868")
    check("region fallback", region_of("something/else") == "JP")

    print()
    if failures:
        print("FAILED: %d" % len(failures))
        return 1
    print("ALL PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
