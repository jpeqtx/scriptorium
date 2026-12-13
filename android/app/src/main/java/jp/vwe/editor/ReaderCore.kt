package jp.vwe.editor

import android.content.Context
import java.io.File

/**
 * Shared internals of the two readers (spec items 216,
 * 218-224): the Aozora Bunko reader and the e-book reader
 * are separate modes, but the typesetting surface, the
 * settings form and the page-turning behaviour are one.
 *
 * Rendering is a WebView with Chromium's typesetting
 * (writing-mode: vertical-rl, ruby, vert glyphs from the
 * font), paginated with CSS multi-column and instant
 * page jumps — no animation, for e-paper. The survey
 * behind this choice is reader-survey-2026-12-14.md:
 * foliate-js / Bibi / Readium all paginate this way; the
 * paginator here is written for SCRIPTORIUM so that user
 * fonts, bold, letter/line spacing and chapter-title
 * handling stay under the reader's control, and book
 * JavaScript never runs.
 */

class TocEntry(val label: String, val doc: Int, val fragment: String?)

/** One opened book, whatever file it came from. Documents
 *  are spine items (EPUB) or converted chapters; resources
 *  are the images and stylesheets the documents refer to,
 *  served from inside the archive so an image appears at
 *  the place the text refers to it (item 224). */
interface ReaderBook {
    val title: String
    val author: String
    val toc: List<TocEntry>
    val docCount: Int
    /** Fixed-layout EPUB: one spine item is one page,
     *  scaled to fit; reader settings do not override it. */
    val fixedLayout: Boolean
    /** The book's own direction, used when the reader's
     *  orientation setting is 自動. */
    val defaultVertical: Boolean
    /** Virtual path of a document, for the base URL that
     *  relative references resolve against. */
    fun docPath(index: Int): String
    fun docHtml(index: Int): String
    /** Bytes and MIME type for a virtual path under the
     *  book root, or null. */
    fun resource(path: String): Pair<ByteArray, String>?
    fun close()
}

class ReaderSettings private constructor(private val store: Prefs.Store) {

    /** auto | vertical | horizontal */
    var orientation: String
        get() = store.getString("orientation", "auto") ?: "auto"
        set(v) = store.edit().putString("orientation", v).apply()

    /** BundledFonts spec, or "file:<name>" for an imported
     *  font in the Fonts folder. */
    var fontSpec: String
        get() = store.getString("font", "bundled-serif") ?: "bundled-serif"
        set(v) = store.edit().putString("font", v).apply()

    var textSizeSp: Float
        get() = store.getFloat("size", 19f)
        set(v) = store.edit().putFloat("size", v).apply()

    /** Extra letter spacing, in em. */
    var letterSpacingEm: Float
        get() = store.getFloat("letter", 0.02f)
        set(v) = store.edit().putFloat("letter", v).apply()

    var lineHeight: Float
        get() = store.getFloat("line", 1.9f)
        set(v) = store.edit().putFloat("line", v).apply()

    var marginDp: Int
        get() = store.getInt("margin", 24)
        set(v) = store.edit().putInt("margin", v).apply()

    /** Ruby size as a percentage of the parent text. */
    var rubyPercent: Int
        get() = store.getInt("ruby", 50)
        set(v) = store.edit().putInt("ruby", v).apply()

    var bold: Boolean
        get() = store.getBoolean("bold", false)
        set(v) = store.edit().putBoolean("bold", v).apply()

    /** Start h1 chapters on a fresh page. */
    var chapterBreak: Boolean
        get() = store.getBoolean("chapter_break", true)
        set(v) = store.edit().putBoolean("chapter_break", v).apply()

    companion object {
        fun forMode(context: Context, mode: String): ReaderSettings =
            ReaderSettings(Prefs.named(context, "reader_$mode"))
    }
}

object ReaderFonts {

    /** Imported font files in the container Fonts folder —
     *  the same folder the editor's imported fonts live in,
     *  so one folder copy moves them with everything else. */
    fun imported(context: Context): List<File> {
        val dir = File(Storage.docsDir(context), Storage.FOLDER_FONTS)
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in setOf("ttf", "otf", "ttc") }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()
    }

    fun labelOf(spec: String): String {
        if (spec.startsWith("file:")) return spec.removePrefix("file:")
        return BundledFonts.entry(spec)?.label ?: spec
    }

    /** Bytes of the chosen font, or null. Served to the
     *  WebView through shouldInterceptRequest: the WebView
     *  does not inherit natively registered fonts, so the
     *  file itself is referenced from @font-face. */
    fun bytesOf(context: Context, spec: String): ByteArray? = try {
        if (spec.startsWith("file:")) {
            val f = File(
                File(Storage.docsDir(context), Storage.FOLDER_FONTS),
                spec.removePrefix("file:")
            )
            if (f.isFile) f.readBytes() else null
        } else {
            val asset = BundledFonts.entry(spec)?.asset ?: return null
            context.assets.open(asset).use { it.readBytes() }
        }
    } catch (e: Exception) {
        null
    }

    fun mimeOf(spec: String): String =
        if (spec.endsWith(".otf", ignoreCase = true) ||
            BundledFonts.entry(spec)?.asset?.endsWith(".otf") == true
        ) "font/otf" else "font/ttf"
}

object ReaderCss {

    /**
     * The injected stylesheet. The reader's settings win
     * over the book's own CSS for the things the reader
     * promises to control — font, size, spacing, bold,
     * ruby size, figure fit, chapter titles — because
     * those are exactly the gaps YNGMT found in Kinoppy
     * (item 216). Everything else of the book's styling
     * stands.
     */
    fun css(settings: ReaderSettings, vertical: Boolean): String {
        val writingMode = if (vertical) "vertical-rl" else "horizontal-tb"
        val weight = if (settings.bold) 700 else 400
        val chapterBreak = if (settings.chapterBreak)
            "break-before: column; -webkit-column-break-before: always;" else ""
        return """
@font-face {
  font-family: 'SReaderFont';
  src: url('https://scriptorium.local/font/main');
  font-weight: 100 900;
}
@font-face {
  font-family: 'SReaderFallback';
  src: url('https://scriptorium.local/font/fallback');
  font-weight: 100 900;
}
html {
  writing-mode: $writingMode !important;
  -webkit-writing-mode: $writingMode !important;
  margin: 0 !important; padding: 0 !important;
  height: 100% !important;
  background: #ffffff;
  overflow: hidden !important;
}
body {
  margin: 0 !important;
  height: 100% !important;
  box-sizing: border-box;
  background: #ffffff;
  color: #000000;
  font-family: 'SReaderFont', 'SReaderFallback', serif !important;
  font-size: ${settings.textSizeSp}px !important;
  font-weight: $weight;
  line-height: ${settings.lineHeight} !important;
  letter-spacing: ${settings.letterSpacingEm}em;
  line-break: strict;
  word-break: normal;
  text-align: justify;
  font-synthesis-style: none;
  -webkit-text-size-adjust: 100%;
}
body * {
  font-family: 'SReaderFont', 'SReaderFallback', serif !important;
}
p {
  margin: 0;
  text-indent: 1em;
}
p.no-indent, li p, blockquote p, td p, th p { text-indent: 0; }
rt {
  font-size: ${settings.rubyPercent}% !important;
  letter-spacing: 0;
}
ruby { ruby-position: over; }
h1, h2, h3, h4, h5, h6 {
  font-weight: 700 !important;
  line-height: 1.5 !important;
  text-indent: 0;
  text-align: start;
  break-inside: avoid;
  break-after: avoid;
}
h1 { font-size: 1.5em !important; $chapterBreak }
h2 { font-size: 1.3em !important; }
h3 { font-size: 1.15em !important; }
img, svg, video {
  max-inline-size: 100%;
  max-block-size: 100%;
  object-fit: contain;
}
figure {
  margin: 0.5em 0;
  text-align: center;
  break-inside: avoid;
}
figcaption {
  font-size: 0.85em;
  text-indent: 0;
  text-align: center;
}
a { color: #000000; text-decoration: underline; }
.sreader-bouten { text-emphasis: filled sesame; -webkit-text-emphasis: filled sesame; }
.sreader-bouten-open { text-emphasis: open sesame; -webkit-text-emphasis: open sesame; }
.sreader-tcy { text-combine-upright: all; -webkit-text-combine: horizontal; }
.sreader-pagebreak { break-before: column; -webkit-column-break-before: always; }
.sreader-jisage { }
.sreader-chitsuki { text-align: end; }
.sreader-center { text-align: center; text-indent: 0; }
.sreader-small { font-size: 0.85em; }
.sreader-large { font-size: 1.2em; }
.sreader-gaiji { }
""".trimIndent()
    }

    /**
     * The paginator. Multi-column layout with one column
     * per page; turning a page is an instant transform
     * jump, never a scroll animation (e-paper). The sign
     * of the overflow is measured after layout, because
     * vertical-rl content overflows to the left and
     * Chromium's scrollLeft goes negative there — a
     * left-to-right assumption breaks page turning.
     */
    fun script(marginPx: Int): String = """
(function() {
  var M = $marginPx;
  var page = 0, pages = 1, sign = -1, W = 0, H = 0;
  function layout() {
    W = window.innerWidth; H = window.innerHeight;
    var vertical = getComputedStyle(document.documentElement)
      .writingMode.indexOf('vertical') === 0;
    var inlineSize = vertical ? H : W;
    var b = document.body;
    b.style.columnWidth = Math.max(50, inlineSize - 2 * M) + 'px';
    b.style.columnGap = (2 * M) + 'px';
    b.style.padding = M + 'px';
    b.style.transform = 'none';
    // Force layout, then measure which side overflows.
    var rect = b.getBoundingClientRect();
    sign = rect.left < -2 ? 1 : -1;
    var total = document.documentElement.scrollWidth;
    pages = Math.max(1, Math.round(total / W));
    if (page > pages - 1) page = pages - 1;
    if (page < 0) page = 0;
    apply();
    if (window.SReaderBridge) SReaderBridge.onLayout(pages, page);
  }
  function apply() {
    document.body.style.transform =
      'translateX(' + (sign * page * W) + 'px)';
  }
  function goto(n) {
    page = Math.max(0, Math.min(pages - 1, n));
    apply();
    if (window.SReaderBridge) SReaderBridge.onPage(page, pages);
    return page;
  }
  window.SReader = {
    layout: layout,
    goto: goto,
    next: function() { return goto(page + 1); },
    prev: function() { return goto(page - 1); },
    page: function() { return page; },
    pages: function() { return pages; },
    fraction: function() {
      return pages <= 1 ? 0 : page / (pages - 1);
    },
    gotoFraction: function(f) {
      return goto(Math.round(f * (pages - 1)));
    },
    gotoId: function(id) {
      var el = document.getElementById(id) ||
        document.querySelector('[name="' + id + '"]');
      if (!el) return goto(page);
      document.body.style.transform = 'none';
      var rect = el.getBoundingClientRect();
      var pos = sign > 0 ? -rect.left : rect.left;
      return goto(Math.round(pos / W));
    }
  };
  document.addEventListener('click', function(ev) {
    var a = ev.target.closest ? ev.target.closest('a') : null;
    if (a && a.getAttribute('href')) {
      ev.preventDefault();
      if (window.SReaderBridge)
        SReaderBridge.onLink(a.getAttribute('href'));
      return;
    }
    var img = ev.target.closest ? ev.target.closest('img') : null;
    if (img && img.getAttribute('src')) {
      ev.preventDefault();
      if (window.SReaderBridge)
        SReaderBridge.onImage(img.src);
      return;
    }
    var x = ev.clientX / window.innerWidth;
    var zone = x < 0.33 ? 'left' : (x > 0.67 ? 'right' : 'center');
    if (window.SReaderBridge) SReaderBridge.onTap(zone);
  }, true);
  window.addEventListener('resize', layout);
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', layout);
  } else {
    layout();
  }
  // Images arriving late change the column flow; lay out
  // again once everything is in, keeping the page.
  window.addEventListener('load', layout);
})();
""".trimIndent()

    /** Insert the reader stylesheet and paginator into a
     *  document, and remove the book's own scripts: book
     *  JavaScript never runs in the reader. */
    fun inject(html: String, settings: ReaderSettings, vertical: Boolean, marginPx: Int): String {
        var out = html.replace(
            Regex("(?is)<script\\b[^>]*>.*?</script>"), ""
        ).replace(
            Regex("(?is)<script\\b[^>]*/>"), ""
        )
        val head = "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
            "<meta http-equiv=\"Content-Security-Policy\" content=\"" +
            "default-src https://scriptorium.local data:; " +
            "script-src 'unsafe-inline'; style-src https://scriptorium.local 'unsafe-inline'; " +
            "img-src https://scriptorium.local data:; font-src https://scriptorium.local; " +
            "media-src https://scriptorium.local data:\">" +
            "<style>" + css(settings, vertical) + "</style>" +
            "<script>" + script(marginPx) + "</script>"
        val headEnd = out.indexOf("</head>", ignoreCase = true)
        out = if (headEnd >= 0) {
            out.substring(0, headEnd) + head + out.substring(headEnd)
        } else {
            val bodyStart = Regex("(?is)<body\\b[^>]*>").find(out)
            if (bodyStart != null) {
                out.substring(0, bodyStart.range.last + 1) + head +
                    out.substring(bodyStart.range.last + 1)
            } else {
                "<html><head>$head</head><body>$out</body></html>"
            }
        }
        return out
    }

    fun escapeHtml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    fun mimeFor(path: String): String =
        when (path.substringAfterLast('.', "").lowercase()) {
            "html", "htm", "xhtml" -> "text/html"
            "css" -> "text/css"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "mp3" -> "audio/mpeg"
            "mp4" -> "video/mp4"
            "txt" -> "text/plain"
            else -> "application/octet-stream"
        }
}
