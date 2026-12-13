package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.hardware.input.InputManager
import android.view.MotionEvent
import android.view.WindowManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.provider.DocumentsContract
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.Gravity
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.OverScroller
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import java.io.File

/** Writing screen: mode band, editor, status bar. */
class EditorActivity : Activity() {

    private lateinit var rootLayout: LinearLayout
    private lateinit var band: LinearLayout
    private lateinit var readButton: Button
    private lateinit var kbHideButton: Button
    private var keyboardVisible = false
    private lateinit var orientationButton: Button
    private lateinit var statusView: TextView
    private lateinit var statusInfoView: TextView
    private lateinit var hEditor: EditText
    private lateinit var vEditor: VerticalEditorView
    private lateinit var editorFrame: FrameLayout

    private var currentFile: File? = null
    /** Set when the open manuscript is an external file (SAF URI) being
     *  edited in place; [currentFile] is then null. */
    private var currentUri: Uri? = null
    private var currentDisplayName: String = "" 
    /** Encoding of the current file as detected on open (or chosen by
     *  the user). Autosave always writes in this encoding. */
    private var fileCharsetName: String = "UTF-8"
    private var fileBom: Boolean = false
    /** The file's own line-ending style; autosave writes it back. */
    private var fileNewline: String = "\n"

    // Undo / redo history: edit OPERATIONS, not text snapshots
    // (spec item 28-3). At [pos], [removed] was replaced by
    // [inserted]; undo applies the inverse. History memory is
    // proportional to the amount edited, not the document size —
    // a snapshot stack at the 1M-character target would hold whole
    // documents per entry.
    private data class EditOp(
        var pos: Int,
        var removed: String,
        var inserted: String,
        var caretBefore: Int,
        var caretAfter: Int
    )

    private val undoStack = ArrayDeque<EditOp>()
    private val redoStack = ArrayDeque<EditOp>()
    private var snapshotText: String = ""
    private var snapshotCaret: Int = 0
    private var lastSnapshotAt: Long = 0
    private var applyingHistory: Boolean = false
    private var vertical: Boolean = true

    /** Scenario mode for the current manuscript (per-manuscript,
     *  persisted in AppState.scenario like the direction). */
    private var scenarioMode: Boolean = false
    private var dirty = false
    /** "size:mtime" of the manuscript as last opened or saved by
     *  this editor. If the on-disk stamp differs at save time, the
     *  file was changed outside the app and autosave must not
     *  silently overwrite it (see the conflict flow in saveNow). */
    private var openedStamp: String? = null
    /** Why the last open attempt failed, for the user-facing note. */
    private var lastOpenError: String? = null
    /** The manuscript on disk changed externally; autosave is
     *  stopped until the writer decides (dialog in onResume /
     *  userSave). */
    private var conflictPending = false
    private var conflictDialogShowing = false
    /** One deliberate overwrite from the conflict dialog. */
    private var conflictOverwriteOnce = false
    // Reading and Zen modes, and the hardware-keyboard policy.
    private var readingMode = false
    private var zenMode = false
    private var kbShownInZen = false
    private var hwKeyboard = false
    // Display settings (persisted): one text size for both orientations,
    // line pitch and character spacing as multiples of it.
    private var textSizeSp = 24f
    private var linePitch = VerticalEditorView.LINE_PITCH
    private var charSpacing = 1.12f
    // Search bar, auxiliary key row, input assists (0.3.0).
    private lateinit var searchBar: LinearLayout
    private lateinit var replaceRow: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var replaceInput: EditText
    private lateinit var regexCheck: android.widget.CheckBox
    private lateinit var auxRowScroll: HorizontalScrollView
    private var searchOpen = false
    private var lastStatusNote = "保存済み"
    private var bracketAssist = true
    private var hPendingStart = -1
    private var hPendingInserted = ""
    private var hAssistBusy = false
    // The horizontal editor's character count, maintained by edit
    // deltas through its TextWatcher (spec item 28: the status bar
    // must not rescan a 1M-character document on every keystroke).
    // Seeded at open; the watcher sees every later change.
    private var hDocCount = 0
    private var hDocCountValid = false
    private var hRemovedCount = 0
    private val handler = Handler(Looper.getMainLooper())
    private val saveRunnable = Runnable { saveNow() }

    /** The project whose binder this editor was opened from
     *  (item 155): Back returns to the binder, and the menu's
     *  project entry leads to the same workplace. */
    private var fromProjectId: String? = null

    /** Where this editor was opened from, beyond the project
     *  binder (item 156): "diary" or "biblio". Back returns to
     *  that screen — it is still underneath — instead of Home,
     *  generalizing item 155's binder rule to the other
     *  workplaces a writer opens manuscripts from. */
    private var originScreen: String? = null

    /** True while text is being set programmatically (open,
     *  orientation switch): the change notifications those
     *  produce are not the writer's edits, so they must neither
     *  mark the manuscript dirty nor run the input assists
     *  (audit 2026-11-28). */
    private var loadingText = false

    /** Set when the current manuscript could not be decoded:
     *  saving is refused so the unreadable original is never
     *  overwritten by an empty buffer. */
    private var decodeFailed = false

    /** The exact edit an editor just reported (position, removed
     *  text, inserted text), consumed by noteEditForUndo so it
     *  does not diff the whole document on every keystroke. */
    private var pendingDelta: Triple<Int, String, String>? = null
    private var hPendingRemoved = ""

    /** Total characters held by the undo stack, maintained
     *  incrementally: summing the whole stack on every edit made
     *  typing heavier the longer the history grew. */
    private var undoChars = 0

    /** Search results cache: rebuilt only when the query or the
     *  document version changes. */
    private var docVersion = 0
    private var matchCache: List<Pair<Int, Int>>? = null
    private var matchCacheKey: String? = null

    /** Display-settings snapshot: onResume re-applies the font
     *  and layout only when a setting actually changed. */
    private var appliedDisplaySig: String? = null

    /** The resolved base typeface, cached by its setting key. */
    private var typefaceCacheKey: String? = null
    private var typefaceCache: Typeface? = null

    companion object {
        const val EXTRA_FILE = "file"
        const val EXTRA_URI = "uri"
        const val EXTRA_FROM_PROJECT = "from_project"
        const val EXTRA_FROM_DIARY = "from_diary"
        const val EXTRA_FROM_BIBLIO = "from_biblio"

        private const val REQUEST_CREATE_EPUB = 44
        private const val REQUEST_OUTLINE = 45
        private const val REQUEST_SCENARIO = 46
        private const val REQUEST_JOTTER = 47
        /** Whole-file load ceiling: 10 MB (≈3.3M Japanese chars,
         *  over 3x the 1M-char design target). */
        private const val MAX_OPEN_BYTES = 10_000_000L
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // The editor's bar button is the standard every other
    // screen now shares (Ui.barButton, UI unification
    // 2026-12-14): slim bars, because the stock button
    // minimum height (48dp) wasted a large strip of the
    // writing area on both bars (YNGMT, 0.3.1).
    private fun barButton(label: String): Button = Ui.barButton(this, label)

    private fun rule(heightDp: Int, color: Int = Color.BLACK): View = View(this).apply {
        setBackgroundColor(color)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp))
    }

    /** A system "Open with" launch (item 211) arrives as a
     *  VIEW/EDIT intent whose data is the file's Uri, while
     *  the app's own open paths pass the Uri as the EXTRA_URI
     *  string. Adopt the system form into the app's form so
     *  every downstream path (open, register, resume) works
     *  unchanged. A persistable grant is taken when the
     *  sender offers one, so the file can be reopened later;
     *  senders that offer only a one-time grant simply open
     *  for this session. */
    private fun adoptSystemOpenIntent() {
        val data = intent.data ?: return
        if (intent.action != Intent.ACTION_VIEW &&
            intent.action != Intent.ACTION_EDIT
        ) return
        try {
            val flags = intent.flags and
                (Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            if (flags != 0) {
                contentResolver.takePersistableUriPermission(data, flags)
            }
        } catch (e: Exception) {
            // Not persistable: the one-time grant on this
            // intent still lets the file open now.
        }
        intent.putExtra(EXTRA_URI, data.toString())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        adoptSystemOpenIntent()
        fromProjectId = intent.getStringExtra(EXTRA_FROM_PROJECT)
        originScreen = when {
            intent.hasExtra(EXTRA_FROM_DIARY) -> "diary"
            intent.hasExtra(EXTRA_FROM_BIBLIO) -> "biblio"
            else -> null
        }
        if (savedInstanceState != null) {
            pendingEpubTitle = savedInstanceState.getString("epub_title", "") ?: ""
            pendingEpubAuthor = savedInstanceState.getString("epub_author")
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rootLayout = root
        // The editor has no title bar, so its top menu band
        // sits directly under the Android status bar and
        // touches there pulled the system shade down
        // instead (YNGMT, 0.3.51). Give the root a top
        // clearance of one status-bar height.
        val sbId = resources.getIdentifier(
            "status_bar_height", "dimen", "android"
        )
        val sbH = if (sbId > 0) {
            resources.getDimensionPixelSize(sbId)
        } else {
            dp(24)
        }
        root.setPadding(0, sbH, 0, 0)

        // No separate title bar (0.3.1, YNGMT): the app-name / title row
        // only ate writing height. Its two actions live at the head of
        // the mode band instead, and the manuscript name already shows
        // in the status bar.

        // Mode band (v0.1: 編集 only; 縦/横 toggle on the right)
        band = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(0), dp(8), dp(0))
        }
        orientationButton = barButton("").apply { setOnClickListener { toggleOrientation() } }
        val homeButton = barButton("ホーム").apply { setOnClickListener { goHome() } }
        val listButton = barButton("作品").apply {
            setOnClickListener {
                saveNow()
                startActivity(Intent(this@EditorActivity, FileListActivity::class.java))
            }
        }
        val undoButton = barButton("戻す").apply { setOnClickListener { undo() } }
        val redoButton = barButton("進む").apply { setOnClickListener { redo() } }
        val saveButton = barButton("保存").apply { setOnClickListener { userSave() } }
        readButton = barButton("読む").apply {
            setOnClickListener { if (readingMode) exitReading(false) else enterReading() }
            setOnLongClickListener { enterZen(); true }
        }
        // Plan A (0.3.4, YNGMT's choice, Tateshiki-style): the band keeps
        // only what a writer touches while writing; everything else
        // (search, jump, convert, display, font, encoding, EPUB) lives
        // in the pulldown menu, the same hub pattern as Zen mode's.
        val menuButton = barButton("メニュー")
        menuButton.setOnClickListener { showMainMenu(menuButton) }
        // The jotter is one tap from the writing screen (spec 24).
        val jotterButton = barButton("ジョッター")
        jotterButton.setOnClickListener {
            saveNow()
            val intent = Intent(this, JotterActivity::class.java)
            intent.putExtra("pick", true)
            startActivityForResult(intent, REQUEST_JOTTER)
        }
        band.addView(homeButton); band.addView(listButton); band.addView(saveButton); band.addView(undoButton); band.addView(redoButton); band.addView(orientationButton); band.addView(readButton); band.addView(menuButton); band.addView(jotterButton)
        // Kept as insurance for narrow screens: if the band ever grows
        // past the screen width again it scrolls sideways by finger
        // instead of pushing buttons off the edge (the razr lesson).
        band.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val bandScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(band)
        }
        root.addView(bandScroll)
        root.addView(rule(1, Color.DKGRAY))

        // Editors
        editorFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        hEditor = object : EditText(this) {
            override fun onSelectionChanged(selStart: Int, selEnd: Int) {
                super.onSelectionChanged(selStart, selEnd)
                if (::statusView.isInitialized) updateStatus(lastStatusNote)
            }
        }.apply {
            typeface = Typeface.SERIF
            textSize = 20f
            // Same line pitch as vertical mode's column pitch.
            setLineSpacing(0f, VerticalEditorView.LINE_PITCH)
            setTextColor(Color.BLACK)
            setBackgroundColor(Color.WHITE)
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                    // The removed range, counted before it goes:
                    // half of the delta character count (item 28).
                    hRemovedCount = if (s != null && count > 0) {
                        countNonNewline(s, start, minOf(s.length, start + count))
                    } else 0
                    hPendingRemoved = if (s != null && count > 0) {
                        s.subSequence(start, minOf(s.length, start + count)).toString()
                    } else {
                        ""
                    }
                }
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (hDocCountValid && s != null) {
                        hDocCount += countNonNewline(s, start, minOf(s.length, start + count)) -
                            hRemovedCount
                    }
                    hPendingStart = start
                    hPendingInserted = if (s != null && count > 0) {
                        s.subSequence(start, minOf(s.length, start + count)).toString()
                    } else ""
                }
                override fun afterTextChanged(s: Editable?) {
                    if (loadingText) return
                    pendingDelta = Triple(hPendingStart, hPendingRemoved, hPendingInserted)
                    if (s != null && !hAssistBusy) {
                        hAssistBusy = true
                        try { assistHorizontal(s) } catch (t: Throwable) { /* assists never break typing */ }
                        hAssistBusy = false
                    }
                    markDirty()
                }
            })
            setOnKeyListener { _, keyCode, ev ->
                if (ev.action != android.view.KeyEvent.ACTION_DOWN) {
                    false
                } else if (scenarioMode && keyCode == android.view.KeyEvent.KEYCODE_TAB) {
                    cycleScenarioElement(ev.isShiftPressed)
                    true
                } else if (scenarioMode && keyCode == android.view.KeyEvent.KEYCODE_ENTER &&
                    scenarioEnterAssist()
                ) {
                    true
                } else if (keyCode == android.view.KeyEvent.KEYCODE_TAB) {
                    if (ev.isShiftPressed) outdentHorizontal() else insertIntoHorizontal("\t")
                    true
                } else false
            }
        }
        vEditor = VerticalEditorView(this).apply {
            onPageTurned = { EInk.notePageTurn(this@EditorActivity) }
            textSizePx = dp(24).toFloat()
            onTextChanged = {
                pendingDelta = lastDelta
                if (!loadingText) markDirty()
            }
            onShowKeyboardRequest = { onTextDoubleTap() }
            onZenMenuRequest = { showZenMenu() }
            onUndoRequest = { undo() }
            onRedoRequest = { redo() }
            onSelectionChanged = { updateStatus(lastStatusNote) }
            scenarioTabHandler = { shift ->
                if (scenarioMode) {
                    cycleScenarioElement(shift)
                    true
                } else false
            }
            scenarioEnterHandler = {
                if (scenarioMode) scenarioEnterAssist() else false
            }
        }
        editorFrame.addView(hEditor)
        editorFrame.addView(vEditor)
        // The only floating button left inside the text area: a
        // keyboard hide button (bottom corner) that appears only while
        // the software keyboard is up, and never in Zen mode — Zen has
        // no on-screen buttons at all (0.3.1); its pulldown menu opens
        // with a two-finger tap, a long press, a right click, or ESC.
        kbHideButton = smallOverlayButton("隠す").apply {
            visibility = View.GONE
            setOnClickListener {
                hideAllKeyboards()
                kbShownInZen = false
            }
        }
        editorFrame.addView(kbHideButton, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) })
        rootLayout.viewTreeObserver.addOnGlobalLayoutListener {
            val rect = android.graphics.Rect()
            rootLayout.getWindowVisibleDisplayFrame(rect)
            val vis = rootLayout.height - rect.bottom > dp(100)
            if (vis != keyboardVisible) {
                keyboardVisible = vis
                kbHideButton.visibility = if (vis && !zenMode) View.VISIBLE else View.GONE
                if (zenMode) kbShownInZen = vis
                refreshAuxRow()
            }
        }
        root.addView(editorFrame)

        // Search / replace bar (hidden until 検索 or Ctrl+F).
        searchBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        searchInput = EditText(this).apply {
            hint = "検索"
            textSize = 15f
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        searchRow.addView(searchInput)
        searchRow.addView(barButton("前へ").apply { setOnClickListener { findStep(-1) } })
        searchRow.addView(barButton("次へ").apply { setOnClickListener { findStep(1) } })
        searchRow.addView(barButton("置換").apply {
            setOnClickListener {
                replaceRow.visibility =
                    if (replaceRow.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        })
        searchRow.addView(barButton("閉じる").apply { setOnClickListener { toggleSearchBar() } })
        searchBar.addView(searchRow)
        replaceRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        replaceInput = EditText(this).apply {
            hint = "置換"
            textSize = 15f
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        replaceRow.addView(replaceInput)
        replaceRow.addView(barButton("置換").apply { setOnClickListener { replaceOne() } })
        replaceRow.addView(barButton("全置換").apply { setOnClickListener { replaceAll() } })
        regexCheck = android.widget.CheckBox(this).apply { text = "正規表現"; textSize = 13f }
        replaceRow.addView(regexCheck)
        searchBar.addView(replaceRow)
        root.addView(searchBar)

        // Auxiliary key row: shown while the software keyboard is up, so
        // caret keys and clipboard actions exist without a hardware
        // keyboard (decided in the spec long ago, built now).
        auxRowScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
        }
        val auxRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun auxBtn(label: String, action: () -> Unit) =
            barButton(label).apply { setOnClickListener { action() } }
        auxRow.addView(auxBtn("←") { auxArrow(android.view.KeyEvent.KEYCODE_DPAD_LEFT) })
        auxRow.addView(auxBtn("→") { auxArrow(android.view.KeyEvent.KEYCODE_DPAD_RIGHT) })
        auxRow.addView(auxBtn("↑") { auxArrow(android.view.KeyEvent.KEYCODE_DPAD_UP) })
        auxRow.addView(auxBtn("↓") { auxArrow(android.view.KeyEvent.KEYCODE_DPAD_DOWN) })
        auxRow.addView(auxBtn("コピー") { auxCopy() })
        auxRow.addView(auxBtn("切取り") { auxCut() })
        auxRow.addView(auxBtn("貼付") { auxPaste() })
        auxRow.addView(auxBtn("全選択") { auxSelectAll() })
        auxRow.addView(auxBtn("Tab") { auxTab() })
        auxRow.addView(auxBtn("戻す") { undo() })
        auxRow.addView(auxBtn("進む") { redo() })
        auxRowScroll.addView(auxRow)
        root.addView(auxRowScroll)

        applyFont()
        loadDisplayPrefs()
        applyDisplaySettings()
        hEditor.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                hLastDownX = ev.x; hLastDownY = ev.y
            }
            if (zenMode) {
                // Zen in horizontal writing: a two-finger tap asks for
                // the pulldown menu, same as in vertical writing.
                when (ev.actionMasked) {
                    MotionEvent.ACTION_POINTER_DOWN ->
                        if (ev.pointerCount == 2) hTwoFingerDownAt = ev.eventTime
                    MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                        if (hTwoFingerDownAt >= 0 && ev.eventTime - hTwoFingerDownAt < 300) {
                            showZenMenu()
                        }
                        hTwoFingerDownAt = -1L
                    }
                    MotionEvent.ACTION_CANCEL -> hTwoFingerDownAt = -1L
                }
            }
            if (readingMode) {
                hGestureDetector.onTouchEvent(ev)
            } else if (!zenMode &&
                ev.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE) {
                // Item 195: finger scroll layered over
                // the stock EditText (mouse keeps the
                // platform's drag selection).
                handleHorizontalScrollTouch(ev)
            } else {
                false
            }
        }
        // Long press in horizontal writing opens the same edit
        // menu as in vertical writing (2026-12-14, YNGMT): the
        // run of like characters under the finger is selected
        // first, then the menu offers copy / cut / paste /
        // select-all. Returning true keeps the platform's own
        // selection toolbar from appearing instead. In Zen
        // mode a long press asks for the pulldown menu, as in
        // vertical writing; reading mode keeps the platform's
        // long press.
        hEditor.setOnLongClickListener {
            when {
                zenMode -> {
                    showZenMenu()
                    true
                }
                readingMode -> false
                else -> {
                    selectRunHorizontal(hLastDownX, hLastDownY)
                    showHorizontalEditMenu()
                    true
                }
            }
        }

        // Status bar: the manuscript name on the left (ellipsised in
        // the middle, so a long name can never push the rest off the
        // screen) and a fixed info block on the right that always
        // shows in full. No battery: the phone's own status bar
        // already shows it, and this bar is for the manuscript.
        root.addView(rule(3))
        val statusBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        statusView = TextView(this).apply {
            textSize = 13f; setTextColor(Color.BLACK)
            setPadding(dp(12), dp(2), dp(6), dp(2))
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            // Tapping the name renames the manuscript: the file
            // name is the writer's to choose (0.3.2).
            setOnClickListener { showRenameDialog() }
        }
        statusInfoView = TextView(this).apply {
            textSize = 13f; setTextColor(Color.BLACK)
            setPadding(dp(6), dp(2), dp(12), dp(2))
            setSingleLine(true)
        }
        statusBar.addView(statusView)
        statusBar.addView(statusInfoView)
        root.addView(statusBar)
        setContentView(root)

        // Restore (§22): explicit file extra wins; otherwise state decides.
        // A failure here must NEVER bounce the writer back to Home —
        // from the writer's seat that reads as "the file won't open".
        // Recover in place with a blank manuscript, say what happened,
        // and leave the cause in the log (Home shows it).
        try {
            restore()
        } catch (t: Throwable) {
            recordCrash(this, t)
            logOpen("restore() threw: ${t.javaClass.simpleName}: ${t.message}")
            openEmergencyBlank("開く処理で問題が起きました")
        }
    }

    /** Append one line about an open attempt to the crash log
     *  (Home displays it), so a single screenshot of the log names
     *  the exact step that failed. Never throws. */
    private fun logOpen(event: String) {
        try {
            val line = "OPEN ${java.time.LocalDateTime.now()} $event\n"
            java.io.File(Storage.logsDir(this), "crash-log.txt")
                .appendText(line, Charsets.UTF_8)
        } catch (e: Exception) {
            // Logging must never break opening.
        }
    }

    /** A requested manuscript could not be opened: land
     *  on a fresh blank manuscript, never on some other
     *  existing text (item 145). The failure itself is
     *  announced by notifyOpenFailure and the open log. */
    private fun openBlankManuscript() {
        val f = Storage.uniqueNewFile(this, "無題").apply {
            if (!exists()) writeText("", Charsets.UTF_8)
        }
        currentFile = f
        currentUri = null
        currentDisplayName = f.name
        vertical = true
        openedStamp = null
        openDecoded(ByteArray(0), 0, f.nameWithoutExtension)
    }

    /** Last-resort in-editor recovery: a blank untitled manuscript,
     *  so the writer always lands in a working editor. */
    private fun openEmergencyBlank(reason: String) {
        try {
            val f = Storage.uniqueNewFile(this, "無題").apply {
                if (!exists()) writeText("", Charsets.UTF_8)
            }
            currentFile = f
            currentUri = null
            currentDisplayName = f.name
            vertical = true
            openedStamp = null
            openDecoded(ByteArray(0), 0, f.nameWithoutExtension)
            applyOrientation()
            persistState()
            Toast.makeText(
                this, "$reason。無題を開きました（原因はホームのログに記録しました）",
                Toast.LENGTH_LONG
            ).show()
        } catch (t: Throwable) {
            recordCrash(this, t)
        }
    }

    /** A new open request delivered to a living editor (instead of
     *  a fresh instance) must be honoured, not ignored: save the
     *  current manuscript, then open the requested one. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        adoptSystemOpenIntent()
        val hasTarget = intent.getStringExtra(EXTRA_URI) != null ||
            intent.getStringExtra(EXTRA_FILE) != null
        if (!hasTarget) return
        setIntent(intent)
        fromProjectId = intent.getStringExtra(EXTRA_FROM_PROJECT)
        originScreen = when {
            intent.hasExtra(EXTRA_FROM_DIARY) -> "diary"
            intent.hasExtra(EXTRA_FROM_BIBLIO) -> "biblio"
            else -> null
        }
        if (conflictPending) {
            maybeShowConflictDialog()
            return
        }
        try {
            saveNow()
            restore()
        } catch (t: Throwable) {
            recordCrash(this, t)
            logOpen("onNewIntent restore threw: ${t.javaClass.simpleName}: ${t.message}")
            openEmergencyBlank("開く処理で問題が起きました")
        }
    }

    /** Open the requested or recorded manuscript, then
     *  record what actually ended up open as the current
     *  manuscript (item 145). The record used to be
     *  written only when saving, so right after an
     *  explicit open (new manuscript, file list, picker)
     *  it still pointed at the previous manuscript, and
     *  the resume-time rename follower reopened that
     *  previous manuscript over the new one. */
    private fun restore() {
        restoreImpl()
        persistState()
    }

    private fun restoreImpl() {
        val state = Storage.loadState(this)
        val extraFile = intent.getStringExtra(EXTRA_FILE)
        val extraUri = intent.getStringExtra(EXTRA_URI)
        when {
            extraUri != null -> {
                val uri = Uri.parse(extraUri)
                val name = displayNameFor(uri)
                if (!openExternal(uri, name, state.positions[extraUri] ?: 0)) {
                    logOpen("picker/filelist uri FAILED name=$name reason=$lastOpenError")
                    notifyOpenFailure(name)
                    openBlankManuscript()
                } else {
                    logOpen("picker/filelist uri OK name=$name")
                }
            }
            extraFile != null -> {
                val file = Storage.resolveManuscriptFile(this, extraFile)
                if (!openFile(file, state.positions[extraFile] ?: 0)) {
                    logOpen("file FAILED name=$extraFile reason=$lastOpenError")
                    notifyOpenFailure(extraFile)
                    openBlankManuscript()
                } else {
                    logOpen("file OK name=$extraFile")
                }
            }
            state.currentUri != null -> {
                val key = state.currentUri!!
                val uri = Uri.parse(key)
                if (!openExternal(uri, displayNameFor(uri), state.positions[key] ?: 0)) {
                    // The manuscript was deleted or moved outside the
                    // app (crash record 2026-11-25: resuming onto the
                    // deleted Documents/自動保存 file terminated the
                    // session). A missing file is a normal situation:
                    // try the internal backup, then a file with the
                    // same name in the current folders — copied back,
                    // or rehoused by the folder migration — then fall
                    // back. Never terminate, and say what happened.
                    val name = displayNameFor(uri)
                    val recovered = openBackup(key, name, state.positions[key] ?: 0, uri)
                    if (!recovered) {
                        pruneDeadUri(key)
                        if (!openSameName(state, name)) {
                            notifyOpenFailure(name)
                            openFallback(state)
                        }
                    }
                }
            }
            state.currentFile != null -> {
                val key = state.currentFile!!
                val file = Storage.resolveManuscriptFile(this, key)
                if (!openFile(file, state.positions[key] ?: 0)) {
                    val recovered = openBackup(key, key, state.positions[key] ?: 0, null)
                    if (!recovered) {
                        pruneDeadFile(key)
                        if (!openSameName(state, key)) {
                            notifyOpenFailure(key)
                            openFallback(state)
                        }
                    }
                }
            }
            else -> openFallback(state)
        }
        try {
            applyOrientation()
        } catch (t: Throwable) {
            recordCrash(this, t)
            logOpen("applyOrientation threw after open: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /** A fallback or recovery must announce itself: silently landing
     *  the writer in a different manuscript than the one they left
     *  is how people end up editing the wrong text. */
    private fun notifyOpenFailure(name: String) {
        val reason = lastOpenError ?: "開けませんでした"
        Toast.makeText(this, "『${name}』は${reason}", Toast.LENGTH_LONG).show()
    }

    /** Forget a Uri that no longer opens, so neither the resume
     *  pointer nor the file list keeps aiming at a corpse. */
    private fun pruneDeadUri(key: String) {
        val state = Storage.loadState(this)
        if (state.currentUri == key) state.currentUri = null
        state.positions.remove(key)
        Storage.saveState(this, state)
        Storage.unregisterExternal(this, key)
    }

    private fun pruneDeadFile(key: String) {
        val state = Storage.loadState(this)
        if (state.currentFile == key) state.currentFile = null
        state.positions.remove(key)
        Storage.saveState(this, state)
    }

    /** Recover a manuscript from its internal one-generation backup
     *  when the manuscript itself cannot be read. The identity (Uri
     *  or file) is kept, so a later save still aims at the right
     *  place if it comes back. */
    private fun openBackup(key: String, name: String, caret: Int, uri: Uri?): Boolean {
        val bytes = Storage.readBackup(this, key) ?: return false
        if (uri != null) {
            currentFile = null
            currentUri = uri
            currentDisplayName = name
        } else {
            currentFile = Storage.resolveManuscriptFile(this, key)
            currentUri = null
            currentDisplayName = name
        }
        vertical = Storage.loadState(this).orientations[key] ?: true
        scenarioMode = Storage.loadState(this).scenario.contains(key)
        openedStamp = null // the on-disk state is unknown; do not fight it
        openDecoded(bytes, caret, name.substringBeforeLast('.', name))
        updateStatus("バックアップから復元")
        Toast.makeText(this, "『${name}』をバックアップから復元しました", Toast.LENGTH_LONG).show()
        return true
    }

    /** A manuscript with this name anywhere in the SCRIPTORIUM
     *  folder (tree) or the app folder: the user's file, copied
     *  back after deletion. */
    private fun openSameName(state: Storage.AppState, name: String): Boolean {
        val doc = Storage.findTreeDocAnywhere(this, name)
        if (doc != null) {
            return openExternal(doc.uri, doc.name, state.positions[doc.uri.toString()] ?: 0)
        }
        val f = File(Storage.docsDir(this), name)
        if (f.exists() && !Storage.isNonManuscript(name)) {
            return openFile(
                f,
                state.positions[storedPathOf(f)] ?: state.positions[name] ?: 0
            )
        }
        return false
    }

    private fun openFallback(state: Storage.AppState) {
        val doc = Storage.listTreeDocs(this, Storage.FOLDER_AUTO).firstOrNull()
        if (doc != null) {
            openExternal(doc.uri, doc.name, state.positions[doc.uri.toString()] ?: 0)
        } else {
            val file = Storage.listManuscripts(this).firstOrNull()
                ?: Storage.uniqueNewFile(this, "無題").apply { writeText("", Charsets.UTF_8) }
            openFile(
                file,
                state.positions[storedPathOf(file)] ?: state.positions[file.name] ?: 0
            )
        }
    }

    private fun displayNameFor(uri: Uri): String =
        Storage.externalFiles(this).firstOrNull { it.first == uri.toString() }?.second
            ?: ExternalFiles.displayName(contentResolver, uri)

    /** The largest file the editor will load whole. The design
     *  target is 1M characters (≈3 MB); this ceiling leaves generous
     *  headroom while keeping a stray huge file from exhausting the
     *  256 MB-class target devices. */
    private fun tooLarge(size: Long): Boolean = size > MAX_OPEN_BYTES

    /** Open a Uri manuscript. Returns false when it cannot be read —
     *  a deleted or moved file is a normal situation, never a crash;
     *  the caller prunes the dead pointer and falls back. On success
     *  the manuscript's own direction, its external-change stamp,
     *  and its internal backup are all recorded here. */
    private fun openExternal(uri: Uri, name: String, caret: Int,
                             forceCharset: String? = null): Boolean {
        lastOpenError = null
        val knownSize = try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)
                ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L } ?: -1L
        } catch (e: Exception) {
            -1L
        }
        if (knownSize >= 0 && tooLarge(knownSize)) {
            lastOpenError = "大きすぎるため開けませんでした（上限 ${MAX_OPEN_BYTES / 1_000_000}MB）"
            return false
        }
        val bytes = try {
            contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (e: Exception) {
            null
        } ?: run {
            lastOpenError = "開けませんでした"
            return false
        }
        if (tooLarge(bytes.size.toLong())) {
            lastOpenError = "大きすぎるため開けませんでした（上限 ${MAX_OPEN_BYTES / 1_000_000}MB）"
            return false
        }
        currentFile = null
        currentUri = uri
        currentDisplayName = name
        val st = Storage.loadState(this)
        vertical = st.orientations[uri.toString()] ?: true
        scenarioMode = st.scenario.contains(uri.toString())
        openedStamp = stampOfUri(uri)
        openDecoded(bytes, caret, name.substringBeforeLast('.', name), forceCharset)
        return true
    }

    /** Open an app-folder manuscript. Returns false when the file is
     *  missing or unreadable — an unreadable file must NOT be opened
     *  as an empty document (autosave would then overwrite whatever
     *  was there). An existing empty file opens fine. */
    private fun openFile(file: File, caret: Int,
                         forceCharset: String? = null): Boolean {
        lastOpenError = null
        if (Storage.isNonManuscript(file.name)) {
            // The app's own log files are not manuscripts. Refusing
            // here — not just in the file list — is what stops a
            // poisoned resume state from opening the log forever:
            // the caller prunes the dead pointer and falls back.
            lastOpenError = "開けませんでした"
            return false
        }
        if (!file.exists()) {
            lastOpenError = "開けませんでした"
            return false
        }
        if (tooLarge(file.length())) {
            lastOpenError = "大きすぎるため開けませんでした（上限 ${MAX_OPEN_BYTES / 1_000_000}MB）"
            return false
        }
        val bytes = try {
            file.readBytes()
        } catch (e: Exception) {
            lastOpenError = "開けませんでした"
            return false
        }
        currentFile = file
        currentUri = null
        currentDisplayName = file.name
        val key = storedPathOf(file)
        val st = Storage.loadState(this)
        vertical = st.orientations[key] ?: st.orientations[file.name] ?: true
        scenarioMode = st.scenario.contains(key) || st.scenario.contains(file.name)
        openedStamp = stampOfFile(file)
        openDecoded(bytes, caret, file.nameWithoutExtension, forceCharset)
        return true
    }

    /** "size:mtime" of a file, or null when it cannot be stat'ed. */
    private fun stampOfFile(file: File): String? =
        try {
            if (file.exists()) "${file.length()}:${file.lastModified()}" else null
        } catch (e: Exception) {
            null
        }

    /** "size:mtime" of a document Uri, from its descriptor length
     *  and the provider's last-modified column; null when neither
     *  is available (the external-change check then stays off for
     *  this manuscript rather than guessing). */
    private fun stampOfUri(uri: Uri): String? {
        var size = -1L
        try {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { size = it.length }
        } catch (e: Exception) {
            // size stays unknown
        }
        var modified = -1L
        try {
            contentResolver.query(
                uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null
            )?.use { c -> if (c.moveToFirst() && !c.isNull(0)) modified = c.getLong(0) }
        } catch (e: Exception) {
            // modified stays unknown
        }
        return if (size >= 0 || modified >= 0) "$size:$modified" else null
    }

    private fun openDecoded(bytes: ByteArray, caret: Int, title: String,
                            forceCharset: String? = null) {
        var failed = false
        val decoded = try {
            if (forceCharset != null) Encodings.decodeWith(bytes, forceCharset)
            else Encodings.decode(bytes)
        } catch (e: Exception) {
            failed = true
            Encodings.Decoded("", "UTF-8", false)
        }
        decodeFailed = failed
        fileCharsetName = decoded.charsetName
        fileBom = decoded.bom
        fileNewline = Encodings.detectNewline(decoded.text)
        val text = Encodings.normalizeNewlines(decoded.text)
        // The open-position setting (item 168): the
        // stored per-file position, the end, or the
        // start, after the Pomera's cursor-position
        // choice.
        val openCaret = when (
            fontPrefs().getString("open_position", "last")
        ) {
            "end" -> text.length
            "start" -> 0
            else -> caret
        }
        undoStack.clear()
        redoStack.clear()
        undoChars = 0
        pendingDelta = null
        snapshotText = text
        snapshotCaret = openCaret
        // Programmatic set: the watchers must not read it as the
        // writer typing (it used to schedule a save of the just-
        // opened content — and of an empty buffer when the decode
        // had failed).
        loadingText = true
        vEditor.setText(text, openCaret)
        hEditor.setText(text)
        loadingText = false
        handler.removeCallbacks(saveRunnable)
        hEditor.setSelection(openCaret.coerceIn(0, text.length))
        // Both editors are set before layout: the
        // selection alone does not scroll the horizontal
        // editor, and the vertical view pays its own
        // restore debt on size (item 161). Once laid
        // out, bring the restored caret into view on
        // whichever editor is showing.
        val caretPos = openCaret.coerceIn(0, text.length)
        hEditor.post {
            if (vertical) {
                vEditor.ensureCaretVisible()
            } else {
                hEditor.bringPointIntoView(caretPos)
            }
        }
        vEditor.scenarioBand = scenarioMode
        hDocCount = Counts.count(text)
        hDocCountValid = true
        dirty = false
        updateStatus("保存済み")
    }

    private fun currentText(): String =
        if (vertical) vEditor.editable.toString() else hEditor.text.toString()

    /** Share the manuscript itself as a .txt file through
     *  the system share sheet, so Bluetooth (and any other
     *  file receiver) can be chosen as the destination
     *  (spec item 212). The current text is shared as it
     *  stands, unsaved edits included; the file goes
     *  through the app cache and a FileProvider, so
     *  nothing is left in the user's folders by sharing
     *  alone. A .md manuscript is sent as .txt too: the
     *  point is a plain text file the other side can open
     *  anywhere. */
    private fun shareManuscriptTxt() {
        try {
            val rawName = currentFile?.name
                ?: currentUri?.let { displayNameFor(it) }
                ?: "無題"
            val base = rawName.substringBeforeLast('.', rawName)
                .replace('/', '_').replace('\\', '_')
                .ifEmpty { "無題" }
            val dir = java.io.File(cacheDir, "share").apply { mkdirs() }
            val file = java.io.File(dir, "$base.txt")
            file.writeText(currentText(), Charsets.UTF_8)
            val uri = androidx.core.content.FileProvider.getUriForFile(
                this, "jp.vwe.editor.fileprovider", file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, ".txtで共有"))
        } catch (e: Exception) {
            Toast.makeText(this, "共有できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    /** Code points excluding CR/LF — the same rule as Counts. */
    private fun countNonNewline(s: CharSequence, from: Int, to: Int): Int {
        var n = 0
        var i = from
        val end = minOf(to, s.length)
        while (i < end) {
            val c = s[i]
            if (c != '\r' && c != '\n') n++
            i += Character.charCount(Character.codePointAt(s, i))
        }
        return n
    }

    /** The document's character count from the delta counters
     *  when they are valid; a full count (once) otherwise. */
    private fun docCharCount(): Int {
        if (vertical) {
            vEditor.countedChars()?.let { return it }
        } else if (hDocCountValid) {
            return hDocCount
        }
        return Counts.count(currentText())
    }

    private fun currentCaret(): Int =
        if (vertical) vEditor.getCaret() else hEditor.selectionStart.coerceAtLeast(0)

    private fun toggleOrientation() {
        val text = currentText()
        val caret = currentCaret()
        vertical = !vertical
        loadingText = true
        if (vertical) {
            vEditor.setText(text, caret)
        } else {
            hEditor.setText(text)
            hEditor.setSelection(caret.coerceIn(0, text.length))
        }
        loadingText = false
        applyOrientation()
        persistState()
    }

    private fun applyOrientation() {
        // Re-assert the display settings on every orientation switch, so
        // both editors provably hold the identical pixel text size at the
        // moment the user compares them (the font-size drift YNGMT kept
        // reporting between vertical and horizontal writing).
        applyDisplaySettings()
        vEditor.visibility = if (vertical) View.VISIBLE else View.GONE
        hEditor.visibility = if (vertical) View.GONE else View.VISIBLE
        orientationButton.text = if (vertical) "縦書き" else "横書き"
        (if (vertical) vEditor else hEditor).requestFocus()
        if (vertical) vEditor.ensureCaretVisible()
    }

    private fun markDirty() {
        noteEditForUndo()
        docVersion++
        dirty = true
        updateStatus("未保存")
        handler.removeCallbacks(saveRunnable)
        handler.postDelayed(saveRunnable, 1000)
    }

    private fun updateStatus(note: String) {
        if (!::statusView.isInitialized) return
        lastStatusNote = note
        val name = if (currentUri != null) currentDisplayName else (currentFile?.name ?: return)
        val count = docCharCount()
        val sheets = (count + 399) / 400
        val (ss, se) = currentSelRange()
        val sel = if (se > ss) "　選択${Counts.count(currentText().substring(ss, se))}字" else ""
        statusView.text = name
        val scenario = if (scenarioMode) {
            "　シナリオ：${ScenarioMode.labelOf(ScenarioMode.classify(scenarioCurrentLine()))}"
        } else ""
        statusInfoView.text = "${count}字（${sheets}枚）$sel$scenario　$note　$fileCharsetName"
    }

    private fun currentSelRange(): Pair<Int, Int> =
        if (vertical) {
            val a = android.text.Selection.getSelectionStart(vEditor.editable).coerceAtLeast(0)
            val b = android.text.Selection.getSelectionEnd(vEditor.editable).coerceAtLeast(0)
            minOf(a, b) to maxOf(a, b)
        } else {
            val a = hEditor.selectionStart.coerceAtLeast(0)
            val b = hEditor.selectionEnd.coerceAtLeast(0)
            minOf(a, b) to maxOf(a, b)
        }

    /** The stored form of a manuscript file: relative to the
     *  documents folder when it lives there, else absolute. */
    private fun storedPathOf(f: File): String {
        val docsPath = Storage.docsDir(this).absolutePath
        return if (f.absolutePath.startsWith("$docsPath/")) {
            f.absolutePath.removePrefix("$docsPath/")
        } else {
            f.absolutePath
        }
    }

    /** THE identity key of the open manuscript — one form for
     *  positions, orientations, scenario membership, backups and
     *  the rename follower. Until 0.3.69 the file form was
     *  sometimes the bare name and sometimes the stored path, so
     *  a manuscript in a subfolder (a diary entry) never matched
     *  itself: the rename follower reopened it on every resume
     *  and its direction/scenario registration missed
     *  (audit 2026-11-28). */
    private fun identityKey(): String? =
        currentUri?.toString() ?: currentFile?.let { storedPathOf(it) }

    private fun persistState() {
        val state = Storage.loadState(this)
        state.currentUri = currentUri?.toString()
        state.currentFile = currentFile?.let { storedPathOf(it) }
        if (currentUri == null && currentFile == null) return
        state.vertical = vertical
        // Direction is a per-manuscript property (0.3.12): record
        // the current manuscript's direction under its own key —
        // the identity key, the same form positions use (item
        // 156). New manuscripts have no entry and open vertical.
        val key = identityKey() ?: return
        state.positions[key] = currentCaret()
        state.orientations[key] = vertical
        if (scenarioMode) state.scenario.add(key) else state.scenario.remove(key)
        state.charCounts[key] = docCharCount()
        Storage.saveState(this, state)
    }

    /** The current on-disk stamp of the open manuscript, in the
     *  same form as [openedStamp]; null when it cannot be read. */
    private fun currentTargetStamp(): String? {
        val uri = currentUri
        if (uri != null) return stampOfUri(uri)
        val f = currentFile ?: return null
        return stampOfFile(f)
    }

    /** Save the working manuscript. Writes are verified: a plain
     *  file is written to a temporary sibling and renamed over the
     *  target (never a half-written manuscript), and a deliberate
     *  save of a Uri manuscript reads the result back and compares
     *  its size. Before any write, the on-disk stamp is compared
     *  with the stamp at open/last save: if the file changed
     *  outside the app, saving stops and the writer decides
     *  (external-change conflict) instead of silently overwriting
     *  someone else's newer text. */
    private fun saveNow(verify: Boolean = false): Boolean {
        if (conflictPending && !conflictOverwriteOnce) {
            updateStatus("外部で変更されています")
            persistState()
            return false
        }
        if (decodeFailed) {
            updateStatus("読み込めなかったため保存できません")
            persistState()
            return false
        }
        if (!dirty && !conflictOverwriteOnce) {
            // Nothing to write. The scheduled autosave after an
            // open used to write the just-read content straight
            // back (and, when the read had failed into an empty
            // decode, would have overwritten the original with
            // nothing). Skipping also ends the per-pause full
            // verify re-read of Uri manuscripts.
            persistState()
            return true
        }
        if (!conflictOverwriteOnce) {
            val stampNow = currentTargetStamp()
            val stampWas = openedStamp
            if (stampNow != null && stampWas != null && stampNow != stampWas) {
                conflictPending = true
                updateStatus("外部で変更されています")
                persistState()
                return false
            }
        }
        val bytes = Encodings.encode(currentText(), fileCharsetName, fileBom, fileNewline)
        try {
            val uri = currentUri
            if (uri != null) {
                val out = contentResolver.openOutputStream(uri, "wt")
                    ?: throw IllegalStateException("no output stream")
                out.use { it.write(bytes) }
                if (verify) {
                    val back = contentResolver.openInputStream(uri)?.use { s ->
                        var total = 0L
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = s.read(buf)
                            if (n < 0) break
                            total += n
                        }
                        total
                    } ?: -1L
                    if (back != bytes.size.toLong()) throw IllegalStateException("verify failed")
                }
                openedStamp = stampOfUri(uri)
                Storage.saveBackup(this, uri.toString(), bytes)
            } else {
                val f = currentFile ?: return false
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeBytes(bytes)
                if (tmp.length() != bytes.size.toLong()) {
                    tmp.delete()
                    throw IllegalStateException("verify failed")
                }
                if (!tmp.renameTo(f)) {
                    // Some filesystems refuse to rename over an
                    // existing file; fall back to a direct write of
                    // the verified temporary content.
                    f.writeBytes(tmp.readBytes())
                    tmp.delete()
                }
                openedStamp = stampOfFile(f)
                Storage.saveBackup(this, storedPathOf(f), bytes)
            }
            dirty = false
            conflictPending = false
            conflictOverwriteOnce = false
            updateStatus("保存済み")
            persistState()
            return true
        } catch (e: Exception) {
            updateStatus("保存失敗")
        }
        persistState()
        return false
    }

    /** Ask the writer what to do about an external change: the file
     *  on disk is newer than the one this editor opened, so someone
     *  (another app, a sync, a file manager) touched it. Autosave
     *  stays stopped until this is answered. */
    private fun maybeShowConflictDialog() {
        if (!conflictPending || conflictDialogShowing || isFinishing) return
        conflictDialogShowing = true
        AlertDialog.Builder(this)
            .setTitle("ファイルが外部で変更されています")
            .setMessage("『${currentDisplayName}』は、開いた後にアプリの外で変更されました。自動保存は止まっています。")
            .setPositiveButton("上書き保存する") { _, _ ->
                conflictDialogShowing = false
                conflictOverwriteOnce = true
                saveNow(verify = true)
            }
            .setNegativeButton("読み直す（編集内容は失われます）") { _, _ ->
                conflictDialogShowing = false
                val uri = currentUri
                val f = currentFile
                val caret = identityKey()?.let {
                    Storage.loadState(this).positions[it]
                } ?: 0
                val ok = when {
                    uri != null -> openExternal(uri, currentDisplayName, caret)
                    f != null -> openFile(f, caret)
                    else -> false
                }
                if (ok) {
                    conflictPending = false
                } else {
                    // The conflict stands: autosave stays stopped
                    // and the edits stay in memory rather than
                    // silently overwriting the newer file.
                    Toast.makeText(this, "読み直せませんでした", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("編集内容を別名で保存") { _, _ ->
                conflictDialogShowing = false
                saveEditedCopyAside()
            }
            .setOnDismissListener { conflictDialogShowing = false }
            .show()
    }

    /** Keeps the in-memory edits as a separate manuscript so
     *  a conflict never forces the writer to choose between the
     *  two versions (item 156). The conflict itself stays open. */
    private fun saveEditedCopyAside() {
        val base = currentDisplayName.ifBlank { "原稿" }
        val f = Storage.uniqueNewFile(this, base)
        try {
            val bytes = Encodings.encode(
                currentText(), fileCharsetName, fileBom, fileNewline
            )
            f.writeBytes(bytes)
            Toast.makeText(
                this, "『${f.name}』に編集内容を保存しました", Toast.LENGTH_LONG
            ).show()
        } catch (e: Exception) {
            Toast.makeText(this, "別名保存に失敗しました", Toast.LENGTH_SHORT).show()
        }
    }

    /** The user's deliberate save, following the standard editor flow:
     *  a manuscript that still carries its automatic name （無題） is
     *  asked for a real name first — like every other editor's first
     *  save — and only then becomes the 確定 copy. The 確定 copy that
     *  was there before is preserved in 旧版 instead of being
     *  overwritten. */
    private fun userSave() {
        if (conflictPending) {
            maybeShowConflictDialog()
            return
        }
        if (!saveNow(verify = true)) {
            updateStatus("保存に失敗しました")
            return
        }
        if (Regex("""^無題\d*\.(txt|md)$""").matches(currentDisplayName)) {
            showSaveAsDialog()
        } else {
            finishUserSave()
        }
    }

    /** First save of an untitled manuscript: ask for the name (the
     *  document's first line is suggested, as Word does), rename the
     *  manuscript to it, then save the 確定 copy. */
    private fun showSaveAsDialog() {
        val firstLine = currentText().lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.replace(Regex("""[\\/:*?"<>|]"""), "")
            ?.trim()?.take(30).orEmpty()
        val input = EditText(this).apply {
            setText(firstLine)
            setSelection(text.length)
            hint = "ファイル名"
        }
        AlertDialog.Builder(this)
            .setTitle("名前を付けて保存")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val base = Storage.cleanBaseName(input.text.toString())
                if (base == null) {
                    updateStatus("使えない名前です")
                    return@setPositiveButton
                }
                if (renameCurrentTo(base)) finishUserSave()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun finishUserSave() {
        val saveName = if (currentDisplayName.contains('.')) currentDisplayName else "$currentDisplayName.txt"
        val bytes = Encodings.encode(currentText(), fileCharsetName, fileBom, fileNewline)
        val ok = Storage.userSaveCopy(this, saveName, bytes)
        updateStatus(if (ok) "確定に保存しました" else "確定への保存に失敗")
    }

    private fun goHome() {
        if (conflictPending) {
            maybeShowConflictDialog()
            return
        }
        saveNow()
        val intent = Intent(this, HomeActivity::class.java)
        intent.putExtra(HomeActivity.EXTRA_SHOW_HOME, true)
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        startActivity(intent)
        finish()
    }

    private val inputDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(id: Int) = applyKeyboardPolicy()
        override fun onInputDeviceRemoved(id: Int) = applyKeyboardPolicy()
        override fun onInputDeviceChanged(id: Int) = applyKeyboardPolicy()
    }

    override fun onResume() {
        super.onResume()
        Prefs.get(this).edit().putString("last_mode", "editor").apply()
        val im = getSystemService(INPUT_SERVICE) as InputManager
        im.registerInputDeviceListener(inputDeviceListener, handler)
        applyKeyboardPolicy()
        // Settings changed on the settings screen
        // apply when this screen comes back (item 142).
        loadDisplayPrefs()
        val sig = displaySig()
        if (sig != appliedDisplaySig) {
            appliedDisplaySig = sig
            applyFont()
            applyDisplaySettings()
        }
        followStateIfRenamed()
        maybeShowConflictDialog()
    }

    /** The file list can rename the manuscript that is open here; the
     *  session state then points at the new name/uri. Follow it, so the
     *  editor never keeps writing to the old one. Only when nothing is
     *  unsaved — leaving this screen always saves first. */
    private fun followStateIfRenamed() {
        if (dirty) return
        val state = Storage.loadState(this)
        val myKey = identityKey() ?: return
        val stateKey = state.currentUri ?: state.currentFile ?: return
        if (stateKey == myKey) return
        if (state.currentUri != null) {
            val uri = Uri.parse(state.currentUri)
            if (!openExternal(uri, displayNameFor(uri), state.positions[state.currentUri] ?: 0)) {
                // The renamed target is gone too: keep the current
                // manuscript and forget the dead pointer.
                pruneDeadUri(state.currentUri!!)
            }
        } else if (state.currentFile != null) {
            val target = Storage.resolveManuscriptFile(this, state.currentFile!!)
            if (!openFile(target, state.positions[state.currentFile] ?: 0)) {
                // The renamed target is gone too: keep the current
                // manuscript and forget the dead pointer.
                pruneDeadFile(state.currentFile!!)
            }
        }
    }

    /** A cheap signature of everything applyFont and
     *  applyDisplaySettings read, so an ordinary return (from the
     *  jotter, the outline) does not re-typeset the manuscript. */
    private fun displaySig(): String {
        val prefs = fontPrefs()
        return listOf(
            prefs.getString("font_kind", ""), prefs.getString("font_path", ""),
            prefs.getBoolean("font_bold", false), prefs.getBoolean("font_italic", false),
            textSizeSp, linePitch, charSpacing,
            prefs.getBoolean("genkou_grid", false)
        ).joinToString("|")
    }

    override fun onPause() {
        super.onPause()
        val im = getSystemService(INPUT_SERVICE) as InputManager
        im.unregisterInputDeviceListener(inputDeviceListener)
        handler.removeCallbacks(saveRunnable)
        saveNow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyKeyboardPolicy()
    }

    override fun onBackPressed() {
        when {
            // Back closes the search bar first — the least
            // surprising order for a writer mid-search.
            searchOpen -> toggleSearchBar()
            zenMode -> exitZen()
            readingMode -> exitReading(false)
            // Items 155 + 156: entered from a workplace (a
            // project's binder, the diary, the bibliography),
            // Back returns to that workplace, not Home.
            fromProjectId != null || originScreen != null -> {
                if (conflictPending) {
                    maybeShowConflictDialog()
                } else {
                    saveNow()
                    finish()
                }
            }
            else -> goHome()
        }
    }

    // ---- Reading mode, Zen mode, keyboard policy ------------------------
    // Reading mode hides the software keyboard so the manuscript reads
    // like a paperback: edge taps turn pages, a double tap brings the
    // keyboard back. Zen mode is the fullscreen form (text, and the
    // keyboard only when summoned). A connected hardware keyboard
    // always suppresses the software one.

    private val hGestureDetector by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                onTextDoubleTap()
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                if (zenMode) showZenMenu()
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (!readingMode) return false
                val w = hEditor.width
                return when {
                    e.x > w * 0.8f -> { pageHorizontal(1); true }
                    e.x < w * 0.2f -> { pageHorizontal(-1); true }
                    else -> false
                }
            }
        })
    }

    private fun pageHorizontal(dir: Int) {
        hEditor.scrollBy(0, dir * (hEditor.height - dp(40)))
    }

    private fun onTextDoubleTap() {
        when {
            zenMode -> {
                if (kbShownInZen) {
                    hideAllKeyboards()
                    kbShownInZen = false
                } else {
                    showKeyboardOnActive()
                    kbShownInZen = true
                }
            }
            readingMode -> exitReading(true)
        }
    }

    /** The horizontal editor's key listener, parked while reading
     *  mode makes the editor read-only. */
    private var savedHKeyListener: android.text.method.KeyListener? = null

    private fun enterReading() {
        readingMode = true
        vEditor.readingMode = true
        // The horizontal editor has no read-only guard of its own:
        // without this, a hardware keyboard could still edit in
        // reading mode. Park its key listener and focus instead —
        // appearance is unchanged.
        if (savedHKeyListener == null) savedHKeyListener = hEditor.keyListener
        hEditor.keyListener = null
        hEditor.isFocusable = false
        hEditor.isFocusableInTouchMode = false
        readButton.text = "書く"
        if (vertical) vEditor.requestFocus()
        applyKeyboardPolicy()
        refreshAuxRow()
    }

    private fun exitReading(showKeyboard: Boolean) {
        readingMode = false
        vEditor.readingMode = false
        hEditor.keyListener = savedHKeyListener
        hEditor.isFocusable = true
        hEditor.isFocusableInTouchMode = true
        readButton.text = "読む"
        applyKeyboardPolicy()
        refreshAuxRow()
        if (showKeyboard) showKeyboardOnActive()
    }

    private fun enterZen() {
        // Zen is for WRITING (YNGMT's definition: the text and the
        // keyboard, nothing else). It used to be layered on reading
        // mode, which suppresses the keyboard and turns touches into
        // page turns — input was impossible and no caret appeared.
        if (readingMode) exitReading(false)
        if (searchOpen) toggleSearchBar()
        zenMode = true
        for (i in 0 until rootLayout.childCount) {
            val child = rootLayout.getChildAt(i)
            if (child !== editorFrame) child.visibility = View.GONE
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        vEditor.zenStyle = true
        (if (vertical) vEditor else hEditor).requestFocus()
        kbHideButton.visibility = View.GONE
        kbShownInZen = !hwKeyboard
        if (!hwKeyboard) showKeyboardOnActive()
        refreshAuxRow()
    }

    private fun exitZen() {
        zenMode = false
        kbShownInZen = false
        for (i in 0 until rootLayout.childCount) {
            rootLayout.getChildAt(i).visibility = View.VISIBLE
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = 0
        vEditor.zenStyle = false
        searchBar.visibility = if (searchOpen) View.VISIBLE else View.GONE
        refreshAuxRow()
    }

    /** The band's pulldown menu (Plan A): every command that is not
     *  needed mid-writing lives here — text operations first, then
     *  settings, then output. Handlers are the same ones the old band
     *  buttons called, and the keyboard shortcuts still reach them. */
    private fun showMainMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, "検索")
        menu.menu.add(0, 2, 1, "移動")
        menu.menu.add(0, 3, 2, "変換")
        menu.menu.add(0, 4, 3, "表示")
        menu.menu.add(0, 5, 4, "書体")
        menu.menu.add(0, 6, 5, "文字コード")
        menu.menu.add(0, 7, 6, "EPUB")
        menu.menu.add(0, 25, 7, ".txtで共有")
        menu.menu.add(0, 8, 8, "アウトライン")
        menu.menu.add(0, 9, 9, "シナリオチェック")
        menu.menu.add(0, 10, 10, "リンク・用語")
        menu.menu.add(0, 11, 11, "プレビュー")
        menu.menu.add(0, 12, 12, if (scenarioMode) "シナリオモード（入）" else "シナリオモード")
        menu.menu.add(0, 13, 13, "プロジェクト")
        menu.menu.add(0, 14, 14, "カードDB")
        menu.menu.add(0, 15, 15, "文献管理")
        menu.menu.add(0, 16, 16, "監視")
        menu.menu.add(0, 17, 17, "次の場面を作る")
        menu.menu.add(0, 19, 18, "前の場面")
        menu.menu.add(0, 20, 19, "次の場面")
        menu.menu.add(0, 21, 20, "電卓")
        menu.menu.add(0, 22, 21, "短歌・俳句・川柳")
        menu.menu.add(0, 23, 22, "日記")
        menu.menu.add(0, 24, 23, "予定")
        menu.menu.add(0, 18, 24, "新規作成")
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> toggleSearchBar()
                2 -> showGotoDialog()
                3 -> showConvertDialog()
                4 -> openSettings("display")
                5 -> openSettings("font")
                6 -> showEncodingDialog()
                7 -> showEpubDialog()
                25 -> shareManuscriptTxt()
                8 -> showOutline()
                9 -> showScenarioCheck()
                10 -> showLinks()
                11 -> showPreview()
                12 -> toggleScenarioMode()
                13 -> openProjectBinder()
                14 -> { saveNow(); startActivity(Intent(this, CardDbActivity::class.java)) }
                15 -> { saveNow(); startActivity(Intent(this, BiblioActivity::class.java)) }
                16 -> { saveNow(); startActivity(Intent(this, MonitorActivity::class.java)) }
                17 -> createNextScene()
                19 -> openAdjacentScene(-1)
                20 -> openAdjacentScene(1)
                // Direct travel to the other writing
                // modes and the calculator (item 161):
                // no Home round trip. The manuscript is
                // saved first, like the other departures.
                21 -> { saveNow(); startActivity(Intent(this, CalculatorActivity::class.java)) }
                22 -> { saveNow(); startActivity(Intent(this, PoemActivity::class.java)) }
                23 -> { saveNow(); startActivity(Intent(this, DiaryActivity::class.java)) }
                24 -> { saveNow(); startActivity(Intent(this, ScheduleActivity::class.java)) }
                18 -> openNewManuscript()
            }
            true
        }
        menu.show()
    }

    /** Back to the workplace (item 155): the binder of the
     *  project this manuscript belongs to. When the editor was
     *  opened from that binder it is still underneath, so
     *  finishing returns to it; otherwise the project screen
     *  is opened at that project. A manuscript outside any
     *  project opens the project screen as it is. */
    private fun openProjectBinder() {
        saveNow()
        val key = currentUri?.toString() ?: currentFile?.name
        val pid = key?.let {
            ProjectStore.projectIdOf(ProjectStore.load(this), it)
        } ?: fromProjectId
        if (pid != null && pid == fromProjectId) {
            finish()
            return
        }
        val intent = Intent(this, ProjectActivity::class.java)
        if (pid != null) {
            intent.putExtra(ProjectActivity.EXTRA_PROJECT_ID, pid)
        }
        intent.addFlags(
            Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        )
        startActivity(intent)
    }

    /** Zen mode's pulldown menu: the single command hub while writing
     *  fullscreen, opened by a two-finger tap, a long press, a mouse
     *  right click, or ESC on a hardware keyboard. New Zen commands go
     *  here as they are added. */
    /** Display and typeface are settings, and settings
     *  live on the settings screen alone (item 146):
     *  these menu entries lead there instead of opening
     *  a second, divergent settings dialog here. */
    private fun openSettings(section: String? = null) {
        val intent = Intent(this, SettingsActivity::class.java)
        if (section != null) {
            intent.putExtra(SettingsActivity.EXTRA_SECTION, section)
        }
        startActivity(intent)
    }

    /** While writing a scene, start the next one without the
     *  Home round trip (item 156): the new scene joins the same
     *  project and this editor turns to it. */
    private fun createNextScene() {
        val key = identityKey()
        val data = ProjectStore.load(this)
        val pid = key?.let { ProjectStore.projectIdOf(data, it) } ?: fromProjectId
        val project = data.projects.firstOrNull { it.id == pid }
        if (project == null) {
            Toast.makeText(
                this, "この原稿はプロジェクトに入っていません", Toast.LENGTH_LONG
            ).show()
            return
        }
        saveNow()
        val ref = ProjectStore.createSceneManuscript(this, "")
        if (ref == null) {
            Toast.makeText(this, "場面を作成できませんでした", Toast.LENGTH_SHORT).show()
            return
        }
        if (!ProjectStore.addItem(project, ref.key, ref.name)) {
            Toast.makeText(this, "場面を追加できませんでした", Toast.LENGTH_SHORT).show()
            return
        }
        ProjectStore.save(this, data)
        val intent = Intent(this, EditorActivity::class.java)
        if (ref.isUri) {
            intent.putExtra(EXTRA_URI, ref.key)
        } else {
            intent.putExtra(EXTRA_FILE, ref.key)
        }
        intent.putExtra(EXTRA_FROM_PROJECT, project.id)
        startActivity(intent)
    }

    /** Move within the open manuscript's project
     *  (nav audit 2026-11-28): the previous / next scene
     *  in binder order, without the trip through the
     *  project screen. The current scene is saved by the
     *  open itself, as with every editor-to-editor move. */
    private fun openAdjacentScene(delta: Int) {
        val key = identityKey()
        val data = ProjectStore.load(this)
        val pid = key?.let { ProjectStore.projectIdOf(data, it) } ?: fromProjectId
        val project = data.projects.firstOrNull { it.id == pid }
        if (project == null || key == null) {
            Toast.makeText(
                this, "この原稿はプロジェクトに入っていません", Toast.LENGTH_LONG
            ).show()
            return
        }
        val idx = project.items.indexOfFirst { it.key == key }
        if (idx < 0) {
            Toast.makeText(
                this, "この原稿はプロジェクトに入っていません", Toast.LENGTH_LONG
            ).show()
            return
        }
        val target = project.items.getOrNull(idx + delta)
        if (target == null) {
            Toast.makeText(
                this,
                if (delta < 0) "前の場面はありません" else "次の場面はありません",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        saveNow()
        val intent = Intent(this, EditorActivity::class.java)
        if (target.key.startsWith("content://")) {
            intent.putExtra(EXTRA_URI, target.key)
        } else {
            intent.putExtra(EXTRA_FILE, target.key)
        }
        intent.putExtra(EXTRA_FROM_PROJECT, project.id)
        startActivity(intent)
    }

    /** A fresh manuscript from inside the editor (item 156):
     *  the current one is saved by the open itself. */
    private fun openNewManuscript() {
        saveNow()
        val f = Storage.uniqueNewFile(this, "無題")
        try {
            f.writeText("", Charsets.UTF_8)
        } catch (e: Exception) {
            Toast.makeText(this, "新規作成できませんでした", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, EditorActivity::class.java)
        intent.putExtra(EXTRA_FILE, f.name)
        startActivity(intent)
    }

    private fun showZenMenu() {
        if (!zenMode) return
        val anchor = if (vertical) vEditor else hEditor
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, "通常モードに戻る")
        if (!hwKeyboard) {
            menu.menu.add(0, 2, 1, if (keyboardVisible) "キーボードを隠す" else "キーボードを出す")
        }
        menu.menu.add(0, 3, 2, "プロジェクト")
        menu.menu.add(0, 4, 3, "検索")
        menu.menu.add(0, 5, 4, "ホーム")
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> exitZen()
                2 -> {
                    if (keyboardVisible) {
                        hideAllKeyboards()
                        kbShownInZen = false
                    } else {
                        showKeyboardOnActive()
                        kbShownInZen = true
                    }
                }
                3 -> { exitZen(); openProjectBinder() }
                4 -> { exitZen(); toggleSearchBar() }
                5 -> { exitZen(); goHome() }
            }
            true
        }
        menu.show()
    }

    private fun smallOverlayButton(label: String): Button = Button(this).apply {
        text = label
        textSize = 12f
        setTextColor(Color.BLACK)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(dp(1), Color.BLACK)
        }
    }

    private fun hasHwKeyboard(): Boolean =
        resources.configuration.keyboard != Configuration.KEYBOARD_NOKEYS

    private fun applyKeyboardPolicy() {
        hwKeyboard = hasHwKeyboard()
        val suppress = hwKeyboard || readingMode
        vEditor.keyboardSuppressed = suppress
        hEditor.setShowSoftInputOnFocus(!suppress)
        if (suppress) hideAllKeyboards()
    }

    private fun hideAllKeyboards() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(vEditor.windowToken, 0)
        imm.hideSoftInputFromWindow(hEditor.windowToken, 0)
    }

    private fun showKeyboardOnActive() {
        if (vertical) {
            vEditor.requestShowKeyboard()
        } else {
            hEditor.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(hEditor, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    // ---- Display settings -----------------------------------------------

    private fun loadDisplayPrefs() {
        val prefs = fontPrefs()
        bracketAssist = prefs.getBoolean("assist_brackets", true)
        if (::vEditor.isInitialized) vEditor.bracketAssist = bracketAssist
        textSizeSp = prefs.getFloat("disp_size", 24f)
        linePitch = prefs.getFloat("disp_pitch", VerticalEditorView.LINE_PITCH)
        charSpacing = prefs.getFloat("disp_spacing", 1.12f)
    }

    private fun applyDisplaySettings() {
        val sizePx = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, textSizeSp, resources.displayMetrics
        )
        vEditor.textSizePx = sizePx
        vEditor.linePitchFactor = linePitch
        vEditor.charSpacingFactor = charSpacing
        vEditor.showGrid = fontPrefs().getBoolean("genkou_grid", false)
        vEditor.showColumnNumbers = fontPrefs().getBoolean("column_numbers", true)
        vEditor.refreshLayout()
        // The horizontal editor gets the identical pixel size, not its
        // own sp conversion, so the two orientations cannot drift apart.
        hEditor.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sizePx)
        applyHorizontalSpacing()
    }

    /** The horizontal editor's spacing in the same absolute terms as
     *  the vertical view: the line pitch is a distance (text size ×
     *  factor), not a multiplier of the font's own line height. The
     *  multiplier form made horizontal lines sit far wider than the
     *  vertical columns for the same setting, because Noto CJK's
     *  natural line height is already about 1.36em (1.7 × 1.36 ≈
     *  2.3em against the vertical 1.7em). Recomputed whenever the
     *  font or size changes, since the natural height depends on
     *  both. Character spacing: letterSpacing adds (factor − 1)em to
     *  each glyph's advance, so a full-width glyph advances exactly
     *  the vertical cell size. */
    private fun applyHorizontalSpacing() {
        if (!::hEditor.isInitialized) return
        val fm = hEditor.paint.fontMetrics
        val natural = fm.descent - fm.ascent + fm.leading
        val desired = hEditor.textSize * linePitch
        hEditor.setLineSpacing(desired - natural, 1.0f)
        hEditor.letterSpacing = charSpacing - 1f
    }

    private fun showEncodingDialog() {
        val items = arrayOf(
            "指定した文字コードで開き直す…",
            "保存時の文字コードを変更…",
            "改行コードの変更…"
        )
        AlertDialog.Builder(this)
            .setTitle("文字コード（現在: $fileCharsetName）")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showReopenEncodingPicker()
                    1 -> showSaveEncodingPicker()
                    else -> showNewlineDialog()
                }
            }
            .show()
    }

    /** Save-side conversion: from now on this file is written in
     *  the chosen encoding (saved once right away). */
    private fun showSaveEncodingPicker() {
        val items = Encodings.CHOICES + "その他の文字コード…"
        AlertDialog.Builder(this)
            .setTitle("保存時の文字コード")
            .setItems(items.toTypedArray()) { _, which ->
                if (which == Encodings.CHOICES.size) {
                    showAllCharsetsPicker { applySaveCharset(it) }
                } else {
                    applySaveCharset(Encodings.CHOICES[which])
                }
            }
            .show()
    }

    private fun applySaveCharset(name: String) {
        fileCharsetName = name
        fileBom = name.startsWith("UTF-16") || name.startsWith("UTF-32")
        saveNow()
    }

    /** Every other charset the platform knows, for files the
     *  curated list does not cover. */
    private fun showAllCharsetsPicker(onPick: (String) -> Unit) {
        val names = java.nio.charset.Charset.availableCharsets().keys
            .filter { it !in Encodings.CHOICES }
            .sorted()
        AlertDialog.Builder(this)
            .setTitle("その他の文字コード")
            .setItems(names.toTypedArray()) { _, which -> onPick(names[which]) }
            .show()
    }

    /** Read-side rescue: when automatic detection picked the
     *  wrong encoding, re-read the file's bytes with the chosen
     *  one. Unsaved changes are saved first (with confirmation). */
    private fun showReopenEncodingPicker() {
        val items = Encodings.CHOICES + "その他の文字コード…"
        AlertDialog.Builder(this)
            .setTitle("開き直す文字コード")
            .setItems(items.toTypedArray()) { _, which ->
                if (which == Encodings.CHOICES.size) {
                    showAllCharsetsPicker { reopenWithCharset(it) }
                } else {
                    reopenWithCharset(Encodings.CHOICES[which])
                }
            }
            .show()
    }

    private fun reopenWithCharset(name: String) {
        if (dirty) {
            AlertDialog.Builder(this)
                .setTitle("未保存の変更があります")
                .setMessage("保存してから開き直します。")
                .setPositiveButton("保存して開き直す") { _, _ ->
                    saveNow()
                    reopenWithCharset(name)
                }
                .setNegativeButton("やめる", null)
                .show()
            return
        }
        val caret = if (vertical) {
            android.text.Selection.getSelectionStart(vEditor.editable).coerceAtLeast(0)
        } else {
            hEditor.selectionStart
        }
        val ok = when {
            currentUri != null -> openExternal(currentUri!!, currentDisplayName, caret, name)
            currentFile != null -> openFile(currentFile!!, caret, name)
            else -> false
        }
        if (!ok) {
            Toast.makeText(this, "開き直せませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun newlineLabel(nl: String): String = when (nl) {
        "\r\n" -> "CRLF"
        "\r" -> "CR"
        else -> "LF"
    }

    private fun showNewlineDialog() {
        val labels = arrayOf("LF", "CRLF", "CR")
        val values = arrayOf("\n", "\r\n", "\r")
        AlertDialog.Builder(this)
            .setTitle("改行コード（現在: ${newlineLabel(fileNewline)}）")
            .setItems(labels) { _, which ->
                fileNewline = values[which]
                saveNow()
            }
            .show()
    }

    // ---- Undo / redo ------------------------------------------------------

    private fun noteEditForUndo() {
        if (applyingHistory) return
        val delta = pendingDelta
        pendingDelta = null
        val nowText = currentText()
        if (nowText == snapshotText) return
        val now = System.currentTimeMillis()
        // Fast path: the editors reported the exact edit, and it
        // provably turns the snapshot into the current text
        // (lengths and both regions match). Anything else —
        // programmatic rewrites, assist follow-up edits — falls
        // back to the full diff.
        val op = if (delta != null) {
            val (pos, removed, inserted) = delta
            val shapeOk = pos >= 0 &&
                pos + removed.length <= snapshotText.length &&
                pos + inserted.length <= nowText.length &&
                snapshotText.length - removed.length + inserted.length == nowText.length &&
                snapshotText.regionMatches(pos, removed, 0, removed.length) &&
                nowText.regionMatches(pos, inserted, 0, inserted.length)
            if (shapeOk) {
                EditOp(pos, removed, inserted, snapshotCaret, currentCaret())
            } else {
                diffOp(snapshotText, nowText, snapshotCaret, currentCaret())
            }
        } else {
            diffOp(snapshotText, nowText, snapshotCaret, currentCaret())
        }
        if (op == null) {
            snapshotText = nowText
            snapshotCaret = currentCaret()
            return
        }
        val last = undoStack.lastOrNull()
        val lastSizeBefore = if (last != null) {
            last.removed.length + last.inserted.length
        } else {
            0
        }
        val merged = last != null && now - lastSnapshotAt <= 700 && tryMergeOp(last, op)
        if (merged && last != null) {
            undoChars += (last.removed.length + last.inserted.length) - lastSizeBefore
        }
        if (!merged) {
            undoStack.addLast(op)
            undoChars += op.removed.length + op.inserted.length
            while (undoStack.size > 1 && undoChars > 4_000_000) {
                val dropped = undoStack.removeFirst()
                undoChars -= dropped.removed.length + dropped.inserted.length
            }
        }
        lastSnapshotAt = now
        redoStack.clear()
        snapshotText = nowText
        snapshotCaret = currentCaret()
    }

    /** The single edit that turns [old] into [new]: the common
     *  prefix/suffix are untouched, the middle was replaced. */
    private fun diffOp(old: String, new: String, caretBefore: Int, caretAfter: Int): EditOp? {
        var p = 0
        val maxP = minOf(old.length, new.length)
        while (p < maxP && old[p] == new[p]) p++
        var s = 0
        val maxS = minOf(old.length - p, new.length - p)
        while (s < maxS && old[old.length - 1 - s] == new[new.length - 1 - s]) s++
        val removed = old.substring(p, old.length - s)
        val inserted = new.substring(p, new.length - s)
        if (removed.isEmpty() && inserted.isEmpty()) return null
        return EditOp(p, removed, inserted, caretBefore, caretAfter)
    }

    /** Merge a continuing edit run into the previous op (the 700ms
     *  grouping the snapshot history had): typing, backspace runs,
     *  forward-delete runs, and re-edits of what the previous op
     *  just inserted — the IME composing-update pattern, where each
     *  keystroke replaces the composing text at the same position. */
    private fun tryMergeOp(last: EditOp, op: EditOp): Boolean {
        return when {
            op.pos == last.pos && op.removed == last.inserted -> {
                last.inserted = op.inserted
                last.caretAfter = op.caretAfter
                true
            }
            last.removed.isEmpty() && op.removed.isEmpty() && last.inserted.isNotEmpty() &&
                op.pos == last.pos + last.inserted.length -> {
                last.inserted += op.inserted
                last.caretAfter = op.caretAfter
                true
            }
            last.inserted.isEmpty() && op.inserted.isEmpty() &&
                op.pos + op.removed.length == last.pos -> {
                last.removed = op.removed + last.removed
                last.pos = op.pos
                last.caretAfter = op.caretAfter
                true
            }
            last.inserted.isEmpty() && op.inserted.isEmpty() && op.pos == last.pos -> {
                last.removed += op.removed
                last.caretAfter = op.caretAfter
                true
            }
            else -> false
        }
    }

    /** Apply one recorded edit (or its inverse, for undo) to both
     *  editors, keeping them in sync. The vertical editor receives
     *  it as a noted local edit, so its layout stays localised
     *  even in a huge document. */
    private fun applyOp(op: EditOp, inverse: Boolean) {
        applyingHistory = true
        pendingDelta = null
        val fromLen = if (inverse) op.inserted.length else op.removed.length
        val text = if (inverse) op.removed else op.inserted
        val caret = (if (inverse) op.caretBefore else op.caretAfter)
            .coerceIn(0, maxOf(0, vEditor.editable.length - fromLen + text.length))
        vEditor.noteEdit(op.pos, fromLen, text.length, text)
        vEditor.editable.replace(op.pos, op.pos + fromLen, text)
        android.text.Selection.setSelection(vEditor.editable, caret.coerceIn(0, vEditor.editable.length))
        vEditor.notifyChanged()
        val hText = hEditor.text
        hText.replace(op.pos, op.pos + fromLen, text)
        hEditor.setSelection(caret.coerceIn(0, hText.length))
        snapshotText = currentText()
        snapshotCaret = currentCaret()
        applyingHistory = false
        dirty = true
        updateStatus("未保存")
        handler.removeCallbacks(saveRunnable)
        handler.postDelayed(saveRunnable, 1000)
    }

    private fun undo() {
        if (undoStack.isEmpty()) return
        val op = undoStack.removeLast()
        undoChars -= op.removed.length + op.inserted.length
        redoStack.addLast(op)
        applyOp(op, inverse = true)
    }

    private fun redo() {
        if (redoStack.isEmpty()) return
        val op = redoStack.removeLast()
        undoStack.addLast(op)
        undoChars += op.removed.length + op.inserted.length
        applyOp(op, inverse = false)
    }

    private var hTwoFingerDownAt = -1L

    // Item 195: the horizontal editor is a stock
    // EditText, whose own drag SELECTS text. The same
    // finger-scroll model as the vertical editor is
    // layered on through the touch listener: events
    // pass to the platform untouched until a drag
    // leaves the touch slop vertically, at which point
    // the platform's gesture is cancelled and the drag
    // scrolls, with a fling on release. Taps stay the
    // platform's own; the long press opens the same edit
    // menu as in vertical writing (2026-12-14, YNGMT).
    private var hTouchScrolling = false
    private var hTouchDownX = 0f
    private var hTouchDownY = 0f
    // Where the current touch went down, for the long-press
    // edit menu (the long-click listener gets no coordinates).
    private var hLastDownX = 0f
    private var hLastDownY = 0f
    private var hTouchLastY = 0f
    private var hVelTracker: VelocityTracker? = null
    private var hFlingRunnable: Runnable? = null
    private val hScrollHandler = Handler(Looper.getMainLooper())

    private fun hMaxScrollY(): Int {
        val l = hEditor.layout ?: return 0
        val visible = hEditor.height - hEditor.paddingTop - hEditor.paddingBottom
        return maxOf(0, l.height - visible)
    }

    private fun hStopFling() {
        hFlingRunnable?.let { hScrollHandler.removeCallbacks(it) }
        hFlingRunnable = null
    }

    private fun hFling(velocityY: Float) {
        val start = hEditor.scrollY
        val maxY = hMaxScrollY()
        val sc = OverScroller(this)
        sc.fling(0, start, 0, velocityY.toInt(), 0, 0, 0, maxY)
        val target = sc.finalY
        if (EInk.isEnabled(this)) {
            sc.forceFinished(true)
            // The vertical editor's e-ink model: the
            // spline's distance, a few large steps.
            val steps = minOf(
                4, maxOf(1, Math.abs(target - start) / (hEditor.height / 2 + 1))
            )
            var i = 0
            val step = object : Runnable {
                override fun run() {
                    i++
                    hEditor.scrollY = start + (target - start) * i / steps
                    if (i < steps) {
                        hScrollHandler.postDelayed(this, 130)
                    } else {
                        hFlingRunnable = null
                    }
                }
            }
            hFlingRunnable = step
            hScrollHandler.post(step)
        } else {
            val anim = object : Runnable {
                override fun run() {
                    if (sc.computeScrollOffset()) {
                        hEditor.scrollY = sc.currY
                        hScrollHandler.postDelayed(this, 16)
                    } else {
                        hFlingRunnable = null
                    }
                }
            }
            hFlingRunnable = anim
            hScrollHandler.post(anim)
        }
    }

    /** Returns true when the event belongs to a
     *  finger scroll (in progress or just finished). */
    private fun handleHorizontalScrollTouch(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                hStopFling()
                hVelTracker?.recycle()
                hVelTracker = VelocityTracker.obtain()
                hVelTracker?.addMovement(ev)
                hTouchDownX = ev.x; hTouchDownY = ev.y; hTouchLastY = ev.y
                hTouchScrolling = false
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                hVelTracker?.addMovement(ev)
                if (!hTouchScrolling) {
                    val slop = ViewConfiguration.get(this).scaledTouchSlop
                    val dy = Math.abs(ev.y - hTouchDownY)
                    if (dy > slop && dy > Math.abs(ev.x - hTouchDownX)) {
                        hTouchScrolling = true
                        // Cancel the platform's pending
                        // selection gesture, then the drag
                        // is ours.
                        val cancel = MotionEvent.obtain(
                            ev.downTime, ev.eventTime,
                            MotionEvent.ACTION_CANCEL, ev.x, ev.y, 0
                        )
                        hEditor.onTouchEvent(cancel)
                        cancel.recycle()
                        hTouchLastY = ev.y
                        return true
                    }
                    return false
                }
                val d = (hTouchLastY - ev.y).toInt()
                hTouchLastY = ev.y
                if (d != 0) {
                    hEditor.scrollY = (hEditor.scrollY + d).coerceIn(0, hMaxScrollY())
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!hTouchScrolling) {
                    hVelTracker?.recycle(); hVelTracker = null
                    return false
                }
                hTouchScrolling = false
                if (ev.actionMasked == MotionEvent.ACTION_UP) {
                    hVelTracker?.addMovement(ev)
                    hVelTracker?.computeCurrentVelocity(1000)
                    val vy = hVelTracker?.yVelocity ?: 0f
                    if (Math.abs(vy) >
                        ViewConfiguration.get(this).scaledMinimumFlingVelocity) {
                        // Finger moving up (vy < 0) reads
                        // forward: scrollY grows.
                        hFling(-vy)
                    }
                }
                hVelTracker?.recycle(); hVelTracker = null
                return true
            }
        }
        return hTouchScrolling
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (zenMode && event.action == android.view.KeyEvent.ACTION_DOWN &&
            event.keyCode == android.view.KeyEvent.KEYCODE_ESCAPE) {
            // With a hardware keyboard, ESC opens the same pulldown
            // menu as a two-finger tap; ESC again closes the menu.
            showZenMenu()
            return true
        }
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.isCtrlPressed) {
            // While the writer is editing the search or replace
            // field, Ctrl+Z / F / G belong to that field, not to
            // the manuscript behind it (audit 2026-11-28).
            val focus = currentFocus
            if (focus === searchInput || focus === replaceInput) {
                return super.dispatchKeyEvent(event)
            }
            when (event.keyCode) {
                android.view.KeyEvent.KEYCODE_Z -> {
                    if (event.isShiftPressed) redo() else undo()
                    return true
                }
                android.view.KeyEvent.KEYCODE_Y -> {
                    redo()
                    return true
                }
                android.view.KeyEvent.KEYCODE_F -> {
                    if (!zenMode && !searchOpen) toggleSearchBar()
                    return true
                }
                android.view.KeyEvent.KEYCODE_G -> {
                    if (!zenMode) findStep(if (event.isShiftPressed) -1 else 1)
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }


    // ---- Search and replace ----------------------------------------------

    private fun toggleSearchBar() {
        searchOpen = !searchOpen
        searchBar.visibility = if (searchOpen) View.VISIBLE else View.GONE
        if (searchOpen) {
            val (ss, se) = currentSelRange()
            if (se > ss) searchInput.setText(currentText().substring(ss, se))
            searchInput.requestFocus()
        } else {
            (if (vertical) vEditor else hEditor).requestFocus()
        }
    }

    private fun searchMatches(): List<Pair<Int, Int>> {
        val q = searchInput.text.toString()
        if (q.isEmpty()) return emptyList()
        val cacheKey = q + "\u0001" + regexCheck.isChecked + "\u0001" + docVersion
        matchCache?.let { if (matchCacheKey == cacheKey) return it }
        val text = currentText()
        val result = if (regexCheck.isChecked) {
            try {
                Regex(q).findAll(text)
                    .map { it.range.first to (it.range.last - it.range.first + 1) }
                    .filter { it.second > 0 }
                    .toList()
            } catch (e: Exception) {
                emptyList()
            }
        } else {
            val res = mutableListOf<Pair<Int, Int>>()
            var idx = text.indexOf(q)
            while (idx >= 0) {
                res.add(idx to q.length)
                idx = text.indexOf(q, idx + maxOf(1, q.length))
            }
            res
        }
        matchCache = result
        matchCacheKey = cacheKey
        return result
    }

    private fun selectTextRange(a: Int, b: Int) {
        if (vertical) {
            // Same as the horizontal branch: focus returns to the
            // manuscript, so typing after a search step continues
            // the text instead of rewriting the search query.
            vEditor.requestFocus()
            vEditor.setSelectionRange(a, b)
        } else {
            hEditor.requestFocus()
            hEditor.setSelection(
                a.coerceIn(0, hEditor.text.length), b.coerceIn(0, hEditor.text.length))
        }
    }

    private fun findStep(dir: Int) {
        if (!::searchInput.isInitialized) return
        val q = searchInput.text.toString()
        if (q.isEmpty()) return
        val matches = searchMatches()
        if (matches.isEmpty()) {
            updateStatus("「$q」は見つかりません")
            return
        }
        val (ss, se) = currentSelRange()
        val target = if (dir > 0) {
            matches.firstOrNull { it.first >= se } ?: matches.first()
        } else {
            matches.lastOrNull { it.first + it.second <= ss } ?: matches.last()
        }
        selectTextRange(target.first, target.first + target.second)
        updateStatus("検索 ${matches.indexOf(target) + 1}/${matches.size}")
    }

    private fun replaceTextRange(a: Int, b: Int, rep: String) {
        if (vertical) {
            vEditor.editable.replace(a, b, rep)
            vEditor.setSelectionRange(a + rep.length, a + rep.length)
            vEditor.notifyChanged()
        } else {
            hEditor.text.replace(a, b, rep)
        }
    }

    private fun replaceOne() {
        val q = searchInput.text.toString()
        if (q.isEmpty()) return
        val (ss, se) = currentSelRange()
        if (se > ss) {
            val sel = currentText().substring(ss, se)
            val rep = replaceInput.text.toString()
            // Replace the first match INSIDE the selection (the old
            // code demanded the whole selection match, so a partial
            // match was silently skipped).
            if (regexCheck.isChecked) {
                val m = try { Regex(q).find(sel) } catch (e: Exception) { null }
                if (m != null) {
                    val expanded = try {
                        // The String form of replace expands $1-style
                        // group references in rep against this match.
                        Regex(q).replace(m.value, rep)
                    } catch (e: Exception) {
                        rep
                    }
                    replaceTextRange(ss + m.range.first, ss + m.range.last + 1, expanded)
                }
            } else {
                val idx = sel.indexOf(q)
                if (idx >= 0) {
                    replaceTextRange(ss + idx, ss + idx + q.length, rep)
                }
            }
        }
        findStep(1)
    }

    private fun replaceAll() {
        val q = searchInput.text.toString()
        if (q.isEmpty()) return
        val matches = searchMatches()
        if (matches.isEmpty()) {
            updateStatus("「$q」は見つかりません")
            return
        }
        val text = currentText()
        val rep = replaceInput.text.toString()
        var regexCount = -1
        val newText = if (regexCheck.isChecked) {
            try {
                var n = 0
                val r = Regex(q).replace(text) { n++; rep }
                regexCount = n
                r
            } catch (e: Exception) {
                text
            }
        } else text.replace(q, rep)
        if (newText != text) {
            val caret = minOf(currentCaret(), newText.length)
            if (vertical) {
                vEditor.setText(newText, caret)
                markDirty()
            } else {
                hEditor.setText(newText)
                hEditor.setSelection(caret)
            }
        }
        updateStatus("全置換 ${if (regexCount >= 0) regexCount else matches.size}件")
    }

    // ---- Go to line --------------------------------------------------------

    private fun showGotoDialog() {
        val text = currentText()
        val lines = text.split("\n")
        val curLine = text.substring(0, currentCaret().coerceIn(0, text.length)).count { it == '\n' } + 1
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "行番号（現在 $curLine / 全 ${lines.size} 行）"
        }
        AlertDialog.Builder(this)
            .setTitle("行ジャンプ")
            .setView(input)
            .setPositiveButton("移動") { _, _ ->
                val n = input.text.toString().toIntOrNull()
                if (n != null) {
                    val li = (n - 1).coerceIn(0, lines.lastIndex)
                    var pos = 0
                    for (i in 0 until li) pos += lines[i].length + 1
                    selectTextRange(pos, pos)
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    // ---- Rename ------------------------------------------------------
    // The file name is the writer's to choose: tap the status bar (or
    // long-press the manuscript in the file list). The extension is
    // kept; only the base name is edited.

    private fun showRenameDialog() {
        val current = currentDisplayName
        val input = EditText(this).apply {
            setText(current.substringBeforeLast('.', current))
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("ファイル名を変更")
            .setView(input)
            .setPositiveButton("変更") { _, _ ->
                val base = Storage.cleanBaseName(input.text.toString())
                if (base == null) {
                    updateStatus("使えない名前です")
                    return@setPositiveButton
                }
                renameCurrentTo(base)
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun renameCurrentTo(base: String): Boolean {
        val oldName = currentDisplayName
        val ext = if (oldName.contains('.')) "." + oldName.substringAfterLast('.') else ".txt"
        val newName = base + ext
        if (newName == oldName) return true
        if (conflictPending) {
            maybeShowConflictDialog()
            return false
        }
        saveNow()
        val f = currentFile
        val uri = currentUri
        when {
            f != null -> {
                val target = File(f.parentFile, newName)
                if (target.exists()) {
                    updateStatus("同名のファイルがあります")
                    return false
                }
                if (f.renameTo(target)) {
                    currentFile = target
                    currentDisplayName = newName
                    persistState()
                    updateStatus("名前を変更しました")
                    return true
                }
                updateStatus("名前を変更できませんでした")
            }
            uri != null -> {
                val newUri = Storage.renameTreeDoc(this, uri, newName)
                if (newUri != null) {
                    currentUri = newUri
                    currentDisplayName = newName
                    persistState()
                    updateStatus("名前を変更しました")
                    return true
                }
                updateStatus("名前を変更できませんでした")
            }
        }
        return false
    }

    // ---- Full-width / half-width conversion --------------------------------
    // The conversion every Japanese editor ships: ASCII, spaces and
    // katakana, with dakuten composition both ways.

    private val halfKana = "ｱｲｳｴｵｶｷｸｹｺｻｼｽｾｿﾀﾁﾂﾃﾄﾅﾆﾇﾈﾉﾊﾋﾌﾍﾎﾏﾐﾑﾒﾓﾔﾕﾖﾗﾘﾙﾚﾛﾜﾝｧｨｩｪｫｬｭｮｯｦ"
    private val fullKana = "アイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロワンァィゥェォャュョッヲ"
    private val voicedPairs = listOf(
        "カガ", "キギ", "クグ", "ケゲ", "コゴ", "サザ", "シジ", "スズ", "セゼ", "ソゾ",
        "タダ", "チヂ", "ツヅ", "テデ", "トド", "ハバ", "ヒビ", "フブ", "ヘベ", "ホボ", "ウヴ")
    private val handakuPairs = listOf("ハパ", "ヒピ", "フプ", "ヘペ", "ホポ")

    private fun dakutenCombine(full: Char, mark: Char): Char? {
        val table = if (mark == 'ﾞ') voicedPairs else handakuPairs
        return table.firstOrNull { it[0] == full }?.get(1)
    }

    private fun toFullWidth(src: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < src.length) {
            val ch = src[i]
            when {
                ch in '!'..'~' -> sb.append((ch.code + 0xFEE0).toChar())
                ch == ' ' -> sb.append('　')
                ch == 'ｰ' -> sb.append('ー')
                ch == '･' -> sb.append('・')
                ch == '｡' -> sb.append('。')
                ch == '｢' -> sb.append('「')
                ch == '｣' -> sb.append('」')
                ch == '､' -> sb.append('、')
                ch == 'ﾞ' -> sb.append('゛')
                ch == 'ﾟ' -> sb.append('゜')
                halfKana.indexOf(ch) >= 0 -> {
                    val full = fullKana[halfKana.indexOf(ch)]
                    val next = if (i + 1 < src.length) src[i + 1] else ' '
                    val combined = if (next == 'ﾞ' || next == 'ﾟ') dakutenCombine(full, next) else null
                    if (combined != null) {
                        sb.append(combined)
                        i++
                    } else {
                        sb.append(full)
                    }
                }
                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }

    private fun toHalfWidth(src: String): String {
        val sb = StringBuilder()
        for (ch in src) {
            when {
                ch in '！'..'～' -> sb.append((ch.code - 0xFEE0).toChar())
                ch == '　' -> sb.append(' ')
                ch == 'ー' -> sb.append('ｰ')
                ch == '・' -> sb.append('･')
                ch == '。' -> sb.append('｡')
                ch == '「' -> sb.append('｢')
                ch == '」' -> sb.append('｣')
                ch == '、' -> sb.append('､')
                ch == '゛' -> sb.append('ﾞ')
                ch == '゜' -> sb.append('ﾟ')
                fullKana.indexOf(ch) >= 0 -> sb.append(halfKana[fullKana.indexOf(ch)])
                else -> {
                    val pair = voicedPairs.firstOrNull { it[1] == ch }
                        ?: handakuPairs.firstOrNull { it[1] == ch }
                    if (pair != null) {
                        sb.append(halfKana[fullKana.indexOf(pair[0])])
                        sb.append(if (voicedPairs.contains(pair)) 'ﾞ' else 'ﾟ')
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun showConvertDialog() {
        val (ss, se) = currentSelRange()
        val scopeBox = android.widget.CheckBox(this).apply {
            text = "全体を対象にする"
            isChecked = se == ss
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
            addView(scopeBox)
            addView(TextView(this@EditorActivity).apply {
                text = "英数字・記号・空白・カタカナを変換します"
                textSize = 13f
            })
        }
        AlertDialog.Builder(this)
            .setTitle("全角・半角変換")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("半角へ") { _, _ -> applyConvert(false, scopeBox.isChecked) }
            .setNeutralButton("全角へ") { _, _ -> applyConvert(true, scopeBox.isChecked) }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun applyConvert(toFull: Boolean, whole: Boolean) {
        val text = currentText()
        val (ss, se) = currentSelRange()
        val a = if (whole) 0 else ss
        val b = if (whole) text.length else se
        if (a == b) return
        val converted = if (toFull) toFullWidth(text.substring(a, b)) else toHalfWidth(text.substring(a, b))
        replaceTextRange(a, b, converted)
        selectTextRange(a, a + converted.length)
        updateStatus(if (toFull) "全角に変換" else "半角に変換")
    }

    // ---- Auxiliary key row ---------------------------------------------------

    private fun refreshAuxRow() {
        if (!::auxRowScroll.isInitialized) return
        val show = keyboardVisible && !readingMode && !zenMode && !hwKeyboard
        auxRowScroll.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun clipboardManager() =
        getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager

    private fun auxArrow(keyCode: Int) {
        if (vertical) {
            vEditor.keyMove(keyCode)
            return
        }
        val t = hEditor.text.toString()
        val s0 = hEditor.selectionStart.coerceAtLeast(0)
        val ns = when (keyCode) {
            // Code-point steps: a UTF-16 step can stop inside a
            // surrogate pair (audit 2026-11-28).
            android.view.KeyEvent.KEYCODE_DPAD_LEFT ->
                Character.offsetByCodePoints(t, s0, -1).coerceAtLeast(0)
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT ->
                Character.offsetByCodePoints(t, s0, 1).coerceAtMost(t.length)
            android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                // Line bounds around the caret only — the old code
                // split the whole document on every press.
                val lineStart = t.lastIndexOf('\n', s0 - 1) + 1
                var lineEnd = t.indexOf('\n', s0)
                if (lineEnd < 0) lineEnd = t.length
                val col = s0 - lineStart
                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP) {
                    if (lineStart == 0) {
                        s0
                    } else {
                        val prevEnd = lineStart - 1
                        val prevStart = t.lastIndexOf('\n', prevEnd - 1) + 1
                        prevStart + minOf(col, prevEnd - prevStart)
                    }
                } else {
                    if (lineEnd >= t.length) {
                        s0
                    } else {
                        val nextStart = lineEnd + 1
                        var nextEnd = t.indexOf('\n', nextStart)
                        if (nextEnd < 0) nextEnd = t.length
                        nextStart + minOf(col, nextEnd - nextStart)
                    }
                }
            }
            else -> s0
        }
        hEditor.requestFocus()
        hEditor.setSelection(ns.coerceIn(0, t.length))
    }

    private fun auxCopy() {
        if (vertical) {
            vEditor.copySelection()
            return
        }
        val (ss, se) = currentSelRange()
        if (ss != se) {
            clipboardManager().setPrimaryClip(
                android.content.ClipData.newPlainText("SCRIPTORIUM", hEditor.text.subSequence(ss, se)))
        }
    }

    private fun auxCut() {
        if (vertical) {
            vEditor.cutSelection()
            return
        }
        val (ss, se) = currentSelRange()
        if (ss != se) {
            auxCopy()
            hEditor.text.delete(ss, se)
        }
    }

    private fun auxPaste() {
        if (vertical) {
            vEditor.pasteFromClipboard()
            return
        }
        val clip = clipboardManager().primaryClip ?: return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0).coerceToText(this)?.toString() ?: return
        val (ss, se) = currentSelRange()
        hEditor.text.replace(ss, se, text)
    }

    private fun auxSelectAll() {
        if (vertical) vEditor.selectAll() else hEditor.selectAll()
    }

    /** The same character classes as the vertical editor's
     *  run selection, so a long press selects the same span
     *  in both orientations. */
    private fun charClassHorizontal(ch: Char): Int = when {
        ch == '\n' || ch == ' ' || ch == '　' || ch == '\t' -> 0
        ch in 'ぁ'..'ゖ' -> 1
        ch in 'ァ'..'ヶ' || ch == 'ー' -> 2
        ch in '一'..'鿿' || ch in '㐀'..'䶿' ||
            ch == '々' || ch in 'ゝ'..'ゞ' || ch in '〱'..'〵' -> 3
        ch.isLetterOrDigit() -> 4
        else -> 5
    }

    /** Select the run of like characters under the point, as
     *  the vertical editor does before showing its menu. */
    private fun selectRunHorizontal(x: Float, y: Float) {
        val t = hEditor.text
        if (t.isEmpty()) return
        val pos = hEditor.getOffsetForPosition(x, y)
        val p0 = pos.coerceIn(0, t.length - 1)
        val cls = charClassHorizontal(t[p0])
        if (cls == 0) return
        var s0 = p0
        while (s0 > 0 && charClassHorizontal(t[s0 - 1]) == cls) s0--
        var e0 = p0 + 1
        while (e0 < t.length && charClassHorizontal(t[e0]) == cls) e0++
        hEditor.setSelection(s0, e0)
    }

    /** The vertical editor's long-press edit menu, for
     *  horizontal writing: same items, same enabled
     *  conditions, same actions as the auxiliary row. */
    private fun showHorizontalEditMenu() {
        val (ss, se) = currentSelRange()
        val hasSel = ss != se
        val cm = clipboardManager()
        val hasClip = cm.hasPrimaryClip() && (cm.primaryClip?.itemCount ?: 0) > 0
        val menu = PopupMenu(this, hEditor)
        menu.menu.add(0, 1, 0, "コピー").isEnabled = hasSel
        menu.menu.add(0, 2, 0, "切り取り").isEnabled = hasSel
        menu.menu.add(0, 3, 0, "貼り付け").isEnabled = hasClip
        menu.menu.add(0, 4, 0, "全選択").isEnabled = hEditor.text.isNotEmpty()
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> auxCopy()
                2 -> auxCut()
                3 -> auxPaste()
                4 -> auxSelectAll()
            }
            true
        }
        menu.show()
    }

    private fun auxTab() {
        if (scenarioMode) {
            cycleScenarioElement(false)
            return
        }
        if (vertical) vEditor.keyMove(android.view.KeyEvent.KEYCODE_TAB) else insertIntoHorizontal("\t")
    }

    private fun insertIntoHorizontal(str: String) {
        val (ss, se) = currentSelRange()
        hEditor.text.replace(ss, se, str)
    }

    private fun outdentHorizontal() {
        val t = hEditor.text
        val s0 = hEditor.selectionStart.coerceAtLeast(0)
        var ls = s0
        while (ls > 0 && t[ls - 1] != '\n') ls--
        if (ls >= t.length) return
        // One indent unit at a time: a tab, or a run of spaces up
        // to the tab width — one character per press made
        // un-indenting a 4-space indent take four presses.
        when (t[ls]) {
            '\t', '　' -> {
                t.delete(ls, ls + 1)
                hEditor.setSelection(if (s0 > ls) s0 - 1 else s0)
            }
            ' ' -> {
                var n = 0
                while (ls + n < t.length && t[ls + n] == ' ' && n < 4) n++
                if (n > 0) {
                    t.delete(ls, ls + n)
                    hEditor.setSelection(if (s0 > ls) s0 - n else s0)
                }
            }
        }
    }

    // ---- Horizontal input assists ---------------------------------------------
    // The horizontal editor is a stock EditText, so the assists run from
    // its text watcher, guarded three ways: they act only on a single
    // inserted character, never while an IME composition is open, and
    // never re-entrantly. (The IME is not to be fought — 2026-11-24.)

    private val hBracketPairs = mapOf(
        '「' to '」', '（' to '）', '『' to '』', '【' to '】',
        '〈' to '〉', '《' to '》', '｛' to '｝', '［' to '］')

    private fun assistHorizontal(editable: Editable) {
        if (loadingText || applyingHistory) return
        if (hPendingStart < 0 || hPendingInserted.length != 1) return
        if (android.view.inputmethod.BaseInputConnection.getComposingSpanStart(editable) != -1 ||
            android.view.inputmethod.BaseInputConnection.getComposingSpanEnd(editable) != -1) return
        val start = hPendingStart
        val caret = start + 1
        if (caret > editable.length) return
        val ch = hPendingInserted[0]
        if (ch == '\n') {
            var ls = start
            while (ls > 0 && editable[ls - 1] != '\n') ls--
            val indent = StringBuilder()
            var j = ls
            while (j < start && (editable[j] == ' ' || editable[j] == '　' ||
                    editable[j] == '\t' || editable[j] == '-')) {
                indent.append(editable[j]); j++
            }
            if (indent.isNotEmpty() && j != start) {
                editable.insert(caret, indent.toString())
                hEditor.setSelection(caret + indent.length)
            }
            return
        }
        val close = hBracketPairs[ch]
        if (close != null && bracketAssist) {
            editable.insert(caret, close.toString())
            hEditor.setSelection(caret)
        } else if (bracketAssist && hBracketPairs.values.contains(ch) &&
            caret < editable.length && editable[caret] == ch) {
            editable.delete(start, caret)
            hEditor.setSelection(caret)
        }
    }

    // ---- Font choice ------------------------------------------------------
    // Stored in preferences: a bundled spec from
    // BundledFonts ("bundled-serif" is the standard
    // serif, Zen Old Mincho; "bundled-sans" the standard
    // gothic, Zen Kaku Gothic New; item 171), "sans" /
    // "mono" (device generic families), "system" /
    // "custom" (a font file). One resolved Typeface
    // instance is applied to both editors.

    private fun fontPrefs() = Prefs.get(this)

    private fun resolveTypeface(): Typeface {
        val prefs = fontPrefs()
        val cacheKey = (prefs.getString("font_kind", "bundled-serif") ?: "") +
            "|" + (prefs.getString("font_path", "") ?: "")
        typefaceCache?.let { if (typefaceCacheKey == cacheKey) return it }
        val kind = prefs.getString("font_kind", "bundled-serif") ?: "bundled-serif"
        val resolved = when (kind) {
            "sans" -> Typeface.SANS_SERIF
            "mono" -> Typeface.MONOSPACE
            "system", "custom" -> {
                val stored = prefs.getString("font_path", null)
                // FontGuard, not a bare createFromFile
                // (item 159): createFromFile does not throw
                // for an unloadable file, it returns the
                // platform gothic, and the old try/catch
                // never fired — the same silent-gothic hole
                // the poem side had.
                val tf = stored?.let { fontFileFor(it) }
                    ?.let { f -> FontGuard.typefaceFromFile(f) }
                tf ?: BundledFonts.typeface(this, "bundled-serif")
                    ?: Typeface.SERIF
            }
            else -> BundledFonts.typeface(this, kind)
                ?: BundledFonts.typeface(this, "bundled-serif")
                ?: Typeface.SERIF
        }
        typefaceCacheKey = cacheKey
        typefaceCache = resolved
        return resolved
    }

    /** The horizontal editor is a system widget, so its
     *  per-character fallback (item 169) rides the
     *  framework's fallback chain: the typeface is
     *  rebuilt with the bundled Noto face of the font's
     *  class named in the chain. Only a base that is a
     *  real font file (a bundled asset or a chosen file)
     *  can be rebuilt; a generic family keeps the device
     *  chain. */
    private fun horizontalTypefaceWithFallback(
        base: Typeface, styled: Typeface, italic: Boolean,
        family: BundledFonts.Family
    ): Typeface {
        val prefs = fontPrefs()
        val kind = prefs.getString("font_kind", "bundled-serif")
        val entry = kind?.let { BundledFonts.entry(it) }
            ?: if (kind == "serif") BundledFonts.entry("bundled-serif") else null
        val file = if (kind == "system" || kind == "custom") {
            prefs.getString("font_path", null)?.let { fontFileFor(it) }
        } else {
            null
        }
        if (entry == null && file == null) return styled
        val built = BundledFonts.withBundledFallback(
            this, base, entry?.asset, file, family
        )
        if (built === base) return styled
        return if (italic) Typeface.create(built, Typeface.ITALIC) else built
    }

    /** The real file for a stored font_path. The canonical
     *  bytes of a user font live in the container's Fonts
     *  folder (spec item 113), so the choice travels with
     *  the folder; the copy under filesDir/fonts exists
     *  because Typeface needs a real file. A legacy
     *  absolute path into the app folder is adopted: its
     *  bytes move into the Fonts folder and the setting
     *  becomes the bare file name. A path into
     *  /system/fonts is the device's own font and is used
     *  as-is. */
    private fun fontFileFor(stored: String): File? {
        if (stored.startsWith("/system/fonts/")) {
            val f = File(stored)
            return if (f.exists()) f else null
        }
        val name = File(stored).name
        if (name.isEmpty()) return null
        val dir = File(filesDir, "fonts").apply { mkdirs() }
        val cache = File(dir, name)
        // Unchanged since the cache was written: no need to pull
        // the whole font through memory on every resume.
        val srcLen = Storage.fontBytesLength(this, name)
        if (srcLen != null && srcLen > 0 && cache.exists() &&
            cache.length() == srcLen && FontGuard.fileLooksLikeFont(cache)
        ) {
            return cache
        }
        val bytes = Storage.readFontBytes(this, name)
        if (bytes != null) {
            // Not a font: do not cache it or hand it on
            // (item 159 — it would render as gothic).
            if (!FontGuard.looksLikeFont(bytes)) return null
            if (!cache.exists() || cache.length() != bytes.size.toLong()) {
                try { cache.writeBytes(bytes) } catch (t: Throwable) { }
            }
            return if (cache.exists()) cache else null
        }
        val legacy = File(stored)
        if (!legacy.exists()) return null
        if (!FontGuard.fileLooksLikeFont(legacy)) return null
        try {
            Storage.writeFontBytes(this, name, legacy.readBytes())
            if (stored != name) {
                fontPrefs().edit().putString("font_path", name).apply()
            }
        } catch (t: Throwable) {
        }
        return legacy
    }

    private fun applyFont() {
        // Weight and slant are part of the font setting (YNGMT).
        // Bold is applied as the paint's fake-bold flag on BOTH
        // editors, never through a bold-styled typeface: the styled-
        // typeface path let the framework's text pipeline add weight
        // in horizontal mode that the vertical canvas never saw (the
        // horizontal gothic rendered bold while vertical stayed
        // regular, same setting). One flag, one synthesizer, both
        // paints — the weights cannot drift apart.
        val prefs = fontPrefs()
        val bold = prefs.getBoolean("font_bold", false)
        val italic = prefs.getBoolean("font_italic", false)
        val base = resolveTypeface()
        val tf = if (italic) Typeface.create(base, Typeface.ITALIC) else base
        // Item 169: the vertical editor draws with its
        // own fallback paint; the horizontal editor's
        // typeface names the bundled Noto in its chain.
        val family = BundledFonts.familyOfEditorKind(
            prefs.getString("font_kind", "bundled-serif")
        )
        val fallback = BundledFonts.fallbackTypeface(this, family)
        vEditor.fontFallbackTypeface =
            if (italic) Typeface.create(fallback, Typeface.ITALIC) else fallback
        hEditor.typeface = horizontalTypefaceWithFallback(base, tf, italic, family)
        hEditor.paint.isFakeBoldText = bold
        vEditor.fontTypeface = tf
        vEditor.fakeBold = bold
        vEditor.scenarioBand = scenarioMode
        // A new font has a new natural line height: re-derive the
        // horizontal spacing so it still matches the vertical pitch.
        applyHorizontalSpacing()
    }

    /** The device's own fonts, grouped by family (regular file preferred),
     *  so the choice lists what this machine actually has. */
    private fun showEpubDialog() {
        saveNow()
        val prefs = Prefs.get(this)
        val titleInput = EditText(this).apply {
            setText(currentDisplayName.substringBeforeLast('.', currentDisplayName))
            hint = "書名"
        }
        val authorInput = EditText(this).apply {
            setText(prefs.getString("epub_author", "") ?: "")
            hint = "著者名（任意）"
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
            addView(titleInput)
            addView(authorInput)
            addView(TextView(this@EditorActivity).apply {
                text = if (vertical) "縦書き（右綴じ）で書き出します" else "横書きで書き出します"
                textSize = 13f
                setPadding(0, dp(8), 0, 0)
            })
        }
        AlertDialog.Builder(this)
            .setTitle("EPUBで出版")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("やめる", null)
            .setPositiveButton("書き出す") { _, _ ->
                val title = titleInput.text.toString().trim()
                    .ifEmpty { currentDisplayName.substringBeforeLast('.', "無題") }
                val author = authorInput.text.toString().trim()
                prefs.edit().putString("epub_author", author).apply()
                pendingEpubTitle = title
                pendingEpubAuthor = author.ifEmpty { null }
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/epub+zip"
                    putExtra(Intent.EXTRA_TITLE, "$title.epub")
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQUEST_CREATE_EPUB)
            }
            .show()
    }

    private var pendingEpubTitle: String = ""
    private var pendingEpubAuthor: String? = null

    /** Outline mode (spec item B6): the manuscript travels through
     *  an exchange file (no Binder size limit); every operation in
     *  the outline screen writes it back, and returning applies it
     *  here as ONE undoable edit. */
    private fun outlineExchangeFile(): java.io.File =
        java.io.File(filesDir, "outline-exchange.txt")

    private fun showOutline() {
        saveNow()
        try {
            outlineExchangeFile().writeText(currentText(), Charsets.UTF_8)
        } catch (e: Exception) {
            updateStatus("アウトラインを開けませんでした")
            return
        }
        val intent = Intent(this, OutlineActivity::class.java)
        intent.putExtra("path", outlineExchangeFile().absolutePath)
        intent.putExtra("name", currentDisplayName)
        startActivityForResult(intent, REQUEST_OUTLINE)
    }

    /** Scenario check (spec item B13): read-only analysis in a
     *  separate screen; tapping a finding returns a caret offset. */
    private fun showScenarioCheck() {
        saveNow()
        val file = java.io.File(filesDir, "scenario-exchange.txt")
        try {
            file.writeText(currentText(), Charsets.UTF_8)
        } catch (e: Exception) {
            updateStatus("シナリオチェックを開けませんでした")
            return
        }
        val intent = Intent(this, ScenarioActivity::class.java)
        intent.putExtra("path", file.absolutePath)
        intent.putExtra("name", currentDisplayName)
        startActivityForResult(intent, REQUEST_SCENARIO)
    }

    /** Links & glossary (spec item B15): the analysis screen
     *  reads the manuscript through an exchange file, like the
     *  outline; it opens other manuscripts itself. */
    // ---- scenario mode ----

    private fun manuscriptScenarioKey(): String? = identityKey()

    private fun toggleScenarioMode() {
        scenarioMode = !scenarioMode
        val key = manuscriptScenarioKey()
        val state = Storage.loadState(this)
        if (key != null) {
            if (scenarioMode) state.scenario.add(key) else state.scenario.remove(key)
            Storage.saveState(this, state)
        }
        Toast.makeText(
            this,
            if (scenarioMode) "シナリオモードにしました（Tabで要素を切り替えます）"
            else "シナリオモードを切りました",
            Toast.LENGTH_SHORT
        ).show()
        vEditor.scenarioBand = scenarioMode
        updateStatus(lastStatusNote)
    }

    /** The line the caret is on, in the full text. */
    private fun scenarioCurrentLine(): String {
        val text = currentText()
        val caret = currentCaret().coerceIn(0, text.length)
        var ls = caret
        while (ls > 0 && text[ls - 1] != '\n') ls--
        var le = caret
        while (le < text.length && text[le] != '\n') le++
        return text.substring(ls, le)
    }

    /** Tab in scenario mode: rewrite the caret's line as the
     *  next element (Shift+Tab: the previous one), as a single
     *  undoable edit. */
    private fun cycleScenarioElement(backwards: Boolean) {
        val text = currentText()
        val caret = currentCaret().coerceIn(0, text.length)
        var ls = caret
        while (ls > 0 && text[ls - 1] != '\n') ls--
        var le = caret
        while (le < text.length && text[le] != '\n') le++
        val line = text.substring(ls, le)
        val lines = text.split('\n')
        var lineIdx = 0
        var acc = 0
        for ((i, l) in lines.withIndex()) {
            if (ls >= acc && ls <= acc + l.length) { lineIdx = i; break }
            acc += l.length + 1
        }
        val newLine = ScenarioMode.cycle(line, lines, lineIdx, backwards)
        if (newLine == null) {
            Toast.makeText(this, "セリフにするには、原稿内に話者が必要です", Toast.LENGTH_LONG).show()
            return
        }
        if (newLine == line) return
        val (core, _) = ScenarioMode.coreOf(line)
        val oldCoreStart = if (core.isEmpty()) 0 else line.indexOf(core).coerceAtLeast(0)
        val (newCore, _) = ScenarioMode.coreOf(newLine)
        val newCoreStart = if (newCore.isEmpty()) 0 else newLine.indexOf(newCore).coerceAtLeast(0)
        val inLine = (caret - ls - oldCoreStart + newCoreStart)
            .coerceIn(0, newLine.length)
        val newText = text.substring(0, ls) + newLine + text.substring(le)
        val newCaret = ls + inLine
        vEditor.setText(newText, newCaret)
        hEditor.setText(newText)
        hEditor.setSelection(newCaret.coerceIn(0, newText.length))
        noteEditForUndo()
        markDirty()
        updateStatus(ScenarioMode.labelOf(ScenarioMode.classify(newLine)))
    }

    /** Enter at the end of a character (name-only) line opens
     *  its dialogue: a new line with brackets and the caret inside. */
    private fun scenarioEnterAssist(): Boolean {
        val (ss, se) = currentSelRange()
        if (ss != se) return false
        val text = currentText()
        val caret = ss.coerceIn(0, text.length)
        var ls = caret
        while (ls > 0 && text[ls - 1] != '\n') ls--
        var le = caret
        while (le < text.length && text[le] != '\n') le++
        if (caret != le) return false
        val line = text.substring(ls, le)
        if (ScenarioMode.classify(line) != ScenarioMode.CHARACTER) return false
        val insert = "\n「」"
        val newText = text.substring(0, caret) + insert + text.substring(caret)
        val newCaret = caret + 2
        vEditor.setText(newText, newCaret)
        hEditor.setText(newText)
        hEditor.setSelection(newCaret.coerceIn(0, newText.length))
        noteEditForUndo()
        markDirty()
        return true
    }

    private fun showPreview() {
        saveNow()
        try {
            val f = File(filesDir, "preview-exchange.txt")
            f.writeText(currentText(), Charsets.UTF_8)
            val intent = Intent(this, PreviewActivity::class.java)
            intent.putExtra("path", f.absolutePath)
            intent.putExtra("name", currentDisplayName)
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "プレビューを開けませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showLinks() {
        saveNow()
        val file = java.io.File(filesDir, "links-exchange.txt")
        try {
            file.writeText(currentText(), Charsets.UTF_8)
        } catch (e: Exception) {
            updateStatus("リンク・用語を開けませんでした")
            return
        }
        val intent = Intent(this, LinksActivity::class.java)
        intent.putExtra("path", file.absolutePath)
        intent.putExtra("name", currentDisplayName)
        startActivity(intent)
    }

    /** Insert a jotter fragment at the caret (spec 24), as one
     *  undoable edit, replacing any selection. */
    private fun insertJotText(jot: String) {
        val text = currentText()
        val a: Int
        val b: Int
        if (vertical) {
            a = android.text.Selection.getSelectionStart(vEditor.editable).coerceAtLeast(0)
            b = android.text.Selection.getSelectionEnd(vEditor.editable).coerceAtLeast(0)
        } else {
            a = hEditor.selectionStart.coerceAtLeast(0)
            b = hEditor.selectionEnd.coerceAtLeast(0)
        }
        val lo = minOf(a, b).coerceIn(0, text.length)
        val hi = maxOf(a, b).coerceIn(0, text.length)
        val newText = text.substring(0, lo) + jot + text.substring(hi)
        val caret = lo + jot.length
        vEditor.setText(newText, caret)
        hEditor.setText(newText)
        hEditor.setSelection(caret.coerceIn(0, newText.length))
        noteEditForUndo()
        markDirty()
    }

    private fun applyOutlineResult(data: Intent?) {
        val newText = try {
            outlineExchangeFile().readText(Charsets.UTF_8)
        } catch (e: Exception) {
            return
        }
        val jump = data?.getIntExtra("caret", -1) ?: -1
        if (newText == currentText()) {
            if (jump >= 0) selectTextRange(jump, jump)
            return
        }
        val caret = if (jump >= 0) jump else currentCaret()
        val c = caret.coerceIn(0, newText.length)
        vEditor.setText(newText, c)
        hEditor.setText(newText)
        hEditor.setSelection(c)
        // snapshotText still holds the pre-outline text, so this
        // records the whole outline session as a single edit op.
        noteEditForUndo()
        markDirty()
        if (jump >= 0) selectTextRange(jump, jump)
    }

    @Deprecated("Deprecated in Java")
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("epub_title", pendingEpubTitle)
        outState.putString("epub_author", pendingEpubAuthor)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_JOTTER) {
            if (resultCode == RESULT_OK) {
                val jot = data?.getStringExtra("jot_text")
                if (!jot.isNullOrEmpty()) insertJotText(jot)
            }
            return
        }
        if (requestCode == REQUEST_SCENARIO) {
            if (resultCode == RESULT_OK) {
                val jump = data?.getIntExtra("caret", -1) ?: -1
                if (jump >= 0) selectTextRange(jump, jump)
            }
            return
        }
        if (requestCode == REQUEST_OUTLINE) {
            // The outline screen returns via its own 戻る/Back and
            // persists on every operation; apply whatever it left,
            // regardless of the result code.
            applyOutlineResult(data)
            return
        }
        if (resultCode != RESULT_OK) return
        if (requestCode == REQUEST_CREATE_EPUB) {
            val uri = data?.data ?: return
            try {
                val sdf = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
                sdf.timeZone = java.util.TimeZone.getTimeZone("UTC")
                val out = contentResolver.openOutputStream(uri, "wt")
                    ?: throw IllegalStateException("no output stream")
                out.use {
                    EpubExport.build(
                        currentText(), pendingEpubTitle, pendingEpubAuthor, vertical,
                        sdf.format(java.util.Date()),
                        "urn:uuid:" + java.util.UUID.randomUUID().toString(),
                        it
                    )
                }
                updateStatus("EPUB書き出し済み")
            } catch (t: Throwable) {
                recordCrash(this, t)
                updateStatus("EPUB書き出し失敗")
            }
            return
        }
    }
}
