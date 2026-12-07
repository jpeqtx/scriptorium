package jp.vwe.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import java.time.LocalDate

/**
 * A static Gantt chart (spec item B14): one row per task, bars
 * positioned by the ScheduleStore fractions, progress filled,
 * overdue bars marked with a double border, dependency lines
 * from a predecessor's end to its successor's start, a today
 * line, and month labels along the top. Drawn once, no
 * animation — e-paper friendly.
 */
class GanttView(context: Context) : View(context) {

    var tasks: List<ScheduleStore.Task> = emptyList()
    var today: LocalDate = LocalDate.now()

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private val titlePaint = Paint().apply {
        color = Color.BLACK
        textSize = dp(12f)
        isAntiAlias = false
    }
    private val barPaint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
        isAntiAlias = false
    }
    private val fillPaint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.FILL
        isAntiAlias = false
    }
    private val linePaint = Paint().apply {
        color = Color.rgb(0x66, 0x66, 0x66)
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        isAntiAlias = false
    }
    private val monthPaint = Paint().apply {
        color = Color.rgb(0x55, 0x55, 0x55)
        textSize = dp(10f)
        isAntiAlias = false
    }

    private val rowHeight get() = dp(26f)
    private val headerHeight get() = dp(16f)
    private val titleWidth get() = dp(104f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (headerHeight + rowHeight * tasks.size + dp(8f)).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val span = ScheduleStore.span(tasks) ?: return
        val chartLeft = titleWidth
        val chartWidth = width - chartLeft - dp(8f)
        if (chartWidth <= 0) return
        val byId = tasks.associateBy { it.id }

        // Month labels: the 1st of each month inside the span.
        var cursor = span.first.withDayOfMonth(1)
        if (cursor.isBefore(span.first)) cursor = cursor.plusMonths(1)
        while (!cursor.isAfter(span.second)) {
            val frac = (cursor.toEpochDay() - span.first.toEpochDay()).toFloat() /
                ScheduleStore.totalDays(span)
            val x = chartLeft + frac * chartWidth
            canvas.drawText("${cursor.monthValue}月", x, dp(12f), monthPaint)
            canvas.drawLine(x, headerHeight, x, height.toFloat(), linePaint)
            cursor = cursor.plusMonths(1)
        }

        // Today line.
        val todayFrac = ScheduleStore.todayFraction(span, today)
        if (todayFrac != null) {
            val x = chartLeft + todayFrac * chartWidth
            val p = Paint().apply {
                color = Color.BLACK
                strokeWidth = dp(1.6f)
                isAntiAlias = false
            }
            canvas.drawLine(x, headerHeight, x, height.toFloat(), p)
        }

        // Bars.
        tasks.forEachIndexed { index, task ->
            val rowTop = headerHeight + index * rowHeight
            val midY = rowTop + rowHeight / 2
            val title = if (task.title.length > 9) task.title.take(9) + "…" else task.title
            canvas.drawText(title, dp(4f), midY + dp(4f), titlePaint)
            val (left, widthFrac) = ScheduleStore.barFraction(task, span)
            val x0 = chartLeft + left * chartWidth
            val x1 = x0 + widthFrac * chartWidth
            val y0 = rowTop + dp(5f)
            val y1 = rowTop + rowHeight - dp(5f)
            canvas.drawRect(x0, y0, x1, y1, barPaint)
            if (task.progress > 0) {
                val fillX1 = x0 + (x1 - x0) * task.progress / 100f
                canvas.drawRect(x0, y0, fillX1, y1, fillPaint)
            }
            val isOverdue = task.end.isBefore(today) && task.progress < 100
            if (isOverdue) {
                canvas.drawRect(x0 - dp(2f), y0 - dp(2f), x1 + dp(2f), y1 + dp(2f), barPaint)
            }
        }

        // Dependency lines: predecessor end -> successor start.
        tasks.forEachIndexed { index, task ->
            val (sLeft, _) = ScheduleStore.barFraction(task, span)
            val sx = chartLeft + sLeft * chartWidth
            val sy = headerHeight + index * rowHeight + rowHeight / 2
            for (predId in task.depends) {
                val pred = byId[predId] ?: continue
                val predIndex = tasks.indexOf(pred)
                val (pLeft, pWidth) = ScheduleStore.barFraction(pred, span)
                val px = chartLeft + (pLeft + pWidth) * chartWidth
                val py = headerHeight + predIndex * rowHeight + rowHeight / 2
                canvas.drawLine(px, py, px, sy, linePaint)
                canvas.drawLine(px, sy, sx, sy, linePaint)
            }
        }
    }
}
