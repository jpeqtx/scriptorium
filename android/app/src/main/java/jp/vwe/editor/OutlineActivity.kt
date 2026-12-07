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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * Outline mode (spec item B6) on YNGMT's hyphen-indent notation:
 * the number of leading '-' characters is the level. A '-' followed
 * by a space is a Markdown list item, NOT an outline node (v0.8
 * notation rule). The hyphens stay in the file; this screen edits
 * the manuscript's structure — folding, promotion/demotion, block
 * moves — and hands the text back to the editor, where the whole
 * change lands as a single undoable edit.
 *
 * The working text travels through a file in the app folder (an
 * Intent extra would cap the manuscript at the Binder limit), and
 * every operation writes it back immediately, so leaving at any
 * point is safe.
 */
class OutlineActivity : Activity() {

    private lateinit var lines: MutableList<String>
    private lateinit var content: LinearLayout
    private lateinit var exchangeFile: File
    private var docName: String = ""
    private var showSigns = false
    private val folded = mutableSetOf<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        exchangeFile = File(path)
        docName = intent.getStringExtra("name") ?: ""
        val initialText = try {
            // Encoding detection, and a failed read says
            // so instead of outlining an empty manuscript
            // (audit 2026-11-29).
            Encodings.decode(exchangeFile.readBytes()).text
        } catch (e: Exception) {
            Toast.makeText(this, "原稿を読み取れませんでした", Toast.LENGTH_SHORT).show()
            ""
        }
        lines = initialText.split("\n").toMutableList()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@OutlineActivity).apply {
                text = "アウトライン　$docName"
                textSize = 18f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@OutlineActivity).apply {
                text = "変換"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showConvertMenu() }
            })
            addView(Button(this@OutlineActivity).apply {
                text = "記号"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener {
                    showSigns = !showSigns
                    render()
                }
            })
            addView(Button(this@OutlineActivity).apply {
                text = "戻る"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { finishWithResult(-1) }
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
        render()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ---- the notation ----

    /** Level of a line, or null when it is not an outline node.
     *  Nodes are '-' runs followed immediately by a non-space
     *  character (or the end of the line); "- text" is a Markdown
     *  list item and stays body text. */
    private fun nodeLevel(line: String): Int? {
        var n = 0
        while (n < line.length && line[n] == '-') n++
        if (n == 0) return null
        if (n < line.length && (line[n] == ' ' || line[n] == '　' || line[n] == '\t')) return null
        return n
    }

    private fun nodeTitle(line: String, level: Int): String = line.substring(level)

    /** First line index past node [i]'s subtree: the next node of
     *  the same or a higher level, or the end of the text. Body
     *  lines belong to the node they follow. */
    private fun subtreeEnd(i: Int): Int {
        val level = nodeLevel(lines[i]) ?: return i + 1
        var j = i + 1
        while (j < lines.size) {
            val l = nodeLevel(lines[j])
            if (l != null && l <= level) break
            j++
        }
        return j
    }

    private fun hasChildren(i: Int): Boolean {
        val level = nodeLevel(lines[i]) ?: return false
        val end = subtreeEnd(i)
        for (j in i + 1 until end) {
            val l = nodeLevel(lines[j])
            if (l != null && l > level) return true
        }
        return false
    }

    private fun directChildren(i: Int): Int {
        val level = nodeLevel(lines[i]) ?: return 0
        val end = subtreeEnd(i)
        var count = 0
        for (j in i + 1 until end) {
            if (nodeLevel(lines[j]) == level + 1) count++
        }
        return count
    }

    /** Non-blank body lines directly under node [i], before its
     *  first child node. */
    private fun bodyCount(i: Int): Int {
        var count = 0
        var j = i + 1
        while (j < lines.size && nodeLevel(lines[j]) == null) {
            if (lines[j].isNotBlank()) count++
            j++
        }
        return count
    }

    private fun lineStartOffset(lineIndex: Int): Int {
        var offset = 0
        for (j in 0 until lineIndex) offset += lines[j].length + 1
        return offset
    }

    // ---- persistence / exit ----

    private fun persist() {
        try {
            exchangeFile.writeText(lines.joinToString("\n"), Charsets.UTF_8)
        } catch (e: Exception) {
            Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun finishWithResult(caretLine: Int) {
        persist()
        val data = Intent()
        if (caretLine >= 0) data.putExtra("caret", lineStartOffset(caretLine))
        setResult(RESULT_OK, data)
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        finishWithResult(-1)
    }

    // ---- rendering ----

    private fun render() {
        content.removeAllViews()
        var hiddenAboveLevel = Int.MAX_VALUE
        var anyNode = false
        for (i in lines.indices) {
            val level = nodeLevel(lines[i]) ?: continue
            anyNode = true
            if (level > hiddenAboveLevel) continue
            hiddenAboveLevel = if (folded.contains(i)) level else Int.MAX_VALUE
            content.addView(nodeRow(i, level))
        }
        if (!anyNode) {
            content.addView(TextView(this).apply {
                text = "行頭に「-」を付けた行が項目になります（-の数が階層）。\n「- 」（空白付き）は Markdown のリストとして扱い、項目にはしません。"
                textSize = 15f
                setTextColor(Color.rgb(0x77, 0x77, 0x77))
                setPadding(dp(16), dp(16), dp(16), dp(16))
            })
        }
    }

    private fun nodeRow(i: Int, level: Int): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16) + (level - 1) * dp(22), dp(11), dp(16), dp(11))
        }
        val kids = hasChildren(i)
        row.addView(TextView(this).apply {
            text = when {
                !kids -> "　"
                folded.contains(i) -> "▶"
                else -> "▼"
            }
            textSize = 15f
            setTextColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        row.addView(TextView(this).apply {
            text = buildString {
                if (showSigns) append("-".repeat(level))
                append(nodeTitle(lines[i], level))
                val dc = directChildren(i)
                if (dc > 0) append("（子").append(dc).append("）")
                val bc = bodyCount(i)
                if (bc > 0) append("（本文").append(bc).append("行）")
            }
            textSize = 17f
            setTextColor(Color.BLACK)
            if (level == 1) typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.setOnClickListener {
            if (kids) {
                if (!folded.add(i)) folded.remove(i)
                render()
            }
        }
        row.setOnLongClickListener {
            showNodeMenu(i, level)
            true
        }
        return row
    }

    // ---- operations ----

    private fun showNodeMenu(i: Int, level: Int) {
        val items = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        fun add(label: String, action: () -> Unit) {
            items.add(label); actions.add(action)
        }
        add("この項目へ移動（エディタ）") { finishWithResult(i) }
        if (level >= 2) add("階層を上げる") { shiftSubtree(i, -1) }
        add("階層を下げる") { shiftSubtree(i, +1) }
        if (prevSibling(i, level) >= 0) add("上へ移動") { moveSubtree(i, up = true) }
        if (nextSibling(i, level) >= 0) add("下へ移動") { moveSubtree(i, up = false) }
        if (hasChildren(i)) {
            if (folded.contains(i)) add("子を開く") { folded.remove(i); render() }
            else add("子を閉じる") { folded.add(i); render() }
        }
        AlertDialog.Builder(this)
            .setTitle(nodeTitle(lines[i], level))
            .setItems(items.toTypedArray()) { _, which -> actions[which].invoke() }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun shiftSubtree(i: Int, delta: Int) {
        val end = subtreeEnd(i)
        for (j in i until end) {
            val l = nodeLevel(lines[j]) ?: continue
            val newLevel = (l + delta).coerceAtLeast(1)
            lines[j] = "-".repeat(newLevel) + nodeTitle(lines[j], l)
        }
        folded.clear()
        persist()
        render()
    }

    /** The previous sibling node's line index, or -1. */
    private fun prevSibling(i: Int, level: Int): Int {
        var j = i - 1
        while (j >= 0) {
            val l = nodeLevel(lines[j])
            if (l != null) {
                if (l < level) return -1
                if (l == level) return j
            }
            j--
        }
        return -1
    }

    /** The next sibling node's line index, or -1. */
    private fun nextSibling(i: Int, level: Int): Int {
        var j = subtreeEnd(i)
        while (j < lines.size) {
            val l = nodeLevel(lines[j])
            if (l != null) {
                if (l < level) return -1
                if (l == level) return j
            }
            j++
        }
        return -1
    }

    private fun moveSubtree(i: Int, up: Boolean) {
        val level = nodeLevel(lines[i]) ?: return
        val end = subtreeEnd(i)
        val mine = lines.subList(i, end).toList()
        if (up) {
            val sib = prevSibling(i, level)
            if (sib < 0) return
            val sibBlock = lines.subList(sib, i).toList()
            replaceRange(sib, end, mine + sibBlock)
        } else {
            val sib = nextSibling(i, level)
            if (sib < 0) return
            val sibEnd = subtreeEnd(sib)
            val sibBlock = lines.subList(sib, sibEnd).toList()
            replaceRange(i, sibEnd, sibBlock + mine)
        }
        folded.clear()
        persist()
        render()
    }

    private fun replaceRange(from: Int, until: Int, with: List<String>) {
        val tail = lines.subList(until, lines.size).toList()
        while (lines.size > from) lines.removeAt(lines.lastIndex)
        lines.addAll(with)
        lines.addAll(tail)
    }

    // ---- conversions ----

    private fun showConvertMenu() {
        AlertDialog.Builder(this)
            .setTitle("変換")
            .setItems(
                arrayOf(
                    "Markdown見出しへ変換（-の数が # の数）",
                    "Markdown見出しから変換（# の数が - の数）",
                    "TXT出力（字下げテキスト）"
                )
            ) { _, which ->
                when (which) {
                    0 -> confirmConvert("Markdown見出しへ変換しますか？") { toMarkdown() }
                    1 -> confirmConvert("Markdown見出しから変換しますか？") { fromMarkdown() }
                    2 -> exportTxt()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun confirmConvert(message: String, action: () -> Unit) {
        AlertDialog.Builder(this)
            .setMessage("$message\n編集画面に戻ってから「戻す」で取り消せます。")
            .setPositiveButton("変換する") { _, _ -> action() }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun toMarkdown() {
        for (j in lines.indices) {
            val l = nodeLevel(lines[j]) ?: continue
            lines[j] = "#".repeat(l) + " " + nodeTitle(lines[j], l)
        }
        folded.clear()
        persist()
        render()
    }

    private fun fromMarkdown() {
        val heading = Regex("^(#{1,6})\\s+(.*)$")
        for (j in lines.indices) {
            val m = heading.matchEntire(lines[j]) ?: continue
            lines[j] = "-".repeat(m.groupValues[1].length) + m.groupValues[2]
        }
        folded.clear()
        persist()
        render()
    }

    private fun exportTxt() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, docName.substringBeforeLast('.') + "_outline.txt")
        }
        startActivityForResult(intent, REQUEST_EXPORT_TXT)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_EXPORT_TXT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val out = StringBuilder()
        for (line in lines) {
            val l = nodeLevel(line)
            if (l == null) {
                out.append(line).append('\n')
            } else {
                out.append("　".repeat(l - 1)).append(nodeTitle(line, l)).append('\n')
            }
        }
        try {
            // Null stream = nothing written; the success
            // toast used to fire anyway (audit 2026-11-29).
            val stream = contentResolver.openOutputStream(uri, "wt")
                ?: throw java.io.IOException("no output stream")
            stream.use {
                it.write(out.toString().toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(this, "TXTを出力しました", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "出力できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val REQUEST_EXPORT_TXT = 51
    }
}
