package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipFile

/**
 * The two readers' shared screen (items 216, 218-224):
 * a shelf, the reading surface with SCRIPTORIUM's bar
 * form, table of contents, settings, and position
 * memory. The Aozora reader and the e-book reader are
 * separate modes over this base; what differs is which
 * files they open and where the shelf folder is.
 */
abstract class ReaderActivityBase : Activity() {

    protected abstract val mode: String
    protected abstract val modeTitle: String
    protected abstract val shelfFolderName: String
    protected abstract val extensions: List<String>
    protected abstract fun openBook(file: File): EbookFormats.Opened

    private lateinit var settings: ReaderSettings
    private var book: ReaderBook? = null
    private var bookFile: File? = null
    private var docIndex = 0
    private var page = 0
    private var pages = 1
    private var currentDocHtml: String = ""
    private var pendingFraction: Double? = null
    private var pendingFragment: String? = null
    private var verticalNow = true

    private lateinit var root: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var webView: WebView
    private lateinit var pageLabel: TextView
    private lateinit var topBar: ScrollBar
    private lateinit var bottomBar: LinearLayout
    private var chromeShown = true

    // Image paging (PDF / comic archive).
    private var pdfRenderer: PdfRenderer? = null
    private var pdfFd: ParcelFileDescriptor? = null
    private var imageZip: ZipFile? = null
    private var imageEntries: List<String> = emptyList()
    private var imagePage = 0
    private var imageTitle = ""
    private lateinit var imageView: ImageView
    private val coverCache = mutableMapOf<String, Bitmap>()
    private val coverMiss = mutableSetOf<String>()

    private var imageScale = 1f
    private var imageTx = 0f
    private var imageTy = 0f

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = ReaderSettings.forMode(this, mode)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        setContentView(root)
        val data = intent?.data
        if (data != null) {
            val copied = copyIntoShelf(data)
            if (copied != null) {
                openFile(copied)
                return
            }
        }
        showShelf()
    }

    override fun onPause() {
        super.onPause()
        savePosition()
    }

    override fun onDestroy() {
        closeCurrent()
        super.onDestroy()
    }

    private fun closeCurrent() {
        book?.close()
        book = null
        try { pdfRenderer?.close() } catch (e: Exception) { }
        pdfRenderer = null
        try { pdfFd?.close() } catch (e: Exception) { }
        pdfFd = null
        try { imageZip?.close() } catch (e: Exception) { }
        imageZip = null
    }

    // ---- Shelf ---------------------------------------------

    private fun shelfDir(): File =
        File(Storage.docsDir(this), shelfFolderName).apply { mkdirs() }

    private fun showShelf() {
        closeCurrent()
        bookFile = null
        root.removeAllViews()
        root.addView(ScrollBar(this).apply {
            addView(Ui.title(this@ReaderActivityBase, modeTitle))
            addView(ModeNav.button(this@ReaderActivityBase))
            addView(Ui.homeButton(this@ReaderActivityBase))
        })
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(24))
        }
        root.addView(ScrollView(this).apply {
            addView(content)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        })
        content.addView(Ui.actionButton(this, "ファイルを開く").apply {
            setOnClickListener { pickFile() }
        })
        val recents = recentBooks()
        if (recents.isNotEmpty()) {
            content.addView(Ui.sectionBand(this, "最近読んだ本"))
            for ((file, title) in recents) {
                content.addView(coverRow(file, title, file.name))
            }
        }
        val files = shelfDir().listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in extensions }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()
        content.addView(Ui.sectionBand(this, "本棚（${shelfFolderName}フォルダ）"))
        if (files.isEmpty()) {
            content.addView(Ui.noteText(
                this,
                "本はまだありません。「ファイルを開く」で取り込むか、" +
                    "Documents/SCRIPTORIUM/${shelfFolderName} に置いてください。"
            ))
        }
        for (file in files) {
            content.addView(coverRow(file, file.name, null).apply {
                setOnLongClickListener {
                    AlertDialog.Builder(this@ReaderActivityBase)
                        .setTitle(file.name)
                        .setMessage("本棚から削除しますか。")
                        .setPositiveButton("削除") { _, _ ->
                            file.delete()
                            showShelf()
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                    true
                }
            })
        }
    }

    /** One shelf row: the book's cover, its title, and
     *  the file name under it (YNGMT, 2026-12-14).
     *  Covers load off the UI thread; a book with no
     *  cover shows a framed title card instead. */
    private fun coverRow(file: File, title: String, subtitle: String?): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(6))
            isClickable = true
            setOnClickListener { openFile(file) }
        }
        val coverBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(1), Color.BLACK)
            }
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(80))
        }
        val placeholder = TextView(this).apply {
            text = title.take(6)
            textSize = 11f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        coverBox.addView(placeholder)
        row.addView(coverBox)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        texts.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(Color.BLACK)
        })
        if (!subtitle.isNullOrEmpty() && subtitle != title) {
            texts.addView(TextView(this).apply {
                text = subtitle
                textSize = 13f
                setTextColor(Color.rgb(0x77, 0x77, 0x77))
            })
        }
        row.addView(texts)
        val key = "${file.absolutePath}|${file.lastModified()}"
        val cached = coverCache[key]
        if (cached != null) {
            showCover(coverBox, cached)
        } else if (key !in coverMiss) {
            Thread {
                val bitmap = loadCover(file)
                runOnUiThread {
                    if (bitmap != null) {
                        coverCache[key] = bitmap
                        showCover(coverBox, bitmap)
                    } else {
                        coverMiss.add(key)
                    }
                }
            }.start()
        }
        return row
    }

    private fun showCover(box: LinearLayout, bitmap: Bitmap) {
        box.removeAllViews()
        box.addView(ImageView(this).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        })
    }

    private fun loadCover(file: File): Bitmap? {
        return try {
            if (file.extension.lowercase() == "pdf") {
                val fd = ParcelFileDescriptor.open(
                    file, ParcelFileDescriptor.MODE_READ_ONLY
                )
                try {
                    val renderer = PdfRenderer(fd)
                    try {
                        if (renderer.pageCount == 0) return null
                        val page = renderer.openPage(0)
                        try {
                            val w = dp(112)
                            val h = (w.toFloat() * page.height / page.width)
                                .toInt().coerceIn(1, dp(320))
                            val bitmap = Bitmap.createBitmap(
                                w, h, Bitmap.Config.ARGB_8888
                            )
                            bitmap.eraseColor(Color.WHITE)
                            page.render(
                                bitmap, null, null,
                                PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                            )
                            bitmap
                        } finally {
                            page.close()
                        }
                    } finally {
                        renderer.close()
                    }
                } finally {
                    fd.close()
                }
            } else {
                val bytes = EbookFormats.coverBytes(file) ?: return null
                decodeCover(bytes)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun decodeCover(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= dp(112)) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun pickFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_PICK)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQUEST_PICK -> {
                val copied = copyIntoShelf(uri)
                if (copied != null) openFile(copied)
                else Toast.makeText(this, "取り込めませんでした", Toast.LENGTH_SHORT).show()
            }
            REQUEST_FONT -> {
                val name = displayName(uri) ?: "font.ttf"
                val dest = File(
                    File(Storage.docsDir(this), Storage.FOLDER_FONTS)
                        .apply { mkdirs() },
                    name
                )
                try {
                    contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { input.copyTo(it) }
                    }
                    settings.fontSpec = "file:${dest.name}"
                    settings.followBookFont = false
                    reloadDoc()
                } catch (e: Exception) {
                    Toast.makeText(this, "フォントを取り込めませんでした", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun displayName(uri: Uri): String? =
        ExternalFiles.displayName(contentResolver, uri).ifEmpty { null }

    private fun copyIntoShelf(uri: Uri): File? {
        val name = displayName(uri) ?: return null
        if (name.substringAfterLast('.', "").lowercase() !in extensions) {
            Toast.makeText(
                this, "この形式のファイルは開けません: $name", Toast.LENGTH_LONG
            ).show()
            return null
        }
        var dest = File(shelfDir(), name)
        if (dest.exists()) {
            val base = name.substringBeforeLast('.', name)
            val ext = name.substringAfterLast('.', "")
            var n = 2
            while (dest.exists()) {
                dest = File(
                    shelfDir(),
                    if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext"
                )
                n++
            }
        }
        return try {
            contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { input.copyTo(it) }
            } ?: return null
            dest
        } catch (e: Exception) {
            null
        }
    }

    // ---- Opening --------------------------------------------

    private fun openFile(file: File) {
        closeCurrent()
        when (val opened = openBook(file)) {
            is EbookFormats.Opened.Failed ->
                Toast.makeText(this, opened.message, Toast.LENGTH_LONG).show()
            is EbookFormats.Opened.Web -> {
                book = opened.book
                bookFile = file
                val pos = loadPosition(file)
                docIndex = pos?.first?.coerceIn(0, opened.book.docCount - 1) ?: 0
                pendingFraction = pos?.second
                pendingFragment = null
                showReading()
                loadDoc(docIndex)
            }
            is EbookFormats.Opened.Images -> {
                bookFile = file
                imageZip = opened.zip
                imageEntries = opened.entries
                imageTitle = opened.title
                imagePage = loadPosition(file)?.first
                    ?.coerceIn(0, opened.entries.size - 1) ?: 0
                showImagePager()
                renderImagePage()
            }
            is EbookFormats.Opened.Pdf -> {
                bookFile = file
                imageTitle = opened.title
                try {
                    pdfFd = ParcelFileDescriptor.open(
                        opened.file, ParcelFileDescriptor.MODE_READ_ONLY
                    )
                    pdfRenderer = PdfRenderer(pdfFd!!)
                    imagePage = loadPosition(file)?.first
                        ?.coerceIn(0, pdfRenderer!!.pageCount - 1) ?: 0
                    showImagePager()
                    renderImagePage()
                } catch (e: Exception) {
                    Toast.makeText(this, "PDFを開けませんでした", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // ---- Reading surface -------------------------------------

    private fun buildChrome(title: String, withTocSettings: Boolean) {
        root.removeAllViews()
        chromeShown = true
        topBar = ScrollBar(this).apply {
            titleView = Ui.title(this@ReaderActivityBase, title)
            addView(titleView)
            if (withTocSettings) {
                addView(Ui.barButton(this@ReaderActivityBase, "目次").apply {
                    setOnClickListener { showToc() }
                })
                addView(Ui.barButton(this@ReaderActivityBase, "設定").apply {
                    setOnClickListener { showSettings() }
                })
            }
            addView(Ui.barButton(this@ReaderActivityBase, "しおり").apply {
                setOnClickListener { showBookmarks() }
            })
            addView(Ui.barButton(this@ReaderActivityBase, "一覧").apply {
                setOnClickListener { savePosition(); showShelf() }
            })
            addView(ModeNav.button(this@ReaderActivityBase))
            addView(Ui.homeButton(this@ReaderActivityBase))
        }
        root.addView(topBar)
    }

    private fun buildBottomBar(onPrev: () -> Unit, onNext: () -> Unit) {
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.barButton(this@ReaderActivityBase, "前のページ").apply {
                setOnClickListener { onPrev() }
            })
            pageLabel = TextView(this@ReaderActivityBase).apply {
                textSize = 14f
                setTextColor(Color.rgb(0x77, 0x77, 0x77))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            }
            addView(pageLabel)
            addView(Ui.barButton(this@ReaderActivityBase, "次のページ").apply {
                setOnClickListener { onNext() }
            })
        }
        root.addView(bottomBar)
    }

    private fun toggleChrome() {
        chromeShown = !chromeShown
        val v = if (chromeShown) View.VISIBLE else View.GONE
        topBar.visibility = v
        bottomBar.visibility = v
    }

    private fun showReading() {
        val b = book ?: return
        buildChrome(b.title, withTocSettings = true)
        webView = WebView(this).apply {
            setBackgroundColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setSupportZoom(false)
            settings.builtInZoomControls = false
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            addJavascriptInterface(Bridge(), "SReaderBridge")
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView, request: WebResourceRequest
                ): WebResourceResponse? = intercept(request.url)

                override fun shouldOverrideUrlLoading(
                    view: WebView, request: WebResourceRequest
                ): Boolean = true
            }
        }
        root.addView(webView)
        buildBottomBar({ prevPage() }, { nextPage() })
        updatePageLabel()
    }

    private fun intercept(url: Uri): WebResourceResponse? {
        if (url.host != "scriptorium.local") return null
        val path = url.path?.removePrefix("/") ?: return null
        return when {
            path == "font/main" -> {
                val bytes = ReaderFonts.bytesOf(this, settings.fontSpec)
                    ?: ReaderFonts.bytesOf(this, "bundled-serif")
                bytes?.let {
                    WebResourceResponse(
                        ReaderFonts.mimeOf(settings.fontSpec), null,
                        ByteArrayInputStream(it)
                    )
                }
            }
            path == "font/fallback" -> {
                val spec = if (settings.fontSpec == "bundled-noto-sans")
                    "bundled-noto-serif" else "bundled-noto-serif"
                ReaderFonts.bytesOf(this, spec)?.let {
                    WebResourceResponse("font/otf", null, ByteArrayInputStream(it))
                }
            }
            path.startsWith("book/") -> {
                val resPath = Uri.decode(path.removePrefix("book/"))
                val b = book
                if (b != null && resPath == b.docPath(docIndex) &&
                    currentDocHtml.isNotEmpty()
                ) {
                    WebResourceResponse(
                        "text/html", "UTF-8",
                        ByteArrayInputStream(
                            currentDocHtml.toByteArray(Charsets.UTF_8)
                        )
                    )
                } else {
                    b?.resource(resPath)?.let { (bytes, mime) ->
                        WebResourceResponse(mime, null, ByteArrayInputStream(bytes))
                    }
                }
            }
            else -> null
        }
    }

    private fun isVertical(): Boolean {
        val b = book ?: return true
        return when (settings.orientation) {
            "vertical" -> true
            "horizontal" -> false
            else -> b.defaultVertical
        }
    }

    private fun loadDoc(index: Int) {
        val b = book ?: return
        docIndex = index.coerceIn(0, b.docCount - 1)
        page = 0
        pages = 1
        verticalNow = isVertical()
        val html = if (b.fixedLayout) {
            fixedLayoutHtml(b.docHtml(docIndex))
        } else {
            ReaderCss.inject(
                b.docHtml(docIndex), settings, verticalNow, dp(settings.marginDp)
            )
        }
        currentDocHtml = html
        webView.loadUrl("https://scriptorium.local/book/" + b.docPath(docIndex))
        updatePageLabel()
    }

    /** Fixed layout: the page as authored, scaled to fit,
     *  one spine item per page; reader settings do not
     *  override it. */
    private fun fixedLayoutHtml(html: String): String {
        var out = html.replace(Regex("(?is)<script\\b[^>]*>.*?</script>"), "")
        val head = "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
            "<style>html,body{margin:0;padding:0;background:#fff;height:100%;}" +
            "body{display:flex;align-items:center;justify-content:center;}" +
            "img,svg{max-width:100vw;max-height:100vh;object-fit:contain;}</style>" +
            "<script>window.SReader={goto:function(){return 0;}," +
            "next:function(){return 0;},prev:function(){return 0;}," +
            "gotoFraction:function(){return 0;},gotoId:function(){return 0;}};" +
            "document.addEventListener('click',function(ev){" +
            "var x=ev.clientX/window.innerWidth;" +
            "var z=x<0.33?'left':(x>0.67?'right':'center');" +
            "if(window.SReaderBridge)SReaderBridge.onTap(z);},true);" +
            "window.addEventListener('load',function(){" +
            "if(window.SReaderBridge)SReaderBridge.onLayout(1,0);});</script>"
        val headEnd = out.indexOf("</head>", ignoreCase = true)
        out = if (headEnd >= 0) out.substring(0, headEnd) + head + out.substring(headEnd)
        else "<html><head>$head</head><body>$out</body></html>"
        return out
    }

    private fun reloadDoc() {
        if (book == null) return
        pendingFraction = if (pages <= 1) 0.0 else page.toDouble() / (pages - 1)
        loadDoc(docIndex)
    }

    private fun nextPage() {
        val b = book ?: return
        if (page < pages - 1) {
            webView.evaluateJavascript("SReader.next()", null)
        } else if (docIndex < b.docCount - 1) {
            pendingFraction = 0.0
            loadDoc(docIndex + 1)
        }
    }

    private fun prevPage() {
        if (page > 0) {
            webView.evaluateJavascript("SReader.prev()", null)
        } else if (docIndex > 0) {
            pendingFraction = 1.0
            loadDoc(docIndex - 1)
        }
    }

    private fun updatePageLabel() {
        if (!::pageLabel.isInitialized) return
        val b = book
        pageLabel.text = when {
            b != null && b.docCount > 1 ->
                "${docIndex + 1}/${b.docCount}章　${page + 1}/$pages"
            b != null -> "${page + 1}/$pages"
            pdfRenderer != null -> "${imagePage + 1}/${pdfRenderer!!.pageCount}"
            imageEntries.isNotEmpty() -> "${imagePage + 1}/${imageEntries.size}"
            else -> ""
        }
    }

    inner class Bridge {
        @JavascriptInterface
        fun onLayout(pagesIn: Int, pageIn: Int) {
            runOnUiThread {
                pages = pagesIn
                page = pageIn
                val fragment = pendingFragment
                val fraction = pendingFraction
                pendingFragment = null
                pendingFraction = null
                when {
                    fragment != null -> webView.evaluateJavascript(
                        "SReader.gotoId(${JSONObject.quote(fragment)})", null
                    )
                    fraction != null && fraction > 0.0 -> webView.evaluateJavascript(
                        "SReader.gotoFraction($fraction)", null
                    )
                }
                updatePageLabel()
                savePosition()
            }
        }

        @JavascriptInterface
        fun onPage(pageIn: Int, pagesIn: Int) {
            runOnUiThread {
                page = pageIn
                pages = pagesIn
                updatePageLabel()
                savePosition()
            }
        }

        @JavascriptInterface
        fun onTap(zone: String) {
            runOnUiThread {
                when (zone) {
                    "center" -> toggleChrome()
                    "left" -> if (verticalNow) nextPage() else prevPage()
                    "right" -> if (verticalNow) prevPage() else nextPage()
                }
            }
        }

        @JavascriptInterface
        fun onLink(href: String) {
            runOnUiThread { followLink(href) }
        }

        @JavascriptInterface
        fun onImage(src: String) {
            runOnUiThread { showImageLarge(src) }
        }
    }

    private fun followLink(href: String) {
        val b = book ?: return
        when {
            href.startsWith("#") -> {
                val fragment = href.removePrefix("#")
                webView.evaluateJavascript(
                    "SReader.gotoId(${JSONObject.quote(fragment)})", null
                )
            }
            (href.startsWith("http://") || href.startsWith("https://")) &&
                !href.startsWith("https://scriptorium.local") -> {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(href)))
                } catch (e: Exception) {
                    Toast.makeText(this, "リンクを開けませんでした", Toast.LENGTH_SHORT).show()
                }
            }
            else -> {
                // Internal link: resolve against the current
                // document path and find the spine item.
                val clean = href.removePrefix("https://scriptorium.local/book/")
                val pathPart = clean.substringBefore('#')
                val fragment = clean.substringAfter('#', "").ifEmpty { null }
                val currentDir = b.docPath(docIndex).substringBeforeLast('/', "")
                val resolved = EpubBook.normalize(
                    if (pathPart.startsWith("/")) pathPart.removePrefix("/")
                    else if (currentDir.isEmpty()) pathPart
                    else "$currentDir/$pathPart"
                )
                val target = (0 until b.docCount).firstOrNull {
                    b.docPath(it) == resolved
                }
                if (target != null) {
                    pendingFragment = fragment
                    pendingFraction = null
                    loadDoc(target)
                } else if (fragment != null) {
                    webView.evaluateJavascript(
                        "SReader.gotoId(${JSONObject.quote(fragment)})", null
                    )
                }
            }
        }
    }

    private fun showImageLarge(src: String) {
        val path = Uri.decode(
            src.removePrefix("https://scriptorium.local/book/")
        )
        val bytes = book?.resource(path)?.first ?: return
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return
        val image = ImageView(this).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.WHITE)
        }
        AlertDialog.Builder(this)
            .setView(image)
            .setPositiveButton("閉じる", null)
            .show()
    }

    // ---- Table of contents and settings ----------------------

    private fun showToc() {
        val b = book ?: return
        if (b.toc.isEmpty()) {
            Toast.makeText(this, "目次がありません", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("目次")
            .setItems(b.toc.map { it.label }.toTypedArray()) { _, which ->
                val entry = b.toc[which]
                pendingFragment = entry.fragment
                pendingFraction = if (entry.fragment == null) 0.0 else null
                loadDoc(entry.doc)
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    // ---- Bookmarks ------------------------------------------
    // The reader's own bookmarks, beside the automatic
    // position memory: insert at the current page, jump
    // back, remove. Stored per book, in the container's
    // settings area like positions.

    private class Bookmark(
        val doc: Int,
        val fraction: Double,
        val label: String,
        val time: Long
    )

    private fun bookmarksStore(): Prefs.Store =
        Prefs.named(this, "reader_bookmarks")

    private fun loadBookmarks(file: File): MutableList<Bookmark> {
        val raw = bookmarksStore().getString("json", null)
        val json = try {
            if (raw.isNullOrEmpty()) JSONObject() else JSONObject(raw)
        } catch (e: Exception) {
            JSONObject()
        }
        val arr = json.optJSONArray("$mode|${file.absolutePath}")
            ?: return mutableListOf()
        val out = mutableListOf<Bookmark>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                Bookmark(
                    o.optInt("doc", 0),
                    o.optDouble("fraction", 0.0),
                    o.optString("label", ""),
                    o.optLong("time", 0)
                )
            )
        }
        return out
    }

    private fun saveBookmarks(file: File, marks: List<Bookmark>) {
        val raw = bookmarksStore().getString("json", null)
        val json = try {
            if (raw.isNullOrEmpty()) JSONObject() else JSONObject(raw)
        } catch (e: Exception) {
            JSONObject()
        }
        val arr = JSONArray()
        for (m in marks) {
            arr.put(
                JSONObject()
                    .put("doc", m.doc)
                    .put("fraction", m.fraction)
                    .put("label", m.label)
                    .put("time", m.time)
            )
        }
        json.put("$mode|${file.absolutePath}", arr)
        bookmarksStore().edit().putString("json", json.toString()).apply()
    }

    private fun currentBookmarkLabel(): String {
        val b = book
        val date = java.text.SimpleDateFormat(
            "M/d HH:mm", java.util.Locale.JAPAN
        ).format(java.util.Date())
        return if (b != null) {
            val chapter = b.toc.lastOrNull { it.doc <= docIndex }?.label
            val where = if (b.docCount > 1) {
                "${docIndex + 1}/${b.docCount}章 ${page + 1}/$pages"
            } else {
                "${page + 1}/$pages"
            }
            if (!chapter.isNullOrEmpty()) "$chapter（$where） $date"
            else "$where $date"
        } else {
            "${imagePage + 1}ページ $date"
        }
    }

    private fun showBookmarks() {
        val file = bookFile ?: return
        val marks = loadBookmarks(file)
        val items = mutableListOf("ここにしおりを挟む")
        items.addAll(marks.map { it.label })
        val dialog = AlertDialog.Builder(this)
            .setTitle("しおり")
            .setItems(items.toTypedArray()) { _, which ->
                if (which == 0) {
                    val mark = if (book != null) {
                        Bookmark(
                            docIndex,
                            if (pages <= 1) 0.0
                            else page.toDouble() / (pages - 1),
                            currentBookmarkLabel(),
                            System.currentTimeMillis()
                        )
                    } else {
                        Bookmark(
                            imagePage, 0.0,
                            currentBookmarkLabel(),
                            System.currentTimeMillis()
                        )
                    }
                    marks.add(mark)
                    marks.sortWith(compareBy({ it.doc }, { it.fraction }))
                    saveBookmarks(file, marks)
                    Toast.makeText(
                        this, "しおりを挟みました", Toast.LENGTH_SHORT
                    ).show()
                } else {
                    val mark = marks[which - 1]
                    if (book != null) {
                        pendingFragment = null
                        pendingFraction = mark.fraction
                        loadDoc(mark.doc)
                    } else {
                        imagePage = mark.doc
                        renderImagePage()
                    }
                }
            }
            .setNegativeButton("やめる", null)
            .create()
        dialog.show()
        // Long-press a bookmark to remove it.
        dialog.listView?.setOnItemLongClickListener { _, _, position, _ ->
            if (position == 0) return@setOnItemLongClickListener false
            val mark = marks[position - 1]
            AlertDialog.Builder(this)
                .setTitle("しおりを外す")
                .setMessage(mark.label)
                .setPositiveButton("外す") { _, _ ->
                    marks.removeAt(position - 1)
                    saveBookmarks(file, marks)
                    dialog.dismiss()
                    showBookmarks()
                }
                .setNegativeButton("やめる", null)
                .show()
            true
        }
        if (marks.isNotEmpty()) {
            Toast.makeText(
                this, "しおりの長押しで外せます", Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun showSettings() {
        val snapshot = listOf(
            settings.orientation, settings.fontSpec,
            settings.textSizeSp.toString(),
            settings.letterSpacingEm.toString(),
            settings.lineHeight.toString(),
            settings.marginDp.toString(),
            settings.rubyPercent.toString(),
            settings.bold.toString(),
            settings.chapterBreak.toString(),
            settings.paragraphSpacingEm.toString(),
            settings.followBookFont.toString(),
            settings.followBookSize.toString(),
            settings.followBookLetter.toString(),
            settings.followBookLine.toString(),
            settings.followBookParagraph.toString()
        )
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        fun label(text: String) = TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(Color.rgb(0x77, 0x77, 0x77))
            setPadding(0, dp(12), 0, dp(4))
        }
        // Orientation chips.
        layout.addView(label("向き"))
        val orientRow = WrapBar(this)
        val orientOptions = listOf(
            "auto" to "本に従う", "vertical" to "縦書き", "horizontal" to "横書き"
        )
        val orientChips = mutableListOf<Button>()
        for ((value, text) in orientOptions) {
            val chip = Ui.chip(this, text, settings.orientation == value) {
                settings.orientation = value
                orientChips.forEach { c ->
                    Ui.styleChip(c, c.text == text)
                }
            }
            orientChips.add(chip)
            orientRow.addView(chip)
        }
        layout.addView(orientRow)
        // The book's layout first: each item follows the
        // book until the user chooses otherwise; touching
        // a value turns following off for that item.
        fun followRow(
            title: String, get: () -> Boolean, set: (Boolean) -> Unit
        ) {
            layout.addView(label(title))
            val row = WrapBar(this)
            val chips = mutableListOf<Button>()
            for ((value, text) in listOf(true to "本に従う", false to "自分で決める")) {
                val chip = Ui.chip(this, text, get() == value) {
                    set(value)
                    chips.forEach { c -> Ui.styleChip(c, c.text == text) }
                }
                chips.add(chip)
                row.addView(chip)
            }
            layout.addView(row)
        }
        // Font.
        followRow(
            "書体",
            { settings.followBookFont },
            { settings.followBookFont = it }
        )
        layout.addView(Ui.actionButton(this, ReaderFonts.labelOf(settings.fontSpec)).apply {
            setOnClickListener { showFontPicker() }
        })
        // Steppers.
        fun stepper(
            title: String, valueText: () -> String, step: (Int) -> Unit
        ) {
            layout.addView(label(title))
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val value = TextView(this).apply {
                text = valueText()
                textSize = 16f
                setTextColor(Color.BLACK)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            }
            row.addView(Ui.connectionButton(this, "−").apply {
                setOnClickListener { step(-1); value.text = valueText() }
            })
            row.addView(value)
            row.addView(Ui.connectionButton(this, "＋").apply {
                setOnClickListener { step(1); value.text = valueText() }
            })
            layout.addView(row)
        }
        followRow(
            "文字サイズ",
            { settings.followBookSize },
            { settings.followBookSize = it }
        )
        stepper("文字サイズの値", { "${settings.textSizeSp.toInt()} sp" }) { d ->
            settings.followBookSize = false
            settings.textSizeSp = (settings.textSizeSp + d).coerceIn(13f, 34f)
        }
        followRow(
            "文字間",
            { settings.followBookLetter },
            { settings.followBookLetter = it }
        )
        stepper("文字間の値", { "%.2f em".format(settings.letterSpacingEm) }) { d ->
            settings.followBookLetter = false
            settings.letterSpacingEm =
                (settings.letterSpacingEm + d * 0.02f).coerceIn(0f, 0.4f)
        }
        followRow(
            "行間",
            { settings.followBookLine },
            { settings.followBookLine = it }
        )
        stepper("行間の値", { "%.2f".format(settings.lineHeight) }) { d ->
            settings.followBookLine = false
            settings.lineHeight =
                (settings.lineHeight + d * 0.1f).coerceIn(1.3f, 2.6f)
        }
        followRow(
            "段落間",
            { settings.followBookParagraph },
            { settings.followBookParagraph = it }
        )
        stepper("段落間の値", { "%.2f em".format(settings.paragraphSpacingEm) }) { d ->
            settings.followBookParagraph = false
            settings.paragraphSpacingEm =
                (settings.paragraphSpacingEm + d * 0.1f).coerceIn(0f, 2f)
        }
        stepper("余白", { "${settings.marginDp} dp" }) { d ->
            settings.marginDp = (settings.marginDp + d * 4).coerceIn(4, 64)
        }
        stepper("ルビの大きさ", { "${settings.rubyPercent} %" }) { d ->
            settings.rubyPercent = (settings.rubyPercent + d * 5).coerceIn(30, 90)
        }
        // Toggles.
        fun toggle(title: String, get: () -> Boolean, set: (Boolean) -> Unit) {
            layout.addView(label(title))
            val row = WrapBar(this)
            val chips = mutableListOf<Button>()
            for ((value, text) in listOf(false to "しない", true to "する")) {
                val chip = Ui.chip(this, text, get() == value) {
                    set(value)
                    chips.forEach { c -> Ui.styleChip(c, c.text == text) }
                }
                chips.add(chip)
                row.addView(chip)
            }
            layout.addView(row)
        }
        toggle("太字にする", { settings.bold }) { settings.bold = it }
        toggle("章題で改ページ", { settings.chapterBreak }) {
            settings.chapterBreak = it
        }
        AlertDialog.Builder(this)
            .setTitle("表示設定")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("決める") { _, _ -> reloadDoc() }
            .setNegativeButton("やめる") { _, _ ->
                settings.orientation = snapshot[0]
                settings.fontSpec = snapshot[1]
                settings.textSizeSp = snapshot[2].toFloat()
                settings.letterSpacingEm = snapshot[3].toFloat()
                settings.lineHeight = snapshot[4].toFloat()
                settings.marginDp = snapshot[5].toInt()
                settings.rubyPercent = snapshot[6].toInt()
                settings.bold = snapshot[7].toBoolean()
                settings.chapterBreak = snapshot[8].toBoolean()
                settings.paragraphSpacingEm = snapshot[9].toFloat()
                settings.followBookFont = snapshot[10].toBoolean()
                settings.followBookSize = snapshot[11].toBoolean()
                settings.followBookLetter = snapshot[12].toBoolean()
                settings.followBookLine = snapshot[13].toBoolean()
                settings.followBookParagraph = snapshot[14].toBoolean()
                reloadDoc()
            }
            .show()
    }

    private fun showFontPicker() {
        val bundled = BundledFonts.ENTRIES.map { it.spec to it.label }
        val imported = ReaderFonts.imported(this)
            .map { "file:${it.name}" to it.name }
        val options = bundled + imported + ("__import__" to "フォントを導入する…")
        AlertDialog.Builder(this)
            .setTitle("書体")
            .setItems(options.map { it.second }.toTypedArray()) { _, which ->
                val spec = options[which].first
                if (spec == "__import__") {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    @Suppress("DEPRECATION")
                    startActivityForResult(intent, REQUEST_FONT)
                } else {
                    settings.fontSpec = spec
                    settings.followBookFont = false
                    reloadDoc()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    // ---- Image paging (PDF / comic archive) -------------------

    private fun showImagePager() {
        buildChrome(imageTitle, withTocSettings = false)
        imageView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        val scaleDetector = ScaleGestureDetector(
            this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    imageScale = (imageScale * detector.scaleFactor)
                        .coerceIn(1f, 4f)
                    applyImageTransform()
                    return true
                }
            }
        )
        var downX = 0f
        var downY = 0f
        var lastX = 0f
        var lastY = 0f
        var moved = false
        imageView.setOnTouchListener { view, event ->
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x; downY = event.y
                    lastX = event.x; lastY = event.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (imageScale > 1f && event.pointerCount == 1) {
                        imageTx += event.x - lastX
                        imageTy += event.y - lastY
                        applyImageTransform()
                    }
                    if (kotlin.math.abs(event.x - downX) > dp(12) ||
                        kotlin.math.abs(event.y - downY) > dp(12)
                    ) moved = true
                    lastX = event.x; lastY = event.y
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && imageScale <= 1f) {
                        val x = event.x / view.width
                        when {
                            x < 0.33 -> imagePrev()
                            x > 0.67 -> imageNext()
                            else -> toggleChrome()
                        }
                    }
                }
            }
            true
        }
        root.addView(imageView)
        buildBottomBar({ imagePrev() }, { imageNext() })
        updatePageLabel()
    }

    private fun applyImageTransform() {
        imageView.scaleX = imageScale
        imageView.scaleY = imageScale
        imageView.translationX = imageTx
        imageView.translationY = imageTy
    }

    private fun imagePageCount(): Int =
        pdfRenderer?.pageCount ?: imageEntries.size

    private fun imageNext() {
        if (imagePage < imagePageCount() - 1) {
            imagePage++
            renderImagePage()
        }
    }

    private fun imagePrev() {
        if (imagePage > 0) {
            imagePage--
            renderImagePage()
        }
    }

    private fun renderImagePage() {
        imageScale = 1f
        imageTx = 0f
        imageTy = 0f
        applyImageTransform()
        val bitmap: Bitmap? = when {
            pdfRenderer != null -> {
                val renderer = pdfRenderer!!
                if (imagePage !in 0 until renderer.pageCount) null
                else {
                    val pdfPage = renderer.openPage(imagePage)
                    val width = maxOf(720, resources.displayMetrics.widthPixels)
                    val height = (width.toFloat() * pdfPage.height / pdfPage.width)
                        .toInt().coerceIn(1, 4096)
                    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    pdfPage.render(
                        bmp, null, null,
                        PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                    )
                    pdfPage.close()
                    bmp
                }
            }
            imageZip != null && imagePage in imageEntries.indices -> {
                val entry = imageZip!!.getEntry(imageEntries[imagePage])
                val bytes = entry?.let {
                    try {
                        imageZip!!.getInputStream(it).use { s -> s.readBytes() }
                    } catch (e: Exception) {
                        null
                    }
                }
                bytes?.let { decodeDownsampled(it) }
            }
            else -> null
        }
        if (bitmap != null) imageView.setImageBitmap(bitmap)
        updatePageLabel()
        savePosition()
    }

    private fun decodeDownsampled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        val target = maxOf(720, resources.displayMetrics.widthPixels * 2)
        while (bounds.outWidth / (sample * 2) >= target) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    // ---- Position memory ---------------------------------------

    private fun positionsStore(): Prefs.Store =
        Prefs.named(this, "reader_positions")

    private fun positionsJson(): JSONObject {
        val raw = positionsStore().getString("json", null)
        return try {
            if (raw.isNullOrEmpty()) JSONObject() else JSONObject(raw)
        } catch (e: Exception) {
            JSONObject()
        }
    }

    private fun savePosition() {
        val file = bookFile ?: return
        val json = positionsJson()
        val entry = JSONObject()
        val title = book?.title ?: imageTitle
        if (book != null) {
            entry.put("doc", docIndex)
            entry.put(
                "fraction",
                if (pages <= 1) 0.0 else page.toDouble() / (pages - 1)
            )
        } else {
            entry.put("doc", imagePage)
            entry.put("fraction", 0.0)
        }
        entry.put("title", title)
        entry.put("updated", System.currentTimeMillis())
        json.put("$mode|${file.absolutePath}", entry)
        positionsStore().edit().putString("json", json.toString()).apply()
    }

    private fun loadPosition(file: File): Pair<Int, Double>? {
        val entry = positionsJson().optJSONObject("$mode|${file.absolutePath}")
            ?: return null
        return entry.optInt("doc", 0) to entry.optDouble("fraction", 0.0)
    }

    private fun recentBooks(): List<Pair<File, String>> {
        val json = positionsJson()
        val out = mutableListOf<Triple<File, String, Long>>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!key.startsWith("$mode|")) continue
            val file = File(key.removePrefix("$mode|"))
            if (!file.isFile) continue
            val entry = json.optJSONObject(key) ?: continue
            out.add(
                Triple(
                    file,
                    entry.optString("title", file.name),
                    entry.optLong("updated", 0)
                )
            )
        }
        return out.sortedByDescending { it.third }
            .take(10)
            .map { it.first to it.second }
    }

    companion object {
        private const val REQUEST_PICK = 4101
        private const val REQUEST_FONT = 4102
    }
}

/** The e-book reader: EPUB and the various e-book files
 *  (item 223), separate from the Aozora reader. */
class EbookReaderActivity : ReaderActivityBase() {
    override val mode = "ebook"
    override val modeTitle = "電子書籍リーダー"
    override val shelfFolderName = "電子書籍"
    override val extensions = EbookFormats.EXTENSIONS
    override fun openBook(file: File): EbookFormats.Opened =
        EbookFormats.open(file)
}

/** The Aozora Bunko reader: Aozora-format text, alone or
 *  bundled with its illustrations in a zip — the images
 *  appear at the places the text refers to them
 *  (items 220, 224). */
class AozoraReaderActivity : ReaderActivityBase() {
    override val mode = "aozora"
    override val modeTitle = "青空文庫リーダー"
    override val shelfFolderName = "青空文庫"
    override val extensions = listOf("txt", "text", "zip")
    override fun openBook(file: File): EbookFormats.Opened {
        return try {
            when (file.extension.lowercase()) {
                "zip" -> {
                    val zip = ZipFile(file)
                    val names = zip.entries().asSequence()
                        .filter { !it.isDirectory }
                        .map { it.name }
                        .toList()
                    val txtName = names.firstOrNull {
                        it.substringAfterLast('.').lowercase() in
                            setOf("txt", "text")
                    }
                    if (txtName == null) {
                        zip.close()
                        return EbookFormats.Opened.Failed(
                            "青空文庫形式のテキストが入っていません。"
                        )
                    }
                    val entry = zip.getEntry(txtName)
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    val result = AozoraConvert.convert(
                        Encodings.decode(bytes).text
                    )
                    EbookFormats.Opened.Web(
                        EbookFormats.SingleDocBook(
                            result.title.ifEmpty { file.nameWithoutExtension },
                            result.author,
                            result.html,
                            toc = result.toc,
                            defaultVertical = true,
                            zip = zip
                        )
                    )
                }
                else -> {
                    val result = AozoraConvert.convert(
                        Encodings.decode(file.readBytes()).text
                    )
                    EbookFormats.Opened.Web(
                        EbookFormats.SingleDocBook(
                            result.title.ifEmpty { file.nameWithoutExtension },
                            result.author,
                            result.html,
                            toc = result.toc,
                            defaultVertical = true
                        )
                    )
                }
            }
        } catch (e: Exception) {
            EbookFormats.Opened.Failed("開けませんでした: ${e.message}")
        }
    }
}
