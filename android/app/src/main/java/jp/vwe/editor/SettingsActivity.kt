package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * The settings screen (spec item 142): every
 * app-wide setting in one place, reached from the
 * main menu — fonts (with the fonts folder and
 * font import), the editor's display, the poem
 * defaults, the calculator defaults, and the
 * storage folder. It writes the same preference
 * keys the modes have always used, so nothing
 * about the stored state changes; mode-specific
 * editing and functions stay in their modes.
 */
class SettingsActivity : Activity() {

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun prefs() = Prefs.get(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(24))
            setBackgroundColor(Color.WHITE)
        }
        // A way back on the screen itself (audit 2026-11-28: this
        // screen had no back or home button at all).
        content.addView(plainButton("戻る").apply {
            setOnClickListener { finish() }
        })
        buildFonts(content)
        buildDisplay(content)
        buildPoem(content)
        buildCalc(content)
        buildStorage(content)
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.WHITE)
            addView(content)
        }
        setContentView(scroll)
        // The editor's 表示 / 書体 menu items name their section:
        // land on it instead of the top of the whole screen.
        val target = when (intent.getStringExtra(EXTRA_SECTION)) {
            "font" -> fontSectionView
            "display" -> displaySectionView
            else -> null
        }
        if (target != null) {
            scroll.post { scroll.scrollTo(0, target.top) }
        }
    }

    private var fontSectionView: View? = null
    private var displaySectionView: View? = null

    // ---- shared row builders ----

    private fun sectionLabel(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 15f
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.BLACK)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(8), dp(16), dp(8), dp(8)) }
    }

    private fun plainButton(label: String): Button = Button(this).apply {
        text = label
        textSize = 16f
        setTextColor(Color.BLACK)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(16), dp(4), dp(16), dp(4)) }
    }

    private fun checkRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit): CheckBox =
        CheckBox(this).apply {
            text = label
            textSize = 16f
            setTextColor(Color.BLACK)
            isChecked = checked
            setPadding(dp(16), dp(6), dp(16), dp(6))
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }

    private fun stepperRow(
        parent: LinearLayout, label: String, initial: String,
        onStep: (Int) -> String
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(2), dp(16), dp(2))
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 16f
            setTextColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        val value = TextView(this).apply {
            text = initial
            textSize = 16f
            setTextColor(Color.BLACK)
            setPadding(dp(10), 0, dp(10), 0)
        }
        row.addView(Button(this).apply {
            text = "－"
            setOnClickListener { value.text = onStep(-1) }
        })
        row.addView(value)
        row.addView(Button(this).apply {
            text = "＋"
            setOnClickListener { value.text = onStep(1) }
        })
        parent.addView(row)
    }

    private fun note(parent: LinearLayout, text: String) {
        parent.addView(TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(dp(16), dp(2), dp(16), dp(6))
        })
    }

    // ---- fonts ----

    private fun editorFontLabel(): String {
        val p = prefs()
        val kind = p.getString("font_kind", "bundled-serif")
        BundledFonts.entry(kind ?: "")?.let { return it.label }
        return when (kind) {
            "sans" -> "ゴシック（標準）"
            "mono" -> "等幅（標準）"
            "system" -> "端末フォント（${File(p.getString("font_path", "") ?: "").name}）"
            "custom" -> "独自フォント（${p.getString("font_path", "") ?: ""}）"
            else -> "明朝（Zen Old Mincho）"
        }
    }

    private fun buildFonts(parent: LinearLayout) {
        val label = sectionLabel("フォント")
        fontSectionView = label
        parent.addView(label)
        parent.addView(plainButton("原稿の書体: ${editorFontLabel()}").apply {
            setOnClickListener { showEditorFontDialog() }
        })
        parent.addView(checkRow(
            "原稿を太字にする", prefs().getBoolean("font_bold", false)
        ) { on -> prefs().edit().putBoolean("font_bold", on).apply() })
        parent.addView(checkRow(
            "原稿を斜体にする", prefs().getBoolean("font_italic", false)
        ) { on -> prefs().edit().putBoolean("font_italic", on).apply() })
        parent.addView(plainButton("歌の書体: ${poemFontLabel()}").apply {
            setOnClickListener { showPoemFontDialog() }
        })
        parent.addView(TextView(this).apply {
            text = "作品ごとに書体を指定した場合は、そちらが優先されます"
            textSize = 13f
            setPadding(dp(8), 0, dp(8), dp(4))
        })
        parent.addView(checkRow(
            "歌を太字にする", prefs().getBoolean("poem_font_bold", false)
        ) { on -> prefs().edit().putBoolean("poem_font_bold", on).apply() })
        parent.addView(checkRow(
            "共有に #SCRIPTORIUM を付ける",
            prefs().getBoolean("share_scriptorium_tag", true)
        ) { on -> prefs().edit().putBoolean("share_scriptorium_tag", on).apply() })
    }

    private fun showEditorFontDialog() {
        val sysFonts = systemFontEntries()
        val folderFonts = customFolderFonts()
        val hasTree = prefs().getString("font_tree_uri", null) != null
        // The bundled set leads (item 171), then the
        // generic families, then the doors to fonts
        // outside the APK.
        val bundled = BundledFonts.ENTRIES
        val families = mutableListOf<String>()
        families += bundled.map { it.label }
        families += "ゴシック（標準）"
        families += "等幅（標準）"
        val systemIndex = families.size
        families += "端末フォント…"
        val storedIndex = families.size
        families += "取り込まれたフォント…"
        val folderIndex = if (folderFonts.isNotEmpty()) {
            families += "独自フォント…"
            families.size - 1
        } else -1
        val fileIndex = families.size
        families += "フォントファイルを選ぶ"
        val treeIndex = families.size
        families += if (hasTree) "fontsフォルダーを変更…" else "fontsフォルダーを指定…"
        AlertDialog.Builder(this)
            .setTitle("原稿の書体")
            .setItems(families.toTypedArray()) { _, which ->
                when {
                    which < bundled.size ->
                        setEditorFont(bundled[which].spec, null)
                    which == bundled.size -> setEditorFont("sans", null)
                    which == bundled.size + 1 -> setEditorFont("mono", null)
                    which == systemIndex -> showSystemFontDialog(sysFonts) { f ->
                        setEditorFont("system", f.absolutePath)
                    }
                    which == storedIndex ->
                        showStoredFontDialog { name ->
                            setEditorFont("custom", name)
                        }
                    which == folderIndex -> {
                        AlertDialog.Builder(this)
                            .setTitle("独自フォント")
                            .setItems(folderFonts.map { it.first }.toTypedArray()) { _, w ->
                                applyCustomFont(folderFonts[w].first, folderFonts[w].second)
                                recreate()
                            }
                            .setNegativeButton("やめる", null)
                            .show()
                    }
                    which == fileIndex -> {
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                        @Suppress("DEPRECATION")
                        startActivityForResult(intent, REQUEST_FONT_FILE)
                    }
                    which == treeIndex -> {
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                        @Suppress("DEPRECATION")
                        startActivityForResult(intent, REQUEST_FONT_TREE)
                    }
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun setEditorFont(kind: String, path: String?) {
        val e = prefs().edit().putString("font_kind", kind)
        if (path != null) e.putString("font_path", path)
        e.apply()
        recreate()
    }

    private fun poemFontLabel(): String {
        val spec = prefs().getString("poem_font_kind", "bundled-serif") ?: "bundled-serif"
        BundledFonts.entry(spec)?.let { return it.label }
        return when (spec) {
            "serif" -> "明朝（標準）"
            "sans" -> "ゴシック（標準）"
            "mono" -> "等幅（標準）"
            else -> when {
                spec.startsWith("custom:") ->
                    "独自フォント（${spec.removePrefix("custom:")}）"
                spec.startsWith("file:") ->
                    "端末フォント（${spec.removePrefix("file:")}）"
                else -> "明朝（Zen Old Mincho）"
            }
        }
    }

    private fun setPoemFont(spec: String) {
        prefs().edit().putString("poem_font_kind", spec).apply()
        recreate()
    }

    /** The poem font choices are the manuscript font
     *  choices (YNGMT 2026-11-29, item 157): this dialog
     *  used to stop at the bundled pair, the platform
     *  aliases and the device fonts, so a font placed in
     *  the designated folder — a kaisho face, say — could
     *  be picked for manuscripts but never for poems. The
     *  folder fonts, the file pick and the folder
     *  designation are all here now, through the same
     *  import path. */
    private fun showPoemFontDialog() {
        val folderFonts = customFolderFonts()
        val hasTree = prefs().getString("font_tree_uri", null) != null
        val base = BundledFonts.ENTRIES.map { it.label to it.spec } + listOf(
            "明朝（標準）" to "serif",
            "ゴシック（標準）" to "sans",
            "等幅（標準）" to "mono"
        )
        val labels = mutableListOf<String>()
        labels += base.map { it.first }
        val systemIndex = labels.size
        labels += "端末フォント…"
        val storedIndex = labels.size
        labels += "取り込まれたフォント…"
        val folderIndex = if (folderFonts.isNotEmpty()) {
            labels += "独自フォント…"
            labels.size - 1
        } else -1
        labels += "フォントファイルを選ぶ"
        val fileIndex = labels.size - 1
        labels += if (hasTree) "fontsフォルダーを変更…" else "fontsフォルダーを指定…"
        val treeIndex = labels.size - 1
        AlertDialog.Builder(this)
            .setTitle("歌の書体")
            .setItems(labels.toTypedArray()) { _, which ->
                when {
                    which < base.size ->
                        setPoemFont(base[which].second)
                    which == systemIndex ->
                        showSystemFontDialog(systemFontEntries()) { f ->
                            // The full path, as the editor's
                            // pick saves it (item 159): saving
                            // only the name made the poem side
                            // look in /system/fonts even when
                            // the font lives in /product/fonts.
                            setPoemFont("file:${f.absolutePath}")
                        }
                    which == storedIndex ->
                        showStoredFontDialog { name ->
                            setPoemFont("custom:$name")
                        }
                    which == folderIndex -> {
                        AlertDialog.Builder(this)
                            .setTitle("独自フォント")
                            .setItems(folderFonts.map { it.first }.toTypedArray()) { _, w ->
                                importFontVerified(folderFonts[w].first, folderFonts[w].second)
                                    ?.let { setPoemFont("custom:$it") }
                            }
                            .setNegativeButton("やめる", null)
                            .show()
                    }
                    which == fileIndex -> {
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                        @Suppress("DEPRECATION")
                        startActivityForResult(intent, REQUEST_POEM_FONT_FILE)
                    }
                    which == treeIndex -> {
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                        @Suppress("DEPRECATION")
                        startActivityForResult(intent, REQUEST_POEM_FONT_TREE)
                    }
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun showSystemFontDialog(
        fonts: List<Pair<String, File>>, onPick: (File) -> Unit
    ) {
        if (fonts.isEmpty()) {
            AlertDialog.Builder(this)
                .setMessage("端末フォントが見つかりません")
                .setPositiveButton("閉じる", null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("端末フォント")
            .setItems(fonts.map { it.first }.toTypedArray()) { _, which ->
                onPick(fonts[which].second)
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** The device's font families, the regular face of
     *  each. (The comment used to say this mirrors a copy
     *  in EditorActivity; that copy no longer exists —
     *  this is the only implementation, audit 2026-11-29.) */
    private fun systemFontEntries(): List<Pair<String, File>> {
        if (Build.VERSION.SDK_INT < 29) return emptyList()
        val byLabel = linkedMapOf<String, File>()
        val weightByLabel = hashMapOf<String, Int>()
        try {
            for (font in android.graphics.fonts.SystemFonts.getAvailableFonts()) {
                val file = font.file ?: continue
                val base = file.nameWithoutExtension
                val label = base.substringBefore('-')
                if (label.contains("Emoji")) continue
                val weight = try { font.style.weight } catch (t: Throwable) { 400 }
                val existing = byLabel[label]
                val better = when {
                    existing == null -> true
                    base.contains("Regular") && !existing.name.contains("Regular") -> true
                    !existing.name.contains("Regular") && !base.contains("Regular") &&
                        kotlin.math.abs(weight - 400) <
                        kotlin.math.abs((weightByLabel[label] ?: 400) - 400) -> true
                    else -> false
                }
                if (better) {
                    byLabel[label] = file
                    weightByLabel[label] = weight
                }
            }
        } catch (t: Throwable) {
            recordCrash(this, t)
        }
        fun priority(label: String): Int = when {
            label.contains("CJK") || label.endsWith("JP") -> 0
            label.startsWith("NotoSerif") || label.startsWith("NotoSans") -> 1
            else -> 2
        }
        return byLabel.entries
            .sortedWith(compareBy<Map.Entry<String, File>> { priority(it.key) }.thenBy { it.key })
            .map { it.key to it.value }
    }

    /** Fonts in the designated fonts folder. */
    private fun customFolderFonts(): List<Pair<String, Uri>> {
        val treeString = prefs().getString("font_tree_uri", null) ?: return emptyList()
        val tree = Uri.parse(treeString)
        val result = mutableListOf<Pair<String, Uri>>()
        try {
            val docId = DocumentsContract.getTreeDocumentId(tree)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                ),
                null, null, null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    if (cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    val lower = name.lowercase()
                    if (lower.endsWith(".ttf") || lower.endsWith(".otf") || lower.endsWith(".ttc")) {
                        result.add(name to DocumentsContract.buildDocumentUriUsingTree(tree, id))
                    }
                }
            }
        } catch (t: Throwable) {
            recordCrash(this, t)
        }
        return result.sortedBy { it.first.lowercase() }
    }

    /** The display name of a picked document, for naming
     *  the imported font after its own file. */
    private fun displayNameOf(uri: Uri): String {
        var name = "custom.ttf"
        try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(
                    android.provider.OpenableColumns.DISPLAY_NAME
                )
                if (idx >= 0 && cursor.moveToFirst()) {
                    cursor.getString(idx)?.let { name = it }
                }
            }
        } catch (t: Throwable) {
            recordCrash(this, t)
        }
        return name
    }

    /** Imports a font from a Uri into the app font store
     *  under a name derived from its own file name, and
     *  returns the stored name (null on failure). One import
     *  path for the editor font and the poem font alike
     *  (item 157); the file-pick path used to save every
     *  font as "custom.ttf", silently overwriting the
     *  previous one. */
    private fun importFont(displayName: String, uri: Uri): String? {
        return try {
            val lower = displayName.lowercase()
            val ext = when {
                lower.endsWith(".otf") -> ".otf"
                lower.endsWith(".ttc") -> ".ttc"
                else -> ".ttf"
            }
            // The font keeps its own name (item 159): the
            // old rule rewrote every non-ASCII character to
            // "_", so a font named in kanji lost its name at
            // import （楷書体.ttf became ___.ttf) and different
            // fonts collapsed onto look-alike names. Only
            // the characters a file name cannot hold are
            // replaced.
            val safe = displayName
                .map { ch -> if (ch < ' ' || ch in "\\/:*?\"<>|") '_' else ch }
                .joinToString("")
                .removeSuffix(".ttf").removeSuffix(".otf").removeSuffix(".ttc")
                .removeSuffix(".TTF").removeSuffix(".OTF").removeSuffix(".TTC")
                .ifBlank { "custom" }
            val dir = File(filesDir, "fonts").apply { mkdirs() }
            val dest = File(dir, safe + ext)
            val input = contentResolver.openInputStream(uri) ?: return null
            input.use { inp ->
                dest.outputStream().use { out -> inp.copyTo(out) }
            }
            try {
                Storage.writeFontBytes(this, dest.name, dest.readBytes())
            } catch (t: Throwable) {
            }
            dest.name
        } catch (t: Throwable) {
            recordCrash(this, t)
            null
        }
    }

    /** Import a font and read it back before believing
     *  it (item 160): importFont used to fail silently —
     *  a null return just closed the dialog with the
     *  setting unchanged and no word to the user, and a
     *  spec could be saved for bytes that were never
     *  stored. That silence is how the settings font
     *  door diverged from the poem screen's own door,
     *  which picks fonts already in the store. */
    private fun importFontVerified(displayName: String, uri: Uri): String? {
        val name = importFont(displayName, uri)
        val ok = name != null &&
            Storage.readFontBytes(this, name)
                ?.let { FontGuard.looksLikeFont(it) } == true
        if (!ok) {
            Toast.makeText(
                this, "フォントを取り込めませんでした", Toast.LENGTH_SHORT
            ).show()
            return null
        }
        return name
    }

    /** Fonts already in the app font store, picked by
     *  their stored name — the same list, and the same
     *  "custom:<name>" spec, that the poem screen's own
     *  font dialog offers (item 160). The settings
     *  dialogs used to offer only re-import from a
     *  folder or a file, so the two doors produced
     *  different specs for the same font. */
    private fun showStoredFontDialog(onPick: (String) -> Unit) {
        val names = try {
            Storage.listFontNames(this)
        } catch (t: Throwable) {
            emptyList()
        }
        if (names.isEmpty()) {
            Toast.makeText(
                this, "取り込まれたフォントがありません", Toast.LENGTH_SHORT
            ).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("取り込まれたフォント")
            .setItems(
                names.map { it.substringBeforeLast('.') }.toTypedArray()
            ) { _, w -> onPick(names[w]) }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** Copy a folder font in as the editor's own font. */
    private fun applyCustomFont(displayName: String, uri: Uri) {
        importFontVerified(displayName, uri)?.let { setEditorFont("custom", it) }
    }

    // ---- display ----

    private fun buildDisplay(parent: LinearLayout) {
        val label = sectionLabel("表示")
        displaySectionView = label
        parent.addView(label)
        stepperRow(parent, "文字の大きさ",
            "${prefs().getFloat("disp_size", 24f).toInt()} sp") { d ->
            val v = (prefs().getFloat("disp_size", 24f) + d).coerceIn(14f, 40f)
            prefs().edit().putFloat("disp_size", v).apply()
            "${v.toInt()} sp"
        }
        stepperRow(parent, "行間",
            "×${fmt2(prefs().getFloat("disp_pitch", VerticalEditorView.LINE_PITCH))}") { d ->
            val v = (prefs().getFloat("disp_pitch", VerticalEditorView.LINE_PITCH) +
                0.05f * d).coerceIn(1.20f, 2.60f)
            prefs().edit().putFloat("disp_pitch", v).apply()
            "×${fmt2(v)}"
        }
        stepperRow(parent, "字間",
            "×${fmt2(prefs().getFloat("disp_spacing", 1.12f))}") { d ->
            val v = (prefs().getFloat("disp_spacing", 1.12f) +
                0.02f * d).coerceIn(1.00f, 1.40f)
            prefs().edit().putFloat("disp_spacing", v).apply()
            "×${fmt2(v)}"
        }
        parent.addView(checkRow(
            "原稿用紙グリッド", prefs().getBoolean("genkou_grid", false)
        ) { on -> prefs().edit().putBoolean("genkou_grid", on).apply() })
        parent.addView(checkRow(
            "段番号を表示", prefs().getBoolean("column_numbers", true)
        ) { on -> prefs().edit().putBoolean("column_numbers", on).apply() })
        val openPosLabels = listOf(
            "last" to "前回の位置", "end" to "文末", "start" to "文頭"
        )
        val curOpenPos = prefs().getString("open_position", "last") ?: "last"
        val curOpenLabel = openPosLabels.firstOrNull {
            it.first == curOpenPos
        }?.second ?: "前回の位置"
        parent.addView(plainButton("開く位置: $curOpenLabel").apply {
            setOnClickListener {
                AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("原稿を開く位置")
                    .setSingleChoiceItems(
                        openPosLabels.map { it.second }.toTypedArray(),
                        openPosLabels.indexOfFirst {
                            it.first == curOpenPos
                        }.coerceAtLeast(0)
                    ) { dialog, which ->
                        prefs().edit().putString(
                            "open_position", openPosLabels[which].first
                        ).apply()
                        dialog.dismiss()
                        recreate()
                    }
                    .setNegativeButton("やめる", null)
                    .show()
            }
        })
        parent.addView(checkRow(
            "括弧の自動補完", prefs().getBoolean("assist_brackets", true)
        ) { on -> prefs().edit().putBoolean("assist_brackets", on).apply() })
        parent.addView(checkRow(
            "電子ペーパー最適化（残像対策の全体更新）", EInk.isEnabled(this)
        ) { on -> EInk.setEnabled(this, on) })
        stepperRow(parent, "全体更新の間隔",
            "${EInk.fullEvery(this)} 回") { d ->
            EInk.setFullEvery(this, EInk.fullEvery(this) + 2 * d)
            "${EInk.fullEvery(this)} 回"
        }
    }

    private fun fmt2(v: Float): String =
        String.format(java.util.Locale.US, "%.2f", v)

    // ---- poems ----

    private fun buildPoem(parent: LinearLayout) {
        parent.addView(sectionLabel("短歌・俳句・川柳"))
        val horizontal = prefs().getBoolean("poem_horizontal", false)
        parent.addView(plainButton(
            "鑑賞の既定の向き: ${if (horizontal) "横書き" else "縦書き"}"
        ).apply {
            setOnClickListener {
                prefs().edit()
                    .putBoolean("poem_horizontal", !horizontal).apply()
                recreate()
            }
        })
        val sortLabels = PoemStore.SORT_OPTIONS
        val curSort = prefs().getString("poem_sort", "created_desc") ?: "created_desc"
        val curLabel = sortLabels.firstOrNull { it.first == curSort }?.second
            ?: "作成日順（新しいものから）"
        parent.addView(plainButton("一覧の並び順: $curLabel").apply {
            setOnClickListener {
                AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("作品の並び順")
                    .setSingleChoiceItems(
                        sortLabels.map { it.second }.toTypedArray(),
                        sortLabels.indexOfFirst { it.first == curSort }.coerceAtLeast(0)
                    ) { dialog, which ->
                        prefs().edit()
                            .putString("poem_sort", sortLabels[which].first).apply()
                        dialog.dismiss()
                        recreate()
                    }
                    .setNegativeButton("やめる", null)
                    .show()
            }
        })
        note(parent, "作品ごとの書体や向きは、これまで通り各画面で変えられます。")
    }

    // ---- calculator ----

    private fun buildCalc(parent: LinearLayout) {
        parent.addView(sectionLabel("電卓"))
        val rpn = prefs().getBoolean("calc_rpn", false)
        parent.addView(plainButton(
            "起動時の記法: ${if (rpn) "RPN" else "中置記法"}"
        ).apply {
            setOnClickListener {
                prefs().edit().putBoolean("calc_rpn", !rpn).apply()
                recreate()
            }
        })
        val deg = prefs().getBoolean("calc_deg", true)
        parent.addView(plainButton(
            "角度の単位: ${if (deg) "DEG（度）" else "RAD（弧度）"}"
        ).apply {
            setOnClickListener {
                prefs().edit().putBoolean("calc_deg", !deg).apply()
                recreate()
            }
        })
    }

    // ---- storage folder ----

    private fun buildStorage(parent: LinearLayout) {
        parent.addView(sectionLabel("保存場所"))
        val granted = Storage.documentsHomeGranted()
        val set = Storage.docsTreeUri(this) != null
        note(
            parent,
            when {
                granted ->
                    "保存先はDocuments/SCRIPTORIUMです。" +
                        "原稿も設定も、すべてこのフォルダにあります。"
                set -> "保存先フォルダは設定済みです（Documents/SCRIPTORIUM）。"
                else -> "保存先フォルダは未設定です（アプリ内の保存領域を使っています）。"
            }
        )
        if (!granted) {
            note(
                parent,
                "原稿や各モードのデータをDocuments/SCRIPTORIUMに集めるには、" +
                    "すべてのファイルへのアクセス許可が必要です。" +
                    "許可すると、今あるファイルは自動で引っ越します。"
            )
            parent.addView(plainButton("すべてのファイルへのアクセスを許可する").apply {
                setOnClickListener {
                    try {
                        startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:$packageName")
                            )
                        )
                    } catch (e: Exception) {
                        try {
                            startActivity(
                                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                            )
                        } catch (e2: Exception) {
                        }
                    }
                }
            })
        }
        parent.addView(plainButton("保存先フォルダを変更する").apply {
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    )
                    try {
                        putExtra(
                            DocumentsContract.EXTRA_INITIAL_URI,
                            Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADocuments")
                        )
                    } catch (e: Exception) {
                    }
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQUEST_DOCS_TREE)
            }
        })
        note(parent, "フォルダを変えても、設定とフォントは新しいフォルダに引き継がれます。")
    }

    override fun onResume() {
        super.onResume()
        // Returning from the all-files access screen: rebuild once
        // when the grant state changed, so the storage section
        // shows the new state (item 205).
        val granted = Storage.documentsHomeGranted()
        if (granted != prefs().getBoolean("storage_granted_seen", false)) {
            prefs().edit().putBoolean("storage_granted_seen", granted).apply()
            recreate()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQUEST_FONT_TREE -> {
                val treeUri = data?.data ?: return
                try {
                    contentResolver.takePersistableUriPermission(
                        treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                    prefs().edit()
                        .putString("font_tree_uri", treeUri.toString()).apply()
                    showEditorFontDialog()
                } catch (t: Throwable) {
                    recordCrash(this, t)
                }
            }
            REQUEST_FONT_FILE -> {
                val uri = data?.data ?: return
                importFontVerified(displayNameOf(uri), uri)
                    ?.let { setEditorFont("custom", it) }
            }
            REQUEST_POEM_FONT_FILE -> {
                val uri = data?.data ?: return
                importFontVerified(displayNameOf(uri), uri)
                    ?.let { setPoemFont("custom:$it") }
            }
            REQUEST_POEM_FONT_TREE -> {
                val treeUri = data?.data ?: return
                try {
                    contentResolver.takePersistableUriPermission(
                        treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                    prefs().edit()
                        .putString("font_tree_uri", treeUri.toString()).apply()
                    showPoemFontDialog()
                } catch (t: Throwable) {
                    recordCrash(this, t)
                }
            }
            REQUEST_DOCS_TREE -> {
                val treeUri = data?.data ?: return
                try {
                    val flags = data.flags and (
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        )
                    if (flags != 0) {
                        contentResolver.takePersistableUriPermission(treeUri, flags)
                    }
                    // The folder-switch carry-over (item
                    // 113): the one shared procedure in
                    // Storage, as on the home screen.
                    Storage.adoptDocsTree(this, treeUri)
                } catch (t: Throwable) {
                    recordCrash(this, t)
                }
                recreate()
            }
        }
    }

    companion object {
        const val EXTRA_SECTION = "section"
        private const val REQUEST_FONT_FILE = 41
        private const val REQUEST_FONT_TREE = 42
        private const val REQUEST_DOCS_TREE = 43
        private const val REQUEST_POEM_FONT_FILE = 44
        private const val REQUEST_POEM_FONT_TREE = 45
    }
}
