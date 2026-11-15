package com.ippo561.firetvpdfviewer.storage

import android.os.Environment
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

enum class EntryKind { PARENT, FOLDER, PDF }

data class Entry(val file: File, val kind: EntryKind, val title: String, val meta: String)

data class StorageRoot(val dir: File, val label: String)

/** All functions here touch the disk; call them from [com.ippo561.firetvpdfviewer.Threads.io]. */
object StorageScanner {
    private val primary: File get() = Environment.getExternalStorageDirectory()

    fun roots(): List<StorageRoot> {
        val seen = HashSet<String>()
        val roots = ArrayList<StorageRoot>()

        fun add(dir: File, label: String) {
            if (!dir.isDirectory || !dir.canRead()) return
            val key = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            if (seen.add(key)) roots.add(StorageRoot(dir, label))
        }

        add(primary, "Internal storage")
        listOf(File("/storage"), File("/mnt/media_rw")).forEach { base ->
            base.listFiles()
                ?.filter { it.isDirectory && it.name != "emulated" && it.name != "self" }
                ?.sortedBy { it.name.lowercase(Locale.US) }
                ?.forEach { add(it, it.name) }
        }
        return roots
    }

    fun entries(dir: File): List<Entry> {
        val files = dir.listFiles()?.toList().orEmpty()
        val folders = files
            .filter { it.isDirectory && it.canRead() && !it.name.startsWith(".") }
            .sortedBy { it.name.lowercase(Locale.US) }
            .map { Entry(it, EntryKind.FOLDER, it.name, "Folder") }
        val pdfs = files
            .filter { it.isFile && it.extension.equals("pdf", ignoreCase = true) }
            .sortedBy { it.name.lowercase(Locale.US) }
            .map { Entry(it, EntryKind.PDF, it.name, pdfMeta(it)) }
        val parent = dir.parentFile?.takeIf { it.canRead() }?.let { listOf(Entry(it, EntryKind.PARENT, "Up to ${displayName(it)}", it.absolutePath)) }.orEmpty()
        return parent + folders + pdfs
    }

    /** Friendly label for a path: "Internal storage/Download" instead of "/storage/emulated/0/Download". */
    fun displayPath(dir: File): String {
        val primaryPath = primary.absolutePath
        val path = dir.absolutePath
        return when {
            path == primaryPath -> "Internal storage"
            path.startsWith("$primaryPath/") -> "Internal storage" + path.removePrefix(primaryPath)
            else -> path
        }
    }

    fun displayName(dir: File): String = if (dir.absolutePath == primary.absolutePath) "Internal storage" else dir.name.ifBlank { "/" }

    private fun pdfMeta(file: File): String {
        val size = formatSize(file.length())
        val modified = file.lastModified()
        return if (modified > 0L) "$size  ·  ${dateFormat.format(Date(modified))}" else size
    }

    private val dateFormat: DateFormat by lazy { DateFormat.getDateInstance(DateFormat.MEDIUM) }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1_073_741_824L -> String.format(Locale.US, "%.1f GB", bytes / 1_073_741_824.0)
        bytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
        bytes >= 1024L -> String.format(Locale.US, "%d KB", bytes / 1024)
        else -> "$bytes B"
    }
}
