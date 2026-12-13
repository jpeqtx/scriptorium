package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.widget.Button

/**
 * Direct travel between modes (item 161): every
 * mode's header carries a 移動 button next to its
 * ホーム button, opening the same list of the other
 * modes. Going home first just to come back out to
 * another mode was the round trip YNGMT called out
 * (2026-11-29); the destinations are the writing
 * modes plus the calculator and the monitor, and
 * ホーム itself stays in the list.
 *
 * Each destination activity opens standalone (the
 * editor resumes the current manuscript, the
 * project screen falls back to the last project),
 * so no extras are needed. The current mode is
 * left out of its own list.
 */
object ModeNav {

    private data class Dest(val label: String, val cls: Class<out Activity>)

    private val DESTS: List<Dest> = listOf(
        Dest("原稿", EditorActivity::class.java),
        Dest("短歌・俳句・川柳", PoemActivity::class.java),
        Dest("日記", DiaryActivity::class.java),
        Dest("メモ帳", JotterActivity::class.java),
        Dest("予定", ScheduleActivity::class.java),
        Dest("文献", BiblioActivity::class.java),
        Dest("カードDB", CardDbActivity::class.java),
        Dest("プロジェクト", ProjectActivity::class.java),
        Dest("青空文庫リーダー", AozoraReaderActivity::class.java),
        Dest("電子書籍リーダー", EbookReaderActivity::class.java),
        Dest("電卓", CalculatorActivity::class.java),
        Dest("モニタ", MonitorActivity::class.java)
    )

    fun show(from: Activity) {
        val dests = DESTS.filter { it.cls != from.javaClass } +
            Dest("ホーム", HomeActivity::class.java)
        AlertDialog.Builder(from)
            .setTitle("移動")
            .setItems(dests.map { it.label }.toTypedArray()) { _, w ->
                val intent = Intent(from, dests[w].cls)
                if (dests[w].cls == HomeActivity::class.java) {
                    intent.putExtra(HomeActivity.EXTRA_SHOW_HOME, true)
                    intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
                from.startActivity(intent)
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** The header button, in the same plain style as
     *  every header's ホーム button. */
    fun button(from: Activity): Button =
        Ui.barButton(from, "移動").apply {
            setOnClickListener { show(from) }
        }
}
