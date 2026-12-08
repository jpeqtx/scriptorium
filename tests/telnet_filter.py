#!/usr/bin/env python3
"""Telnet negotiation filtering for the terminal's telnet
mode — reference implementation + battery.

The filter sits between the raw socket stream and the
UTF-8 reader. It removes IAC command sequences so none
of them reach the display, and answers minimally:
WILL -> DONT, DO -> WONT, everything else is consumed
silently. A doubled IAC in the data is one literal 0xFF
byte. Subnegotiations are consumed through IAC SE.
The state persists across feeds, so a sequence split
across packets is still one sequence.

Kotlin TerminalActivity's TelnetInputStream mirrors
this file. Run: python3 telnet_filter.py
"""

import sys

IAC = 255
SE = 240
SB = 250
WILL = 251
WONT = 252
DO = 253
DONT = 254

DATA, CMD, OPT_WILL, OPT_DO, OPT_QUIET, IN_SB, SB_IAC = range(7)


class TelnetFilter:
    def __init__(self):
        self.state = DATA
        self.responses = bytearray()

    def feed(self, data):
        """Consume raw bytes; return the data bytes that
        pass through. Negotiation answers accumulate in
        self.responses."""
        out = bytearray()
        for c in data:
            b = self._step(c)
            if b is not None:
                out.append(b)
        return bytes(out)

    def _step(self, c):
        if self.state == DATA:
            if c == IAC:
                self.state = CMD
            else:
                return c
        elif self.state == CMD:
            if c == IAC:
                self.state = DATA
                return IAC
            if c == WILL:
                self.state = OPT_WILL
            elif c == DO:
                self.state = OPT_DO
            elif c in (WONT, DONT):
                self.state = OPT_QUIET
            elif c == SB:
                self.state = IN_SB
            else:
                self.state = DATA  # a two-byte command
        elif self.state == OPT_WILL:
            self.responses += bytes([IAC, DONT, c])
            self.state = DATA
        elif self.state == OPT_DO:
            self.responses += bytes([IAC, WONT, c])
            self.state = DATA
        elif self.state == OPT_QUIET:
            self.state = DATA
        elif self.state == IN_SB:
            if c == IAC:
                self.state = SB_IAC
        elif self.state == SB_IAC:
            self.state = DATA if c == SE else IN_SB
        return None


ECHO = 1
SGA = 3

failures = []


def check(name, cond):
    if cond:
        print(f"  ok: {name}")
    else:
        failures.append(name)
        print(f"  FAIL: {name}")


def run(data, chunk=None):
    f = TelnetFilter()
    out = bytearray()
    if chunk is None:
        out += f.feed(data)
    else:
        for i in range(0, len(data), chunk):
            out += f.feed(data[i:i + chunk])
    return bytes(out), bytes(f.responses)


# 1. Plain text passes through untouched, no responses.
out, resp = run(b"hello\r\nworld\n")
check("plain text passes", out == b"hello\r\nworld\n" and resp == b"")

# 2. The receiver's greeting: WILL ECHO + WILL SGA, then
# the banner. Both offers are refused with DONT and none
# of the negotiation reaches the display.
greeting = bytes([IAC, WILL, ECHO, IAC, WILL, SGA]) + \
    b"DcReportManagerTx v1.12 telnet console\r\n"
out, resp = run(greeting)
check("greeting text clean",
      out == b"DcReportManagerTx v1.12 telnet console\r\n")
check("greeting answers DONT ECHO, DONT SGA",
      resp == bytes([IAC, DONT, ECHO, IAC, DONT, SGA]))

# 3. DO is answered WONT; WONT and DONT are consumed
# silently.
out, resp = run(bytes([IAC, DO, SGA, IAC, WONT, ECHO, IAC, DONT, ECHO]) + b"x")
check("DO -> WONT", resp == bytes([IAC, WONT, SGA]))
check("WONT/DONT silent, text after passes", out == b"x")

# 4. A doubled IAC in the data is one literal 0xFF byte.
out, resp = run(bytes([0x41, IAC, IAC, 0x42]))
check("IAC IAC is literal 0xFF", out == bytes([0x41, 0xFF, 0x42]))

# 5. A subnegotiation is consumed through IAC SE,
# including an escaped IAC inside it.
sb = bytes([IAC, SB, 24, 0, IAC, IAC, 1, IAC, SE]) + b"after"
out, resp = run(sb)
check("subnegotiation consumed", out == b"after" and resp == b"")

# 6. Other two-byte commands (NOP, GA) are consumed.
out, resp = run(bytes([IAC, 241, IAC, 249]) + b"go")
check("two-byte commands consumed", out == b"go" and resp == b"")

# 7. Chunk safety: feeding byte by byte (a sequence
# split across packets) gives the same result as one
# whole feed — data and responses alike.
whole = greeting + sb + bytes([IAC, DO, ECHO]) + b"stat\r\n"
o1, r1 = run(whole)
o2, r2 = run(whole, chunk=1)
o3, r3 = run(whole, chunk=3)
check("byte-by-byte equals whole", (o1, r1) == (o2, r2))
check("3-byte chunks equal whole", (o1, r1) == (o3, r3))

# 8. A sequence cut at the very end holds its state: the
# option byte arriving in the next feed completes it.
f = TelnetFilter()
out1 = f.feed(bytes([IAC, WILL]))
out2 = f.feed(bytes([ECHO]) + b"hi")
check("split WILL completes on next feed",
      out1 == b"" and out2 == b"hi" and
      bytes(f.responses) == bytes([IAC, DONT, ECHO]))

# 9. UTF-8 text (Japanese status output) passes through
# byte-identical.
jp = "状態: 接続中\r\n".encode("utf-8")
out, resp = run(jp)
check("UTF-8 passes byte-identical", out == jp and resp == b"")

if failures:
    print(f"\n{len(failures)} FAILURES")
    sys.exit(1)
print("\nall telnet filter checks passed")
