# Equivalence test for the operation-based undo history
# (EditorActivity.diffOp / tryMergeOp / applyOp), ported line-for-line.
import random, sys

class Op:
    __slots__ = ("pos", "removed", "inserted", "caretBefore", "caretAfter")
    def __init__(self, pos, removed, inserted, cb, ca):
        self.pos, self.removed, self.inserted = pos, removed, inserted
        self.caretBefore, self.caretAfter = cb, ca
    def copy(self):
        return Op(self.pos, self.removed, self.inserted, self.caretBefore, self.caretAfter)

def diff_op(old, new, cb, ca):
    p = 0
    maxp = min(len(old), len(new))
    while p < maxp and old[p] == new[p]: p += 1
    s = 0
    maxs = min(len(old) - p, len(new) - p)
    while s < maxs and old[len(old) - 1 - s] == new[len(new) - 1 - s]: s += 1
    removed = old[p:len(old) - s]
    inserted = new[p:len(new) - s]
    if not removed and not inserted: return None
    return Op(p, removed, inserted, cb, ca)

def try_merge(last, op):
    if op.pos == last.pos and op.removed == last.inserted:
        last.inserted = op.inserted; last.caretAfter = op.caretAfter; return True
    if not last.removed and not op.removed and last.inserted and \
            op.pos == last.pos + len(last.inserted):
        last.inserted += op.inserted; last.caretAfter = op.caretAfter; return True
    if not last.inserted and not op.inserted and \
            op.pos + len(op.removed) == last.pos:
        last.removed = op.removed + last.removed; last.pos = op.pos
        last.caretAfter = op.caretAfter; return True
    if not last.inserted and not op.inserted and op.pos == last.pos:
        last.removed += op.removed; last.caretAfter = op.caretAfter; return True
    return False

class History:
    """Mirrors noteEditForUndo/undo/redo with a fake clock: edits in a
    burst are 100ms apart (merge), bursts separated by 1000ms."""
    def __init__(self, text):
        self.snapshot = text
        self.caret = 0
        self.undo_stack = []
        self.redo_stack = []
        self.last_at = -10**9
    def note(self, now_text, caret, now_ms):
        if now_text == self.snapshot: return
        op = diff_op(self.snapshot, now_text, self.caret, caret)
        if op is None:
            self.snapshot, self.caret = now_text, caret; return
        merged = False
        if self.undo_stack and now_ms - self.last_at <= 700:
            merged = try_merge(self.undo_stack[-1], op)
        if not merged:
            self.undo_stack.append(op)
        self.last_at = now_ms
        self.redo_stack.clear()
        self.snapshot, self.caret = now_text, caret
    def apply_op(self, text, op, inverse):
        from_len = len(op.inserted) if inverse else len(op.removed)
        ins = op.removed if inverse else op.inserted
        return text[:op.pos] + ins + text[op.pos + from_len:]
    def undo(self, text):
        if not self.undo_stack: return text
        op = self.undo_stack.pop()
        self.redo_stack.append(op)
        return self.apply_op(text, op, True)
    def redo(self, text):
        if not self.redo_stack: return text
        op = self.redo_stack.pop()
        self.undo_stack.append(op)
        return self.apply_op(text, op, False)

def main():
    rng = random.Random(4242)
    ALPHA = list("あいうえお0123\n「」")
    for trial in range(3000):
        text = "".join(rng.choice(ALPHA) for _ in range(rng.randint(0, 60)))
        original = text
        h = History(text)
        t = 0
        # a series of bursts of random edits
        for burst in range(rng.randint(1, 6)):
            t += 1000  # gap: no merging across bursts
            for _ in range(rng.randint(1, 12)):
                t += 100  # inside the burst: merging allowed
                pos = rng.randint(0, len(text))
                kind = rng.choice(["ins", "del", "rep", "comp"])
                if kind == "ins":
                    ins = "".join(rng.choice(ALPHA) for _ in range(rng.randint(1, 4)))
                    text = text[:pos] + ins + text[pos:]
                    caret = pos + len(ins)
                elif kind == "del" and pos < len(text):
                    ln = rng.randint(1, min(4, len(text) - pos))
                    text = text[:pos] + text[pos + ln:]
                    caret = pos
                elif kind == "rep" and pos < len(text):
                    ln = rng.randint(1, min(3, len(text) - pos))
                    ins = "".join(rng.choice(ALPHA) for _ in range(rng.randint(1, 3)))
                    text = text[:pos] + ins + text[pos + ln:]
                    caret = pos + len(ins)
                elif kind == "comp":
                    # IME composing pattern: replace the same range repeatedly
                    base = pos
                    cur = ""
                    for step in range(rng.randint(2, 5)):
                        nxt = cur + rng.choice(ALPHA)
                        text = text[:base] + nxt + text[base + len(cur):]
                        cur = nxt
                        t += 100
                        h.note(text, base + len(cur), t)
                    caret = base + len(cur)
                else:
                    continue
                h.note(text, caret, t)
        final = text
        # undo everything -> original
        while h.undo_stack:
            text = h.undo(text)
        if text != original:
            print("UNDO MISMATCH trial", trial)
            print("original:", repr(original)); print("got:", repr(text)); print("final was:", repr(final))
            return 1
        # redo everything -> final
        while h.redo_stack:
            text = h.redo(text)
        if text != final:
            print("REDO MISMATCH trial", trial)
            print("final:", repr(final)); print("got:", repr(text))
            return 1
    print("OK: 3000 random edit histories, undo-all and redo-all exact")
    return 0

sys.exit(main())
