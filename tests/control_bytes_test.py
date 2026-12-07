#!/usr/bin/env python3
"""Reference battery for the control-bytes storage design
(item 156; Storage.kt readControlBytes/writeControlBytes
mirror this): app-managed control files (store indexes,
registries, jotter text, poem files, card DB files) are
canonical in app-internal storage with read-back
verification, and the container copy is a best-effort
mirror — the same architecture that fixed the frozen
session state (item 152), generalized to every store.

The provider model is the one proven on the user's phone
(2026-11-28, from the state files he sent): creating a
document in the chosen folder succeeds, but looking a
document up by name NEVER finds it again. Under the old
design (control files living only in the tree, addressed
by name lookup) every save after the first is written to
a fresh duplicate and every load misses — the diary
"does not save" failure. Under the control-bytes design
the round trip holds regardless of the provider.
"""
import sys


class BrokenProvider:
    """The container on the user's phone: create works,
    name lookup never finds, listing shows duplicates."""

    def __init__(self):
        self.docs = []  # (name, bytes) — duplicates pile up

    def find(self, name):
        return None  # the proven behaviour

    def create(self, name, data):
        self.docs.append((name, data))
        return len(self.docs) - 1

    def write(self, handle, data):
        name, _ = self.docs[handle]
        self.docs[handle] = (name, data)


class OldStore:
    """Control file addressed by name lookup in the tree."""

    def __init__(self, provider):
        self.p = provider

    def save(self, name, data):
        h = self.p.find(name)
        if h is not None:
            self.p.write(h, data)
        else:
            self.p.create(name, data)

    def load(self, name):
        h = self.p.find(name)
        return None if h is None else self.p.docs[h][1]


class ControlStore:
    """Item 156: internal canonical + verified write,
    container mirror best-effort, container adopted once
    when no internal copy exists (via a working lookup —
    on a broken provider the adoption simply misses and
    the internal copy starts empty rather than frozen)."""

    def __init__(self, provider):
        self.p = provider
        self.internal = {}

    def save(self, name, data):
        self.internal[name] = data
        assert self.internal[name] == data  # read-back verify
        h = self.p.find(name)
        if h is not None:
            self.p.write(h, data)
        else:
            self.p.create(name, data)  # mirror; may duplicate
        return True

    def load(self, name):
        if name in self.internal:
            return self.internal[name]
        h = self.p.find(name)
        if h is None:
            return None
        data = self.p.docs[h][1]
        self.internal[name] = data  # adopt once
        return data


def run():
    fails = 0

    # The old design loses the diary index on this provider:
    # the second save lands in a duplicate, loads miss.
    old = OldStore(BrokenProvider())
    old.save('diary.json', b'v1')
    if old.load('diary.json') is not None:
        fails += 1
        print('FAIL old design should lose data on this provider')
    old.save('diary.json', b'v2')
    if len(old.p.docs) != 2:
        fails += 1
        print('FAIL old design should duplicate, got', len(old.p.docs))

    # The control-bytes design round-trips on the same
    # provider, across sessions.
    p = BrokenProvider()
    s = ControlStore(p)
    s.save('diary.json', b'v1')
    if s.load('diary.json') != b'v1':
        fails += 1
        print('FAIL control v1')
    s.save('diary.json', b'v2')
    if s.load('diary.json') != b'v2':
        fails += 1
        print('FAIL control v2')
    s2 = ControlStore(p)  # a cold start shares the internal dir
    s2.internal = s.internal
    if s2.load('diary.json') != b'v2':
        fails += 1
        print('FAIL control cold start')

    # Distinct control files stay distinct.
    s.save('projects.json', b'P')
    s.save('jotter.txt', b'J')
    if s.load('projects.json') != b'P' or s.load('jotter.txt') != b'J':
        fails += 1
        print('FAIL control separation')
    if s.load('missing.json') is not None:
        fails += 1
        print('FAIL control missing')

    # Deletion vs the surviving mirror (0.3.71): the mirror
    # delete addresses the document by name, which never
    # works on this provider, so the mirror copy survives.
    # Enumeration (which DOES work) would then re-import
    # it and the deleted file would resurrect — unless a
    # tombstone records the deletion. A fresh write clears
    # the tombstone and revives the name legitimately.
    class TombstoneStore(ControlStore):
        def __init__(self, provider):
            super().__init__(provider)
            self.tombstones = set()

        def save(self, name, data):
            self.tombstones.discard(name)
            return super().save(name, data)

        def load(self, name):
            if name in self.tombstones:
                return None
            if name in self.internal:
                return self.internal[name]
            # Enumeration fallback (Storage.readEnumeratedTreeDoc).
            for n, data in self.p.docs:
                if n == name:
                    self.internal[name] = data
                    return data
            return None

        def delete(self, name):
            self.tombstones.add(name)
            self.internal.pop(name, None)
            h = self.p.find(name)  # never found on this provider
            if h is not None:
                del self.p.docs[h]

        def names(self):
            found = set(self.internal)
            found.update(n for n, _ in self.p.docs)
            return sorted(found - self.tombstones)

    p3 = BrokenProvider()
    t = TombstoneStore(p3)
    t.save('poem.txt', b'poem')
    if t.load('poem.txt') != b'poem':
        fails += 1
        print('FAIL tombstone setup')
    t.delete('poem.txt')
    if len(p3.docs) != 1:
        fails += 1
        print('FAIL mirror should survive the by-name delete')
    if t.load('poem.txt') is not None:
        fails += 1
        print('FAIL deleted file resurrected from the mirror')
    if 'poem.txt' in t.names():
        fails += 1
        print('FAIL deleted file still listed')
    t.save('poem.txt', b'new poem')
    if t.load('poem.txt') != b'new poem':
        fails += 1
        print('FAIL write after delete should revive the name')

    print('fails:', fails)
    return 1 if fails else 0


if __name__ == '__main__':
    sys.exit(run())
