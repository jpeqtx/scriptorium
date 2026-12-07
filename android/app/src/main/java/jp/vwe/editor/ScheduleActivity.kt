package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate

/**
 * Schedule / Gantt (spec item B14): named projects of dated
 * tasks with progress and dependencies, shown as a task list
 * under a static Gantt chart. Overdue tasks and dependency
 * cycles are called out in words, not just in the drawing.
 */
class ScheduleActivity : Activity() {

    private lateinit var titleView: TextView
    private lateinit var content: LinearLayout
    private lateinit var addButton: Button

    private var projects: MutableList<ScheduleStore.Project> = ArrayList()
    private var current: ScheduleStore.Project? = null

    private val grey = Color.rgb(0x77, 0x77, 0x77)

    override fun onResume() {
        super.onResume()
        Prefs.get(this).edit().putString("last_mode", "schedule").apply()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        projects = ScheduleStore.load(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            titleView = TextView(this@ScheduleActivity).apply {
                textSize = 20f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            addView(titleView)
            addView(Button(this@ScheduleActivity).apply {
                text = "一覧"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener {
                    current = null
                    render()
                }
            })
            addView(Button(this@ScheduleActivity).apply {
                text = "日記"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener {
                    val i = Intent(this@ScheduleActivity, DiaryActivity::class.java)
                    i.putExtra(DiaryActivity.EXTRA_DATE, LocalDate.now().toString())
                    startActivity(i)
                }
            })
            addView(Button(this@ScheduleActivity).apply {
                text = "バレット"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener {
                    val i = Intent(this@ScheduleActivity, BulletActivity::class.java)
                    i.putExtra(BulletActivity.EXTRA_DATE, LocalDate.now().toString())
                    startActivity(i)
                }
            })
            addView(ModeNav.button(this@ScheduleActivity))
            addView(Button(this@ScheduleActivity).apply {
                text = "ホーム"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { goHome() }
            })
        })
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            addView(content)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        })
        addButton = Button(this).apply {
            setTextColor(Color.BLACK)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(1), Color.BLACK)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(12), dp(8), dp(12), dp(12)) }
            setOnClickListener {
                if (current == null) addProject() else editTask(null)
            }
        }
        root.addView(addButton)
        setContentView(root)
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

    private fun save() {
        // Every mutation on this screen funnels through
        // here; the store's result used to be dropped, so
        // a failed save was indistinguishable from a saved
        // one (audit 2026-11-29).
        if (!ScheduleStore.save(this, projects)) {
            Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun render() {
        content.removeAllViews()
        val project = current
        if (project == null) {
            titleView.text = "スケジュール"
            addButton.text = "計画を追加"
            if (projects.isEmpty()) {
                content.addView(note("計画がありません。下のボタンで追加してください"))
            }
            for (p in projects) {
                val progress = ScheduleStore.projectProgress(p.tasks)
                val overdue = ScheduleStore.overdue(p.tasks, LocalDate.now()).size
                val row = rowView(
                    p.name,
                    "作業 ${p.tasks.size}件　進捗 ${progress.toInt()}％" +
                        if (overdue > 0) "　期限超過 ${overdue}件" else ""
                )
                row.setOnClickListener {
                    current = p
                    render()
                }
                row.setOnLongClickListener {
                    projectActions(p)
                    true
                }
                content.addView(row)
            }
            return
        }
        titleView.text = project.name
        addButton.text = "作業を追加"
        if (project.tasks.isEmpty()) {
            content.addView(note("作業がありません。下のボタンで追加してください"))
            return
        }
        val sorted = project.tasks.sortedWith(compareBy({ it.start }, { it.end }))
        val gantt = GanttView(this).apply {
            tasks = sorted
            today = LocalDate.now()
        }
        content.addView(gantt)
        val cycle = ScheduleStore.findCycle(project.tasks)
        if (cycle != null) {
            val names = cycle.map { id ->
                project.tasks.firstOrNull { it.id == id }?.title ?: id
            }
            content.addView(note("依存が循環しています: ${names.joinToString(" → ")}"))
        }
        val overdue = ScheduleStore.overdue(project.tasks, LocalDate.now())
        if (overdue.isNotEmpty()) {
            content.addView(note("期限超過: ${overdue.joinToString("、") { it.title }}"))
        }
        for (task in sorted) {
            val deps = task.depends.mapNotNull { id ->
                project.tasks.firstOrNull { it.id == id }?.title
            }
            val row = rowView(
                task.title,
                "${task.start} 〜 ${task.end}　進捗 ${task.progress}％" +
                    if (deps.isNotEmpty()) "　依存: ${deps.joinToString("、")}" else ""
            )
            row.setOnClickListener { editTask(task) }
            row.setOnLongClickListener {
                taskActions(project, task)
                true
            }
            content.addView(row)
        }
    }

    private fun note(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(grey)
        setPadding(dp(16), dp(12), dp(16), dp(12))
    }

    private fun rowView(title: String, sub: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            addView(TextView(this@ScheduleActivity).apply {
                text = title
                textSize = 17f
                setTextColor(Color.BLACK)
            })
            addView(TextView(this@ScheduleActivity).apply {
                text = sub
                textSize = 13f
                setTextColor(grey)
            })
        }
    }

    private fun addProject() {
        val input = EditText(this).apply {
            hint = "計画の名前（例: ○○執筆）"
            setTextColor(Color.BLACK)
        }
        AlertDialog.Builder(this)
            .setTitle("計画を追加")
            .setView(input)
            .setPositiveButton("追加") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                val project = ScheduleStore.Project(
                    ScheduleStore.newId(), name, ArrayList()
                )
                projects.add(project)
                save()
                current = project
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun projectActions(project: ScheduleStore.Project) {
        AlertDialog.Builder(this)
            .setTitle(project.name)
            .setItems(arrayOf("名前を変更", "削除する")) { _, which ->
                if (which == 0) {
                    val input = EditText(this).apply {
                        setText(project.name)
                        setTextColor(Color.BLACK)
                    }
                    AlertDialog.Builder(this)
                        .setTitle("名前を変更")
                        .setView(input)
                        .setPositiveButton("変更") { _, _ ->
                            val name = input.text.toString().trim()
                            if (name.isNotEmpty()) {
                                project.name = name
                                save()
                                render()
                            }
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("「${project.name}」を削除しますか")
                        .setMessage("作業 ${project.tasks.size}件もすべて削除されます")
                        .setPositiveButton("削除する") { _, _ ->
                            projects.remove(project)
                            if (current == project) current = null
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

    private fun taskActions(project: ScheduleStore.Project, task: ScheduleStore.Task) {
        AlertDialog.Builder(this)
            .setTitle(task.title)
            .setItems(arrayOf("削除する")) { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("「${task.title}」を削除しますか")
                    .setPositiveButton("削除する") { _, _ ->
                        project.tasks.remove(task)
                        for (t in project.tasks) t.depends.remove(task.id)
                        save()
                        render()
                    }
                    .setNegativeButton("やめる", null)
                    .show()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun editTask(existing: ScheduleStore.Task?) {
        val project = current ?: return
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
        val today = LocalDate.now()
        val fTitle = field("作業名", existing?.title ?: "")
        val fStart = field("開始日（yyyy-MM-dd）", (existing?.start ?: today).toString())
        val fEnd = field("終了日（yyyy-MM-dd）", (existing?.end ?: today.plusDays(7)).toString())
        val fProgress = field("進捗（0〜100）", (existing?.progress ?: 0).toString())
        // Dependencies are a list in the data model, but
        // this dialog used to keep only the first one and
        // silently drop the rest on save (audit
        // 2026-11-28).
        val depIds: MutableSet<String> =
            (existing?.depends ?: emptyList()).toMutableSet()
        val depLabel = {
            val names = project.tasks.filter { it.id in depIds }.map { it.title }
            "依存: " + if (names.isEmpty()) "なし" else names.joinToString("、")
        }
        val depButton = Button(this).apply {
            text = depLabel()
            setTextColor(Color.BLACK)
            background = null
            setOnClickListener {
                val candidates = project.tasks.filter { it.id != existing?.id }
                val checked = BooleanArray(candidates.size) {
                    candidates[it].id in depIds
                }
                AlertDialog.Builder(this@ScheduleActivity)
                    .setTitle("先に終わる作業（複数選べます）")
                    .setMultiChoiceItems(
                        candidates.map { it.title }.toTypedArray(), checked
                    ) { _, which, isChecked ->
                        if (isChecked) depIds.add(candidates[which].id)
                        else depIds.remove(candidates[which].id)
                    }
                    .setPositiveButton("決める") { _, _ ->
                        text = depLabel()
                    }
                    .setNegativeButton("やめる", null)
                    .show()
            }
        }
        layout.addView(depButton)
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "作業を追加" else "作業を編集")
            .setView(layout)
            .setPositiveButton("保存", null)
            .setNegativeButton("やめる", null)
            .apply {
                if (existing != null) {
                    // Deleting from inside the edit dialog:
                    // the only other route was a separate
                    // long-press menu (audit 2026-11-28).
                    setNeutralButton("削除") { _, _ ->
                        AlertDialog.Builder(this@ScheduleActivity)
                            .setTitle("「${existing.title}」を削除しますか")
                            .setPositiveButton("削除する") { _, _ ->
                                project.tasks.remove(existing)
                                for (t2 in project.tasks) t2.depends.remove(existing.id)
                                save()
                                render()
                            }
                            .setNegativeButton("やめる", null)
                            .show()
                    }
                }
            }
            .create()
        dialog.show()
        // Validate WITHOUT closing: the stock positive
        // button dismisses the dialog first, so a failed
        // check used to throw away everything the user
        // had typed and only then complain (audit
        // 2026-11-28).
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val title = fTitle.text.toString().trim()
            val start = try {
                LocalDate.parse(fStart.text.toString().trim())
            } catch (e: Exception) {
                null
            }
            val end = try {
                LocalDate.parse(fEnd.text.toString().trim())
            } catch (e: Exception) {
                null
            }
            if (title.isEmpty() || start == null || end == null || end.isBefore(start)) {
                Toast.makeText(this, "名前と日付を確認してください", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val progress = fProgress.text.toString().trim().toIntOrNull()
                ?.coerceIn(0, 100) ?: 0
            val task = existing ?: ScheduleStore.Task(
                ScheduleStore.newId(), title, start, end, progress, ArrayList()
            )
            task.title = title
            task.start = start
            task.end = end
            task.progress = progress
            task.depends.clear()
            task.depends.addAll(depIds)
            if (existing == null) project.tasks.add(task)
            save()
            render()
            dialog.dismiss()
        }
    }
}
