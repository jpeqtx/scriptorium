#!/usr/bin/env python3
"""Reference battery for the Meshtastic MQTT plaintext
(JSON topic) messages — Meshtastic.kt's parseJsonMessage
mirrors this.

Gateways publish decoded, plaintext copies of packets as
JSON on msh/<region>/2/json/<channel>/<gateway>, and their
own state as plain text on msh/<region>/2/stat/<gateway>.
A subscriber to msh/<region>/# receives both alongside the
protobuf envelopes; both must be shown, not dropped.
"""
import json
import sys


def json_channel_name(topic):
    parts = topic.split('/')
    for i, seg in enumerate(parts):
        if seg == 'json' and i + 1 < len(parts):
            return parts[i + 1]
    return None


def stat_gateway(topic):
    parts = topic.split('/')
    for i, seg in enumerate(parts):
        if seg == 'stat' and i + 1 < len(parts):
            return parts[i + 1]
    return None


def parse_json_message(topic, payload):
    channel = json_channel_name(topic)
    if channel is None:
        return None
    try:
        root = json.loads(payload.decode('utf-8'))
    except Exception:
        return None
    if not isinstance(root, dict):
        return None
    sender = root.get('sender', '')
    from_num = root.get('from')
    if from_num is None:
        if isinstance(sender, str) and sender.startswith('!'):
            try:
                from_num = int(sender[1:], 16)
            except ValueError:
                from_num = 0
        else:
            from_num = 0
    p = root.get('payload') if isinstance(root.get('payload'), dict) else {}
    lat = lon = None
    if 'latitude_i' in p and 'longitude_i' in p:
        lat = p['latitude_i'] / 1e7
        lon = p['longitude_i'] / 1e7
    elif 'latitude' in p and 'longitude' in p:
        lat = float(p['latitude'])
        lon = float(p['longitude'])
    return {
        'channel': channel,
        'from': int(from_num),
        'to': int(root.get('to', 0xFFFFFFFF)),
        'id': int(root.get('id', 0)),
        'type': root.get('type', ''),
        'text': p.get('text', '') if isinstance(p.get('text', ''), str) else '',
        'long_name': p.get('longname', ''),
        'short_name': p.get('shortname', ''),
        'lat': lat, 'lon': lon,
        'reply_id': int(p.get('reply_id', 0)),
    }


def run():
    fails = 0
    topic = 'msh/JP/2/json/LongFast/!aabbccdd'
    msg = json.dumps({
        'id': 123456, 'timestamp': 1700000000, 'to': 4294967295,
        'from': 286331153, 'sender': '!11112222', 'channel': 0,
        'type': 'text', 'payload': {'text': 'こんにちは'},
    }).encode()
    reply = parse_json_message(topic, json.dumps({
        'id': 123457, 'to': 286331153, 'from': 999,
        'type': 'text',
        'payload': {'text': '了解', 'reply_id': 123456},
    }).encode())
    assert reply is not None and reply['reply_id'] == 123456, reply
    plain = parse_json_message(topic, msg)
    assert plain is not None and plain['reply_id'] == 0, plain
    got = parse_json_message(topic, msg)
    if got is None or got['text'] != 'こんにちは' or got['channel'] != 'LongFast' \
            or got['from'] != 286331153 or got['id'] != 123456:
        fails += 1
        print('FAIL text', got)
    ni = json.dumps({
        'id': 7, 'from': 99, 'type': 'nodeinfo',
        'payload': {'id': '!00000063', 'longname': '山のノード',
                    'shortname': 'YAMA'},
    }).encode()
    got = parse_json_message('msh/JP/2/json/JPCHAT/!01020304', ni)
    if got is None or got['long_name'] != '山のノード' or got['channel'] != 'JPCHAT':
        fails += 1
        print('FAIL nodeinfo', got)
    pos = json.dumps({
        'id': 8, 'from': 99, 'type': 'position',
        'payload': {'latitude_i': 356800000, 'longitude_i': 1397000000,
                    'altitude': 42},
    }).encode()
    got = parse_json_message(topic, pos)
    if got is None or abs(got['lat'] - 35.68) > 1e-6 or abs(got['lon'] - 139.7) > 1e-6:
        fails += 1
        print('FAIL position', got)
    if parse_json_message('msh/JP/2/e/LongFast/!aabbccdd', msg) is not None:
        fails += 1
        print('FAIL protobuf topic must not parse as json')
    if parse_json_message(topic, b'not json') is not None:
        fails += 1
        print('FAIL garbage')
    if stat_gateway('msh/JP/2/stat/!aabbccdd') != '!aabbccdd':
        fails += 1
        print('FAIL stat gateway')
    if stat_gateway(topic) is not None:
        fails += 1
        print('FAIL stat on json topic')
    print('fails:', fails)
    return 1 if fails else 0


if __name__ == '__main__':
    sys.exit(run())
