package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * Bidirectional links and the term dictionary (spec item B15).
 *
 * From the editor (manuscript mode): the current manuscript's
 * outgoing [[リンク]] with what each resolves to, the
 * backlinks from other manuscripts, and the dictionary. From
 * Home: the dictionary on its own. Tapping a manuscript opens
 * it in the editor; tapping a term shows its definition;
 * tapping an unregistered target offers to register it as a
 * term.
 */
class LinksActivity : Activity() {

    private lateinit var listBox: LinearLayout
    private var entries: MutableList<GlossaryStore.Entry> = ArrayList()

    private var manuscriptMode = false
    private var currentName = ""
    private var currentText = ""

    private val grey = Color.rgb(0x77, 0x77, 0x77)

    /** name (no extension) -> (text, opener) */
    private data class Source(
        val text: String,
        val filePath: String?,
        val uri: String?
    )

    private var corpus: Map<String, Source> = emptyMap()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        entries = GlossaryStore.load(this)
        val path = intent.getStringExtra("path")
        val name = intent.getStringExtra("name")
        if (path != null && name != null) {
            manuscriptMode = true
            currentName = name.substringBeforeLast('.', name)
            currentText = try {
                // The same decoding as the corpus below:
                // the open manuscript alone was read
                // UTF-8-fixed (audit 2026-11-29).
                Encodings.decode(File(path).readBytes()).text
            } catch (e: Exception) {
                Toast.makeText(this, "原稿を読み取れませんでした", Toast.LENGTH_SHORT).show()
                ""
            }
            corpus = buildCorpus()
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@LinksActivity).apply {
                text = if (manuscriptMode) "リンク・用語" else "用語辞典"
                textSize = 20f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@LinksActivity).apply {
                text = "戻る"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { finish() }
            })
        })
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            addView(listBox)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        })
        setContentView(root)
        render()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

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

    private fun buildCorpus(): Map<String, Source> {
        val map = LinkedHashMap<String, Source>()
        for (file in Storage.listManuscripts(this)) {
            val name = file.name.substringBeforeLast('.', file.name)
            if (name in map) continue
            val text = try {
                if (file.length() > 1_000_000L) continue
                Encodings.decode(file.readBytes()).text
            } catch (e: Exception) {
                continue
            }
            map[name] = Source(text, file.absolutePath, null)
        }
        for (doc in Storage.listTreeDocs(this, Storage.FOLDER_AUTO)) {
            val name = doc.name.substringBeforeLast('.', doc.name)
            if (name in map) continue
            val bytes = Storage.readTreeDoc(this, doc.uri) ?: continue
            if (bytes.size > 1_000_000) continue
            map[name] = Source(Encodings.decode(bytes).text, null, doc.uri.toString())
        }
        return map
    }

    private fun render() {
        listBox.removeAllViews()
        if (manuscriptMode) {
            val glossaryTerms = entries.map { it.term }.toSet()
            val targets = Links.uniqueTargets(currentText)
            section("この原稿のリンク（[[${currentName}]] からの参照）")
            if (targets.isEmpty()) {
                note("[[名前]] の形のリンクはまだありません")
            } else {
                for (target in targets) {
                    when (Links.resolve(target, glossaryTerms, corpus.keys)) {
                        "glossary" -> {
                            val entry = entries.first { it.term == target }
                            row("用語: $target", entry.definition.ifEmpty { "（定義なし）" }) {
                                showTerm(entry)
                            }
                        }
                        "manuscript" -> {
                            row("原稿: $target", "タップで開きます") {
                                openSource(corpus[target])
                            }
                        }
                        else -> {
                            row("未登録: $target", "タップで用語として登録") {
                                editTerm(null, target)
                            }
                        }
                    }
                }
            }
            section("バックリンク（この原稿への参照）")
            val corpusTexts = corpus.mapValues { it.value.text }
            // The current manuscript's own text is the freshest.
            val withCurrent = corpusTexts + (currentName to currentText)
            val backs = Links.backlinks(withCurrent, currentName)
            if (backs.isEmpty()) {
                note("他の原稿からの参照はありません")
            } else {
                for ((source, line) in backs) {
                    row(source, "${line + 1}行目で参照") {
                        openSource(corpus[source])
                    }
                }
            }
        }
        section("用語辞典")
        row("用語を追加", "") { editTerm(null, "") }
        if (entries.isEmpty()) {
            note("用語はまだありません")
        } else {
            for (entry in entries.sortedBy { it.reading.ifEmpty { it.term } }) {
                val rowView = row(
                    entry.term + if (entry.reading.isNotEmpty()) "（${entry.reading}）" else "",
                    entry.definition
                ) { editTerm(entry, entry.term) }
                rowView.setOnLongClickListener {
                    // A menu, like every other list: the
                    // long press used to go straight to the
                    // delete confirmation, so the gesture
                    // that elsewhere opens a menu here
                    // started a destructive action (audit
                    // 2026-11-29).
                    AlertDialog.Builder(this)
                        .setTitle(entry.term)
                        .setItems(arrayOf("編集する", "削除する")) { _, which ->
                            if (which == 0) editTerm(entry, entry.term)
                            else confirmDelete(entry)
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                    true
                }
            }
        }
    }

    private fun section(title: String) {
        listBox.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(Color.BLACK)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(16), dp(16), dp(16), dp(4))
        })
    }

    private fun note(text: String) {
        listBox.addView(TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(grey)
            setPadding(dp(16), dp(4), dp(16), dp(4))
        })
    }

    private fun row(title: String, sub: String, onClick: () -> Unit): LinearLayout {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            addView(TextView(this@LinksActivity).apply {
                text = title
                textSize = 16f
                setTextColor(Color.BLACK)
            })
            if (sub.isNotEmpty()) {
                addView(TextView(this@LinksActivity).apply {
                    text = sub
                    textSize = 13f
                    setTextColor(grey)
                })
            }
            setOnClickListener { onClick() }
        }
        listBox.addView(layout)
        return layout
    }

    private fun openSource(source: Source?) {
        if (source == null) return
        val intent = Intent(this, EditorActivity::class.java)
        if (source.uri != null) {
            intent.putExtra(EditorActivity.EXTRA_URI, source.uri)
        } else if (source.filePath != null) {
            intent.putExtra(EditorActivity.EXTRA_FILE, source.filePath)
        } else {
            return
        }
        startActivity(intent)
        finish()
    }

    private fun showTerm(entry: GlossaryStore.Entry) {
        AlertDialog.Builder(this)
            .setTitle(entry.term + if (entry.reading.isNotEmpty()) "（${entry.reading}）" else "")
            .setMessage(entry.definition.ifEmpty { "（定義なし）" })
            .setPositiveButton("編集") { _, _ -> editTerm(entry, entry.term) }
            .setNegativeButton("閉じる", null)
            .show()
    }

    private fun confirmDelete(entry: GlossaryStore.Entry) {
        AlertDialog.Builder(this)
            .setTitle("「${entry.term}」を削除しますか")
            .setPositiveButton("削除する") { _, _ ->
                entries.remove(entry)
                notifySave(GlossaryStore.save(this, entries))
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun editTerm(existing: GlossaryStore.Entry?, presetTerm: String) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        fun field(label: String, value: String): EditText {
            layout.addView(TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(grey)
            })
            val input = EditText(this).apply {
                setText(value)
                setTextColor(Color.BLACK)
            }
            layout.addView(input)
            return input
        }
        val fTerm = field("用語", existing?.term ?: presetTerm)
        val fReading = field("読み", existing?.reading ?: "")
        val fDef = field("定義・説明", existing?.definition ?: "")
        fDef.minLines = 3
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "用語を追加" else "用語を編集")
            .setView(layout)
            .setPositiveButton("保存") { _, _ ->
                val term = fTerm.text.toString().trim()
                if (term.isEmpty()) return@setPositiveButton
                val entry = existing ?: GlossaryStore.Entry(
                    GlossaryStore.newId(), term, "", ""
                )
                entry.term = term
                entry.reading = fReading.text.toString().trim()
                entry.definition = fDef.text.toString().trim()
                if (existing == null) entries.add(entry)
                notifySave(GlossaryStore.save(this, entries))
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }
}
