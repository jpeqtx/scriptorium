#!/usr/bin/env python3
"""Reference battery for the BibTeX subset used by the literature
manager (BiblioStore.kt mirrors this): tolerant entry parsing
(braced / quoted / bare values, nested braces), and export that
round-trips through the parser."""
import re
import sys

def parse_bibtex(text):
    entries = []
    i = 0
    n = len(text)
    while True:
        at = text.find('@', i)
        if at < 0:
            break
        m = re.match(r'@\s*([A-Za-z]+)\s*\{', text[at:])
        if not m:
            i = at + 1
            continue
        etype = m.group(1).lower()
        start = at + m.end()
        # find the entry-closing brace at depth 1
        depth = 1
        j = start
        while j < n and depth > 0:
            if text[j] == '{':
                depth += 1
            elif text[j] == '}':
                depth -= 1
            j += 1
        body = text[start:j - 1]
        i = j
        if etype in ('comment', 'preamble', 'string'):
            continue
        # key = up to first comma at depth 0
        fields = {}
        parts = []
        depth = 0
        cur = []
        in_str = False
        for ch in body:
            if ch == '"' and (not cur or cur[-1] != '\\'):
                in_str = not in_str
            if not in_str:
                if ch == '{':
                    depth += 1
                elif ch == '}':
                    depth -= 1
                elif ch == ',' and depth == 0:
                    parts.append(''.join(cur))
                    cur = []
                    continue
            cur.append(ch)
        if cur:
            parts.append(''.join(cur))
        key = parts[0].strip() if parts else ''
        for part in parts[1:]:
            if '=' not in part:
                continue
            name, _, value = part.partition('=')
            name = name.strip().lower()
            value = value.strip()
            if value.startswith('{') and value.endswith('}'):
                value = value[1:-1]
            elif value.startswith('"') and value.endswith('"'):
                value = value[1:-1]
            # collapse nested braces and whitespace
            value = value.replace('{', '').replace('}', '')
            value = re.sub(r'\s+', ' ', value).strip()
            fields[name] = value
        entries.append({'type': etype, 'key': key, 'fields': fields})
    return entries

def export_entry(e):
    f = e['fields']
    order = ['author', 'title', 'publisher', 'journal', 'year',
             'volume', 'number', 'pages', 'isbn', 'issn', 'doi',
             'url', 'note']
    lines = [f"@{e['type']}{{{e['key']},"]
    keys = [k for k in order if f.get(k)]
    keys += [k for k in f if k not in order and f[k]]
    for idx, k in enumerate(keys):
        comma = ',' if idx < len(keys) - 1 else ''
        lines.append(f"  {k} = {{{f[k]}}}{comma}")
    lines.append('}')
    return '\n'.join(lines)

SAMPLE = r'''
@book{kyogoku1994,
  author = {京極, 夏彦},
  title = {姑獲鳥の夏},
  publisher = {講談社},
  year = {1994},
  isbn = {9784062730312}
}
@article{tanaka2020,
  author = "Tanaka, Taro and Yamada, Hanako",
  title = "A Study of {Vertical} Writing",
  journal = "Journal of Typography",
  year = 2020,
  volume = {12}, number = {3}, pages = {45--61},
  doi = {10.1000/xyz123}
}
@misc{web1, title = {Example Page}, url = {https://example.org/page}, year = {2023}}
@comment{this is ignored}
'''

def run():
    fails = 0
    es = parse_bibtex(SAMPLE)
    if len(es) != 3:
        fails += 1
        print('FAIL count', len(es))
    b = es[0]
    if not (b['type'] == 'book' and b['fields']['title'] == '姑獲鳥の夏' and b['fields']['year'] == '1994'):
        fails += 1
        print('FAIL book', b)
    a = es[1]
    if a['fields']['title'] != 'A Study of Vertical Writing':
        fails += 1
        print('FAIL article title', a['fields'].get('title'))
    if a['fields']['pages'] != '45--61' or a['fields']['doi'] != '10.1000/xyz123':
        fails += 1
        print('FAIL article fields', a['fields'])
    # round trip: export all and re-parse, fields must survive
    text = '\n\n'.join(export_entry(e) for e in es)
    es2 = parse_bibtex(text)
    if len(es2) != 3:
        fails += 1
        print('FAIL roundtrip count', len(es2))
    for e1, e2 in zip(es, es2):
        if e1['fields'] != e2['fields'] or e1['type'] != e2['type']:
            fails += 1
            print('FAIL roundtrip', e1, '->', e2)
    print('fails:', fails)
    return 1 if fails else 0

if __name__ == '__main__':
    sys.exit(run())
