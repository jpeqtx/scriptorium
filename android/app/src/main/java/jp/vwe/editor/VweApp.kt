package jp.vwe.editor

import android.app.Application
import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/** Appends a stack trace to the internal logs folder as
 *  crash-log.txt (internal storage: a log is not a manuscript).
 *  Appending, not overwriting: the previous crash is evidence
 *  for the next diagnosis and used to be destroyed by the
 *  crash that followed it (audit 2026-11-28). The file is
 *  trimmed back to its newest entries past ~256 KB. */
fun recordCrash(context: Context, error: Throwable) {
    try {
        val sw = StringWriter()
        error.printStackTrace(PrintWriter(sw))
        // The app's own date format, not Date.toString()'s
        // English one: this was the only log in the app
        // headed in English (audit 2026-11-29).
        val stamp = java.text.SimpleDateFormat(
            "yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT
        ).format(java.util.Date())
        val header = "VWE crash $stamp\n"
        val f = File(Storage.logsDir(context), "crash-log.txt")
        f.appendText(header + sw.toString() + "\n", Charsets.UTF_8)
        if (f.length() > 256 * 1024) {
            val text = f.readText(Charsets.UTF_8)
            val marker = text.indexOf("VWE crash ", text.length / 2)
            if (marker > 0) f.writeText(text.substring(marker), Charsets.UTF_8)
        }
    } catch (e: Exception) {
        // Never let the recorder itself break anything.
    }
}

/** Installs a crash recorder: the stack trace is kept in the
 *  internal logs folder as crash-log.txt (mirrored to the
 *  container's Logs folder as a TXT file, item 143). */
class VweApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            recordCrash(this, error)
            previous?.uncaughtException(thread, error)
        }
    }
}
