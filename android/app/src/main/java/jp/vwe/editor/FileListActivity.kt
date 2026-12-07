package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Manuscript list, grouped the way the SCRIPTORIUM folder is organised:
 *  自動保存 (autosaved working manuscripts), 確定 (copies the user saved),
 *  旧版 (previous final copies, kept instead of overwritten), then files
 *  opened from elsewhere on the device, and new-file creation. */
class FileListActivity : Activity() {

    private sealed interface Row {
        object Pick : Row
        data class Header(val label: String) : Row
        data class Internal(val file: File) : Row
        data class AutoDoc(val uri: String, val name: String) : Row
        data class SavedDoc(val uri: String, val name: String) : Row
        data class SavedFile(val file: File) : Row
        data class History(val entry: Storage.HistoryEntry) : Row
        data class External(val uri: String, val name: String) : Row
        object New : Row
    }

    private var rows: List<Row> = emptyList()
    private lateinit var list: ListView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A header like every other child screen's: this
        // was the one screen with no on-screen way back,
        // only the system Back key (audit 2026-11-29).
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@FileListActivity).apply {
                text = "作品一覧"
                textSize = 20f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(ModeNav.button(this@FileListActivity))
            addView(Button(this@FileListActivity).apply {
                text = "戻る"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { finish() }
            })
        })
        list = ListView(this)
        root.addView(
            list,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
        setContentView(root)
        refresh()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun countOf(bytes: ByteArray?): Int =
        if (bytes == null) 0 else try { Counts.count(Encodings.decode(bytes).text) } catch (e: Exception) { 0 }

    private fun refresh() {
        // Character counts the editor recorded when it saved
        // (state charCounts, item 156): rows with a recorded
        // count no longer read the whole manuscript just to
        // label the row (audit 2026-11-28, efficiency). The
        // full read remains the fallback.
        val recorded = Storage.loadState(this).charCounts
        fun countForUri(uri: Uri): Int =
            recorded[uri.toString()] ?: countOf(Storage.readTreeDoc(this, uri))
        fun countForFile(f: File): Int {
            val docsPath = Storage.docsDir(this).absolutePath
            val rel = if (f.absolutePath.startsWith("$docsPath/")) {
                f.absolutePath.removePrefix("$docsPath/")
            } else f.absolutePath
            return recorded[rel] ?: recorded[f.name]
                ?: try { Counts.count(Encodings.decode(f.readBytes()).text) }
                   catch (e: Exception) { 0 }
        }
        val fmt = SimpleDateFormat("MM/dd HH:mm", Locale.JAPAN)
        val built = mutableListOf<Row>()
        val labels = mutableListOf<String>()
        fun add(row: Row, label: String) {
            built.add(row)
            labels.add(label)
        }
        add(Row.Pick, "端末内のファイルを開く（.txt / .md / .epub など）")

        val treeMode = Storage.docsTreeUri(this) != null
        if (treeMode) {
            val auto = Storage.listTreeDocs(this, Storage.FOLDER_AUTO)
            if (auto.isNotEmpty()) {
                add(Row.Header("自動保存"), "― 自動保存 ―")
                for (e in auto) {
                    val count = countForUri(e.uri)
                    val whenText = if (e.modified > 0) fmt.format(Date(e.modified)) else ""
                    add(Row.AutoDoc(e.uri.toString(), e.name), "${e.name}　${count}字　$whenText")
                }
            }
            val saved = Storage.listSavedDocs(this)
            if (saved.isNotEmpty()) {
                add(Row.Header("確定"), "― 確定 ―")
                for (e in saved) {
                    val count = countForUri(e.uri)
                    add(Row.SavedDoc(e.uri.toString(), e.name), "${e.name}　${count}字")
                }
            }
            val grantedRootDocs = Storage.listTreeRootDocs(this)
            if (grantedRootDocs.isNotEmpty()) {
                add(Row.Header("選んだフォルダ直下"), "― 選んだフォルダ直下 ―")
                for (e in grantedRootDocs) {
                    val count = countForUri(e.uri)
                    val whenText = if (e.modified > 0) fmt.format(Date(e.modified)) else ""
                    add(Row.AutoDoc(e.uri.toString(), e.name), "${e.name}　${count}字　$whenText")
                }
            }
            val rootDocs = Storage.listContainerRootDocs(this)
            if (rootDocs.isNotEmpty()) {
                add(Row.Header("フォルダ直下"), "― フォルダ直下 ―")
                for (e in rootDocs) {
                    val count = countForUri(e.uri)
                    val whenText = if (e.modified > 0) fmt.format(Date(e.modified)) else ""
                    add(Row.AutoDoc(e.uri.toString(), e.name), "${e.name}　${count}字　$whenText")
                }
            }
        } else {
            val files = Storage.listManuscripts(this)
            if (files.isNotEmpty()) {
                add(Row.Header("自動保存"), "― 自動保存 ―")
                for (f in files) {
                    val count = countForFile(f)
                    add(Row.Internal(f), "${f.name}　${count}字　${fmt.format(Date(f.lastModified()))}")
                }
            }
            val savedFiles = Storage.listSavedFiles(this)
            if (savedFiles.isNotEmpty()) {
                add(Row.Header("確定"), "― 確定 ―")
                for (f in savedFiles) {
                    val count = countForFile(f)
                    add(Row.SavedFile(f), "${f.name}　${count}字")
                }
            }
        }

        val history = Storage.listHistory(this)
        if (history.isNotEmpty()) {
            add(Row.Header("旧版"), "― 旧版 ―")
            for (h in history) {
                add(Row.History(h), h.label)
            }
        }

        val externals = Storage.externalFiles(this)
        if (externals.isNotEmpty()) {
            add(Row.Header("外部ファイル"), "― 外部ファイル ―")
            for ((uri, name) in externals) {
                add(Row.External(uri, name), "$name（外部ファイル）")
            }
        }

        add(Row.New, "＋ 新規作成")
        rows = built
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        list.setOnItemClickListener { _, _, position, _ ->
            when (val row = rows[position]) {
                Row.Pick -> {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        addFlags(
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                        )
                    }
                    @Suppress("DEPRECATION")
                    startActivityForResult(intent, REQUEST_OPEN)
                }
                is Row.Header -> Unit
                is Row.Internal -> openEditor(row.file.name, null)
                is Row.AutoDoc -> openEditor(null, row.uri)
                is Row.SavedDoc -> openSavedAsWorkingCopy(row.name, Storage.readTreeDoc(this, Uri.parse(row.uri)))
                is Row.SavedFile -> {
                    val bytes = try { row.file.readBytes() } catch (e: Exception) { null }
                    openSavedAsWorkingCopy(row.file.name, bytes)
                }
                is Row.History -> confirmRestore(row.entry)
                is Row.External -> openEditor(null, row.uri)
                Row.New -> {
                    val docUri = Storage.createManuscriptDoc(this, "無題")
                    if (docUri != null) {
                        openEditor(null, docUri.toString())
                    } else {
                        val f = Storage.uniqueNewFile(this, "無題")
                        f.writeText("", Charsets.UTF_8)
                        openEditor(f.name, null)
                    }
                }
            }
        }
        // Long-press a manuscript to rename it: the file name is the
        // writer's to choose.
        list.setOnItemLongClickListener { _, _, position, _ ->
            when (val row = rows[position]) {
                is Row.Internal -> { showRenameDialog(row.file.name) { base -> renameInternal(row.file, base) }; true }
                is Row.AutoDoc -> { showRenameDialog(row.name) { base -> renameDoc(row.uri, row.name, base) }; true }
                else -> false
            }
        }
    }

    private fun showRenameDialog(currentName: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(currentName.substringBeforeLast('.', currentName))
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("ファイル名を変更")
            .setView(input)
            .setPositiveButton("変更") { _, _ ->
                val base = Storage.cleanBaseName(input.text.toString())
                if (base == null) {
                    Toast.makeText(this, "使えない名前です", Toast.LENGTH_SHORT).show()
                } else {
                    onOk(base)
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun renameInternal(file: File, base: String) {
        val ext = if (file.name.contains('.')) "." + file.name.substringAfterLast('.') else ".txt"
        val target = File(file.parentFile, base + ext)
        if (target.exists()) {
            Toast.makeText(this, "同名のファイルがあります", Toast.LENGTH_SHORT).show()
            return
        }
        if (file.renameTo(target)) {
            val state = Storage.loadState(this)
            if (state.currentFile == file.name) {
                state.positions[target.name] = state.positions[file.name] ?: 0
                state.currentFile = target.name
                Storage.saveState(this, state)
            }
            refresh()
        } else {
            Toast.makeText(this, "名前を変更できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun renameDoc(uriString: String, oldName: String, base: String) {
        val ext = if (oldName.contains('.')) "." + oldName.substringAfterLast('.') else ".txt"
        val newName = base + ext
        if (Storage.listTreeDocs(this, Storage.FOLDER_AUTO).any { it.name == newName }) {
            Toast.makeText(this, "同名のファイルがあります", Toast.LENGTH_SHORT).show()
            return
        }
        val newUri = Storage.renameTreeDoc(this, Uri.parse(uriString), newName)
        if (newUri != null) {
            val state = Storage.loadState(this)
            if (state.currentUri == uriString) {
                state.positions[newUri.toString()] = state.positions[uriString] ?: 0
                state.currentUri = newUri.toString()
                Storage.saveState(this, state)
            }
            refresh()
        } else {
            Toast.makeText(this, "名前を変更できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    /** A 確定 copy is final: opening it starts a working copy in 自動保存
     *  so the final copy itself is never edited. */
    private fun openSavedAsWorkingCopy(name: String, bytes: ByteArray?) {
        if (bytes == null) {
            Toast.makeText(this, "読み込めませんでした", Toast.LENGTH_SHORT).show()
            return
        }
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "txt")
        val docUri = if (Storage.docsTreeUri(this) != null) {
            val unique = Storage.uniqueTreeName(this, Storage.FOLDER_AUTO, base, ".$ext")
            Storage.createTreeDoc(this, Storage.FOLDER_AUTO, unique, bytes)
        } else null
        if (docUri != null) {
            openEditor(null, docUri.toString())
        } else {
            val f = Storage.uniqueNewFile(this, base)
            try {
                f.writeBytes(bytes)
                openEditor(f.name, null)
            } catch (e: Exception) {
                Toast.makeText(this, "開けませんでした", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Restore an 旧版 entry as a fresh working manuscript in 自動保存. */
    private fun confirmRestore(entry: Storage.HistoryEntry) {
        AlertDialog.Builder(this)
            .setMessage("この旧版を自動保存に復元しますか\n${entry.label}")
            .setPositiveButton("復元する") { _, _ ->
                val bytes = Storage.readHistoryBytes(this, entry)
                if (bytes == null) {
                    Toast.makeText(this, "読み込めませんでした", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val base = entry.manuscriptName.substringBeforeLast('.', entry.manuscriptName)
                val ext = entry.manuscriptName.substringAfterLast('.', "txt")
                val docUri = if (Storage.docsTreeUri(this) != null) {
                    val unique = Storage.uniqueTreeName(this, Storage.FOLDER_AUTO, base, ".$ext")
                    Storage.createTreeDoc(this, Storage.FOLDER_AUTO, unique, bytes)
                } else null
                if (docUri != null) {
                    openEditor(null, docUri.toString())
                } else {
                    val f = Storage.uniqueNewFile(this, base)
                    try {
                        f.writeBytes(bytes)
                        openEditor(f.name, null)
                    } catch (e: Exception) {
                        Toast.makeText(this, "復元できませんでした", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun openEditor(fileName: String?, uri: String?) {
        val intent = Intent(this, EditorActivity::class.java)
        if (fileName != null) intent.putExtra(EditorActivity.EXTRA_FILE, fileName)
        if (uri != null) intent.putExtra(EditorActivity.EXTRA_URI, uri)
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        startActivity(intent)
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_OPEN || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            val flags = data.flags and (
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            if (flags != 0) {
                try {
                    contentResolver.takePersistableUriPermission(uri, flags)
                } catch (e: SecurityException) {
                    // Some providers grant less than asked; opening may still work now.
                }
            }
            val name = ExternalFiles.displayName(contentResolver, uri)
            if (ExternalFiles.isEpub(contentResolver, uri, name)) {
                importEpub(uri, name)
            } else {
                Storage.registerExternal(this, uri.toString(), name)
                openEditor(null, uri.toString())
            }
        } catch (t: Throwable) {
            recordCrash(this, t)
            Toast.makeText(this, "そのファイルは開けませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    /** An EPUB is imported: its text becomes a new manuscript of our own. */
    private fun importEpub(uri: Uri, name: String) {
        val text = ExternalFiles.extractEpubText(contentResolver, uri)
        val base = name.substringBeforeLast('.', name).ifBlank { "EPUB" }
        val docUri = Storage.createManuscriptDoc(this, base)
        if (docUri != null && Storage.writeTreeDoc(this, docUri, text.toByteArray(Charsets.UTF_8))) {
            openEditor(null, docUri.toString())
        } else {
            val f = Storage.uniqueNewFile(this, base)
            f.writeText(text, Charsets.UTF_8)
            openEditor(f.name, null)
        }
    }

    companion object {
        private const val REQUEST_OPEN = 7
    }
}
