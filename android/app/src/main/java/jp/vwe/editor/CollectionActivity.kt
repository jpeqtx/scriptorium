package jp.vwe.editor

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Collection reader (spec item 107): the chosen poems
 * one at a time, a page per poem, turned by swiping or
 * by tapping the screen's left / right side (buttons
 * too, so it works surely on e-paper). Each page is
 * the appreciation layout itself — vertical writing,
 * the poem's own columns, typeface and author
 * placement, built by the shared PoemBlocks — and the
 * page position (3 / 12 首） stands at the bottom. No
 * animation; every turn is one redraw and counts
 * toward the EInk full-refresh cadence.
 */
class CollectionActivity : Activity() {

    private var poems: List<PoemStore.Poem> = emptyList()
    private var index = 0
    private lateinit var poemView: PoemView
    private lateinit var pageView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val all = PoemStore.listPoems(this)
        val names = intent.getStringArrayListExtra("files")
            ?: arrayListOf(intent.getStringExtra("file") ?: "")
        val found = names.mapNotNull { n -> all.firstOrNull { it.fileName == n } }
        if (found.isEmpty()) {
            Toast.makeText(this, "作品が見つかりません", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        poems = found
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        poemView = PoemView(this).apply {
            fullBleed = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(poemView)
        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        nav.addView(Button(this).apply {
            text = "＜ 前"
            setTextColor(Color.BLACK)
            background = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { turn(-1) }
        })
        pageView = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.GRAY)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f)
        }
        nav.addView(pageView)
        nav.addView(Button(this).apply {
            text = if (PoemBlocks.horizontal(this@CollectionActivity)) "縦書き" else "横書き"
            setTextColor(Color.BLACK)
            background = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val next = !PoemBlocks.horizontal(this@CollectionActivity)
                Prefs.get(this@CollectionActivity).edit()
                    .putBoolean("poem_horizontal", next).apply()
                poemView.horizontal = next
                text = if (next) "縦書き" else "横書き"
                poemView.invalidate()
            }
        })
        nav.addView(Button(this).apply {
            text = "戻る"
            setTextColor(Color.BLACK)
            background = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { finish() }
        })
        nav.addView(Button(this).apply {
            text = "次 ＞"
            setTextColor(Color.BLACK)
            background = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { turn(1) }
        })
        root.addView(nav)
        // The same set as one sequence on the appreciation
        // screen: reading one by one and viewing the set
        // as a whole used to be separate trips back to
        // the poem list (nav audit 2026-11-28).
        root.addView(Button(this).apply {
            text = "連作で鑑賞"
            setTextColor(Color.BLACK)
            background = null
            setOnClickListener {
                val i = Intent(
                    this@CollectionActivity, PoemPreviewActivity::class.java
                )
                i.putStringArrayListExtra(
                    "files", ArrayList(poems.map { it.fileName })
                )
                startActivity(i)
            }
        })
        setContentView(root)

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?, e2: MotionEvent,
                velocityX: Float, velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                if (kotlin.math.abs(dx) > 80 && kotlin.math.abs(velocityX) > 120) {
                    turn(if (dx < 0) 1 else -1)
                    return true
                }
                return false
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val w = poemView.width
                if (w > 0) {
                    when {
                        e.x > w * 2 / 3 -> turn(1)
                        e.x < w / 3 -> turn(-1)
                    }
                }
                return true
            }
        })
        poemView.setOnTouchListener { _, ev -> detector.onTouchEvent(ev) }
        show()
    }

    private fun turn(delta: Int) {
        val next = (index + delta).coerceIn(0, poems.lastIndex)
        if (next == index) return
        index = next
        EInk.notePageTurn(this)
        show()
    }

    private fun show() {
        val p = poems[index]
        poemView.blocks = listOf(PoemBlocks.block(this, p))
        poemView.fakeBold = PoemBlocks.fakeBold(this)
        poemView.horizontal = PoemBlocks.horizontal(this)
        poemView.invalidate()
        pageView.text = "${index + 1} / ${poems.size} ${PoemStore.counterUnit(p.kind)}"
    }
}
