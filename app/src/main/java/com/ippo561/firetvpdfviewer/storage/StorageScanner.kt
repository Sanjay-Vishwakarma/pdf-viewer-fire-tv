package com.ippo561.firetvpdfviewer.storage

import android.os.Environment
import java.io.File
import java.util.Locale

object StorageScanner {
    fun roots(): List<File> {
        val roots = linkedSetOf<File>()
        roots.add(Environment.getExternalStorageDirectory())
        listOf(File("/storage"), File("/mnt/media_rw"), File("/sdcard")).forEach { base ->
            if (base.exists() && base.canRead()) roots.add(base)
            base.listFiles()?.filter { it.isDirectory && it.canRead() }?.forEach { roots.add(it) }
        }
        return roots.filter { it.exists() && it.canRead() }
    }

    fun entries(dir: File): List<File> {
        val files = dir.listFiles()?.toList().orEmpty()
        val dirs = files.filter { it.isDirectory && it.canRead() && !it.name.startsWith(".") }
            .sortedBy { it.name.lowercase(Locale.US) }
        val documents = files.filter {
            it.isFile && (it.extension.equals("pdf", ignoreCase = true) ||
                it.extension.equals("epub", ignoreCase = true))
        }
            .sortedBy { it.name.lowercase(Locale.US) }
        val parent = if (dir.parentFile != null) listOf(File(dir, "..")) else emptyList()
        return parent + dirs + documents
    }
}
