package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate

/**
 * Tanka / haiku / senryu modes (spec item 20).
 *
 * Poems are recorded phrase by phrase against the form's
 * pattern (5-7-5-7-7 tanka, 5-7-5 haiku and senryu), with the
 * mora count of each phrase shown as it is typed; 字足らず and
 * 字余り are shown, never rejected. Each poem carries its date,
 * place, the feeling it was made with, a season word for haiku,
 * and free tags, and lives as one plain-text file. Selected
 * poems compile into an anthology text for publication.
 */
class PoemActivity : Activity() {

    private lateinit var content: LinearLayout
    private var poems: List<PoemStore.Poem> = emptyList()

    private var mode = "list" // list | edit | select
    private var kindFilter = "" // "" = all
    private var editing: PoemStore.Poem? = null
    private var isNew = false
    // One-shot: a newly created poem opens with the
    // cursor in the first phrase's field (spec item 103).
    private var newFocusPending = false
    // The edit form's inputs, kept at activity level so
    // onPause can collect them into the draft (item 112).
    private var editPhraseInputs: List<EditText>? = null
    private var editReadingInputs: List<EditText>? = null
    private var editMetaInputs: List<EditText>? = null
    private var editPattern: List<Int> = emptyList()
    // serialize() of the poem as last saved to disk;
    // a draft is kept only while the form differs.
    private var editSavedSnapshot = ""
    private val selected = mutableSetOf<String>() // file names

    private val grey = Color.rgb(0x77, 0x77, 0x77)

    companion object {
        private const val REQUEST_EXPORT = 71

        /** A poem file name to open in the edit form
         *  (from the appreciation screen). */
        const val EXTRA_FILE = "poem_file"
    }

    private var fileExtraHandled = false

    /** The draft the user chose to leave alone this
     *  session, so the offer is not repeated on every
     *  resume. */
    private var draftLeftAlone: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@PoemActivity).apply {
                text = "短歌・俳句・川柳"
                textSize = 20f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(ModeNav.button(this@PoemActivity))
            addView(Button(this@PoemActivity).apply {
                text = "ホーム"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { goHome() }
            })
        })
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            addView(content)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        Prefs.get(this).edit().putString("last_mode", "poem").apply()
        // An explicit entry (from the appreciation
        // screen's 編集する） wins over everything else.
        if (!fileExtraHandled) {
            fileExtraHandled = true
            val target = intent.getStringExtra(EXTRA_FILE)
            if (target != null) {
                val all = PoemStore.listPoems(this)
                val p = all.firstOrNull { it.fileName == target }
                if (p != null) {
                    poems = all
                    editing = p
                    isNew = false
                    editSavedSnapshot = PoemStore.serialize(p)
                    mode = "edit"
                    render()
                    return
                }
            }
        }
        if (mode == "list" || mode == "select" || mode == "search") {
            poems = PoemStore.listPoems(this)
        }
        render()
        // A leftover draft is OFFERED, not silently
        // restored: the restore used to hijack the screen
        // into the edit form whenever the poem list was
        // opened, whatever the user came for (audit
        // 2026-11-28). While the form is already open it
        // is the live state and the draft is just its own
        // snapshot, so nothing is offered then.
        val draft = PoemStore.loadDraft(this)
        if (draft != null && mode != "edit") {
            val key = draft.first.fileName + "#" +
                PoemStore.serialize(draft.first).hashCode()
            if (draftLeftAlone != key) {
                AlertDialog.Builder(this)
                    .setTitle("書きかけの作品があります")
                    .setMessage("書きかけの作品を復元しますか。破棄すると書きかけは消えます。")
                    .setPositiveButton("復元する") { _, _ ->
                        restoreDraft(draft)
                    }
                    .setNeutralButton("破棄する") { _, _ ->
                        PoemStore.clearDraft(this)
                        render()
                    }
                    .setNegativeButton("あとで") { _, _ ->
                        draftLeftAlone = key
                    }
                    .show()
            }
        }
    }

    /** Take the stored draft into the edit form. */
    private fun restoreDraft(draft: Pair<PoemStore.Poem, Boolean>) {
        val dp = draft.first
        editing = dp
        isNew = draft.second
        editSavedSnapshot = if (draft.second) {
            val empty = PoemStore.Poem(
                fileName = dp.fileName, kind = dp.kind, date = dp.date
            )
            val size = PoemStore.PATTERNS[dp.kind]?.size ?: 3
            repeat(size) { empty.phrases.add(""); empty.readings.add("") }
            PoemStore.serialize(empty)
        } else {
            PoemStore.listPoems(this)
                .firstOrNull { it.fileName == dp.fileName }
                ?.let { PoemStore.serialize(it) } ?: ""
        }
        mode = "edit"
        render()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** 「ホーム」 goes home: the button used to be a plain
     *  finish(), which lands on whatever screen opened
     *  this one — from the editor's menu that is the
     *  editor, not home. The editor and the calculator
     *  already went home properly; every ホーム button
     *  now does the same (audit 2026-11-29). */
    private fun goHome() {
        val intent = Intent(this, HomeActivity::class.java)
        intent.putExtra(HomeActivity.EXTRA_SHOW_HOME, true)
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        startActivity(intent)
        finish()
    }

    private fun sectionLabel(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 14f
        setTextColor(grey)
        setPadding(dp(16), dp(14), dp(16), dp(4))
    }

    private fun noteText(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(grey)
        setPadding(dp(16), dp(6), dp(16), dp(6))
    }

    private fun plainButton(label: String, bold: Boolean = false): Button =
        Button(this).apply {
            text = label
            textSize = 16f
            setTextColor(Color.BLACK)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(1), Color.BLACK)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(12), dp(6), dp(12), dp(6)) }
        }

    private fun chip(label: String, selected: Boolean, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 14f
            setTextColor(if (selected) Color.WHITE else Color.BLACK)
            background = GradientDrawable().apply {
                setColor(if (selected) Color.BLACK else Color.WHITE)
                setStroke(dp(1), Color.BLACK)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
            setOnClickListener { onClick() }
        }

    private fun divider() = android.view.View(this).apply {
        setBackgroundColor(Color.rgb(0xCC, 0xCC, 0xCC))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
    }

    // ---- list & select ----

    private fun visiblePoems(): List<PoemStore.Poem> =
        poems.filter { kindFilter.isEmpty() || it.kind == kindFilter }

    private fun patternSummary(p: PoemStore.Poem): String {
        val pattern = PoemStore.PATTERNS[p.kind] ?: return ""
        val parts = pattern.indices.map { i ->
            PoemStore.effectiveCount(p, i).toString()
        }
        val allExact = pattern.indices.all { i ->
            PoemStore.effectiveCount(p, i) == pattern[i]
        }
        return parts.joinToString("・") + if (allExact) "（定型）" else ""
    }

    private fun render() {
        when (mode) {
            "edit" -> renderEdit()
            "search" -> renderSearch()
            else -> renderList()
        }
    }

    // ---- search (spec item 106) ----

    private var searchQuery = ""

    /** A poem matches when the query appears in any of
     *  its text: phrases, readings, 季語， tags, place,
     *  author, 自註 or date. */
    private fun poemMatches(p: PoemStore.Poem, q: String): Boolean {
        if (q.isEmpty()) return false
        // Case-insensitive, like the other list searches
        // (biblio, diary, jotter, card DB): this was the
        // one search that still distinguished case, so the
        // same query behaved differently per screen
        // (audit 2026-11-29).
        val ql = q.lowercase()
        val hay = mutableListOf<String>()
        // Break markers are layout, not text
        // (item 134): search the continuous text.
        hay.addAll(p.phrases.map { PoemStore.stripBreaks(it) })
        hay.addAll(p.readings)
        hay.add(p.kigo)
        hay.addAll(p.tags)
        hay.add(p.place)
        hay.add(p.author)
        hay.add(p.note)
        hay.add(p.date)
        return hay.any { it.lowercase().contains(ql) }
    }

    private fun renderSearch() {
        content.removeAllViews()
        content.addView(plainButton("一覧へ戻る").apply {
            setOnClickListener {
                mode = "list"
                render()
            }
        })
        content.addView(sectionLabel("作品を検索（句・読み・季語・タグ・場所・作者・自註）"))
        val resultsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val countLabel = noteText("")
        fun refill(query: String) {
            resultsBox.removeAllViews()
            val hits = poems.filter { poemMatches(it, query) }
            countLabel.text = when {
                query.isEmpty() -> "語句を入れると検索します"
                hits.isEmpty() -> "見つかりませんでした"
                else -> "${hits.size}件見つかりました"
            }
            for (p in hits) {
                resultsBox.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    addView(TextView(this@PoemActivity).apply {
                        text = p.phrases.joinToString(" ").ifEmpty { "（未入力）" }
                        textSize = 16f
                        setTextColor(Color.BLACK)
                    })
                    addView(TextView(this@PoemActivity).apply {
                        val parts = mutableListOf(p.kind)
                        if (p.date.isNotEmpty()) parts.add(p.date)
                        parts.add(patternSummary(p))
                        if (p.kigo.isNotEmpty()) parts.add("季語: ${p.kigo}")
                        if (p.tags.isNotEmpty()) {
                            parts.add(p.tags.joinToString(" ") { "#$it" })
                        }
                        text = parts.joinToString(" · ")
                        textSize = 13f
                        setTextColor(grey)
                    })
                    setOnClickListener {
                        editing = p
                        isNew = false
                        editSavedSnapshot = PoemStore.serialize(p)
                        mode = "edit"
                        render()
                    }
                    setOnLongClickListener {
                        AlertDialog.Builder(this@PoemActivity)
                            .setItems(arrayOf("鑑賞する", "編集する")) { _, which ->
                                if (which == 0) {
                                    startActivity(
                                        Intent(this@PoemActivity, PoemPreviewActivity::class.java)
                                            .putExtra("file", p.fileName)
                                    )
                                } else {
                                    editing = p
                                    isNew = false
                                    editSavedSnapshot = PoemStore.serialize(p)
                                    mode = "edit"
                                    render()
                                }
                            }
                            .show()
                        true
                    }
                })
            }
        }
        val box = EditText(this).apply {
            setText(searchQuery)
            hint = "検索する語句"
            isSingleLine = true
            setTextColor(Color.BLACK)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) {
                    searchQuery = e?.toString()?.trim() ?: ""
                    refill(searchQuery)
                }
                override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
            })
        }
        content.addView(box)
        content.addView(countLabel)
        content.addView(resultsBox)
        refill(searchQuery)
        box.post { box.requestFocus() }
    }

    private fun renderList() {
        content.removeAllViews()
        val row = WrapBar(this)
        row.addView(chip("全て", kindFilter.isEmpty()) { kindFilter = ""; render() })
        for (k in PoemStore.KINDS) {
            row.addView(chip(k, kindFilter == k) { kindFilter = k; render() })
        }
        content.addView(row)
        val list = visiblePoems()
        content.addView(
            sectionLabel(
                if (kindFilter in PoemStore.KINDS) {
                    "作品 ${list.size}${PoemStore.counterUnit(kindFilter)}"
                } else {
                    "作品 ${list.size}"
                }
            )
        )
        if (list.isEmpty()) {
            content.addView(noteText("まだ作品がありません。「新しい作品」から作れます。"))
        }
        for (p in list) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }
            var rowCheck: CheckBox? = null
            if (mode == "select") {
                rowCheck = CheckBox(this).apply {
                    isChecked = selected.contains(p.fileName)
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) selected.add(p.fileName) else selected.remove(p.fileName)
                    }
                }
                rowLayout.addView(rowCheck)
                // Tapping the poem itself toggles the
                // check too, not only the small box
                // (YNGMT's order, 2026-11-27).
                rowLayout.setOnClickListener {
                    rowCheck?.let { it.isChecked = !it.isChecked }
                }
            }
            rowLayout.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(this@PoemActivity).apply {
                    text = p.phrases.joinToString(" ").ifEmpty { "（未入力）" }
                    textSize = 16f
                    setTextColor(Color.BLACK)
                })
                addView(TextView(this@PoemActivity).apply {
                    val parts = mutableListOf(p.kind)
                    if (p.date.isNotEmpty()) parts.add(p.date)
                    parts.add(patternSummary(p))
                    if (p.kigo.isNotEmpty()) parts.add("季語: ${p.kigo}")
                    if (p.tags.isNotEmpty()) parts.add(p.tags.joinToString(" ") { "#$it" })
                    text = parts.joinToString(" · ")
                    textSize = 13f
                    setTextColor(grey)
                })
                if (mode != "select") {
                    setOnClickListener {
                        editing = p
                        isNew = false
                        editSavedSnapshot = PoemStore.serialize(p)
                        mode = "edit"
                        render()
                    }
                    setOnLongClickListener {
                        AlertDialog.Builder(this@PoemActivity)
                            .setItems(arrayOf("鑑賞する", "編集する")) { _, which ->
                                if (which == 0) {
                                    startActivity(
                                        Intent(this@PoemActivity, PoemPreviewActivity::class.java)
                                            .putExtra("file", p.fileName)
                                    )
                                } else {
                                    editing = p
                                    isNew = false
                                    editSavedSnapshot = PoemStore.serialize(p)
                                    mode = "edit"
                                    render()
                                }
                            }
                            .show()
                        true
                    }
                }
            })
            content.addView(rowLayout)
            content.addView(divider())
        }
        if (mode == "select") {
            // ONE chosen set for the labels and for every
            // action below: the buttons used to count the
            // raw selection while the actions used the
            // selection intersected with the visible
            // (kind-filtered) list, so after changing the
            // kind filter the label promised poems the
            // action would not take (audit 2026-11-28).
            val chosen = visiblePoems().filter { selected.contains(it.fileName) }
            val selKind = if (kindFilter in PoemStore.KINDS) kindFilter
                else chosen.firstOrNull()?.kind ?: "短歌"
            val selUnit = PoemStore.counterUnit(selKind)
            val selAnthology = PoemStore.anthologyName(selKind)
            content.addView(plainButton("選んだ${chosen.size}${selUnit}を1${selUnit}ずつ読む", bold = true).apply {
                setOnClickListener {
                    if (chosen.isNotEmpty()) {
                        startActivity(
                            Intent(this@PoemActivity, CollectionActivity::class.java)
                                .putStringArrayListExtra(
                                    "files",
                                    ArrayList(chosen.map { it.fileName })
                                )
                        )
                    }
                }
            })
            content.addView(plainButton("選んだ${chosen.size}${selUnit}を鑑賞する（連作）", bold = true).apply {
                setOnClickListener {
                    if (chosen.isEmpty()) {
                        Toast.makeText(this@PoemActivity, "作品が選ばれていません", Toast.LENGTH_SHORT).show()
                    } else {
                        startActivity(
                            Intent(this@PoemActivity, PoemPreviewActivity::class.java)
                                .putStringArrayListExtra(
                                    "files",
                                    ArrayList(chosen.map { it.fileName })
                                )
                        )
                    }
                }
            })
            content.addView(plainButton("選んだ${chosen.size}${selUnit}で${selAnthology}を書き出す", bold = true).apply {
                setOnClickListener {
                    if (chosen.isEmpty()) {
                        Toast.makeText(this@PoemActivity, "作品が選ばれていません", Toast.LENGTH_SHORT).show()
                    } else {
                        askAnthologyTitle()
                    }
                }
            })
            content.addView(plainButton("選択をやめる").apply {
                setOnClickListener {
                    mode = "list"
                    selected.clear()
                    render()
                }
            })
        } else {
            content.addView(plainButton("新しい作品", bold = true).apply {
                setOnClickListener { createPoem() }
            })
            content.addView(plainButton("選集に編む（作品を選ぶ）").apply {
                setOnClickListener {
                    mode = "select"
                    render()
                }
            })
            val sortLabels = PoemStore.SORT_OPTIONS
            val curSort = Prefs.get(this)
                .getString("poem_sort", "created_desc") ?: "created_desc"
            val curSortLabel = sortLabels.firstOrNull { it.first == curSort }?.second
                ?: "作成日順（新しいものから）"
            content.addView(plainButton("検索").apply {
                setOnClickListener {
                    mode = "search"
                    render()
                }
            })
            content.addView(plainButton("並び順: $curSortLabel").apply {
                setOnClickListener {
                    AlertDialog.Builder(this@PoemActivity)
                        .setTitle("作品の並び順")
                        .setSingleChoiceItems(
                            sortLabels.map { it.second }.toTypedArray(),
                            sortLabels.indexOfFirst { it.first == curSort }.coerceAtLeast(0)
                        ) { dialog, which ->
                            Prefs.get(this@PoemActivity).edit()
                                .putString("poem_sort", sortLabels[which].first).apply()
                            poems = PoemStore.listPoems(this@PoemActivity)
                            dialog.dismiss()
                            render()
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                }
            })
            content.addView(noteText("読みを入れた句は正確に、読みのない句は漢字1字1音の目安で数えています。"))
        }
    }

    private fun createPoem() {
        val kind = if (kindFilter in PoemStore.KINDS) kindFilter else "短歌"
        val p = PoemStore.Poem(
            fileName = PoemStore.newFileName(kind),
            kind = kind,
            // The display format, not the ISO stored form:
             // the date field is free text and this default
             // is what the user sees (audit 2026-11-29).
            date = LocalDate.now().format(
                java.time.format.DateTimeFormatter.ofPattern("yyyy/MM/dd")
            )
        )
        val size = PoemStore.PATTERNS[kind]?.size ?: 3
        repeat(size) { p.phrases.add(""); p.readings.add("") }
        editing = p
        isNew = true
        editSavedSnapshot = PoemStore.serialize(p)
        newFocusPending = true
        mode = "edit"
        render()
    }

    /** Copy the edit form into the poem being edited. */
    private fun collectEdit() {
        val p = editing ?: return
        val phrases = editPhraseInputs ?: return
        val readings = editReadingInputs ?: return
        val meta = editMetaInputs ?: return
        for (i in editPattern.indices) {
            if (i >= phrases.size) break
            val v = phrases[i].text.toString()
            if (i < p.phrases.size) p.phrases[i] = v else p.phrases.add(v)
            val r = readings[i].text.toString().trim()
            if (i < p.readings.size) p.readings[i] = r else p.readings.add(r)
        }
        p.date = meta[0].text.toString().trim()
        p.author = meta[1].text.toString().trim()
        if (p.author.isNotEmpty()) {
            Prefs.get(this).edit()
                .putString("poem_author_default", p.author).apply()
        }
        p.place = meta[2].text.toString().trim()
        p.kigo = meta[3].text.toString().trim()
        p.tags.clear()
        p.tags.addAll(
            meta[4].text.toString().split(",", "、")
                .map { it.trim() }.filter { it.isNotEmpty() }
        )
        p.note = meta[5].text.toString().trim()
    }

    override fun onPause() {
        super.onPause()
        // Leaving the editor with unsaved changes —
        // switching to another app to read a saijiki, or
        // the system about to kill this activity on a
        // low-memory device — keeps the poem as a draft
        // (spec item 112), restored on the next open.
        if (mode == "edit" && editing != null && editPhraseInputs != null) {
            collectEdit()
            val p = editing!!
            if (PoemStore.serialize(p) != editSavedSnapshot) {
                PoemStore.saveDraft(this, p, isNew)
            } else {
                PoemStore.clearDraft(this)
            }
        }
    }

    // ---- edit ----

    private fun renderEdit() {
        val p = editing ?: run {
            mode = "list"
            render()
            return
        }
        content.removeAllViews()
        val kindRow = WrapBar(this)
        for (k in PoemStore.KINDS) {
            kindRow.addView(chip(k, p.kind == k) {
                if (p.kind != k) {
                    collectEdit()
                    p.kind = k
                    val size = PoemStore.PATTERNS[k]?.size ?: 3
                    while (p.phrases.size < size) p.phrases.add("")
                    while (p.readings.size < size) p.readings.add("")
                    renderEdit()
                }
            })
        }
        content.addView(kindRow)
        content.addView(noteText("句の途中で鑑賞の列（横書きでは行）を割るときは、／を入れます（半角の / でも効きます）。文字としての／は／／と書きます。／が無い作品は定型として組みます。"))
        val pattern = PoemStore.PATTERNS[p.kind] ?: listOf(5, 7, 5)
        editPattern = pattern
        val phraseInputs = mutableListOf<EditText>()
        val readingInputs = mutableListOf<EditText>()
        for (i in pattern.indices) {
            content.addView(TextView(this).apply {
                text = "${PoemStore.phraseName(p.kind, i, pattern.size)}（${pattern[i]}音）"
                textSize = 14f
                setTextColor(grey)
                setPadding(dp(16), dp(18), dp(16), dp(2))
            })
            val state = TextView(this).apply {
                textSize = 13f
                setTextColor(grey)
                setPadding(dp(16), dp(2), dp(16), dp(16))
            }
            lateinit var input: EditText
            lateinit var readingInput: EditText
            fun refreshState() {
                state.text = PoemStore.phraseState(
                    p.kind, i,
                    input.text.toString(), readingInput.text.toString()
                )
            }
            fun watcher() = object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { refreshState() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            }
            input = EditText(this).apply {
                setText(p.phrases.getOrElse(i) { "" })
                isSingleLine = true
                setTextColor(Color.BLACK)
                setPadding(dp(16), dp(12), dp(16), dp(12))
                addTextChangedListener(watcher())
            }
            readingInput = EditText(this).apply {
                setText(p.readings.getOrElse(i) { "" })
                isSingleLine = true
                hint = "読み（ひらがな・カタカナ）"
                textSize = 15f
                setTextColor(Color.BLACK)
                setPadding(dp(16), dp(10), dp(16), dp(10))
                addTextChangedListener(watcher())
            }
            refreshState()
            phraseInputs.add(input)
            readingInputs.add(readingInput)
            content.addView(input)
            content.addView(readingInput)
            content.addView(state)
        }
        editPhraseInputs = phraseInputs
        editReadingInputs = readingInputs
        // Sketch-fast entry (spec item 100): Enter never
        // makes a newline in a phrase or reading field; it
        // moves to the next field (phrase, its reading,
        // the next phrase, ...), the last one is Done.
        val chain = mutableListOf<EditText>()
        for (i in phraseInputs.indices) {
            chain.add(phraseInputs[i])
            chain.add(readingInputs[i])
        }
        for ((idx, field) in chain.withIndex()) {
            val last = idx == chain.lastIndex
            field.imeOptions = if (last) {
                android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            } else {
                android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
            }
            field.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT &&
                    idx + 1 < chain.size
                ) {
                    chain[idx + 1].requestFocus()
                    true
                } else {
                    false
                }
            }
        }
        if (newFocusPending && chain.isNotEmpty()) {
            newFocusPending = false
            val first = chain[0]
            first.post {
                first.requestFocus()
                val imm = getSystemService(INPUT_METHOD_SERVICE)
                    as android.view.inputmethod.InputMethodManager
                imm.showSoftInput(
                    first,
                    android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT
                )
            }
        }
        fun metaField(label: String, value: String, multiLine: Boolean = false): EditText {
            content.addView(TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(grey)
                setPadding(dp(16), dp(16), dp(16), dp(2))
            })
            val input = EditText(this).apply {
                setText(value)
                setTextColor(Color.BLACK)
                setPadding(dp(16), dp(10), dp(16), dp(10))
                // Meta values are one line by format; a newline
                // typed here used to be written into the file
                // and corrupt the fields after it (audit
                // 2026-11-28). Only the note is multi-line.
                isSingleLine = !multiLine
            }
            content.addView(input)
            return input
        }
        val fDate = metaField("作成日", p.date)
        val fAuthor = metaField(
            "作者名",
            p.author.ifEmpty {
                Prefs.get(this)
                    .getString("poem_author_default", "") ?: ""
            }
        )
        val fPlace = metaField("作成場所", p.place)
        val fKigo = metaField("季語（俳句・川柳）", p.kigo)
        val fTags = metaField("タグ（カンマ区切り）", p.tags.joinToString(", "))
        val fNote = metaField("自註・メモ", p.note, multiLine = true)
        fNote.minLines = 2
        editMetaInputs = listOf(fDate, fAuthor, fPlace, fKigo, fTags, fNote)

        // Revision candidates (item 172): parallel
        // drafts kept with the poem, so a revision can
        // be compared against the finished text and the
        // choice made deliberately. The body above is
        // always the finished text; a candidate is
        // swapped with it, never overwritten silently.
        content.addView(sectionLabel("推敲候補"))
        content.addView(noteText("候補は本文と並べて残す下書きです。「本文と入れ替え」で候補が本文になり、今の本文が候補になります。候補も作品ファイルに保存されます。"))
        for ((ci, cand) in p.candidates.withIndex()) {
            val label = cand.phrases.filter { it.isNotBlank() }
                .joinToString(" ").ifEmpty { "（空の候補）" }
            content.addView(TextView(this).apply {
                text = "候補${ci + 1}: $label"
                textSize = 14f
                setTextColor(Color.BLACK)
                setPadding(dp(16), dp(10), dp(16), dp(2))
            })
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            row.addView(plainButton("本文と入れ替え").apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
                setOnClickListener {
                    collectEdit()
                    val bodyPhrases = p.phrases.toList()
                    val bodyReadings = p.readings.toList()
                    p.phrases.clear()
                    p.phrases.addAll(cand.phrases)
                    p.readings.clear()
                    p.readings.addAll(cand.readings)
                    cand.phrases.clear()
                    cand.phrases.addAll(bodyPhrases)
                    cand.readings.clear()
                    cand.readings.addAll(bodyReadings)
                    val size = PoemStore.PATTERNS[p.kind]?.size ?: 3
                    while (p.phrases.size < size) {
                        p.phrases.add("")
                        p.readings.add("")
                    }
                    renderEdit()
                }
            })
            row.addView(plainButton("候補を削除").apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
                setOnClickListener {
                    AlertDialog.Builder(this@PoemActivity)
                        .setMessage("候補${ci + 1}を削除しますか？")
                        .setPositiveButton("削除する") { _, _ ->
                            collectEdit()
                            p.candidates.removeAt(ci)
                            renderEdit()
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                }
            })
            content.addView(row)
        }
        content.addView(plainButton("今の本文を候補として複製").apply {
            setOnClickListener {
                collectEdit()
                val cand = PoemStore.Candidate()
                cand.phrases.addAll(p.phrases)
                cand.readings.addAll(p.readings)
                p.candidates.add(cand)
                renderEdit()
            }
        })

        content.addView(plainButton("保存して鑑賞する").apply {
            setOnClickListener {
                collectEdit()
                if (PoemStore.savePoem(this@PoemActivity, p)) {
                    poems = PoemStore.listPoems(this@PoemActivity)
                    isNew = false
                    editSavedSnapshot = PoemStore.serialize(p)
                    PoemStore.clearDraft(this@PoemActivity)
                    startActivity(
                        Intent(this@PoemActivity, PoemPreviewActivity::class.java)
                            .putExtra("file", p.fileName)
                    )
                } else {
                    Toast.makeText(this@PoemActivity, "保存できませんでした", Toast.LENGTH_SHORT).show()
                }
            }
        })
        content.addView(plainButton("保存する", bold = true).apply {
            setOnClickListener {
                collectEdit()
                if (PoemStore.savePoem(this@PoemActivity, p)) {
                    poems = PoemStore.listPoems(this@PoemActivity)
                    PoemStore.clearDraft(this@PoemActivity)
                    mode = "list"
                    editing = null
                    render()
                } else {
                    Toast.makeText(this@PoemActivity, "保存できませんでした", Toast.LENGTH_SHORT).show()
                }
            }
        })
        if (!isNew) {
            content.addView(plainButton("この作品を削除する").apply {
                setOnClickListener {
                    AlertDialog.Builder(this@PoemActivity)
                        .setMessage("この作品のファイルを削除しますか？")
                        .setPositiveButton("削除する") { _, _ ->
                            PoemStore.deletePoem(this@PoemActivity, p)
                            PoemStore.clearDraft(this@PoemActivity)
                            poems = PoemStore.listPoems(this@PoemActivity)
                            mode = "list"
                            editing = null
                            render()
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                }
            })
        }
        content.addView(plainButton("戻る（保存しません）").apply {
            setOnClickListener {
                PoemStore.clearDraft(this@PoemActivity)
                mode = "list"
                editing = null
                render()
            }
        })
    }

    // ---- anthology ----

    private var pendingAnthologyTitle = ""

    private fun askAnthologyTitle() {
        val aKind = if (kindFilter in PoemStore.KINDS) kindFilter
            else visiblePoems().firstOrNull { selected.contains(it.fileName) }?.kind ?: "短歌"
        val aName = PoemStore.anthologyName(aKind)
        val input = EditText(this).apply {
            hint = "${aName}のタイトル"
            setTextColor(Color.BLACK)
        }
        AlertDialog.Builder(this)
            .setTitle("${aName}に編む")
            .setView(input)
            .setPositiveButton("書き出す") { _, _ ->
                pendingAnthologyTitle = input.text.toString().trim()
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/plain"
                    putExtra(
                        Intent.EXTRA_TITLE,
                        (pendingAnthologyTitle.ifEmpty { aName }) + ".txt"
                    )
                }
                startActivityForResult(intent, REQUEST_EXPORT)
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_EXPORT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val chosen = visiblePoems().filter { selected.contains(it.fileName) }
        val sb = StringBuilder()
        if (pendingAnthologyTitle.isNotEmpty()) {
            sb.append(pendingAnthologyTitle).append("\n\n")
        }
        for ((pos, p) in chosen.withIndex()) {
            // Combined display (item 107): a tanka in two
            // lines (上の句 / 下の句）, a haiku or senryu in
            // one line, phrases space-separated with any
            // reading kept in （）, then the author, then
            // the position in the collection.
            val parts = p.phrases.mapIndexed { i, phrase ->
                val r = p.readings.getOrElse(i) { "" }
                // Break markers flatten to a space in
                // the anthology text (item 134); the
                // reading stays at the phrase's end.
                val flat = PoemStore.flattenBreaks(phrase)
                if (flat.isEmpty()) "" else if (r.isNotEmpty()) "$flat（$r）" else flat
            }
            if (p.kind == "短歌") {
                val kami = parts.take(3).filter { it.isNotEmpty() }.joinToString(" ")
                val shimo = parts.drop(3).filter { it.isNotEmpty() }.joinToString(" ")
                if (kami.isNotEmpty()) sb.append(kami).append("\n")
                if (shimo.isNotEmpty()) sb.append(shimo).append("\n")
            } else {
                val line = parts.filter { it.isNotEmpty() }.joinToString(" ")
                if (line.isNotEmpty()) sb.append(line).append("\n")
            }
            if (p.author.isNotEmpty()) sb.append(p.author).append("\n")
            sb.append("${pos + 1} / ${chosen.size} ${PoemStore.counterUnit(p.kind)}")
            sb.append("\n\n")
        }
        try {
            // A null stream must not read as success (audit
            // 2026-11-28): the toast said 書き出しました and
            // the selection was cleared with nothing written.
            val out = contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("no output stream")
            out.use {
                it.write(sb.toString().toByteArray(Charsets.UTF_8))
            }
            val aName2 = PoemStore.anthologyName(chosen.firstOrNull()?.kind ?: "短歌")
            val aUnit2 = PoemStore.counterUnit(chosen.firstOrNull()?.kind ?: "短歌")
            Toast.makeText(this, "${aName2}を書き出しました（${chosen.size}${aUnit2}）", Toast.LENGTH_SHORT).show()
            mode = "list"
            selected.clear()
            render()
        } catch (e: Exception) {
            Toast.makeText(this, "書き出せませんでした", Toast.LENGTH_SHORT).show()
        }
    }
}
