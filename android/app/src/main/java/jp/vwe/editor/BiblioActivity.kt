package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Literature management (spec item B9): bibliographic entries
 * with reading notes as plain-text files (opened in the editor),
 * search and filters, citation copy, a Markdown bibliography
 * export, and BibTeX import/export — the reference shelf a
 * science/technical writer keeps next to the manuscript.
 */
class BiblioActivity : Activity() {

    private lateinit var content: LinearLayout
    private lateinit var searchInput: EditText
    private var entries: MutableList<BiblioStore.Entry> = mutableListOf()

    private var mode = "list" // list | edit
    private var editing: BiblioStore.Entry? = null

    /** True while the entry being edited is a new one that
     *  is not in [entries] yet: it joins the list only when
     *  the form is saved. */
    private var editingIsNew = false
    private var query = ""
    private var typeFilter = ""   // "" = all
    private var statusFilter = ""
    private var sortMode = 0      // 0 author, 1 title, 2 year desc, 3 added

    private val grey = Color.rgb(0x77, 0x77, 0x77)

    companion object {
        private const val REQUEST_EXPORT_MD = 61
        private const val REQUEST_EXPORT_BIB = 62
        private const val REQUEST_IMPORT_BIB = 63
        private const val REQUEST_EXPORT_RIS = 64
        private const val REQUEST_IMPORT_RIS = 65
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@BiblioActivity).apply {
                text = "文献管理"
                textSize = 20f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@BiblioActivity).apply {
                text = "追加"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener {
                    // Not added to the list and not saved
                    // here: an entry used to be persisted
                    // the moment 追加 was tapped, so backing
                    // out of the form left a saved EMPTY
                    // entry behind (audit 2026-11-28).
                    editingIsNew = true
                    openEditor(BiblioStore.newEntry())
                }
            })
            addView(ModeNav.button(this@BiblioActivity))
            addView(Button(this@BiblioActivity).apply {
                text = "ホーム"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { goHome() }
            })
        })
        searchInput = EditText(this).apply {
            hint = "タイトル・著者・タグで検索"
            isSingleLine = true
            setTextColor(Color.BLACK)
            setHintTextColor(grey)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString()?.trim()?.lowercase() ?: ""
                    if (mode == "list") render()
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        root.addView(searchInput)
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
        entries = BiblioStore.load(this)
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

    /** The store saves return their result; this screen
     *  used to drop it at every call site, so a failed save
     *  looked exactly like a saved one (audit 2026-11-29 —
     *  the Bullet screen's failure toast is the house
     *  style). */
    private fun notifySave(ok: Boolean) {
        if (!ok) {
            Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    // ---- shared pieces ----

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
        setPadding(dp(16), dp(12), dp(16), dp(12))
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

    // ---- list ----

    private fun visibleEntries(): List<BiblioStore.Entry> {
        var list = entries.filter { e ->
            (typeFilter.isEmpty() || e.type == typeFilter) &&
                (statusFilter.isEmpty() || e.status == statusFilter) &&
                (query.isEmpty() ||
                    e.title.lowercase().contains(query) ||
                    e.authors.lowercase().contains(query) ||
                    e.tags.any { it.lowercase().contains(query) } ||
                    e.journal.lowercase().contains(query) ||
                    e.publisher.lowercase().contains(query))
        }
        list = when (sortMode) {
            0 -> list.sortedWith(compareBy({ it.authors }, { it.year }, { it.title }))
            1 -> list.sortedBy { it.title }
            2 -> list.sortedWith(compareByDescending<BiblioStore.Entry> { it.year }.thenBy { it.title })
            else -> list
        }
        return list
    }

    private fun render() {
        if (mode == "edit") {
            renderEdit()
            return
        }
        content.removeAllViews()
        // Filters
        val typeRow = WrapBar(this)
        typeRow.addView(chip("種別: 全て", typeFilter.isEmpty()) { typeFilter = ""; render() })
        for (t in BiblioStore.TYPES) {
            typeRow.addView(chip(BiblioStore.TYPE_NAMES[t] ?: t, typeFilter == t) {
                typeFilter = t; render()
            })
        }
        content.addView(typeRow)
        val statusRow = WrapBar(this)
        statusRow.addView(chip("状態: 全て", statusFilter.isEmpty()) { statusFilter = ""; render() })
        for (s in BiblioStore.STATUSES) {
            statusRow.addView(chip(s, statusFilter == s) { statusFilter = s; render() })
        }
        statusRow.addView(chip(
            "並び: " + listOf("著者", "題名", "年↓", "登録順")[sortMode], false
        ) { sortMode = (sortMode + 1) % 4; render() })
        content.addView(statusRow)

        val list = visibleEntries()
        content.addView(sectionLabel("文献 ${list.size}件 / 全${entries.size}件"))
        if (list.isEmpty()) {
            content.addView(noteText("該当する文献がありません。「追加」から登録できます。"))
        }
        for (e in list) {
            content.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(10), dp(16), dp(10))
                addView(TextView(this@BiblioActivity).apply {
                    text = e.title.ifEmpty { "（無題）" }
                    textSize = 17f
                    setTextColor(Color.BLACK)
                    typeface = Typeface.DEFAULT_BOLD
                })
                addView(TextView(this@BiblioActivity).apply {
                    val parts = mutableListOf<String>()
                    if (e.authors.isNotEmpty()) parts.add(e.authors)
                    if (e.year.isNotEmpty()) parts.add(e.year)
                    parts.add(BiblioStore.TYPE_NAMES[e.type] ?: e.type)
                    parts.add(e.status)
                    text = parts.joinToString(" · ")
                    textSize = 14f
                    setTextColor(grey)
                })
                if (e.tags.isNotEmpty()) {
                    addView(TextView(this@BiblioActivity).apply {
                        text = e.tags.joinToString(" ") { "#$it" }
                        textSize = 13f
                        setTextColor(grey)
                    })
                }
                setOnClickListener { openEditor(e) }
                setOnLongClickListener {
                    showEntryMenu(e)
                    true
                }
            })
            content.addView(android.view.View(this@BiblioActivity).apply {
                setBackgroundColor(Color.rgb(0xCC, 0xCC, 0xCC))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
                )
            })
        }
        content.addView(sectionLabel("書き出し・取り込み"))
        content.addView(plainButton("書誌リスト（Markdown）を書き出す").apply {
            setOnClickListener {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/markdown"
                    putExtra(Intent.EXTRA_TITLE, "bibliography.md")
                }
                startActivityForResult(intent, REQUEST_EXPORT_MD)
            }
        })
        content.addView(plainButton("BibTeX を書き出す").apply {
            setOnClickListener {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TITLE, "bibliography.bib")
                }
                startActivityForResult(intent, REQUEST_EXPORT_BIB)
            }
        })
        content.addView(plainButton("RIS を書き出す").apply {
            setOnClickListener {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TITLE, "bibliography.ris")
                }
                startActivityForResult(intent, REQUEST_EXPORT_RIS)
            }
        })
        content.addView(plainButton("RIS を取り込む").apply {
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(intent, REQUEST_IMPORT_RIS)
            }
        })
        content.addView(plainButton("BibTeX を取り込む").apply {
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(intent, REQUEST_IMPORT_BIB)
            }
        })
    }

    private fun showEntryMenu(e: BiblioStore.Entry) {
        AlertDialog.Builder(this)
            .setTitle(e.title.ifEmpty { "（無題）" })
            .setItems(arrayOf("ノートを開く", "引用形式でコピー", "削除する")) { _, which ->
                when (which) {
                    0 -> openNote(e)
                    1 -> {
                        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("citation", BiblioStore.citation(e)))
                        Toast.makeText(this, "引用をコピーしました", Toast.LENGTH_SHORT).show()
                    }
                    2 -> {
                        AlertDialog.Builder(this)
                            .setMessage("この文献とノートを削除しますか？")
                            .setPositiveButton("削除する") { _, _ ->
                                BiblioStore.deleteNote(this, e)
                                entries.remove(e)
                                notifySave(BiblioStore.save(this, entries))
                                render()
                            }
                            .setNegativeButton("やめる", null)
                            .show()
                    }
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    // ---- edit form ----

    private fun openEditor(e: BiblioStore.Entry) {
        // The form edits a detached copy. The chips write
        // into the entry the moment they are tapped, so
        // editing the listed object itself made 戻る
        // （保存しません） powerless: the chip choices had
        // already landed in the entry and were persisted
        // by the next unrelated save (audit 2026-11-28).
        // A copy also stays valid across onResume's reload:
        // saving replaces the listed entry by id.
        editing = e.copy(tags = e.tags.toMutableList())
        mode = "edit"
        render()
    }

    /** Put the edited copy back into the list and save.
     *  A brand-new entry whose fields are all empty is not
     *  added at all. Returns false when nothing was saved
     *  because the new entry was empty. */
    private fun applyEditing(): Boolean {
        val e = editing ?: return false
        if (editingIsNew) {
            if (e.title.isBlank() && e.authors.isBlank() && e.year.isBlank()) {
                Toast.makeText(this, "空の文献は保存しませんでした", Toast.LENGTH_SHORT).show()
                return false
            }
            entries.add(e)
            editingIsNew = false
        } else {
            val idx = entries.indexOfFirst { it.id == e.id }
            if (idx >= 0) entries[idx] = e else entries.add(e)
        }
        notifySave(BiblioStore.save(this, entries))
        return true
    }

    private fun formField(label: String, value: String, hint: String = ""): EditText {
        content.addView(TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(grey)
            setPadding(dp(16), dp(10), dp(16), 0)
        })
        val input = EditText(this).apply {
            setText(value)
            this.hint = hint
            setTextColor(Color.BLACK)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        content.addView(input)
        return input
    }

    private fun renderEdit() {
        val e = editing ?: run {
            mode = "list"
            render()
            return
        }
        content.removeAllViews()
        content.addView(sectionLabel("文献を編集"))
        val typeRow = WrapBar(this)
        for (t in BiblioStore.TYPES) {
            typeRow.addView(chip(BiblioStore.TYPE_NAMES[t] ?: t, e.type == t) {
                e.type = t
                renderEdit()
            })
        }
        content.addView(typeRow)
        val fTitle = formField("タイトル", e.title)
        val fAuthors = formField("著者（複数の場合はそのまま並べる）", e.authors)
        val fYear = formField("年", e.year, "例: 2026")
        val fPublisher = formField("出版社", e.publisher)
        val fJournal = formField("掲載誌・会議名", e.journal)
        val fVolume = formField("巻・号", e.volume)
        val fPages = formField("ページ", e.pages, "例: 45--61")
        val fIsbn = formField("ISBN", e.isbn)
        val fDoi = formField("DOI", e.doi)
        val fUrl = formField("URL", e.url)
        val fTags = formField("タグ（カンマ区切り）", e.tags.joinToString(", "))
        val statusRow = WrapBar(this)
        for (s in BiblioStore.STATUSES) {
            statusRow.addView(chip(s, e.status == s) {
                e.status = s
                renderEdit()
            })
        }
        content.addView(statusRow)
        fun collect() {
            e.title = fTitle.text.toString().trim()
            e.authors = fAuthors.text.toString().trim()
            e.year = fYear.text.toString().trim()
            e.publisher = fPublisher.text.toString().trim()
            e.journal = fJournal.text.toString().trim()
            e.volume = fVolume.text.toString().trim()
            e.pages = fPages.text.toString().trim()
            e.isbn = fIsbn.text.toString().trim()
            e.doi = fDoi.text.toString().trim()
            e.url = fUrl.text.toString().trim()
            e.tags.clear()
            e.tags.addAll(
                fTags.text.toString().split(",", "、")
                    .map { it.trim() }.filter { it.isNotEmpty() }
            )
        }
        content.addView(noteText("引用形式: " + BiblioStore.citation(e).ifEmpty { "（未入力）" }))
        content.addView(plainButton("引用をコピー").apply {
            setOnClickListener {
                collect()
                val text = BiblioStore.citation(e)
                if (text.isEmpty()) {
                    Toast.makeText(this@BiblioActivity, "引用がまだありません", Toast.LENGTH_SHORT).show()
                } else {
                    val cm = getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("引用", text))
                    Toast.makeText(this@BiblioActivity, "引用をコピーしました", Toast.LENGTH_SHORT).show()
                }
            }
        })

        content.addView(plainButton("保存して一覧へ", bold = true).apply {
            setOnClickListener {
                collect()
                applyEditing()
                mode = "list"
                editing = null
                render()
            }
        })
        content.addView(plainButton("読書ノートを開く").apply {
            setOnClickListener {
                collect()
                if (applyEditing()) openNote(e)
            }
        })
        content.addView(plainButton("戻る（保存しません）").apply {
            setOnClickListener {
                // The copy is simply dropped: nothing in
                // the form — fields or chips — has touched
                // the listed entry.
                mode = "list"
                editing = null
                editingIsNew = false
                render()
            }
        })
    }

    private fun openNote(e: BiblioStore.Entry) {
        if (!BiblioStore.noteExists(this, e)) {
            if (!BiblioStore.createNote(this, e)) {
                Toast.makeText(this, "ノートを作成できませんでした", Toast.LENGTH_SHORT).show()
                return
            }
        }
        val intent = Intent(this, EditorActivity::class.java)
        if (BiblioStore.useTree(this)) {
            val uri = BiblioStore.noteUri(this, e)
            if (uri == null) {
                Toast.makeText(this, "ノートが開けませんでした", Toast.LENGTH_SHORT).show()
                return
            }
            intent.putExtra(EditorActivity.EXTRA_URI, uri.toString())
        } else {
            intent.putExtra(EditorActivity.EXTRA_FILE, BiblioStore.noteFile(this, e).absolutePath)
        }
        // Back in the editor returns here, as it does for the
        // diary (the extra existed on the editor side but no
        // caller ever set it; found by code reading 2026-11-28).
        intent.putExtra(EditorActivity.EXTRA_FROM_BIBLIO, true)
        startActivity(intent)
    }


    /** Add imported entries, skipping ones that duplicate
     *  an entry already held (same title, authors and
     *  year): re-importing the same RIS/BibTeX file used
     *  to double the whole list (audit 2026-11-28).
     *  Returns (added, skipped). */
    private fun mergeImported(imported: List<BiblioStore.Entry>): Pair<Int, Int> {
        fun key(e: BiblioStore.Entry): String =
            e.title.trim().lowercase() + "\u0001" +
                e.authors.trim().lowercase() + "\u0001" + e.year.trim()
        val seen = entries.map { key(it) }.toMutableSet()
        var added = 0
        var skipped = 0
        for (e in imported) {
            if (seen.add(key(e))) {
                entries.add(e)
                added++
            } else {
                skipped++
            }
        }
        return added to skipped
    }

    // ---- export / import ----

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        try {
            when (requestCode) {
                REQUEST_EXPORT_MD -> {
                    val sb = StringBuilder("# 書誌リスト\n\n")
                    val sorted = entries.sortedWith(
                        compareBy({ it.authors }, { it.year }, { it.title })
                    )
                    for (e in sorted) {
                        sb.append("- ").append(BiblioStore.citation(e)).append("\n")
                    }
                    // A null stream means nothing was
                    // written: fail honestly instead of
                    // toasting success (the poem exports
                    // were corrected the same way in item
                    // 156; audit 2026-11-29).
                    val stream = contentResolver.openOutputStream(uri)
                        ?: throw java.io.IOException("no output stream")
                    stream.use {
                        it.write(sb.toString().toByteArray(Charsets.UTF_8))
                    }
                    Toast.makeText(this, "書き出しました", Toast.LENGTH_SHORT).show()
                }
                REQUEST_EXPORT_BIB -> {
                    val stream = contentResolver.openOutputStream(uri)
                        ?: throw java.io.IOException("no output stream")
                    stream.use {
                        it.write(BiblioStore.toBibtex(entries).toByteArray(Charsets.UTF_8))
                    }
                    Toast.makeText(this, "書き出しました", Toast.LENGTH_SHORT).show()
                }
                REQUEST_EXPORT_RIS -> {
                    val stream = contentResolver.openOutputStream(uri)
                        ?: throw java.io.IOException("no output stream")
                    stream.use {
                        it.write(BiblioStore.toRis(entries).toByteArray(Charsets.UTF_8))
                    }
                    Toast.makeText(this, "書き出しました", Toast.LENGTH_SHORT).show()
                }
                REQUEST_IMPORT_RIS -> {
                    val text = contentResolver.openInputStream(uri)?.use {
                        Encodings.decode(it.readBytes()).text
                    } ?: ""
                    val (addedCount, skippedCount) = mergeImported(BiblioStore.parseRis(text))
                    if (BiblioStore.save(this, entries)) {
                        Toast.makeText(
                            this,
                            if (skippedCount > 0) {
                                "${addedCount}件を取り込みました（重なる${skippedCount}件は除く）"
                            } else {
                                "${addedCount}件を取り込みました"
                            },
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
                    }
                    render()
                }
                REQUEST_IMPORT_BIB -> {
                    val text = contentResolver.openInputStream(uri)?.use {
                        Encodings.decode(it.readBytes()).text
                    } ?: ""
                    val (addedCount, skippedCount) = mergeImported(BiblioStore.parseBibtex(text))
                    if (BiblioStore.save(this, entries)) {
                        Toast.makeText(
                            this,
                            if (skippedCount > 0) {
                                "${addedCount}件を取り込みました（重なる${skippedCount}件は除く）"
                            } else {
                                "${addedCount}件を取り込みました"
                            },
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
                    }
                    render()
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, "処理できませんでした", Toast.LENGTH_SHORT).show()
        }
    }
}
