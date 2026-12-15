package com.pillreminder.android.config

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.FileNotFoundException

/** `config.json` in the app's private files dir. Mirrors `Config.current()` / `save()` on macOS. */
object ConfigStore {
    private const val TAG = "ConfigStore"
    const val FILE_NAME = "config.json"

    private val lock = Any()
    private var cached: Config? = null
    private var cachedPath: String? = null
    private var cachedMtime: Long = -1

    /**
     * Name of the backup made the last time config.json could not be parsed (AND-06), or
     * null. The file itself is left in place so the user can still fix or export it.
     */
    @Volatile var lastCorruptBackup: String? = null
        private set

    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun current(context: Context): Config = currentIn(context.filesDir)

    fun save(context: Context, config: Config) = saveIn(context.filesDir, config)

    /** [current] on an explicit directory, so unit tests can use a temp dir. */
    internal fun currentIn(dir: File, nowMs: Long = System.currentTimeMillis()): Config = synchronized(lock) {
        val f = File(dir, FILE_NAME)
        val text = AtomicFile.read(f)
        if (text == null) {
            // First run: write defaults so there is a file to export and edit.
            val d = Config.androidFirstRun()
            AtomicFile.write(f, d.toJson())
            remember(f, d)
            return d
        }
        val mtime = f.lastModified()
        val c = cached
        if (c != null && cachedPath == f.path && mtime == cachedMtime) return c
        val loaded = try {
            Config.fromJson(text)
        } catch (e: Exception) {
            // AND-06: keep a copy of what was there before anything can overwrite it.
            val backup = File(dir, "$FILE_NAME.corrupt-$nowMs")
            try {
                f.copyTo(backup, overwrite = true)
                lastCorruptBackup = backup.name
            } catch (io: Exception) {
                Log.w(TAG, "Could not back up unreadable config.json: ${io.message}")
            }
            Log.w(TAG, "config.json unreadable, using defaults; copy saved as ${backup.name}: ${e.message}")
            if (c != null && cachedPath == f.path) c else Config.androidFirstRun()
        }
        remember(f, loaded)
        loaded
    }

    internal fun saveIn(dir: File, config: Config) = synchronized(lock) {
        val f = File(dir, FILE_NAME)
        AtomicFile.write(f, config.toJson())
        remember(f, config)
        Log.i(TAG, "Config saved: times=${config.pillTimes}")
    }

    private fun remember(f: File, c: Config) {
        cached = c
        cachedPath = f.path
        cachedMtime = f.lastModified()
    }

    /** Reads a config.json chosen with the Storage Access Framework. Throws on invalid JSON. */
    fun importFrom(context: Context, uri: Uri): Config {
        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: throw IllegalArgumentException("Could not open the selected file")
        val cfg = Config.fromJson(text)
        save(context, cfg)
        return cfg
    }

    fun exportTo(context: Context, uri: Uri) {
        val text = current(context).toJson()
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            ?: throw IllegalArgumentException("Could not open the destination file")
    }
}

/**
 * Crash-safe file writes (AND-05): androidx [androidx.core.util.AtomicFile] writes a side
 * file, fsyncs it, then renames it over the target. Reads go through the same class so a
 * leftover side file from an interrupted write is cleaned up first.
 */
object AtomicFile {
    fun write(target: File, text: String) {
        target.parentFile?.mkdirs()
        val af = androidx.core.util.AtomicFile(target)
        val out = af.startWrite()
        try {
            out.write(text.toByteArray(Charsets.UTF_8))
            af.finishWrite(out)
        } catch (e: Exception) {
            af.failWrite(out)
            throw e
        }
    }

    /** The file's text, or null if it does not exist. */
    fun read(target: File): String? =
        try {
            androidx.core.util.AtomicFile(target).readFully().toString(Charsets.UTF_8)
        } catch (e: FileNotFoundException) {
            null
        }
}
