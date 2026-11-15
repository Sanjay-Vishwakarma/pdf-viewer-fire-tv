package com.ippo561.firetvpdfviewer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.ippo561.firetvpdfviewer.storage.RecentPdfStore
import com.ippo561.firetvpdfviewer.ui.HomeScreen
import com.ippo561.firetvpdfviewer.viewer.ViewerScreen
import java.io.File

class MainActivity : ComponentActivity(), HomeScreen.Listener, ViewerScreen.Listener {

    private lateinit var root: FrameLayout
    private lateinit var recentStore: RecentPdfStore
    private var home: HomeScreen? = null
    private var viewer: ViewerScreen? = null
    private var viewerFile: File? = null
    private var openedFromExternalApp = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recentStore = RecentPdfStore(this)
        root = FrameLayout(this)
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = handleBack()
        })

        val data = intent?.data
        if (intent?.action == Intent.ACTION_VIEW && data != null) {
            openedFromExternalApp = true
            openUri(data)
        } else {
            ensureHome()
            requestLegacyPermissionIfNeeded()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val data = intent.data
        if (intent.action == Intent.ACTION_VIEW && data != null) openUri(data)
    }

    override fun onResume() {
        super.onResume()
        // Picks up newly granted permission and refreshed "continue reading" cards.
        if (viewer == null) home?.refresh()
    }

    override fun onDestroy() {
        viewer?.destroy()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val screen = viewer
        if (screen != null && screen.onKeyDown(keyCode, event)) return true
        return super.onKeyDown(keyCode, event)
    }

    private fun handleBack() {
        val screen = viewer
        if (screen != null) {
            if (!screen.onBackPressed()) closeViewer()
            return
        }
        if (home?.goUp() != true) finish()
    }

    // ---- home ----

    private fun ensureHome(): HomeScreen {
        home?.let { return it }
        val screen = HomeScreen(this, root, recentStore, this)
        root.addView(screen.view, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        home = screen
        screen.refresh()
        return screen
    }

    override fun onOpenPdf(file: File, page: Int) {
        if (!file.isFile || !file.canRead()) {
            Toast.makeText(this, "Cannot read ${file.name}", Toast.LENGTH_LONG).show()
            return
        }
        viewerFile = file
        openViewer(file.name, page) { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }
    }

    override fun onGrantStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appSpecific = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
            runCatching { startActivity(appSpecific) }.onFailure {
                runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                    .onFailure { Toast.makeText(this, "Open Settings > Apps > PDF Viewer > Permissions", Toast.LENGTH_LONG).show() }
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), PERMISSION_REQUEST)
        }
    }

    /** On Android 6-10 the runtime permission dialog is quick, so ask straight away. */
    private fun requestLegacyPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.M until Build.VERSION_CODES.R &&
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), PERMISSION_REQUEST)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST) home?.refresh()
    }

    // ---- viewer ----

    private fun openUri(uri: Uri) {
        viewerFile = null
        val name = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "PDF"
        openViewer(name, 0) {
            contentResolver.openFileDescriptor(uri, "r") ?: error("Unable to open document")
        }
    }

    private fun openViewer(title: String, page: Int, opener: () -> ParcelFileDescriptor) {
        viewer?.let { existing ->
            existing.destroy()
            root.removeView(existing.view)
        }
        home?.view?.visibility = View.GONE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val screen = ViewerScreen(this, root, this)
        viewer = screen
        root.addView(screen.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        screen.open(title, page, opener)
    }

    private fun closeViewer() {
        val screen = viewer ?: return
        viewer = null
        viewerFile = null
        screen.destroy()
        root.removeView(screen.view)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (openedFromExternalApp && home == null) {
            finish()
            return
        }
        val homeScreen = ensureHome()
        homeScreen.view.visibility = View.VISIBLE
        homeScreen.refresh()
    }

    override fun onCloseRequested() = closeViewer()

    override fun onOpenFailed(error: Throwable) {
        Toast.makeText(this, "Could not open PDF: ${error.message ?: error.javaClass.simpleName}", Toast.LENGTH_LONG).show()
        closeViewer()
    }

    override fun onPageChanged(page: Int, pageCount: Int) {
        viewerFile?.let { recentStore.save(it, page, pageCount) }
    }

    private companion object {
        const val PERMISSION_REQUEST = 10
    }
}
