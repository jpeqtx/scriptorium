#!/usr/bin/env python3
"""Round-trip test for the Csv algorithm used by CardDbStore
(Kotlin). Ports writeRow/parse exactly and fuzzes:
parse(write(rows)) must reproduce rows, for fields containing
commas, quotes, newlines, Japanese text, and empty strings.
"""
import random
import sys

def write_row(fields):
    out = []
    for i, f in enumerate(fields):
        if i > 0:
            out.append(',')
        if any(c in f for c in ',"\n\r'):
            out.append('"')
            for c in f:
                out.append('""' if c == '"' else c)
            out.append('"')
        else:
            out.append(f)
    out.append('\n')
    return ''.join(out)

def parse(text):
    rows = []
    row = []
    field = []
    in_quotes = False
    field_started = False
    i = 0
    def end_field():
        nonlocal field, field_started
        row.append(''.join(field))
        field = []
        field_started = False
    def end_row():
        nonlocal row
        end_field()
        rows.append(row)
        row = []
    while i < len(text):
        c = text[i]
        if in_quotes:
            if c == '"':
                if i + 1 < len(text) and text[i + 1] == '"':
                    field.append('"')
                    i += 1
                else:
                    in_quotes = False
            else:
                field.append(c)
        else:
            if c == '"':
                if not field_started and not field:
                    in_quotes = True
                    field_started = True
                else:
                    field.append(c)
            elif c == ',':
                end_field()
            elif c == '\n':
                end_row()
            elif c == '\r':
                pass
            else:
                field.append(c)
                field_started = True
        i += 1
    if field_started or field or row:
        end_row()
    return rows

def main():
    rng = random.Random(20261126)
    alphabet = list('abc,"\n\r ') + ['あ', '漢', '、', '。', 'Ａ', '1', '']
    fails = 0
    for trial in range(4000):
        nrows = rng.randrange(0, 5)
        rows = []
        for _ in range(nrows):
            ncols = rng.randrange(1, 6)
            row = []
            for _ in range(ncols):
                n = rng.randrange(0, 10)
                row.append(''.join(rng.choice(alphabet) for _ in range(n)))
            rows.append(row)
        text = ''.join(write_row(r) for r in rows)
        back = parse(text)
        # A trailing empty row from a final newline is not produced:
        # write ends each row with \n and parse closes the row there.
        if back != rows:
            fails += 1
            print('FAIL', trial, rows, '->', back)
            if fails > 3:
                break
    # Fixed edge cases
    assert parse('a,b\n') == [['a', 'b']]
    assert parse('a,b') == [['a', 'b']]
    assert parse('"x\ny",z\r\n') == [['x\ny', 'z']]
    assert parse('a,,b\n') == [['a', '', 'b']]
    assert parse('""\n') == [['']]
    assert parse('') == []
    assert parse('"a""b"\n') == [['a"b']]
    print('fails:', fails)
    sys.exit(1 if fails else 0)

if __name__ == '__main__':
    main()
