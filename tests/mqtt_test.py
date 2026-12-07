#!/usr/bin/env python3
"""Reference battery for the minimal MQTT 3.1.1 codec and the
monitor's rule matching (MqttClient.kt / MonitorRules.kt mirror
this). Covers: remaining-length varint, CONNECT encoding,
CONNACK/PUBLISH/SUBACK parsing, topic wildcard matching, and
rule conditions (contains / regex / JSON field compare)."""
import json
import re
import struct
import sys

def enc_len(n):
    out = bytearray()
    while True:
        d = n % 128
        n //= 128
        if n > 0:
            out.append(d | 0x80)
        else:
            out.append(d)
            return bytes(out)

def dec_len(buf, pos):
    mult = 1
    value = 0
    while True:
        b = buf[pos]
        pos += 1
        value += (b & 0x7F) * mult
        if not (b & 0x80):
            return value, pos
        mult *= 128

def enc_str(s):
    b = s.encode('utf-8')
    return struct.pack('>H', len(b)) + b

def build_connect(client_id, username=None, password=None, keepalive=60):
    flags = 0x02  # clean session
    payload = enc_str(client_id)
    if username is not None:
        flags |= 0x80
        payload += enc_str(username)
        if password is not None:
            flags |= 0x40
            payload += enc_str(password)
    variable = enc_str('MQTT') + bytes([4, flags]) + struct.pack('>H', keepalive)
    body = variable + payload
    return bytes([0x10]) + enc_len(len(body)) + body

def parse_packet(buf):
    """Returns (type, dict) for the first packet in buf."""
    t = buf[0] >> 4
    flags = buf[0] & 0x0F
    length, pos = dec_len(buf, 1)
    body = buf[pos:pos + length]
    if t == 2:  # CONNACK
        return ('connack', {'rc': body[1]})
    if t == 3:  # PUBLISH
        tlen = struct.unpack('>H', body[0:2])[0]
        topic = body[2:2 + tlen].decode('utf-8')
        p = 2 + tlen
        qos = (flags >> 1) & 0x03
        pid = None
        if qos > 0:
            pid = struct.unpack('>H', body[p:p + 2])[0]
            p += 2
        return ('publish', {'topic': topic, 'payload': body[p:], 'qos': qos, 'pid': pid})
    if t == 9:  # SUBACK
        return ('suback', {'pid': struct.unpack('>H', body[0:2])[0]})
    if t == 13:
        return ('pingresp', {})
    return ('other', {'type': t})

def topic_matches(pattern, topic):
    pp = pattern.split('/')
    tp = topic.split('/')
    for i, p in enumerate(pp):
        if p == '#':
            return True
        if i >= len(tp):
            return False
        if p == '+':
            continue
        if p != tp[i]:
            return False
    return len(tp) == len(pp)

def rule_matches(rule, topic, payload_text):
    if not topic_matches(rule['topic'], topic):
        return False
    cond = rule.get('condition', {'kind': 'always'})
    kind = cond['kind']
    if kind == 'always':
        return True
    if kind == 'contains':
        return cond['text'] in payload_text
    if kind == 'regex':
        return re.search(cond['text'], payload_text) is not None
    if kind == 'json':
        try:
            data = json.loads(payload_text)
        except ValueError:
            return False
        cur = data
        for part in cond['field'].split('.'):
            if not isinstance(cur, dict) or part not in cur:
                return False
            cur = cur[part]
        try:
            value = float(cur)
            target = float(cond['value'])
        except (TypeError, ValueError):
            return str(cur) == cond['value'] if cond['op'] == '=' else False
        return {'=': value == target, '<': value < target, '>': value > target,
                '<=': value <= target, '>=': value >= target,
                '<>': value != target}[cond['op']]
    return False

def run():
    fails = 0
    # varint round trips incl. MQTT spec examples
    for n in (0, 127, 128, 16383, 16384, 2097151, 268435455):
        enc = enc_len(n)
        dec, _ = dec_len(enc, 0)
        if dec != n:
            fails += 1
            print('FAIL varint', n, dec)
    if enc_len(321) != bytes([0xC1, 0x02]):
        fails += 1
        print('FAIL varint bytes', enc_len(321))
    # CONNECT layout
    pkt = build_connect('scriptorium-1', 'user', 'pass')
    if pkt[0] != 0x10:
        fails += 1
        print('FAIL connect type')
    ln, pos = dec_len(pkt, 1)
    if ln != len(pkt) - pos:
        fails += 1
        print('FAIL connect length')
    body = pkt[pos:]
    if body[2:6] != b'MQTT' or body[6] != 4:
        fails += 1
        print('FAIL connect protocol')
    flags = body[7]
    if flags != 0x02 | 0x80 | 0x40:
        fails += 1
        print('FAIL connect flags', flags)
    # CONNACK parse
    t, d = parse_packet(bytes([0x20, 0x02, 0x00, 0x00]))
    if t != 'connack' or d['rc'] != 0:
        fails += 1
        print('FAIL connack', t, d)
    # PUBLISH parse (QoS 1)
    payload = 'hello'.encode()
    topic = 'msh/JP/test'
    pub = bytes([0x32]) + enc_len(2 + len(topic) + 2 + len(payload)) + \
        enc_str(topic) + struct.pack('>H', 7) + payload
    t, d = parse_packet(pub)
    if t != 'publish' or d['topic'] != topic or d['payload'] != payload or d['pid'] != 7:
        fails += 1
        print('FAIL publish', t, d)
    # topic matching
    tm = [
        ('msh/JP/#', 'msh/JP/a/b', True), ('msh/+/x', 'msh/JP/x', True),
        ('msh/+/x', 'msh/JP/y', False), ('a/b', 'a/b', True),
        ('a/b', 'a/b/c', False), ('#', 'anything/at/all', True),
        ('a/+', 'a', False), ('a/+', 'a/b', True),
    ]
    for pat, top, want in tm:
        if topic_matches(pat, top) != want:
            fails += 1
            print('FAIL topic', pat, top)
    # rules
    r1 = {'topic': 'home/#', 'condition': {'kind': 'contains', 'text': 'alarm'}}
    if not rule_matches(r1, 'home/door', 'alarm raised'):
        fails += 1
        print('FAIL rule contains')
    r2 = {'topic': 'sensors/+', 'condition': {'kind': 'json', 'field': 'temp', 'op': '>', 'value': '30'}}
    if not rule_matches(r2, 'sensors/room', '{"temp": 31.5}'):
        fails += 1
        print('FAIL rule json >')
    if rule_matches(r2, 'sensors/room', '{"temp": 20}'):
        fails += 1
        print('FAIL rule json not >')
    if rule_matches(r2, 'sensors/room', 'not json'):
        fails += 1
        print('FAIL rule json invalid')
    r3 = {'topic': '#', 'condition': {'kind': 'regex', 'text': r'ERR\d+'}}
    if not rule_matches(r3, 'x', 'got ERR42 today'):
        fails += 1
        print('FAIL rule regex')
    print('fails:', fails)
    return 1 if fails else 0

if __name__ == '__main__':
    sys.exit(run())
