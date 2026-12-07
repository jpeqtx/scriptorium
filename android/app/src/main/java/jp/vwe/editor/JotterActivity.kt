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
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The jotter screen (spec section 24): write a fragment, tap
 * 積む, and it joins the timestamped stack. Fragments leave the
 * stack four ways: inserted into the manuscript being edited,
 * made into a new manuscript, bundled into one manuscript, or
 * sent to the term dictionary. Everything autosaves to the
 * jotter file on every change.
 */
class JotterActivity : Activity() {

    private lateinit var listBox: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var bundleButton: Button

    private var jots: MutableList<JotterStore.Jot> = ArrayList()
    private var pickMode = false
    private var bundleMode = false
    private val selected = HashSet<Int>()
    private var query = ""

    private val grey = Color.rgb(0x77, 0x77, 0x77)
    private val stampFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    override fun onResume() {
        super.onResume()
        Prefs.get(this).edit().putString("last_mode", "jotter").apply()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pickMode = intent.getBooleanExtra("pick", false)
        jots = JotterStore.load(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@JotterActivity).apply {
                text = "ジョッター"
                textSize = 20f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            bundleButton = Button(this@JotterActivity).apply {
                text = "束ねる"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { toggleBundleMode() }
            }
            addView(bundleButton)
            addView(ModeNav.button(this@JotterActivity))
            addView(Button(this@JotterActivity).apply {
                text = if (pickMode) "やめる" else "ホーム"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { if (pickMode) finish() else goHome() }
            })
        })
        root.addView(EditText(this).apply {
            hint = "検索"
            textSize = 14f
            setTextColor(Color.BLACK)
            // Single line, like every other search field:
            // a newline in the query can never match a
            // fragment (audit 2026-11-29).
            setSingleLine(true)
            setPadding(dp(16), dp(4), dp(16), dp(4))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString() ?: ""
                    render()
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        })
        input = EditText(this).apply {
            hint = "断片を書く"
            textSize = 16f
            setTextColor(Color.BLACK)
            minLines = 2
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        root.addView(input)
        root.addView(Button(this).apply {
            text = "積む"
            textSize = 16f
            setTextColor(Color.BLACK)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(1), Color.BLACK)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(12), dp(4), dp(12), dp(8)) }
            setOnClickListener { addJot() }
        })
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply {
            addView(listBox)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(scroll)
        setContentView(root)
        // Restore an unfinished fragment (audit 2026-11-28:
        // onPause used to keep only the scroll position, so
        // leaving mid-fragment lost the text).
        val draft = Prefs.get(this).getString("jotter_draft", "") ?: ""
        if (draft.isNotEmpty()) input.setText(draft)
        render()
        // The jotter remembers where it was left (spec 24).
        val savedY = Prefs.get(this)
            .getInt("jotter_scroll", 0)
        if (savedY > 0) scroll.post { scroll.scrollTo(0, savedY) }
    }

    override fun onPause() {
        Prefs.get(this).edit()
            .putInt("jotter_scroll", scroll.scrollY)
            .putString("jotter_draft", input.text.toString())
            .apply()
        super.onPause()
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

    private fun save() {
        // JotterStore.save returns its result since item
        // 157; a failed save is said out loud instead of
        // looking exactly like a saved one (audit
        // 2026-11-29).
        if (!JotterStore.save(this, jots)) {
            Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun addJot() {
        val body = input.text.toString().trim('\n')
        if (body.isBlank()) return
        // Only the surrounding newlines go (audit 2026-11-28):
        // the old trim() also ate leading and trailing spaces,
        // which can be part of the fragment.
        jots.add(
            JotterStore.Jot(LocalDateTime.now().format(stampFmt), body)
        )
        save()
        input.text.clear()
        Prefs.get(this).edit().remove("jotter_draft").apply()
        render()
        scroll.post { scroll.scrollTo(0, 0) }
    }

    private fun toggleBundleMode() {
        bundleMode = !bundleMode
        selected.clear()
        bundleButton.text = if (bundleMode) "束ねる（選択中）" else "束ねる"
        render()
    }

    private fun render() {
        listBox.removeAllViews()
        if (bundleMode && selected.isNotEmpty()) {
            listBox.addView(Button(this).apply {
                text = "選んだ ${selected.size} 件を1本の原稿にする"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { bundleSelected() }
            })
        }
        val visible = JotterStore.searchIndices(jots, query)
        if (jots.isEmpty()) {
            listBox.addView(note("まだ断片がありません。書いて「積む」を押してください"))
            return
        }
        if (visible.isEmpty()) {
            listBox.addView(note("検索に合う断片がありません"))
            return
        }
        // Newest first: the stack's top is the latest fragment.
        for (index in visible.reversed()) {
            val jot = jots[index]
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                setPadding(dp(16), dp(10), dp(16), dp(10))
            }
            if (bundleMode) {
                row.addView(CheckBox(this).apply {
                    isChecked = index in selected
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) selected.add(index) else selected.remove(index)
                        render()
                    }
                })
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(TextView(this).apply {
                text = jot.timestamp.ifEmpty { "（日時なし）" }
                textSize = 12f
                setTextColor(grey)
            })
            texts.addView(TextView(this).apply {
                text = jot.body
                textSize = 15f
                setTextColor(Color.BLACK)
            })
            row.addView(texts)
            row.setOnClickListener {
                if (!bundleMode) showActions(index)
            }
            listBox.addView(row)
        }
    }

    private fun note(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(grey)
        setPadding(dp(16), dp(12), dp(16), dp(12))
    }

    private fun showActions(index: Int) {
        val jot = jots[index]
        val items = ArrayList<String>()
        if (pickMode) items.add("本文へ挿入する")
        items.add("新しい原稿にする")
        items.add("用語辞典へ送る")
        items.add("バレットジャーナルへ送る")
        items.add("今日の日記へ送る")
        items.add("削除する")
        AlertDialog.Builder(this)
            .setTitle(jot.timestamp.ifEmpty { "断片" })
            .setItems(items.toTypedArray()) { _, which ->
                val label = items[which]
                when (label) {
                    "本文へ挿入する" -> {
                        val data = Intent()
                        data.putExtra("jot_text", jot.body)
                        setResult(RESULT_OK, data)
                        finish()
                    }
                    "新しい原稿にする" -> makeManuscript(jot.body)
                    "用語辞典へ送る" -> sendToGlossary(jot)
                    "バレットジャーナルへ送る" -> sendToBullet(jot)
                    "今日の日記へ送る" -> sendToDiary(jot)
                    "削除する" -> {
                        AlertDialog.Builder(this)
                            .setTitle("この断片を削除しますか")
                            .setPositiveButton("削除する") { _, _ ->
                                jots.removeAt(index)
                                save()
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

    /** Send a fragment to today's Bullet Journal log as a
     *  task, an event, or a note. The fragment itself stays
     *  in the jotter; the journal entry is a copy. */
    private fun sendToBullet(jot: JotterStore.Jot) {
        val kinds = arrayOf(
            BulletStore.KIND_TASK to "タスク",
            BulletStore.KIND_EVENT to "イベント",
            BulletStore.KIND_NOTE to "メモ"
        )
        AlertDialog.Builder(this)
            .setTitle("バレットジャーナルへ送る")
            .setItems(kinds.map { it.second }.toTypedArray()) { _, which ->
                val now = System.currentTimeMillis()
                val today = java.time.LocalDate.now().toString()
                val e = BulletStore.Entry(
                    BulletStore.newId(),
                    kinds[which].first,
                    jot.body.trim(),
                    BulletStore.STATUS_OPEN,
                    BulletStore.SCOPE_DAILY,
                    today, "", "", now
                )
                e.history.add(
                    BulletStore.HistoryRec("created", "ジョッター", today, "", now)
                )
                val data = BulletStore.load(this)
                data.entries.add(e)
                if (BulletStore.save(this, data)) {
                    offerOpen("今日のバレットジャーナルへ送りました", BulletActivity::class.java)
                } else {
                    Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** After a send, offer to look at where it went: a
     *  send used to end at a toast, and checking the
     *  result took three more steps (nav audit
     *  2026-11-28). */
    private fun offerOpen(message: String, target: Class<*>) {
        AlertDialog.Builder(this)
            .setMessage(message)
            .setPositiveButton("開く") { _, _ ->
                startActivity(Intent(this, target))
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun sendToGlossary(jot: JotterStore.Jot) {
        val lines = jot.body.lines()
        val term = lines.firstOrNull()?.trim() ?: ""
        if (term.isEmpty()) return
        val rest = lines.drop(1).joinToString("\n").trim()
        val entries = GlossaryStore.load(this)
        entries.add(GlossaryStore.Entry(GlossaryStore.newId(), term, "", rest))
        if (GlossaryStore.save(this, entries)) {
            offerOpen("用語辞典へ送りました", LinksActivity::class.java)
        } else {
            Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    /** Send a fragment to today's diary entry (appended,
     *  or created when today has none): the jotter had
     *  sends to the journal and the glossary but not to
     *  the diary (nav audit 2026-11-28). */
    private fun sendToDiary(jot: JotterStore.Jot) {
        if (DiaryStore.appendToToday(this, jot.body.trim())) {
            offerOpen("今日の日記へ送りました", DiaryActivity::class.java)
        } else {
            Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun bundleSelected() {
        val text = JotterStore.bundle(jots, selected)
        if (text.isBlank()) return
        toggleBundleMode()
        makeManuscript(text)
    }

    private fun makeManuscript(text: String) {
        val input = EditText(this).apply {
            val firstLine = text.lines().firstOrNull { it.isNotBlank() }?.trim() ?: ""
            setText(
                Storage.cleanBaseName(firstLine.take(20)) ?: "ジョッター原稿"
            )
            setTextColor(Color.BLACK)
        }
        AlertDialog.Builder(this)
            .setTitle("原稿の名前")
            .setView(input)
            .setPositiveButton("作る") { _, _ ->
                val base = Storage.cleanBaseName(input.text.toString()) ?: "ジョッター原稿"
                val docUri = Storage.createManuscriptDoc(this, base)
                if (docUri != null) {
                    // The local-file branch below checks its
                    // write; the tree branch used to open the
                    // editor on an unwritten document, which
                    // looked like an empty new manuscript
                    // (audit 2026-11-29).
                    if (!Storage.writeTreeDoc(this, docUri, text.toByteArray(Charsets.UTF_8))) {
                        Toast.makeText(this, "作れませんでした", Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    val intent = Intent(this, EditorActivity::class.java)
                    intent.putExtra(EditorActivity.EXTRA_URI, docUri.toString())
                    startActivity(intent)
                    finish()
                } else {
                    val f = Storage.uniqueNewFile(this, base)
                    try {
                        f.writeText(text, Charsets.UTF_8)
                    } catch (e: Exception) {
                        Toast.makeText(this, "作れませんでした", Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    val intent = Intent(this, EditorActivity::class.java)
                    intent.putExtra(EditorActivity.EXTRA_FILE, f.name)
                    startActivity(intent)
                    finish()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }
}
