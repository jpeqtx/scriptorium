# Mirror tests for the calculator engine (spec item 140),
# mirroring Calculator.kt's Calc: infix evaluation,
# the RPN machine, and value formatting.
import math

class CalcError(Exception):
    pass

def fmt(v):
    if math.isnan(v) or math.isinf(v):
        raise CalcError()
    if v == math.floor(v) and abs(v) < 1e16:
        return str(int(v))
    s = format(v, ".12g")
    return s

def apply_unary(op, x, deg):
    if op == "neg": r = -x
    elif op == "pct": r = x / 100.0
    elif op == "sqrt":
        if x < 0: raise CalcError()
        r = math.sqrt(x)
    elif op == "sq": r = x * x
    elif op == "inv":
        if x == 0: raise CalcError()
        r = 1.0 / x
    elif op == "sin": r = math.sin(math.radians(x) if deg else x)
    elif op == "cos": r = math.cos(math.radians(x) if deg else x)
    elif op == "tan": r = math.tan(math.radians(x) if deg else x)
    elif op == "ln":
        if x <= 0: raise CalcError()
        r = math.log(x)
    elif op == "log":
        if x <= 0: raise CalcError()
        r = math.log10(x)
    elif op == "asin":
        if x < -1 or x > 1: raise CalcError()
        r = math.degrees(math.asin(x)) if deg else math.asin(x)
    elif op == "acos":
        if x < -1 or x > 1: raise CalcError()
        r = math.degrees(math.acos(x)) if deg else math.acos(x)
    elif op == "atan":
        r = math.degrees(math.atan(x)) if deg else math.atan(x)
    elif op == "sinh": r = math.sinh(x)
    elif op == "cosh": r = math.cosh(x)
    elif op == "tanh": r = math.tanh(x)
    elif op == "abs": r = abs(x)
    elif op == "exp10": r = 10.0 ** x
    elif op == "expe": r = math.exp(x)
    elif op == "cbrt": r = math.copysign(abs(x) ** (1.0 / 3.0), x)
    elif op == "cube": r = x * x * x
    elif op == "fact":
        if x < 0 or x > 170 or x != math.floor(x): raise CalcError()
        r = float(math.factorial(int(x)))
    else: raise CalcError()
    if math.isnan(r) or math.isinf(r): raise CalcError()
    return r

def apply_binary(op, a, b):
    if op == "+": r = a + b
    elif op == "-": r = a - b
    elif op == "*": r = a * b
    elif op == "/":
        if b == 0: raise CalcError()
        r = a / b
    elif op == "^": r = a ** b
    elif op == "root":
        if b == 0: raise CalcError()
        if a < 0:
            if b == math.floor(b) and abs(b % 2) == 1:
                r = -((-a) ** (1.0 / b))
            else: raise CalcError()
        elif a == 0 and b < 0:
            raise CalcError()
        else:
            r = a ** (1.0 / b)
    else: raise CalcError()
    if isinstance(r, complex) or math.isnan(r) or math.isinf(r):
        raise CalcError()
    return r

def lex(expr):
    out, i = [], 0
    while i < len(expr):
        c = expr[i]
        if c.isdigit() or c == ".":
            j, dots = i, 0
            while j < len(expr) and (expr[j].isdigit() or expr[j] == "."):
                if expr[j] == ".": dots += 1
                j += 1
            # An exponent belongs to the number (Calculator.kt
            # lex): format() emits 1e+16, which used to lex as
            # 1 x e (Euler) + 16. A bare "e" stays Euler.
            if j < len(expr) and expr[j] in "eE":
                k = j + 1
                if k < len(expr) and expr[k] in "+-": k += 1
                if k < len(expr) and expr[k].isdigit():
                    while k < len(expr) and expr[k].isdigit(): k += 1
                    j = k
            text = expr[i:j]
            if dots > 1 or text == ".":
                raise CalcError()
            out.append(("num", float(text)))
            i = j
        elif c in "+-*/^%(),!":
            out.append(("sym", c)); i += 1
        elif c == "√":
            out.append(("func", "sqrt")); i += 1
        elif c == "π":
            out.append(("num", math.pi)); i += 1
        elif c.isalpha():
            j = i
            while j < len(expr) and expr[j].isalpha(): j += 1
            name = expr[i:j]
            if name == "e":
                out.append(("num", math.e))
            elif name == "Ans":
                out.append(("ans", None))
            elif name in ("sin", "cos", "tan", "ln", "log", "sqrt",
                          "asin", "acos", "atan", "cbrt", "root",
                          "sinh", "cosh", "tanh", "abs"):
                out.append(("func", name))
            else:
                raise CalcError()
            i = j
        elif c == " ":
            i += 1
        else:
            raise CalcError()
    return out

def eval_infix(expr, deg=True, ans=0.0):
    toks = lex(expr)
    if not toks: raise CalcError()
    pos = [0]
    def peek():
        return toks[pos[0]] if pos[0] < len(toks) else None
    def nxt():
        t = peek()
        if t is None: raise CalcError()
        pos[0] += 1
        return t
    def parse_expr():
        v = parse_term()
        while True:
            t = peek()
            if not t or t[0] != "sym" or t[1] not in "+-": break
            nxt()
            v = apply_binary(t[1], v, parse_term())
        return v
    def starts_primary(t):
        if t is None: return False
        if t[0] in ("num", "func", "ans"): return True
        return t[0] == "sym" and t[1] == "("
    def parse_term():
        v = parse_power()
        while True:
            t = peek()
            if t and t[0] == "sym" and t[1] in "*/":
                nxt()
                v = apply_binary(t[1], v, parse_power())
            elif starts_primary(t):
                v = apply_binary("*", v, parse_power())
            else:
                break
        return v
    def parse_power():
        base = parse_unary()
        t = peek()
        if t and t[0] == "sym" and t[1] == "^":
            nxt()
            return apply_binary("^", base, parse_power())
        return base
    def parse_unary():
        t = peek()
        if t and t[0] == "sym" and t[1] == "-":
            nxt(); return -parse_unary()
        if t and t[0] == "sym" and t[1] == "+":
            nxt(); return parse_unary()
        return parse_postfix()
    def parse_postfix():
        v = parse_primary()
        while True:
            t = peek()
            if not t or t[0] != "sym" or t[1] not in "%!": break
            nxt()
            v = apply_unary("pct" if t[1] == "%" else "fact", v, deg)
        return v
    def parse_primary():
        t = nxt()
        if t[0] == "num": return t[1]
        if t[0] == "ans": return ans
        if t[0] == "func":
            if t[1] == "root":
                if nxt() != ("sym", "("): raise CalcError()
                a = parse_expr()
                if nxt() != ("sym", ","): raise CalcError()
                b = parse_expr()
                if nxt() != ("sym", ")"): raise CalcError()
                return apply_binary("root", a, b)
            if t[1] == "sqrt":
                return apply_unary("sqrt", parse_primary(), deg)
            if nxt() != ("sym", "("): raise CalcError()
            v = parse_expr()
            if nxt() != ("sym", ")"): raise CalcError()
            return apply_unary(t[1], v, deg)
        if t == ("sym", "("):
            v = parse_expr()
            if nxt() != ("sym", ")"): raise CalcError()
            return v
        raise CalcError()
    v = parse_expr()
    if pos[0] != len(toks): raise CalcError()
    if math.isnan(v) or math.isinf(v): raise CalcError()
    return v

class Rpn:
    # Item 161 mirror: X is a float register (PoMaS
    # model); the entry text exists only while typing,
    # and formatting is display-only.
    def __init__(self):
        self.stack = []
        self.xreg = 0.0
        self.entry = "0"
        self.entering = False
        self.last_x = 0.0
    def x(self):
        if self.entering:
            try: return float(self.entry)
            except Exception:
                cut = self.entry.find("e")
                if cut < 0: cut = self.entry.find("E")
                if cut > 0:
                    try: return float(self.entry[:cut])
                    except Exception: return 0.0
                return 0.0
        return self.xreg
    def display_x(self):
        return self.entry if self.entering else fmt(self.xreg)
    def type_char(self, c):
        if not self.entering:
            self.entry = ""
            self.entering = True
        if c == ".":
            if "e" in self.entry or "E" in self.entry: return
            if "." in self.entry: return
            if self.entry == "": self.entry = "0"
        self.entry += c
    def backspace(self):
        if not self.entering: return
        self.entry = self.entry[:-1]
        if self.entry in ("", "-"):
            self.entry = "0"
            self.xreg = 0.0
            self.entering = False
    def enter(self):
        v = self.x()
        self.stack.append(v)
        self.xreg = v
        self.entering = False
    def binary(self, op):
        if not self.stack: raise CalcError()
        self.last_x = self.x()
        y = self.stack.pop()
        self.xreg = apply_binary(op, y, self.last_x)
        self.entering = False
    def unary(self, op, deg=True):
        self.last_x = self.x()
        self.xreg = apply_unary(op, self.last_x, deg)
        self.entering = False
    def type_exp(self):
        if not self.entering:
            self.entry = "1"
            self.entering = True
        if "e" not in self.entry and "E" not in self.entry:
            self.entry += "e"
    def recall_last(self):
        if self.entering: self.enter()
        self.xreg = self.last_x
        self.entering = False
    def constant(self, v):
        if self.entering: self.enter()
        self.xreg = v
        self.entering = False
    def swap(self):
        if not self.stack: raise CalcError()
        y = self.stack.pop()
        self.stack.append(self.x())
        self.xreg = y
        self.entering = False
    def drop(self):
        self.xreg = self.stack.pop() if self.stack else 0.0
        self.entering = False
    def clear(self):
        self.stack = []
        self.xreg = 0.0
        self.entry = "0"
        self.entering = False
        self.last_x = 0.0

def approx(a, b):
    return abs(a - b) < 1e-9

# ---- infix ----
assert eval_infix("1+2*3") == 7
assert eval_infix("(1+2)*3") == 9
assert eval_infix("2^3^2") == 512          # right-associative
assert eval_infix("50%") == 0.5
assert approx(eval_infix("200*10%"), 20)
assert eval_infix("√9+1") == 4
assert eval_infix("√(16)") == 4
assert approx(eval_infix("sin(30)"), 0.5)  # degrees
assert approx(eval_infix("sin(π/2)", deg=False), 1.0)
assert approx(eval_infix("ln(e)"), 1.0)
assert eval_infix("log(1000)") == 3
assert approx(eval_infix("2π"), 2 * math.pi)   # implicit ×
assert approx(eval_infix("3(1+2)"), 9)
assert eval_infix("-3+5") == 2
assert eval_infix("10/4") == 2.5
assert eval_infix("2*-3") == -6
for bad in ("1/0", "√(-1)", "log(0)", "(1+2", "", "1+", "sin(30"):
    try:
        eval_infix(bad)
        raise AssertionError("should fail: " + bad)
    except CalcError:
        pass

# ---- formatting ----
# Exponent results round-trip through the lexer unchanged.
assert fmt(1e16) == "1e+16"
assert eval_infix(fmt(1e16) + "+1") == 1e16 + 1
assert eval_infix(fmt(1.5e-7) + "+0") == 1.5e-7
assert fmt(7.0) == "7"
assert fmt(2.5) == "2.5"
assert fmt(0.1 + 0.2) == "0.3"
assert fmt(1 / 3) == "0.333333333333"

# ---- RPN ----
r = Rpn()
for c in "3": r.type_char(c)
r.enter()
for c in "4": r.type_char(c)
r.binary("+")
assert r.display_x() == "7" and r.stack == []
r = Rpn()
for c in "5": r.type_char(c)
r.enter()
for c in "2": r.type_char(c)
r.binary("-")
assert r.display_x() == "3"
r = Rpn()
for c in "9": r.type_char(c)
r.unary("sqrt")
assert r.display_x() == "3"
r = Rpn()
for c in "50": r.type_char(c)
r.unary("pct")
assert r.display_x() == "0.5"
r = Rpn()
for c in "3": r.type_char(c)
r.enter()
for c in "4": r.type_char(c)
r.swap()
assert r.display_x() == "3" and r.stack == [4.0]
r.drop()
assert r.display_x() == "4" and r.stack == []
try:
    Rpn().binary("+")
    raise AssertionError("binary on empty stack should fail")
except CalcError:
    pass

# ---- item 161: no display round-trip ----
# RPN keeps the full double: 1 ENTER 3 / 3 * is
# exactly 1, as the infix side is.
r = Rpn()
r.type_char("1")
r.enter()
r.type_char("3")
r.binary("/")
assert r.x() == 1 / 3 and r.display_x() == "0.333333333333"
r.enter()
r.type_char("3")
r.binary("*")
assert r.x() == 1.0 and r.display_x() == "1"
# Infix chaining: the seed after "=" is the value's
# full-precision text, so seed * 3 is exactly 1 too.
v = eval_infix("1/3")
assert eval_infix(repr(v) + "*3") == 1.0
# The old behaviour, for contrast: the 12-digit
# display string does NOT give 1.
assert eval_infix(fmt(1 / 3) + "*3") != 1.0

# ---- item 188: entry-level scientific parity ----
assert approx(eval_infix("asin(1)"), 90)
assert approx(eval_infix("acos(0)"), 90)
assert approx(eval_infix("atan(1)"), 45)
assert approx(eval_infix("asin(0.5)", deg=False), math.pi / 6)
assert approx(eval_infix("cbrt(27)"), 3)
assert approx(eval_infix("cbrt(-8)"), -2)
assert approx(eval_infix("root(27,3)"), 3)
assert approx(eval_infix("root(16,4)"), 2)
assert approx(eval_infix("root(-27,3)"), -3)
assert eval_infix("3!") == 6
assert eval_infix("0!") == 1
assert eval_infix("3!+1") == 7
assert approx(eval_infix("2*3!"), 12)
assert eval_infix("Ans*2", ans=21) == 42
assert approx(eval_infix("10^(2)"), 100)
assert approx(eval_infix("e^(1)"), math.e)
for bad in ("asin(2)", "5.5!", "(-1)!", "root(4,0)", "root(-16,2)"):
    try:
        eval_infix(bad)
        raise AssertionError("should fail: " + bad)
    except CalcError:
        pass
# RPN: the same functions, the root key, LASTx, EXP.
r = Rpn()
for c in "27": r.type_char(c)
r.enter()
for c in "3": r.type_char(c)
r.binary("root")
assert approx(r.x(), 3)
r = Rpn()
for c in "5": r.type_char(c)
r.enter()
for c in "3": r.type_char(c)
r.binary("+")
assert r.x() == 8 and r.last_x == 3
r.recall_last()
assert r.x() == 3
r = Rpn()
for c in "5": r.type_char(c)
r.unary("fact")
assert r.x() == 120
r = Rpn()
r.type_char("1")
r.type_exp()
r.type_char("3")
assert r.entry == "1e3" and r.x() == 1000
r = Rpn()
for c in "1.5": r.type_char(c)
r.type_exp()
assert r.x() == 1.5          # mid-EXP entry: the mantissa
r.type_char("2")
assert r.x() == 150
r.type_char(".")              # a dot in the exponent is refused
assert r.entry == "1.5e2"

# ---- item 192: the ^ row's four new functions ----
# Hyperbolics ignore DEG/RAD (their argument is not
# an angle); abs is a plain unary function. Both
# notations reach all four.
assert eval_infix("sinh(0)") == 0
assert eval_infix("cosh(0)") == 1
assert eval_infix("tanh(0)") == 0
assert approx(eval_infix("sinh(1)"), math.sinh(1))
assert approx(eval_infix("cosh(1)", deg=False), math.cosh(1))
assert approx(eval_infix("sinh(1)", deg=False), math.sinh(1))
assert eval_infix("abs(-3)") == 3
assert eval_infix("abs(2.5)") == 2.5
assert approx(eval_infix("abs(-2)+sinh(0)"), 2)
try:
    eval_infix("cosh(10000)")
    raise AssertionError("cosh overflow should fail")
except (CalcError, OverflowError):
    # Kotlin's cosh returns Infinity and Calc rejects
    # it; Python's math.cosh raises instead. Both are
    # the same refusal, in the mirror's own idiom.
    pass
r = Rpn()
for c in "1": r.type_char(c)
r.unary("sinh")
assert approx(r.x(), math.sinh(1))
r = Rpn()
for c in "3": r.type_char(c)
r.unary("neg", True)
r.unary("abs")
assert r.x() == 3

print("calculator_test: ALL OK")
