package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Diary / research journal (spec item B8): multiple entries per
 * day, each a plain-text file opened in the editor (vertical
 * writing, Markdown as written), with times, tags, full-text
 * search, month/year browsing, and month export. Storage lives in
 * DiaryStore (Diary folder inside the SCRIPTORIUM container, or
 * the app folder when no folder is granted).
 */
class DiaryActivity : Activity() {

    private lateinit var content: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var tabRow: LinearLayout
    private var entries: MutableList<DiaryStore.Entry> = mutableListOf()
    private var journals: MutableList<DiaryStore.Journal> = mutableListOf()
    private var currentJournal: String? = null // null = journal list (notebooks)

    private fun saveAll() {
        // The store returns the result; the screen used to
        // drop it, so a failed save looked exactly like a
        // saved one (audit 2026-11-29 — the Bullet screen's
        // failure toast is the house style).
        if (!DiaryStore.saveData(this, DiaryStore.Data(journals, entries))) {
            Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun journalEntries(): List<DiaryStore.Entry> =
        entries.filter { it.journal == currentJournal }

    /** The stored date (yyyy-MM-dd) in the app's display
     *  format: the day headings already use dayFmt, and the
     *  entry rows used to show the raw stored string next
     *  to them (audit 2026-11-29). An unparseable stored
     *  value shows as-is rather than vanishing. */
    private fun displayDate(stored: String): String =
        try {
            LocalDate.parse(stored).format(dayFmt)
        } catch (e: Exception) {
            stored
        }

    private var tab = "day" // day | month | year | search
    private var shownDate: LocalDate = LocalDate.now()
    private var shownMonth: YearMonth = YearMonth.now()
    private var shownYear: Int = LocalDate.now().year
    private var yearMonthPick = false // year tab showing one year's months
    private var searchQuery = ""

    private val dayFmt = DateTimeFormatter.ofPattern("yyyy/MM/dd(E)", Locale.JAPANESE)
    private val monthFmt = DateTimeFormatter.ofPattern("yyyy年M月", Locale.JAPANESE)
    private val grey = Color.rgb(0x77, 0x77, 0x77)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@DiaryActivity).apply {
                text = "日記・研究日誌"
                textSize = 20f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                titleView = this
            })
            addView(Button(this@DiaryActivity).apply {
                text = "一覧"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener {
                    currentJournal = null
                    render()
                }
            })
            // The date-axis neighbours (nav audit
            // 2026-11-28): the diary, the bullet journal
            // and the schedule are three views of the
            // same days, and used to be reachable only
            // by going home first.
            addView(Button(this@DiaryActivity).apply {
                text = "バレット"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener {
                    val i = Intent(this@DiaryActivity, BulletActivity::class.java)
                    i.putExtra(BulletActivity.EXTRA_DATE, shownDate.toString())
                    startActivity(i)
                }
            })
            addView(Button(this@DiaryActivity).apply {
                text = "予定"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener {
                    startActivity(Intent(this@DiaryActivity, ScheduleActivity::class.java))
                }
            })
            addView(ModeNav.button(this@DiaryActivity))
            addView(Button(this@DiaryActivity).apply {
                text = "ホーム"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { goHome() }
            })
        })
        tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            for ((id, label) in listOf("day" to "日", "month" to "月", "year" to "年", "search" to "検索")) {
                addView(Button(this@DiaryActivity).apply {
                    text = label
                    textSize = 15f
                    setTextColor(Color.BLACK)
                    background = GradientDrawable().apply {
                        setColor(Color.WHITE)
                        setStroke(dp(1), Color.BLACK)
                    }
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { setMargins(dp(3), dp(4), dp(3), dp(4)) }
                    setOnClickListener {
                        tab = id
                        yearMonthPick = false
                        render()
                    }
                })
            }
        }
        root.addView(tabRow)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            addView(content)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        })
        setContentView(root)
    }

    private var dateExtraHandled = false

    override fun onResume() {
        super.onResume()
        Prefs.get(this).edit().putString("last_mode", "diary").apply()
        reload()
        // A date link from the bullet journal or the
        // schedule lands in the default journal on that
        // day (nav audit 2026-11-28).
        if (!dateExtraHandled) {
            dateExtraHandled = true
            val extra = intent.getStringExtra(EXTRA_DATE)
            if (extra != null && journals.isNotEmpty()) {
                try {
                    shownDate = LocalDate.parse(extra)
                } catch (e: Exception) {
                }
                currentJournal = journals.firstOrNull {
                    it.id == DiaryStore.DEFAULT_JOURNAL
                }?.id ?: journals[0].id
                tab = "day"
            }
        }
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

    /** Reload the index, prune entries whose file is gone, and
     *  refresh titles from the files' first lines (the editor may
     *  have rewritten them). */
    private fun reload() {
        val data = DiaryStore.loadData(this)
        journals = data.journals
        entries = data.entries
        var changed = false
        for (e in entries) {
            // Entries are NEVER dropped here. The existence check
            // behind the old cleanup is a provider name lookup —
            // the one operation proven unreliable on the user's
            // device — and dropping on its say-so emptied the
            // index on every resume. An entry whose file truly is
            // gone stays listed and reports itself when opened;
            // deletion is the writer's own act, in the UI.
            val bytes = DiaryStore.readEntryBytes(this, e)
            if (bytes != null) {
                val title = DiaryStore.titleFromText(Encodings.decode(bytes).text)
                if (title != e.title) {
                    e.title = title
                    changed = true
                }
            }
        }
        entries.sortWith(compareBy({ e -> e.date }, { e -> e.time }))
        if (changed) saveAll()
    }

    // ---- shared pieces ----

    private fun sectionLabel(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 15f
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.BLACK)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(16), dp(6), dp(16), dp(6))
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
        setPadding(dp(16), dp(4), dp(16), dp(4))
    }

    private fun stepper(label: String, prev: String, next: String, onPrev: () -> Unit, onNext: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Button(this@DiaryActivity).apply {
                text = prev
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { onPrev() }
            })
            addView(TextView(this@DiaryActivity).apply {
                text = label
                textSize = 18f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@DiaryActivity).apply {
                text = next
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { onNext() }
            })
        }
    }

    private fun entryRow(e: DiaryStore.Entry, snippet: String? = null): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(9), dp(16), dp(9))
        }
        row.addView(TextView(this).apply {
            text = buildString {
                append(displayDate(e.date)).append(" ").append(e.time).append("　").append(e.title)
                if (e.tags.isNotEmpty()) append("　[").append(e.tags.joinToString(", ")).append("]")
            }
            textSize = 17f
            setTextColor(Color.BLACK)
        })
        if (snippet != null) {
            row.addView(TextView(this).apply {
                text = snippet
                textSize = 14f
                setTextColor(grey)
            })
        }
        row.setOnClickListener { openInEditor(e) }
        row.setOnLongClickListener {
            showEntryMenu(e)
            true
        }
        return row
    }

    private fun openInEditor(e: DiaryStore.Entry) {
        val intent = Intent(this, EditorActivity::class.java)
        if (DiaryStore.useTree(this)) {
            val uri = DiaryStore.entryUri(this, e)
            if (uri == null) {
                Toast.makeText(this, "ファイルが見つかりません", Toast.LENGTH_SHORT).show()
                return
            }
            intent.putExtra(EditorActivity.EXTRA_URI, uri.toString())
        } else {
            intent.putExtra(EditorActivity.EXTRA_FILE, DiaryStore.entryFile(this, e).absolutePath)
        }
        intent.putExtra(EditorActivity.EXTRA_FROM_DIARY, true)
        startActivity(intent)
    }

    private fun showEntryMenu(e: DiaryStore.Entry) {
        AlertDialog.Builder(this)
            .setTitle(e.title)
            .setItems(arrayOf("タグを編集", "削除する")) { _, which ->
                if (which == 0) editTags(e) else {
                    AlertDialog.Builder(this)
                        .setMessage("このエントリとファイルを削除しますか？")
                        .setPositiveButton("削除する") { _, _ ->
                            DiaryStore.deleteEntryFile(this, e)
                            entries.remove(e)
                            saveAll()
                            render()
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun editTags(e: DiaryStore.Entry) {
        val input = EditText(this).apply {
            setText(e.tags.joinToString(", "))
            hint = "タグ（カンマ区切り）"
            setTextColor(Color.BLACK)
        }
        AlertDialog.Builder(this)
            .setTitle("タグを編集")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                e.tags.clear()
                e.tags.addAll(
                    input.text.toString().split(",", "、")
                        .map { it.trim() }.filter { it.isNotEmpty() }
                )
                saveAll()
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun createEntry(date: LocalDate) {
        val now = LocalTime.now()
        val e = DiaryStore.newEntry(
            date.toString(),
            "%02d:%02d".format(now.hour, now.minute),
            currentJournal ?: DiaryStore.DEFAULT_JOURNAL
        )
        if (!DiaryStore.createEntryFile(this, e)) {
            Toast.makeText(this, "エントリを作成できませんでした", Toast.LENGTH_SHORT).show()
            return
        }
        entries.add(e)
        entries.sortWith(compareBy({ x -> x.date }, { x -> x.time }))
        saveAll()
        openInEditor(e)
    }

    // ---- views ----

    private fun render() {
        content.removeAllViews()
        if (currentJournal == null) {
            titleView.text = "日記・研究日誌"
            tabRow.visibility = android.view.View.GONE
            renderJournals()
            return
        }
        titleView.text = journals.firstOrNull { it.id == currentJournal }?.name ?: "日記"
        tabRow.visibility = android.view.View.VISIBLE
        when (tab) {
            "day" -> renderDay()
            "month" -> renderMonth()
            "year" -> renderYear()
            "search" -> renderSearch()
        }
    }

    private fun renderJournals() {
        content.addView(sectionLabel("日記の一覧（ノートブック）"))
        if (journals.isEmpty()) {
            content.addView(noteText("日記がまだありません。"))
        }
        for (j in journals) {
            val count = entries.count { it.journal == j.id }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                addView(TextView(this@DiaryActivity).apply {
                    text = j.name
                    textSize = 18f
                    setTextColor(Color.BLACK)
                    typeface = Typeface.DEFAULT_BOLD
                })
                addView(TextView(this@DiaryActivity).apply {
                    text = "エントリ ${count}件"
                    textSize = 14f
                    setTextColor(grey)
                })
                setOnClickListener {
                    currentJournal = j.id
                    tab = "day"
                    shownDate = LocalDate.now()
                    render()
                }
                setOnLongClickListener {
                    showJournalMenu(j)
                    true
                }
            }
            content.addView(row)
            content.addView(android.view.View(this).apply {
                setBackgroundColor(Color.rgb(0xCC, 0xCC, 0xCC))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
                )
            })
        }
        content.addView(plainButton("新しい日記を作る", bold = true).apply {
            setOnClickListener { createJournal() }
        })
        content.addView(noteText("日記を長押しすると、名前の変更と削除ができます。エントリは通常のテキストファイルのままです。"))
    }

    private fun createJournal() {
        val input = EditText(this).apply {
            hint = "例: 〇〇研究日誌、〇〇観察日誌、〇〇日記"
            setTextColor(Color.BLACK)
        }
        AlertDialog.Builder(this)
            .setTitle("新しい日記")
            .setView(input)
            .setPositiveButton("作る") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    val j = DiaryStore.newJournal(name)
                    journals.add(j)
                    saveAll()
                    currentJournal = j.id
                    tab = "day"
                    render()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun showJournalMenu(j: DiaryStore.Journal) {
        AlertDialog.Builder(this)
            .setTitle(j.name)
            .setItems(arrayOf("名前を変更", "削除する")) { _, which ->
                if (which == 0) {
                    val input = EditText(this).apply {
                        setText(j.name)
                        setTextColor(Color.BLACK)
                    }
                    AlertDialog.Builder(this)
                        .setTitle("名前を変更")
                        .setView(input)
                        .setPositiveButton("変更") { _, _ ->
                            val name = input.text.toString().trim()
                            if (name.isNotEmpty()) {
                                j.name = name
                                saveAll()
                                render()
                            }
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                } else {
                    val count = entries.count { it.journal == j.id }
                    AlertDialog.Builder(this)
                        .setMessage("「${j.name}」と、そのエントリ${count}件のファイルをすべて削除しますか？")
                        .setPositiveButton("削除する") { _, _ ->
                            val mine = entries.filter { it.journal == j.id }
                            for (e in mine) DiaryStore.deleteEntryFile(this, e)
                            entries.removeAll(mine)
                            journals.remove(j)
                            if (journals.isEmpty()) {
                                journals.add(DiaryStore.Journal(DiaryStore.DEFAULT_JOURNAL, "日記"))
                            }
                            saveAll()
                            render()
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun renderDay() {
        val today = LocalDate.now()
        content.addView(stepper(
            shownDate.format(dayFmt) + if (shownDate == today) "（今日）" else "",
            "前日", "翌日",
            { shownDate = shownDate.minusDays(1); render() },
            { shownDate = shownDate.plusDays(1); render() }
        ))
        val dayEntries = journalEntries().filter { it.date == shownDate.toString() }
        if (dayEntries.isEmpty()) {
            content.addView(noteText("この日のエントリはまだありません。"))
        } else {
            for (e in dayEntries) content.addView(entryRow(e))
        }
        content.addView(plainButton("新しいエントリ", bold = true).apply {
            setOnClickListener { createEntry(shownDate) }
        })
    }

    private fun renderMonth() {
        content.addView(stepper(
            shownMonth.format(monthFmt), "前月", "翌月",
            { shownMonth = shownMonth.minusMonths(1); render() },
            { shownMonth = shownMonth.plusMonths(1); render() }
        ))
        val monthEntries = journalEntries().filter { it.date.startsWith(shownMonth.toString()) }
        if (monthEntries.isEmpty()) {
            content.addView(noteText("この月のエントリはまだありません。"))
        } else {
            val byDate = monthEntries.groupBy { it.date }
            for (date in byDate.keys.sorted()) {
                val day = LocalDate.parse(date)
                content.addView(plainButton("${day.format(dayFmt)}（${byDate[date]!!.size}件）").apply {
                    setOnClickListener {
                        shownDate = day
                        tab = "day"
                        render()
                    }
                })
                for (e in byDate[date]!!) content.addView(entryRow(e))
            }
        }
        content.addView(plainButton("この月をエクスポート").apply {
            setOnClickListener { exportMonth() }
        })
    }

    private fun renderYear() {
        if (yearMonthPick) {
            content.addView(plainButton("← 年の一覧").apply {
                setOnClickListener { yearMonthPick = false; render() }
            })
            content.addView(sectionLabel("${shownYear}年"))
            for (m in 1..12) {
                val ym = YearMonth.of(shownYear, m)
                val count = journalEntries().count { it.date.startsWith(ym.toString()) }
                if (count == 0) continue
                content.addView(plainButton("${ym.format(monthFmt)}（$count 件）").apply {
                    setOnClickListener {
                        shownMonth = ym
                        tab = "month"
                        render()
                    }
                })
            }
            return
        }
        content.addView(sectionLabel("年別"))
        val years = journalEntries().mapNotNull { it.date.substringBefore("-").toIntOrNull() }
            .distinct().sorted()
        if (years.isEmpty()) content.addView(noteText("エントリはまだありません。"))
        for (y in years) {
            val count = journalEntries().count { it.date.startsWith(y.toString()) }
            content.addView(plainButton("${y}年（$count 件）").apply {
                setOnClickListener {
                    shownYear = y
                    yearMonthPick = true
                    render()
                }
            })
        }
    }

    private fun renderSearch() {
        val input = EditText(this).apply {
            hint = "検索する言葉"
            textSize = 16f
            setTextColor(Color.BLACK)
            // Single line, like every other search field in
            // the app: a multi-line search box lets a newline
            // into the query, which can never match (audit
            // 2026-11-29).
            setSingleLine(true)
            setText(searchQuery)
            setSelection(searchQuery.length)
        }
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(input.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@DiaryActivity).apply {
                text = "検索"
                setTextColor(Color.BLACK)
                setOnClickListener {
                    searchQuery = input.text.toString().trim()
                    render()
                }
            })
        })
        if (searchQuery.isEmpty()) {
            content.addView(noteText("タイトル・タグ・本文を全文検索します。"))
            return
        }
        val q = searchQuery.lowercase()
        var hits = 0
        for (e in journalEntries()) {
            var snippet: String? = null
            var matched = e.title.lowercase().contains(q) ||
                e.tags.any { it.lowercase().contains(q) }
            if (!matched) {
                val bytes = DiaryStore.readEntryBytes(this, e) ?: continue
                if (bytes.size > 1_000_000) continue
                // Through the encoding detection, like every
                // other read of an entry: this was the one
                // UTF-8-fixed read left in the diary, so a
                // non-UTF-8 entry displayed fine and exported
                // fine but never matched a search (audit
                // 2026-11-29).
                val text = Encodings.decode(bytes).text
                val idx = text.lowercase().indexOf(q)
                if (idx >= 0) {
                    matched = true
                    val lineStart = text.lastIndexOf('\n', idx) + 1
                    val lineEnd = text.indexOf('\n', idx).let { if (it < 0) text.length else it }
                    snippet = text.substring(lineStart, lineEnd).trim().take(60)
                }
            }
            if (matched) {
                hits++
                content.addView(entryRow(e, snippet))
            }
        }
        if (hits == 0) content.addView(noteText("見つかりませんでした。"))
    }

    // ---- export ----

    private var pendingExportMonth: YearMonth? = null

    private fun exportMonth() {
        pendingExportMonth = shownMonth
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "diary_${shownMonth}.md")
        }
        startActivityForResult(intent, REQUEST_EXPORT)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_EXPORT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val month = pendingExportMonth ?: return
        val out = StringBuilder()
        var unreadable = 0
        val monthEntries = journalEntries().filter { it.date.startsWith(month.toString()) }
        for (e in monthEntries) {
            out.append("## ").append(e.date).append(" ").append(e.time)
                .append(" ").append(e.title).append('\n')
            if (e.tags.isNotEmpty()) {
                out.append("タグ: ").append(e.tags.joinToString(", ")).append('\n')
            }
            out.append('\n')
            val bytes = DiaryStore.readEntryBytes(this, e)
            if (bytes != null) {
                out.append(Encodings.decode(bytes).text.trimEnd()).append('\n')
            } else {
                unreadable++
            }
            out.append('\n')
        }
        try {
            val stream = contentResolver.openOutputStream(uri, "wt")
                ?: throw java.io.IOException("no output stream")
            stream.use {
                it.write(out.toString().toByteArray(Charsets.UTF_8))
            }
            val msg = if (unreadable > 0) {
                "エクスポートしました（${unreadable}件は本文を読めませんでした）"
            } else {
                "エクスポートしました"
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "エクスポートできませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val REQUEST_EXPORT = 61

        /** A date (yyyy-MM-dd) to open the diary on. */
        const val EXTRA_DATE = "diary_date"
    }
}
