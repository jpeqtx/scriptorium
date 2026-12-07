# Reference implementation of the extended Encodings.detect
# (mirrors Encodings.kt after the 0.3.42 rewrite).
# "Any encoding" scope: BOMs (UTF-8/16/32), ISO-2022-JP,
# UTF-16/32 without BOM (NUL-pattern + plausibility), strict
# UTF-8, then a scored candidate round over the legacy
# encodings a manuscript can realistically arrive in.
COMMON_HAN = set("的了是在和国人这中大来上个么國這來個麼们們为為时時过過")

def strict_ok(data, codec):
    try:
        data.decode(codec)
        return True
    except Exception:
        return False

def strict_decode(data, codec):
    try:
        return data.decode(codec)
    except Exception:
        return None

def script_score(text, kind):
    s = 0
    for ch in text:
        o = ord(ch)
        if ch == '\ufffd':
            s -= 5
        elif o < 0x20 and ch not in '\t\n\r':
            s -= 5
        elif kind == 'jp':
            if 0x3040 <= o <= 0x30FF: s += 4
            elif 0x4E00 <= o <= 0x9FFF: s += 2
            elif 0x2460 <= o <= 0x24FF: s += 2   # circled numbers etc.
            elif 0x3000 <= o <= 0x303F: s += 2   # CJK punctuation
            elif 0xFF00 <= o <= 0xFF5F: s += 2   # fullwidth forms
            elif 0xAC00 <= o <= 0xD7A3: s -= 4
        elif kind in ('gb', 'big5'):
            if 0x4E00 <= o <= 0x9FFF: s += 2
            elif 0x3040 <= o <= 0x30FF: s -= 3
            elif 0xAC00 <= o <= 0xD7A3: s -= 4
            if ch in COMMON_HAN: s += 1
        elif kind == 'cyr':
            if 0x0400 <= o <= 0x04FF: s += 2
            elif 0x3040 <= o <= 0x30FF: s -= 3
            elif 0xAC00 <= o <= 0xD7A3: s -= 4
        elif kind == 'kr':
            if 0xAC00 <= o <= 0xD7A3: s += 3
            elif 0x1100 <= o <= 0x11FF: s += 1
            elif 0x3040 <= o <= 0x30FF: s -= 3
        elif kind == 'latin':
            if o < 0x80:
                if ch.isalpha(): s += 1
            elif ch in 'ÃÂ': s -= 3              # mojibake smell
            elif 0xC0 <= o <= 0xFF and ch not in '×÷': s += 1
            elif o >= 0x100: s -= 3
    return s

def plausible(text):
    if not text: return False
    bad = sum(1 for ch in text if ord(ch) < 0x20 and ch not in '\t\n\r')
    return bad <= max(1, len(text) // 100)

CANDIDATES = [  # (result name, python codec, score kind) - order breaks ties
    ("Shift_JIS", "cp932", 'jp'),
    ("EUC-JP", "euc_jp", 'jp'),
    ("GB18030", "gb18030", 'gb'),
    ("Big5", "big5", 'big5'),
    ("EUC-KR", "euc_kr", 'kr'),
    ("windows-1252", "cp1252", 'latin'),
    ("windows-1251", "cp1251", 'cyr'),
]

def detect(data: bytes) -> str:
    if not data: return "UTF-8"
    if data[:3] == b'\xef\xbb\xbf': return "UTF-8"
    if data[:4] == b'\xff\xfe\x00\x00': return "UTF-32"
    if data[:4] == b'\x00\x00\xfe\xff': return "UTF-32BE"
    if data[:2] == b'\xff\xfe': return "UTF-16"
    if data[:2] == b'\xfe\xff': return "UTF-16BE"
    # ISO-2022-JP announces itself with ESC sequences
    esc = any(data[i] == 0x1B and data[i+1] in (0x24, 0x28)
              for i in range(len(data) - 1))
    if esc and strict_ok(data, 'iso2022_jp'): return "ISO-2022-JP"
    # UTF-32 without BOM: 4-byte groups, 3 zero bytes per group
    if len(data) >= 8 and len(data) % 4 == 0:
        groups = len(data) // 4
        le = sum(1 for i in range(0, len(data), 4)
                 if data[i] != 0 and data[i+1:i+4] == b'\x00\x00\x00')
        be = sum(1 for i in range(0, len(data), 4)
                 if data[i+3] != 0 and data[i:i+3] == b'\x00\x00\x00')
        if le >= groups * 0.3:
            t = strict_decode(data, 'utf-32-le')
            if t is not None and plausible(t): return "UTF-32"
        if be >= groups * 0.3:
            t = strict_decode(data, 'utf-32-be')
            if t is not None and plausible(t): return "UTF-32BE"
    # UTF-16 without BOM: one byte of each pair is zero
    n = min(len(data), 4000); n -= n % 2
    if n >= 4:
        pairs = n // 2
        odd_zero = sum(1 for i in range(1, n, 2) if data[i] == 0)
        even_zero = sum(1 for i in range(0, n, 2) if data[i] == 0)
        if odd_zero >= pairs * 0.1 and odd_zero >= even_zero * 2:
            t = strict_decode(data, 'utf-16-le')
            if t is not None and plausible(t): return "UTF-16"
        if even_zero >= pairs * 0.1 and even_zero >= odd_zero * 2:
            t = strict_decode(data, 'utf-16-be')
            if t is not None and plausible(t): return "UTF-16BE"
    if strict_ok(data, 'utf-8'): return "UTF-8"
    # Large buffers: the winner is chosen by scoring lenient
    # decodes of head / middle / tail slices instead of full
    # decodes per candidate (0.3.71, mirrors Encodings.kt).
    if len(data) > 16384:
        slices = [data[:8192],
                  data[len(data)//2 - 2048: len(data)//2 + 2048],
                  data[-4096:]]
        best_name, best_fit = None, None
        for name, codec, kind in CANDIDATES:
            score, chars = 0, 0
            for s in slices:
                t = s.decode(codec, errors='replace')
                score += script_score(t, kind)
                chars += len(t)
            if chars == 0: continue
            fit = score / chars
            if best_fit is None or fit > best_fit:
                best_name, best_fit = name, fit
        if best_name is not None: return best_name
    # scored candidate round
    best_name, best_fit = None, None
    for name, codec, kind in CANDIDATES:
        t = strict_decode(data, codec)
        if t is None or not t: continue
        fit = script_score(t, kind) / len(t)
        if best_fit is None or fit > best_fit:
            best_name, best_fit = name, fit
    if best_name is not None: return best_name
    # nothing strict-decodes: lenient round, same scoring
    for name, codec, kind in CANDIDATES:
        t = data.decode(codec, errors='replace')
        if not t: continue
        fit = script_score(t, kind) / len(t)
        if best_fit is None or fit > best_fit:
            best_name, best_fit = name, fit
    return best_name or "Shift_JIS"

def strip_dos_eof(text):
    return text.rstrip('\x1a\x00')

def decode_text(data):
    name = detect(data)
    codec = {'Shift_JIS': 'cp932', 'EUC-JP': 'euc_jp', 'ISO-2022-JP': 'iso2022_jp',
             'GB18030': 'gb18030', 'Big5': 'big5', 'EUC-KR': 'euc_kr',
             'windows-1252': 'cp1252', 'windows-1251': 'cp1251',
             'UTF-8': 'utf-8', 'UTF-16': 'utf-16-le', 'UTF-16BE': 'utf-16-be',
             'UTF-32': 'utf-32-le', 'UTF-32BE': 'utf-32-be'}[name]
    body = data
    for bom in (b'\xef\xbb\xbf', b'\xff\xfe\x00\x00', b'\x00\x00\xfe\xff',
                b'\xff\xfe', b'\xfe\xff'):
        if body.startswith(bom):
            body = body[len(bom):]
            break
    return strip_dos_eof(body.decode(codec, errors='replace'))

JP = "吾輩は猫である。名前はまだ無い。どこで生れたかとんと見当がつかぬ。"
JP2 = "Hello, this is a test. 今日は良い天気ですね。明日も晴れるでしょう。"
tests = []
def T(text, codec, expect):
    tests.append((text.encode(codec), expect))
T(JP, 'utf-8', "UTF-8")
T(JP, 'utf-8-sig', "UTF-8")
T(JP, 'utf-16', "UTF-16")          # BOM LE
T(JP2, 'utf-16-be', "UTF-16BE")    # no BOM; ASCII-heavy (NUL-pattern detection)
T(JP, 'utf-32', "UTF-32")          # BOM LE
T(JP2, 'utf-16-le', "UTF-16")      # no BOM, ASCII-heavy
T(JP, 'cp932', "Shift_JIS")
T("①②③ 〜 テスト「引用」", 'cp932', "Shift_JIS")
T(JP, 'euc_jp', "EUC-JP")
T(JP, 'iso2022_jp', "ISO-2022-JP")
T("我们是中国人，这是一个测试文本，用于检测编码。", 'gb18030', "GB18030")
T("我們是中國人，這是一個測試文本，用於檢測編碼。", 'big5', "Big5")
T("우리는 한국 사람입니다. 이것은 부호화 검출을 위한 테스트입니다.", 'euc_kr', "EUC-KR")
T("Bonjour, ceci est un texte français avec des caractères accentués : é è ê à ç ù.", 'cp1252', "windows-1252")
T(JP2, 'utf-32-le', "UTF-32")      # no BOM, ASCII-heavy
T("Это русский текст для проверки определения кодировки документа.", 'cp1251', "windows-1251")
# Large files (>16KB) take the sampled path (0.3.71).
T(JP * 400, 'cp932', "Shift_JIS")
T("我们是中国人，这是一个测试文本，用于检测编码。" * 400, 'gb18030', "GB18030")
T("我們是中國人，這是一個測試文本，用於檢測編碼。" * 400, 'big5', "Big5")
T("우리는 한국 사람입니다. 이것은 부호화 검출을 위한 테스트입니다." * 300, 'euc_kr', "EUC-KR")
T(JP * 400, 'euc_jp', "EUC-JP")
# DOS-era file: CP932 + CRLF + trailing ^Z EOF marker
_dos = JP.replace('。', '。\r\n').encode('cp932') + b'\x1a'
assert detect(_dos) == "Shift_JIS", detect(_dos)
assert '\x1a' not in decode_text(_dos)
print("DOS ^Z handling: OK")

fails = 0
for data, expect in tests:
    got = detect(data)
    ok = got == expect
    if not ok:
        fails += 1
        print(f"FAIL expect={expect} got={got} bytes[:12]={data[:12].hex()}")
print(f"encodings_test: {len(tests)-fails}/{len(tests)} passed")
assert fails == 0
