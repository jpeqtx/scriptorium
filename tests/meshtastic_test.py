#!/usr/bin/env python3
"""Meshtastic layered decode — reference implementation + battery.

Layers: MQTT payload = ServiceEnvelope protobuf -> MeshPacket
protobuf -> Data protobuf (or AES-CTR-encrypted Data) -> app
payload by portnum.

Facts verified against upstream sources on 2026-11-26:
- Official Meshtastic security documentation and the firmware's
  CryptoEngine description: channel encryption is AES-CTR; the
  16-byte nonce is packet id (u64 LE) || sender node (u32 LE) ||
  block counter (u32, starts 0, big-endian in the last 4 bytes);
  the default key (PSK shorthand 1, "AQ==") is
  d4f1bb3a20290759f0bcffabcf4e6901; the channel hash is
  xor(name bytes) ^ xor(key bytes), with the preset name used
  when the channel name is empty (LongFast -> 0x08).
- Field numbers below were confirmed by parsing a real captured
  ServiceEnvelope (a Malla packet record) and matching every
  decoded value against the record's own table.

Run: python3 meshtastic_test.py
"""

import struct
import subprocess
import sys

DEFAULT_KEY = bytes.fromhex("d4f1bb3a20290759f0bcffabcf4e6901")

PORTNUMS = {
    0: "UNKNOWN_APP", 1: "TEXT_MESSAGE_APP", 2: "REMOTE_HARDWARE_APP",
    3: "POSITION_APP", 4: "NODEINFO_APP", 5: "WAYPOINT_APP",
    6: "WAYPOINT_REPLY_APP", 7: "DETECTION_SENSOR_APP",
    8: "ALERT_APP", 9: "REPLY_APP", 10: "IP_TUNNEL_APP",
    11: "PAXCOUNTER_APP", 32: "ROUTING_APP", 33: "ADMIN_APP",
    34: "AUDIO_APP", 64: "SERIAL_APP", 65: "STORE_FORWARD_APP",
    66: "RANGE_TEST_APP", 67: "TELEMETRY_APP", 68: "ZPS_APP",
    69: "SIMULATOR_APP", 70: "TRACEROUTE_APP", 71: "NEIGHBORINFO_APP",
    72: "ATAK_PLUGIN", 73: "MAP_REPORT_APP", 74: "POWERSTRESS_APP",
    75: "RETICULUM_TUNNEL_APP", 76: "CAYENNE_APP", 77: "PRIVATE_APP",
}


# ---- generic protobuf reader ---------------------------------------

def read_varint(buf, pos):
    result = 0
    shift = 0
    while True:
        b = buf[pos]
        pos += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            return result, pos
        shift += 7


def parse_fields(buf):
    """Yield (field_number, wire_type, value) where value is an
    int for varint, bytes for length-delimited/fixed."""
    pos = 0
    out = []
    while pos < len(buf):
        tag, pos = read_varint(buf, pos)
        field, wire = tag >> 3, tag & 7
        if wire == 0:
            value, pos = read_varint(buf, pos)
        elif wire == 2:
            length, pos = read_varint(buf, pos)
            value = buf[pos:pos + length]
            pos += length
        elif wire == 5:
            value = buf[pos:pos + 4]
            pos += 4
        elif wire == 1:
            value = buf[pos:pos + 8]
            pos += 8
        else:
            raise ValueError(f"bad wire type {wire}")
        out.append((field, wire, value))
    return out


def get(fields, number, default=None):
    for f, w, v in fields:
        if f == number:
            return v
    return default


def fixed32(fields, number, default=0):
    v = get(fields, number)
    if v is None:
        return default
    return struct.unpack("<I", v)[0]


def fixed32_float(fields, number, default=0.0):
    v = get(fields, number)
    if v is None:
        return default
    return struct.unpack("<f", v)[0]


def signed32(value):
    value &= 0xFFFFFFFFFFFFFFFF
    if value >= (1 << 63):
        value -= (1 << 64)
    return value


# ---- Meshtastic layers ----------------------------------------------

def channel_hash(name, key):
    h = 0
    for b in name.encode():
        h ^= b
    for b in key:
        h ^= b
    return h


def expand_psk(psk_bytes):
    """ChannelSettings psk semantics: empty = no encryption;
    1 byte = shorthand into the default key (0 = none, 1 =
    default, n = default with last byte += n-1); otherwise the
    raw key (16 = AES-128, 32 = AES-256)."""
    if len(psk_bytes) == 0:
        return None
    if len(psk_bytes) == 1:
        n = psk_bytes[0]
        if n == 0:
            return None
        key = bytearray(DEFAULT_KEY)
        key[-1] = (key[-1] + (n - 1)) & 0xFF
        return bytes(key)
    return psk_bytes


def aes_ctr(key, nonce, data):
    """AES-CTR via the openssl CLI (the VM has no python crypto
    module). Counter is the last 4 nonce bytes, big-endian —
    identical to a full-width increment for packet sizes."""
    algo = "aes-128-ctr" if len(key) == 16 else "aes-256-ctr"
    proc = subprocess.run(
        ["openssl", "enc", "-" + algo, "-K", key.hex(), "-iv", nonce.hex()],
        input=data, capture_output=True)
    if proc.returncode != 0:
        raise RuntimeError(proc.stderr.decode())
    return proc.stdout


def decrypt_packet_data(encrypted, packet_id, from_node, key):
    nonce = struct.pack("<Q", packet_id) + struct.pack("<I", from_node) + b"\x00\x00\x00\x00"
    return aes_ctr(key, nonce, encrypted)


def parse_data(buf):
    fields = parse_fields(buf)
    return {
        "portnum": get(fields, 1, 0),
        "payload": get(fields, 2, b""),
        "want_response": bool(get(fields, 3, 0)),
        "request_id": get(fields, 6, 0),
        "reply_id": get(fields, 7, 0),
    }


def parse_mesh_packet(buf):
    fields = parse_fields(buf)
    packet = {
        "from": fixed32(fields, 1),
        "to": fixed32(fields, 2),
        "channel": get(fields, 3, 0),
        "decoded": get(fields, 4),
        "encrypted": get(fields, 5),
        "id": fixed32(fields, 6),
        "rx_time": fixed32(fields, 7),
        "rx_snr": fixed32_float(fields, 8),
        "hop_limit": get(fields, 9, 0),
        "want_ack": bool(get(fields, 10, 0)),
        "rx_rssi": signed32(get(fields, 12, 0)),
        "via_mqtt": bool(get(fields, 14, 0)),
        "hop_start": get(fields, 15, 0),
        "pki_encrypted": bool(get(fields, 17, 0)),
        "relay_node": get(fields, 19, 0),
    }
    return packet


def parse_envelope(buf):
    fields = parse_fields(buf)
    packet_bytes = get(fields, 1, b"")
    return {
        "packet": parse_mesh_packet(packet_bytes),
        "channel_id": get(fields, 2, b"").decode("utf-8", "replace"),
        "gateway_id": get(fields, 3, b"").decode("utf-8", "replace"),
    }


def parse_user(buf):
    fields = parse_fields(buf)
    return {
        "id": get(fields, 1, b"").decode("utf-8", "replace"),
        "long_name": get(fields, 2, b"").decode("utf-8", "replace"),
        "short_name": get(fields, 3, b"").decode("utf-8", "replace"),
    }


def parse_position(buf):
    fields = parse_fields(buf)
    lat_i = struct.unpack("<i", get(fields, 1, b"\x00" * 4))[0] \
        if get(fields, 1) is not None else None
    lon_i = struct.unpack("<i", get(fields, 2, b"\x00" * 4))[0] \
        if get(fields, 2) is not None else None
    return {
        "latitude": lat_i / 1e7 if lat_i is not None else None,
        "longitude": lon_i / 1e7 if lon_i is not None else None,
        "altitude": get(fields, 3),
        "time": fixed32(fields, 4),
    }


def decode_envelope(buf, keys_by_hash):
    """Full layered decode. keys_by_hash: {channel_hash: key}."""
    env = parse_envelope(buf)
    packet = env["packet"]
    data = None
    note = ""
    if packet["decoded"] is not None:
        data = parse_data(packet["decoded"])
    elif packet["encrypted"] is not None:
        if packet["pki_encrypted"]:
            note = "PKI encrypted (cannot decode)"
        else:
            key = keys_by_hash.get(packet["channel"])
            if key is None:
                note = "no key for channel hash %d" % packet["channel"]
            else:
                plain = decrypt_packet_data(
                    packet["encrypted"], packet["id"], packet["from"], key)
                try:
                    data = parse_data(plain)
                except Exception:
                    note = "decryption did not yield a Data message"
    env["data"] = data
    env["note"] = note
    return env


# ---- fixtures: real captured traffic --------------------------------

# ServiceEnvelope captured from the public mesh (Malla record
# #1554728): SFNarrow channel, TRACEROUTE_APP, gateway !d09df61e.
REAL_ENVELOPE = bytes.fromhex(
    "0a620d50eea7b2157c842a4e18202a242ead5236e2530312254b58981f4dc9975db766b926"
    "0d8331b84676a27f37a64c826539c535b5b382f93dfedd036b45000004414804500160acfff"
    "fffffffffffff01780598019801a80101fd03ff3f9342800401120853464e6172726f771a0"
    "9216430396466363165"
)

# A User (NODEINFO) payload from Malla record #5355026, first 33
# bytes (fields 1-3: id, long_name, short_name — the fields the
# display layer uses; the record's hex as republished lost one
# digit further along, in the public-key field).
REAL_USER = bytes.fromhex(
    "0a09213934396264353762120f4d65736874617374696320643537621a04466c6f77"
)

# A Position payload from Malla record #4495943.
REAL_POSITION = bytes.fromhex(
    "0d0000bc1815000094d4185d25e8f92a6a28037800800100b8010d"
)


def main():
    failures = []

    def check(label, cond, extra=""):
        if cond:
            print(f"  ok  {label}")
        else:
            failures.append(label)
            print(f"  NG  {label} {extra}")

    print("== channel hash ==")
    check("LongFast default hash is 8", channel_hash("LongFast", DEFAULT_KEY) == 8,
          f"got {channel_hash('LongFast', DEFAULT_KEY)}")
    check("SFNarrow default hash is 32", channel_hash("SFNarrow", DEFAULT_KEY) == 32,
          f"got {channel_hash('SFNarrow', DEFAULT_KEY)}")

    print("== psk expansion ==")
    check("empty = no key", expand_psk(b"") is None)
    check("shorthand 1 = default", expand_psk(b"\x01") == DEFAULT_KEY)
    check("shorthand 0 = none", expand_psk(b"\x00") is None)
    k3 = expand_psk(b"\x03")
    check("shorthand 3 = last byte +2",
          k3[:-1] == DEFAULT_KEY[:-1] and k3[-1] == (DEFAULT_KEY[-1] + 2) & 0xFF)
    check("raw 16 bytes pass through", expand_psk(b"\x11" * 16) == b"\x11" * 16)

    print("== real envelope ==")
    env = parse_envelope(REAL_ENVELOPE)
    p = env["packet"]
    check("channel_id", env["channel_id"] == "SFNarrow", env["channel_id"])
    check("gateway_id", env["gateway_id"] == "!d09df61e", env["gateway_id"])
    check("from", p["from"] == 2997349968, str(p["from"]))
    check("to", p["to"] == 1311409276, str(p["to"]))
    check("channel", p["channel"] == 32, str(p["channel"]))
    check("hop_limit", p["hop_limit"] == 4, str(p["hop_limit"]))
    check("hop_start", p["hop_start"] == 5, str(p["hop_start"]))
    check("rx_snr", abs(p["rx_snr"] - 8.25) < 0.001, str(p["rx_snr"]))
    check("rx_rssi", p["rx_rssi"] == -84, str(p["rx_rssi"]))
    check("want_ack", p["want_ack"] is True)
    check("rx_time", p["rx_time"] == 1795415550, str(p["rx_time"]))
    check("relay_node", p["relay_node"] == 152, str(p["relay_node"]))
    check("encrypted present", p["encrypted"] is not None and len(p["encrypted"]) == 36)
    check("packet id nonzero", p["id"] != 0, str(p["id"]))

    print("== decrypt the real packet (default key) ==")
    keys = {channel_hash("SFNarrow", DEFAULT_KEY): DEFAULT_KEY,
            channel_hash("LongFast", DEFAULT_KEY): DEFAULT_KEY}
    decoded = decode_envelope(REAL_ENVELOPE, keys)
    data = decoded["data"]
    check("decodes to a Data message", data is not None, decoded["note"])
    if data is not None:
        check("portnum is TRACEROUTE_APP (70)", data["portnum"] == 70,
              f"got {data['portnum']}")
        check("payload nonempty", len(data["payload"]) > 0)

    print("== user / position payloads ==")
    user = parse_user(REAL_USER)
    check("user long_name", user["long_name"] == "Meshtastic d57b", user["long_name"])
    check("user short_name", user["short_name"] == "Flow", user["short_name"])
    check("user id", user["id"].startswith("!"), user["id"])
    pos = parse_position(REAL_POSITION)
    check("latitude plausible", pos["latitude"] is not None and 40.0 < pos["latitude"] < 43.0,
          str(pos["latitude"]))
    check("longitude plausible", pos["longitude"] is not None and -75.0 < pos["longitude"] < -72.0,
          str(pos["longitude"]))

    print("== synthetic encrypted text round-trip ==")
    # Build Data{portnum=1, payload="Hello mesh"} by hand, encrypt
    # it as a sender would, wrap in packet + envelope, decode.
    payload = "Hello mesh".encode()
    data_bytes = b"\x08\x01\x12" + bytes([len(payload)]) + payload
    packet_id = 0x11223344
    from_node = 0xAABBCCDD
    cipher = aes_ctr(DEFAULT_KEY,
                     struct.pack("<Q", packet_id) + struct.pack("<I", from_node) + b"\x00" * 4,
                     data_bytes)
    packet_bytes = (
        b"\x0d" + struct.pack("<I", from_node)
        + b"\x15" + struct.pack("<I", 0xFFFFFFFF)
        + b"\x18" + bytes([channel_hash("LongFast", DEFAULT_KEY)])
        + b"\x2a" + bytes([len(cipher)]) + cipher
        + b"\x35" + struct.pack("<I", packet_id)
    )
    envelope = (b"\x0a" + bytes([len(packet_bytes)]) + packet_bytes
                + b"\x12\x08LongFast" + b"\x1a\x09!aabbccdd")
    out = decode_envelope(envelope, keys)
    check("synthetic decodes", out["data"] is not None, out["note"])
    if out["data"] is not None:
        check("synthetic portnum text", out["data"]["portnum"] == 1)
        check("synthetic text", out["data"]["payload"] == payload)

    print()
    if failures:
        print(f"FAILED: {len(failures)} -> {failures}")
        return 1
    print("ALL PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
