package jp.vwe.editor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.UUID

/**
 * Schedule / Gantt data (spec item B14): named projects, each a
 * list of tasks with dates, progress, and dependencies. One
 * JSON file in a Schedule folder inside the SCRIPTORIUM
 * container (app-folder fallback). The date/geometry/graph
 * logic mirrors tests/schedule_test.py (battery passing).
 */
object ScheduleStore {

    data class Task(
        val id: String,
        var title: String,
        var start: LocalDate,
        var end: LocalDate,
        var progress: Int,
        val depends: MutableList<String>
    )

    data class Project(
        val id: String,
        var name: String,
        val tasks: MutableList<Task>
    )

    fun newId(): String = UUID.randomUUID().toString().take(8)

    private const val FOLDER = "Schedule"
    private const val INDEX_NAME = "schedule.json"

    private fun useTree(context: Context): Boolean =
        Storage.docsTreeUri(context) != null

    private fun appDir(context: Context): File =
        File(Storage.docsDir(context), "schedule").apply { mkdirs() }

    private fun readIndexBytes(context: Context): ByteArray? {
        return if (useTree(context)) {
            Storage.readControlBytes(context, FOLDER, INDEX_NAME)
        } else {
            val f = File(appDir(context), INDEX_NAME)
            if (f.exists()) try { f.readBytes() } catch (e: Exception) { null } else null
        }
    }

    private fun writeIndexBytes(context: Context, bytes: ByteArray): Boolean {
        if (useTree(context)) {
            val old = Storage.readControlBytes(context, FOLDER, INDEX_NAME)
            if (old != null && !old.contentEquals(bytes)) {
                Storage.writeControlBytes(context, FOLDER, "$INDEX_NAME.bak", old)
            }
            return Storage.writeControlBytes(context, FOLDER, INDEX_NAME, bytes)
        }
        return try {
            val f = File(appDir(context), INDEX_NAME)
            val tmp = File(appDir(context), "$INDEX_NAME.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(f)) {
                f.writeBytes(bytes)
                tmp.delete()
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun load(context: Context): MutableList<Project> {
        val bytes = readIndexBytes(context) ?: return ArrayList()
        try {
            return parseProjects(bytes)
        } catch (e: Exception) {
            // fall through to the one-generation backup
        }
        if (useTree(context)) {
            val bak = Storage.readControlBytes(context, FOLDER, "$INDEX_NAME.bak")
            if (bak != null) {
                try {
                    return parseProjects(bak)
                } catch (e: Exception) {
                    // both copies unreadable
                }
            }
        }
        return ArrayList()
    }

    /** Throws on an unreadable index, like the other
     *  stores' parsers: load()'s backup fallback depends
     *  on it. The catch-all that used to be here made the
     *  fallback dead code (audit 2026-11-29). Per-field
     *  tolerance (a bad date becomes today) stays. */
    private fun parseProjects(bytes: ByteArray): MutableList<Project> {
        val out = ArrayList<Project>()
        run {
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            val arr = root.optJSONArray("projects") ?: return out
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val project = Project(
                    o.optString("id", newId()),
                    o.optString("name", "無題"),
                    ArrayList()
                )
                val ta = o.optJSONArray("tasks")
                if (ta != null) {
                    for (j in 0 until ta.length()) {
                        val t = ta.optJSONObject(j) ?: continue
                        val start = try {
                            LocalDate.parse(t.optString("start"))
                        } catch (e: Exception) {
                            LocalDate.now()
                        }
                        var end = try {
                            LocalDate.parse(t.optString("end"))
                        } catch (e: Exception) {
                            start
                        }
                        if (end.isBefore(start)) end = start
                        val deps = ArrayList<String>()
                        val da = t.optJSONArray("depends")
                        if (da != null) for (k in 0 until da.length()) deps.add(da.optString(k))
                        project.tasks.add(
                            Task(
                                t.optString("id", newId()),
                                t.optString("title", "無題"),
                                start, end,
                                t.optInt("progress", 0).coerceIn(0, 100),
                                deps
                            )
                        )
                    }
                }
                out.add(project)
            }
        }
        return out
    }

    fun save(context: Context, projects: List<Project>): Boolean {
        try {
            val root = JSONObject()
            val arr = JSONArray()
            for (p in projects) {
                val o = JSONObject()
                o.put("id", p.id)
                o.put("name", p.name)
                val ta = JSONArray()
                for (t in p.tasks) {
                    val to = JSONObject()
                    to.put("id", t.id)
                    to.put("title", t.title)
                    to.put("start", t.start.toString())
                    to.put("end", t.end.toString())
                    to.put("progress", t.progress)
                    val da = JSONArray()
                    for (d in t.depends) da.put(d)
                    to.put("depends", da)
                    ta.put(to)
                }
                o.put("tasks", ta)
                arr.put(o)
            }
            root.put("projects", arr)
            return writeIndexBytes(context, root.toString().toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            return false
        }
    }

    // ---- logic (mirrors the Python reference) ----

    fun span(tasks: List<Task>): Pair<LocalDate, LocalDate>? {
        if (tasks.isEmpty()) return null
        return tasks.minOf { it.start } to tasks.maxOf { it.end }
    }

    fun totalDays(span: Pair<LocalDate, LocalDate>): Long =
        span.second.toEpochDay() - span.first.toEpochDay() + 1

    fun barFraction(task: Task, span: Pair<LocalDate, LocalDate>): Pair<Float, Float> {
        val total = totalDays(span).toFloat()
        var left = (task.start.toEpochDay() - span.first.toEpochDay()) / total
        var width = (task.end.toEpochDay() - task.start.toEpochDay() + 1) / total
        left = left.coerceIn(0f, 1f)
        width = width.coerceIn(0f, 1f - left)
        return left to width
    }

    fun todayFraction(span: Pair<LocalDate, LocalDate>, today: LocalDate): Float? {
        if (today.isBefore(span.first) || today.isAfter(span.second)) return null
        return (today.toEpochDay() - span.first.toEpochDay() + 0.5f) / totalDays(span)
    }

    /** Ids forming a dependency cycle, or null. */
    fun findCycle(tasks: List<Task>): List<String>? {
        val deps = tasks.associate { it.id to it.depends }
        val color = HashMap<String, Int>() // 0 white, 1 grey, 2 black
        for (t in tasks) color[t.id] = 0
        val stack = ArrayList<String>()

        fun visit(id: String): List<String>? {
            color[id] = 1
            stack.add(id)
            for (pred in deps[id] ?: emptyList()) {
                if (!color.containsKey(pred)) continue
                when (color[pred]) {
                    1 -> {
                        val idx = stack.indexOf(pred)
                        return stack.subList(idx, stack.size).toList() + pred
                    }
                    0 -> {
                        val found = visit(pred)
                        if (found != null) return found
                    }
                }
            }
            stack.removeAt(stack.size - 1)
            color[id] = 2
            return null
        }
        for (t in tasks) {
            if (color[t.id] == 0) {
                val found = visit(t.id)
                if (found != null) return found
            }
        }
        return null
    }

    fun overdue(tasks: List<Task>, today: LocalDate): List<Task> =
        tasks.filter { it.end.isBefore(today) && it.progress < 100 }

    fun projectProgress(tasks: List<Task>): Double {
        if (tasks.isEmpty()) return 0.0
        var totalWeight = 0L
        var acc = 0.0
        for (t in tasks) {
            val w = t.end.toEpochDay() - t.start.toEpochDay() + 1
            totalWeight += w
            acc += w * t.progress
        }
        return if (totalWeight == 0L) 0.0 else acc / totalWeight
    }
}
