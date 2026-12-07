package jp.vwe.editor

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** File locations and the session state (§22 of the spec). */
object Storage {
    /** The home of every user file (decided from the start,
     *  item 205): the SCRIPTORIUM folder in the public
     *  Documents folder, so a device move is one folder copy.
     *  Until all-files access is granted, the app-specific
     *  folder of the same name stands in; the first call after
     *  the grant moves its contents into Documents (never
     *  overwriting a file already there). The folder carried
     *  the app's former name "vwe" until item 203 renamed it
     *  to SCRIPTORIUM, moving the old folder's contents over
     *  on first use. */
    fun docsDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val appDir = File(base, "SCRIPTORIUM")
        val old = File(base, "vwe")
        if (old.isDirectory) moveTree(old, appDir)
        if (documentsHomeGranted()) {
            val home = documentsHomeDir()
            if (appDir.isDirectory) moveTree(appDir, home)
            if (!home.exists()) home.mkdirs()
            return home
        }
        if (!appDir.exists()) appDir.mkdirs()
        return appDir
    }

    /** The SCRIPTORIUM folder in the public Documents folder. */
    fun documentsHomeDir(): File = File(
        Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_DOCUMENTS
        ),
        FOLDER_ROOT
    )

    /** True when the user has granted all-files access, so
     *  the Documents home can be read and written as plain
     *  files. */
    fun documentsHomeGranted(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        return try {
            Environment.isExternalStorageManager()
        } catch (e: Exception) {
            false
        }
    }

    /** Move a folder tree (item 203): a same-volume rename
     *  takes everything at once; where that is refused, copy
     *  file by file. A file already at the destination is
     *  never overwritten — its old copy stays behind in the
     *  old folder for the user to inspect. Idempotent: it
     *  runs on every docsDir call until the old folder is
     *  gone. */
    private fun moveTree(from: File, to: File) {
        if (from.renameTo(to)) return
        to.mkdirs()
        val children = from.listFiles() ?: return
        for (child in children) {
            val target = File(to, child.name)
            if (child.isDirectory) {
                moveTree(child, target)
            } else if (!target.exists()) {
                try {
                    child.copyTo(target)
                    child.delete()
                } catch (e: Exception) {
                }
            }
        }
        if (from.listFiles()?.isEmpty() == true) from.delete()
    }

    private fun stateFile(context: Context) = File(context.filesDir, "vwe-state.json")

    /** App-internal logs live in internal storage, NOT in the
     *  documents folder: a log is not a manuscript and must never be
     *  listed, counted, or opened as one (the 0.3.10 fallback opened
     *  ime-log.txt as a manuscript because it shared the folder). */
    fun logsDir(context: Context): File {
        val dir = File(context.filesDir, "logs")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** One-time move of the pre-0.3.12 logs out of the documents
     *  folder; the old files are removed so nothing in the documents
     *  folder is anything but the writer's own files. */
    fun migrateLogs(context: Context) {
        try {
            val docs = docsDir(context)
            for (name in listOf("crash-log.txt", "ime-log.txt")) {
                val old = File(docs, name)
                if (old.exists()) {
                    val target = File(logsDir(context), name)
                    if (!target.exists()) {
                        try { old.copyTo(target, overwrite = false) } catch (e: Exception) { }
                    }
                    old.delete()
                }
            }
        } catch (e: Exception) {
            // Log housekeeping must never break startup.
        }
    }

    // ---- One-generation backup of a manuscript's bytes -------------
    // Kept in internal storage, keyed by the manuscript's identity.
    // If the manuscript itself later reads back broken or missing,
    // the last known-good bytes are still here.

    /** Collision-resistant digest for backup file names: the old
     *  32-bit hashCode let two different manuscripts share one
     *  backup file (audit 2026-11-28). */
    private fun backupHash(key: String): String = try {
        val d = java.security.MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
        d.joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        Integer.toHexString(key.hashCode())
    }

    private fun backupFile(context: Context, key: String): File {
        val dir = File(context.filesDir, "backups")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, backupHash(key) + ".bak")
    }

    private fun backupName(key: String): String =
        "backup-" + backupHash(key).take(40) + ".bak"

    fun saveBackup(context: Context, key: String, bytes: ByteArray) {
        try {
            writeStateBytes(context, backupName(key), bytes)
        } catch (e: Exception) {
            // A backup is a safety net; losing it must not break saving.
        }
    }

    fun readBackup(context: Context, key: String): ByteArray? =
        stateBytesMigrating(context, backupName(key), backupFile(context, key))

    data class AppState(
        var currentFile: String? = null,
        var currentUri: String? = null,
        var vertical: Boolean = true,
        val positions: MutableMap<String, Int> = mutableMapOf(),
        /** Writing direction per manuscript (key = file name or Uri
         *  string). A manuscript's direction is its own property;
         *  a manuscript with no entry is vertical — the app's
         *  default and its reason to exist. */
        val orientations: MutableMap<String, Boolean> = mutableMapOf(),
        /** Manuscripts in scenario mode (same keys as orientations). */
        val scenario: MutableSet<String> = mutableSetOf(),
        /** Uri strings of the Fix documents this app created, keyed
         *  by manuscript name (item 156): on the user's phone a
         *  created document can never be found by name again, so
         *  the deliberate-save path writes through the recorded
         *  Uri instead of searching for it. */
        val savedUris: MutableMap<String, String> = mutableMapOf(),
        /** Last known character counts per manuscript (same keys
         *  as positions), recorded by the editor whenever it saves,
         *  so Home and the file list can show a count without
         *  reading whole manuscripts (item 156). */
        val charCounts: MutableMap<String, Int> = mutableMapOf()
    )

    fun loadState(context: Context): AppState {
        val bytes = stateBytesMigrating(context, "vwe-state.json", stateFile(context))
            ?: return AppState()
        return try {
            val o = JSONObject(bytes.toString(Charsets.UTF_8))
            val pos = mutableMapOf<String, Int>()
            val po = o.optJSONObject("positions")
            if (po != null) {
                val keys = po.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    pos[k] = po.optInt(k, 0)
                }
            }
            val ori = mutableMapOf<String, Boolean>()
            val oo = o.optJSONObject("orientations")
            if (oo != null) {
                val keys = oo.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    ori[k] = oo.optBoolean(k, true)
                }
            }
            val sce = mutableSetOf<String>()
            val so = o.optJSONArray("scenario")
            if (so != null) {
                for (i in 0 until so.length()) sce.add(so.optString(i))
            }
            val saved = mutableMapOf<String, String>()
            val so2 = o.optJSONObject("savedUris")
            if (so2 != null) {
                val keys = so2.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    saved[k] = so2.optString(k)
                }
            }
            val counts = mutableMapOf<String, Int>()
            val co = o.optJSONObject("charCounts")
            if (co != null) {
                val keys = co.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    counts[k] = co.optInt(k, 0)
                }
            }
            AppState(
                currentFile = if (o.isNull("currentFile")) null else o.optString("currentFile"),
                currentUri = if (o.isNull("currentUri")) null else o.optString("currentUri"),
                vertical = o.optBoolean("vertical", true),
                positions = pos,
                orientations = ori,
                scenario = sce,
                savedUris = saved,
                charCounts = counts
            )
        } catch (e: Exception) {
            // Keep the broken bytes as evidence instead of letting
            // the next save overwrite the only copy (audit
            // 2026-11-28).
            try {
                internalStateFile(context, "vwe-state.corrupt.json").writeBytes(bytes)
            } catch (e2: Exception) {
                // Evidence keeping must never break startup.
            }
            AppState()
        }
    }

    fun saveState(context: Context, state: AppState) {
        val pos = JSONObject()
        for ((k, v) in state.positions) pos.put(k, v)
        val ori = JSONObject()
        for ((k, v) in state.orientations) ori.put(k, v)
        val o = JSONObject()
        o.put("currentFile", state.currentFile ?: JSONObject.NULL)
        o.put("currentUri", state.currentUri ?: JSONObject.NULL)
        o.put("vertical", state.vertical)
        o.put("positions", pos)
        o.put("orientations", ori)
        val sce = org.json.JSONArray()
        for (k in state.scenario) sce.put(k)
        o.put("scenario", sce)
        val saved = JSONObject()
        for ((k, v) in state.savedUris) saved.put(k, v)
        o.put("savedUris", saved)
        val counts = JSONObject()
        for ((k, v) in state.charCounts) counts.put(k, v)
        o.put("charCounts", counts)
        try {
            writeStateBytes(context, "vwe-state.json", o.toString().toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            // State loss must never break writing; the manuscript is saved separately.
        }
    }

    // ---- External files opened in place (SAF URIs) -------------------
    // A small registry so the file list can offer them again; the
    // persistable URI grants are what actually keep them reachable.

    private fun externalFile(context: Context) = File(context.filesDir, "vwe-external.json")

    /** (uri, display name) pairs, most recently opened first. */
    fun externalFiles(context: Context): List<Pair<String, String>> {
        val bytes = stateBytesMigrating(context, "vwe-external.json", externalFile(context))
            ?: return emptyList()
        return try {
            val arr = org.json.JSONArray(bytes.toString(Charsets.UTF_8))
            val out = mutableListOf<Pair<String, String>>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val uri = o.optString("uri")
                if (uri.isNotEmpty()) out.add(uri to o.optString("name", uri))
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Forget a registered external file (it was deleted or moved;
     *  the list must not keep offering a corpse). The persisted
     *  grant is released too — dead grants otherwise accumulate
     *  toward Android's per-app persisted-grant cap. */
    fun unregisterExternal(context: Context, uri: String) {
        val list = externalFiles(context).filter { it.first != uri }
        val arr = org.json.JSONArray()
        for ((u, n) in list) {
            arr.put(JSONObject().put("uri", u).put("name", n))
        }
        try {
            writeStateBytes(context, "vwe-external.json", arr.toString().toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            // Registry loss must not break anything.
        }
        try {
            val parsed = Uri.parse(uri)
            val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.releasePersistableUriPermission(parsed, flags)
        } catch (e: Exception) {
            // No grant to release, or the provider is gone: fine.
        }
    }

    fun registerExternal(context: Context, uri: String, name: String) {
        val list = externalFiles(context).filter { it.first != uri }
        val merged = (listOf(uri to name) + list).take(50)
        val arr = org.json.JSONArray()
        for ((u, n) in merged) {
            arr.put(JSONObject().put("uri", u).put("name", n))
        }
        try {
            writeStateBytes(context, "vwe-external.json", arr.toString().toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            // The registry is a convenience; losing it must not break opening.
        }
    }

    /** App-internal files that live in the documents folder but are
     *  NOT manuscripts: the crash and IME logs. They must never be
     *  listed, counted, or opened as a manuscript (0.3.10's fallback
     *  opened ime-log.txt as one — 2026-11-25 on-device report). */
    private val NON_MANUSCRIPTS = setOf("crash-log.txt", "ime-log.txt")

    /** True for the app's own log files, which are not manuscripts
     *  and must never be opened as one through ANY path (a poisoned
     *  resume state once pointed at ime-log.txt and every open
     *  landed on the log — 2026-11-26 on-device report). */
    fun isNonManuscript(name: String): Boolean = name in NON_MANUSCRIPTS

    /** Resolve a stored manuscript reference to a File. Stored
     *  forms: a bare name (docs folder), a path relative to the
     *  docs folder (e.g. diary/xxx.txt), or an absolute path.
     *  File(parent, child) must never be handed an absolute child:
     *  it concatenates instead of replacing, producing a path
     *  that does not exist. */
    fun resolveManuscriptFile(context: Context, stored: String): File {
        return if (stored.startsWith("/")) File(stored)
        else File(docsDir(context), stored)
    }

    fun listManuscripts(context: Context): List<File> {
        val dir = docsDir(context)
        return (dir.listFiles { f ->
            f.isFile && f.name !in NON_MANUSCRIPTS &&
                (f.name.endsWith(".txt", true) || f.name.endsWith(".md", true))
        }?.sortedByDescending { it.lastModified() } ?: emptyList())
    }

    fun uniqueNewFile(context: Context, base: String): File {
        val dir = docsDir(context)
        val safe = cleanBaseName(base) ?: "無題"
        var f = File(dir, "$safe.txt")
        var n = 2
        while (f.exists()) {
            f = File(dir, "$safe$n.txt")
            n++
        }
        return f
    }

    // ---- Durable app state inside the container (spec item 113) ----
    // Settings, profiles, session state and other small durable
    // files live in the container's State folder (or the app
    // folder's State folder until a folder is picked), and user
    // fonts in its Fonts folder — so copying the SCRIPTORIUM
    // folder to a new device makes the new device identical:
    // documents AND settings. Before this they sat in Android's
    // app-private storage, which no folder copy can reach.

    const val FOLDER_STATE = "State"
    const val FOLDER_FONTS = "Fonts"
    const val FOLDER_LOGS = "Logs"

    private fun stateDirFile(context: Context): File =
        File(docsDir(context), FOLDER_STATE).apply { mkdirs() }

    private fun fontsDirFile(context: Context): File =
        File(docsDir(context), FOLDER_FONTS).apply { mkdirs() }

    private fun logsDirFile(context: Context): File =
        File(docsDir(context), FOLDER_LOGS).apply { mkdirs() }

    private fun readFolderBytes(context: Context, folder: String, dir: File, name: String): ByteArray? {
        if (docsTreeUri(context) != null) {
            val doc = findTreeDoc(context, folder, name) ?: return null
            return readTreeDoc(context, doc.uri)
        }
        val f = File(dir, name)
        return if (f.exists()) try { f.readBytes() } catch (e: Exception) { null } else null
    }

    private fun writeFolderBytes(context: Context, folder: String, dir: File, name: String, bytes: ByteArray): Boolean {
        if (docsTreeUri(context) != null) {
            val doc = findTreeDoc(context, folder, name)
            return if (doc != null) writeTreeDoc(context, doc.uri, bytes)
            else createTreeDoc(context, folder, name, bytes) != null
        }
        return try {
            File(dir, name).writeBytes(bytes)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun deleteFolderBytes(context: Context, folder: String, dir: File, name: String) {
        if (docsTreeUri(context) != null) {
            val doc = findTreeDoc(context, folder, name) ?: return
            try {
                DocumentsContract.deleteDocument(context.contentResolver, doc.uri)
            } catch (e: Exception) {
            }
            return
        }
        try {
            File(dir, name).delete()
        } catch (e: Exception) {
        }
    }

    private fun listFolderNames(context: Context, folder: String, dir: File): List<String> {
        if (docsTreeUri(context) != null) {
            val tree = docsTreeUri(context) ?: return emptyList()
            val dirId = subfolderId(context, folder, create = false) ?: return emptyList()
            return treeChildren(context, tree, dirId)
                .filter { it.mime != DocumentsContract.Document.MIME_TYPE_DIR }
                .map { it.name }
        }
        return dir.listFiles { f -> f.isFile }?.map { it.name } ?: emptyList()
    }

    /** The app-private canonical copy of a State file (item 152).
     *  Until 0.3.66 the container's State folder was canonical, and
     *  on the user's razr the provider let the app CREATE documents
     *  there but the name lookup never found them again: every
     *  write landed in a fresh duplicate and every read fell back
     *  to the pre-migration legacy file, so the session state (and
     *  the settings facade sharing this API) froze at its
     *  2026-11-27 content. Plain internal files have no provider
     *  in between, so they are canonical now; the container copy
     *  is written best-effort as the migration copy, and imported
     *  once when no internal copy exists (a device move). */
    private fun internalStateFile(context: Context, name: String): File {
        val dir = File(context.filesDir, "state")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, name)
    }

    /** Write [bytes] to the internal file [f] atomically: a temp
     *  file in the same directory, then a rename, so a crash
     *  mid-write can never leave the canonical copy truncated
     *  (audit 2026-11-28). Falls back to a direct write when the
     *  rename is refused. */
    private fun writeInternalAtomic(f: File, bytes: ByteArray) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) {
            f.writeBytes(bytes)
            tmp.delete()
        }
    }

    /** Content hashes of what this session already mirrored into
     *  the container, keyed by folder/name. Mirroring an unchanged
     *  file again is not harmless: on the user's phone every
     *  create lands as a fresh duplicate (audit 2026-11-28). */
    private val mirroredHashes = HashMap<String, Int>()

    private fun mirrorFolderBytes(
        context: Context, folder: String, dir: File, name: String, bytes: ByteArray
    ) {
        if (docsTreeUri(context) == null && !dir.exists()) return
        val key = folder + "/" + name
        val hash = bytes.contentHashCode()
        synchronized(mirroredHashes) {
            if (mirroredHashes[key] == hash) return
        }
        try {
            if (writeFolderBytes(context, folder, dir, name, bytes)) {
                synchronized(mirroredHashes) { mirroredHashes[key] = hash }
            }
        } catch (e: Exception) {
            // The mirror is best effort; the canonical copy is
            // what the app reads back.
        }
    }

    // ---- Deletion tombstones --------------------------------
    // Deleting a state or control file removes the internal
    // canonical copy and asks the container to drop its
    // mirror — but the mirror delete addresses the document
    // BY NAME, and on the user's phone the name lookup does
    // not work, so the mirror quietly survives. The next
    // read then found no internal copy, imported the mirror
    // again, and the deleted file RESURRECTED (audit
    // 2026-11-29). A tombstone — an internal marker that
    // outlives the mirror — records the deletion: reads and
    // listings honour it, and only a fresh write clears it.

    private fun tombstoneFile(context: Context, folder: String, name: String): File {
        val dir = File(File(context.filesDir, "tombstones"), folder)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, name)
    }

    private fun isTombstoned(context: Context, folder: String, name: String): Boolean =
        tombstoneFile(context, folder, name).exists()

    private fun setTombstone(context: Context, folder: String, name: String) {
        try {
            tombstoneFile(context, folder, name).writeBytes(ByteArray(0))
        } catch (e: Exception) {
            // Without the marker the mirror may resurrect the
            // file; there is nothing further to do here.
        }
    }

    private fun clearTombstone(context: Context, folder: String, name: String) {
        try {
            tombstoneFile(context, folder, name).delete()
        } catch (e: Exception) {
        }
    }

    fun readStateBytes(context: Context, name: String): ByteArray? {
        if (isTombstoned(context, FOLDER_STATE, name)) return null
        val f = internalStateFile(context, name)
        if (f.exists()) {
            try {
                val b = f.readBytes()
                if (b.isNotEmpty()) return b
                // An empty canonical copy is a truncated write,
                // not data: fall through to the container copy.
            } catch (e: Exception) {
                // fall through to the container copy
            }
        }
        val bytes = readFolderBytes(context, FOLDER_STATE, stateDirFile(context), name)
            ?: readEnumeratedTreeDoc(context, FOLDER_STATE, name)
            ?: return null
        try {
            writeInternalAtomic(f, bytes)
        } catch (e: Exception) {
            // The import is retried on the next read.
        }
        return bytes
    }

    fun writeStateBytes(context: Context, name: String, bytes: ByteArray): Boolean {
        clearTombstone(context, FOLDER_STATE, name)
        val f = internalStateFile(context, name)
        val ok = try {
            writeInternalAtomic(f, bytes)
            f.readBytes().contentEquals(bytes)
        } catch (e: Exception) {
            false
        }
        mirrorFolderBytes(context, FOLDER_STATE, stateDirFile(context), name, bytes)
        return ok
    }

    /** Write a State file WITHOUT the container mirror,
     *  removing any mirror an older version left: for
     *  files holding secrets (the MQTT profiles' broker
     *  passwords, the Meshtastic channel PSKs), which must
     *  not sit in the user-visible container folder in
     *  plain text (audit 2026-11-28). Reads are unaffected
     *  (the internal copy is read first, and a mirror left
     *  by an older version is still adopted once, then
     *  removed at the next save). The device-move
     *  consequence is deliberate: these files no longer
     *  travel with the container copy, so the profiles
     *  are re-entered after a move — the price of not
     *  mirroring credentials. */
    fun writeStateBytesInternalOnly(context: Context, name: String, bytes: ByteArray): Boolean {
        clearTombstone(context, FOLDER_STATE, name)
        val f = internalStateFile(context, name)
        val ok = try {
            writeInternalAtomic(f, bytes)
            f.readBytes().contentEquals(bytes)
        } catch (e: Exception) {
            false
        }
        if (ok) {
            try {
                deleteFolderBytes(context, FOLDER_STATE, stateDirFile(context), name)
            } catch (e: Exception) {
                // Best effort: the internal copy is canonical
                // either way.
            }
        }
        return ok
    }

    fun deleteStateBytes(context: Context, name: String) {
        setTombstone(context, FOLDER_STATE, name)
        try {
            internalStateFile(context, name).delete()
        } catch (e: Exception) {
        }
        deleteFolderBytes(context, FOLDER_STATE, stateDirFile(context), name)
    }

    fun listStateNames(context: Context): List<String> {
        val names = sortedSetOf<String>()
        val dir = File(context.filesDir, "state")
        dir.listFiles { f -> f.isFile }?.forEach { names.add(it.name) }
        names.addAll(listFolderNames(context, FOLDER_STATE, stateDirFile(context)))
        return names.filter { !isTombstoned(context, FOLDER_STATE, it) }
    }

    // ---- Control files (item 156) ----------------------------------
    // The item-152 architecture, generalized to every app-managed
    // control file (store indexes, poem files, card databases,
    // fonts): the canonical copy is a plain internal file under
    // filesDir/control/<folder>/<name>, written atomically and
    // verified by reading back; the container copy is a
    // best-effort mirror for device moves, imported once when no
    // internal copy exists. Until 0.3.69 only State files had
    // this; every other store still addressed the container by
    // NAME, and on the user's phone a document created in the
    // container can never be found by name again — so the diary
    // index, the project index, the card databases, the glossary,
    // the bibliography, the jotter and the imported fonts all
    // silently failed to persist in folder mode (audit
    // 2026-11-28, confirming the user's reports).

    private fun controlDir(context: Context, folder: String): File {
        val dir = File(File(context.filesDir, "control"), folder)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** Read a container document found by ENUMERATING the folder
     *  instead of by the name lookup: enumeration works on the
     *  user's phone even where the lookup does not, so a file an
     *  older version wrote into the container can still be
     *  imported into the internal canonical copy (item 156). */
    fun readEnumeratedTreeDoc(context: Context, folder: String, name: String): ByteArray? {
        val tree = docsTreeUri(context) ?: return null
        val dirId = subfolderId(context, folder, create = false) ?: return null
        val child = treeChildren(context, tree, dirId).firstOrNull {
            it.name == name && it.mime != DocumentsContract.Document.MIME_TYPE_DIR
        } ?: return null
        return readTreeDoc(
            context,
            DocumentsContract.buildDocumentUriUsingTree(tree, child.docId)
        )
    }

    fun readControlBytes(context: Context, folder: String, name: String): ByteArray? {
        if (isTombstoned(context, folder, name)) return null
        val f = File(controlDir(context, folder), name)
        if (f.exists()) {
            try {
                val b = f.readBytes()
                if (b.isNotEmpty()) return b
            } catch (e: Exception) {
                // fall through to the container copy
            }
        }
        val bytes = readFolderBytes(context, folder, File(docsDir(context), folder), name)
            ?: readEnumeratedTreeDoc(context, folder, name)
            ?: return null
        try {
            writeInternalAtomic(f, bytes)
        } catch (e: Exception) {
            // The import is retried on the next read.
        }
        return bytes
    }

    fun writeControlBytes(context: Context, folder: String, name: String, bytes: ByteArray): Boolean {
        clearTombstone(context, folder, name)
        val f = File(controlDir(context, folder), name)
        val ok = try {
            writeInternalAtomic(f, bytes)
            f.readBytes().contentEquals(bytes)
        } catch (e: Exception) {
            false
        }
        mirrorFolderBytes(context, folder, File(docsDir(context), folder), name, bytes)
        return ok
    }

    fun deleteControlBytes(context: Context, folder: String, name: String) {
        setTombstone(context, folder, name)
        try {
            File(controlDir(context, folder), name).delete()
        } catch (e: Exception) {
        }
        deleteFolderBytes(context, folder, File(docsDir(context), folder), name)
    }

    fun listControlNames(context: Context, folder: String): List<String> {
        val names = sortedSetOf<String>()
        controlDir(context, folder).listFiles { x -> x.isFile }?.forEach { names.add(it.name) }
        names.addAll(listFolderNames(context, folder, File(docsDir(context), folder)))
        return names.filter { !isTombstoned(context, folder, it) }
    }

    /** The bytes of a State file, first copying the legacy
     *  app-private file into the State folder when the State
     *  copy does not exist yet (one-time upgrade move). */
    fun stateBytesMigrating(context: Context, name: String, legacy: File): ByteArray? {
        readStateBytes(context, name)?.let { return it }
        if (!legacy.exists()) return null
        val bytes = try { legacy.readBytes() } catch (e: Exception) { return null }
        writeStateBytes(context, name, bytes)
        return bytes
    }

    // Fonts are control files too (item 156): until 0.3.69 they
    // were addressed by name in the container, so on the user's
    // phone an imported font could never be read back and the
    // editor silently fell back to the bundled typeface.
    fun readFontBytes(context: Context, name: String): ByteArray? =
        readControlBytes(context, FOLDER_FONTS, name)

    fun writeFontBytes(context: Context, name: String, bytes: ByteArray): Boolean =
        writeControlBytes(context, FOLDER_FONTS, name, bytes)

    /** The font's byte length without reading it: internal
     *  length first, else the document's reported size. */
    fun fontBytesLength(context: Context, name: String): Long? {
        val f = File(controlDir(context, FOLDER_FONTS), name)
        if (f.exists()) return f.length()
        val tree = docsTreeUri(context) ?: return null
        val dirId = subfolderId(context, FOLDER_FONTS, create = false) ?: return null
        val child = treeChildren(context, tree, dirId)
            .firstOrNull { it.name == name } ?: return null
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, child.docId)
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_SIZE),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        } catch (e: Exception) {
            null
        }
    }

    fun deleteFontBytes(context: Context, name: String) =
        deleteControlBytes(context, FOLDER_FONTS, name)

    fun listFontNames(context: Context): List<String> =
        listControlNames(context, FOLDER_FONTS)

    fun readLogBytes(context: Context, name: String): ByteArray? =
        readFolderBytes(context, FOLDER_LOGS, logsDirFile(context), name)

    fun writeLogBytes(context: Context, name: String, bytes: ByteArray): Boolean =
        writeFolderBytes(context, FOLDER_LOGS, logsDirFile(context), name, bytes)

    /** The behaviour logs (IME calls, crashes) are
     *  written inside the app, where appending is fast
     *  and nothing can mistake them for manuscripts,
     *  and mirrored into the container's Logs folder as
     *  plain TXT files (spec item 143): while the app
     *  is in development, the logs are files the user
     *  can take out, not text shown on a screen. The
     *  Logs folder sits beside State and Fonts, so it
     *  never enters the manuscript lists. */
    fun mirrorBehaviorLogs(context: Context) {
        try {
            for (name in listOf("ime-log.txt", "crash-log.txt")) {
                val f = File(logsDir(context), name)
                if (!f.exists()) continue
                val bytes = try { f.readBytes() } catch (e: Exception) { continue }
                val existing = readLogBytes(context, name)
                if (existing == null || !existing.contentEquals(bytes)) {
                    writeLogBytes(context, name, bytes)
                }
            }
        } catch (e: Exception) {
            // Mirroring must never break the home screen.
        }
    }

    // ---- The SCRIPTORIUM folder ---------------------------------------
    // Everything the app keeps lives under ONE folder named
    // SCRIPTORIUM inside the folder the user picks (e.g. Documents),
    // so moving to a new device is copying that single folder and
    // pointing the app at it once — never hunting for loose category
    // folders scattered under the picked folder (pre-0.3.9 layout).
    // Inside SCRIPTORIUM:
    //   Autosave  manuscripts, autosaved while writing (accident prevention)
    //   Fix       the copy the user deliberately saved (the final version)
    //   Old       the previous final copy, preserved instead of overwritten
    // If the user picks the SCRIPTORIUM folder itself, it is used
    // as-is (never nested). Until a folder is chosen, manuscripts
    // live in the app folder with the same subfolder names.

    const val FOLDER_ROOT = "SCRIPTORIUM"
    const val FOLDER_AUTO = "Autosave"
    const val FOLDER_SAVED = "Fix"
    const val FOLDER_HISTORY = "Old"

    private const val LEGACY_AUTO = "自動保存"
    private const val LEGACY_SAVED = "確定"
    private const val LEGACY_HISTORY = "旧版"

    private fun prefs(context: Context) =
        context.getSharedPreferences("vwe_prefs", Context.MODE_PRIVATE)

    fun docsTreeUri(context: Context): Uri? {
        val s = prefs(context).getString("docs_tree_uri", null) ?: return null
        val uri = Uri.parse(s)
        val granted = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isWritePermission
        }
        return if (granted) uri else null
    }

    fun setDocsTreeUri(context: Context, uri: Uri?) {
        prefs(context).edit().apply {
            if (uri == null) remove("docs_tree_uri") else putString("docs_tree_uri", uri.toString())
        }.apply()
    }

    /** Switch the documents folder, carrying across the
     *  app state and the fonts the new folder lacks (spec
     *  item 113): state the new folder already has (a
     *  copied SCRIPTORIUM folder) is adopted as-is. One
     *  implementation — the home screen and the settings
     *  screen each carried a copy of this procedure, so a
     *  fix to one would silently miss the other (audit
     *  2026-11-29). Callers take the persistable permission
     *  before calling. */
    fun adoptDocsTree(context: Context, treeUri: Uri) {
        val oldState = listStateNames(context).mapNotNull { n ->
            readStateBytes(context, n)?.let { n to it }
        }
        val oldFonts = listFontNames(context).mapNotNull { n ->
            readFontBytes(context, n)?.let { n to it }
        }
        setDocsTreeUri(context, treeUri)
        for ((n, b) in oldState) {
            if (readStateBytes(context, n) == null) {
                writeStateBytes(context, n, b)
            }
        }
        for ((n, b) in oldFonts) {
            if (readFontBytes(context, n) == null) {
                writeFontBytes(context, n, b)
            }
        }
        subfolderId(context, FOLDER_AUTO, create = true)
        subfolderId(context, FOLDER_SAVED, create = true)
        subfolderId(context, FOLDER_HISTORY, create = true)
        migrateLegacyFolders(context)
        migrateToTree(context)
    }

    data class DocEntry(val uri: Uri, val docId: String, val name: String, val modified: Long)

    private data class Child(val docId: String, val name: String, val mime: String, val modified: Long)

    private fun treeChildren(context: Context, tree: Uri, parentDocId: String): List<Child> {
        val out = mutableListOf<Child>()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        try {
            context.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                ),
                null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    out.add(Child(id, name, c.getString(2) ?: "", if (c.isNull(3)) 0L else c.getLong(3)))
                }
            }
        } catch (e: Exception) {
            // An unreadable folder reads as empty; callers fall back safely.
        }
        return out
    }

    /** Display name of the tree root document itself. */
    private fun rootDisplayName(context: Context, tree: Uri, rootId: String): String? {
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        return try {
            context.contentResolver.query(
                uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (e: Exception) {
            null
        }
    }

    private fun findOrCreateDir(
        context: Context, tree: Uri, parentDocId: String, name: String, create: Boolean
    ): String? {
        val found = treeChildren(context, tree, parentDocId)
            .firstOrNull {
                it.name == name &&
                    (it.mime == DocumentsContract.Document.MIME_TYPE_DIR || it.mime.isEmpty())
            }
        if (found != null) return found.docId
        if (!create) return null
        return try {
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, parentDocId)
            val created = DocumentsContract.createDocument(
                context.contentResolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, name
            ) ?: return null
            DocumentsContract.getDocumentId(created)
        } catch (e: Exception) {
            null
        }
    }

    /** The SCRIPTORIUM folder inside the picked folder: the single
     *  container for everything the app keeps. When the picked folder
     *  IS the SCRIPTORIUM folder, it serves as the container itself —
     *  never SCRIPTORIUM inside SCRIPTORIUM. */
    fun containerId(context: Context, create: Boolean): String? {
        val tree = docsTreeUri(context) ?: return null
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        if (rootDisplayName(context, tree, rootId) == FOLDER_ROOT) return rootId
        return findOrCreateDir(context, tree, rootId, FOLDER_ROOT, create)
    }

    /** Document id of a category folder inside SCRIPTORIUM, creating
     *  the structure when asked. */
    fun subfolderId(context: Context, folder: String, create: Boolean): String? {
        val tree = docsTreeUri(context) ?: return null
        val container = containerId(context, create) ?: return null
        return findOrCreateDir(context, tree, container, folder, create)
    }

    private fun entryOf(context: Context, tree: Uri, child: Child): DocEntry =
        DocEntry(DocumentsContract.buildDocumentUriUsingTree(tree, child.docId), child.docId, child.name, child.modified)

    /** Text manuscripts (.txt / .md) directly inside a subfolder, newest first. */
    fun listTreeDocs(context: Context, folder: String): List<DocEntry> {
        val tree = docsTreeUri(context) ?: return emptyList()
        val dirId = subfolderId(context, folder, create = false) ?: return emptyList()
        return treeChildren(context, tree, dirId)
            .filter {
                it.mime != DocumentsContract.Document.MIME_TYPE_DIR &&
                    (it.name.endsWith(".txt", true) || it.name.endsWith(".md", true))
            }
            .map { entryOf(context, tree, it) }
            .sortedByDescending { it.modified }
    }

    fun findTreeDoc(context: Context, folder: String, name: String): DocEntry? {
        val tree = docsTreeUri(context) ?: return null
        val dirId = subfolderId(context, folder, create = false) ?: return null
        val child = treeChildren(context, tree, dirId).firstOrNull { it.name == name } ?: return null
        return entryOf(context, tree, child)
    }

    /** Find a manuscript by name anywhere it might have been put
     *  back: Autosave first, then the SCRIPTORIUM folder itself,
     *  then Fix. Used when the recorded Uri is dead but the writer
     *  copied the file back by hand. */
    fun findTreeDocAnywhere(context: Context, name: String): DocEntry? {
        findTreeDoc(context, FOLDER_AUTO, name)?.let { return it }
        val tree = docsTreeUri(context) ?: return null
        val container = containerId(context, create = false)
        if (container != null) {
            val child = treeChildren(context, tree, container)
                .firstOrNull { it.name == name }
            if (child != null) return entryOf(context, tree, child)
        }
        val rootChild = treeChildren(
            context, tree, DocumentsContract.getTreeDocumentId(tree)
        ).firstOrNull { it.name == name }
        if (rootChild != null) return entryOf(context, tree, rootChild)
        return findTreeDoc(context, FOLDER_SAVED, name)
    }

    /** Text manuscripts sitting directly in the SCRIPTORIUM
     *  container root — files the user copied into the folder
     *  itself rather than into Autosave/Fix. They are real
     *  manuscripts and must be listed and openable; before this
     *  they were invisible in the file list (only the resume
     *  recovery ever found them). */
    fun listContainerRootDocs(context: Context): List<DocEntry> {
        val tree = docsTreeUri(context) ?: return emptyList()
        val container = containerId(context, create = false) ?: return emptyList()
        return treeChildren(context, tree, container)
            .filter {
                it.mime != DocumentsContract.Document.MIME_TYPE_DIR &&
                    (it.name.endsWith(".txt", true) || it.name.endsWith(".md", true))
            }
            .map { entryOf(context, tree, it) }
            .sortedByDescending { it.modified }
    }

    /** Text manuscripts directly in the granted folder itself
     *  (the tree root), when that folder is not the SCRIPTORIUM
     *  container: the user pointed the app at the folder where
     *  their files already live, so those files must be listed
     *  and openable too. */
    fun listTreeRootDocs(context: Context): List<DocEntry> {
        val tree = docsTreeUri(context) ?: return emptyList()
        val rootId = try {
            DocumentsContract.getTreeDocumentId(tree)
        } catch (e: Exception) {
            return emptyList()
        }
        val container = containerId(context, create = false)
        if (container != null && container == rootId) return emptyList()
        return treeChildren(context, tree, rootId)
            .filter {
                it.mime != DocumentsContract.Document.MIME_TYPE_DIR &&
                    (it.name.endsWith(".txt", true) || it.name.endsWith(".md", true))
            }
            .map { entryOf(context, tree, it) }
            .sortedByDescending { it.modified }
    }

    fun uniqueTreeName(context: Context, folder: String, base: String, ext: String = ".txt"): String {
        val existing = listTreeDocs(context, folder).map { it.name }.toSet()
        var name = "$base$ext"
        var n = 2
        while (name in existing) {
            name = "$base$n$ext"
            n++
        }
        return name
    }

    /** MIME type from the file name: creating a .json or a font
     *  as text/plain invites providers that normalize extensions
     *  by MIME to rename the document, which breaks every later
     *  name lookup (audit 2026-11-28). */
    private fun mimeForName(name: String): String = when {
        name.endsWith(".json", true) -> "application/json"
        name.endsWith(".ttf", true) -> "font/ttf"
        name.endsWith(".otf", true) -> "font/otf"
        name.endsWith(".md", true) -> "text/markdown"
        name.endsWith(".csv", true) -> "text/csv"
        else -> "text/plain"
    }

    /** Create a document in a subfolder and write [bytes] into it. */
    fun createTreeDoc(context: Context, folder: String, displayName: String, bytes: ByteArray): Uri? {
        val tree = docsTreeUri(context) ?: return null
        val dirId = subfolderId(context, folder, create = true) ?: return null
        return try {
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, dirId)
            val uri = DocumentsContract.createDocument(
                context.contentResolver, parentUri, mimeForName(displayName), displayName
            ) ?: return null
            if (!writeTreeDoc(context, uri, bytes)) return null
            uri
        } catch (e: Exception) {
            null
        }
    }

    fun writeTreeDoc(context: Context, uri: Uri, bytes: ByteArray): Boolean = try {
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: return false
        out.use { it.write(bytes) }
        true
    } catch (e: Exception) {
        false
    }

    fun readTreeDoc(context: Context, uri: Uri): ByteArray? = try {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    } catch (e: Exception) {
        null
    }

    /** Rename a document; returns the new Uri (a rename can change the
     *  document id), or null when the provider refused. */
    fun renameTreeDoc(context: Context, uri: Uri, newName: String): Uri? = try {
        DocumentsContract.renameDocument(context.contentResolver, uri, newName)
    } catch (e: Exception) {
        null
    }

    /** A user-chosen base name is usable when it is non-empty and holds
     *  no path separators. */
    fun cleanBaseName(raw: String): String? {
        val name = raw.trim().trim('.', ' ')
        if (name.isEmpty() || name.contains('/') || name.contains('\\')) return null
        return name
    }

    /** Create a manuscript in 自動保存 (tree) and return its Uri;
     *  null when no folder is set, so callers use the app folder. */
    fun createManuscriptDoc(context: Context, base: String): Uri? {
        if (docsTreeUri(context) == null) return null
        val name = uniqueTreeName(context, FOLDER_AUTO, base)
        return createTreeDoc(context, FOLDER_AUTO, name, ByteArray(0))
    }

    // ---- User save and version history --------------------------------

    private fun snapshotName(name: String): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmssSSS", Locale.JAPAN).format(Date())
        val dot = name.lastIndexOf('.')
        return if (dot > 0) {
            name.substring(0, dot) + "_" + stamp + name.substring(dot)
        } else {
            name + "_" + stamp
        }
    }

    /**
     * The user's deliberate save: the current content becomes the copy in
     * 確定, and the copy that was there before is preserved in 旧版 under
     * a timestamped name instead of being overwritten. Returns
     * false when nothing could be written.
     */
    fun userSaveCopy(context: Context, name: String, bytes: ByteArray): Boolean {
        if (docsTreeUri(context) != null) {
            // On the user's phone the previous Fix copy cannot be
            // found by name (proven on device), so the save goes
            // through the Uri recorded when this app created the
            // document; the name lookup remains only as a fallback
            // for providers where it works (item 156).
            val state = loadState(context)
            val known = state.savedUris[name]?.let {
                try { Uri.parse(it) } catch (e: Exception) { null }
            }
            if (known != null) {
                val oldBytes = readTreeDoc(context, known)
                if (oldBytes != null) {
                    if (!oldBytes.contentEquals(bytes)) {
                        createTreeDoc(context, FOLDER_HISTORY, snapshotName(name), oldBytes)
                    }
                    return writeTreeDoc(context, known, bytes)
                }
                state.savedUris.remove(name)
                saveState(context, state)
            }
            val previous = findTreeDoc(context, FOLDER_SAVED, name)
            if (previous != null) {
                val oldBytes = readTreeDoc(context, previous.uri)
                if (oldBytes != null && !oldBytes.contentEquals(bytes)) {
                    createTreeDoc(context, FOLDER_HISTORY, snapshotName(name), oldBytes)
                }
                if (!writeTreeDoc(context, previous.uri, bytes)) return false
                if (state.savedUris[name] != previous.uri.toString()) {
                    state.savedUris[name] = previous.uri.toString()
                    saveState(context, state)
                }
                return true
            }
            val created = createTreeDoc(context, FOLDER_SAVED, name, bytes) ?: return false
            state.savedUris[name] = created.toString()
            saveState(context, state)
            return true
        }
        return try {
            val savedDir = File(docsDir(context), FOLDER_SAVED).apply { mkdirs() }
            val historyDir = File(docsDir(context), FOLDER_HISTORY).apply { mkdirs() }
            val target = File(savedDir, name)
            if (target.exists()) {
                val oldBytes = target.readBytes()
                if (!oldBytes.contentEquals(bytes)) {
                    File(historyDir, snapshotName(name)).writeBytes(oldBytes)
                }
            }
            target.writeBytes(bytes)
            true
        } catch (e: Exception) {
            false
        }
    }

    data class HistoryEntry(
        val label: String,
        val manuscriptName: String,
        val uri: Uri?,
        val file: File?
    )

    private val HISTORY_STAMP = Regex("""_(\d{4})(\d{2})(\d{2})-(\d{2})(\d{2})(\d{2})""")

    private fun historyLabel(name: String, bytes: ByteArray?): String {
        val count = if (bytes != null) {
            try { Counts.count(Encodings.decode(bytes).text) } catch (e: Exception) { 0 }
        } else 0
        val m = HISTORY_STAMP.find(name)
        val whenText = if (m != null) {
            "${m.groupValues[2]}/${m.groupValues[3]} ${m.groupValues[4]}:${m.groupValues[5]}"
        } else ""
        return "$name　${count}字　$whenText"
    }

    // Snapshot stamps are yyyyMMdd-HHmmssSSS since item 156
    // (milliseconds, so two saves in one second do not collide);
    // older snapshots carry only six time digits. Both strip.
    private val SNAPSHOT_SUFFIX = Regex("""_\d{8}-\d{6,9}""")

    private fun manuscriptNameOf(snapshot: String): String {
        val m = SNAPSHOT_SUFFIX.find(snapshot) ?: return snapshot
        val dot = snapshot.lastIndexOf('.')
        return if (dot > m.range.first) {
            snapshot.substring(0, m.range.first) + snapshot.substring(dot)
        } else {
            snapshot.substring(0, m.range.first)
        }
    }

    /** Version history entries, newest first, from the tree or the app folder. */
    fun listHistory(context: Context): List<HistoryEntry> {
        if (docsTreeUri(context) != null) {
            return listTreeDocs(context, FOLDER_HISTORY).map { e ->
                HistoryEntry(
                    historyLabel(e.name, readTreeDoc(context, e.uri)),
                    manuscriptNameOf(e.name), e.uri, null
                )
            }
        }
        val dir = File(docsDir(context), FOLDER_HISTORY)
        val files = dir.listFiles { f -> f.isFile && (f.name.endsWith(".txt", true) || f.name.endsWith(".md", true)) }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
        return files.map { f ->
            val bytes = try { f.readBytes() } catch (e: Exception) { null }
            HistoryEntry(historyLabel(f.name, bytes), manuscriptNameOf(f.name), null, f)
        }
    }

    /** Final copies （確定）, for the file list. */
    fun listSavedDocs(context: Context): List<DocEntry> = listTreeDocs(context, FOLDER_SAVED)

    fun listSavedFiles(context: Context): List<File> {
        val dir = File(docsDir(context), FOLDER_SAVED)
        return dir.listFiles { f -> f.isFile && (f.name.endsWith(".txt", true) || f.name.endsWith(".md", true)) }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
    }

    fun readHistoryBytes(context: Context, entry: HistoryEntry): ByteArray? = when {
        entry.uri != null -> readTreeDoc(context, entry.uri)
        entry.file != null -> try { entry.file.readBytes() } catch (e: Exception) { null }
        else -> null
    }

    /**
     * Gather the pre-0.3.9 layout — the category folders （自動保存 /
     * 確定 / 旧版） created directly under the picked folder — into
     * SCRIPTORIUM / Autosave / Fix / Old, rewriting the session state
     * to the new Uris, and rename the app-folder fallback directories
     * to match. Idempotent: a run with nothing left to gather only
     * looks. From the user's side this is what makes a device move
     * one folder copy.
     */
    fun migrateLegacyFolders(context: Context) {
        migrateLegacyAppDirs(context)
        val tree = docsTreeUri(context) ?: return
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val container = containerId(context, create = true) ?: return
        val pairs = listOf(
            LEGACY_AUTO to FOLDER_AUTO,
            LEGACY_SAVED to FOLDER_SAVED,
            LEGACY_HISTORY to FOLDER_HISTORY
        )
        val uriMap = mutableMapOf<String, String>()
        for ((legacyName, newName) in pairs) {
            val parents =
                if (container == rootId) listOf(rootId) else listOf(rootId, container)
            for (parent in parents) {
                val legacy = treeChildren(context, tree, parent).firstOrNull {
                    it.name == legacyName &&
                        it.mime == DocumentsContract.Document.MIME_TYPE_DIR
                } ?: continue
                val targetId = findOrCreateDir(context, tree, container, newName, create = true)
                    ?: continue
                val taken = treeChildren(context, tree, targetId)
                    .map { it.name }.toMutableSet()
                for (child in treeChildren(context, tree, legacy.docId)) {
                    if (child.mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    val oldUri = DocumentsContract.buildDocumentUriUsingTree(tree, child.docId)
                    val bytes = readTreeDoc(context, oldUri) ?: continue
                    var name = child.name
                    var n = 2
                    while (name in taken) {
                        val dot = child.name.lastIndexOf('.')
                        name = if (dot > 0) {
                            child.name.substring(0, dot) + n + child.name.substring(dot)
                        } else child.name + n
                        n++
                    }
                    val parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, targetId)
                    val newUri = try {
                        DocumentsContract.createDocument(
                            context.contentResolver, parentUri, "text/plain", name)
                    } catch (e: Exception) {
                        null
                    } ?: continue
                    if (!writeTreeDoc(context, newUri, bytes)) continue
                    taken.add(name)
                    val written = readTreeDoc(context, newUri)
                    if (written == null || written.size != bytes.size) continue
                    try {
                        DocumentsContract.deleteDocument(context.contentResolver, oldUri)
                        uriMap[oldUri.toString()] = newUri.toString()
                    } catch (e: Exception) {
                        // The copy exists; a leftover duplicate is
                        // safer than risking the only copy.
                    }
                }
                val remaining = treeChildren(context, tree, legacy.docId)
                    .any { it.mime != DocumentsContract.Document.MIME_TYPE_DIR }
                if (!remaining) {
                    try {
                        DocumentsContract.deleteDocument(
                            context.contentResolver,
                            DocumentsContract.buildDocumentUriUsingTree(tree, legacy.docId))
                    } catch (e: Exception) {
                        // Left in place; empty and harmless.
                    }
                }
            }
        }
        if (uriMap.isNotEmpty()) {
            val state = loadState(context)
            var changed = false
            state.currentUri?.let { cur ->
                uriMap[cur]?.let { state.currentUri = it; changed = true }
            }
            for (k in state.positions.keys.toList()) {
                uriMap[k]?.let {
                    state.positions[it] = state.positions.remove(k) ?: 0
                    changed = true
                }
            }
            for (k in state.orientations.keys.toList()) {
                uriMap[k]?.let {
                    state.orientations[it] = state.orientations.remove(k) ?: true
                    changed = true
                }
            }
            for (k in state.scenario.toList()) {
                uriMap[k]?.let {
                    state.scenario.remove(k)
                    state.scenario.add(it)
                    changed = true
                }
            }
            for (k in state.charCounts.keys.toList()) {
                uriMap[k]?.let {
                    state.charCounts[it] = state.charCounts.remove(k) ?: 0
                    changed = true
                }
            }
            if (changed) saveState(context, state)
        }
    }

    /** The app-folder fallback keeps the same category names; rename
     *  the pre-0.3.9 directories （確定 / 旧版） to Fix / Old. */
    private fun migrateLegacyAppDirs(context: Context) {
        val base = docsDir(context)
        for ((old, new) in listOf(LEGACY_SAVED to FOLDER_SAVED, LEGACY_HISTORY to FOLDER_HISTORY)) {
            val oldDir = File(base, old)
            if (!oldDir.isDirectory) continue
            val newDir = File(base, new).apply { mkdirs() }
            val files = oldDir.listFiles { f -> f.isFile } ?: continue
            for (f in files) {
                var target = File(newDir, f.name)
                var n = 2
                while (target.exists()) {
                    val dot = f.name.lastIndexOf('.')
                    target = if (dot > 0) {
                        File(newDir, f.name.substring(0, dot) + n + f.name.substring(dot))
                    } else File(newDir, f.name + n)
                    n++
                }
                try {
                    f.renameTo(target)
                } catch (e: Exception) {
                    // Stays for the next run.
                }
            }
            val left = oldDir.listFiles()
            if (left != null && left.isEmpty()) {
                try {
                    oldDir.delete()
                } catch (e: Exception) {
                    // Ignore.
                }
            }
        }
    }

    /**
     * Move the app-folder manuscripts (and any 保存済み / 履歴 kept there)
     * into the Documents folder. Called once the folder is chosen; files
     * already moved are gone from the app folder, so a second run is a
     * no-op. Returns how many manuscripts moved.
     */
    fun migrateToTree(context: Context): Int {
        if (docsTreeUri(context) == null) return 0
        var moved = 0
        val state = loadState(context)
        for (f in listManuscripts(context)) {
            val bytes = try { f.readBytes() } catch (e: Exception) { continue }
            val name = uniqueTreeName(context, FOLDER_AUTO, f.nameWithoutExtension,
                "." + f.extension.ifBlank { "txt" })
            val uri = createTreeDoc(context, FOLDER_AUTO, name, bytes) ?: continue
            val written = readTreeDoc(context, uri)
            if (written == null || written.size != bytes.size) continue
            f.delete()
            moved++
            if (state.currentFile == f.name) {
                val pos = state.positions.remove(f.name) ?: 0
                state.positions[uri.toString()] = pos
                state.orientations.remove(f.name)?.let {
                    state.orientations[uri.toString()] = it
                }
                if (state.scenario.remove(f.name)) state.scenario.add(uri.toString())
                state.charCounts.remove(f.name)?.let {
                    state.charCounts[uri.toString()] = it
                }
                state.currentFile = null
                state.currentUri = uri.toString()
                saveState(context, state)
            }
        }
        var stateDirty = false
        for (f in listSavedFiles(context)) {
            val bytes = try { f.readBytes() } catch (e: Exception) { continue }
            val uri = createTreeDoc(context, FOLDER_SAVED, f.name, bytes) ?: continue
            val written = readTreeDoc(context, uri)
            if (written == null || written.size != bytes.size) continue
            state.savedUris[f.name] = uri.toString()
            stateDirty = true
            f.delete()
        }
        val historyDir = File(docsDir(context), FOLDER_HISTORY)
        val historyFiles = historyDir.listFiles { f -> f.isFile } ?: emptyArray()
        for (f in historyFiles) {
            val bytes = try { f.readBytes() } catch (e: Exception) { continue }
            val uri = createTreeDoc(context, FOLDER_HISTORY, f.name, bytes) ?: continue
            val written = readTreeDoc(context, uri)
            if (written == null || written.size != bytes.size) continue
            f.delete()
        }
        if (stateDirty) saveState(context, state)
        return moved
    }
}
