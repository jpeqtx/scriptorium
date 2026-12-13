package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import android.widget.TextView
import java.io.File

/**
 * Launcher activity. On a plain launch it resumes the previous manuscript
 * silently (§22); the home screen itself appears only when asked for
 * (EXTRA_SHOW_HOME) or when there is nothing to resume.
 */
class HomeActivity : Activity() {

    companion object {
        const val EXTRA_SHOW_HOME = "show_home"
        /** Item 177: the splash plays once per process. */
        private var splashShownThisProcess = false
        private const val REQUEST_OPEN = 8
        private const val REQUEST_TREE = 9
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Items 176/177: the manifest theme shows the
        // wordmark as the window background until the
        // first frame; swap back to the plain theme, then
        // — on a true launch only — play the splash: the
        // wordmark fades in, rests, and fades out (about
        // a second in all) before the launch proceeds. A
        // return from the background never reaches this
        // code without a state bundle, and the process
        // flag keeps a recreated launcher from repeating
        // the splash within one process.
        setTheme(R.style.AppTheme)
        if (savedInstanceState == null && !splashShownThisProcess) {
            splashShownThisProcess = true
            showSplashThenProceed()
        } else {
            proceed()
        }
    }

    /** The splash stage (items 176-179, final form
     *  item 207, decided 2026-12-02): the wordmark
     *  banner widened to 88% of the screen and centred
     *  (its Latin line is italic, drawn into the
     *  banner), the Studio Hot Buns company mark small
     *  and centred a little above the developer
     *  credit, and the credit itself - all capitals,
     *  black, its original size - with its centre at
     *  nine tenths of the height. Shared by the launch
     *  splash and the Easter egg (item 185), so the
     *  two are the same picture. */
    private fun splashStage(): FrameLayout {
        val banner = ImageView(this).apply {
            setImageResource(R.drawable.title_banner)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val mark = ImageView(this).apply {
            setImageResource(R.drawable.studio_mark)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val credit = TextView(this).apply {
            text = "YNGMT@STUDIO HOT BUNS"
            textSize = 10f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
        }
        val stage = FrameLayout(this).apply {
            alpha = 0f
            val density = resources.displayMetrics.density
            val markH = (40 * density).toInt()
            val markW = (markH * 781f / 1253f).toInt()
            addView(
                banner,
                FrameLayout.LayoutParams(0, 0).apply {
                    gravity = Gravity.CENTER
                }
            )
            addView(
                mark,
                FrameLayout.LayoutParams(markW, markH).apply {
                    gravity = Gravity.TOP or
                        Gravity.CENTER_HORIZONTAL
                }
            )
            addView(
                credit,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.TOP
                }
            )
        }
        stage.post {
            val bw = (stage.width * 0.88f).toInt()
            val bh = (bw * 560f / 2048f).toInt()
            banner.layoutParams =
                FrameLayout.LayoutParams(bw, bh).apply {
                    gravity = Gravity.CENTER
                }
            val creditTop =
                stage.height * 0.90f - credit.height / 2f
            credit.translationY = creditTop
            val gap = 4 * resources.displayMetrics.density
            mark.translationY = creditTop - gap - mark.height
        }
        return stage
    }

    private fun showSplashThenProceed() {
        val stage = splashStage()
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            addView(
                stage,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        setContentView(root)
        stage.animate().alpha(1f).setDuration(250).withEndAction {
            stage.animate().alpha(0f).setStartDelay(500).setDuration(250)
                .withEndAction { proceed() }.start()
        }.start()
    }

    /** Item 185, the Easter egg: tapping the developer
     *  credit at the foot of the home screen brings the
     *  splash back; tapping the splash again puts it
     *  away. Unlike the launch splash it stays until
     *  tapped. */
    private fun showSplashEgg() {
        val stage = splashStage()
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            addView(
                stage,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        addContentView(
            overlay,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        stage.animate().alpha(1f).setDuration(250).start()
        overlay.setOnClickListener {
            stage.animate().alpha(0f).setDuration(250).withEndAction {
                (overlay.parent as? ViewGroup)?.removeView(overlay)
            }.start()
        }
    }

    private fun proceed() {
        if (isFinishing || isDestroyed) return
        // The monitoring foreground service posts a status
        // notification; Android 13+ needs the runtime permission.
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 900
            )
        }
        // Gather any pre-0.3.9 loose category folders into the single
        // SCRIPTORIUM container before anything reads the state
        // (idempotent; the migration rewrites moved manuscripts' Uris
        // in the state, so this runs before the resume decision too).
        try {
            if (Storage.docsTreeUri(this) != null) Storage.migrateLegacyFolders(this)
        } catch (t: Throwable) {
            recordCrash(this, t)
        }
        // Logs live in internal storage from 0.3.12 on; move the old
        // ones out of the documents folder (idempotent).
        Storage.migrateLogs(this)
        val state = Storage.loadState(this)
        // Item 186: launching no longer jumps straight
        // into the previous manuscript. The menu always
        // opens; resuming is the 続きを書く button's job,
        // and it returns to the mode used last.
        buildHome(state)
    }

    private fun outlinedButton(label: String, bold: Boolean = false): Button = Button(this).apply {
        text = label
        // Item 196: menu text a step larger (the
        // button wraps its height, so nothing spills).
        textSize = 19f
        setTextColor(Color.BLACK)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(10), dp(16), dp(10))
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(dp(1), Color.BLACK)
        }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(16), dp(6), dp(16), dp(6)) }
    }

    /** Half-width menu button for the two-column
     *  rows (item 129): the same look as
     *  outlinedButton, with the text a step smaller
     *  and tighter side padding so the longest label
     *  (USBシリアルコンソール) still fits a half cell
     *  on a phone-width screen. */
    private fun gridButton(label: String): Button = Button(this).apply {
        text = label
        // Item 196: a step larger; the auto-size
        // presets grow with it, so the longest label
        // still shrinks to fit its half cell instead
        // of spilling out of the button.
        textSize = 17f
        setTextColor(Color.BLACK)
        gravity = Gravity.CENTER
        isSingleLine = true
        setAutoSizeTextTypeUniformWithPresetSizes(
            intArrayOf(10, 12, 13, 14, 15, 16, 17),
            android.util.TypedValue.COMPLEX_UNIT_SP
        )
        minHeight = 0
        minWidth = 0
        setPadding(dp(8), dp(10), dp(8), dp(10))
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(dp(1), Color.BLACK)
        }
    }

    /** One row of the two-column menu (item 129). A
     *  lone button keeps its half width, with an
     *  empty cell beside it. */
    private fun gridRow(vararg buttons: Button): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
            ).apply { setMargins(dp(12), dp(6), dp(12), dp(6)) }
        }
        for (b in buttons) {
            b.layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f
            ).apply { setMargins(dp(4), 0, dp(4), 0) }
            row.addView(b)
        }
        if (buttons.size == 1) {
            row.addView(android.view.View(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f
                ).apply { setMargins(dp(4), 0, dp(4), 0) }
            })
        }
        return row
    }

    private fun sectionLabel(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 16f
        setTextColor(Color.DKGRAY)
        setPadding(dp(16), dp(18), dp(16), dp(2))
    }

    /** Item 186: the 縦書きエディタ entry opens the
     *  works-and-files menu, and the manuscript is
     *  chosen here. The save-folder setting is NOT in
     *  this menu: it lives in 設定 (YNGMT's
     *  instruction), so it is not kept in two places. */
    private fun showWorksMenu() {
        val items = arrayOf("作品一覧", "既存ファイルを開く", "新規作成")
        AlertDialog.Builder(this)
            .setTitle("作品とファイル")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> startActivity(Intent(this, FileListActivity::class.java))
                    1 -> {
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
                    2 -> {
                        val docUri = Storage.createManuscriptDoc(this, "無題")
                        if (docUri != null) {
                            openEditor(null, docUri.toString())
                        } else {
                            val f = Storage.uniqueNewFile(this, "無題")
                            f.writeText("", Charsets.UTF_8)
                            val intent = Intent(this, EditorActivity::class.java)
                            intent.putExtra(EditorActivity.EXTRA_FILE, f.name)
                            startActivity(intent)
                            finish()
                        }
                    }
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun buildHome(state: Storage.AppState) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        // App title image: the adopted book-and-arrow mark with the
        // wordmark (res/drawable-nodpi/title_banner.png).
        root.addView(ImageView(this).apply {
            setImageResource(R.drawable.title_banner)
            adjustViewBounds = true
            contentDescription = "SCRIPTORIUM"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(16), dp(8), dp(16), dp(10)) }
        })

        val resumeFile = state.currentFile
            ?.takeUnless { Storage.isNonManuscript(it.substringAfterLast('/')) }
            ?.let { Storage.resolveManuscriptFile(this, it) }
        val resumeUri = state.currentUri?.let { Uri.parse(it) }
        val editorResume = resumeUri != null || (resumeFile != null && resumeFile.exists())
        // Item 186: 続きを書く returns to the mode used
        // last, at its last saved state. The editor's
        // target keeps the manuscript name and count;
        // another mode is named in the label. With
        // nothing recorded yet the target is the editor,
        // as before.
        val resumeModes = listOf(
            Triple("editor", "縦書きエディタ", EditorActivity::class.java),
            Triple("poem", "短歌・俳句・川柳", PoemActivity::class.java),
            Triple("jotter", "ジョッター", JotterActivity::class.java),
            Triple("bullet", "バレットジャーナル", BulletActivity::class.java),
            Triple("diary", "日記・日誌", DiaryActivity::class.java),
            Triple("schedule", "スケジュール", ScheduleActivity::class.java)
        )
        val lastMode = Prefs.get(this).getString("last_mode", null)
        val target = resumeModes.firstOrNull { it.first == lastMode }
            ?: if (editorResume) resumeModes[0] else null
        if (target != null && target.first == "editor" && editorResume) {
            val resumeName: String = if (resumeUri != null) {
                try {
                    ExternalFiles.displayName(contentResolver, resumeUri)
                } catch (e: Exception) { "前回の原稿" }
            } else {
                resumeFile!!.name
            }
            // The editor records the character count when it
            // saves (state charCounts, item 156); reading the
            // whole manuscript on the UI thread just to show
            // the count was the audit's efficiency finding.
            // The full read remains only as the fallback for a
            // manuscript the editor has not saved yet.
            val countKey = resumeUri?.toString() ?: state.currentFile
            val count = countKey?.let { state.charCounts[it] } ?: run {
                val resumeBytes: ByteArray? = if (resumeUri != null) {
                    try {
                        contentResolver.openInputStream(resumeUri)?.use { it.readBytes() }
                    } catch (e: Exception) { null }
                } else {
                    try { resumeFile!!.readBytes() } catch (e: Exception) { null }
                }
                if (resumeBytes != null) {
                    try { Counts.count(Encodings.decode(resumeBytes).text) } catch (e: Exception) { 0 }
                } else 0
            }
            root.addView(outlinedButton("続きを書く　${resumeName.substringBeforeLast('.', resumeName)}（${count}字）", bold = true).apply {
                setOnClickListener {
                    startActivity(Intent(this@HomeActivity, EditorActivity::class.java))
                    finish()
                }
            })
        } else if (target != null) {
            root.addView(outlinedButton("続きを書く（${target.second}）", bold = true).apply {
                setOnClickListener {
                    startActivity(Intent(this@HomeActivity, target.third))
                    if (target.first == "editor") finish()
                }
            })
        }

        // Behaviour logs are TXT files, not screen
        // text (spec item 143): keep the copies in the
        // container's Logs folder current.
        Storage.mirrorBehaviorLogs(this)

        root.addView(sectionLabel("書く・記録"))
        root.addView(gridRow(
            gridButton("縦書きエディタ").apply {
                setOnClickListener { showWorksMenu() }
            },
            gridButton("短歌・俳句・川柳").apply {
                setOnClickListener {
                    startActivity(Intent(this@HomeActivity, PoemActivity::class.java))
                }
            }
        ))

        root.addView(gridRow(
            gridButton("ジョッター").apply {
                setOnClickListener {
                    startActivity(Intent(this@HomeActivity, JotterActivity::class.java))
                }
            },
            gridButton("バレットジャーナル").apply {
                setOnClickListener {
                    startActivity(Intent(this@HomeActivity, BulletActivity::class.java))
                }
            }
        ))

        root.addView(gridRow(
            gridButton("日記・日誌").apply {
                setOnClickListener {
                    startActivity(Intent(this@HomeActivity, DiaryActivity::class.java))
                }
            },
            gridButton("スケジュール").apply {
                setOnClickListener {
                    startActivity(Intent(this@HomeActivity, ScheduleActivity::class.java))
                }
            }
        ))

        root.addView(sectionLabel("資料"))
        root.addView(gridRow(
            gridButton("プロジェクト").apply {
                setOnClickListener {
                    startActivity(Intent(this@HomeActivity, ProjectActivity::class.java))
                }
            },
            gridButton("簡易カードDB").apply {
                setOnClickListener {
                    startActivity(android.content.Intent(this@HomeActivity, CardDbActivity::class.java))
                }
            }
        ))

        root.addView(gridRow(
            gridButton("文献管理").apply {
                setOnClickListener {
                    startActivity(android.content.Intent(this@HomeActivity, BiblioActivity::class.java))
                }
            },
            gridButton("用語辞典").apply {
                setOnClickListener {
                    startActivity(android.content.Intent(this@HomeActivity, LinksActivity::class.java))
                }
            }
        ))

        root.addView(sectionLabel("読む"))
        root.addView(gridRow(
            gridButton("青空文庫リーダー").apply {
                setOnClickListener {
                    startActivity(Intent(this@HomeActivity, AozoraReaderActivity::class.java))
                }
            },
            gridButton("電子書籍リーダー").apply {
                setOnClickListener {
                    startActivity(Intent(this@HomeActivity, EbookReaderActivity::class.java))
                }
            }
        ))

        root.addView(sectionLabel("ツール"))
        root.addView(gridRow(
            gridButton("USBシリアルコンソール").apply {
                setOnClickListener {
                    startActivity(android.content.Intent(this@HomeActivity, SerialActivity::class.java))
                }
            },
            gridButton("ターミナル").apply {
                setOnClickListener {
                    startActivity(Intent(this@HomeActivity, TerminalActivity::class.java))
                }
            }
        ))

        root.addView(gridRow(
            gridButton("MQTT監視").apply {
                setOnClickListener {
                    startActivity(android.content.Intent(this@HomeActivity, MonitorActivity::class.java))
                }
            },
            gridButton("MeshtasticMQTT").apply {
                setOnClickListener {
                    startActivity(android.content.Intent(this@HomeActivity, MeshtasticActivity::class.java))
                }
            }
        ))

        root.addView(gridRow(
            gridButton("電卓").apply {
                setOnClickListener {
                    startActivity(Intent(this@HomeActivity, CalculatorActivity::class.java))
                }
            }
        ))

        root.addView(outlinedButton("設定").apply {
            setOnClickListener {
                startActivity(Intent(this@HomeActivity, SettingsActivity::class.java))
            }
        })

        root.addView(sectionLabel("端末情報"))
        root.addView(TextView(this).apply {
            val dm = resources.displayMetrics
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val ver = try {
                val pi = packageManager.getPackageInfo(packageName, 0)
                @Suppress("DEPRECATION")
                "SCRIPTORIUM ${pi.versionName} (${pi.versionCode})"
            } catch (e: Exception) { "SCRIPTORIUM ?" }
            text = listOf(
                "機種: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})",
                "Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                "画面: ${dm.widthPixels} x ${dm.heightPixels} px / ${dm.densityDpi} dpi",
                "画面(dp): ${(dm.widthPixels / dm.density).toInt()} x ${(dm.heightPixels / dm.density).toInt()} dp",
                "ABI: ${Build.SUPPORTED_ABIS.joinToString(", ")}",
                "メモリ上限: ${am.memoryClass} MB",
                ver
            ).joinToString("\n")
            textSize = 12f
            setTextColor(Color.BLACK)
            setPadding(dp(16), dp(4), dp(16), dp(4))
        })

        // Item 185: the developer credit at the very
        // foot of the menu, spelled as on the splash.
        // Tapping it is the Easter egg (showSplashEgg).
        root.addView(TextView(this).apply {
            text = "YNGMT@Studio Hot Buns"
            textSize = 12f
            setTextColor(0xFF888888.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(18), dp(16), dp(8))
            setOnClickListener { showSplashEgg() }
        })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        if (requestCode == REQUEST_TREE) {
            val treeUri = data?.data ?: return
            try {
                val flags = data.flags and (
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                if (flags != 0) {
                    contentResolver.takePersistableUriPermission(treeUri, flags)
                }
                // Carry the app state across the folder
                // switch (item 113): the one shared
                // procedure in Storage.
                Storage.adoptDocsTree(this, treeUri)
            } catch (t: Throwable) {
                recordCrash(this, t)
            }
            recreate()
            return
        }
        if (requestCode != REQUEST_OPEN) return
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
            } else {
                Storage.registerExternal(this, uri.toString(), name)
                openEditor(null, uri.toString())
            }
        } catch (t: Throwable) {
            recordCrash(this, t)
            Toast.makeText(this, "そのファイルは開けませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openEditor(fileName: String?, uri: String?) {
        val intent = Intent(this, EditorActivity::class.java)
        if (fileName != null) intent.putExtra(EditorActivity.EXTRA_FILE, fileName)
        if (uri != null) intent.putExtra(EditorActivity.EXTRA_URI, uri)
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        startActivity(intent)
        finish()
    }

}
