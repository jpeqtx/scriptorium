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
import android.widget.ArrayAdapter
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

/**
 * Project （作品） screen (spec items 74-75): projects bind
 * manuscripts in order and carry materials. Manuscripts
 * are opened in the editor as they are; the project only
 * holds the order and the notes.
 */
class ProjectActivity : Activity() {

    companion object {
        const val EXTRA_PROJECT_ID = "project_id"
        private const val PREF_CURRENT_PROJECT = "current_project_id"
        private const val REQUEST_IMPORT = 2041
    }

    private lateinit var content: LinearLayout
    private var data = ProjectStore.Data()
    private var currentId: String? = null

    private val grey = Color.rgb(0x77, 0x77, 0x77)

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        data = ProjectStore.load(this)
        // Item 155: the binder is the workplace. Land in the
        // project he is working on — an explicit target first,
        // then the project he last had open — and only fall
        // back to the list when there is none. The list stays
        // one tap away inside the binder.
        val wanted = intent.getStringExtra(EXTRA_PROJECT_ID)
            ?: Prefs.get(this).getString(PREF_CURRENT_PROJECT, null)
        if (wanted != null && data.projects.any { it.id == wanted }) {
            currentId = wanted
            rememberProject(wanted)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@ProjectActivity).apply {
                text = "プロジェクト"
                textSize = 20f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            })
            addView(ModeNav.button(this@ProjectActivity))
            addView(Button(this@ProjectActivity).apply {
                text = "ホーム"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { goHome() }
            })
        })
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(24))
        }
        root.addView(ScrollView(this).apply { addView(content) })
        setContentView(root)
        render()
    }

    // ---- import (item 204) ----

    private fun pickImportFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, REQUEST_IMPORT)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_IMPORT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val bytes = try {
            contentResolver.openInputStream(uri)?.readBytes()
        } catch (e: Exception) {
            null
        }
        if (bytes == null) {
            Toast.makeText(
                this, "ファイルを読み込めませんでした", Toast.LENGTH_LONG
            ).show()
            return
        }
        val imported = try {
            ProjectStore.parseIndex(bytes)
        } catch (e: Exception) {
            Toast.makeText(
                this, "プロジェクトファイルとして読み込めませんでした",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        // Merge into a FRESH load and save the merged
        // whole — never into this screen's possibly stale
        // copy, so the import cannot drop a project this
        // screen has not seen (item 204).
        val fresh = ProjectStore.load(this)
        val (added, skipped) = ProjectStore.merge(fresh, imported)
        if (added == 0) {
            Toast.makeText(
                this,
                "新しいプロジェクトはありませんでした（${skipped}件は既にあります）",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (ProjectStore.save(this, fresh)) {
            this.data = fresh
            Toast.makeText(
                this, "${added}件のプロジェクトを取り込みました",
                Toast.LENGTH_LONG
            ).show()
        } else {
            Toast.makeText(
                this, "保存できませんでした", Toast.LENGTH_LONG
            ).show()
        }
        render()
    }

    override fun onResume() {
        super.onResume()
        val loaded = ProjectStore.load(this)
        if (loaded.projects.isNotEmpty() || data.projects.isEmpty()) {
            data = loaded
        }
        render()
    }

    private fun current(): ProjectStore.Project? =
        data.projects.firstOrNull { it.id == currentId }

    /** The project he is working on (item 155): opening one
     *  makes it the workplace the project screen returns to. */
    private fun rememberProject(id: String) {
        Prefs.get(this).edit().putString(PREF_CURRENT_PROJECT, id).apply()
    }

    private fun render() {
        if (currentId == null) renderList() else renderDetail()
    }

    private fun plainButton(label: String, bold: Boolean = false): Button =
        Button(this).apply {
            text = label
            textSize = 16f
            setTextColor(Color.BLACK)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            background = null
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(12), dp(6), dp(12), dp(6)) }
        }

    private fun sectionLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(Color.BLACK)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(16), dp(14), dp(16), dp(2))
    }

    private fun noteText(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(grey)
        setPadding(dp(16), dp(4), dp(16), dp(4))
    }

    private fun divider() = android.view.View(this).apply {
        setBackgroundColor(Color.rgb(0xCC, 0xCC, 0xCC))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
        )
    }

    // ---- list ----

    private fun renderList() {
        content.removeAllViews()
        content.addView(sectionLabel("プロジェクト ${data.projects.size}件"))
        if (data.projects.isEmpty()) {
            content.addView(noteText("まだプロジェクトがありません。「新しいプロジェクト」から作れます。"))
        }
        for (p in data.projects) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(8))
                addView(TextView(this@ProjectActivity).apply {
                    text = p.title.ifEmpty { "（無題のプロジェクト）" }
                    textSize = 17f
                    setTextColor(Color.BLACK)
                })
                val parts = mutableListOf("場面 ${p.items.size}", "人物 ${p.characters.size}", "資料 ${p.materials.size}件")
                if (p.memo.isNotEmpty()) {
                    parts.add(p.memo.lineSequence().first())
                }
                addView(TextView(this@ProjectActivity).apply {
                    text = parts.joinToString(" · ")
                    textSize = 13f
                    setTextColor(grey)
                })
                setOnClickListener {
                    currentId = p.id
                    rememberProject(p.id)
                    render()
                }
            }
            content.addView(row)
            content.addView(divider())
        }
        content.addView(plainButton("新しいプロジェクト", bold = true).apply {
            setOnClickListener { askProjectTitle(null) }
        })
        content.addView(plainButton("プロジェクトを取り込む").apply {
            setOnClickListener { pickImportFile() }
        })
        content.addView(noteText("プロジェクトは場面（原稿）の並びと、登場人物・資料を束ねるものです。原稿ファイルそのものは移動しません。"))
    }

    private fun askProjectTitle(existing: ProjectStore.Project?) {
        val input = EditText(this).apply {
            setText(existing?.title ?: "")
            setTextColor(Color.BLACK)
            hint = "題名"
        }
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "新しいプロジェクト" else "題名を変更")
            .setView(ScrollView(this).apply { addView(input) })
            .setPositiveButton("保存") { _, _ ->
                val title = input.text.toString().trim()
                if (existing == null) {
                    val p = ProjectStore.Project(
                        ProjectStore.newId(), title, ""
                    )
                    data.projects.add(p)
                    currentId = p.id
                    rememberProject(p.id)
                } else {
                    existing.title = title
                }
                notifySave(ProjectStore.save(this, data))
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    // ---- detail ----

    private fun renderDetail() {
        val p = current() ?: run {
            currentId = null
            renderList()
            return
        }
        content.removeAllViews()
        content.addView(plainButton("← プロジェクトの一覧へ").apply {
            gravity = Gravity.START
            setOnClickListener {
                currentId = null
                render()
            }
        })
        content.addView(sectionLabel(p.title.ifEmpty { "（無題のプロジェクト）" }))
        content.addView(plainButton("題名を変更").apply {
            setOnClickListener { askProjectTitle(p) }
        })
        content.addView(sectionLabel("メモ"))
        content.addView(noteText(p.memo.ifEmpty { "（なし）" }))
        content.addView(plainButton("メモを編集").apply {
            setOnClickListener { editMemo(p) }
        })
        content.addView(sectionLabel("場面・原稿（順番どおり）"))
        var total = 0
        var missing = 0
        for ((index, item) in p.items.withIndex()) {
            val count = ProjectStore.charCountCached(this, item.key)
            if (count >= 0) total += count else missing++
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(8))
                addView(TextView(this@ProjectActivity).apply {
                    text = "${index + 1}. ${item.heading.ifEmpty { item.name }}"
                    textSize = 16f
                    setTextColor(Color.BLACK)
                })
                val meta = mutableListOf<String>()
                if (item.status.isNotEmpty()) meta.add(item.status)
                meta.add(if (count >= 0) "$count 字" else "見つかりません")
                if (item.heading.isNotEmpty()) meta.add(item.name)
                addView(TextView(this@ProjectActivity).apply {
                    text = meta.joinToString(" · ")
                    textSize = 13f
                    setTextColor(grey)
                })
                if (item.synopsis.isNotEmpty()) {
                    addView(TextView(this@ProjectActivity).apply {
                        text = item.synopsis
                        textSize = 13f
                        setTextColor(grey)
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                }
                setOnClickListener { openManuscript(item) }
                setOnLongClickListener {
                    showItemMenu(p, index)
                    true
                }
            }
            content.addView(row)
            content.addView(divider())
        }
        val totalNote = StringBuilder("合計 $total 字（空白・改行を除く）")
        if (p.targetChars > 0) {
            totalNote.append("／目標 ${p.targetChars} 字（${total * 100 / p.targetChars}%）")
        }
        if (missing > 0) totalNote.append("／見つからない原稿 $missing 本")
        content.addView(noteText(totalNote.toString()))
        content.addView(noteText("場面を押すとエディタで開きます。長押しで場面の情報（柱・あらすじ・状態）を編集できます。"))
        content.addView(plainButton("場面を新しく作る").apply {
            setOnClickListener { askNewScene(p) }
        })
        content.addView(plainButton("既存の原稿を加える").apply {
            setOnClickListener { askAddManuscript(p) }
        })
        content.addView(plainButton("目標字数を設定").apply {
            setOnClickListener { askTargetChars(p) }
        })
        content.addView(sectionLabel("登場人物"))
        for (ch in p.characters) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(8))
                addView(TextView(this@ProjectActivity).apply {
                    text = ch.name.ifEmpty { "（無名）" }
                    textSize = 16f
                    setTextColor(Color.BLACK)
                })
                val sub = mutableListOf<String>()
                if (ch.gender.isNotEmpty()) sub.add(ch.gender)
                if (ch.background.isNotEmpty()) {
                    sub.add(ch.background.lineSequence().first())
                }
                if (sub.isNotEmpty()) {
                    addView(TextView(this@ProjectActivity).apply {
                        text = sub.joinToString(" · ")
                        textSize = 13f
                        setTextColor(grey)
                    })
                }
                setOnClickListener { editCharacter(p, ch) }
            }
            content.addView(row)
            content.addView(divider())
        }
        content.addView(plainButton("人物を加える").apply {
            setOnClickListener {
                val ch = ProjectStore.Character(ProjectStore.newId(), "")
                p.characters.add(ch)
                notifySave(ProjectStore.save(this@ProjectActivity, data))
                editCharacter(p, ch)
            }
        })
        content.addView(sectionLabel("資料"))
        for (m in p.materials) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(8))
                addView(TextView(this@ProjectActivity).apply {
                    text = m.title.ifEmpty { "（無題の資料）" }
                    textSize = 16f
                    setTextColor(Color.BLACK)
                })
                if (m.body.isNotEmpty()) {
                    addView(TextView(this@ProjectActivity).apply {
                        text = m.body.lineSequence().first()
                        textSize = 13f
                        setTextColor(grey)
                    })
                }
                setOnClickListener { editMaterial(p, m) }
            }
            content.addView(row)
            content.addView(divider())
        }
        content.addView(plainButton("資料を加える").apply {
            setOnClickListener {
                val m = ProjectStore.Material(ProjectStore.newId(), "", "")
                p.materials.add(m)
                notifySave(ProjectStore.save(this@ProjectActivity, data))
                editMaterial(p, m)
            }
        })
        content.addView(plainButton("このプロジェクトを削除する").apply {
            setOnClickListener {
                AlertDialog.Builder(this@ProjectActivity)
                    .setMessage("プロジェクト「${p.title}」を削除しますか？原稿ファイルそのものは消えません。")
                    .setPositiveButton("削除する") { _, _ ->
                        data.projects.remove(p)
                        notifySave(ProjectStore.save(this@ProjectActivity, data))
                        if (Prefs.get(this@ProjectActivity)
                                .getString(PREF_CURRENT_PROJECT, null) == p.id) {
                            Prefs.get(this@ProjectActivity).edit()
                                .remove(PREF_CURRENT_PROJECT).apply()
                        }
                        currentId = null
                        render()
                    }
                    .setNegativeButton("やめる", null)
                    .show()
            }
        })
    }

    private fun editMemo(p: ProjectStore.Project) {
        val input = EditText(this).apply {
            setText(p.memo)
            setTextColor(Color.BLACK)
            minLines = 3
            hint = "作品全体のメモ"
        }
        AlertDialog.Builder(this)
            .setTitle("メモ")
            .setView(ScrollView(this).apply { addView(input) })
            .setPositiveButton("保存") { _, _ ->
                p.memo = input.text.toString().trim()
                notifySave(ProjectStore.save(this, data))
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun showItemMenu(p: ProjectStore.Project, index: Int) {
        val item = p.items[index]
        AlertDialog.Builder(this)
            .setItems(
                arrayOf("エディタで開く", "場面の情報を編集", "上へ移す", "下へ移す", "プロジェクトから外す")
            ) { _, which ->
                when (which) {
                    0 -> openManuscript(item)
                    1 -> editItemInfo(p, item)
                    2 -> ProjectStore.moveItem(p, index, -1)
                    3 -> ProjectStore.moveItem(p, index, 1)
                    4 -> p.items.removeAt(index)
                }
                if (which >= 2) {
                    notifySave(ProjectStore.save(this, data))
                    render()
                }
            }
            .show()
    }

    private fun editItemInfo(p: ProjectStore.Project, item: ProjectStore.Item) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        fun label(text: String) = TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(grey)
        }
        layout.addView(label("柱（場面の見出し）"))
        val fHeading = EditText(this).apply {
            setText(item.heading)
            setTextColor(Color.BLACK)
            isSingleLine = true
            hint = "例: 喫茶店・昼"
        }
        layout.addView(fHeading)
        layout.addView(label("あらすじ"))
        val fSynopsis = EditText(this).apply {
            setText(item.synopsis)
            setTextColor(Color.BLACK)
            minLines = 3
        }
        layout.addView(fSynopsis)
        layout.addView(label("状態"))
        val statusOptions = listOf("（未設定）") + ProjectStore.STATUSES
        val fStatus = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@ProjectActivity,
                android.R.layout.simple_spinner_dropdown_item, statusOptions
            )
            setSelection(statusOptions.indexOf(item.status).coerceAtLeast(0))
        }
        layout.addView(fStatus)
        AlertDialog.Builder(this)
            .setTitle("場面の情報")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("保存") { _, _ ->
                item.heading = fHeading.text.toString().trim()
                item.synopsis = fSynopsis.text.toString().trim()
                item.status = if (fStatus.selectedItemPosition <= 0) {
                    ""
                } else {
                    statusOptions[fStatus.selectedItemPosition]
                }
                notifySave(ProjectStore.save(this, data))
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun askNewScene(p: ProjectStore.Project) {
        val input = EditText(this).apply {
            setTextColor(Color.BLACK)
            isSingleLine = true
            hint = "柱（例: 喫茶店・昼）。空でも作れます"
        }
        AlertDialog.Builder(this)
            .setTitle("場面を新しく作る")
            .setView(ScrollView(this).apply { addView(input) })
            .setPositiveButton("作る") { _, _ ->
                val heading = input.text.toString().trim()
                val ref = ProjectStore.createSceneManuscript(this, heading)
                if (ref == null) {
                    Toast.makeText(
                        this, "場面を作れませんでした", Toast.LENGTH_SHORT
                    ).show()
                } else {
                    if (ProjectStore.addItem(p, ref.key, ref.name)) {
                        p.items.last().heading = heading
                        notifySave(ProjectStore.save(this, data))
                    }
                    render()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun askTargetChars(p: ProjectStore.Project) {
        val input = EditText(this).apply {
            setText(if (p.targetChars > 0) p.targetChars.toString() else "")
            setTextColor(Color.BLACK)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "目標の字数（空欄で解除）"
        }
        AlertDialog.Builder(this)
            .setTitle("目標字数")
            .setView(ScrollView(this).apply { addView(input) })
            .setPositiveButton("保存") { _, _ ->
                p.targetChars = input.text.toString().trim().toIntOrNull() ?: 0
                notifySave(ProjectStore.save(this, data))
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun editCharacter(p: ProjectStore.Project, ch: ProjectStore.Character) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        fun field(labelText: String, value: String, lines: Int = 1): EditText {
            layout.addView(TextView(this).apply {
                text = labelText
                textSize = 14f
                setTextColor(grey)
            })
            val e = EditText(this).apply {
                setText(value)
                setTextColor(Color.BLACK)
                if (lines > 1) minLines = lines
            }
            layout.addView(e)
            return e
        }
        val fName = field("名前", ch.name)
        val fGender = field("性別", ch.gender)
        val fBackground = field("素性", ch.background, 2)
        val fPersonality = field("性格", ch.personality, 2)
        val fMemo = field("メモ", ch.memo, 2)
        AlertDialog.Builder(this)
            .setTitle("登場人物")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("保存") { _, _ ->
                ch.name = fName.text.toString().trim()
                ch.gender = fGender.text.toString().trim()
                ch.background = fBackground.text.toString().trim()
                ch.personality = fPersonality.text.toString().trim()
                ch.memo = fMemo.text.toString().trim()
                if (ch.name.isEmpty() && ch.gender.isEmpty() &&
                    ch.background.isEmpty() && ch.personality.isEmpty() &&
                    ch.memo.isEmpty()
                ) {
                    p.characters.remove(ch)
                }
                notifySave(ProjectStore.save(this, data))
                render()
            }
            .setNeutralButton("削除") { _, _ ->
                p.characters.remove(ch)
                notifySave(ProjectStore.save(this, data))
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun askAddManuscript(p: ProjectStore.Project) {
        val catalogue = ProjectStore.catalogue(this)
            .filter { ref -> p.items.none { it.key == ref.key } }
        if (catalogue.isEmpty()) {
            Toast.makeText(this, "加えられる原稿がありません", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("原稿を加える")
            .setItems(catalogue.map { it.name }.toTypedArray()) { _, which ->
                val ref = catalogue[which]
                ProjectStore.addItem(p, ref.key, ref.name)
                notifySave(ProjectStore.save(this, data))
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun openManuscript(item: ProjectStore.Item) {
        val intent = Intent(this, EditorActivity::class.java)
        if (item.key.startsWith("content://")) {
            intent.putExtra(EditorActivity.EXTRA_URI, item.key)
        } else {
            intent.putExtra(EditorActivity.EXTRA_FILE, item.key)
        }
        // Item 155: the editor remembers it came from this
        // binder, so Back returns here instead of Home.
        currentId?.let { intent.putExtra(EditorActivity.EXTRA_FROM_PROJECT, it) }
        startActivity(intent)
    }

    private fun editMaterial(p: ProjectStore.Project, m: ProjectStore.Material) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        layout.addView(TextView(this).apply {
            text = "題名"
            textSize = 14f
            setTextColor(grey)
        })
        val fTitle = EditText(this).apply {
            setText(m.title)
            setTextColor(Color.BLACK)
        }
        layout.addView(fTitle)
        layout.addView(TextView(this).apply {
            text = "本文"
            textSize = 14f
            setTextColor(grey)
        })
        val fBody = EditText(this).apply {
            setText(m.body)
            setTextColor(Color.BLACK)
            minLines = 5
        }
        layout.addView(fBody)
        AlertDialog.Builder(this)
            .setTitle("資料")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("保存") { _, _ ->
                m.title = fTitle.text.toString().trim()
                m.body = fBody.text.toString().trim()
                if (m.title.isEmpty() && m.body.isEmpty()) {
                    p.materials.remove(m)
                }
                notifySave(ProjectStore.save(this, data))
                render()
            }
            .setNeutralButton("削除") { _, _ ->
                p.materials.remove(m)
                notifySave(ProjectStore.save(this, data))
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }
}
