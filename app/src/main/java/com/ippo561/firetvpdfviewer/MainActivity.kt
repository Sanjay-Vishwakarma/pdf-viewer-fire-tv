package com.ippo561.firetvpdfviewer

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.ippo561.firetvpdfviewer.storage.RecentPdfStore
import com.ippo561.firetvpdfviewer.storage.StorageScanner
import com.ippo561.firetvpdfviewer.ui.RemoteTextButton
import com.ippo561.firetvpdfviewer.ui.browserRow
import com.ippo561.firetvpdfviewer.ui.chip
import com.ippo561.firetvpdfviewer.ui.dp
import com.ippo561.firetvpdfviewer.ui.label
import com.ippo561.firetvpdfviewer.ui.overlayAction
import com.ippo561.firetvpdfviewer.ui.sectionTitle
import com.ippo561.firetvpdfviewer.viewer.PdfPageView
import java.io.File

class MainActivity : ComponentActivity() {
    private lateinit var root: FrameLayout
    private lateinit var recentStore: RecentPdfStore
    private var browserDir: File = Environment.getExternalStorageDirectory()
    private var currentFile: File? = null
    private var viewer: PdfPageView? = null
    private var overlay: LinearLayout? = null
    private var overlayHeader: RemoteTextButton? = null
    private var firstOverlayAction: RemoteTextButton? = null
    private var isViewerOpen = false
    private var openedFromExternalApp = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        recentStore = RecentPdfStore(this)
        root = FrameLayout(this)
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = handleBackPressed()
        })
        intent?.data?.takeIf { intent?.action == Intent.ACTION_VIEW }?.let {
            openedFromExternalApp = true
            openPdf(it)
        } ?: run {
            showBrowser()
            requestStorageAccessIfNeeded()
        }
    }

    override fun onDestroy() {
        viewer?.closeDocument()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val pdfView = viewer ?: return super.onKeyDown(keyCode, event)
        if (!isViewerOpen) return super.onKeyDown(keyCode, event)

        if (overlay?.visibility == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                hideOverlay()
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                hideOverlay()
                pdfView.panVertical(-1)
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                hideOverlay()
                pdfView.panVertical(1)
                return true
            }
            if (currentFocus is RemoteTextButton) return super.onKeyDown(keyCode, event)
            firstOverlayAction?.requestFocus()
            return true
        }

        return when (keyCode) {
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                showOverlay()
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                pdfView.panOrPreviousPage()
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                pdfView.panOrNextPage()
                true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                pdfView.panVertical(-1)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                pdfView.panVertical(1)
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    private fun handleBackPressed() {
        if (isViewerOpen) {
            if (overlay?.visibility == View.VISIBLE) hideOverlay() else closeViewer()
        } else if (browserDir.parentFile != null && browserDir != Environment.getExternalStorageDirectory()) {
            browserDir = browserDir.parentFile ?: browserDir
            showBrowser()
        } else {
            finish()
        }
    }

    private fun requestStorageAccessIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                })
            }.onFailure {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 10)
        }
    }

    private fun showBrowser() {
        isViewerOpen = false
        overlay = null
        overlayHeader = null
        firstOverlayAction = null
        root.removeAllViews()
        root.setBackgroundColor(Color.rgb(12, 16, 22))

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(32), dp(24), dp(32), dp(24))
        }
        root.addView(page, FrameLayout.LayoutParams(-1, -1))
        page.addView(label("Fire TV PDF Viewer", 28, Color.WHITE, bold = true))
        page.addView(label(browserDir.absolutePath, 15, Color.rgb(170, 184, 204)))
        page.addView(sectionTitle("Recent files"))
        page.addView(recentFilesRow())
        page.addView(sectionTitle("Storage roots"))
        page.addView(storageRootsRow())
        page.addView(sectionTitle("Folders and PDFs"))

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        addBrowserEntries(list)
    }

    private fun addBrowserEntries(list: LinearLayout) {
        val entries = StorageScanner.entries(browserDir)
        if (entries.isEmpty()) {
            list.addView(label("No folders or PDF files found here.", 18, Color.rgb(210, 218, 232)))
            return
        }
        entries.forEachIndexed { index, file ->
            val prefix = when {
                file.name == ".." -> "../"
                file.isDirectory -> "[DIR] "
                else -> "[PDF] "
            }
            val row = browserRow(prefix + file.name)
            row.setOnClickListener { openBrowserEntry(file) }
            list.addView(row)
            if (index == 0) row.requestFocus()
        }
    }

    private fun openBrowserEntry(file: File) {
        when {
            file.name == ".." -> {
                browserDir = browserDir.parentFile ?: browserDir
                showBrowser()
            }
            file.isDirectory -> {
                browserDir = file
                showBrowser()
            }
            else -> openPdf(file, recentStore.savedPage(file))
        }
    }

    private fun recentFilesRow(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val recent = recentStore.read()
        if (recent.isEmpty()) {
            row.addView(label("No recent PDFs yet", 17, Color.rgb(160, 170, 185)))
        } else {
            recent.forEach { entry ->
                val file = File(entry.path)
                row.addView(chip(file.name.ifBlank { entry.path }).apply {
                    setOnClickListener { openPdf(file, entry.page) }
                })
            }
        }
        return HorizontalScrollView(this).apply { addView(row) }
    }

    private fun storageRootsRow(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        StorageScanner.roots().forEach { dir ->
            row.addView(chip(dir.absolutePath).apply {
                setOnClickListener {
                    browserDir = dir
                    showBrowser()
                }
            })
        }
        return HorizontalScrollView(this).apply { addView(row) }
    }

    private fun openPdf(file: File, page: Int) {
        if (!file.exists() || !file.canRead()) {
            Toast.makeText(this, "Cannot read ${file.name}", Toast.LENGTH_LONG).show()
            return
        }
        openPdfInternal(
            onOpen = { it.openDocument(file, page) },
            onPageChanged = { recentStore.save(file, it) },
            onOpened = {
                currentFile = file
                recentStore.save(file, it.currentPage)
            }
        )
    }

    private fun openPdf(uri: Uri) {
        openPdfInternal(
            onOpen = { it.openDocument(uri, 0) },
            onPageChanged = {},
            onOpened = { currentFile = null }
        )
    }

    private fun openPdfInternal(
        onOpen: (PdfPageView) -> Unit,
        onPageChanged: (Int) -> Unit,
        onOpened: (PdfPageView) -> Unit
    ) {
        root.removeAllViews()
        root.setBackgroundColor(Color.BLACK)
        val pdfView = PdfPageView(this).apply { this.onPageChanged = onPageChanged }
        try {
            onOpen(pdfView)
        } catch (error: Exception) {
            Toast.makeText(this, "Failed to open PDF: ${error.message}", Toast.LENGTH_LONG).show()
            showBrowser()
            return
        }

        onOpened(pdfView)
        viewer = pdfView
        isViewerOpen = true
        root.addView(pdfView, FrameLayout.LayoutParams(-1, -1))
        root.addView(buildOverlay(), FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        overlay?.visibility = View.GONE
        pdfView.requestFocus()
    }

    private fun closeViewer() {
        viewer?.closeDocument()
        viewer = null
        currentFile = null
        if (openedFromExternalApp) {
            finish()
        } else {
            showBrowser()
        }
    }

    private fun buildOverlay(): LinearLayout {
        return LinearLayout(this).apply {
            this@MainActivity.overlay = this
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(16))
            setBackgroundColor(Color.argb(240, 12, 17, 25))
            overlayHeader = overlayAction("Tools") { }.apply {
                isClickable = false
                isFocusable = true
            }
            addView(overlayHeader)
            addOverlayAction("- Zoom") { viewer?.zoomOut() }
            addOverlayAction("+ Zoom") { viewer?.zoomIn() }
            addOverlayAction("Fit") { viewer?.toggleFitMode() }
            addOverlayAction("2 Page") { viewer?.toggleTwoPageMode() }
            addOverlayAction("Jump") { showJumpDialog() }
            addOverlayAction("Rotate") { viewer?.rotateClockwise() }
            addOverlayAction("Night") { viewer?.toggleNightMode() }
            addOverlayAction("Back") { closeViewer() }
        }
    }

    private fun LinearLayout.addOverlayAction(text: String, action: () -> Unit) {
        val button = overlayAction(text) { action() }
        if (firstOverlayAction == null) firstOverlayAction = button
        addView(button)
    }

    private fun showJumpDialog() {
        val pdfView = viewer ?: return
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "1-${pdfView.pageCount}"
            setText((pdfView.currentPage + 1).toString())
            selectAll()
        }
        AlertDialog.Builder(this)
            .setTitle("Jump to page")
            .setView(input)
            .setPositiveButton("Go") { _, _ -> input.text.toString().toIntOrNull()?.let { pdfView.goToPage(it - 1) } }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { firstOverlayAction?.requestFocus() }
            .show()
    }

    private fun showOverlay() {
        overlay?.visibility = View.VISIBLE
        overlayHeader?.post { overlayHeader?.requestFocus() }
    }

    private fun hideOverlay() {
        overlay?.visibility = View.GONE
        viewer?.requestFocus()
    }
}
