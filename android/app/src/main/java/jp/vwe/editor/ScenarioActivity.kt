package jp.vwe.editor

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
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
 * Scenario check results (spec item B13): name variants, scene
 * number problems, unbalanced dialogue brackets, and the cast
 * list. Tapping a finding returns its position to the editor,
 * which moves the caret there. Read-only — the text is never
 * changed here.
 */
class ScenarioActivity : Activity() {

    private lateinit var listBox: LinearLayout
    private var lines: List<String> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        val name = intent.getStringExtra("name") ?: "原稿"
        val manuscriptText = try {
            // Encoding detection, and a failed read says
            // so instead of checking an empty manuscript
            // (audit 2026-11-29).
            Encodings.decode(File(path).readBytes()).text
        } catch (e: Exception) {
            Toast.makeText(this, "原稿を読み取れませんでした", Toast.LENGTH_SHORT).show()
            ""
        }
        lines = manuscriptText.split("\n")
        val report = ScenarioCheck.analyze(manuscriptText)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@ScenarioActivity).apply {
                text = "シナリオチェック"
                textSize = 20f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@ScenarioActivity).apply {
                text = "戻る"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { finish() }
            })
        })
        root.addView(TextView(this).apply {
            text = "$name　全 ${report.totalLines} 行　セリフ ${report.dialogueLines} 行"
            textSize = 13f
            setTextColor(Color.rgb(0x77, 0x77, 0x77))
            setPadding(dp(16), dp(2), dp(16), dp(8))
        })
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            addView(listBox)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        })
        setContentView(root)

        // Name variants first: the most valuable warning.
        section("名前の表記ゆれ候補")
        if (report.variants.isEmpty()) {
            note("似た名前の組み合わせはありません")
        } else {
            for ((a, b) in report.variants) {
                val line = report.speakers.firstOrNull { it.name == b }?.firstLine ?: 0
                row("「$a」と「$b」が似ています（誤記の可能性）", line)
            }
        }
        section("場面と括弧の問題")
        val sceneFindings = report.findings
        if (sceneFindings.isEmpty()) {
            note("問題は見つかりませんでした")
        } else {
            for (f in sceneFindings) {
                row("${f.line + 1}行目: ${f.label}", f.line)
            }
        }
        section("登場人物（タップで最初のセリフへ）")
        if (report.speakers.isEmpty()) {
            note("セリフが見つかりませんでした")
        } else {
            for (s in report.speakers.sortedByDescending { it.count }) {
                row("${s.name}　${s.count} 行", s.firstLine)
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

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
            setTextColor(Color.rgb(0x77, 0x77, 0x77))
            setPadding(dp(16), dp(4), dp(16), dp(4))
        })
    }

    private fun row(text: String, lineIndex: Int) {
        listBox.addView(TextView(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(Color.BLACK)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener {
                var pos = 0
                for (i in 0 until minOf(lineIndex, lines.size)) {
                    pos += lines[i].length + 1
                }
                val data = Intent()
                data.putExtra("caret", pos)
                setResult(RESULT_OK, data)
                finish()
            }
        })
    }
}
