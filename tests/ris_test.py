#!/usr/bin/env python3
"""Reference battery for RIS import/export in the
literature manager (BiblioStore.kt mirrors this).

RIS records are tag lines "XX  - value", closed by ER.
TY maps book->BOOK, article->JOUR, web->ELEC, other->GEN.
Authors split into one AU line each; pages "12-25" become
SP/EP. Import is tolerant: unknown tags are ignored, a
record without ER still closes at the next TY or EOF.
"""
import re
import sys

TY_OUT = {'book': 'BOOK', 'article': 'JOUR', 'web': 'ELEC', 'other': 'GEN'}
TY_IN = {'BOOK': 'book', 'JOUR': 'article', 'JFULL': 'article',
         'ELEC': 'web', 'GEN': 'other', 'CHAP': 'book'}


def split_authors(authors):
    parts = re.split(r'[、,，]|\s+and\s+', authors)
    return [p.strip() for p in parts if p.strip()]


def to_ris(entries):
    out = []
    for e in entries:
        out.append(f"TY  - {TY_OUT.get(e['type'], 'GEN')}")
        if e['title']:
            out.append(f"TI  - {e['title']}")
        for a in split_authors(e['authors']):
            out.append(f"AU  - {a}")
        if e['year']:
            out.append(f"PY  - {e['year']}")
        if e['publisher']:
            out.append(f"PB  - {e['publisher']}")
        if e['journal']:
            out.append(f"JO  - {e['journal']}")
        if e['volume']:
            out.append(f"VL  - {e['volume']}")
        if e['pages']:
            m = re.match(r'^(.+?)\s*[-–—]\s*(.+)$', e['pages'])
            if m:
                out.append(f"SP  - {m.group(1)}")
                out.append(f"EP  - {m.group(2)}")
            else:
                out.append(f"SP  - {e['pages']}")
        if e['isbn']:
            out.append(f"SN  - {e['isbn']}")
        if e['doi']:
            out.append(f"DO  - {e['doi']}")
        if e['url']:
            out.append(f"UR  - {e['url']}")
        for t in e['tags']:
            out.append(f"KW  - {t}")
        out.append("ER  - ")
    return '\n'.join(out) + '\n'


def parse_ris(text):
    entries = []
    cur = None

    def flush():
        nonlocal cur
        if cur is not None:
            entries.append(cur)
            cur = None

    for line in text.replace('\r\n', '\n').split('\n'):
        m = re.match(r'^([A-Z0-9]{2})  - ?(.*)$', line)
        if not m:
            continue
        tag, value = m.group(1), m.group(2).strip()
        if tag == 'TY':
            flush()
            cur = {'type': TY_IN.get(value, 'other'), 'title': '',
                   'authors': [], 'year': '', 'publisher': '',
                   'journal': '', 'volume': '', 'sp': '', 'ep': '',
                   'isbn': '', 'doi': '', 'url': '', 'tags': []}
            continue
        if cur is None:
            continue
        if tag == 'ER':
            flush()
        elif tag == 'TI':
            cur['title'] = value
        elif tag == 'AU':
            cur['authors'].append(value)
        elif tag == 'PY' or tag == 'Y1':
            cur['year'] = value[:4]
        elif tag == 'PB':
            cur['publisher'] = value
        elif tag == 'JO' or tag == 'T2':
            if not cur['journal']:
                cur['journal'] = value
        elif tag == 'VL':
            cur['volume'] = value
        elif tag == 'SP':
            cur['sp'] = value
        elif tag == 'EP':
            cur['ep'] = value
        elif tag == 'SN':
            cur['isbn'] = value
        elif tag == 'DO':
            cur['doi'] = value
        elif tag == 'UR':
            cur['url'] = value
        elif tag == 'KW':
            cur['tags'].append(value)
    flush()
    out = []
    for c in entries:
        pages = c['sp'] + ('-' + c['ep'] if c['ep'] else '')
        out.append({
            'type': c['type'], 'title': c['title'],
            'authors': '、'.join(c['authors']), 'year': c['year'],
            'publisher': c['publisher'], 'journal': c['journal'],
            'volume': c['volume'], 'pages': pages, 'isbn': c['isbn'],
            'doi': c['doi'], 'url': c['url'], 'tags': c['tags'],
        })
    return out


def run():
    fails = 0
    entries = [
        {'type': 'book', 'title': '港の歴史', 'authors': '山田太郎、佐藤花',
         'year': '1998', 'publisher': '港出版', 'journal': '', 'volume': '',
         'pages': '', 'isbn': '9784000000000', 'doi': '', 'url': '',
         'tags': ['歴史', '港']},
        {'type': 'article', 'title': '灯台の光', 'authors': '鈴木一郎',
         'year': '2020', 'publisher': '', 'journal': '灯台研究',
         'volume': '12', 'pages': '33-48', 'isbn': '',
         'doi': '10.1000/xyz', 'url': 'https://example.jp/a', 'tags': []},
    ]
    text = to_ris(entries)
    back = parse_ris(text)
    if back != entries:
        fails += 1
        print('FAIL roundtrip')
        print(' got:', back)
        print(' want:', entries)
    # tolerant import: CRLF, unknown tags, missing ER at EOF
    raw = ("TY  - JOUR\r\nTI  - 題名\r\nXX  - 無視\r\n"
           "AU  - 高橋\r\nY1  - 2019/05/01\r\nSP  - 5\r\n")
    got = parse_ris(raw)
    if len(got) != 1 or got[0]['title'] != '題名' or got[0]['year'] != '2019' \
            or got[0]['pages'] != '5' or got[0]['authors'] != '高橋':
        fails += 1
        print('FAIL tolerant', got)
    print('fails:', fails)
    return 1 if fails else 0


if __name__ == '__main__':
    sys.exit(run())
