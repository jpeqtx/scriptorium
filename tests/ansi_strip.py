#!/usr/bin/env python3
"""ANSI escape stripping for the terminal's simple display —
reference implementation + battery.

The terminal screen is a plain text view, so escape sequences
are removed by a small state machine (chunk boundaries must
not matter: feeding byte by byte gives the same result).
Carriage returns are dropped; newlines and text pass through.

Kotlin TerminalActivity's AnsiStrip mirrors this file.
Run: python3 ansi_strip.py
"""

import random
import sys

NORMAL, ESC, CSI, OSC, OSC_ESC, CHARSET = range(6)


class AnsiStrip:
    def __init__(self):
        self.state = NORMAL

    def feed(self, text):
        out = []
        for ch in text:
            o = ord(ch)
            if self.state == NORMAL:
                if ch == "\x1b":
                    self.state = ESC
                elif ch == "\r":
                    pass
                else:
                    out.append(ch)
            elif self.state == ESC:
                if ch == "[":
                    self.state = CSI
                elif ch == "]":
                    self.state = OSC
                elif ch in "()":
                    self.state = CHARSET
                else:
                    self.state = NORMAL
            elif self.state == CSI:
                if 0x40 <= o <= 0x7E:
                    self.state = NORMAL
            elif self.state == OSC:
                if ch == "\x07":
                    self.state = NORMAL
                elif ch == "\x1b":
                    self.state = OSC_ESC
            elif self.state == OSC_ESC:
                if ch == "\\":
                    self.state = NORMAL
                else:
                    self.state = OSC
            elif self.state == CHARSET:
                self.state = NORMAL
        return "".join(out)


def strip(text):
    return AnsiStrip().feed(text)


def main():
    failures = []

    def check(label, cond, extra=""):
        if cond:
            print(f"  ok  {label}")
        else:
            failures.append(label)
            print(f"  NG  {label} {extra}")

    print("== basics ==")
    check("plain untouched", strip("hello 日本語\n") == "hello 日本語\n")
    check("colour removed", strip("\x1b[31m赤\x1b[0m字") == "赤字")
    check("cursor move removed", strip("a\x1b[2J\x1b[1;1Hb") == "ab")
    check("cr dropped", strip("a\r\nb") == "a\nb")
    check("osc title removed", strip("\x1b]0;title\x07本文") == "本文")
    check("osc st removed", strip("\x1b]8;;http://x\x1b\\link") == "link")
    check("charset removed", strip("\x1b(B通常") == "通常")
    check("private csi", strip("\x1b[?25l表示") == "表示")

    print("== chunk boundaries ==")
    sample = "前\x1b[1;32m緑\x1b]0;t\x07後\x1b[0m終"
    whole = strip(sample)
    s = AnsiStrip()
    bytewise = "".join(s.feed(ch) for ch in sample)
    check("byte by byte equals whole", bytewise == whole == "前緑後終",
          f"{bytewise!r} vs {whole!r}")
    s2 = AnsiStrip()
    parts = [sample[i:i + 3] for i in range(0, len(sample), 3)]
    check("3-char chunks equal", "".join(s2.feed(p) for p in parts) == whole)

    print("== fuzz: no escape survives ==")
    rng = random.Random(7)
    ok = True
    for _ in range(300):
        pieces = []
        for _ in range(rng.randint(1, 12)):
            kind = rng.randint(0, 3)
            if kind == 0:
                pieces.append(rng.choice(["abc", "日本", "\n", "x y"]))
            elif kind == 1:
                pieces.append(f"\x1b[{rng.randint(0, 99)};{rng.randint(0, 9)}m")
            elif kind == 2:
                pieces.append(f"\x1b]0;{rng.choice(['t', '題'])}\x07")
            else:
                pieces.append(f"\x1b[{rng.randint(1, 24)};{rng.randint(1, 80)}H")
        text = "".join(pieces)
        if "\x1b" in strip(text):
            ok = False
            print("  escape survived:", repr(text))
            break
    check("300 fuzz cases", ok)

    print()
    if failures:
        print(f"FAILED: {len(failures)} -> {failures}")
        return 1
    print("ALL PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
