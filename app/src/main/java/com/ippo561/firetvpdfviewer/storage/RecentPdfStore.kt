package com.ippo561.firetvpdfviewer.storage

import android.content.Context
import com.ippo561.firetvpdfviewer.Threads
import java.io.File

data class RecentPdf(val path: String, val page: Int, val pageCount: Int, val openedAt: Long) {
    val file: File get() = File(path)
    val name: String get() = file.name.ifBlank { path }

    /** 0..1 reading progress, or null when the page count is unknown. */
    val progress: Float?
        get() = if (pageCount > 0) ((page + 1).toFloat() / pageCount).coerceIn(0f, 1f) else null
}

/**
 * Remembers the last opened PDFs and the page the reader stopped at.
 *
 * Writes are serialised on [Threads.io] so the UI thread never touches disk.
 * Storage format: one entry per line, `page<TAB>pageCount<TAB>openedAt<TAB>path`.
 * The legacy `page|path` format from version 1.0 is still read.
 */
class RecentPdfStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("pdf_viewer_state", Context.MODE_PRIVATE)
    private val lock = Any()

    /** Safe to call from any thread; the write happens in the background. */
    fun save(file: File, page: Int, pageCount: Int) {
        val path = file.absolutePath
        val now = System.currentTimeMillis()
        Threads.io.execute {
            synchronized(lock) {
                val others = readRaw().filter { it.path != path }
                val updated = listOf(RecentPdf(path, page, pageCount, now)) + others
                val encoded = updated.take(MAX_ENTRIES).joinToString("\n") {
                    "${it.page}\t${it.pageCount}\t${it.openedAt}\t${it.path}"
                }
                prefs.edit().putString(KEY, encoded).apply()
            }
        }
    }

    fun savedPage(file: File): Int = readRaw().firstOrNull { it.path == file.absolutePath }?.page ?: 0

    /** Call from a background thread: it checks that each file still exists. */
    fun read(): List<RecentPdf> = synchronized(lock) {
        readRaw().filter { File(it.path).isFile }.take(MAX_ENTRIES)
    }

    private fun readRaw(): List<RecentPdf> {
        return prefs.getString(KEY, "").orEmpty()
            .lineSequence()
            .mapNotNull(::parseLine)
            .toList()
    }

    private fun parseLine(line: String): RecentPdf? {
        if (line.isBlank()) return null
        val parts = line.split('\t')
        if (parts.size >= 4) {
            val path = parts.subList(3, parts.size).joinToString("\t")
            return RecentPdf(
                path = path,
                page = parts[0].toIntOrNull() ?: 0,
                pageCount = parts[1].toIntOrNull() ?: 0,
                openedAt = parts[2].toLongOrNull() ?: 0L
            )
        }
        // Legacy "page|path"
        val split = line.indexOf('|')
        if (split <= 0) return null
        return RecentPdf(line.substring(split + 1), line.substring(0, split).toIntOrNull() ?: 0, 0, 0L)
    }

    private companion object {
        const val KEY = "recent"
        const val MAX_ENTRIES = 12
    }
}
