package com.ippo561.firetvpdfviewer.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.ippo561.firetvpdfviewer.R
import com.ippo561.firetvpdfviewer.Threads
import com.ippo561.firetvpdfviewer.storage.Entry
import com.ippo561.firetvpdfviewer.storage.EntryKind
import com.ippo561.firetvpdfviewer.storage.RecentPdf
import com.ippo561.firetvpdfviewer.storage.RecentPdfStore
import com.ippo561.firetvpdfviewer.storage.StorageRoot
import com.ippo561.firetvpdfviewer.storage.StorageScanner
import java.io.File

/**
 * The file browser. All disk access happens on [Threads.io]; the view only
 * binds results, so navigation feels instant even on slow storage.
 */
class HomeScreen(
    private val context: Context,
    parent: ViewGroup,
    private val recentStore: RecentPdfStore,
    private val listener: Listener
) {
    interface Listener {
        fun onOpenPdf(file: File, page: Int)
        fun onGrantStorageAccess()
    }

    private enum class Focus { NONE, FIRST, REMEMBERED, NAMED }

    val view: View = LayoutInflater.from(context).inflate(R.layout.screen_home, parent, false)

    private val pathView: TextView = view.findViewById(R.id.homePath)
    private val recentTitle: TextView = view.findViewById(R.id.recentTitle)
    private val recentList: RecyclerView = view.findViewById(R.id.recentList)
    private val locationsRow: LinearLayout = view.findViewById(R.id.locationsRow)
    private val filesTitle: TextView = view.findViewById(R.id.filesTitle)
    private val filesCount: TextView = view.findViewById(R.id.filesCount)
    private val fileList: RecyclerView = view.findViewById(R.id.fileList)
    private val stateBox: View = view.findViewById(R.id.stateBox)
    private val stateIcon: ImageView = view.findViewById(R.id.stateIcon)
    private val stateTitle: TextView = view.findViewById(R.id.stateTitle)
    private val stateBody: TextView = view.findViewById(R.id.stateBody)
    private val stateAction: TextView = view.findViewById(R.id.stateAction)
    private val loading: ProgressBar = view.findViewById(R.id.loading)

    private val recentAdapter = RecentAdapter { recent -> listener.onOpenPdf(recent.file, recent.page) }
    private val fileAdapter = FileAdapter(
        onClick = ::openEntry,
        onFocused = { position -> focusMemory[currentDir.absolutePath] = position }
    )

    var currentDir: File = Environment.getExternalStorageDirectory()
        private set
    private val rootDir: File get() = Environment.getExternalStorageDirectory()

    private var loadToken = 0
    private var firstLoad = true
    private var knownRoots: List<StorageRoot> = emptyList()
    private val focusMemory = HashMap<String, Int>()

    init {
        recentList.layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
        recentList.adapter = recentAdapter
        recentList.itemAnimator = null
        fileList.layoutManager = LinearLayoutManager(context)
        fileList.adapter = fileAdapter
        fileList.itemAnimator = null
        fileList.setItemViewCacheSize(12)
        stateAction.onFocusChangeListener = FocusScale
    }

    fun hasStoragePermission(): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ->
            context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        else -> true
    }

    /** Initial load, or a reload after the viewer closes / permission changes. Keeps the current focus. */
    fun refresh() = load(if (firstLoad) Focus.FIRST else Focus.NONE)

    fun navigateTo(dir: File) {
        currentDir = dir
        load(Focus.REMEMBERED)
    }

    /** Goes to the parent folder, landing focus on the folder we came from. Returns false at the top. */
    fun goUp(): Boolean {
        val parent = currentDir.parentFile ?: return false
        val here = currentDir.absolutePath
        if (here == rootDir.absolutePath || knownRoots.any { it.dir.absolutePath == here }) return false
        if (!parent.canRead()) return false
        pendingFocusName = currentDir.name
        currentDir = parent
        load(Focus.NAMED)
        return true
    }

    private var pendingFocusName: String? = null

    private fun openEntry(entry: Entry) {
        when (entry.kind) {
            EntryKind.PARENT -> {
                pendingFocusName = currentDir.name
                currentDir = entry.file
                load(Focus.NAMED)
            }
            EntryKind.FOLDER -> navigateTo(entry.file)
            EntryKind.PDF -> listener.onOpenPdf(entry.file, recentStore.savedPage(entry.file))
        }
    }

    private fun load(focus: Focus) {
        val token = ++loadToken
        val target = currentDir
        pathView.text = StorageScanner.displayPath(target)
        filesTitle.text = if (target.absolutePath == rootDir.absolutePath) {
            context.getString(R.string.section_files)
        } else {
            "${context.getString(R.string.section_files)}  ·  ${StorageScanner.displayName(target)}"
        }
        if (fileAdapter.itemCount == 0) loading.visibility = View.VISIBLE

        Threads.io.execute {
            val granted = hasStoragePermission()
            val recents = recentStore.read()
            val roots = StorageScanner.roots()
            val entries = StorageScanner.entries(target)
            Threads.main.post {
                if (token != loadToken) return@post
                bind(granted, recents, roots, entries, focus)
            }
        }
    }

    private fun bind(granted: Boolean, recents: List<RecentPdf>, roots: List<StorageRoot>, entries: List<Entry>, focus: Focus) {
        loading.visibility = View.GONE

        val showRecents = recents.isNotEmpty()
        recentTitle.visibility = if (showRecents) View.VISIBLE else View.GONE
        recentList.visibility = if (showRecents) View.VISIBLE else View.GONE
        recentAdapter.submit(recents)

        bindRoots(roots)
        fileAdapter.submit(entries)

        val folders = entries.count { it.kind == EntryKind.FOLDER }
        val pdfs = entries.count { it.kind == EntryKind.PDF }
        filesCount.text = buildString {
            if (folders > 0) append(if (folders == 1) "1 folder" else "$folders folders")
            if (folders > 0 && pdfs > 0) append("  ·  ")
            if (pdfs > 0) append(if (pdfs == 1) "1 PDF" else "$pdfs PDFs")
        }

        val hasContent = entries.any { it.kind != EntryKind.PARENT }
        when {
            !granted && !hasContent -> showState(
                R.drawable.ic_lock,
                context.getString(R.string.permission_title),
                context.getString(R.string.permission_body),
                context.getString(R.string.permission_action)
            ) { listener.onGrantStorageAccess() }
            !hasContent -> showState(
                R.drawable.ic_folder,
                context.getString(R.string.empty_folder_title),
                context.getString(R.string.empty_folder_body),
                null,
                null
            )
            else -> stateBox.visibility = View.GONE
        }

        applyFocus(focus, showRecents, hasContent, granted)
        firstLoad = false
    }

    private fun bindRoots(roots: List<StorageRoot>) {
        if (roots != knownRoots) {
            knownRoots = roots
            locationsRow.removeAllViews()
            roots.forEach { root ->
                locationsRow.addChip(root.label, R.drawable.ic_storage) { navigateTo(root.dir) }.tag = root
            }
        }
        val current = currentDir.absolutePath
        for (i in 0 until locationsRow.childCount) {
            val chip = locationsRow.getChildAt(i)
            val root = chip.tag as? StorageRoot ?: continue
            val rootPath = root.dir.absolutePath
            chip.isSelected = current == rootPath || current.startsWith("$rootPath/")
        }
    }

    private fun showState(iconRes: Int, title: String, body: String, action: String?, onAction: (() -> Unit)?) {
        stateIcon.setImageResource(iconRes)
        stateTitle.text = title
        stateBody.text = body
        if (action != null && onAction != null) {
            stateAction.text = action
            stateAction.visibility = View.VISIBLE
            stateAction.setOnClickListener { onAction() }
        } else {
            stateAction.visibility = View.GONE
            stateAction.setOnClickListener(null)
        }
        stateBox.visibility = View.VISIBLE
    }

    private fun applyFocus(focus: Focus, showRecents: Boolean, hasContent: Boolean, granted: Boolean) {
        if (focus == Focus.NONE && view.findFocus() != null) return

        if (!granted && !hasContent && stateAction.visibility == View.VISIBLE) {
            stateAction.requestFocus()
            return
        }

        when (focus) {
            Focus.NAMED -> {
                val name = pendingFocusName
                pendingFocusName = null
                val index = if (name != null) fileAdapter.indexOf { it.kind != EntryKind.PARENT && it.file.name == name } else -1
                if (!focusFile(if (index >= 0) index else fileAdapter.firstContentIndex())) focusFallback(showRecents)
            }
            Focus.REMEMBERED -> {
                val remembered = focusMemory[currentDir.absolutePath]
                val index = if (remembered != null && remembered < fileAdapter.itemCount) remembered else fileAdapter.firstContentIndex()
                if (!focusFile(index)) focusFallback(showRecents)
            }
            Focus.FIRST, Focus.NONE -> {
                if (showRecents) {
                    focusRecent()
                } else if (!focusFile(fileAdapter.firstContentIndex())) {
                    focusFallback(false)
                }
            }
        }
    }

    private fun focusRecent() {
        recentList.scrollToPosition(0)
        afterNextLayout(recentList) {
            recentList.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() ?: recentList.requestFocus()
        }
    }

    private fun focusFile(index: Int): Boolean {
        if (index < 0 || index >= fileAdapter.itemCount) return false
        (fileList.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, context.dp(120))
        afterNextLayout(fileList) {
            val holder = fileList.findViewHolderForAdapterPosition(index)
            if (holder != null) holder.itemView.requestFocus() else fileList.requestFocus()
        }
        return true
    }

    /** Runs [action] right after the list has measured and laid out its (new) children. */
    private fun afterNextLayout(list: RecyclerView, action: () -> Unit) {
        list.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                list.viewTreeObserver.removeOnPreDrawListener(this)
                action()
                return true
            }
        })
        list.invalidate()
    }

    private fun focusFallback(showRecents: Boolean) {
        if (showRecents) {
            focusRecent()
        } else if (locationsRow.childCount > 0) {
            locationsRow.getChildAt(0).requestFocus()
        }
    }
}
