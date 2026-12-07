package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * Appreciation view for poems (spec items 72, 101, 102):
 * the poems and their authors' names only, set
 * vertically, inside a display area slightly smaller
 * than the screen. A sequence （連作） stacks its poems as
 * equal bands, each laid out by its own settings.
 *
 * Layout (item 101), per poem: for tanka the phrases are
 * grouped into columns (at most five, plus the author's
 * column) by the poem's own column assignment, with the
 * 上の句/下の句 split as its basis; the column heads
 * stagger or align, per poem. The author is a smaller
 * column at the bottom left of the area. For haiku and
 * senryu the three phrases stand top-aligned, centred
 * and bottom-aligned across the area's height, and the
 * author stands outside the area, at the band's bottom
 * left. Typefaces are per poem (item 102), chosen from
 * the bundled fonts and the device's fonts, with an
 * all-poems batch change in the same dialog.
 *
 * No controls are part of the picture — a tap shows a
 * small bar （書体・太字・配置・画像で保存・戻る） that
 * hides itself again, so a screenshot, and the saved
 * image, contain the poems and the names and nothing
 * else. The layout math mirrors tests/poem_preview_test.py.
 */
class PoemPreviewActivity : Activity() {

    private lateinit var poemView: PoemView
    private lateinit var bar: ScrollBar
    private lateinit var orientBtn: Button
    private val handler = Handler(Looper.getMainLooper())
    private val hideRunnable = Runnable { bar.visibility = View.GONE }

    private var poems: List<PoemStore.Poem> = emptyList()

    companion object {
        private const val REQUEST_SAVE_IMAGE = 91
    }

    private fun prefs() = Prefs.get(this)

    private fun fontKind(): String =
        prefs().getString("poem_font_kind", "bundled-serif") ?: "bundled-serif"

    private fun fontBold(): Boolean = prefs().getBoolean("poem_font_bold", false)

    private fun horizontal(): Boolean = prefs().getBoolean("poem_horizontal", false)

    /** Font choices: the bundled pair, the platform
     *  aliases, then every device font file, then the user
     *  fonts in the app font store. A spec is
     *  "bundled-serif", "bundled-sans", "serif", "sans",
     *  "mono", "file:<name>" or "custom:<name>". */
    private fun fontChoices(): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        // The bundled set (item 171): the standard serif
        // and gothic lead, then the rest of the set, then
        // the Noto pair that guarantees coverage.
        for (e in BundledFonts.ENTRIES) out.add(e.spec to e.label)
        out.add("serif" to "端末の明朝")
        out.add("sans" to "端末のゴシック")
        out.add("mono" to "等幅")
        try {
            val files = File("/system/fonts").listFiles { f ->
                f.isFile && (f.name.endsWith(".ttf") || f.name.endsWith(".otf"))
            }?.sortedBy { it.name } ?: emptyList()
            for (f in files) out.add("file:${f.absolutePath}" to f.nameWithoutExtension)
        } catch (e: Exception) {
        }
        // User fonts from the designated fonts folder, already
        // imported into the app font store: the same choices
        // the manuscript editor offers (item 157).
        try {
            for (name in Storage.listFontNames(this)) {
                out.add("custom:$name" to name.substringBeforeLast('.'))
            }
        } catch (e: Exception) {
        }
        return out
    }

    private fun resolveTypeface(spec: String): Typeface =
        PoemBlocks.resolveTypeface(this, spec)

    private fun effectiveSpec(poem: PoemStore.Poem): String =
        poem.fontSpec.ifEmpty { fontKind() }

    private fun rebuildBlocks() {
        poemView.blocks = poems.map { poem -> PoemBlocks.block(this, poem) }
        poemView.fakeBold = fontBold()
    }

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
        val root = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        poemView = PoemView(this).apply {
            horizontal = horizontal()
            fullBleed = true
            setOnClickListener { toggleBar() }
        }
        rebuildBlocks()
        root.addView(
            poemView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        bar = ScrollBar(this).apply {
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
            orientBtn = barButton(if (horizontal()) "縦書き" else "横書き") {
                val next = !horizontal()
                prefs().edit().putBoolean("poem_horizontal", next).apply()
                poemView.horizontal = next
                poemView.invalidate()
                orientBtn.text = if (next) "縦書き" else "横書き"
                Toast.makeText(
                    this@PoemPreviewActivity,
                    if (next) "横書きにしました" else "縦書きにしました",
                    Toast.LENGTH_SHORT
                ).show()
                pokeBar()
            }
            addView(orientBtn)
            addView(barButton("書体") { showFontDialog() })
            addView(barButton("太字") {
                val next = !fontBold()
                prefs().edit().putBoolean("poem_font_bold", next).apply()
                poemView.fakeBold = next
                poemView.invalidate()
                Toast.makeText(
                    this@PoemPreviewActivity,
                    if (next) "太字にしました" else "太字をやめました",
                    Toast.LENGTH_SHORT
                ).show()
                pokeBar()
            })
            if (poems.size == 1 && poems[0].kind == "短歌") {
                addView(barButton("配置") { showLayoutDialog() })
            }
            if (poems.size == 1) {
                // Straight from appreciating to editing:
                // this screen used to be a dead end and
                // the poem had to be found in the list
                // again (nav audit 2026-11-28).
                addView(barButton("編集する") {
                    val i = Intent(
                        this@PoemPreviewActivity, PoemActivity::class.java
                    )
                    i.putExtra(PoemActivity.EXTRA_FILE, poems[0].fileName)
                    startActivity(i)
                })
            }
            if (poems.size == 1) {
                addView(barButton("共有") { showShareDialog() })
            }
            addView(barButton("画像で保存") { askSaveImage() })
            addView(barButton("戻る") { finish() })
        }
        root.addView(
            bar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        setContentView(root)
    }

    private fun barButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            setTextColor(Color.BLACK)
            background = null
            minWidth = 0
            minimumWidth = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }

    private fun toggleBar() {
        if (bar.visibility == View.VISIBLE) {
            bar.visibility = View.GONE
            handler.removeCallbacks(hideRunnable)
        } else {
            pokeBar()
        }
    }

    private fun pokeBar() {
        bar.visibility = View.VISIBLE
        handler.removeCallbacks(hideRunnable)
        handler.postDelayed(hideRunnable, 3500)
    }

    private fun showFontDialog() {
        // Per-poem typeface only (item 146): the global
        // poem typeface lives on the settings screen
        // alone, so one setting never has two doors.
        // A poem with no spec of its own follows the
        // global setting; the first choice returns to it.
        val choices = listOf("" to "全体の設定を使う") + fontChoices()
        val labels = choices.map { it.second }.toTypedArray()
        val currentSpec = if (poems.size == 1) poems[0].fontSpec else ""
        val current = choices.indexOfFirst { it.first == currentSpec }
            .coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("書体（作品ごと）")
            .setSingleChoiceItems(labels, current) { dialog, which ->
                dialog.dismiss()
                applyPoemFont(choices[which].first)
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun applyPoemFont(spec: String) {
        // The changed-font toast used to fire even when a
        // save failed (audit 2026-11-29; PoemActivity checks
        // the same store's result).
        var allOk = true
        for (poem in poems) {
            poem.fontSpec = spec
            if (!PoemStore.savePoem(this, poem)) allOk = false
        }
        rebuildBlocks()
        poemView.invalidate()
        Toast.makeText(
            this,
            if (!allOk) "保存できませんでした"
            else if (poems.size == 1) "この首の書体を変えました"
            else "表示中の全首の書体を変えました",
            Toast.LENGTH_SHORT
        ).show()
        pokeBar()
    }

    /** Per-poem appreciation layout (item 101): the
     *  上の句/下の句 split, each phrase's column, and
     *  whether the column heads align. Saved into the
     *  poem's own file. */
    private fun showLayoutDialog() {
        val poem = poems[0]
        val n = poem.phrases.size
        var split = poem.layoutSplit
        val cols = PoemStore.effectiveCols(poem).toMutableList()
        while (cols.size < n) cols.add(0)
        var align = poem.layoutAlign

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val valueViews = mutableListOf<TextView>()
        fun stepper(label: String, get: () -> Int, set: (Int) -> Unit, min: Int, max: Int) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(TextView(this).apply {
                text = label
                textSize = 16f
                setTextColor(Color.BLACK)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val value = TextView(this).apply {
                text = get().toString()
                textSize = 16f
                setTextColor(Color.BLACK)
                setPadding(16, 0, 16, 0)
            }
            valueViews.add(value)
            row.addView(Button(this).apply {
                text = "−"
                setOnClickListener {
                    val v = (get() - 1).coerceIn(min, max)
                    set(v)
                    value.text = v.toString()
                }
            })
            row.addView(value)
            row.addView(Button(this).apply {
                text = "＋"
                setOnClickListener {
                    val v = (get() + 1).coerceIn(min, max)
                    set(v)
                    value.text = v.toString()
                }
            })
            rootLayout.addView(row)
        }
        // The split is named by the phrase that ends the
        // 上の句 (item 104), not by a number.
        run {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(TextView(this).apply {
                text = "上の句の終わり"
                textSize = 16f
                setTextColor(Color.BLACK)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val value = TextView(this).apply {
                text = PoemStore.phraseName("短歌", split - 1, n)
                textSize = 16f
                setTextColor(Color.BLACK)
                setPadding(16, 0, 16, 0)
            }
            valueViews.add(value)
            row.addView(Button(this).apply {
                text = "−"
                setOnClickListener {
                    split = (split - 1).coerceIn(1, 4)
                    value.text = PoemStore.phraseName("短歌", split - 1, n)
                }
            })
            row.addView(value)
            row.addView(Button(this).apply {
                text = "＋"
                setOnClickListener {
                    split = (split + 1).coerceIn(1, 4)
                    value.text = PoemStore.phraseName("短歌", split - 1, n)
                }
            })
            rootLayout.addView(row)
        }
        for (i in 0 until n) {
            stepper(
                "${PoemStore.phraseName(poem.kind, i, n)}の列",
                { cols[i] + 1 }, { cols[i] = it - 1 }, 1, 5
            )
        }
        val alignBox = CheckBox(this).apply {
            text = "列の頭を揃える（ずらさない）"
            textSize = 16f
            setTextColor(Color.BLACK)
            isChecked = align
            setOnCheckedChangeListener { _, checked -> align = checked }
        }
        rootLayout.addView(alignBox)
        rootLayout.addView(Button(this).apply {
            text = "区切りから列を作り直す"
            setOnClickListener {
                val fresh = PoemStore.defaultCols(split, n)
                for (i in 0 until n) cols[i] = fresh.getOrElse(i) { 0 }
                // The split stepper is valueViews[0]; phrase rows follow.
                for (i in 0 until n) valueViews[i + 1].text = (cols[i] + 1).toString()
            }
        })
        AlertDialog.Builder(this)
            .setTitle("鑑賞の配置（この首）")
            .setView(rootLayout)
            .setPositiveButton("保存") { _, _ ->
                poem.layoutSplit = split
                poem.layoutCols.clear()
                poem.layoutCols.addAll(cols)
                poem.layoutAlign = align
                if (!PoemStore.savePoem(this, poem)) {
                    Toast.makeText(this@PoemPreviewActivity, "保存できませんでした", Toast.LENGTH_SHORT).show()
                }
                rebuildBlocks()
                poemView.invalidate()
                pokeBar()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** Share the appreciation image with the poem's
     *  SNS text (item 172): the poem, its note （自註）,
     *  and its tags — the arrangement YNGMT specified
     *  from the 57577 posting style. The composed text
     *  is shown with its X-weighted length first; over
     *  the 280 limit it is edited here, in the note and
     *  the tags, before anything is shared. The image
     *  never counts toward the limit. */
    private fun showShareDialog() {
        val p = poems.firstOrNull() ?: return
        val pad = (16 * resources.displayMetrics.density).toInt()
        val input = EditText(this).apply {
            setText(
                PoemStore.shareText(
                    p,
                    prefs().getBoolean("share_scriptorium_tag", true)
                )
            )
            setTextColor(Color.BLACK)
            minLines = 4
        }
        val count = TextView(this).apply {
            textSize = 13f
            setPadding(pad, pad / 4, pad, pad / 4)
        }
        fun refreshCount() {
            val n = PoemStore.xWeightedLength(input.text.toString())
            count.text = "X換算 $n / 280" +
                if (n > 280) "（上限を超えています。自註やタグを削ってください）" else ""
            count.setTextColor(if (n > 280) Color.RED else Color.DKGRAY)
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                refreshCount()
            }
            override fun beforeTextChanged(
                s: CharSequence?, a: Int, b: Int, c: Int
            ) {
            }
            override fun onTextChanged(
                s: CharSequence?, a: Int, b: Int, c: Int
            ) {
            }
        })
        refreshCount()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(input)
            addView(count)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("共有する")
            .setView(box)
            .setNegativeButton("やめる", null)
            .setPositiveButton("共有する", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener {
                    val text = input.text.toString()
                    if (PoemStore.xWeightedLength(text) > 280) {
                        Toast.makeText(
                            this, "Xの上限を超えています",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        dialog.dismiss()
                        doShare(text)
                    }
                }
        }
        dialog.show()
        pokeBar()
    }

    /** Render the appreciation image as for 保存 and
     *  send it with the text through the share intent.
     *  The image goes through the app cache and a
     *  FileProvider, so nothing is left in the user's
     *  gallery by sharing alone. */
    private fun doShare(text: String) {
        poemView.fullBleed = false
        try {
            val w = poemView.width * 2
            val h = poemView.height * 2
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            poemView.drawPoem(canvas, w.toFloat(), h.toFloat())
            val dir = File(cacheDir, "share").apply { mkdirs() }
            val file = File(dir, "poem.png")
            file.outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            val uri = androidx.core.content.FileProvider.getUriForFile(
                this, "jp.vwe.editor.fileprovider", file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, text)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "共有"))
        } catch (e: Exception) {
            Toast.makeText(this, "共有できませんでした", Toast.LENGTH_SHORT).show()
        }
        poemView.fullBleed = true
        poemView.invalidate()
    }

    private fun askSaveImage() {
        val p = poems.firstOrNull() ?: return
        val stamp = java.time.LocalDateTime.now().format(
            java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")
        )
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/png"
            putExtra(
                Intent.EXTRA_TITLE,
                if (poems.size > 1) "連作_${poems.size}${PoemStore.counterUnit(p.kind)}_$stamp.png"
                else "${p.kind}_$stamp.png"
            )
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_SAVE_IMAGE)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_SAVE_IMAGE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        // The saved image keeps the margins it has
        // always had: only the on-screen view fills the
        // display (item 160).
        poemView.fullBleed = false
        try {
            val w = poemView.width * 2
            val h = poemView.height * 2
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            poemView.drawPoem(canvas, w.toFloat(), h.toFloat())
            // A null stream or a failed compression must not
            // read as success (audit 2026-11-28).
            val out = contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("no output stream")
            val ok = out.use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            if (!ok) throw IllegalStateException("compress failed")
            Toast.makeText(this, "画像を保存しました", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
        }
        poemView.fullBleed = true
        poemView.invalidate()
    }

}

/** The poem blocks themselves. Draws nothing else. */
/**
 * Builds the display block of one poem — shared by the
 * appreciation view and the collection reader (item
 * 111), so a poem is laid out identically wherever it
 * is read: vertical columns per the poem's own layout
 * settings, its own typeface (or the global one), and
 * the global bold switch.
 */
/** Loading a typeface from a font file, with failure
 *  made visible to the caller (item 159).
 *  Typeface.createFromFile does NOT throw for a missing
 *  or unreadable font file: it silently returns
 *  Typeface.DEFAULT, the platform sans — so a custom
 *  font that failed to load rendered as gothic with no
 *  sign that anything was wrong. The magic bytes are
 *  checked first, and a result identical to
 *  Typeface.DEFAULT is treated as failure, so the
 *  caller can fall back to the bundled serif instead
 *  of silently rendering gothic. Shared by the poem
 *  appreciation and the manuscript editor. */
internal object FontGuard {

    fun looksLikeFont(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val b0 = bytes[0]
        val b1 = bytes[1]
        val b2 = bytes[2]
        val b3 = bytes[3]
        fun tag(s: String): Boolean =
            b0 == s[0].code.toByte() && b1 == s[1].code.toByte() &&
                b2 == s[2].code.toByte() && b3 == s[3].code.toByte()
        return (b0 == 0.toByte() && b1 == 1.toByte() &&
            b2 == 0.toByte() && b3 == 0.toByte()) ||
            tag("true") || tag("OTTO") || tag("ttcf") || tag("typ1")
    }

    fun fileLooksLikeFont(f: java.io.File): Boolean {
        if (!f.exists() || f.length() < 4) return false
        return try {
            java.io.FileInputStream(f).use { inp ->
                val head = ByteArray(4)
                if (inp.read(head) < 4) false else looksLikeFont(head)
            }
        } catch (e: Exception) {
            false
        }
    }

    /** The typeface for a font file, or null when the
     *  file is not a loadable font. */
    fun typefaceFromFile(f: java.io.File): Typeface? {
        if (!fileLooksLikeFont(f)) return null
        val tf = try {
            Typeface.createFromFile(f)
        } catch (e: Exception) {
            return null
        }
        return if (tf === Typeface.DEFAULT) null else tf
    }
}

internal object PoemBlocks {

    private val cache = HashMap<String, Typeface>()

    /** The real file for a user font in the app font store,
     *  materialised next to filesDir/fonts because Typeface
     *  needs a file (the same arrangement as the editor's
     *  fontFileFor). */
    private fun fontFile(ctx: android.content.Context, name: String): File? {
        val dir = File(ctx.filesDir, "fonts").apply { mkdirs() }
        val cache = File(dir, name)
        val srcLen = Storage.fontBytesLength(ctx, name)
        if (srcLen != null && srcLen > 0 &&
            cache.exists() && cache.length() == srcLen &&
            FontGuard.fileLooksLikeFont(cache)
        ) {
            return cache
        }
        val bytes = Storage.readFontBytes(ctx, name)
        if (bytes != null) {
            // Bytes that are not a font (a failed copy, an
            // archive, an empty file) must not reach
            // createFromFile: it would silently render
            // the platform gothic (item 159).
            if (!FontGuard.looksLikeFont(bytes)) return null
            if (!cache.exists() || cache.length() != bytes.size.toLong()) {
                try { cache.writeBytes(bytes) } catch (e: Exception) { }
            }
            return if (cache.exists()) cache else null
        }
        // No stored bytes: a cache file left by an
        // interrupted earlier write is not evidence of a
        // font either — check it before handing it over.
        return if (FontGuard.fileLooksLikeFont(cache)) cache else null
    }

    fun resolveTypeface(ctx: android.content.Context, spec: String): Typeface {
        cache[spec]?.let { return it }
        val tf = try {
            when {
                BundledFonts.isBundledSpec(spec) ->
                    BundledFonts.typeface(ctx, spec) ?: Typeface.SERIF
                spec == "serif" -> Typeface.SERIF
                spec == "sans" -> Typeface.SANS_SERIF
                spec == "mono" -> Typeface.MONOSPACE
                spec.startsWith("file:") -> {
                    // A device font. New specs hold the full
                    // path (item 159); a bare name saved by an
                    // older version is looked for in
                    // /system/fonts, where the old code
                    // always looked — and silently rendered
                    // gothic when the font lived elsewhere.
                    val stored = spec.removePrefix("file:")
                    val f = if (stored.contains('/')) File(stored)
                        else File("/system/fonts", stored)
                    FontGuard.typefaceFromFile(f) ?: Typeface.SERIF
                }
                spec.startsWith("custom:") -> {
                    // A font from the designated fonts folder,
                    // imported into the app font store — the
                    // same fonts the manuscript editor offers
                    // (unified 2026-11-29, item 157).
                    val f = fontFile(ctx, spec.removePrefix("custom:"))
                    val tf = f?.let { FontGuard.typefaceFromFile(it) }
                    tf ?: Typeface.SERIF
                }
                else -> Typeface.createFromAsset(
                    ctx.assets, "fonts/NotoSerifCJKjp-Regular.otf"
                )
            }
        } catch (e: Exception) {
            Typeface.SERIF
        }
        // A serif reached as the fallback for a custom or
        // device font is a failure, not a resolution: do
        // not cache it, or a font that becomes loadable
        // later in the same process would stay masked by
        // the failure (item 159).
        val fallback = tf === Typeface.SERIF &&
            (spec.startsWith("custom:") || spec.startsWith("file:"))
        if (!fallback) cache[spec] = tf
        return tf
    }

    fun fakeBold(ctx: android.content.Context): Boolean =
        Prefs.get(ctx)
            .getBoolean("poem_font_bold", false)

    /** Horizontal appreciation instead of vertical
     *  (item 117): one shared switch for the
     *  appreciation view and the collection reader. */
    fun horizontal(ctx: android.content.Context): Boolean =
        Prefs.get(ctx)
            .getBoolean("poem_horizontal", false)

    fun block(ctx: android.content.Context, poem: PoemStore.Poem): PoemView.Block {
        val globalSpec = Prefs.get(ctx)
            .getString("poem_font_kind", "bundled-serif") ?: "bundled-serif"
        val spec = poem.fontSpec.ifEmpty { globalSpec }
        val cols = PoemStore.effectiveCols(poem)
        val pairs = poem.phrases.mapIndexed { i, ph ->
            ph to (cols.getOrElse(i) { 0 })
        }.filter { it.first.isNotBlank() }
        val base = resolveTypeface(ctx, spec)
        val family = BundledFonts.familyOfPoemSpec(spec)
        // The horizontal reader draws whole lines with a
        // system pipeline, so its fallback (item 169)
        // rides the typeface's own chain; the vertical
        // reader switches paints per character and uses
        // fallbackTypeface below.
        val lineBase = when {
            BundledFonts.isBundledSpec(spec) ->
                BundledFonts.withBundledFallback(
                    ctx, base, BundledFonts.entry(spec)?.asset, null, family
                )
            spec.startsWith("custom:") -> {
                val f = fontFile(ctx, spec.removePrefix("custom:"))
                if (f != null) {
                    BundledFonts.withBundledFallback(ctx, base, null, f, family)
                } else {
                    base
                }
            }
            spec.startsWith("file:") -> {
                val stored = spec.removePrefix("file:")
                val f = if (stored.contains('/')) java.io.File(stored)
                    else java.io.File("/system/fonts", stored)
                BundledFonts.withBundledFallback(ctx, base, null, f, family)
            }
            else -> base
        }
        return PoemView.Block(
            phrases = pairs.map { it.first },
            phraseCols = pairs.map { it.second },
            author = poem.author,
            kind = poem.kind,
            align = poem.layoutAlign,
            typeface = base,
            fallbackTypeface = BundledFonts.fallbackTypeface(ctx, family),
            lineTypeface = lineBase
        )
    }
}

class PoemView(context: android.content.Context) : View(context) {

    data class Block(
        val phrases: List<String>,
        val phraseCols: List<Int>,
        val author: String,
        val kind: String,
        val align: Boolean,
        val typeface: Typeface,
        /** Item 169: the bundled Noto face for characters
         *  [typeface] lacks (vertical drawing). */
        val fallbackTypeface: Typeface = typeface,
        /** Item 169 for whole-line drawing: [typeface]
         *  with the bundled Noto named in its fallback
         *  chain (horizontal drawing). */
        val lineTypeface: Typeface = typeface
    )

    var blocks: List<Block> = emptyList()
    var fakeBold: Boolean = false
    /** True on a device screen: the poem group fills
     *  the view as far as it can. False for the saved
     *  image, which keeps the margins it has always
     *  had (item 160, YNGMT 2026-11-29). */
    var fullBleed: Boolean = false
    /** False: vertical columns (the original layout).
     *  True: horizontal lines (item 117). */
    var horizontal: Boolean = false

    private val paint = Paint().apply {
        color = Color.BLACK
        isAntiAlias = true
    }
    private val fallbackPaint = Paint().apply {
        color = Color.BLACK
        isAntiAlias = true
    }
    /** The current block's item-169 fallback face, set
     *  by drawBlock before any cell is drawn. */
    private var blockFallback: Typeface = Typeface.SERIF

    /** The paint for one cell: the block paint when it
     *  has the glyph, the fallback paint — kept in step
     *  with the block paint's size and flags — when it
     *  does not (item 169, per character). */
    private fun paintFor(s: String): Paint {
        if (paint.hasGlyph(s)) return paint
        fallbackPaint.set(paint)
        fallbackPaint.typeface = blockFallback
        return fallbackPaint
    }

    /** Half-width letters rotate in vertical writing,
     *  as in the editor (item 170). */
    private fun isRotated(ch: Char): Boolean =
        rotateChars.contains(ch) || ch in 'a'..'z' || ch in 'A'..'Z'
    private val rotateChars =
        "（）「」『』【】〈〉《》〔〕｛｝［］‘’“”ー…‥：；―—–‐－〜" +
            "←↑→↓↔↕↖↗↘↙⇐⇑⇒⇓⇔⇕⟵⟶⟷" +
            "＝≠≒＜＞≦≧／＼"

    /** Split a phrase into cells: half-width digit pairs
     *  and !? pairs share one cell （縦中横）, as in the
     *  editor; everything else is one char per cell. */
    private fun cellsOf(s: String): List<String> {
        val cells = mutableListOf<String>()
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            val pairable = ch in '0'..'9' || ch == '!' || ch == '?'
            if (pairable && i + 1 < s.length) {
                val next = s[i + 1]
                val nextPairable = if (ch in '0'..'9') {
                    next in '0'..'9'
                } else {
                    next == '!' || next == '?'
                }
                var run = 0
                var j = i - 1
                while (j >= 0) {
                    val p = s[j]
                    val same = if (ch in '0'..'9') {
                        p in '0'..'9'
                    } else {
                        p == '!' || p == '?'
                    }
                    if (!same) break
                    run++
                    j--
                }
                if (nextPairable && run % 2 == 0) {
                    cells.add(s.substring(i, i + 2))
                    i += 2
                    continue
                }
            }
            // One CELL per code point: a surrogate pair
            // (extension kanji, emoji) used to split into
            // two broken halves (audit 2026-11-28). The
            // pairing logic above only involves ASCII
            // digits and !?, which are single units, so
            // only this fall-through needs the wider step.
            val cp = s.codePointAt(i)
            cells.add(String(Character.toChars(cp)))
            i += Character.charCount(cp)
        }
        return cells
    }

    private class Col(
        val cells: List<String>,
        val scale: Float,
        /** Head offset in cells, for staggered tanka. */
        val headCells: Float,
        /** -1 = from the top by headCells; 0/1/2 =
         *  top / centre / bottom placement (haiku). */
        val placement: Int
    )

    /** Solve the char size for the area, then pour the
     *  leftover into the advance and the pitch, capped.
     *  Returns (size, advFactor, pitchPx, blockW).
     *  Mirrors tests/poem_preview_test.py. */
    private fun solve(
        aw: Float, ah: Float, bandW: Float, bandH: Float,
        cols: List<Col>
    ): FloatArray {
        val n = cols.size
        var rows = 0f
        for (c in cols) {
            val extent = when (c.placement) {
                1, 2 -> c.cells.size * c.scale
                else -> c.headCells + c.cells.size * c.scale
            }
            if (extent > rows) rows = extent
        }
        // On screen the group fills the band (item
        // 160): a tighter pitch assumption buys a larger
        // size, and the leftover is poured into wider
        // advance / pitch caps. The saved image keeps
        // the original constants.
        val advMax = if (fullBleed) 1.9f else 1.25f
        val pitch0 = if (fullBleed) 1.35f else 1.5f
        val pitchMax = if (fullBleed) 2.4f else 1.9f
        val capH = if (fullBleed) 0.30f else 0.20f
        val capW = if (fullBleed) 0.45f else 0.30f
        var size = minOf(
            if (rows > 0) (ah * 0.98f) / (rows * 1.08f) else ah,
            if (n > 1) (aw * 0.98f) / ((n - 1) * pitch0 + 1f) else aw,
            bandH * capH, bandW * capW
        )
        if (size <= 0f) size = 1f
        var adv = 1.08f
        if (rows > 0) {
            adv = maxOf(1.08f, minOf(advMax, (ah * 0.98f) / (rows * size)))
        }
        var pitchF = pitch0
        if (n > 1) {
            pitchF = maxOf(
                pitch0,
                minOf(pitchMax, ((aw * 0.98f) - size) / ((n - 1) * size))
            )
        }
        val blockW = ((n - 1) * pitchF + 1f) * size
        return floatArrayOf(size, adv, pitchF * size, blockW)
    }

    fun drawPoem(canvas: Canvas, w: Float, h: Float) {
        canvas.drawColor(Color.WHITE)
        if (blocks.isEmpty()) return
        val bandH = h / blocks.size
        for ((bi, block) in blocks.withIndex()) {
            canvas.save()
            canvas.translate(0f, bi * bandH)
            drawBlock(canvas, w, bandH, block)
            canvas.restore()
        }
    }

    private fun drawBlock(canvas: Canvas, w: Float, h: Float, block: Block) {
        paint.typeface = if (horizontal) block.lineTypeface else block.typeface
        blockFallback = block.fallbackTypeface
        paint.isFakeBoldText = fakeBold
        if (horizontal) {
            drawBlockHorizontal(canvas, w, h, block)
            return
        }
        val phraseCells = block.phrases.map { cellsOf(it) }
        val authorCells =
            if (block.author.isNotBlank()) cellsOf(block.author) else emptyList()
        // A poem with an author but no phrases yet (the
        // block builder drops blank phrases) used to draw
        // NOTHING at all — the early return below fired
        // before the author column was ever reached
        // (audit 2026-11-28).
        if (phraseCells.isEmpty() && authorCells.isEmpty()) return
        // The display area: on screen it nearly fills
        // the band; the saved image keeps its margins
        // (item 160).
        val aw = w * (if (fullBleed) 0.97f else 0.88f)
        val ah = h * (if (fullBleed) 0.95f else 0.86f)
        val aLeft = (w - aw) / 2f
        val aTop = (h - ah) / 2f
        val portrait = h >= w
        val isTanka = block.kind == "短歌"

        val cols = mutableListOf<Col>()
        if (PoemStore.markerDriven(block.phrases)) {
            // Free-form layout (item 134): the
            // segments are the columns, in order, all
            // from the top; the fixed-form grouping
            // and placement do not apply.
            for (seg in PoemStore.segmentsOf(block.phrases)) {
                cols.add(Col(cellsOf(seg), 1.0f, 0f, -1))
            }
            if (authorCells.isNotEmpty()) {
                cols.add(Col(authorCells, 0.5f, 0f, 2))
            }
        } else if (isTanka) {
            // Group the phrases into columns by the poem's
            // own assignment (compressed, right to left).
            val order = block.phraseCols.distinct().sorted()
            for ((di, colIdx) in order.withIndex()) {
                val cells = mutableListOf<String>()
                for (pi in block.phrases.indices) {
                    if (block.phraseCols.getOrElse(pi) { 0 } == colIdx) {
                        cells.addAll(phraseCells[pi])
                    }
                }
                if (cells.isEmpty()) continue
                val head = if (portrait && !block.align) 0.5f * di else 0f
                cols.add(Col(cells, 1.0f, head, -1))
            }
            if (authorCells.isNotEmpty()) {
                // The author: a smaller column at the
                // bottom of the area, left of the poem.
                cols.add(Col(authorCells, 0.5f, 0f, 2))
            }
        } else {
            // Haiku / senryu: top, centre, bottom.
            for ((pi, cells) in phraseCells.withIndex()) {
                if (cells.isEmpty()) continue
                val placement = when {
                    pi == 0 -> 0
                    pi == phraseCells.lastIndex -> 2
                    else -> 1
                }
                cols.add(Col(cells, 1.0f, 0f, placement))
            }
            if (authorCells.isNotEmpty()) {
                // The author is a solved column like
                // the phrases (item 133): drawing it at
                // a fixed position at the band's left
                // edge put it on top of the last phrase
                // column whenever the poem was wide.
                cols.add(Col(authorCells, 0.5f, 0f, 2))
            }
        }
        if (cols.isEmpty()) return
        val solved = solve(aw, ah, w, h, cols)
        val size = solved[0]
        val adv = solved[1]
        val pitch = solved[2]
        val blockW = solved[3]
        val right0 = aLeft + (aw + blockW) / 2f
        // Item 153: the poem columns and the author column are
        // ONE group. The solver prices every column at the full
        // char size, but the author column is drawn at half
        // scale, so centring by the solved width left the
        // author's left side with the phantom half column of
        // blank. Lay the columns out, measure the group's real
        // ink bounds, then shift the whole group so the bounds
        // sit centred in the area, both axes. The columns'
        // relative placement (tanka stagger, haiku top /
        // centre / bottom) is preserved inside the group.
        class Placed(
            val col: Col, val cellLeft: Float, val colRight: Float,
            val top: Float, val advance: Float, val cellSize: Float
        )
        val placed = ArrayList<Placed>(cols.size)
        var minLeft = Float.MAX_VALUE
        var maxRight = -Float.MAX_VALUE
        var minTop = Float.MAX_VALUE
        var maxBottom = -Float.MAX_VALUE
        for ((ci, col) in cols.withIndex()) {
            val cellSize = size * col.scale
            val advance = cellSize * adv
            val colRight = right0 - ci * pitch
            val cellLeft = colRight - cellSize
            val colH = col.cells.size * advance
            val top = when (col.placement) {
                1 -> aTop + (ah - colH) / 2f
                2 -> aTop + ah - colH
                else -> aTop + col.headCells * adv * size
            }
            placed.add(Placed(col, cellLeft, colRight, top, advance, cellSize))
            if (cellLeft < minLeft) minLeft = cellLeft
            if (colRight > maxRight) maxRight = colRight
            if (top < minTop) minTop = top
            if (top + colH > maxBottom) maxBottom = top + colH
        }
        val dx = aLeft + (aw - (maxRight - minLeft)) / 2f - minLeft
        val dy = aTop + (ah - (maxBottom - minTop)) / 2f - minTop
        for (pl in placed) {
            paint.textSize = pl.cellSize
            for ((row, cell) in pl.col.cells.withIndex()) {
                drawCell(
                    canvas, cell, pl.cellLeft + dx, pl.colRight + dx,
                    pl.top + dy + row * pl.advance, pl.cellSize
                )
            }
        }
    }

    /** Horizontal appreciation (item 117): the same
     *  poem in horizontal lines. For tanka the column
     *  assignment becomes the line grouping (the first
     *  column is the first line, its phrases joined);
     *  haiku and senryu put each phrase on its own
     *  line. The author follows, smaller, as in the
     *  vertical layout. Mirrors
     *  tests/poem_horizontal_test.py. */
    private fun drawBlockHorizontal(canvas: Canvas, w: Float, h: Float, block: Block) {
        val phrases = block.phrases
        val lines = mutableListOf<Pair<String, Float>>()
        if (PoemStore.markerDriven(phrases)) {
            // Free-form layout (item 134): one line
            // per segment, in order.
            for (seg in PoemStore.segmentsOf(phrases)) {
                lines.add(seg to 1.0f)
            }
        } else if (block.kind == "短歌") {
            val order = block.phraseCols.distinct().sorted()
            for (colIdx in order) {
                val sb = StringBuilder()
                for (pi in phrases.indices) {
                    if (block.phraseCols.getOrElse(pi) { 0 } == colIdx) {
                        sb.append(phrases[pi])
                    }
                }
                if (sb.isNotEmpty()) lines.add(sb.toString() to 1.0f)
            }
        } else {
            for (ph in phrases) lines.add(ph to 1.0f)
        }
        // The author joins the lines BEFORE the empty
        // check: an author-only poem has no phrase lines
        // and used to return here without drawing
        // anything (audit 2026-11-28).
        if (block.author.isNotBlank()) lines.add(block.author to 0.5f)
        if (lines.isEmpty()) return
        val aw = w * (if (fullBleed) 0.97f else 0.88f)
        val ah = h * (if (fullBleed) 0.95f else 0.86f)
        val aLeft = (w - aw) / 2f
        val aTop = (h - ah) / 2f
        // Solve the char size at a reference size of
        // 100: no line may pass the area's width, and
        // the stacked lines may not pass its height.
        paint.textSize = 100f
        var maxW = 0f
        var heightUnits = 0f
        for ((text, scale) in lines) {
            val lw = paint.measureText(text) * scale
            if (lw > maxW) maxW = lw
            heightUnits += scale
        }
        var size = minOf(
            if (maxW > 0) aw * 100f / maxW else aw,
            if (heightUnits > 0) ah / (1.55f * heightUnits) else ah,
            h * (if (fullBleed) 0.30f else 0.20f),
            w * (if (fullBleed) 0.45f else 0.30f)
        )
        if (size <= 0f) size = 1f
        var blockW = 0f
        for ((text, scale) in lines) {
            paint.textSize = size * scale
            val lw = paint.measureText(text)
            if (lw > blockW) blockW = lw
        }
        val totalH = size * 1.55f * heightUnits
        var y = aTop + (ah - totalH) / 2f
        val x0 = aLeft + (aw - blockW) / 2f
        for ((text, scale) in lines) {
            val s = size * scale
            paint.textSize = s
            canvas.drawText(text, x0, y + s * 0.85f, paint)
            y += size * 1.55f * scale
        }
    }

    private fun drawCell(
        canvas: Canvas, cell: String,
        cellLeft: Float, colRight: Float, y: Float, cellSize: Float
    ) {
        if (cell.length == 2) {
            // Tate-chu-yoko pair: two glyphs side by side,
            // each centred by its ADVANCE in its half —
            // the em-box rule (item 164), with the ink
            // centred along the column as for single
            // glyphs.
            val half = cellSize / 2f
            for (k in 0..1) {
                val g = cell[k].toString()
                val p = paintFor(g)
                val b = Rect()
                p.getTextBounds(g, 0, 1, b)
                val inkH = (b.bottom - b.top).toFloat()
                val adv = p.measureText(g)
                canvas.drawText(
                    g,
                    cellLeft + k * half + (half - adv) / 2f,
                    y + (cellSize - inkH) / 2f - b.top,
                    p
                )
            }
            return
        }
        val ch = cell[0]
        // Item 174: draw with p in every branch, as in
        // the editor's drawChar — never with paint.
        val p = paintFor(cell)
        when {
            ch == '、' || ch == '。' -> {
                val b = Rect()
                p.getTextBounds(cell, 0, 1, b)
                canvas.drawText(
                    cell, colRight - b.right.toFloat(),
                    y - b.top.toFloat(), p
                )
            }
            VerticalEditorView.SMALL_KANA.contains(ch) -> {
                // The same small-kana placement as the editor:
                // centred along the column, right-aligned
                // across it, by the measured ink (YNGMT
                // 2026-11-29; the two vertical surfaces share
                // the rule).
                val b = Rect()
                p.getTextBounds(cell, 0, 1, b)
                val inkH = (b.bottom - b.top).toFloat()
                canvas.drawText(
                    cell, colRight - b.right.toFloat(),
                    y + (cellSize - inkH) / 2f - b.top.toFloat(), p
                )
            }
            isRotated(ch) -> {
                // Advance-centred in the rotated frame,
                // as in the editor (item 164).
                val cx = cellLeft + cellSize / 2f
                val cy = y + cellSize / 2f
                val adv = p.measureText(cell)
                val fm = p.fontMetrics
                canvas.save()
                canvas.translate(cx, cy)
                canvas.rotate(90f)
                canvas.drawText(
                    cell,
                    -adv / 2f,
                    -(fm.ascent + fm.descent) / 2f,
                    p
                )
                canvas.restore()
            }
            else -> {
                // Centred across the column by the
                // ADVANCE (the em box), ink centred along
                // the column — the editor's rule
                // (item 164).
                val b = Rect()
                p.getTextBounds(cell, 0, 1, b)
                val inkH = (b.bottom - b.top).toFloat()
                val adv = p.measureText(cell)
                canvas.drawText(
                    cell,
                    cellLeft + (cellSize - adv) / 2f,
                    y + (cellSize - inkH) / 2f - b.top,
                    p
                )
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawPoem(canvas, width.toFloat(), height.toFloat())
    }
}
