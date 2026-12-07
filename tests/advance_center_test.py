# Mirror of the item-164 glyph placement used by BOTH
# vertical surfaces (VerticalEditorView.drawChar /
# drawPair and PoemView.drawCell in
# PoemPreviewActivity.kt).
#
# Item 160 centred ordinary glyphs by their measured
# ink box on both axes. The survey of professional
# practice (JLReq / JIS X 4051, HarfBuzz, FreeType)
# found no precedent for that anywhere: every system
# places the EM BOX — the advance — and trusts the
# font designer's face inside it; FreeType explicitly
# abandoned bounding-box centring for the advance
# middle in 2009. Item 164 (YNGMT's decision) reverts
# the cross-column axis to advance centring on both
# surfaces, for ordinary glyphs, rotated glyphs and
# tate-chu-yoko pairs alike. Along the column the ink
# stays centred in the cell (HarfBuzz's inline-axis
# fallback treatment). The 、。 placement (ink flush
# right/top) and the small-kana placement (ink centred
# along the column, flush right across it) are
# YNGMT's own specifications — and match JLReq's
# class positions — and are unchanged; they are not
# mirrored here.

CELL = 100.0


def ordinary_origin(adv, bounds, cell_left, y, cell_w, cell_h):
    """Draw origin for an ordinary glyph: the advance
    box is centred across the cell; the ink box is
    centred along it. bounds = (left, top, right,
    bottom) relative to the draw origin."""
    left, top, right, bottom = bounds
    ink_h = bottom - top
    return (
        cell_left + (cell_w - adv) / 2,
        y + (cell_h - ink_h) / 2 - top,
    )


fails = 0


def check(name, cond):
    global fails
    print(("OK  " if cond else "FAIL") + " " + name)
    if not cond:
        fails += 1


# Glyphs as (advance, ink bounds relative to origin).
# 月 in the reported font: the ink sits right inside
# its advance (thin left stroke, heavy right body).
cases = {
    "symmetric": (100.0, (4, -80, 96, 12)),
    "tsuki": (100.0, (30, -78, 94, 10)),
    "narrow ink": (100.0, (38, -70, 62, 0)),
}
for name, (adv, b) in cases.items():
    ox, oy = ordinary_origin(adv, b, 200.0, 300.0, CELL, CELL)
    check(
        f"{name}: advance centre == cell centre",
        abs((ox + ox + adv) / 2 - 250.0) < 1e-9,
    )
    ink_top = oy + b[1]
    ink_bottom = oy + b[3]
    check(
        f"{name}: ink centred along the column",
        abs((ink_top + ink_bottom) / 2 - 350.0) < 1e-9,
    )

# The trade item 164 accepts: under the old ink rule
# the ink centre sat on the cell centre and the
# advance centre wandered per glyph; under the new
# rule the advance centre is fixed for every glyph
# and the ink falls where the font designed it —
# for 月 that keeps the font's own rightward offset.
adv, b = cases["tsuki"]
ox, _ = ordinary_origin(adv, b, 200.0, 300.0, CELL, CELL)
ink_centre = ox + (b[0] + b[2]) / 2
check(
    "tsuki: ink centre keeps the font's own offset",
    abs(ink_centre - 250.0) > 1.0,
)

print("fails:", fails)
