package com.pillreminder.android.config

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File

/** `config.json` in the app's private files dir. Mirrors `Config.current()` / `save()` on macOS. */
object ConfigStore {
    private const val TAG = "ConfigStore"
    const val FILE_NAME = "config.json"

    private val lock = Any()
    private var cached: Config? = null
    private var cachedMtime: Long = -1

    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun current(context: Context): Config = synchronized(lock) {
        val f = file(context)
        if (!f.exists()) {
            // First run: write defaults so there is a file to export and edit.
            val d = Config.androidFirstRun()
            AtomicFile.write(f, d.toJson())
            cached = d
            cachedMtime = f.lastModified()
            return d
        }
        val mtime = f.lastModified()
        val c = cached
        if (c != null && mtime == cachedMtime) return c
        val loaded = try {
            Config.fromJson(f.readText())
        } catch (e: Exception) {
            Log.w(TAG, "config.json unreadable, using defaults: ${e.message}")
            c ?: Config.androidFirstRun()
        }
        cached = loaded
        cachedMtime = mtime
        loaded
    }

    fun save(context: Context, config: Config) = synchronized(lock) {
        val f = file(context)
        AtomicFile.write(f, config.toJson())
        cached = config
        cachedMtime = f.lastModified()
        Log.i(TAG, "Config saved: times=${config.pillTimes}")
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

/** Write-then-rename so a crash mid-write never leaves a truncated file. */
object AtomicFile {
    fun write(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
    }
}
