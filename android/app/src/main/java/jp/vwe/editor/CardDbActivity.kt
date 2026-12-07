package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Card-type database (Fullfree as the reference, adapted to the
 * SCRIPTORIUM data policy: the canonical form is a CSV file plus
 * a JSON schema). The same records are shown two ways — a list
 * and one-record cards with a form per field — with free field
 * definitions, search, sorting, and CSV import/export.
 */
class CardDbActivity : Activity() {

    private lateinit var content: LinearLayout
    private var scrollView: ScrollView? = null
    private var dbs: MutableList<CardDbStore.DbInfo> = mutableListOf()

    // Open database state
    private var current: CardDbStore.DbInfo? = null
    private var fields: MutableList<CardDbStore.Field> = mutableListOf()
    private var records: MutableList<MutableList<String>> = mutableListOf()
    private var view = "list" // list | card
    private var cardPos = 0   // position within viewIndices
    private var searchQuery = ""
    private var sortField = -1
    private var sortAsc = true
    private var viewIndices: List<Int> = emptyList()

    // Import setup wizard state (item 122).
    private var impActive = false

    /** When set, the wizard configures this existing
     *  database (item 130) instead of importing a
     *  file. */
    private var impTargetId: String? = null
    private var impRaw: String? = null
    private var impDelim = ','
    private var impRows: MutableList<MutableList<String>> = mutableListOf()
    private var impHeader = true
    private var impName = ""
    private var impColNames: MutableList<String> = mutableListOf()
    private var impColTypes: MutableList<String> = mutableListOf()
    private var impNameInput: EditText? = null
    private var impColInputs: MutableList<EditText> = mutableListOf()

    private val grey = Color.rgb(0x77, 0x77, 0x77)
    private val typeNames = mapOf(
        "text" to "テキスト", "number" to "数値", "date" to "日付",
        "choice" to "選択肢", "multiline" to "複数行テキスト",
        "formula" to "計算式", "link" to "リンク", "ref" to "参照"
    )

    // Cache of other databases' contents for link resolution.
    private val targetCache = mutableMapOf<String, Pair<List<CardDbStore.Field>, List<List<String>>>>()

    /** Key-value -> record maps for reference targets, built
     *  once per target load: a linear scan of the target per
     *  reference cell made large linked databases crawl. */
    private val refMapCache = mutableMapOf<String, Map<String, List<String>>>()

    /** Lowercased searchable text per record — display values
     *  AND the raw values behind them — built once per data
     *  change. Rebuilding it on every search keystroke (with
     *  formula parsing per cell) made search on the 93,834-row
     *  dictionary feel frozen, and searching only display values
     *  meant a formula field could never be found by the number
     *  that was typed into it. Invalidated wherever the data is
     *  saved or reloaded. */
    private var searchTextCache: List<String>? = null

    private fun searchableText(): List<String> {
        searchTextCache?.let { return it }
        val built = records.map { record ->
            val sb = StringBuilder()
            for (fi in fields.indices) {
                sb.append(displayValue(record, fi).lowercase()).append('\u0001')
                sb.append(record.getOrElse(fi) { "" }.lowercase()).append('\u0001')
            }
            sb.toString()
        }
        searchTextCache = built
        return built
    }

    private fun targetData(dbId: String): Pair<List<CardDbStore.Field>, List<List<String>>>? {
        targetCache[dbId]?.let { return it }
        if (dbs.none { it.id == dbId }) return null
        val pair = CardDbStore.loadSchema(this, dbId) as List<CardDbStore.Field> to
            CardDbStore.loadRecords(this, dbId) as List<List<String>>
        targetCache[dbId] = pair
        return pair
    }

    private fun loadFieldsOf(dbId: String): List<CardDbStore.Field> =
        CardDbStore.loadSchema(this, dbId)

    private fun dbName(dbId: String): String =
        dbs.firstOrNull { it.id == dbId }?.name ?: dbId

    /** Rows as the user sees them, for export: formula
     *  and reference columns carry their computed /
     *  resolved values. The CSV and plain-JSON exports
     *  used to write the stored rows, in which a formula
     *  column is blank and a reference column is a bare
     *  key — the exported file silently lost what the
     *  screen showed (audit 2026-11-28). The Python
     *  export already materialised values (item 137);
     *  now every export does. */
    private fun exportRows(): List<List<String>> =
        records.map { rec ->
            fields.indices.map { i ->
                val f = fields[i]
                if (f.type == "formula" || f.type == "ref") displayValue(rec, i)
                else rec.getOrElse(i) { "" }
            }
        }

    /** The value shown for a cell: computed for formula fields,
     *  resolved live for reference fields. */
    private fun displayValue(record: List<String>, fieldIndex: Int, depth: Int = 0): String {
        val field = fields[fieldIndex]
        return when (field.type) {
            "formula" -> RecordEvaluator(fields, record) { ri ->
                if (depth < 4) displayValue(record, ri, depth + 1) else ""
            }.displayOf(fieldIndex)
            "ref" -> if (depth < 4) resolveRef(record, field, depth) else ""
            else -> record.getOrElse(fieldIndex) { "" }
        }
    }

    /** One level of jump history: the database a link /
     *  reference jump came from, offered as a way back at
     *  the top of the records screen. */
    private var jumpFrom: CardDbStore.DbInfo? = null

    /** Jump to the record a link (or the link behind a
     *  reference) points at, in card view. Following a
     *  link used to take leaving this database, finding
     *  the target in the list, and searching for the key
     *  by eye (nav audit 2026-11-28: the largest missing
     *  route in the app). */
    private fun jumpToTarget(record: List<String>, fieldIndex: Int) {
        val field = fields[fieldIndex]
        val linkField = if (field.type == "link") {
            field
        } else {
            fields.firstOrNull {
                it.name == field.refLinkField && it.type == "link"
            }
        } ?: return
        val linkIndex = fields.indexOf(linkField)
        val key = record.getOrElse(linkIndex) { "" }
        if (key.isEmpty()) return
        val targetDb = dbs.firstOrNull { it.id == linkField.linkDb } ?: return
        val (tFields, tRecords) = targetData(linkField.linkDb) ?: return
        val keyIndex = keyIndexOf(linkField, tFields)
        if (keyIndex < 0) return
        val targetPos = tRecords.indexOfFirst {
            it.getOrElse(keyIndex) { "" } == key
        }
        if (targetPos < 0) {
            Toast.makeText(this, "リンク先のレコードが見つかりません", Toast.LENGTH_SHORT).show()
            return
        }
        saveAll()
        val from = current
        openDb(targetDb)
        if (current?.id != targetDb.id || fields.isEmpty()) return
        jumpFrom = from
        view = "card"
        cardPos = viewIndices.indexOf(targetPos).coerceAtLeast(0)
        render()
    }

    /** Follow a reference field: this record's link value picks a
     *  record in the linked database; show one of its fields. */
    /** The key column within a link target: by name
     *  when the schema carries the anchor (item 132),
     *  else by the stored index. -1 when the named
     *  field is gone. */
    private fun keyIndexOf(
        linkField: CardDbStore.Field,
        tFields: List<CardDbStore.Field>
    ): Int {
        if (linkField.linkKeyName.isNotEmpty()) {
            return tFields.indexOfFirst { it.name == linkField.linkKeyName }
        }
        return linkField.linkKeyField
    }

    /** The field a ref shows within its target: by
     *  name when anchored, else by index. */
    private fun refIndexOf(
        field: CardDbStore.Field,
        tFields: List<CardDbStore.Field>
    ): Int {
        if (field.refFieldName.isNotEmpty()) {
            return tFields.indexOfFirst { it.name == field.refFieldName }
        }
        return field.refField
    }

    private fun resolveRef(record: List<String>, field: CardDbStore.Field, depth: Int): String {
        val linkIndex = fields.indexOfFirst {
            it.name == field.refLinkField && it.type == "link"
        }
        if (linkIndex < 0) return ""
        val linkField = fields[linkIndex]
        val key = record.getOrElse(linkIndex) { "" }
        if (key.isEmpty()) return ""
        val (tFields, tRecords) = targetData(linkField.linkDb) ?: return ""
        val keyIndex = keyIndexOf(linkField, tFields)
        if (keyIndex < 0) return ""
        val mapKey = linkField.linkDb + "\u0001" + keyIndex
        val byKey = refMapCache.getOrPut(mapKey) {
            val m = HashMap<String, List<String>>()
            for (r in tRecords) {
                val k = r.getOrElse(keyIndex) { "" }
                if (k.isNotEmpty() && !m.containsKey(k)) m[k] = r
            }
            m
        }
        val target = byKey[key] ?: return ""
        val refIndex = refIndexOf(field, tFields)
        val tf = tFields.getOrNull(refIndex) ?: return ""
        return if (tf.type == "formula") {
            RecordEvaluator(tFields, target).displayOf(refIndex)
        } else {
            target.getOrElse(refIndex) { "" }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@CardDbActivity).apply {
                text = "簡易カードDB"
                textSize = 20f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(ModeNav.button(this@CardDbActivity))
            addView(Button(this@CardDbActivity).apply {
                text = "ホーム"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { goHome() }
            })
        })
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            scrollView = this
            addView(content)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        })
        setContentView(root)
        CardDbSamples.ensureInstalled(this)
        dbs = CardDbStore.loadRegistry(this)
        render()
    }

    override fun onPause() {
        super.onPause()
        if (current != null) saveAll()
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

    // ---- shared pieces ----

    /** Choose the linked record from the target database. The
     *  cell stores the chosen record's key-field value (Fullfree's
     *  key link); reference fields then follow it live. */
    private fun pickLinkedRecord(record: MutableList<String>, fi: Int) {
        val field = fields[fi]
        val (tFields, tRecords) = targetData(field.linkDb) ?: run {
            Toast.makeText(this, "リンク先のデータベースが読めません", Toast.LENGTH_SHORT).show()
            return
        }
        if (tRecords.size > 1000) {
            // A picker row per record is unusable past
            // this (item 132); say so instead of
            // building a giant dialog.
            Toast.makeText(
                this,
                "リンク先のレコードが多すぎて選べません（1000件まで）",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val keyIndex = keyIndexOf(field, tFields)
        if (keyIndex < 0) {
            Toast.makeText(this, "リンク先のキー項目が見つかりません", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = mutableListOf("（空欄）")
        for (r in tRecords) {
            val key = r.getOrElse(keyIndex) { "" }
            val sub = if (tFields.size > 1) {
                val si = if (keyIndex == 0) 1 else 0
                r.getOrElse(si) { "" }
            } else ""
            labels.add(if (sub.isEmpty()) key else "$key — $sub")
        }
        AlertDialog.Builder(this)
            .setTitle("${dbName(field.linkDb)} から選ぶ")
            .setItems(labels.toTypedArray()) { _, which ->
                while (record.size < fields.size) record.add("")
                record[fi] = if (which == 0) "" else {
                    tRecords[which - 1].getOrElse(keyIndex) { "" }
                }
                saveAll()
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun sectionLabel(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 15f
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.BLACK)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(16), dp(12), dp(16), dp(12))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(14), 0, dp(6)) }
    }

    private fun plainButton(label: String, bold: Boolean = false): Button = Button(this).apply {
        text = label
        textSize = 16f
        setTextColor(Color.BLACK)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(9), dp(16), dp(9))
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(dp(1), Color.BLACK)
        }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(16), dp(5), dp(16), dp(5)) }
    }

    private fun noteText(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(grey)
        setPadding(dp(16), dp(12), dp(16), dp(12))
    }

    /** True when the database is saved (or there is
     *  nothing open to save). The card screen's 保存 button
     *  used to toast 保存しました unconditionally on top of
     *  this function's own failure toast, so a failed save
     *  announced failure and success together (audit
     *  2026-11-29). */
    private fun saveAll(): Boolean {
        searchTextCache = null
        val db = current ?: return true
        // Never save over a database whose fields
        // failed to load while it still has records
        // (item 126): the records would be rewritten
        // at width zero and lost.
        if (fields.isEmpty() && records.isNotEmpty()) {
            Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
            return false
        }
        val schemaOk = CardDbStore.saveSchema(this, db.id, fields)
        val recordsOk = CardDbStore.saveRecords(this, db.id, fields, records)
        if (!schemaOk || !recordsOk) {
            Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    private fun render() {
        // Keep the scroll position across a rebuild while
        // staying in the same database: switching between
        // list and card view, or coming back from an edit,
        // used to throw the user back to the top of a long
        // list (audit 2026-11-28).
        val y = scrollView?.scrollY ?: 0
        content.removeAllViews()
        if (impActive) renderImportSetup()
        else if (current == null) renderDbList() else renderRecords()
        if (current != null && y > 0) {
            scrollView?.post { scrollView?.scrollTo(0, y) }
        }
    }

    // ---- database list ----

    private fun renderDbList() {
        content.addView(sectionLabel("データベース"))
        if (dbs.isEmpty()) {
            content.addView(noteText("まだデータベースがありません。新規作成するか、CSV / JSONを取り込んでください。"))
        }
        for (db in dbs) {
            content.addView(plainButton(db.name + if (db.format == "json") "（JSON）" else "（CSV）", bold = true).apply {
                setOnClickListener {
                    jumpFrom = null
                    openDb(db)
                }
                setOnLongClickListener {
                    showDbMenu(db)
                    true
                }
            })
        }
        content.addView(sectionLabel("作成・取り込み"))
        content.addView(plainButton("新規作成").apply {
            setOnClickListener { createDb() }
        })
        content.addView(plainButton("CSV / JSONを取り込む").apply {
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    // JSON files are application/json, not text/*:
                    // any narrower type would hide them in the picker.
                    type = "*/*"
                }
                startActivityForResult(intent, REQUEST_IMPORT)
            }
        })
    }

    private fun showDbMenu(db: CardDbStore.DbInfo) {
        AlertDialog.Builder(this)
            .setTitle(db.name)
            .setItems(arrayOf("名前を変更", "形式を変換（CSV ⇔ JSON）", "削除する")) { _, which ->
                if (which == 1) {
                    val target = if (db.format == "json") "csv" else "json"
                    val done = CardDbStore.convertFormat(this, db.id, target)
                    if (done != null) {
                        val idx = dbs.indexOf(db)
                        if (idx >= 0) dbs[idx] = db.copy(format = done)
                        if (current?.id == db.id) current = dbs.getOrNull(idx)
                        Toast.makeText(
                            this,
                            if (done == "json") "JSON形式に変換しました" else "CSV形式に変換しました",
                            Toast.LENGTH_SHORT
                        ).show()
                        render()
                    } else {
                        Toast.makeText(this, "変換できませんでした", Toast.LENGTH_SHORT).show()
                    }
                } else if (which == 0) {
                    val input = EditText(this).apply {
                        setText(db.name)
                        setTextColor(Color.BLACK)
                        isSingleLine = true

                    }
                    AlertDialog.Builder(this)
                        .setTitle("名前を変更")
                        .setView(input)
                        .setPositiveButton("変更") { _, _ ->
                            val name = input.text.toString().trim()
                            if (name.isNotEmpty()) {
                                val idx = dbs.indexOf(db)
                                if (idx >= 0) dbs[idx] = db.copy(name = name)
                                CardDbStore.saveRegistry(this, dbs)
                                render()
                            }
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                } else {
                    AlertDialog.Builder(this)
                        .setMessage("「${db.name}」とそのレコードをすべて削除しますか？")
                        .setPositiveButton("削除する") { _, _ ->
                            CardDbStore.deleteDb(this, db.id)
                            dbs.remove(db)
                            CardDbStore.saveRegistry(this, dbs)
                            render()
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun createDb() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val input = EditText(this).apply {
            hint = "データベースの名前"
            setTextColor(Color.BLACK)
            isSingleLine = true

        }
        layout.addView(input)
        val jsonBox = android.widget.CheckBox(this).apply {
            text = "JSON形式で保存する（既定はCSV）"
            setTextColor(Color.BLACK)
        }
        layout.addView(jsonBox)
        AlertDialog.Builder(this)
            .setTitle("新規作成")
            .setView(layout)
            .setPositiveButton("作成") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                val db = CardDbStore.DbInfo(
                    CardDbStore.newId(), name,
                    if (jsonBox.isChecked) "json" else "csv"
                )
                dbs.add(db)
                CardDbStore.saveRegistry(this, dbs)
                openDb(db)
                // Start by defining the fields.
                addField()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun openDb(db: CardDbStore.DbInfo) {
        targetCache.clear()
        refMapCache.clear()
        searchTextCache = null
        current = db
        // Whether the schema file itself is missing
        // must be judged before loadSchema's self-heal
        // fills it in (item 132): the setup wizard
        // (item 130) is the intended path in that
        // case, with the heal as the fallback when
        // the wizard is cancelled.
        val rawSchema = CardDbStore.schemaFromFile(this, db.id)
        fields = CardDbStore.loadSchema(this, db.id)
        records = CardDbStore.loadRecords(this, db.id)
        // A database whose records exist but whose
        // field definitions are not on file goes to
        // the setup wizard (item 130): the names are
        // seeded from the records file itself and the
        // types guessed from the values, and the user
        // confirms them there — not silently invented,
        // and not an unusable "no fields" screen.
        if (rawSchema.isEmpty() && records.isNotEmpty() &&
            (records.maxOfOrNull { it.size } ?: 0) > 0
        ) {
            startDbSetup(db)
            return
        }
        // Normalise record widths to the schema.
        for (r in records) {
            while (r.size < fields.size) r.add("")
            while (r.size > fields.size) r.removeAt(r.size - 1)
        }
        view = "list"
        cardPos = 0
        searchQuery = ""
        sortField = -1
        rebuildView()
        render()
    }

    // ---- records ----

    private fun rebuildView() {
        val q = searchQuery.lowercase()
        val texts = if (q.isEmpty()) null else searchableText()
        var idx = records.indices.filter { i ->
            q.isEmpty() || texts!![i].contains(q)
        }
        if (sortField in fields.indices) {
            val numeric = fields[sortField].type == "number" || fields[sortField].type == "formula"
            val keyOf = HashMap<Int, String>()
            for (i in idx) keyOf[i] = displayValue(records[i], sortField)
            idx = idx.sortedWith { a, b ->
                val va = keyOf[a] ?: ""
                val vb = keyOf[b] ?: ""
                val cmp = if (numeric) {
                    val na = va.toDoubleOrNull()
                    val nb = vb.toDoubleOrNull()
                    when {
                        na != null && nb != null -> na.compareTo(nb)
                        na != null -> -1
                        nb != null -> 1
                        else -> va.compareTo(vb)
                    }
                } else {
                    va.compareTo(vb)
                }
                if (sortAsc) cmp else -cmp
            }
        }
        viewIndices = idx
        if (cardPos >= viewIndices.size) cardPos = maxOf(0, viewIndices.size - 1)
    }

    private fun renderRecords() {
        val db = current ?: return
        val from = jumpFrom
        if (from != null && from.id != db.id) {
            content.addView(plainButton("← ${from.name}に戻る").apply {
                setOnClickListener {
                    saveAll()
                    jumpFrom = null
                    openDb(from)
                }
            })
        }
        content.addView(plainButton("← DB一覧（${db.name}）").apply {
            setOnClickListener {
                saveAll()
                jumpFrom = null
                current = null
                render()
            }
        })
        // Toolbar
        content.addView(WrapBar(this).apply {
            setPadding(dp(12), dp(4), dp(12), dp(4))
            for ((id, label) in listOf("list" to "一覧", "card" to "カード", "fields" to "項目", "sort" to "並べ替え", "export" to "書出")) {
                addView(Button(this@CardDbActivity).apply {
                    text = label
                    textSize = 14f
                    setTextColor(if ((id == view)) Color.WHITE else Color.BLACK)
                    background = GradientDrawable().apply {
                        setColor(if (id == view) Color.BLACK else Color.WHITE)
                        setStroke(dp(1), Color.BLACK)
                    }
                    minWidth = 0
                    minimumWidth = 0
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { setMargins(dp(2), 0, dp(2), 0) }
                    setOnClickListener {
                        when (id) {
                            "list", "card" -> {
                                saveAll()
                                view = id
                                render()
                            }
                            "fields" -> showFieldsMenu()
                            "sort" -> showSortMenu()
                            "export" -> exportCsv()
                        }
                    }
                })
            }
        })
        // Search. One line: Enter confirms the search
        // and closes the keyboard instead of inserting
        // a newline (item 128; typing still filters
        // live).
        val search = EditText(this).apply {
            hint = "検索（全項目）"
            textSize = 15f
            setTextColor(Color.BLACK)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(16), dp(12), dp(16), dp(12))
            minHeight = dp(48)
            setText(searchQuery)
            setSelection(searchQuery.length)
        }
        search.setOnEditorActionListener { _, actionId, event ->
            val enter = actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event != null &&
                    event.keyCode == KeyEvent.KEYCODE_ENTER &&
                    event.action == KeyEvent.ACTION_DOWN)
            if (enter) {
                searchQuery = search.text.toString()
                rebuildView()
                renderRecordBodyOnly()
                getSystemService(InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(search.windowToken, 0)
                search.clearFocus()
                true
            } else {
                false
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString() ?: ""
                rebuildView()
                renderRecordBodyOnly()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        content.addView(search.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(16), dp(4), dp(16), dp(4)) }
        })
        bodyContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(bodyContainer)
        renderRecordBodyOnly()
    }

    private lateinit var bodyContainer: LinearLayout

    private fun renderRecordBodyOnly() {
        if (!::bodyContainer.isInitialized) return
        bodyContainer.removeAllViews()
        if (fields.isEmpty()) {
            bodyContainer.addView(
                if (records.isNotEmpty()) {
                    noteText("項目の定義を読み込めませんでした（データは ${records.size} 件あります）。")
                } else {
                    noteText("項目がまだありません。「項目」から追加してください。")
                }
            )
            return
        }
        if (view == "list") renderListBody() else renderCardBody()
    }

    private fun renderListBody() {
        bodyContainer.addView(noteText("${viewIndices.size}件 / 全${records.size}件"))
        // Only the head of the matches is drawn (item
        // 120): building a row per record made a large
        // database impossible to open at all.
        val shownIndices = viewIndices.take(LIST_LIMIT)
        shownIndices.forEachIndexed { pos, ri ->
            val r = records[ri]
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(8))
            }
            row.addView(TextView(this).apply {
                text = displayValue(r, 0).ifEmpty { "（無題）" }
                textSize = 17f
                setTextColor(Color.BLACK)
            })
            if (fields.size > 1) {
                row.addView(TextView(this).apply {
                    text = "${fields[1].name}: ${displayValue(r, 1)}"
                    textSize = 14f
                    setTextColor(grey)
                })
            }
            row.setOnClickListener {
                cardPos = pos
                view = "card"
                render()
            }
            bodyContainer.addView(row)
        }
        if (viewIndices.size > shownIndices.size) {
            bodyContainer.addView(
                noteText("先頭${shownIndices.size}件を表示しています。検索で絞ってください。")
            )
        }
        bodyContainer.addView(plainButton("レコード追加", bold = true).apply {
            setOnClickListener { addRecord() }
        })
    }

    private fun renderCardBody() {
        if (viewIndices.isEmpty()) {
            bodyContainer.addView(noteText("表示できるレコードがありません。"))
            bodyContainer.addView(plainButton("レコード追加", bold = true).apply {
                setOnClickListener { addRecord() }
            })
            return
        }
        val ri = viewIndices[cardPos]
        val record = records[ri]
        // Position + navigation
        bodyContainer.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Button(this@CardDbActivity).apply {
                text = "前へ"
                setTextColor(Color.BLACK)
                background = null
                isEnabled = cardPos > 0
                setOnClickListener {
                    saveAll()
                    cardPos--
                    render()
                }
            })
            addView(TextView(this@CardDbActivity).apply {
                text = "${cardPos + 1} / ${viewIndices.size}"
                textSize = 16f
                setTextColor(Color.BLACK)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@CardDbActivity).apply {
                text = "次へ"
                setTextColor(Color.BLACK)
                background = null
                isEnabled = cardPos < viewIndices.size - 1
                setOnClickListener {
                    saveAll()
                    cardPos++
                    render()
                }
            })
        })
        // Form
        fields.forEachIndexed { fi, field ->
            bodyContainer.addView(TextView(this).apply {
                text = "${field.name}（${typeNames[field.type] ?: field.type}）"
                textSize = 14f
                setTextColor(grey)
                setPadding(dp(16), dp(10), dp(16), 0)
            })
            when (field.type) {
                "link" -> {
                    val current = record.getOrElse(fi) { "" }
                    bodyContainer.addView(plainButton(
                        if (current.isEmpty()) "（未選択）選ぶ" else "$current（変更）"
                    ).apply {
                        setOnClickListener { pickLinkedRecord(record, fi) }
                    })
                    bodyContainer.addView(noteText("リンク先: ${dbName(field.linkDb)}"))
                    if (current.isNotEmpty()) {
                        bodyContainer.addView(plainButton("リンク先のレコードを開く").apply {
                            setOnClickListener { jumpToTarget(record, fi) }
                        })
                    }
                }
                "ref" -> {
                    bodyContainer.addView(TextView(this).apply {
                        text = displayValue(record, fi).ifEmpty { "（参照なし）" }
                        textSize = 17f
                        setTextColor(Color.BLACK)
                        setPadding(dp(16), dp(4), dp(16), dp(8))
                    })
                    bodyContainer.addView(noteText("参照: ${field.refLinkField} のリンク先の値"))
                    val refLinkIndex = fields.indexOfFirst {
                        it.name == field.refLinkField && it.type == "link"
                    }
                    if (refLinkIndex >= 0 &&
                        record.getOrElse(refLinkIndex) { "" }.isNotEmpty()
                    ) {
                        bodyContainer.addView(plainButton("参照先のレコードを開く").apply {
                            setOnClickListener { jumpToTarget(record, fi) }
                        })
                    }
                }
                "formula" -> {
                    bodyContainer.addView(TextView(this).apply {
                        text = displayValue(record, fi).ifEmpty { "（計算結果なし）" }
                        textSize = 17f
                        setTextColor(Color.BLACK)
                        setPadding(dp(16), dp(4), dp(16), dp(8))
                    })
                    bodyContainer.addView(noteText("計算式: ${field.formula}"))
                }
                "choice" -> {
                    bodyContainer.addView(plainButton(record[fi].ifEmpty { "（選択）" }).apply {
                        setOnClickListener {
                            val options = (listOf("") + field.options).toTypedArray()
                            AlertDialog.Builder(this@CardDbActivity)
                                .setTitle(field.name)
                                .setItems(options.map { it.ifEmpty { "（空欄）" } }.toTypedArray()) { _, w ->
                                    record[fi] = options[w]
                                    render()
                                }
                                .setNegativeButton("やめる", null)
                                .show()
                        }
                    })
                }
                else -> {
                    val input = EditText(this).apply {
                        setText(record[fi])
                        textSize = 17f
                        setTextColor(Color.BLACK)
                        inputType = when (field.type) {
                            "number" -> InputType.TYPE_CLASS_NUMBER or
                                InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
                            "multiline" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                            else -> InputType.TYPE_CLASS_TEXT
                        }
                        if (field.type == "date") hint = "yyyy-MM-dd"
                        if (field.type == "multiline") {
                            minLines = 3
                            gravity = Gravity.TOP
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { setMargins(dp(16), dp(2), dp(16), dp(2)) }
                    }
                    input.addTextChangedListener(object : TextWatcher {
                        override fun afterTextChanged(s: Editable?) {
                            record[fi] = s?.toString() ?: ""
                            searchTextCache = null
                        }
                        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    })
                    bodyContainer.addView(input)
                }
            }
        }
        // Actions
        bodyContainer.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(10), dp(12), dp(6))
            addView(Button(this@CardDbActivity).apply {
                text = "保存"
                setTextColor(Color.BLACK)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(4), 0, dp(4), 0) }
                setOnClickListener {
                    if (saveAll()) {
                        Toast.makeText(this@CardDbActivity, "保存しました", Toast.LENGTH_SHORT).show()
                    }
                }
            })
            addView(Button(this@CardDbActivity).apply {
                text = "新規"
                setTextColor(Color.BLACK)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(4), 0, dp(4), 0) }
                setOnClickListener { addRecord() }
            })
            addView(Button(this@CardDbActivity).apply {
                text = "削除"
                setTextColor(Color.BLACK)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(4), 0, dp(4), 0) }
                setOnClickListener {
                    AlertDialog.Builder(this@CardDbActivity)
                        .setMessage("このレコードを削除しますか？")
                        .setPositiveButton("削除する") { _, _ ->
                            records.removeAt(ri)
                            saveAll()
                            rebuildView()
                            render()
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                }
            })
        })
    }

    private fun addRecord() {
        val record = MutableList(fields.size) { "" }
        records.add(record)
        saveAll()
        searchQuery = ""
        rebuildView()
        cardPos = viewIndices.indexOf(records.size - 1).let { if (it < 0) viewIndices.size - 1 else it }
        view = "card"
        render()
    }

    /** Rename a field and keep every name-based
     *  reference pointing at it (items 131/132):
     *  formulas and ref anchors in this database,
     *  and link/ref anchors in other databases whose
     *  link chain ends here. Index anchors are
     *  re-synced, and index-only anchors pointing
     *  here gain their name anchor (backfill). */
    private fun renameField(field: CardDbStore.Field, newName: String) {
        // Other databases' schemas are rewritten below; cached
        // target data and reference maps must not survive it.
        targetCache.clear()
        refMapCache.clear()
        searchTextCache = null
        val oldName = field.name
        val myId = current?.id
        field.name = newName
        for (f in fields) {
            if (f.type == "formula" && f.formula.contains("[$oldName]")) {
                f.formula = f.formula.replace("[$oldName]", "[$newName]")
            }
            if (f.type == "ref" && f.refLinkField == oldName) {
                f.refLinkField = newName
            }
        }
        if (myId == null) return
        for (other in dbs) {
            if (other.id == myId) continue
            val oFields = CardDbStore.loadSchema(this, other.id)
            var changed = false
            for (lf in oFields) {
                if (lf.type == "link" && lf.linkDb == myId) {
                    if (lf.linkKeyName == oldName) {
                        lf.linkKeyName = newName
                        lf.linkKeyField =
                            fields.indexOfFirst { it.name == newName }
                        changed = true
                    } else if (lf.linkKeyName.isEmpty()) {
                        val nm = fields.getOrNull(lf.linkKeyField)?.name
                        if (nm != null) {
                            lf.linkKeyName = nm
                            changed = true
                        }
                    }
                }
                if (lf.type == "ref") {
                    val link = oFields.firstOrNull {
                        it.name == lf.refLinkField && it.type == "link"
                    }
                    if (link != null && link.linkDb == myId) {
                        if (lf.refFieldName == oldName) {
                            lf.refFieldName = newName
                            lf.refField =
                                fields.indexOfFirst { it.name == newName }
                            changed = true
                        } else if (lf.refFieldName.isEmpty()) {
                            val nm = fields.getOrNull(lf.refField)?.name
                            if (nm != null) {
                                lf.refFieldName = nm
                                changed = true
                            }
                        }
                    }
                }
            }
            if (changed) CardDbStore.saveSchema(this, other.id, oFields)
        }
    }

    private fun remapSortOnSwap(a: Int, b: Int) {
        sortField = when (sortField) {
            a -> b
            b -> a
            else -> sortField
        }
    }

    private fun remapSortOnDelete(index: Int) {
        if (sortField == index) sortField = -1
        else if (sortField > index) sortField--
    }

    // ---- fields editor ----

    private fun showFieldsMenu() {
        val labels = fields.map { "${it.name}（${typeNames[it.type] ?: it.type}）" } + "項目を追加"
        AlertDialog.Builder(this)
            .setTitle("項目")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == fields.size) addField() else showFieldActions(which)
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun showFieldActions(index: Int) {
        val field = fields[index]
        val actions = if (field.type == "formula") {
            arrayOf("名前を変更", "計算式を編集", "上へ移動", "下へ移動", "削除する")
        } else {
            arrayOf("名前を変更", "上へ移動", "下へ移動", "削除する")
        }
        AlertDialog.Builder(this)
            .setTitle(field.name)
            .setItems(actions) { _, rawWhich ->
                val which = if (field.type == "formula" && rawWhich >= 2) rawWhich + 9 else rawWhich
                when (which) {
                    1 -> if (field.type == "formula") {
                        val input = EditText(this).apply {
                            setText(field.formula)
                            setTextColor(Color.BLACK)
                            minLines = 2
                        }
                        AlertDialog.Builder(this)
                            .setTitle("計算式を編集")
                            .setView(input)
                            .setPositiveButton("保存") { _, _ ->
                                field.formula = input.text.toString().trim()
                                saveAll()
                                render()
                            }
                            .setNegativeButton("やめる", null)
                            .show()
                    } else if (index > 0) {
                        fields.add(index - 1, fields.removeAt(index))
                        for (r in records) r.add(index - 1, r.removeAt(index))
                        remapSortOnSwap(index, index - 1)
                        saveAll()
                        render()
                    }
                    11 -> if (index > 0) {
                        fields.add(index - 1, fields.removeAt(index))
                        for (r in records) r.add(index - 1, r.removeAt(index))
                        remapSortOnSwap(index, index - 1)
                        saveAll()
                        render()
                    }
                    12 -> if (index < fields.size - 1) {
                        fields.add(index + 1, fields.removeAt(index))
                        for (r in records) r.add(index + 1, r.removeAt(index))
                        remapSortOnSwap(index, index + 1)
                        saveAll()
                        render()
                    }
                    13 -> {
                        AlertDialog.Builder(this)
                            .setMessage("項目「${field.name}」と、その列のデータをすべて削除しますか？")
                            .setPositiveButton("削除する") { _, _ ->
                                fields.removeAt(index)
                                for (r in records) if (index < r.size) r.removeAt(index)
                                remapSortOnDelete(index)
                                saveAll()
                                rebuildView()
                                render()
                            }
                            .setNegativeButton("やめる", null)
                            .show()
                    }
                    0 -> {
                        val input = EditText(this).apply {
                            setText(field.name)
                            setTextColor(Color.BLACK)
                            isSingleLine = true

                        }
                        AlertDialog.Builder(this)
                            .setTitle("名前を変更")
                            .setView(input)
                            .setPositiveButton("変更") { _, _ ->
                                val name = input.text.toString().trim()
                                if (name.isNotEmpty() && name != field.name) {
                                    if (fields.any { it !== field && it.name == name }) {
                                        Toast.makeText(
                                            this@CardDbActivity,
                                            "同じ名前の項目があります",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    } else {
                                        renameField(field, name)
                                        saveAll()
                                        render()
                                    }
                                }
                            }
                            .setNegativeButton("やめる", null)
                            .show()
                    }
                    2 -> if (index < fields.size - 1) {
                        fields.add(index + 1, fields.removeAt(index))
                        for (r in records) r.add(index + 1, r.removeAt(index))
                        remapSortOnSwap(index, index + 1)
                        saveAll()
                        render()
                    }
                    3 -> {
                        AlertDialog.Builder(this)
                            .setMessage("項目「${field.name}」と、その列のデータをすべて削除しますか？")
                            .setPositiveButton("削除する") { _, _ ->
                                fields.removeAt(index)
                                for (r in records) if (index < r.size) r.removeAt(index)
                                remapSortOnDelete(index)
                                saveAll()
                                rebuildView()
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

    private fun addField() {
        val input = EditText(this).apply {
            hint = "項目名"
            setTextColor(Color.BLACK)
            isSingleLine = true

        }
        AlertDialog.Builder(this)
            .setTitle("項目を追加")
            .setView(input)
            .setPositiveButton("次へ") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                if (fields.any { it.name == name }) {
                    Toast.makeText(
                        this@CardDbActivity,
                        "同じ名前の項目があります",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setPositiveButton
                }
                val types = listOf("text", "number", "date", "choice", "multiline", "formula", "link", "ref")
                AlertDialog.Builder(this)
                    .setTitle("「$name」の種類")
                    .setItems(types.map { typeNames[it] }.toTypedArray()) { _, w ->
                        val type = types[w]
                        if (type == "link") {
                            val others = dbs.filter { it.id != current?.id }
                            if (others.isEmpty()) {
                                Toast.makeText(this@CardDbActivity, "リンク先になるデータベースが他にありません", Toast.LENGTH_LONG).show()
                            } else {
                                AlertDialog.Builder(this@CardDbActivity)
                                    .setTitle("リンク先のデータベース")
                                    .setItems(others.map { it.name }.toTypedArray()) { _, di ->
                                        val target = others[di]
                                        val loaded = loadFieldsOf(target.id)
                                        if (loaded.isEmpty()) {
                                            Toast.makeText(this@CardDbActivity, "リンク先に項目がありません", Toast.LENGTH_LONG).show()
                                        } else {
                                            AlertDialog.Builder(this@CardDbActivity)
                                                .setTitle("キーにする項目（${target.name}）")
                                                .setItems(loaded.map { it.name }.toTypedArray()) { _, ki ->
                                                    finishAddField(
                                                        CardDbStore.Field(
                                                            name, "link", mutableListOf(), "",
                                                            target.id, ki,
                                                            linkKeyName = loaded[ki].name
                                                        )
                                                    )
                                                }
                                                .setNegativeButton("やめる", null)
                                                .show()
                                        }
                                    }
                                    .setNegativeButton("やめる", null)
                                    .show()
                            }
                        } else if (type == "ref") {
                            val linkFields = fields.filter { it.type == "link" }
                            if (linkFields.isEmpty()) {
                                Toast.makeText(this@CardDbActivity, "先にリンク項目を作ってください", Toast.LENGTH_LONG).show()
                            } else {
                                AlertDialog.Builder(this@CardDbActivity)
                                    .setTitle("どのリンクをたどるか")
                                    .setItems(linkFields.map { it.name }.toTypedArray()) { _, li ->
                                        val linkField = linkFields[li]
                                        val loaded = loadFieldsOf(linkField.linkDb)
                                        if (loaded.isEmpty()) {
                                            Toast.makeText(this@CardDbActivity, "リンク先に項目がありません", Toast.LENGTH_LONG).show()
                                        } else {
                                            AlertDialog.Builder(this@CardDbActivity)
                                                .setTitle("表示する項目（${dbName(linkField.linkDb)}）")
                                                .setItems(loaded.map { it.name }.toTypedArray()) { _, ri ->
                                                    finishAddField(
                                                        CardDbStore.Field(
                                                            name, "ref", mutableListOf(), "",
                                                            "", 0, linkField.name, ri,
                                                            refFieldName = loaded[ri].name
                                                        )
                                                    )
                                                }
                                                .setNegativeButton("やめる", null)
                                                .show()
                                        }
                                    }
                                    .setNegativeButton("やめる", null)
                                    .show()
                            }
                        } else if (type == "formula") {
                            val formulaInput = EditText(this).apply {
                                hint = "例: [単価]*[数量]、SUM([a],[b])、IF([x]>0,…)"
                                setTextColor(Color.BLACK)
                                minLines = 2
                            }
                            AlertDialog.Builder(this)
                                .setTitle("計算式（項目は [名前] で参照）")
                                .setView(formulaInput)
                                .setPositiveButton("追加") { _, _ ->
                                    val f = formulaInput.text.toString().trim()
                                    if (f.isNotEmpty()) {
                                        finishAddField(CardDbStore.Field(name, type, mutableListOf(), f))
                                    }
                                }
                                .setNegativeButton("やめる", null)
                                .show()
                        } else if (type == "choice") {
                            val optInput = EditText(this).apply {
                                hint = "選択肢（カンマ区切り）"
                                setTextColor(Color.BLACK)
                                isSingleLine = true

                            }
                            AlertDialog.Builder(this)
                                .setTitle("選択肢")
                                .setView(optInput)
                                .setPositiveButton("追加") { _, _ ->
                                    val options = optInput.text.toString()
                                        .split(",", "、").map { it.trim() }
                                        .filter { it.isNotEmpty() }.toMutableList()
                                    finishAddField(CardDbStore.Field(name, type, options))
                                }
                                .setNegativeButton("やめる", null)
                                .show()
                        } else {
                            finishAddField(CardDbStore.Field(name, type))
                        }
                    }
                    .setNegativeButton("やめる", null)
                    .show()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun finishAddField(field: CardDbStore.Field) {
        fields.add(field)
        for (r in records) r.add("")
        saveAll()
        rebuildView()
        render()
    }

    // ---- sort / export / import ----

    private fun showSortMenu() {
        if (fields.isEmpty()) return
        val labels = listOf("並べ替えなし") + fields.map { it.name }
        AlertDialog.Builder(this)
            .setTitle("並べ替えの項目")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == 0) {
                    sortField = -1
                    rebuildView()
                    render()
                } else {
                    val fi = which - 1
                    AlertDialog.Builder(this)
                        .setTitle(fields[fi].name)
                        .setItems(arrayOf("昇順", "降順")) { _, w ->
                            sortField = fi
                            sortAsc = w == 0
                            rebuildView()
                            render()
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun exportCsv() {
        val db = current ?: return
        val shape = db.shape
        val items = if (shape == "records") {
            arrayOf("CSV", "JSON", "Python用JSON（計算・参照を実体化）")
        } else {
            arrayOf("JSON（元の形）", "CSV", "JSON（表のまま）")
        }
        AlertDialog.Builder(this)
            .setTitle("書き出しの形式")
            .setItems(items) { _, which ->
                pendingExport = db
                pendingExportText = null
                pendingExportFormat = if (shape == "records") {
                    when (which) {
                        0 -> "csv"
                        1 -> "json"
                        else -> "python"
                    }
                } else {
                    when (which) {
                        0 -> "object"
                        1 -> "csv"
                        else -> "json"
                    }
                }
                if (pendingExportFormat == "python") {
                    pendingExportText = buildPythonJson()
                } else if (pendingExportFormat == "object") {
                    pendingExportText =
                        CardDbStore.buildObjectJson(fields, records, shape)
                }
                val isCsv = pendingExportFormat == "csv"
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = if (isCsv) "text/csv" else "application/json"
                    putExtra(
                        Intent.EXTRA_TITLE,
                        "${db.name}." + if (isCsv) "csv" else "json"
                    )
                }
                startActivityForResult(intent, REQUEST_EXPORT)
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private var pendingExportText: String? = null

    /** The Python-facing export (item 137): every
     *  cell at its displayed value \u2014 formulas
     *  computed, references resolved \u2014 with
     *  number and formula cells as JSON numbers
     *  when they parse, so Python reads values,
     *  not formulas. */
    private fun buildPythonJson(): String {
        val arr = org.json.JSONArray()
        for (record in records) {
            val o = org.json.JSONObject()
            for (i in fields.indices) {
                val shown = displayValue(record, i)
                val key = CardDbStore.keyFor(fields, i)
                val num = if (fields[i].type == "number" ||
                    fields[i].type == "formula"
                ) {
                    shown.toLongOrNull() ?: shown.toDoubleOrNull()
                } else {
                    null
                }
                if (num != null) o.put(key, num) else o.put(key, shown)
            }
            arr.put(o)
        }
        return arr.toString(2)
    }

    private var pendingExportFormat: String = "csv"

    // ---- import setup wizard (item 122) ----
    //
    // A file from another database often has no field
    // names (a headerless CSV, a JSON array of arrays).
    // Instead of guessing, the import stops at a setup
    // screen — the text-import wizard Excel has — where
    // the name, the delimiter, the header switch, and
    // each column's name and type are confirmed against
    // samples of the actual values. Types are guessed
    // from the values; a date column normalises
    // 2026/11/27 to 2026-11-27, and a choice column
    // takes its options from the values present.

    private fun impWidth(): Int =
        minOf(impRows.maxOfOrNull { it.size } ?: 0, 100)

    private fun impDataRows(): List<List<String>> {
        val w = impWidth()
        val src = when {
            impTargetId != null -> impRows
            impHeader -> impRows.drop(1)
            else -> impRows
        }
        return src.map { r -> (0 until w).map { i -> r.getOrElse(i) { "" } } }
    }

    private fun guessImpType(col: Int, data: List<List<String>>): String {
        val values = data.mapNotNull {
            it.getOrElse(col) { "" }.trim().ifEmpty { null }
        }.take(100)
        if (values.isEmpty()) return "text"
        val numRe = Regex("^-?\\d+(\\.\\d+)?$")
        val dateRe = Regex("^\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}$")
        if (values.all { numRe.matches(it) }) return "number"
        if (values.all { dateRe.matches(it) }) return "date"
        return "text"
    }

    private fun sniffImpDelimiter(text: String): Char {
        val line = text.lineSequence().firstOrNull { it.isNotBlank() } ?: return ','
        val tabs = line.count { it == '\t' }
        val semis = line.count { it == ';' }
        val commas = line.count { it == ',' }
        return when {
            tabs > 0 && tabs >= commas && tabs >= semis -> '\t'
            semis > commas -> ';'
            else -> ','
        }
    }

    private fun startImportWizard(
        name: String,
        rows: List<List<String>>,
        raw: String?,
        delim: Char
    ) {
        impName = name
        impRaw = raw
        impDelim = delim
        impRows = if (raw != null) {
            Csv.parse(raw, delim).map { it.toMutableList() }.toMutableList()
        } else {
            rows.map { it.toMutableList() }.toMutableList()
        }
        impTargetId = null
        impHeader = true
        resetImpColumns()
        impActive = true
        render()
    }

    /** Open the setup wizard on a database that has
     *  records but no field definitions (item 130). */
    private fun startDbSetup(db: CardDbStore.DbInfo) {
        impTargetId = db.id
        impName = db.name
        impRaw = null
        impRows = records.map { it.toMutableList() }.toMutableList()
        impHeader = false
        val w = impWidth()
        val recovered = CardDbStore.recoverSchema(this, db.id)
        val data = impDataRows()
        impColNames = (0 until w).map { i ->
            recovered.getOrNull(i)?.name?.ifEmpty { null }
                ?: "項目${i + 1}"
        }.toMutableList()
        impColTypes = (0 until w).map { i ->
            guessImpType(i, data)
        }.toMutableList()
        impActive = true
        render()
    }

    /** (Re)derive column names and guessed types from
     *  the current header switch. */
    private fun resetImpColumns() {
        val w = impWidth()
        val data = impDataRows()
        impColNames = (0 until w).map { i ->
            val head = if (impHeader) {
                impRows.firstOrNull()?.getOrElse(i) { "" }?.trim() ?: ""
            } else {
                ""
            }
            head.ifEmpty { "項目${i + 1}" }
        }.toMutableList()
        impColTypes = (0 until w).map { i -> guessImpType(i, data) }.toMutableList()
    }

    private fun syncImpName() {
        impNameInput?.text?.toString()?.trim()
            ?.ifEmpty { null }?.let { impName = it }
    }

    private fun renderImportSetup() {
        content.addView(sectionLabel(
            if (impTargetId != null) "項目の設定" else "取り込み設定"
        ))
        content.addView(noteText(
            if (impTargetId != null) {
                "このデータベースには項目が設定されていません。項目名と属性を設定してください。"
            } else {
                "項目名と属性を確かめてから取り込みます。"
            }
        ))
        // The wizard handles at most 100 columns and used
        // to drop the rest without a word (audit
        // 2026-11-28).
        val widest = impRows.maxOfOrNull { it.size } ?: 0
        if (widest > 100) {
            content.addView(noteText(
                "列が${widest}列あります。取り込めるのは100列までで、101列目以降は入りません。"
            ))
        }
        content.addView(TextView(this).apply {
            text = "データベース名"
            textSize = 14f
            setTextColor(grey)
            setPadding(dp(16), dp(10), dp(16), 0)
        })
        impNameInput = EditText(this).apply {
            setText(impName)
            setTextColor(Color.BLACK)
            isSingleLine = true
            minHeight = dp(48)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        content.addView(impNameInput)
        if (impRaw != null) {
            val delimName = when (impDelim) {
                '\t' -> "タブ"
                ';' -> "セミコロン"
                else -> "カンマ"
            }
            content.addView(plainButton("区切り文字：$delimName").apply {
                setOnClickListener { chooseImpDelimiter() }
            })
        }
        if (impTargetId == null) content.addView(CheckBox(this).apply {
            text = "1行目を項目名にする"
            textSize = 15f
            setTextColor(Color.BLACK)
            isChecked = impHeader
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setOnCheckedChangeListener { _, checked ->
                if (checked != impHeader) {
                    syncImpName()
                    impHeader = checked
                    resetImpColumns()
                    render()
                }
            }
        })
        val data = impDataRows()
        content.addView(noteText("データ ${data.size}件・${impWidth()}列（先頭3件の見本）"))
        for (r in data.take(3)) {
            content.addView(noteText(r.joinToString(" ｜ ") { it.take(24) }))
        }
        impColInputs = mutableListOf()
        for (i in 0 until impWidth()) {
            val samples = data.mapNotNull {
                it.getOrElse(i) { "" }.ifEmpty { null }
            }.take(3).joinToString("、") {
                if (it.length > 20) it.take(20) + "…" else it
            }
            content.addView(TextView(this).apply {
                text = "列${i + 1}" + if (samples.isNotEmpty()) "　例：$samples" else ""
                textSize = 13f
                setTextColor(grey)
                setPadding(dp(16), dp(12), dp(16), 0)
            })
            val nameInput = EditText(this).apply {
                setText(impColNames.getOrElse(i) { "項目${i + 1}" })
                setTextColor(Color.BLACK)
                isSingleLine = true
                minHeight = dp(48)
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }
            impColInputs.add(nameInput)
            content.addView(nameInput)
            val typeBtn = plainButton(
                "属性：" + (typeNames[impColTypes.getOrElse(i) { "text" }] ?: "テキスト")
            )
            typeBtn.setOnClickListener { chooseImpType(i, typeBtn) }
            content.addView(typeBtn)
        }
        if (impTargetId != null) {
            content.addView(plainButton("この内容で設定する", bold = true).apply {
                setOnClickListener { applyDbSetup() }
            })
            content.addView(plainButton("やめる").apply {
                setOnClickListener {
                    impTargetId = null
                    impActive = false
                    impRows = mutableListOf()
                    current = null
                    render()
                }
            })
        } else {
            content.addView(plainButton("この内容で取り込む", bold = true).apply {
                setOnClickListener { applyImportWizard() }
            })
            content.addView(plainButton("やめる").apply {
                setOnClickListener {
                    impActive = false
                    impRaw = null
                    impRows = mutableListOf()
                    render()
                }
            })
        }
    }

    private fun chooseImpDelimiter() {
        val labels = arrayOf("カンマ", "タブ", "セミコロン")
        val delims = charArrayOf(',', '\t', ';')
        AlertDialog.Builder(this)
            .setTitle("区切り文字")
            .setItems(labels) { _, which ->
                val raw = impRaw ?: return@setItems
                syncImpName()
                impDelim = delims[which]
                impRows = Csv.parse(raw, impDelim)
                    .map { it.toMutableList() }.toMutableList()
                resetImpColumns()
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun chooseImpType(col: Int, btn: Button) {
        val types = listOf("text", "number", "date", "choice", "multiline")
        val labels = types.map { typeNames[it] ?: it }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("列${col + 1}の属性")
            .setItems(labels) { _, which ->
                impColTypes[col] = types[which]
                btn.text = "属性：" + labels[which]
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** Build the fields from the wizard's column
     *  state (shared by import and item 130). */
    private fun buildImpFields(
        data: List<List<String>>
    ): MutableList<CardDbStore.Field> {
        val fields = mutableListOf<CardDbStore.Field>()
        for (i in 0 until impWidth()) {
            val nm = impColInputs.getOrNull(i)?.text?.toString()?.trim()
                ?.ifEmpty { null }
                ?: impColNames.getOrElse(i) { "項目${i + 1}" }
            val type = impColTypes.getOrElse(i) { "text" }
            val field = CardDbStore.Field(nm, type)
            if (type == "choice") {
                field.options.addAll(
                    data.map { it.getOrElse(i) { "" } }
                        .filter { it.isNotEmpty() }.distinct().take(50)
                )
            }
            fields.add(field)
        }
        return fields
    }

    /** Normalise slash dates in date columns. */
    private fun normalizeImpDates(
        fields: List<CardDbStore.Field>,
        data: List<List<String>>
    ): MutableList<MutableList<String>> {
        val dateRe = Regex("^(\\d{4})/(\\d{1,2})/(\\d{1,2})$")
        return data.map { r ->
            r.mapIndexed { i, v ->
                if (fields.getOrNull(i)?.type == "date") {
                    val m = dateRe.matchEntire(v.trim())
                    if (m != null) {
                        "%s-%02d-%02d".format(
                            m.groupValues[1],
                            m.groupValues[2].toInt(),
                            m.groupValues[3].toInt()
                        )
                    } else {
                        v
                    }
                } else {
                    v
                }
            }.toMutableList()
        }.toMutableList()
    }

    private fun applyImportWizard() {
        syncImpName()
        if (impWidth() == 0) {
            Toast.makeText(this, "列がありません", Toast.LENGTH_SHORT).show()
            return
        }
        val data = impDataRows()
        val fields = buildImpFields(data)
        val records = normalizeImpDates(fields, data)
        val db = CardDbStore.DbInfo(
            CardDbStore.newId(), impName.ifEmpty { "取り込んだDB" }
        )
        dbs.add(db)
        val ok = CardDbStore.saveRegistry(this, dbs) &&
            CardDbStore.saveSchema(this, db.id, fields) &&
            CardDbStore.saveRecords(this, db.id, fields, records)
        if (!ok) {
            // Do not present a database that was not
            // written as imported (audit 2026-11-29).
            dbs.remove(db)
            Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
            return
        }
        impActive = false
        impRaw = null
        impRows = mutableListOf()
        openDb(db)
        Toast.makeText(this, "取り込みました（${records.size}件）", Toast.LENGTH_SHORT).show()
    }

    /** Save the wizard's fields to the existing
     *  database (item 130). */
    private fun applyDbSetup() {
        syncImpName()
        val id = impTargetId ?: return
        val idx = dbs.indexOfFirst { it.id == id }
        if (idx < 0) {
            impTargetId = null
            impActive = false
            render()
            return
        }
        if (impWidth() == 0) {
            Toast.makeText(this, "列がありません", Toast.LENGTH_SHORT).show()
            return
        }
        val data = impDataRows()
        val fields = buildImpFields(data)
        val newRecords = normalizeImpDates(fields, data)
        if (impName.isNotEmpty() && impName != dbs[idx].name) {
            dbs[idx] = dbs[idx].copy(name = impName)
            CardDbStore.saveRegistry(this, dbs)
        }
        val db = dbs[idx]
        val okSetup = CardDbStore.saveSchema(this, db.id, fields) &&
            CardDbStore.saveRecords(this, db.id, fields, newRecords)
        if (!okSetup) {
            Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
            return
        }
        impTargetId = null
        impActive = false
        impRows = mutableListOf()
        openDb(db)
        Toast.makeText(this, "項目を設定しました", Toast.LENGTH_SHORT).show()
    }

    /** Rows of a JSON array-of-arrays file, or null
     *  when the file is not in that shape. */
    private fun jsonArrayRows(text: String): MutableList<MutableList<String>>? {
        return try {
            val arr = org.json.JSONArray(text)
            if (arr.length() == 0) return null
            if (arr.optJSONArray(0) == null) return null
            val rows = mutableListOf<MutableList<String>>()
            for (i in 0 until arr.length()) {
                val inner = arr.optJSONArray(i) ?: continue
                val row = mutableListOf<String>()
                for (j in 0 until inner.length()) {
                    row.add(CardDbStore.stringifyImportValue(inner.opt(j)))
                }
                rows.add(row)
            }
            if (rows.isEmpty()) null else rows
        } catch (e: Exception) {
            null
        }
    }

    private var pendingExport: CardDbStore.DbInfo? = null

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQUEST_EXPORT -> {
                val db = pendingExport ?: return
                // The export text is built from this screen's
                // in-memory fields and records: if the
                // process died while the picker was open,
                // they come back empty and the export would
                // write an empty file and call it success
                // (audit 2026-11-28). Fail honestly instead.
                if (current?.id != db.id || fields.isEmpty()) {
                    Toast.makeText(this, "書き出せませんでした", Toast.LENGTH_SHORT).show()
                    return
                }
                try {
                    val text = when (pendingExportFormat) {
                        "json" -> CardDbStore.recordsToJson(fields, exportRows())
                        "python", "object" -> pendingExportText ?: ""
                        else -> {
                            val sb = StringBuilder()
                            sb.append(Csv.writeRow(fields.map { it.name }))
                            for (r in exportRows()) sb.append(Csv.writeRow(r))
                            sb.toString()
                        }
                    }
                    val stream = contentResolver.openOutputStream(uri, "wt")
                        ?: throw java.io.IOException("no output stream")
                    stream.use {
                        it.write(text.toByteArray(Charsets.UTF_8))
                    }
                    Toast.makeText(this, "書き出しました", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "書き出せませんでした", Toast.LENGTH_SHORT).show()
                }
            }
            REQUEST_IMPORT -> {
                try {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: return
                    val textIn = Encodings.decode(bytes).text
                    if (textIn.trimStart().startsWith("{")) {
                        // A single top-level object: a
                        // settings or dictionary file
                        // (item 136), taken in as a
                        // key/value table that remembers
                        // its shape for export. A JSON
                        // Lines file is not one object
                        // and falls through to the
                        // existing handling below.
                        val objImp = CardDbStore.parseImportJsonObject(textIn)
                        if (objImp != null) {
                            val name = uri.lastPathSegment
                                ?.substringAfterLast('/')?.substringBeforeLast('.')
                                ?.ifEmpty { "取り込んだDB" } ?: "取り込んだDB"
                            val db = CardDbStore.DbInfo(
                                CardDbStore.newId(), name, "json", objImp.shape
                            )
                            dbs.add(db)
                            val okObj = CardDbStore.saveRegistry(this, dbs) &&
                                CardDbStore.saveSchema(this, db.id, objImp.fields) &&
                                CardDbStore.saveRecords(this, db.id, objImp.fields, objImp.records)
                            if (!okObj) {
                                dbs.remove(db)
                                Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
                                return
                            }
                            openDb(db)
                            Toast.makeText(
                                this, "取り込みました（${objImp.records.size}件）",
                                Toast.LENGTH_SHORT
                            ).show()
                            return
                        }
                    }
                    if (textIn.trimStart().startsWith("[") ||
                        textIn.trimStart().startsWith("{")
                    ) {
                        val (newFields, newRecords) =
                            if (textIn.trimStart().startsWith("[")) {
                                CardDbStore.parseImportJson(textIn)
                            } else {
                                // JSON Lines (item 119): one
                                // object per line, as in
                                // dictionary distributions.
                                CardDbStore.parseImportJsonLines(textIn)
                            }
                        if (newFields.isEmpty()) {
                            // An array of arrays has no
                            // field names: the setup
                            // wizard names them (item 122).
                            val arrRows = jsonArrayRows(textIn)
                            if (arrRows != null) {
                                val name = uri.lastPathSegment
                                    ?.substringAfterLast('/')?.substringBeforeLast('.')
                                    ?.ifEmpty { "取り込んだDB" } ?: "取り込んだDB"
                                startImportWizard(name, arrRows, null, ',')
                            } else {
                                Toast.makeText(this, "JSONに項目がありません", Toast.LENGTH_SHORT).show()
                            }
                            return
                        }
                        val name = uri.lastPathSegment
                            ?.substringAfterLast('/')?.substringBeforeLast('.')
                            ?.ifEmpty { "取り込んだDB" } ?: "取り込んだDB"
                        // A JSONL import is stored as CSV:
                        // lighter to open again, which is
                        // what makes a large dictionary
                        // usable at all (item 120).
                        val db = CardDbStore.DbInfo(
                            CardDbStore.newId(), name,
                            if (textIn.trimStart().startsWith("[")) "json" else "csv"
                        )
                        dbs.add(db)
                        val okJson = CardDbStore.saveRegistry(this, dbs) &&
                            CardDbStore.saveSchema(this, db.id, newFields) &&
                            CardDbStore.saveRecords(this, db.id, newFields, newRecords)
                        if (!okJson) {
                            dbs.remove(db)
                            Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
                            return
                        }
                        openDb(db)
                        // A JSON Lines import skips lines it
                        // cannot use (licence headers, junk,
                        // objects whose keys differ from the
                        // majority): say how many, instead of
                        // letting the count silently shrink
                        // (audit 2026-11-28; the counter
                        // jsonLineObjectCount existed but was
                        // never wired up).
                        val skipped = if (textIn.trimStart().startsWith("[")) {
                            0
                        } else {
                            val nonBlank = textIn.lineSequence().count { it.isNotBlank() }
                            (nonBlank - newRecords.size).coerceAtLeast(0)
                        }
                        Toast.makeText(
                            this,
                            if (skipped > 0) {
                                "取り込みました（${newRecords.size}件、読めなかった${skipped}行を除く）"
                            } else {
                                "取り込みました（${newRecords.size}件）"
                            },
                            Toast.LENGTH_SHORT
                        ).show()
                        return
                    }
                    val rows = Csv.parse(textIn)
                    if (rows.isEmpty()) {
                        Toast.makeText(this, "CSVが空です", Toast.LENGTH_SHORT).show()
                        return
                    }
                    val name = uri.lastPathSegment
                        ?.substringAfterLast('/')?.substringBeforeLast('.')
                        ?.ifEmpty { "取り込んだDB" } ?: "取り込んだDB"
                    // Into the setup wizard (item 122):
                    // the header switch starts on, so a
                    // headed file is one tap from done,
                    // and a headerless one can be named
                    // and typed there.
                    startImportWizard(name, rows, textIn, sniffImpDelimiter(textIn))
                } catch (e: Exception) {
                    Toast.makeText(this, "取り込めませんでした", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    companion object {
        private const val REQUEST_EXPORT = 71
        private const val REQUEST_IMPORT = 72
        private const val LIST_LIMIT = 300
    }
}
