#!/usr/bin/env python3
"""Reference implementation + battery for the card DB formula
engine (Kotlin Formula.kt mirrors this file's semantics).

Syntax (Excel-flavoured):
  refs        [項目名]
  literals    123  1.5  "文字列"  TRUE  FALSE
  operators   + - * / % ^ &  = <> < <= > >=  ( )  unary -
  functions   SUM AVERAGE MIN MAX COUNT ABS INT ROUND ROUNDUP
              ROUNDDOWN MOD POWER SQRT EXP LN LOG10
              LEN LEFT RIGHT MID CONCAT UPPER LOWER TRIM
              SUBSTITUTE FIND VALUE
              IF IFERROR AND OR NOT
              TODAY NOW DATE YEAR MONTH DAY WEEKDAY DATEDIF

Values: Num / Str / Date / Bool / Empty / Err(#VALUE! etc.)
"""
import math
import re
import sys
from datetime import date, timedelta

class V:
    def __init__(self, kind, val=None):
        self.kind = kind  # num str date bool empty err
        self.val = val
    def __repr__(self):
        return f"V({self.kind},{self.val!r})"

EMPTY = V('empty')
def Num(x): return V('num', float(x))
def Str(s): return V('str', s)
def Err(e): return V('err', e)
def Bool(b): return V('bool', bool(b))
def Date(d): return V('date', d)

DATE_RE = re.compile(r'^(\d{4})-(\d{1,2})-(\d{1,2})$')

def parse_date(s):
    m = DATE_RE.match(s.strip())
    if not m:
        return None
    try:
        return date(int(m.group(1)), int(m.group(2)), int(m.group(3)))
    except ValueError:
        return None

def fmt_num(x):
    if x == int(x) and abs(x) < 1e15:
        return str(int(x))
    s = f"{x:.10f}".rstrip('0').rstrip('.')
    return s if s else '0'

def to_number(v):
    if v.kind == 'err': return v
    if v.kind == 'num': return v
    if v.kind == 'bool': return Num(1 if v.val else 0)
    if v.kind == 'empty': return Num(0)
    if v.kind == 'date': return Num(v.val.toordinal())
    if v.kind == 'str':
        s = v.val.strip()
        if s == '': return Num(0)
        try: return Num(float(s))
        except ValueError:
            d = parse_date(s)
            if d: return Num(d.toordinal())
            return Err('#VALUE!')
    return Err('#VALUE!')

def to_date(v):
    if v.kind == 'err': return v
    if v.kind == 'date': return v
    if v.kind == 'str':
        d = parse_date(v.val)
        return Date(d) if d else Err('#VALUE!')
    if v.kind == 'num':
        try: return Date(date.fromordinal(int(v.val)))
        except (ValueError, OverflowError): return Err('#VALUE!')
    return Err('#VALUE!')

def to_string(v):
    if v.kind == 'err': return v
    if v.kind == 'str': return v.val
    if v.kind == 'num': return fmt_num(v.val)
    if v.kind == 'date': return v.val.isoformat()
    if v.kind == 'bool': return 'TRUE' if v.val else 'FALSE'
    return ''

def to_bool(v):
    if v.kind == 'err': return v
    if v.kind == 'bool': return v
    if v.kind == 'num': return Bool(v.val != 0)
    if v.kind == 'str':
        s = v.val.strip().upper()
        if s == 'TRUE': return Bool(True)
        if s == 'FALSE': return Bool(False)
        n = to_number(v)
        return n if n.kind == 'err' else Bool(n.val != 0)
    if v.kind == 'empty': return Bool(False)
    return Err('#VALUE!')

def display(v):
    if v.kind == 'err': return v.val
    return to_string(v)

# ---------------- tokenizer ----------------

class Tok:
    def __init__(self, kind, val):
        self.kind, self.val = kind, val
    def __repr__(self): return f"T({self.kind},{self.val!r})"

def tokenize(s):
    toks = []
    i = 0
    while i < len(s):
        c = s[i]
        if c in ' \t\r\n':
            i += 1
        elif c == '[':
            j = s.find(']', i + 1)
            if j < 0: raise ValueError('unclosed [')
            toks.append(Tok('ref', s[i + 1:j]))
            i = j + 1
        elif c == '"':
            buf = []
            i += 1
            while i < len(s):
                if s[i] == '"':
                    if i + 1 < len(s) and s[i + 1] == '"':
                        buf.append('"'); i += 2
                    else:
                        i += 1; break
                else:
                    buf.append(s[i]); i += 1
            else:
                raise ValueError('unclosed string')
            toks.append(Tok('str', ''.join(buf)))
        elif c.isdigit() or (c == '.' and i + 1 < len(s) and s[i + 1].isdigit()):
            j = i
            while j < len(s) and (s[j].isdigit() or s[j] == '.'):
                j += 1
            toks.append(Tok('num', float(s[i:j])))
            i = j
        elif c.isalpha() or c == '_':
            j = i
            while j < len(s) and (s[j].isalnum() or s[j] == '_'):
                j += 1
            toks.append(Tok('ident', s[i:j].upper()))
            i = j
        elif s.startswith('<>', i) or s.startswith('<=', i) or s.startswith('>=', i):
            toks.append(Tok('op', s[i:i + 2])); i += 2
        elif c in '+-*/%^&=<>(),':
            toks.append(Tok('op', c)); i += 1
        else:
            raise ValueError(f'bad char {c!r}')
    toks.append(Tok('end', None))
    return toks

# ---------------- parser (AST as tuples) ----------------

class Parser:
    def __init__(self, toks):
        self.toks, self.pos = toks, 0
    def peek(self): return self.toks[self.pos]
    def next(self):
        t = self.toks[self.pos]; self.pos += 1; return t
    def expect_op(self, op):
        t = self.next()
        if t.kind != 'op' or t.val != op: raise ValueError(f'expected {op}')
    def parse(self):
        node = self.cmp()
        if self.peek().kind != 'end': raise ValueError('trailing tokens')
        return node
    def cmp(self):
        left = self.concat()
        t = self.peek()
        if t.kind == 'op' and t.val in ('=', '<>', '<', '<=', '>', '>='):
            self.next()
            return ('bin', t.val, left, self.concat())
        return left
    def concat(self):
        node = self.add()
        while self.peek().kind == 'op' and self.peek().val == '&':
            self.next(); node = ('bin', '&', node, self.add())
        return node
    def add(self):
        node = self.mul()
        while self.peek().kind == 'op' and self.peek().val in ('+', '-'):
            op = self.next().val; node = ('bin', op, node, self.mul())
        return node
    def mul(self):
        node = self.pow()
        while self.peek().kind == 'op' and self.peek().val in ('*', '/', '%'):
            op = self.next().val; node = ('bin', op, node, self.pow())
        return node
    def pow(self):
        base = self.unary()
        if self.peek().kind == 'op' and self.peek().val == '^':
            self.next(); return ('bin', '^', base, self.pow())
        return base
    def unary(self):
        t = self.peek()
        if t.kind == 'op' and t.val == '-':
            self.next(); return ('neg', self.unary())
        if t.kind == 'op' and t.val == '+':
            self.next(); return self.unary()
        return self.primary()
    def primary(self):
        t = self.next()
        if t.kind == 'num': return ('lit', Num(t.val))
        if t.kind == 'str': return ('lit', Str(t.val))
        if t.kind == 'ref': return ('ref', t.val)
        if t.kind == 'ident':
            if t.val == 'TRUE': return ('lit', Bool(True))
            if t.val == 'FALSE': return ('lit', Bool(False))
            self.expect_op('(')
            args = []
            if not (self.peek().kind == 'op' and self.peek().val == ')'):
                args.append(self.cmp())
                while self.peek().kind == 'op' and self.peek().val == ',':
                    self.next(); args.append(self.cmp())
            self.expect_op(')')
            return ('call', t.val, args)
        if t.kind == 'op' and t.val == '(':
            node = self.cmp()
            self.expect_op(')')
            return node
        raise ValueError(f'unexpected {t}')

# ---------------- evaluator ----------------

class Ctx:
    def __init__(self, resolve, today=None):
        self.resolve = resolve      # name -> V (raw field value)
        self.today = today or date.today()
        self.visiting = set()       # formula cycle detection

def ev(node, ctx):
    kind = node[0]
    if kind == 'lit': return node[1]
    if kind == 'ref': return ctx.resolve(node[1])
    if kind == 'neg':
        v = ev(node[1], ctx)
        n = to_number(v)
        return n if n.kind == 'err' else Num(-n.val)
    if kind == 'bin':
        return ev_bin(node[1], node[2], node[3], ctx)
    if kind == 'call':
        return ev_call(node[1], node[2], ctx)
    raise ValueError(kind)

def ev_bin(op, ln, rn, ctx):
    if op == '&':
        a, b = ev(ln, ctx), ev(rn, ctx)
        if a.kind == 'err': return a
        if b.kind == 'err': return b
        return Str(to_string(a) + to_string(b))
    a, b = ev(ln, ctx), ev(rn, ctx)
    if a.kind == 'err': return a
    if b.kind == 'err': return b
    if op in ('=', '<>', '<', '<=', '>', '>='):
        return compare(op, a, b)
    # date arithmetic first
    if op in ('+', '-'):
        da = a if a.kind == 'date' else (to_date(a) if a.kind == 'str' and parse_date(a.val) else None)
        db = b if b.kind == 'date' else (to_date(b) if b.kind == 'str' and parse_date(b.val) else None)
        if da is not None and db is not None and op == '-':
            return Num((da.val - db.val).days)
        if da is not None and b.kind in ('num', 'str'):
            nb = to_number(b)
            if nb.kind == 'err': return nb
            return Date(da.val + timedelta(days=int(nb.val)) if op == '+' else da.val - timedelta(days=int(nb.val)))
        if db is not None and op == '+' and a.kind in ('num', 'str'):
            na = to_number(a)
            if na.kind == 'err': return na
            return Date(db.val + timedelta(days=int(na.val)))
    na, nb = to_number(a), to_number(b)
    if na.kind == 'err': return na
    if nb.kind == 'err': return nb
    x, y = na.val, nb.val
    if op == '+': return Num(x + y)
    if op == '-': return Num(x - y)
    if op == '*': return Num(x * y)
    if op == '/':
        return Err('#DIV/0!') if y == 0 else Num(x / y)
    if op == '%':
        return Err('#DIV/0!') if y == 0 else Num(x - math.floor(x / y) * y if y != 0 else x)
    if op == '^':
        try: return Num(math.pow(x, y))
        except (ValueError, OverflowError): return Err('#NUM!')
    return Err('#VALUE!')

def compare(op, a, b):
    na, nb = to_number(a), to_number(b)
    if na.kind != 'err' and nb.kind != 'err' and not (a.kind == 'str' and parse_date(a.val) and b.kind == 'str' and not _numlike(b)):
        pass
    if a.kind == 'date' or b.kind == 'date' or (a.kind == 'str' and parse_date(a.val)) or (b.kind == 'str' and parse_date(b.val)):
        da, db = to_date(a), to_date(b)
        if da.kind != 'err' and db.kind != 'err':
            c = (da.val > db.val) - (da.val < db.val)
            return _cmp_result(op, c)
    if na.kind != 'err' and nb.kind != 'err' and a.kind != 'str' or (na.kind != 'err' and nb.kind != 'err' and _numlike(a) and _numlike(b)):
        c = (na.val > nb.val) - (na.val < nb.val)
        return _cmp_result(op, c)
    sa, sb = to_string(a), to_string(b)
    if op == '=': return Bool(sa.lower() == sb.lower())
    if op == '<>': return Bool(sa.lower() != sb.lower())
    c = (sa > sb) - (sa < sb)
    return _cmp_result(op, c)

def _numlike(v):
    if v.kind == 'num': return True
    if v.kind == 'str':
        try: float(v.val.strip()); return True
        except ValueError: return False
    return v.kind in ('bool', 'empty', 'date')

def _cmp_result(op, c):
    return Bool({'=': c == 0, '<>': c != 0, '<': c < 0, '<=': c <= 0, '>': c > 0, '>=': c >= 0}[op])

def _nums(args, ctx):
    out = []
    for a in args:
        v = ev(a, ctx)
        if v.kind == 'err': return v
        if v.kind == 'empty': continue
        n = to_number(v)
        if n.kind == 'err': continue  # Excel ignores text in aggregates
        out.append(n.val)
    return out

def ev_call(name, args, ctx):
    # lazy functions first
    if name == 'IF':
        if len(args) not in (2, 3): return Err('#VALUE!')
        c = to_bool(ev(args[0], ctx))
        if c.kind == 'err': return c
        if c.val: return ev(args[1], ctx)
        return ev(args[2], ctx) if len(args) == 3 else Bool(False)
    if name == 'IFERROR':
        if len(args) != 2: return Err('#VALUE!')
        v = ev(args[0], ctx)
        return ev(args[1], ctx) if v.kind == 'err' else v
    vals = [ev(a, ctx) for a in args]
    for v in vals:
        if v.kind == 'err' and name not in ('AND', 'OR'):
            return v
    def need(n):
        return len(vals) == n
    if name in ('SUM', 'AVERAGE', 'MIN', 'MAX', 'COUNT'):
        ns = _nums(args, ctx)
        if isinstance(ns, V): return ns
        if name == 'SUM': return Num(sum(ns))
        if name == 'COUNT': return Num(len(ns))
        if name == 'AVERAGE':
            return Err('#DIV/0!') if not ns else Num(sum(ns) / len(ns))
        if name == 'MIN': return Num(min(ns) if ns else 0)
        if name == 'MAX': return Num(max(ns) if ns else 0)
    if name == 'AND':
        out = True
        for v in vals:
            b = to_bool(v)
            if b.kind == 'err': return b
            out = out and b.val
        return Bool(out)
    if name == 'OR':
        out = False
        for v in vals:
            b = to_bool(v)
            if b.kind == 'err': return b
            out = out or b.val
        return Bool(out)
    if name == 'NOT':
        if not need(1): return Err('#VALUE!')
        b = to_bool(vals[0])
        return b if b.kind == 'err' else Bool(not b.val)
    if name in ('ABS', 'INT', 'SQRT', 'EXP', 'LN', 'LOG10'):
        if not need(1): return Err('#VALUE!')
        n = to_number(vals[0])
        if n.kind == 'err': return n
        x = n.val
        if name == 'ABS': return Num(abs(x))
        if name == 'INT': return Num(math.floor(x))
        if name == 'SQRT': return Err('#NUM!') if x < 0 else Num(math.sqrt(x))
        if name == 'EXP': return Num(math.exp(x))
        if name == 'LN': return Err('#NUM!') if x <= 0 else Num(math.log(x))
        if name == 'LOG10': return Err('#NUM!') if x <= 0 else Num(math.log10(x))
    if name in ('ROUND', 'ROUNDUP', 'ROUNDDOWN'):
        if len(vals) not in (1, 2): return Err('#VALUE!')
        n = to_number(vals[0])
        if n.kind == 'err': return n
        d = 0
        if len(vals) == 2:
            nd = to_number(vals[1])
            if nd.kind == 'err': return nd
            d = int(nd.val)
        x, f = n.val, 10 ** d
        if name == 'ROUND':
            return Num(math.floor(abs(x) * f + 0.5) / f * (1 if x >= 0 else -1))
        if name == 'ROUNDUP':
            return Num(math.ceil(abs(x) * f) / f * (1 if x >= 0 else -1))
        return Num(math.floor(abs(x) * f) / f * (1 if x >= 0 else -1))
    if name == 'MOD':
        if not need(2): return Err('#VALUE!')
        a, b = to_number(vals[0]), to_number(vals[1])
        if a.kind == 'err': return a
        if b.kind == 'err': return b
        if b.val == 0: return Err('#DIV/0!')
        return Num(a.val - math.floor(a.val / b.val) * b.val)
    if name == 'POWER':
        if not need(2): return Err('#VALUE!')
        a, b = to_number(vals[0]), to_number(vals[1])
        if a.kind == 'err': return a
        if b.kind == 'err': return b
        try: return Num(math.pow(a.val, b.val))
        except (ValueError, OverflowError): return Err('#NUM!')
    if name == 'LEN':
        if not need(1): return Err('#VALUE!')
        return Num(len(to_string(vals[0])))
    if name in ('LEFT', 'RIGHT'):
        if len(vals) not in (1, 2): return Err('#VALUE!')
        s = to_string(vals[0])
        n = 1
        if len(vals) == 2:
            nv = to_number(vals[1])
            if nv.kind == 'err': return nv
            n = max(0, int(nv.val))
        return Str(s[:n] if name == 'LEFT' else (s[len(s) - n:] if n > 0 else ''))
    if name == 'MID':
        if not need(3): return Err('#VALUE!')
        s = to_string(vals[0])
        st, ln = to_number(vals[1]), to_number(vals[2])
        if st.kind == 'err': return st
        if ln.kind == 'err': return ln
        start = max(0, int(st.val) - 1)
        return Str(s[start:start + max(0, int(ln.val))])
    if name in ('CONCAT', 'CONCATENATE'):
        parts = []
        for v in vals:
            parts.append(to_string(v))
        return Str(''.join(parts))
    if name == 'UPPER':
        return Str(to_string(vals[0]).upper()) if need(1) else Err('#VALUE!')
    if name == 'LOWER':
        return Str(to_string(vals[0]).lower()) if need(1) else Err('#VALUE!')
    if name == 'TRIM':
        return Str(' '.join(to_string(vals[0]).split())) if need(1) else Err('#VALUE!')
    if name == 'SUBSTITUTE':
        if len(vals) not in (3, 4): return Err('#VALUE!')
        s, old, new = to_string(vals[0]), to_string(vals[1]), to_string(vals[2])
        if old == '': return Str(s)
        if len(vals) == 3: return Str(s.replace(old, new))
        nv = to_number(vals[3])
        if nv.kind == 'err': return nv
        return Str(s.replace(old, new, int(nv.val)))
    if name == 'FIND':
        if not need(2): return Err('#VALUE!')
        idx = to_string(vals[1]).find(to_string(vals[0]))
        return Err('#VALUE!') if idx < 0 else Num(idx + 1)
    if name == 'VALUE':
        if not need(1): return Err('#VALUE!')
        v = vals[0]
        d = parse_date(v.val) if v.kind == 'str' else None
        if d: return Date(d)
        return to_number(v)
    if name == 'TODAY':
        return Date(ctx.today)
    if name == 'NOW':
        return Date(ctx.today)
    if name == 'DATE':
        if not need(3): return Err('#VALUE!')
        ys = [to_number(v) for v in vals]
        for y in ys:
            if y.kind == 'err': return y
        try: return Date(date(int(ys[0].val), int(ys[1].val), int(ys[2].val)))
        except ValueError: return Err('#VALUE!')
    if name in ('YEAR', 'MONTH', 'DAY'):
        if not need(1): return Err('#VALUE!')
        d = to_date(vals[0])
        if d.kind == 'err': return d
        return Num({'YEAR': d.val.year, 'MONTH': d.val.month, 'DAY': d.val.day}[name])
    if name == 'WEEKDAY':
        if not need(1): return Err('#VALUE!')
        d = to_date(vals[0])
        if d.kind == 'err': return d
        # Excel default: 1=Sunday .. 7=Saturday
        return Num((d.val.weekday() + 1) % 7 + 1)
    if name == 'DATEDIF':
        if not need(3): return Err('#VALUE!')
        a, b = to_date(vals[0]), to_date(vals[1])
        if a.kind == 'err': return a
        if b.kind == 'err': return b
        unit = to_string(vals[2]).upper()
        if b.val < a.val: return Err('#NUM!')
        if unit == 'D': return Num((b.val - a.val).days)
        if unit == 'Y':
            y = b.val.year - a.val.year
            if (b.val.month, b.val.day) < (a.val.month, a.val.day): y -= 1
            return Num(y)
        if unit == 'M':
            m = (b.val.year - a.val.year) * 12 + (b.val.month - a.val.month)
            if b.val.day < a.val.day: m -= 1
            return Num(m)
        return Err('#VALUE!')
    return Err('#NAME?')

def evaluate(formula, fields, today=None):
    """fields: dict name -> raw string value. Returns display string."""
    cache = {}
    def resolve(name):
        if name in cache: return cache[name]
        f = fields.get(name)
        if f is None: return Err('#REF!')
        if isinstance(f, tuple) and f and f[0] == 'formula':
            key = name
            if key in ctx.visiting: return Err('#CIRC!')
            ctx.visiting.add(key)
            try:
                v = ev(Parser(tokenize(f[1])).parse(), ctx)
            except ValueError:
                v = Err('#VALUE!')
            ctx.visiting.discard(key)
            cache[name] = v
            return v
        raw = f
        if raw == '' or raw is None: return EMPTY
        return Str(raw)
    ctx = Ctx(resolve, today)
    try:
        return display(ev(Parser(tokenize(formula)).parse(), ctx))
    except ValueError:
        return '#VALUE!'

# ---------------- battery ----------------

def run():
    F = {'単価': '120', '数量': '3', '品名': 'りんご', '日付': '2026-11-26',
         '空': '', '割引率': '0.1', 'メモ': 'Hello World'}
    cases = [
        ('[単価]*[数量]', '360'),
        ('[単価]*[数量]*(1-[割引率])', '324'),
        ('1+2*3', '7'),
        ('(1+2)*3', '9'),
        ('2^10', '1024'),
        ('10%3', '1'),
        ('10/4', '2.5'),
        ('1/0', '#DIV/0!'),
        ('"合計: "&[単価]*[数量]', '合計: 360'),
        ('[品名]&"ジュース"', 'りんごジュース'),
        ('SUM([単価],[数量],10)', '133'),
        ('AVERAGE([単価],[数量])', '61.5'),
        ('MIN(3,1,2)', '1'),
        ('MAX(3,1,2)', '3'),
        ('COUNT(1,"a",2)', '2'),
        ('ABS(-5)', '5'),
        ('INT(-1.5)', '-2'),
        ('ROUND(2.5)', '3'),
        ('ROUND(-2.5)', '-3'),
        ('ROUND(3.14159,2)', '3.14'),
        ('ROUNDUP(3.14159,2)', '3.15'),
        ('ROUNDDOWN(3.149,2)', '3.14'),
        ('MOD(-3,2)', '1'),
        ('POWER(2,0.5)', '1.4142135624'),
        ('SQRT(-1)', '#NUM!'),
        ('LEN([メモ])', '11'),
        ('LEFT([メモ],5)', 'Hello'),
        ('RIGHT([メモ],5)', 'World'),
        ('MID([メモ],7,3)', 'Wor'),
        ('UPPER("abc")', 'ABC'),
        ('LOWER("ABC")', 'abc'),
        ('TRIM("  a  b  ")', 'a b'),
        ('SUBSTITUTE("a-b-a","a","x")', 'x-b-x'),
        ('SUBSTITUTE("a-b-a","a","x",1)', 'x-b-a'),
        ('FIND("o",[メモ])', '5'),
        ('FIND("z",[メモ])', '#VALUE!'),
        ('VALUE("42")+1', '43'),
        ('IF([数量]>=3,"多い","少ない")', '多い'),
        ('IF([数量]>=5,"多い","少ない")', '少ない'),
        ('IF(TRUE,1,1/0)', '1'),
        ('IFERROR(1/0,"エラー")', 'エラー'),
        ('IFERROR([単価],"エラー")', '120'),
        ('AND(1,TRUE)', 'TRUE'),
        ('OR(0,FALSE)', 'FALSE'),
        ('NOT(TRUE)', 'FALSE'),
        ('[日付]+7', '2026-12-03'),
        ('[日付]-[日付]', '0'),
        ('DATE(2026,1,31)+1', '2026-02-01'),
        ('YEAR([日付])', '2026'),
        ('MONTH([日付])', '11'),
        ('DAY([日付])', '26'),
        ('DATEDIF("2026-01-01","2026-12-31","D")', '364'),
        ('DATEDIF("2020-02-29","2026-02-28","Y")', '5'),
        ('DATEDIF("2026-01-15","2026-03-14","M")', '1'),
        ('[存在しない]', '#REF!'),
        ('NOSUCHFUNC(1)', '#NAME?'),
        ('[空]+5', '5'),
        ('[単価]="120"', 'TRUE'),
        ('[品名]="りんご"', 'TRUE'),
        ('[品名]="バナナ"', 'FALSE'),
        ('-[数量]', '-3'),
        ('WEEKDAY("2026-11-26")', '5'),  # Thursday: Sun=1..Thu=5
    ]
    fails = 0
    for formula, want in cases:
        got = evaluate(formula, F, today=date(2026, 11, 26))
        if got != want:
            fails += 1
            print(f'FAIL {formula}: got {got!r} want {want!r}')
    # nested formula fields + cycle
    F2 = {'a': '2', 'b': ('formula', '[a]*3'), 'c': ('formula', '[b]+[a]')}
    got = evaluate('[c]', F2)
    if got != '8':
        fails += 1; print('FAIL nested formula:', got)
    F3 = {'x': ('formula', '[y]+1'), 'y': ('formula', '[x]+1')}
    got = evaluate('[x]', F3)
    if got != '#CIRC!':
        fails += 1; print('FAIL cycle:', got)
    got = evaluate('TODAY()', {}, today=date(2026, 11, 26))
    if got != '2026-11-26':
        fails += 1; print('FAIL TODAY:', got)
    print('fails:', fails, '/', len(cases) + 3)
    return 1 if fails else 0

if __name__ == '__main__':
    sys.exit(run())
