#!/usr/bin/env python3
"""Reference battery for the poem modes' mora counter and the
one-file-per-poem text format (PoemStore.kt mirrors this).

Mora rules: every kana counts 1, except small kana
(ぁぃぅぇぉゃゅょゎ) which merge with the preceding kana (0);
っ and ー count 1 each; kanji and other characters count 1 each
(a guide only — a kanji's reading is not known); spaces and
punctuation (、。・) do not count.
"""
import sys

SMALL = set('ぁぃぅぇぉゃゅょゎゕゖァィゥェォャュョヮ')
SKIP = set(' 　、。・／/')

def count_mora(s):
    n = 0
    for ch in s:
        if ch in SKIP:
            continue
        if ch in SMALL:
            continue
        n += 1
    return n

SEP = '――'

def serialize(poem):
    lines = list(poem['phrases'])
    lines.append('')
    lines.append(SEP)
    lines.append(f"種別: {poem['kind']}")
    lines.append(f"作成日: {poem['date']}")
    if poem.get('author'):
        lines.append(f"作者: {poem['author']}")
    for i, r in enumerate(poem.get('readings', [])):
        if r:
            lines.append(f"読み{i + 1}: {r}")
    if poem.get('place'):
        lines.append(f"作成場所: {poem['place']}")
    if poem.get('kigo'):
        lines.append(f"季語: {poem['kigo']}")
    if poem.get('tags'):
        lines.append('タグ: ' + ', '.join(poem['tags']))
    if poem.get('note'):
        lines.append(f"思い: {poem['note']}")
    return '\n'.join(lines) + '\n'

def parse(text):
    lines = text.replace('\r\n', '\n').split('\n')
    phrases = []
    meta = {}
    in_meta = False
    for line in lines:
        if line.strip() == SEP:
            in_meta = True
            continue
        if in_meta:
            if ': ' in line or '：' in line:
                k, _, v = line.replace('：', ': ').partition(': ')
                meta[k.strip()] = v.strip()
            elif line.strip():
                # continuation of the note
                meta['思い'] = (meta.get('思い', '') + '\n' + line).strip()
        else:
            if line.strip() == '':
                continue
            phrases.append(line)
    numbered = {}
    for k, v in meta.items():
        if k.startswith('読み') and k[2:].isdigit():
            numbered[int(k[2:])] = v
    size = max([len(phrases)] + list(numbered.keys()))
    readings = [numbered.get(i + 1, '') for i in range(size)]
    return {
        'phrases': phrases,
        'readings': readings,
        'kind': meta.get('種別', ''),
        'author': meta.get('作者', ''),
        'date': meta.get('作成日', ''),
        'place': meta.get('作成場所', ''),
        'kigo': meta.get('季語', ''),
        'tags': [t.strip() for t in meta.get('タグ', '').split(',') if t.strip()],
        'note': meta.get('思い', ''),
    }

def run():
    fails = 0
    cases = [
        ('ふるいけや', 5), ('かわずとびこむ', 7), ('みずのおと', 5),
        ('きょう', 2), ('ずっと', 3), ('とうきょう', 4),
        ('ちょっとまって', 6), ('ラーメン', 4), ('東京', 2),
        ('あいうえお', 5), ('', 0), ('、', 0),
    ]
    for s, want in cases:
        got = count_mora(s)
        if got != want:
            fails += 1
            print(f'FAIL mora {s}: {got} != {want}')
    poem = {
        'phrases': ['古池や', '蛙飛びこむ', '水の音'],
        'readings': ['ふるいけや', 'かわずとびこむ', 'みずのおと'],
        'kind': '俳句', 'date': '2026-11-26', 'author': '水守月舟', 'place': '中野',
        'kigo': '蛙', 'tags': ['春', '水'], 'note': '静けさ',
    }
    back = parse(serialize(poem))
    for key in ('phrases', 'readings', 'kind', 'date', 'author', 'place', 'kigo', 'tags', 'note'):
        if back[key] != poem[key]:
            fails += 1
            print(f'FAIL roundtrip {key}: {back[key]!r} != {poem[key]!r}')
    # a bare poem file without metadata still parses as phrases
    bare = parse('五月雨を\nあつめて早し\n最上川\n')
    if bare['phrases'] != ['五月雨を', 'あつめて早し', '最上川']:
        fails += 1
        print('FAIL bare', bare)
    if bare['readings'] != ['', '', '']:
        fails += 1
        print('FAIL bare readings', bare['readings'])
    # the effective count: a kana reading counts exactly, the
    # bare phrase counts kanji as 1 (a guide)
    def effective(poem, i):
        r = poem['readings'][i] if i < len(poem['readings']) else ''
        return count_mora(r) if r.strip() else count_mora(poem['phrases'][i])
    tokyo = {'phrases': ['東京の空'], 'readings': ['とうきょうのそら']}
    if effective(tokyo, 0) != 7:
        fails += 1
        print('FAIL effective reading', effective(tokyo, 0))
    tokyo2 = {'phrases': ['東京の空'], 'readings': ['']}
    if effective(tokyo2, 0) != 4:
        fails += 1
        print('FAIL effective guide', effective(tokyo2, 0))
    # a poem with readings only on some phrases round-trips
    partial = {
        'phrases': ['東京', 'の', '空'], 'readings': ['とうきょう', '', 'そら'],
        'kind': '俳句', 'date': '2026-11-26', 'place': '', 'kigo': '',
        'tags': [], 'note': '',
    }
    back2 = parse(serialize(partial))
    if back2['readings'][:3] != ['とうきょう', '', 'そら']:
        fails += 1
        print('FAIL partial readings', back2['readings'])
    print('fails:', fails)
    return 1 if fails else 0

if __name__ == '__main__':
    sys.exit(run())


def phrase_name(kind, index, count):
    if kind != "短歌" and count == 3:
        return ["上五", "中七", "下五"][index]
    if index == 0:
        return "初句"
    if index == count - 1 and count >= 3:
        return "結句"
    return ["", "一", "二", "三", "四", "五"][index + 1] + "句"


assert [phrase_name("短歌", i, 5) for i in range(5)] == ["初句", "二句", "三句", "四句", "結句"]
assert [phrase_name("俳句", i, 3) for i in range(3)] == ["上五", "中七", "下五"]
assert [phrase_name("川柳", i, 3) for i in range(3)] == ["上五", "中七", "下五"]
print("phrase_name OK")
