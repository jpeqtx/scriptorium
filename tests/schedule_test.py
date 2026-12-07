#!/usr/bin/env python3
"""Schedule / Gantt — reference logic + battery.

Pure date/geometry/graph logic behind the Gantt view:
- project span from task dates
- bar position fractions (clamped to the span)
- dependency cycle detection
- overdue tasks (end before today, progress < 100)
- project progress (duration-weighted mean)

Kotlin ScheduleStore.kt mirrors this file.
Run: python3 schedule_test.py
"""

import sys
from datetime import date


def days_between(a, b):
    return (b - a).days


def span(tasks):
    """(min_start, max_end) or None for no tasks. A task lasts
    from start to end inclusive."""
    if not tasks:
        return None
    start = min(t["start"] for t in tasks)
    end = max(t["end"] for t in tasks)
    return (start, end)


def total_days(sp):
    return days_between(sp[0], sp[1]) + 1


def bar_fraction(task, sp):
    """(left, width) as fractions of the span, clamped."""
    total = total_days(sp)
    left = days_between(sp[0], task["start"]) / total
    width = (days_between(task["start"], task["end"]) + 1) / total
    left = max(0.0, min(1.0, left))
    width = max(0.0, min(1.0 - left, width))
    return (left, width)


def today_fraction(sp, today):
    """Where 'today' falls in the span, or None outside."""
    if today < sp[0] or today > sp[1]:
        return None
    return (days_between(sp[0], today) + 0.5) / total_days(sp)


def find_cycle(tasks):
    """Return a list of task ids forming a dependency cycle, or
    None. depends maps id -> list of predecessor ids."""
    deps = {t["id"]: list(t.get("depends", [])) for t in tasks}
    WHITE, GREY, BLACK = 0, 1, 2
    color = {tid: WHITE for tid in deps}
    stack = []

    def visit(tid):
        color[tid] = GREY
        stack.append(tid)
        for pred in deps.get(tid, []):
            if pred not in color:
                continue
            if color[pred] == GREY:
                return stack[stack.index(pred):] + [pred]
            if color[pred] == WHITE:
                found = visit(pred)
                if found:
                    return found
        stack.pop()
        color[tid] = BLACK
        return None

    for tid in deps:
        if color[tid] == WHITE:
            found = visit(tid)
            if found:
                return found
    return None


def overdue(tasks, today):
    return [t["id"] for t in tasks
            if t["end"] < today and t.get("progress", 0) < 100]


def project_progress(tasks):
    """Duration-weighted mean of task progress, 0-100."""
    if not tasks:
        return 0.0
    total_weight = 0
    acc = 0.0
    for t in tasks:
        w = days_between(t["start"], t["end"]) + 1
        total_weight += w
        acc += w * t.get("progress", 0)
    return acc / total_weight if total_weight else 0.0


def d(s):
    y, m, dd = map(int, s.split("-"))
    return date(y, m, dd)


def task(tid, start, end, progress=0, depends=None):
    return {"id": tid, "start": d(start), "end": d(end),
            "progress": progress, "depends": depends or []}


def main():
    failures = []

    def check(label, cond, extra=""):
        if cond:
            print(f"  ok  {label}")
        else:
            failures.append(label)
            print(f"  NG  {label} {extra}")

    print("== span and bars ==")
    tasks = [task("a", "2026-01-01", "2026-01-10", 50),
             task("b", "2026-01-05", "2026-01-20", 100, ["a"])]
    sp = span(tasks)
    check("span", sp == (d("2026-01-01"), d("2026-01-20")), str(sp))
    check("total days", total_days(sp) == 20)
    la, wa = bar_fraction(tasks[0], sp)
    check("bar a", abs(la - 0.0) < 1e-9 and abs(wa - 0.5) < 1e-9, f"{la} {wa}")
    lb, wb = bar_fraction(tasks[1], sp)
    check("bar b", abs(lb - 0.2) < 1e-9 and abs(wb - 0.8) < 1e-9, f"{lb} {wb}")
    check("empty span", span([]) is None)
    single = [task("x", "2026-03-03", "2026-03-03")]
    check("one-day task width", abs(bar_fraction(single[0], span(single))[1] - 1.0) < 1e-9)

    print("== today ==")
    check("today inside", today_fraction(sp, d("2026-01-10")) is not None)
    check("today outside", today_fraction(sp, d("2026-02-01")) is None)

    print("== cycles ==")
    check("no cycle", find_cycle(tasks) is None)
    cyclic = [task("a", "2026-01-01", "2026-01-02", 0, ["c"]),
              task("b", "2026-01-01", "2026-01-02", 0, ["a"]),
              task("c", "2026-01-01", "2026-01-02", 0, ["b"])]
    cyc = find_cycle(cyclic)
    check("cycle found", cyc is not None and len(cyc) == 4, str(cyc))
    self_dep = [task("a", "2026-01-01", "2026-01-02", 0, ["a"])]
    check("self cycle", find_cycle(self_dep) is not None)
    dangling = [task("a", "2026-01-01", "2026-01-02", 0, ["ghost"])]
    check("dangling dep ignored", find_cycle(dangling) is None)

    print("== overdue and progress ==")
    today = d("2026-01-15")
    check("overdue a only", overdue(tasks, today) == ["a"], str(overdue(tasks, today)))
    check("progress weighted",
          abs(project_progress(tasks) - (10 * 50 + 16 * 100) / 26) < 1e-9,
          str(project_progress(tasks)))
    check("progress empty", project_progress([]) == 0.0)

    print()
    if failures:
        print(f"FAILED: {len(failures)} -> {failures}")
        return 1
    print("ALL PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
