#!/usr/bin/env python3
"""VT100/ANSI terminal screen model — reference
implementation + battery.

The model consumes the decoded text stream and keeps a
character grid with a cursor, a scroll region, an
alternate screen and a scrollback. Kotlin
TerminalEmu.kt mirrors this file function for function.

Like the Kotlin side (UTF-16 strings), the model works
on UTF-16 code units: feed() converts its input to
units first, and render_text() returns a string of
units. Comparisons therefore encode both sides as
UTF-16-BE. A character outside the BMP is two units of
width 1 each on both sides.

Run: python3 term_emu.py
"""

import sys

GROUND, ESC_STATE, CSI, STRING_OSC, STRING_OTHER, \
    STRING_ESC_OSC, STRING_ESC_OTHER, CHARSET, HASH, \
    CSI_INTER = range(10)

ESC = 0x1B
BEL = 0x07
SCROLLBACK_MAX = 1000


def units_of(text):
    b = text.encode("utf-16-be", "surrogatepass")
    return [int.from_bytes(b[i:i + 2], "big")
            for i in range(0, len(b), 2)]


def char_width(o):
    if o < 0x20:
        return 0
    if (0x300 <= o <= 0x36F or 0x483 <= o <= 0x489 or
            0x591 <= o <= 0x5BD or o == 0x5BF or
            0x610 <= o <= 0x61A or 0x64B <= o <= 0x65F or
            o == 0x670 or 0x20D0 <= o <= 0x20F0 or
            0xFE20 <= o <= 0xFE2F):
        return 0
    if (0x1100 <= o <= 0x115F or 0x2E80 <= o <= 0x303E or
            0x3041 <= o <= 0x33FF or 0x3400 <= o <= 0x4DBF or
            0x4E00 <= o <= 0x9FFF or 0xA000 <= o <= 0xA4CF or
            0xAC00 <= o <= 0xD7A3 or 0xF900 <= o <= 0xFAFF or
            0xFE30 <= o <= 0xFE6F or 0xFF00 <= o <= 0xFF60 or
            0xFFE0 <= o <= 0xFFE6):
        return 2
    return 1


class TermEmu:
    def __init__(self, cols, rows):
        self.cols = max(4, cols)
        self.rows = max(2, rows)
        self.respond = None  # callable(str of units)
        self.lines = self._new_lines()
        self.scrollback = []
        self.cx = 0
        self.cy = 0
        self.saved_cx = 0
        self.saved_cy = 0
        self.scroll_top = 0
        self.scroll_bottom = self.rows - 1
        self.insert_mode = False
        self.wrap_pending = False
        self.cursor_hidden = False
        self.alt_active = False
        self.main_lines = None
        self.main_cx = 0
        self.main_cy = 0
        self.state = GROUND
        self.csi_params = ""
        self.csi_private = False

    def _new_lines(self):
        return [[" "] * self.cols for _ in range(self.rows)]

    # ---- rendering ----

    def render_text(self):
        out = []
        if not self.alt_active:
            out.extend(self.scrollback)
        base = len(out)
        for r in range(self.rows):
            out.append(self._render_line(r))
        if not self.cursor_hidden:
            idx = base + self.cy
            need = self._cursor_string_index(self.cy, self.cx) + 1
            if len(out[idx]) < need:
                out[idx] = out[idx] + " " * (need - len(out[idx]))
        return "\n".join(out)

    def cursor_offset(self):
        if self.cursor_hidden:
            return -1
        off = 0
        if not self.alt_active:
            for line in self.scrollback:
                off += len(line) + 1
        for r in range(self.cy):
            off += len(self._render_line(r)) + 1
        return off + self._cursor_string_index(self.cy, self.cx)

    def _render_line(self, r):
        return "".join(self.lines[r]).rstrip(" ")

    def _render_cells(self, line):
        return "".join(line).rstrip(" ")

    def _cursor_string_index(self, y, x):
        idx = 0
        cell = 0
        line = self.lines[y]
        while cell < x and cell < self.cols:
            idx += len(line[cell])
            cell += 1
        if cell < self.cols and line[cell] == "" and cell > 0:
            idx -= 1
        return idx

    # ---- input ----

    def feed(self, text):
        for u in units_of(text):
            self._step(chr(u))

    def _step(self, ch):
        st = self.state
        if st == GROUND:
            self._ground(ch)
        elif st == ESC_STATE:
            self.state = self._esc_dispatch(ch)
        elif st == CSI:
            o = ord(ch)
            if ch == "?" and not self.csi_params and \
                    not self.csi_private:
                self.csi_private = True
            elif 0x30 <= o <= 0x3F:
                self.csi_params += ch
            elif 0x20 <= o <= 0x2F:
                self.state = CSI_INTER
            elif 0x40 <= o <= 0x7E:
                self._csi_dispatch(ch)
                self.state = GROUND
            else:
                self.state = GROUND
        elif st == CSI_INTER:
            o = ord(ch)
            if 0x20 <= o <= 0x2F:
                pass
            elif 0x40 <= o <= 0x7E:
                self._csi_dispatch(ch)
                self.state = GROUND
            else:
                self.state = GROUND
        elif st == STRING_OSC:
            if ch == chr(BEL):
                self.state = GROUND
            elif ch == chr(ESC):
                self.state = STRING_ESC_OSC
        elif st == STRING_OTHER:
            if ch == chr(ESC):
                self.state = STRING_ESC_OTHER
        elif st == STRING_ESC_OSC:
            self.state = GROUND if ch == "\\" else \
                self._esc_dispatch(ch)
        elif st == STRING_ESC_OTHER:
            self.state = GROUND if ch == "\\" else STRING_OTHER
        elif st in (CHARSET, HASH):
            self.state = GROUND

    def _esc_dispatch(self, ch):
        if ch == "[":
            self.csi_params = ""
            self.csi_private = False
            return CSI
        if ch == "]":
            return STRING_OSC
        if ch in "PX^_":
            return STRING_OTHER
        if ch in "()*+":
            return CHARSET
        if ch == "#":
            return HASH
        self._esc_command(ch)
        return GROUND

    def _ground(self, ch):
        o = ord(ch)
        if o == ESC:
            self.state = ESC_STATE
        elif ch in "\n\x0b\x0c":
            self.wrap_pending = False
            self._line_feed()
        elif ch == "\r":
            self.cx = 0
            self.wrap_pending = False
        elif ch == "\b":
            self.cx = max(0, self.cx - 1)
            self.wrap_pending = False
        elif ch == "\t":
            self.cx = min((self.cx // 8 + 1) * 8, self.cols - 1)
            self.wrap_pending = False
        elif o == BEL or o == 0:
            pass
        elif o >= 0x20:
            self._put_char(ch)

    def _esc_command(self, ch):
        if ch == "7":
            self.saved_cx = self.cx
            self.saved_cy = self.cy
        elif ch == "8":
            self.cx = min(max(self.saved_cx, 0), self.cols - 1)
            self.cy = min(max(self.saved_cy, 0), self.rows - 1)
            self.wrap_pending = False
        elif ch == "D":
            self.wrap_pending = False
            self._line_feed()
        elif ch == "E":
            self.cx = 0
            self.wrap_pending = False
            self._line_feed()
        elif ch == "M":
            self.wrap_pending = False
            self._reverse_index()
        elif ch == "c":
            self._reset()

    def _reset(self):
        self.lines = self._new_lines()
        self.scrollback = []
        self.cx = 0
        self.cy = 0
        self.saved_cx = 0
        self.saved_cy = 0
        self.scroll_top = 0
        self.scroll_bottom = self.rows - 1
        self.insert_mode = False
        self.wrap_pending = False
        self.cursor_hidden = False
        self.alt_active = False
        self.main_lines = None

    # ---- screen mechanics ----

    def _line_feed(self):
        if self.cy == self.scroll_bottom:
            self._scroll_up_region(1)
        elif self.cy < self.rows - 1:
            self.cy += 1

    def _reverse_index(self):
        if self.cy == self.scroll_top:
            self._scroll_down_region(1)
        elif self.cy > 0:
            self.cy -= 1

    def _scroll_up_region(self, n):
        for _ in range(n):
            gone = self.lines.pop(self.scroll_top)
            if self.scroll_top == 0 and not self.alt_active:
                self.scrollback.append(self._render_cells(gone))
                while len(self.scrollback) > SCROLLBACK_MAX:
                    self.scrollback.pop(0)
            self.lines.insert(self.scroll_bottom,
                              [" "] * self.cols)

    def _scroll_down_region(self, n):
        for _ in range(n):
            self.lines.pop(self.scroll_bottom)
            self.lines.insert(self.scroll_top, [" "] * self.cols)

    def _put_char(self, ch):
        w = char_width(ord(ch))
        if w == 0:
            tx = self.cols - 1 if self.wrap_pending else self.cx - 1
            if tx >= 0:
                line = self.lines[self.cy]
                target = tx
                if line[target] == "" and target > 0:
                    target -= 1
                line[target] = line[target] + ch
            return
        if self.wrap_pending:
            self.cx = 0
            self._line_feed()
            self.wrap_pending = False
        if w == 2 and self.cx == self.cols - 1:
            self.lines[self.cy][self.cx] = " "
            self.cx = 0
            self._line_feed()
        if self.insert_mode:
            line = self.lines[self.cy]
            i = self.cols - 1
            while i >= self.cx + w:
                line[i] = line[i - w]
                i -= 1
            for k in range(w):
                line[self.cx + k] = " "
            self._fix_wide_edges(line)
        self.lines[self.cy][self.cx] = ch
        if w == 2:
            self.lines[self.cy][self.cx + 1] = ""
        self.cx += w
        if self.cx >= self.cols:
            self.cx = self.cols - 1
            self.wrap_pending = True

    # ---- CSI ----

    def _csi_dispatch(self, final):
        parts = self.csi_params.split(";")

        def p(i, default):
            v = None
            if i < len(parts):
                try:
                    v = int(parts[i])
                except ValueError:
                    v = None
            return default if v is None or v == 0 else v

        def p0(i):
            if i < len(parts):
                try:
                    return int(parts[i])
                except ValueError:
                    return 0
            return 0

        if final == "A":
            self.cy = max(0, self.cy - p(0, 1))
            self.wrap_pending = False
        elif final in "Be":
            self.cy = min(self.rows - 1, self.cy + p(0, 1))
            self.wrap_pending = False
        elif final in "Ca":
            self.cx = min(self.cols - 1, self.cx + p(0, 1))
            self.wrap_pending = False
        elif final == "D":
            self.cx = max(0, self.cx - p(0, 1))
            self.wrap_pending = False
        elif final == "E":
            self.cy = min(self.rows - 1, self.cy + p(0, 1))
            self.cx = 0
            self.wrap_pending = False
        elif final == "F":
            self.cy = max(0, self.cy - p(0, 1))
            self.cx = 0
            self.wrap_pending = False
        elif final in "G`":
            self.cx = min(max(p(0, 1) - 1, 0), self.cols - 1)
            self.wrap_pending = False
        elif final in "Hf":
            self.cy = min(max(p(0, 1) - 1, 0), self.rows - 1)
            self.cx = min(max(p(1, 1) - 1, 0), self.cols - 1)
            self.wrap_pending = False
        elif final == "I":
            for _ in range(p(0, 1)):
                self.cx = min((self.cx // 8 + 1) * 8,
                              self.cols - 1)
        elif final == "Z":
            for _ in range(p(0, 1)):
                self.cx = max(((self.cx - 1) // 8) * 8, 0)
        elif final == "J":
            self._erase_in_display(p0(0))
        elif final == "K":
            self._erase_in_line(p0(0))
        elif final == "L":
            self._insert_lines(p(0, 1))
        elif final == "M":
            self._delete_lines(p(0, 1))
        elif final == "P":
            self._delete_chars(p(0, 1))
        elif final == "@":
            self._insert_chars(p(0, 1))
        elif final == "X":
            self._erase_chars(p(0, 1))
        elif final == "S":
            self._scroll_up_region(p(0, 1))
        elif final == "T":
            self._scroll_down_region(p(0, 1))
        elif final == "d":
            self.cy = min(max(p(0, 1) - 1, 0), self.rows - 1)
            self.wrap_pending = False
        elif final == "r":
            t = p(0, 1) - 1
            b = p(1, self.rows) - 1
            if t < b:
                self.scroll_top = min(max(t, 0), self.rows - 1)
                self.scroll_bottom = min(max(b, 0), self.rows - 1)
            else:
                self.scroll_top = 0
                self.scroll_bottom = self.rows - 1
            self.cx = 0
            self.cy = 0
            self.wrap_pending = False
        elif final == "s":
            self.saved_cx = self.cx
            self.saved_cy = self.cy
        elif final == "u":
            self.cx = min(max(self.saved_cx, 0), self.cols - 1)
            self.cy = min(max(self.saved_cy, 0), self.rows - 1)
            self.wrap_pending = False
        elif final in "hl":
            self._set_mode(final == "h", parts)
        elif final == "n":
            if p0(0) == 5 and self.respond:
                self.respond("\x1b[0n")
            elif p0(0) == 6 and self.respond:
                self.respond(f"\x1b[{self.cy + 1};{self.cx + 1}R")
        elif final == "c":
            if p0(0) == 0 and self.respond:
                self.respond("\x1b[?1;2c")

    def _set_mode(self, on, parts):
        for part in parts:
            try:
                mode = int(part)
            except ValueError:
                continue
            if not self.csi_private:
                if mode == 4:
                    self.insert_mode = on
                continue
            if mode == 25:
                self.cursor_hidden = not on
            elif mode == 1049:
                if on:
                    self.saved_cx = self.cx
                    self.saved_cy = self.cy
                    self._enter_alt()
                else:
                    self._exit_alt()
                    self.cx = min(max(self.saved_cx, 0),
                                  self.cols - 1)
                    self.cy = min(max(self.saved_cy, 0),
                                  self.rows - 1)
            elif mode in (1047, 47):
                if on:
                    self._enter_alt()
                else:
                    self._exit_alt()

    def _enter_alt(self):
        if self.alt_active:
            return
        self.main_lines = self.lines
        self.main_cx = self.cx
        self.main_cy = self.cy
        self.lines = self._new_lines()
        self.cx = 0
        self.cy = 0
        self.wrap_pending = False
        self.alt_active = True

    def _exit_alt(self):
        if not self.alt_active:
            return
        self.lines = self.main_lines if self.main_lines is not None \
            else self._new_lines()
        self.main_lines = None
        self.cx = self.main_cx
        self.cy = self.main_cy
        self.wrap_pending = False
        self.alt_active = False

    def _erase_in_display(self, mode):
        if mode == 0:
            self._erase_in_line(0)
            for r in range(self.cy + 1, self.rows):
                self._blank_line(r)
        elif mode == 1:
            self._erase_in_line(1)
            for r in range(self.cy):
                self._blank_line(r)
        elif mode == 2:
            for r in range(self.rows):
                self._blank_line(r)
        elif mode == 3:
            self.scrollback = []

    def _erase_in_line(self, mode):
        line = self.lines[self.cy]
        if mode == 0:
            for i in range(self.cx, self.cols):
                line[i] = " "
        elif mode == 1:
            for i in range(0, self.cx + 1):
                line[i] = " "
        elif mode == 2:
            self._blank_line(self.cy)
            return
        self._fix_wide_edges(line)

    def _blank_line(self, r):
        self.lines[r] = [" "] * self.cols

    def _insert_lines(self, n):
        if self.cy < self.scroll_top or self.cy > self.scroll_bottom:
            return
        for _ in range(n):
            self.lines.pop(self.scroll_bottom)
            self.lines.insert(self.cy, [" "] * self.cols)
        self.wrap_pending = False

    def _delete_lines(self, n):
        if self.cy < self.scroll_top or self.cy > self.scroll_bottom:
            return
        for _ in range(n):
            self.lines.pop(self.cy)
            self.lines.insert(self.scroll_bottom,
                              [" "] * self.cols)
        self.wrap_pending = False

    def _delete_chars(self, n):
        line = self.lines[self.cy]
        i = self.cx
        while i < self.cols:
            line[i] = line[i + n] if i + n < self.cols else " "
            i += 1
        self._fix_wide_edges(line)
        self.wrap_pending = False

    def _insert_chars(self, n):
        line = self.lines[self.cy]
        i = self.cols - 1
        while i >= self.cx:
            line[i] = line[i - n] if i - n >= self.cx else " "
            i -= 1
        self._fix_wide_edges(line)
        self.wrap_pending = False

    def _erase_chars(self, n):
        line = self.lines[self.cy]
        for i in range(self.cx, min(self.cols, self.cx + n)):
            line[i] = " "
        self._fix_wide_edges(line)
        self.wrap_pending = False

    def _fix_wide_edges(self, line):
        for i in range(self.cols):
            if line[i] == "":
                head_ok = i > 0 and line[i - 1] != "" and \
                    char_width(ord(line[i - 1][0])) == 2
                if not head_ok:
                    line[i] = " "
        for i in range(self.cols - 1):
            if len(line[i]) == 1 and \
                    char_width(ord(line[i])) == 2 and \
                    line[i + 1] != "":
                line[i] = " "

    # ---- resize ----

    def resize(self, new_cols, new_rows):
        c = max(4, new_cols)
        r = max(2, new_rows)
        if c == self.cols and r == self.rows:
            return

        def fit(src):
            out = [[" "] * c for _ in range(r)]
            for y in range(min(r, len(src))):
                line = src[y]
                for x in range(min(c, len(line))):
                    out[y][x] = line[x]
                if c < len(line) and c > 0 and \
                        len(out[y][c - 1]) == 1 and \
                        char_width(ord(out[y][c - 1])) == 2:
                    out[y][c - 1] = " "
                if c < self.cols and c >= 2 and \
                        out[y][c - 1] == " " and \
                        c < len(line) and line[c] == "" and \
                        len(out[y][c - 2]) == 1 and \
                        char_width(ord(out[y][c - 2])) == 2:
                    out[y][c - 2] = " "
            return out

        self.lines = fit(self.lines)
        if self.main_lines is not None:
            self.main_lines = fit(self.main_lines)
        self.cols = c
        self.rows = r
        self.cx = min(max(self.cx, 0), self.cols - 1)
        self.cy = min(max(self.cy, 0), self.rows - 1)
        self.main_cx = min(max(self.main_cx, 0), self.cols - 1)
        self.main_cy = min(max(self.main_cy, 0), self.rows - 1)
        self.saved_cx = min(max(self.saved_cx, 0), self.cols - 1)
        self.saved_cy = min(max(self.saved_cy, 0), self.rows - 1)
        self.scroll_top = 0
        self.scroll_bottom = self.rows - 1
        self.wrap_pending = False


# ================= battery =================

if __name__ == "__main__":


    failures = []


    def check(name, cond):
        if cond:
            print(f"  ok: {name}")
        else:
            failures.append(name)
            print(f"  FAIL: {name}")


    def u16(s):
        return s.encode("utf-16-be", "surrogatepass")


    def screen(emu):
        return u16(emu.render_text())


    def expect(emu, name, text):
        check(name, screen(emu) == u16(text))


    E = "\x1b"

    # 1. Plain text and newline scrolling into scrollback.
    t = TermEmu(10, 3)
    t.feed("one\r\ntwo\r\nthree\r\nfour")
    expect(t, "scrollback keeps scrolled-off lines",
           "one\ntwo\nthree\nfour ")
    check("cursor after last char",
          t.cursor_offset() == len("one\ntwo\nthree\nfour"))

    # 2. CR overwrites the line start (a progress line).
    t = TermEmu(10, 2)
    t.feed("abcdef\rXY")
    expect(t, "CR returns and overwrites", "XYcdef\n")

    # 3. Cursor addressing + erase in line (an editor redraw).
    t = TermEmu(10, 3)
    t.feed("hello world")
    t.feed(f"{E}[1;1Hhi")
    t.feed(f"{E}[2;1Hsecond")
    t.feed(f"{E}[1;4H{E}[K")
    expect(t, "CUP + EL redraw", "hil \nsecond\n")

    # 4. Wrap at the right edge with pending wrap.
    t = TermEmu(5, 2)
    t.feed("abcdefgh")
    expect(t, "wrap to next line", "abcde\nfgh ")
    t.feed(f"{E}[1;5H{E}[K")
    expect(t, "erase from pending-wrap cursor", "abcd \nfgh")

    # 5. Alt screen: enter, draw, exit restores the main
    # screen and cursor (how vi and less behave).
    t = TermEmu(10, 3)
    t.feed("main line")
    t.feed(f"{E}[?1049h")
    t.feed(f"{E}[2J{E}[Halt text")
    expect(t, "alt screen shows its own text",
           "alt text \n\n")
    t.feed(f"{E}[?1049l")
    expect(t, "leaving alt restores main", "main line \n\n")
    check("cursor restored to end of main line",
          t.cursor_offset() == len("main line"))

    # 6. Scroll region (a status-line application): region
    # rows 2..3 scrolls, row 1 stays.
    t = TermEmu(8, 3)
    t.feed("header")
    t.feed(f"{E}[2;3r")
    t.feed(f"{E}[2;1Ha\r\nb\r\nc\r\nd")
    lines = t.render_text().split("\n")
    check("scroll region keeps header",
          lines[0] == "header" and lines[1] == "c" and
          lines[2].rstrip() == "d")

    # 7. Insert and delete lines within the screen.
    t = TermEmu(8, 4)
    t.feed("l1\r\nl2\r\nl3\r\nl4")
    t.feed(f"{E}[2;1H{E}[L")
    lines = t.render_text().split("\n")
    check("IL opens a blank line",
          lines[1].strip() == "" and lines[2] == "l2" and
          lines[3] == "l3")
    t.feed(f"{E}[2;1H{E}[M")
    lines = t.render_text().split("\n")
    check("DL closes it again",
          lines[1] == "l2" and lines[2] == "l3" and lines[3] == "")

    # 8. Insert mode shifts characters.
    t = TermEmu(8, 2)
    t.feed("abcd")
    t.feed(f"{E}[1;2H{E}[4hXY{E}[4l")
    expect(t, "insert mode shifts right", "aXYbcd\n")

    # 9. Wide (full-width) characters take two cells.
    t = TermEmu(6, 2)
    t.feed("あいう")
    expect(t, "wide chars render once each", "あいう\n")
    check("wide chars fill the line exactly",
          t.cursor_offset() == 2)
    t.feed("え")
    expect(t, "wide char wraps whole", "あいう\nえ ")

    # 10. Erasing half of a wide character erases both.
    t = TermEmu(6, 2)
    t.feed("あい")
    t.feed(f"{E}[1;4H{E}[K")
    expect(t, "EL from a wide tail clears the pair", "あ  \n")
    t = TermEmu(6, 2)
    t.feed("あい")
    t.feed(f"{E}[1;2H{E}[P")
    expect(t, "DCH across a wide char does not split it", " い\n")

    # 11. SGR and OSC pass without trace.
    t = TermEmu(10, 2)
    t.feed(f"{E}[1;31mred{E}[0m plain")
    t.feed(f"{E}]0;title\x07!")
    expect(t, "SGR and OSC ignored", "red plain!\n")
    check("no escape bytes in render",
          b"\x1b" not in screen(t))

    # 12. Device responses: CPR and DA.
    t = TermEmu(10, 3)
    got = []
    t.respond = got.append
    t.feed("abc")
    t.feed(f"{E}[6n")
    check("CPR answers cursor position", got == ["\x1b[1;4R"])
    t.feed(f"{E}[c")
    check("DA answers VT100", got[-1] == "\x1b[?1;2c")

    # 13. Cursor hide/show.
    t = TermEmu(10, 2)
    t.feed(f"{E}[?25l")
    check("hidden cursor has no offset", t.cursor_offset() == -1)
    t.feed(f"{E}[?25h")
    check("shown cursor returns", t.cursor_offset() == 0)

    # 14. Chunk safety: character-by-character feeding
    # equals whole feeding, escapes included.
    seq = ("ab\x1b[1;31mc\n\x1b]0;t\x07de\x1b[2J\x1b[Hxy"
           "\x1b[?1049hALT\x1b[?1049lz\x1b[5;2H\x1b[Kw")
    a = TermEmu(10, 3)
    a.feed(seq)
    b = TermEmu(10, 3)
    for u in units_of(seq):
        b.feed(chr(u))
    check("char-by-char equals whole", screen(a) == screen(b)
          and a.cursor_offset() == b.cursor_offset())

    # 15. Reverse index at the top scrolls down.
    t = TermEmu(6, 2)
    t.feed("one\r\ntwo")
    t.feed(f"{E}[1;1H{E}Mnew")
    lines = t.render_text().split("\n")
    check("RI scrolls region down", lines[0].rstrip() == "new" and
          lines[1] == "one")

    # 16. Resize keeps content, clamps the cursor.
    t = TermEmu(10, 3)
    t.feed("0123456789ABC")
    t.resize(6, 2)
    lines = t.render_text().split("\n")
    check("resize truncates lines",
          lines[0] == "012345" and lines[1].rstrip() == "ABC")
    check("resize clamps cursor",
          0 <= t.cursor_offset() <= len(t.render_text()))

    # 17. A CSI with an intermediate (cursor style) is
    # consumed, its final letter not printed.
    t = TermEmu(10, 2)
    t.feed(f"{E}[2 qok")
    expect(t, "intermediate CSI consumed", "ok \n")

    # 18. Tab stops.
    t = TermEmu(20, 2)
    t.feed("a\tb")
    expect(t, "tab advances to the next stop", "a       b \n")

    if failures:
        print(f"\n{len(failures)} FAILURES")
        sys.exit(1)
    print("\nall terminal emulator checks passed")
