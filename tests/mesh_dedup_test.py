#!/usr/bin/env python3
"""Reference battery for Meshtastic message deduplication
(MonitorSession.markSeen in MonitorService.kt mirrors this).

The same packet reaches an MQTT subscriber several times:
relayed (hopped) copies keep the sender and packet id,
every gateway that hears it publishes its own copy, and a
plaintext JSON copy may follow the protobuf one. The mesh
itself deduplicates by (sender, packet id); the monitor
does the same, inside a 10-minute window. Packets with id
0 fall back to (sender, payload prefix) so distinct
id-less packets are not merged.
"""
import sys

WINDOW_MS = 600_000
CAP = 400


class Seen:
    def __init__(self):
        self.map = {}

    @staticmethod
    def key(from_num, packet_id, payload=b''):
        if packet_id != 0:
            return f"{from_num}:{packet_id}"
        return f"{from_num}:0:{payload[:16].hex()}"

    def mark_seen(self, key, now):
        """True when the key was already seen in the window."""
        seen_at = self.map.get(key)
        if seen_at is not None and now - seen_at <= WINDOW_MS:
            return True
        self.map[key] = now
        if len(self.map) > CAP:
            cutoff = now - WINDOW_MS
            self.map = {k: v for k, v in self.map.items() if v >= cutoff}
            if len(self.map) > CAP:
                # Evict only the oldest half (item 156): the
                # old full clear forgot every packet in the
                # window at once, so copies arriving right
                # after it were shown again.
                by_age = sorted(self.map.items(), key=lambda kv: kv[1])
                for k, _ in by_age[:len(by_age) - 200]:
                    del self.map[k]
                self.map[key] = now
        return False


def run():
    fails = 0
    s = Seen()
    k1 = Seen.key(111, 42)
    if s.mark_seen(k1, 0):
        fails += 1
        print('FAIL first sighting must show')
    if not s.mark_seen(k1, 5_000):
        fails += 1
        print('FAIL gateway copy must dedupe')
    if not s.mark_seen(k1, 599_000):
        fails += 1
        print('FAIL hopped copy inside window must dedupe')
    if s.mark_seen(k1, 601_000):
        fails += 1
        print('FAIL after the window it counts as new')
    # a different packet from the same node is not a dup
    if s.mark_seen(Seen.key(111, 43), 1_000):
        fails += 1
        print('FAIL different id')
    # same id from a different node is not a dup
    if s.mark_seen(Seen.key(222, 42), 1_000):
        fails += 1
        print('FAIL different sender')
    # id 0: payload distinguishes
    ka = Seen.key(111, 0, b'hello world')
    kb = Seen.key(111, 0, b'other text!')
    if ka == kb:
        fails += 1
        print('FAIL id0 keys must differ by payload')
    if s.mark_seen(ka, 0) or not s.mark_seen(ka, 100):
        fails += 1
        print('FAIL id0 dedupe')
    # Over the cap inside the window: eviction drops only the
    # oldest half, so a recently seen key still dedupes (the
    # old full clear forgot it and showed the copy again).
    s2 = Seen()
    for i in range(450):
        s2.mark_seen(Seen.key(999, i + 1), 1_000 + i)
    if not s2.mark_seen(Seen.key(999, 450), 2_000):
        fails += 1
        print('FAIL newest key must survive eviction')
    if s2.mark_seen(Seen.key(999, 1), 2_000):
        fails += 1
        print('FAIL oldest key is the one evicted')
    print('fails:', fails)
    return 1 if fails else 0


if __name__ == '__main__':
    sys.exit(run())
