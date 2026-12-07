package jp.vwe.editor

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File

/**
 * Markdown preview (full screen): the manuscript is rendered
 * by the bundled marked + KaTeX + Mermaid (all offline, in
 * assets/preview) inside a WebView. Read-only; editing stays
 * in the editor. The preview is horizontal even for vertical
 * manuscripts — it is the standard Markdown rendering.
 */
class PreviewActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("path") ?: ""
        val name = intent.getStringExtra("name") ?: "プレビュー"
        val text = rubyTransform(
            try {
                // Through the encoding detection, and a
                // failed read says so: this used to read
                // UTF-8-fixed and turn any failure into an
                // empty manuscript, indistinguishable from
                // a blank one (audit 2026-11-29).
                Encodings.decode(File(path).readBytes()).text
            } catch (e: Exception) {
                Toast.makeText(this, "原稿を読み取れませんでした", Toast.LENGTH_SHORT).show()
                ""
            }
        )
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@PreviewActivity).apply {
                this.text = "プレビュー　$name"
                textSize = 18f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@PreviewActivity).apply {
                this.text = "戻る"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { finish() }
            })
        })
        val web = WebView(this).apply {
            settings.javaScriptEnabled = true
            @Suppress("DEPRECATION")
            settings.allowFileAccess = true
            settings.domStorageEnabled = false
            setBackgroundColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(web)
        setContentView(root)

        val template = try {
            assets.open("preview/preview.html").bufferedReader(Charsets.UTF_8).readText()
        } catch (e: Exception) {
            ""
        }
        val html = template.replace(
            "window.__DOC__ || \"\"",
            JSONObject.quote(text)
        )
        web.loadDataWithBaseURL(
            "file:///android_asset/preview/", html, "text/html", "UTF-8", null
        )
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private val BOUTEN = Regex("《《([^《》\n]{1,50})》》")
        private val RUBY_EXPLICIT = Regex("｜([^《｜\n]{1,50})《([^》\n]{1,50})》")
        private val RUBY_IMPLICIT = Regex("([一-龯々]+)《([^》\n]{1,50})》")

        /** Aozora ruby notation to HTML ruby, for the preview.
         *  Mirrors tests/ruby_html.py; fenced code is untouched. */
        fun rubyTransform(text: String): String {
            var inFence = false
            return text.split('\n').joinToString("\n") { line ->
                when {
                    line.trimStart().startsWith("```") -> {
                        inFence = !inFence
                        line
                    }
                    inFence -> line
                    else -> {
                        var out = BOUTEN.replace(line) {
                            "<span style=\"text-emphasis: filled dot; " +
                                "-webkit-text-emphasis: filled dot;\">" +
                                it.groupValues[1] + "</span>"
                        }
                        out = RUBY_EXPLICIT.replace(out) {
                            "<ruby>${it.groupValues[1]}<rt>${it.groupValues[2]}</rt></ruby>"
                        }
                        out = RUBY_IMPLICIT.replace(out) {
                            "<ruby>${it.groupValues[1]}<rt>${it.groupValues[2]}</rt></ruby>"
                        }
                        out
                    }
                }
            }
        }
    }
}
