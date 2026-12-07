package jp.vwe.editor

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.os.Build
import java.io.File

/** The fonts bundled in the APK, and the rules that
 *  govern them (items 169 and 171, YNGMT 2026-11-30).
 *
 *  The set, decided by YNGMT: the standard serif is Zen
 *  Old Mincho and the standard gothic is Zen Kaku Gothic
 *  New; Hina Mincho is the second mincho; then Zen Maru
 *  Gothic (round gothic), Zen Kurenaido (handwriting),
 *  Klee One (textbook style) and Yuji Syuku (brush
 *  kaisho). The bundled Noto Serif / Noto Sans CJK stay
 *  as selectable faces and as the item-169 fallback:
 *  they are the coverage guarantee (JIS Levels 1-4 and
 *  extensions) behind every other face, all of which
 *  cover JIS Levels 1 and 2 completely (measured on the
 *  real files, 2026-11-30).
 *
 *  Item 169: a character the chosen font lacks is drawn
 *  from the bundled Noto of the same class — serif for
 *  mincho, brush, textbook and handwriting faces, gothic
 *  for gothic faces. Tofu prevention only; glyph styles
 *  are never unified. Custom-drawn surfaces (the
 *  vertical editor, the poem view) switch paints per
 *  character; system widgets get a typeface whose
 *  fallback chain names the bundled Noto (see
 *  [withBundledFallback]). */
internal object BundledFonts {

    /** Which Noto a font falls back to (item 169). */
    enum class Family { SERIF, SANS }

    class Entry(
        val spec: String,
        val asset: String,
        val label: String,
        val family: Family
    )

    const val NOTO_SERIF_ASSET = "fonts/NotoSerifCJKjp-Regular.otf"
    const val NOTO_SANS_ASSET = "fonts/NotoSansCJKjp-Regular.otf"
    const val HACK_ASSET = "fonts/Hack-Regular.ttf"

    val ENTRIES: List<Entry> = listOf(
        Entry("bundled-serif", "fonts/ZenOldMincho-Regular.ttf",
            "明朝（Zen Old Mincho）", Family.SERIF),
        Entry("bundled-hina", "fonts/HinaMincho-Regular.ttf",
            "明朝（Hina Mincho）", Family.SERIF),
        Entry("bundled-noto-serif", NOTO_SERIF_ASSET,
            "明朝（Noto Serif CJK）", Family.SERIF),
        Entry("bundled-sans", "fonts/ZenKakuGothicNew-Regular.ttf",
            "ゴシック（Zen Kaku Gothic New）", Family.SANS),
        Entry("bundled-maru", "fonts/ZenMaruGothic-Regular.ttf",
            "丸ゴシック（Zen Maru Gothic）", Family.SANS),
        Entry("bundled-noto-sans", NOTO_SANS_ASSET,
            "ゴシック（Noto Sans CJK）", Family.SANS),
        Entry("bundled-kurenaido", "fonts/ZenKurenaido-Regular.ttf",
            "手書き（Zen Kurenaido）", Family.SERIF),
        Entry("bundled-klee", "fonts/KleeOne-Regular.ttf",
            "教科書体（Klee One）", Family.SERIF),
        Entry("bundled-yuji", "fonts/YujiSyuku-Regular.ttf",
            "毛筆楷書（Yuji Syuku）", Family.SERIF)
    )

    private val bySpec: Map<String, Entry> = ENTRIES.associateBy { it.spec }

    fun entry(spec: String): Entry? = bySpec[spec]

    fun isBundledSpec(spec: String): Boolean = bySpec.containsKey(spec)

    private val typefaceCache = HashMap<String, Typeface>()

    /** The typeface for a bundled spec, or null when the
     *  spec is not a bundled one. The editor's old kind
     *  "serif" names the standard bundled serif and
     *  resolves to it. A load failure returns null so the
     *  caller can fall back visibly instead of silently
     *  rendering the platform gothic (item 159). */
    fun typeface(ctx: Context, spec: String): Typeface? {
        val e: Entry = bySpec[spec]
            ?: bySpec["bundled-serif"]?.takeIf { spec == "serif" }
            ?: return null
        typefaceCache[e.spec]?.let { return it }
        val tf = try {
            Typeface.createFromAsset(ctx.assets, e.asset)
        } catch (t: Throwable) {
            return null
        }
        typefaceCache[e.spec] = tf
        return tf
    }

    /** The item-169 fallback face for a class: the
     *  bundled Noto serif, or the bundled Noto gothic. */
    fun fallbackTypeface(ctx: Context, family: Family): Typeface {
        val asset = if (family == Family.SANS) NOTO_SANS_ASSET else NOTO_SERIF_ASSET
        val key = "fallback:$asset"
        typefaceCache[key]?.let { return it }
        val tf = try {
            Typeface.createFromAsset(ctx.assets, asset)
        } catch (t: Throwable) {
            if (family == Family.SANS) Typeface.SANS_SERIF else Typeface.SERIF
        }
        typefaceCache[key] = tf
        return tf
    }

    /** The fallback class of a manuscript font kind. */
    fun familyOfEditorKind(kind: String?): Family = when (kind) {
        "bundled-sans", "bundled-noto-sans", "bundled-maru",
        "sans", "mono" -> Family.SANS
        else -> Family.SERIF
    }

    /** The fallback class of a poem font spec. */
    fun familyOfPoemSpec(spec: String): Family {
        entry(spec)?.let { return it.family }
        return if (spec == "sans" || spec == "mono") Family.SANS else Family.SERIF
    }

    /** A typeface for a system widget whose per-character
     *  fallback chain names the bundled Noto face of the
     *  given class (item 169), so a glyph the chosen font
     *  lacks is drawn from the bundled Noto before the
     *  device chain is consulted. The base must be a real
     *  font file, given as [baseAsset] or [baseFile];
     *  without one the base is returned unchanged (a
     *  generic family already rides the device chain,
     *  which carries a CJK face on the target devices). */
    fun withBundledFallback(
        ctx: Context, base: Typeface,
        baseAsset: String?, baseFile: File?, family: Family
    ): Typeface {
        if (Build.VERSION.SDK_INT < 29) return base
        return try {
            val baseFont = when {
                baseAsset != null -> Font.Builder(ctx.assets, baseAsset).build()
                baseFile != null -> Font.Builder(baseFile).build()
                else -> return base
            }
            val fallbackAsset =
                if (family == Family.SANS) NOTO_SANS_ASSET else NOTO_SERIF_ASSET
            val fallbackFont = Font.Builder(ctx.assets, fallbackAsset).build()
            Typeface.CustomFallbackBuilder(FontFamily.Builder(baseFont).build())
                .addCustomFallback(FontFamily.Builder(fallbackFont).build())
                .setStyle(FontStyle(FontStyle.FONT_WEIGHT_NORMAL, FontStyle.FONT_SLANT_UPRIGHT))
                .build()
        } catch (t: Throwable) {
            base
        }
    }

    /** The terminal screens' typeface (YNGMT
     *  2026-11-29): Hack for Latin and digits, with the
     *  bundled Noto gothic behind it for the Japanese
     *  those screens also exchange. */
    fun terminalTypeface(ctx: Context): Typeface {
        typefaceCache["terminal"]?.let { return it }
        val hack = try {
            Typeface.createFromAsset(ctx.assets, HACK_ASSET)
        } catch (t: Throwable) {
            null
        }
        val tf = if (hack != null) {
            withBundledFallback(ctx, hack, HACK_ASSET, null, Family.SANS)
        } else {
            Typeface.MONOSPACE
        }
        typefaceCache["terminal"] = tf
        return tf
    }
}
