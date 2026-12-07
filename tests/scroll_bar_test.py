#!/usr/bin/env python3
"""Reference model for ScrollBar (spec item 200).

Mirrors the measure arithmetic the Android side gets
from HorizontalScrollView + fillViewport + a weighted
child in a horizontal LinearLayout:

- every child is measured at its natural width;
- if the natural total is narrower than the viewport,
  the leftover goes to the flexible (weighted) child —
  the title — so the bar looks exactly like the old
  one-row layout, buttons at the right edge;
- if the natural total is wider, nothing shrinks and
  nothing wraps: the bar scrolls sideways.

The properties under test: exactly one line, ever; no
child ever narrower than its natural width; the title
is never squeezed (the item-182 failure was a title
left with 8dp).
"""

def layout(children, viewport):
    """children: list of (natural_width, flexible).
    Returns (widths, scrollable)."""
    widths = [w for w, _ in children]
    total = sum(widths)
    if total < viewport:
        flex = [i for i, (_, f) in enumerate(children) if f]
        if flex:
            share = (viewport - total) // len(flex)
            for i in flex:
                widths[i] += share
    return widths, sum(widths) > viewport

def main():
    # A Meshtastic-like bar: title + 6 buttons (item 201
    # added 移動）, natural widths in dp.
    bar = [(90, True), (52, False), (52, False), (76, False),
           (52, False), (52, False), (64, False)]
    natural_total = sum(w for w, _ in bar)  # 438

    # Narrow phone width: nothing shrinks, bar scrolls.
    widths, scrollable = layout(bar, 360)
    assert widths == [w for w, _ in bar], widths
    assert scrollable

    # Split-screen sliver: still natural, still one line.
    widths, scrollable = layout(bar, 200)
    assert widths[0] == 90 and scrollable

    # Wide tablet: the title absorbs the leftover, the
    # last button's right edge lands on the viewport edge.
    widths, scrollable = layout(bar, 800)
    assert not scrollable
    assert widths[0] == 90 + (800 - natural_total)
    assert sum(widths) == 800

    # Exact fit: no expansion, no scrolling.
    widths, scrollable = layout(bar, natural_total)
    assert widths == [w for w, _ in bar] and not scrollable

    # The item-182 failure case: a bar whose buttons
    # alone nearly fill the viewport. The old LinearLayout
    # left the title 8dp; here the title keeps its
    # natural width and the bar scrolls instead.
    widths, scrollable = layout([(140, True), (300, False)], 320)
    assert widths[0] == 140 and scrollable

    # A bar with no flexible child still never wraps.
    widths, scrollable = layout([(60, False), (60, False)], 100)
    assert widths == [60, 60] and scrollable

    print("scroll_bar_test: all assertions passed")

if __name__ == "__main__":
    main()
