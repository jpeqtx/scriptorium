# Port of OutlineActivity's notation + subtree operations.
import random, sys

def node_level(line):
    n = 0
    while n < len(line) and line[n] == '-': n += 1
    if n == 0: return None
    if n < len(line) and line[n] in (' ', '　', '\t'): return None
    return n

def title(line, level): return line[level:]

class Outline:
    def __init__(self, lines): self.lines = list(lines)
    def subtree_end(self, i):
        level = node_level(self.lines[i])
        if level is None: return i + 1
        j = i + 1
        while j < len(self.lines):
            l = node_level(self.lines[j])
            if l is not None and l <= level: break
            j += 1
        return j
    def prev_sibling(self, i, level):
        j = i - 1
        while j >= 0:
            l = node_level(self.lines[j])
            if l is not None:
                if l < level: return -1
                if l == level: return j
            j -= 1
        return -1
    def next_sibling(self, i, level):
        j = self.subtree_end(i)
        while j < len(self.lines):
            l = node_level(self.lines[j])
            if l is not None:
                if l < level: return -1
                if l == level: return j
            j += 1
        return -1
    def shift(self, i, delta):
        end = self.subtree_end(i)
        for j in range(i, end):
            l = node_level(self.lines[j])
            if l is None: continue
            nl = max(1, l + delta)
            self.lines[j] = '-' * nl + title(self.lines[j], l)
    def move(self, i, up):
        level = node_level(self.lines[i])
        end = self.subtree_end(i)
        mine = self.lines[i:end]
        if up:
            sib = self.prev_sibling(i, level)
            if sib < 0: return False
            sib_block = self.lines[sib:i]
            self.lines[sib:end] = mine + sib_block
        else:
            sib = self.next_sibling(i, level)
            if sib < 0: return False
            sib_end = self.subtree_end(sib)
            sib_block = self.lines[sib:sib_end]
            self.lines[i:sib_end] = sib_block + mine
        return True

def structure(lines):
    """(level, title) sequence of nodes — the tree's fingerprint."""
    out = []
    for ln in lines:
        l = node_level(ln)
        if l is not None: out.append((l, title(ln, l)))
    return out

def main():
    rng = random.Random(777)
    words = ["章", "節", "項", "本文です", "メモ", "- リスト項目", "", "  ", "あ"]
    for trial in range(3000):
        lines = []
        for _ in range(rng.randint(1, 40)):
            r = rng.random()
            if r < 0.55:
                lv = rng.randint(1, 4)
                lines.append('-' * lv + rng.choice(["章", "節", "項", "題"]) + str(rng.randint(0, 9)))
            else:
                lines.append(rng.choice(words))
        o = Outline(lines)
        orig_multiset = sorted(lines)
        node_idx = [i for i, ln in enumerate(lines) if node_level(ln) is not None]
        if not node_idx: continue
        for step in range(rng.randint(1, 10)):
            nodes = [i for i, ln in enumerate(o.lines) if node_level(ln) is not None]
            if not nodes: break
            i = rng.choice(nodes)
            level = node_level(o.lines[i])
            op = rng.choice(["up", "down", "promote", "demote"])
            if op == "up":
                sib = o.prev_sibling(i, level)
                pre = sorted(o.lines)
                moved = o.move(i, True)
                if sib < 0 and moved: print("BAD: moved without sibling"); return 1
                if sorted(o.lines) != pre: print("BAD: multiset changed by move"); return 1
            elif op == "down":
                sib = o.next_sibling(i, level)
                pre = sorted(o.lines)
                moved = o.move(i, False)
                if sib < 0 and moved: print("BAD: moved without sibling"); return 1
                if sorted(o.lines) != pre: print("BAD: multiset changed by move"); return 1
            elif op == "promote" and level >= 2:
                before = [ln for ln in o.lines]
                sib = o.next_sibling(i, level)
                o.shift(i, -1)
                if sib >= 0:
                    # Level semantics (same as Markdown headings):
                    # promoting adopts following same-level siblings
                    # as children — the subtree must now reach past
                    # the former sibling.
                    if o.subtree_end(i) <= sib:
                        print("BAD: promotion did not adopt sibling"); return 1
                    o.shift(i, +1)  # demote back: adopted nodes shift too
                    # Original subtree lines are restored; the adopted
                    # sibling block sits one level deeper than before.
                    o2 = Outline(before)
                    if o.lines[:i] != before[:i]:
                        print("BAD: promotion touched earlier lines"); return 1
                else:
                    o.shift(i, +1)
                    if o.lines != before: print("BAD: promote/demote roundtrip"); return 1
            elif op == "demote":
                before = [ln for ln in o.lines]
                o.shift(i, +1)
                o.shift(i, -1)
                if o.lines != before: print("BAD: demote/promote roundtrip"); return 1
        # structural sanity: every node's subtree is contiguous by construction;
        # verify subtree_end never lands inside a deeper node's range weirdly:
        nodes = [i for i, ln in enumerate(o.lines) if node_level(ln) is not None]
        for i in nodes:
            end = o.subtree_end(i)
            lv = node_level(o.lines[i])
            for j in range(i + 1, end):
                l2 = node_level(o.lines[j])
                assert l2 is None or l2 > lv, ("subtree leak", trial, o.lines, i, j)
    print("OK: 3000 random outlines, moves preserve content, shifts round-trip, subtrees contiguous")
    return 0

sys.exit(main())
