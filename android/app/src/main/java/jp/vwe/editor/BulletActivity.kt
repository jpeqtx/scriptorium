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
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Bullet Journal (spec item B5): Index / Future Log / Monthly Log /
 * Daily Log / Collections / Migration, with daily and monthly
 * reviews. Rapid Logging signs are a display-layer concern only —
 * entries store kind/status IDs (see BulletStore).
 *
 * The screen follows the app's e-paper rules: white background,
 * black text, no animation, large touch targets, text labels
 * instead of icons, and every dialog has a way back.
 */
class BulletActivity : Activity() {

    private lateinit var data: BulletStore.Data
    private lateinit var content: LinearLayout

    private var tab = "daily" // daily | monthly | future | index | collections
    private var shownDate: LocalDate = LocalDate.now()
    private var shownMonth: YearMonth = YearMonth.now()
    private var openCollection: String? = null
    private var addKind: String = BulletStore.KIND_TASK
    private var futureAddMonth: YearMonth = YearMonth.now().plusMonths(1)

    private val dayFmt = DateTimeFormatter.ofPattern("yyyy/MM/dd(E)", Locale.JAPANESE)
    private val monthFmt = DateTimeFormatter.ofPattern("yyyy年M月", Locale.JAPANESE)
    private val grey = Color.rgb(0x77, 0x77, 0x77)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        data = BulletStore.load(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@BulletActivity).apply {
                text = "バレットジャーナル"
                textSize = 20f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@BulletActivity).apply {
                text = "日記"
                textSize = 15f
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener {
                    val i = Intent(this@BulletActivity, DiaryActivity::class.java)
                    i.putExtra(DiaryActivity.EXTRA_DATE, shownDate.toString())
                    startActivity(i)
                }
            })
            addView(ModeNav.button(this@BulletActivity))
            addView(Button(this@BulletActivity).apply {
                text = "ホーム"
                textSize = 15f
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { goHome() }
            })
        })
        root.addView(WrapBar(this).apply {
            val tabs = listOf(
                "daily" to "今日", "monthly" to "月", "future" to "未来",
                "index" to "目次", "collections" to "コレクション"
            )
            for ((id, label) in tabs) {
                addView(Button(this@BulletActivity).apply {
                    text = label
                    textSize = 15f
                    setTextColor(Color.BLACK)
                    background = GradientDrawable().apply {
                        setColor(Color.WHITE)
                        setStroke(dp(1), Color.BLACK)
                    }
                    minWidth = 0
                    minimumWidth = 0
                    tag = id
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { setMargins(dp(3), dp(4), dp(3), dp(4)) }
                    setOnClickListener {
                        tab = id
                        if (id != "collections") openCollection = null
                        render()
                    }
                })
            }
        })
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(ScrollView(this).apply {
            addView(content)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        })
        setContentView(root)
        // A date link from the diary lands on that day
        // (nav audit 2026-11-28).
        intent.getStringExtra(EXTRA_DATE)?.let {
            try {
                shownDate = LocalDate.parse(it)
                tab = "daily"
            } catch (e: Exception) {
            }
        }
        render()
    }

    override fun onResume() {
        super.onResume()
        Prefs.get(this).edit().putString("last_mode", "bullet").apply()
        // Another screen (the jotter above all) can add entries
        // while this one sits underneath. Reloading here keeps a
        // later save from overwriting what was sent in (audit
        // 2026-11-28). Every mutation saves immediately, so the
        // in-memory copy at rest equals the stored one.
        if (::data.isInitialized) {
            data = BulletStore.load(this)
            render()
        }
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

    private fun save() {
        if (!BulletStore.save(this, data)) {
            android.widget.Toast.makeText(
                this, "保存できませんでした", android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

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

    /** The Rapid Logging sign for an entry — display layer only. */
    private fun signOf(e: BulletStore.Entry): String = when {
        e.status == BulletStore.STATUS_MIGRATED -> "＞"
        e.kind == BulletStore.KIND_TASK && e.status == BulletStore.STATUS_DONE -> "×"
        e.kind == BulletStore.KIND_TASK -> "•"
        e.kind == BulletStore.KIND_EVENT -> "○"
        else -> "―"
    }

    private fun placeLabel(e: BulletStore.Entry): String = when (e.scope) {
        // The display format, not the stored ISO string:
        // the headings format their dates, and this label
        // used to show the raw stored form (audit 2026-11-29).
        BulletStore.SCOPE_DAILY -> try {
            java.time.LocalDate.parse(e.date).format(dayFmt)
        } catch (ex: Exception) {
            e.date
        }
        BulletStore.SCOPE_FUTURE -> e.month + "（未来ログ）"
        else -> "コレクション「${e.collection}」"
    }

    private fun entryRow(e: BulletStore.Entry, showPlace: Boolean = false): LinearLayout {
        val dimmed = e.status == BulletStore.STATUS_DONE ||
            e.status == BulletStore.STATUS_CANCELLED ||
            e.status == BulletStore.STATUS_MIGRATED
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        row.addView(TextView(this).apply {
            text = signOf(e)
            textSize = 20f
            setTextColor(if (dimmed) grey else Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(dp(36), ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        row.addView(TextView(this).apply {
            text = buildString {
                if (showPlace) append(placeLabel(e)).append("　")
                append(e.text)
                if (e.status == BulletStore.STATUS_CANCELLED) append("（取消）")
                if (e.status == BulletStore.STATUS_MIGRATED) append("（移行済み）")
            }
            textSize = 17f
            setTextColor(if (dimmed) grey else Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (e.status != BulletStore.STATUS_MIGRATED) {
            row.setOnClickListener {
                if (e.kind == BulletStore.KIND_TASK &&
                    e.status != BulletStore.STATUS_CANCELLED
                ) {
                    e.status = if (e.status == BulletStore.STATUS_DONE)
                        BulletStore.STATUS_OPEN else BulletStore.STATUS_DONE
                    save()
                    render()
                }
            }
        }
        row.setOnLongClickListener {
            showEntryMenu(e)
            true
        }
        return row
    }

    private fun addRow(onAdd: (String, String) -> Unit): LinearLayout {
        val input = EditText(this).apply {
            hint = "記録する"
            textSize = 17f
            setTextColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val kindRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val kindButtons = mutableListOf<Button>()
        for ((kind, label) in listOf(
            BulletStore.KIND_TASK to "タスク",
            BulletStore.KIND_EVENT to "イベント",
            BulletStore.KIND_NOTE to "メモ"
        )) {
            kindButtons.add(Button(this).apply {
                text = label
                textSize = 14f
                setTextColor(Color.BLACK)
                background = null
                if (kind == addKind) typeface = Typeface.DEFAULT_BOLD
                setOnClickListener {
                    addKind = kind
                    kindButtons.forEach { b ->
                        b.typeface = if (b.text == label) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    }
                }
            })
            kindRow.addView(kindButtons.last())
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        wrap.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(input)
            addView(Button(this@BulletActivity).apply {
                text = "追加"
                textSize = 16f
                setTextColor(Color.BLACK)
                setOnClickListener {
                    val t = input.text.toString().trim()
                    if (t.isNotEmpty()) {
                        onAdd(t, addKind)
                        input.text.clear()
                    }
                }
            })
        })
        wrap.addView(kindRow)
        return wrap
    }

    private fun addEntry(
        text: String, kind: String, scope: String,
        date: LocalDate? = null, month: YearMonth? = null, collection: String? = null
    ) {
        val now = System.currentTimeMillis()
        val e = BulletStore.Entry(
            BulletStore.newId(), kind, text, BulletStore.STATUS_OPEN, scope,
            date?.toString() ?: "", month?.toString() ?: "", collection ?: "", now
        )
        e.history.add(BulletStore.HistoryRec("created", "", placeLabel(e), "", now))
        data.entries.add(e)
        save()
        render()
    }

    // ---- render dispatch ----

    private fun render() {
        content.removeAllViews()
        when (tab) {
            "daily" -> renderDaily()
            "monthly" -> renderMonthly()
            "future" -> renderFuture()
            "index" -> renderIndex()
            "collections" -> renderCollections()
        }
    }

    private fun dayEntries(date: LocalDate): List<BulletStore.Entry> =
        data.entries.filter { it.scope == BulletStore.SCOPE_DAILY && it.date == date.toString() }
            .sortedBy { it.created }

    private fun renderDaily() {
        val today = LocalDate.now()
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Button(this@BulletActivity).apply {
                text = "前日"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { shownDate = shownDate.minusDays(1); render() }
            })
            addView(TextView(this@BulletActivity).apply {
                text = shownDate.format(dayFmt) + if (shownDate == today) "（今日）" else ""
                textSize = 18f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@BulletActivity).apply {
                text = "翌日"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { shownDate = shownDate.plusDays(1); render() }
            })
            if (shownDate != today) {
                addView(Button(this@BulletActivity).apply {
                    text = "今日"
                    setTextColor(Color.BLACK)
                    background = null
                    setOnClickListener { shownDate = today; render() }
                })
            }
        })
        val entries = dayEntries(shownDate)
        if (entries.isEmpty()) {
            content.addView(noteText("この日の記録はまだありません。"))
        } else {
            for (e in entries) content.addView(entryRow(e))
        }
        content.addView(addRow { text, kind ->
            addEntry(text, kind, BulletStore.SCOPE_DAILY, date = shownDate)
        })
        // Daily review: yesterday's unfinished tasks, offered for
        // migration into today — the end-of-day ritual.
        if (shownDate == today) {
            val yesterday = today.minusDays(1)
            val leftovers = dayEntries(yesterday).filter {
                it.kind == BulletStore.KIND_TASK && it.status == BulletStore.STATUS_OPEN
            }
            if (leftovers.isNotEmpty()) {
                content.addView(sectionLabel("日次レビュー: 昨日の未完了"))
                for (e in leftovers) {
                    content.addView(entryRow(e))
                    content.addView(plainButton("今日へ移行する: ${e.text}").apply {
                        setOnClickListener { askReasonAndMigrate(e, BulletStore.SCOPE_DAILY, today, null, null) }
                    })
                }
            }
        }
    }

    private fun renderMonthly() {
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Button(this@BulletActivity).apply {
                text = "前月"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { shownMonth = shownMonth.minusMonths(1); render() }
            })
            addView(TextView(this@BulletActivity).apply {
                text = shownMonth.format(monthFmt)
                textSize = 18f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@BulletActivity).apply {
                text = "翌月"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { shownMonth = shownMonth.plusMonths(1); render() }
            })
        })
        // Future Log entries whose month has arrived.
        if (shownMonth == YearMonth.now()) {
            val arrived = data.entries.filter {
                it.scope == BulletStore.SCOPE_FUTURE && it.month == shownMonth.toString() &&
                    it.status == BulletStore.STATUS_OPEN
            }
            if (arrived.isNotEmpty()) {
                content.addView(sectionLabel("未来ログから届いた項目"))
                for (e in arrived) content.addView(entryRow(e))
                content.addView(noteText("長押しメニューから「今日へ移行」できます。"))
            }
        }
        val days = (1..shownMonth.lengthOfMonth()).map { shownMonth.atDay(it) }
        var any = false
        for (day in days) {
            val entries = dayEntries(day)
            if (entries.isEmpty()) continue
            any = true
            content.addView(plainButton("${day.format(dayFmt)}（${entries.size}件）").apply {
                setOnClickListener {
                    shownDate = day
                    tab = "daily"
                    render()
                }
            })
            for (e in entries) content.addView(entryRow(e))
        }
        if (!any) content.addView(noteText("この月の記録はまだありません。"))
        // Monthly review: every still-open daily task up to this
        // month's end, offered for migration.
        val open = data.entries.filter {
            it.scope == BulletStore.SCOPE_DAILY && it.kind == BulletStore.KIND_TASK &&
                it.status == BulletStore.STATUS_OPEN &&
                it.date.isNotEmpty() && it.date <= shownMonth.atEndOfMonth().toString()
        }.sortedBy { it.date }
        if (open.isNotEmpty()) {
            content.addView(sectionLabel("月次レビュー: 未完了のタスク"))
            for (e in open) content.addView(entryRow(e, showPlace = true))
            content.addView(noteText("長押しメニューから移行・完了・取消ができます。"))
        }
    }

    private fun renderFuture() {
        content.addView(sectionLabel("未来ログ"))
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Button(this@BulletActivity).apply {
                text = "前月"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { futureAddMonth = futureAddMonth.minusMonths(1); render() }
            })
            addView(TextView(this@BulletActivity).apply {
                text = "追加先: " + futureAddMonth.format(monthFmt)
                textSize = 16f
                setTextColor(Color.BLACK)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@BulletActivity).apply {
                text = "翌月"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { futureAddMonth = futureAddMonth.plusMonths(1); render() }
            })
        })
        content.addView(addRow { text, kind ->
            addEntry(text, kind, BulletStore.SCOPE_FUTURE, month = futureAddMonth)
        })
        val now = YearMonth.now()
        // Every month that actually holds entries gets a section,
        // however far ahead it is — an entry must never become
        // invisible just because it sits past a display window.
        // Chronological: this month's arrived entries first,
        // then the months ahead in order (the audit found the
        // current month appended after every future month).
        val thisMonth = data.entries.filter {
            it.scope == BulletStore.SCOPE_FUTURE && it.month == now.toString()
        }
        if (thisMonth.isNotEmpty()) {
            content.addView(sectionLabel("今月分（未来ログ）"))
            for (e in thisMonth) content.addView(entryRow(e))
        }
        val monthsWithEntries = data.entries
            .filter { it.scope == BulletStore.SCOPE_FUTURE && it.month != now.toString() }
            .map { it.month }.distinct().sorted()
        for (mStr in monthsWithEntries) {
            val m = runCatching { YearMonth.parse(mStr) }.getOrNull()
            val entries = data.entries.filter {
                it.scope == BulletStore.SCOPE_FUTURE && it.month == mStr
            }.sortedBy { it.created }
            content.addView(sectionLabel(m?.format(monthFmt) ?: mStr))
            for (e in entries) content.addView(entryRow(e))
        }
    }

    private fun renderIndex() {
        val today = LocalDate.now()
        val openTasks = data.entries.count {
            it.kind == BulletStore.KIND_TASK && it.status == BulletStore.STATUS_OPEN
        }
        content.addView(sectionLabel("目次"))
        content.addView(noteText("今日の記録: ${dayEntries(today).size}件"))
        content.addView(noteText("未完了のタスク: ${openTasks}件"))
        content.addView(noteText("未来ログ: ${data.entries.count { it.scope == BulletStore.SCOPE_FUTURE }}件"))
        content.addView(noteText("コレクション: ${data.collections.size}件"))
        for (name in data.collections) {
            val count = data.entries.count {
                it.scope == BulletStore.SCOPE_COLLECTION && it.collection == name
            }
            content.addView(plainButton("コレクション「$name」（$count 件）").apply {
                setOnClickListener {
                    openCollection = name
                    tab = "collections"
                    render()
                }
            })
        }
        content.addView(plainButton("今日のログへ").apply {
            setOnClickListener { shownDate = today; tab = "daily"; render() }
        })
        content.addView(plainButton("今月のログへ").apply {
            setOnClickListener { shownMonth = YearMonth.now(); tab = "monthly"; render() }
        })
    }

    private fun renderCollections() {
        val name = openCollection
        if (name == null) {
            content.addView(sectionLabel("コレクション"))
            if (data.collections.isEmpty()) {
                content.addView(noteText("コレクションはまだありません。"))
            }
            for (c in data.collections) {
                val count = data.entries.count {
                    it.scope == BulletStore.SCOPE_COLLECTION && it.collection == c
                }
                val row = plainButton("「$c」（$count 件）")
                row.setOnClickListener { openCollection = c; render() }
                row.setOnLongClickListener { showCollectionMenu(c); true }
                content.addView(row)
            }
            content.addView(plainButton("新しいコレクション").apply {
                setOnClickListener { askCollectionName(null) }
            })
            return
        }
        content.addView(plainButton("← コレクション一覧").apply {
            setOnClickListener { openCollection = null; render() }
        })
        content.addView(sectionLabel("コレクション「$name」"))
        val entries = data.entries.filter {
            it.scope == BulletStore.SCOPE_COLLECTION && it.collection == name
        }.sortedBy { it.created }
        if (entries.isEmpty()) content.addView(noteText("このコレクションは空です。"))
        for (e in entries) content.addView(entryRow(e))
        content.addView(addRow { text, kind ->
            addEntry(text, kind, BulletStore.SCOPE_COLLECTION, collection = name)
        })
    }

    // ---- entry menu, migration, dialogs ----

    private fun showEntryMenu(e: BulletStore.Entry) {
        val items = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        fun add(label: String, action: () -> Unit) {
            items.add(label); actions.add(action)
        }
        if (e.status == BulletStore.STATUS_MIGRATED) {
            // A migrated original is a record: its history and its
            // removal stay available, nothing else does. The live
            // copy is the entry at the destination.
            add("履歴を見る") { showHistory(e) }
            add("削除する") {
                AlertDialog.Builder(this)
                    .setMessage("この記録を削除しますか？")
                    .setPositiveButton("削除する") { _, _ ->
                        data.entries.remove(e)
                        save()
                        render()
                    }
                    .setNegativeButton("やめる", null)
                    .show()
            }
            AlertDialog.Builder(this)
                .setTitle(e.text)
                .setItems(items.toTypedArray()) { _, which -> actions[which].invoke() }
                .setNegativeButton("やめる", null)
                .show()
            return
        }
        if (e.kind == BulletStore.KIND_TASK && e.status != BulletStore.STATUS_CANCELLED) {
            if (e.status == BulletStore.STATUS_DONE) {
                add("未完了に戻す") { e.status = BulletStore.STATUS_OPEN; save(); render() }
            } else {
                add("完了にする") { e.status = BulletStore.STATUS_DONE; save(); render() }
            }
        }
        add("編集する") { showEditDialog(e) }
        if (e.status == BulletStore.STATUS_OPEN) {
            val today = LocalDate.now()
            if (e.scope != BulletStore.SCOPE_DAILY || e.date != today.toString()) {
                add("今日へ移行") { askReasonAndMigrate(e, BulletStore.SCOPE_DAILY, today, null, null) }
            }
            if (e.scope != BulletStore.SCOPE_DAILY || e.date != today.plusDays(1).toString()) {
                add("明日へ移行") { askReasonAndMigrate(e, BulletStore.SCOPE_DAILY, today.plusDays(1), null, null) }
            }
            add("未来ログへ移行") {
                askReasonAndMigrate(e, BulletStore.SCOPE_FUTURE, null, YearMonth.now().plusMonths(1), null)
            }
            if (data.collections.isNotEmpty()) {
                add("コレクションへ移行") { showCollectionPicker(e) }
            }
        }
        if (e.status != BulletStore.STATUS_CANCELLED) {
            add("取り消す") { e.status = BulletStore.STATUS_CANCELLED; save(); render() }
        }
        add("履歴を見る") { showHistory(e) }
        add("削除する") {
            AlertDialog.Builder(this)
                .setMessage("この記録を削除しますか？")
                .setPositiveButton("削除する") { _, _ ->
                    data.entries.remove(e)
                    save()
                    render()
                }
                .setNegativeButton("やめる", null)
                .show()
        }
        AlertDialog.Builder(this)
            .setTitle(e.text)
            .setItems(items.toTypedArray()) { _, which -> actions[which].invoke() }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** Migration, the Bullet Journal way: the original entry stays
     *  in its place marked ＞ (migrated), and a new live entry is
     *  written at the destination. Both sides keep the history —
     *  source, destination, and the reason when given (spec B5). */
    private fun askReasonAndMigrate(
        e: BulletStore.Entry, scope: String,
        date: LocalDate?, month: YearMonth?, collection: String?
    ) {
        val input = EditText(this).apply {
            hint = "移行の理由（任意）"
            setTextColor(Color.BLACK)
        }
        AlertDialog.Builder(this)
            .setTitle("移行の理由")
            .setView(input)
            .setPositiveButton("移行する") { _, _ ->
                migrate(e, scope, date, month, collection, input.text.toString().trim())
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun migrate(
        e: BulletStore.Entry, scope: String,
        date: LocalDate?, month: YearMonth?, collection: String?, reason: String
    ) {
        val now = System.currentTimeMillis()
        val dest = BulletStore.Entry(
            BulletStore.newId(), e.kind, e.text,
            if (e.kind == BulletStore.KIND_TASK) BulletStore.STATUS_OPEN else e.status,
            scope, date?.toString() ?: "", month?.toString() ?: "", collection ?: "", now
        )
        dest.history.addAll(e.history)
        dest.history.add(
            BulletStore.HistoryRec("migrated", placeLabel(e), placeLabel(dest), reason, now)
        )
        e.status = BulletStore.STATUS_MIGRATED
        e.history.add(
            BulletStore.HistoryRec("migrated", placeLabel(e), placeLabel(dest), reason, now)
        )
        data.entries.add(dest)
        save()
        Toast.makeText(this, "移行しました", Toast.LENGTH_SHORT).show()
        render()
    }

    private fun showCollectionPicker(e: BulletStore.Entry) {
        AlertDialog.Builder(this)
            .setTitle("移行先のコレクション")
            .setItems(data.collections.toTypedArray()) { _, which ->
                askReasonAndMigrate(e, BulletStore.SCOPE_COLLECTION, null, null, data.collections[which])
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun showEditDialog(e: BulletStore.Entry) {
        val input = EditText(this).apply {
            setText(e.text)
            setSelection(e.text.length)
            setTextColor(Color.BLACK)
        }
        AlertDialog.Builder(this)
            .setTitle("編集")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty()) {
                    e.text = t
                    save()
                    render()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun showHistory(e: BulletStore.Entry) {
        val lines = e.history.map { r ->
            val whenText = java.time.Instant.ofEpochMilli(r.at)
                .atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
            when (r.action) {
                "created" -> "$whenText 作成（${r.to}）"
                else -> buildString {
                    append(whenText).append(" 移行: ").append(r.from)
                    append(" → ").append(r.to)
                    if (r.reason.isNotEmpty()) append("（").append(r.reason).append("）")
                }
            }
        }
        AlertDialog.Builder(this)
            .setTitle("履歴")
            .setMessage(if (lines.isEmpty()) "履歴はありません。" else lines.joinToString("\n"))
            .setPositiveButton("閉じる", null)
            .show()
    }

    private fun showCollectionMenu(name: String) {
        AlertDialog.Builder(this)
            .setTitle("コレクション「$name」")
            .setItems(arrayOf("名前を変更", "削除する")) { _, which ->
                if (which == 0) askCollectionName(name) else {
                    AlertDialog.Builder(this)
                        .setMessage("コレクション「$name」と中身の記録を削除しますか？")
                        .setPositiveButton("削除する") { _, _ ->
                            data.entries.removeAll {
                                it.scope == BulletStore.SCOPE_COLLECTION && it.collection == name
                            }
                            data.collections.remove(name)
                            if (openCollection == name) openCollection = null
                            save()
                            render()
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun askCollectionName(renameFrom: String?) {
        val input = EditText(this).apply {
            setText(renameFrom ?: "")
            hint = "コレクション名"
            setTextColor(Color.BLACK)
        }
        AlertDialog.Builder(this)
            .setTitle(if (renameFrom == null) "新しいコレクション" else "名前を変更")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                if (renameFrom == null) {
                    if (name !in data.collections) data.collections.add(name)
                    openCollection = name
                } else {
                    val idx = data.collections.indexOf(renameFrom)
                    if (idx >= 0) data.collections[idx] = name
                    for (e in data.entries) {
                        if (e.scope == BulletStore.SCOPE_COLLECTION && e.collection == renameFrom) {
                            e.collection = name
                        }
                    }
                    if (openCollection == renameFrom) openCollection = name
                }
                save()
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    companion object {
        /** A date (yyyy-MM-dd) to open the journal on. */
        const val EXTRA_DATE = "bullet_date"
    }
}
