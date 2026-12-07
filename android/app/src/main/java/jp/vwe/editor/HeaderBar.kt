package jp.vwe.editor

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

/**
 * Screen title bar (spec item 182). Every mode's header used
 * to be one horizontal LinearLayout: a title TextView with
 * weight 1 and plain buttons beside it. The buttons keep
 * their natural width, so on a phone-width screen the title
 * was left with a few pixels and wrapped one character per
 * line (Meshtastic MQTT on the razr, reported 2026-12-01 —
 * a title YNGMT never asked to change, destroyed by the
 * layout itself).
 *
 * WrapBar lays its children out left to right and wraps to
 * a new line when the next child does not fit, so nothing
 * is ever squeezed or pushed off the edge. A child whose
 * LinearLayout.LayoutParams carry a weight (the title) is
 * flexible: it is first measured at its natural size and
 * then stretched to fill whatever its line has left over —
 * on a wide screen the bar looks exactly as it did in a
 * LinearLayout, title wide and buttons at the right edge.
 * Children are centred vertically within their line, the
 * same as the headers' CENTER_VERTICAL gravity.
 */
class WrapBar(context: Context) : ViewGroup(context) {

    private class Placed(
        val view: View,
        var w: Int,
        var h: Int,
        val flex: Boolean,
        val ml: Int, val mr: Int, val mt: Int, val mb: Int
    )

    private val lines = mutableListOf<MutableList<Placed>>()
    private var lineHeights: List<Int> = emptyList()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val avail = (widthSize - paddingLeft - paddingRight).coerceAtLeast(0)
        lines.clear()
        var line = mutableListOf<Placed>()
        var lineWidth = 0
        fun closeLine() {
            if (line.isNotEmpty()) {
                lines.add(line)
                line = mutableListOf()
                lineWidth = 0
            }
        }
        val childWSpec = MeasureSpec.makeMeasureSpec(avail, MeasureSpec.AT_MOST)
        val childHSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.GONE) continue
            val lp = child.layoutParams as? LinearLayout.LayoutParams
            val flex = lp != null && lp.weight > 0f
            val ml = lp?.leftMargin ?: 0
            val mr = lp?.rightMargin ?: 0
            val mt = lp?.topMargin ?: 0
            val mb = lp?.bottomMargin ?: 0
            child.measure(childWSpec, childHSpec)
            val cw = child.measuredWidth
            val need = ml + cw + mr
            if (line.isNotEmpty() && lineWidth + need > avail) closeLine()
            line.add(Placed(child, cw, child.measuredHeight, flex, ml, mr, mt, mb))
            lineWidth += need
        }
        closeLine()
        val heights = mutableListOf<Int>()
        var maxLineWidth = 0
        for (l in lines) {
            val used = l.sumOf { it.ml + it.w + it.mr }
            val leftover = (avail - used).coerceAtLeast(0)
            val flexes = l.filter { it.flex }
            if (flexes.isNotEmpty() && leftover > 0) {
                val share = leftover / flexes.size
                for (f in flexes) {
                    f.w += share
                    // Re-measure at the final width so a wrapped
                    // title reports the height it will really take.
                    f.view.measure(
                        MeasureSpec.makeMeasureSpec(f.w, MeasureSpec.EXACTLY),
                        childHSpec
                    )
                    f.h = f.view.measuredHeight
                }
            }
            heights.add(l.maxOf { it.mt + it.h + it.mb })
            maxLineWidth = maxOf(maxLineWidth, l.sumOf { it.ml + it.w + it.mr })
        }
        lineHeights = heights
        val measuredW = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) {
            widthSize
        } else {
            maxLineWidth + paddingLeft + paddingRight
        }
        val measuredH = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else {
            heights.sum() + paddingTop + paddingBottom
        }
        setMeasuredDimension(measuredW, measuredH)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var y = paddingTop
        for ((li, line) in lines.withIndex()) {
            val lh = lineHeights.getOrElse(li) { 0 }
            var x = paddingLeft
            for (p in line) {
                val childY = y + (lh - (p.mt + p.view.measuredHeight + p.mb)) / 2 + p.mt
                p.view.layout(
                    x + p.ml, childY,
                    x + p.ml + p.w, childY + p.view.measuredHeight
                )
                x += p.ml + p.w + p.mr
            }
            y += lh
        }
    }
}

/**
 * Single-line scrolling title bar (spec item 200). The
 * top bar of a mode must never wrap to a second line —
 * YNGMT's standing expectation, which item 182's
 * WrapBar violated: at some resolutions the buttons
 * dropped to a second row. ScrollBar is a
 * HorizontalScrollView (the same construction as the
 * editor's band) over one horizontal LinearLayout:
 * children keep their natural width on one line, the
 * weighted title first measures naturally and then
 * stretches to fill whatever a wide screen leaves over
 * (fillViewport), and on a narrow screen the whole bar
 * scrolls sideways instead of wrapping. Child add/remove
 * calls are delegated to the inner layout, so callers
 * build it exactly like the bar it replaces.
 */
class ScrollBar(context: Context) : HorizontalScrollView(context) {

    private val inner = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    init {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
        super.addView(
            inner,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        )
    }

    // Callers add the bar with wrap-content width. Left
    // at that, the scroll view would size itself to the
    // children's natural total even on a wide screen and
    // fillViewport would never stretch the title — the
    // buttons would stop sitting at the right edge.
    // The bar always takes the full width it is offered
    // (WrapBar did the same by expanding its line to the
    // available width); the height stays wrap-content.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val forced = if (mode != MeasureSpec.UNSPECIFIED) {
            MeasureSpec.makeMeasureSpec(
                MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.EXACTLY
            )
        } else {
            widthMeasureSpec
        }
        super.onMeasure(forced, heightMeasureSpec)
    }

    // The inner layout itself must go through the
    // superclass path: ViewGroup's own addView overloads
    // delegate to one another virtually, so the init
    // block's super.addView(inner, ...) re-enters these
    // overrides — delegating THAT call to inner added
    // inner to itself, a cyclic hierarchy that recursed
    // without end in layout-direction resolution and
    // overflowed the stack on every screen using this
    // bar (found on device 2026-12-02, crash log
    // 10:02:56, first shipped in 0.3.88).
    override fun addView(child: View) {
        if (child === inner) super.addView(child) else inner.addView(child)
    }

    override fun addView(child: View, params: ViewGroup.LayoutParams) {
        if (child === inner) {
            super.addView(child, params)
        } else {
            inner.addView(child, params)
        }
    }

    override fun addView(child: View, index: Int, params: ViewGroup.LayoutParams) {
        if (child === inner) {
            super.addView(child, index, params)
        } else {
            inner.addView(child, index, params)
        }
    }

    override fun addView(child: View, width: Int, height: Int) {
        if (child === inner) {
            super.addView(child, width, height)
        } else {
            inner.addView(child, width, height)
        }
    }

    override fun removeView(view: View) {
        inner.removeView(view)
    }

    override fun removeAllViews() {
        inner.removeAllViews()
    }
}
