package jp.vwe.editor

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * E-Ink refresh abstraction (spec item B11).
 *
 * The app is built for e-paper: no animation, page-based
 * redraws, white on black text. What a plain Android app cannot
 * do is command the panel's waveform directly (that needs each
 * vendor's private SDK), so this layer owns the portable parts
 * of the policy in one place:
 *
 *  - a partial-redraw counter: page turns are partial refreshes,
 *    and every Nth one escalates to a full refresh so ghosting
 *    does not accumulate;
 *  - the full refresh itself: a black→white full-screen flash,
 *    which makes e-paper panels run their full clearing
 *    waveform on the devices this app targets;
 *  - one settings home (the display dialog) and one call site
 *    shape, so a future vendor hook (Bigme / BOOX specific)
 *    slots in behind [forceFullRefresh] without touching the
 *    editor.
 *
 * On non-e-paper devices the optimisation can be switched off
 * in the display settings; the flash then never happens.
 */
object EInk {

    private const val PREFS = "vwe_prefs"
    private const val KEY_ENABLED = "eink_enabled"
    private const val KEY_FULL_EVERY = "eink_full_every"
    const val DEFAULT_FULL_EVERY = 12

    private var partialCount = 0

    fun isEnabled(context: Context): Boolean =
        Prefs.get(context)
            .getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        Prefs.get(context)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (!enabled) partialCount = 0
    }

    fun fullEvery(context: Context): Int =
        Prefs.get(context)
            .getInt(KEY_FULL_EVERY, DEFAULT_FULL_EVERY).coerceIn(3, 100)

    fun setFullEvery(context: Context, n: Int) {
        Prefs.get(context)
            .edit().putInt(KEY_FULL_EVERY, n.coerceIn(3, 100)).apply()
    }

    /** Called on every page turn (a partial refresh). Every Nth
     *  call escalates to a full refresh. */
    fun notePageTurn(activity: Activity) {
        if (!isEnabled(activity)) return
        partialCount++
        if (partialCount >= fullEvery(activity)) {
            partialCount = 0
            forceFullRefresh(activity)
        }
    }

    /** Run a full refresh now: flash the whole window black,
     *  then white, then restore. Two frames, no animation. */
    fun forceFullRefresh(activity: Activity) {
        if (!isEnabled(activity)) return
        val decor = activity.window.decorView as? ViewGroup ?: return
        val overlay = FrameLayout(activity).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isClickable = true
        }
        decor.addView(overlay)
        overlay.postDelayed({
            overlay.setBackgroundColor(Color.WHITE)
            overlay.postDelayed({
                (overlay.parent as? ViewGroup)?.removeView(overlay)
            }, 40)
        }, 40)
    }

    /** Activities call this so screen changes never animate. */
    fun noTransition(activity: Activity) {
        activity.overridePendingTransition(0, 0)
    }

    /** A plain full-invalidate for callers that redraw in place. */
    fun refreshView(view: View) {
        view.invalidate()
    }
}
