package com.ippo561.firetvpdfviewer.storage

import android.content.Context
import java.io.File

data class RecentPdf(val path: String, val page: Int)

class RecentPdfStore(context: Context) {
    private val prefs = context.getSharedPreferences("pdf_viewer_state", Context.MODE_PRIVATE)

    fun save(file: File, page: Int) {
        val updated = listOf(RecentPdf(file.absolutePath, page)) + read().filter { it.path != file.absolutePath }
        val encoded = updated.take(10).joinToString("\n") { "${it.page}|${it.path}" }
        prefs.edit().putString("recent", encoded).apply()
    }

    fun savedPage(file: File): Int = read().firstOrNull { it.path == file.absolutePath }?.page ?: 0

    fun read(): List<RecentPdf> {
        return prefs.getString("recent", "").orEmpty()
            .lineSequence()
            .mapNotNull { line ->
                val split = line.indexOf('|')
                if (split <= 0) return@mapNotNull null
                RecentPdf(line.substring(split + 1), line.substring(0, split).toIntOrNull() ?: 0)
            }
            .filter { File(it.path).exists() }
            .take(10)
            .toList()
    }
}
