package com.ippo561.firetvpdfviewer.viewer

import android.app.Activity
import android.app.AlertDialog
import android.os.ParcelFileDescriptor
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.ippo561.firetvpdfviewer.R
import com.ippo561.firetvpdfviewer.Threads
import com.ippo561.firetvpdfviewer.ui.addChip
import com.ippo561.firetvpdfviewer.ui.dp
import com.ippo561.firetvpdfviewer.ui.fadeIn
import com.ippo561.firetvpdfviewer.ui.fadeOut

/**
 * Full-screen reader: the page view plus a bottom toolbar that slides in on OK/Menu.
 * Remote keys are routed here from the activity so behaviour is identical on every remote.
 */
class ViewerScreen(
    private val activity: Activity,
    parent: ViewGroup,
    private val listener: Listener
) : PdfPageView.Listener {

    interface Listener {
        fun onCloseRequested()
        fun onOpenFailed(error: Throwable)
        fun onPageChanged(page: Int, pageCount: Int)
    }

    val view: FrameLayout = LayoutInflater.from(activity).inflate(R.layout.screen_viewer, parent, false) as FrameLayout
    private val pdf = PdfPageView(activity).also {
        it.listener = this
        view.addView(it, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
    private val toolbar: View = view.findViewById(R.id.toolbar)
    private val actions: LinearLayout = view.findViewById(R.id.toolbarActions)
    private val title: TextView = view.findViewById(R.id.toolbarTitle)
    private val pageInfo: TextView = view.findViewById(R.id.toolbarPage)
    private val hint: View = view.findViewById(R.id.hint)
    private val loadingBox: View = view.findViewById(R.id.loadingBox)

    private lateinit var fitButton: TextView
    private lateinit var twoPageButton: TextView
    private lateinit var nightButton: TextView
    private var firstAction: View? = null
    private var toolbarVisible = false
    private val hideHint = Runnable { hint.fadeOut(300) }

    init {
        buildToolbar()
    }

    fun open(documentTitle: String, startPage: Int, opener: () -> ParcelFileDescriptor) {
        title.text = documentTitle
        loadingBox.visibility = View.VISIBLE
        pdf.open(startPage, opener)
        pdf.requestFocus()
    }

    fun destroy() {
        Threads.main.removeCallbacks(hideHint)
        pdf.close()
    }

    // ---- PdfPageView.Listener ----

    override fun onDocumentOpened(pageCount: Int) {
        loadingBox.fadeOut(150)
        hint.fadeIn(200)
        Threads.main.postDelayed(hideHint, HINT_MS)
        refreshLabels()
        listener.onPageChanged(pdf.currentPage, pageCount)
    }

    override fun onDocumentFailed(error: Throwable) {
        loadingBox.visibility = View.GONE
        listener.onOpenFailed(error)
    }

    override fun onPageChanged(page: Int) {
        refreshLabels()
        listener.onPageChanged(page, pdf.pageCount)
    }

    override fun onViewStateChanged() = refreshLabels()

    // ---- remote control ----

    /** Returns true when the key was consumed. */
    fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!pdf.isOpen) return keyCode != KeyEvent.KEYCODE_BACK

        if (toolbarVisible) {
            return when (keyCode) {
                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    hideToolbar()
                    true
                }
                else -> false // left/right/OK move between and activate the buttons
            }
        }

        val repeat = event.repeatCount > 0
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (!repeat) showToolbar()
            KeyEvent.KEYCODE_DPAD_LEFT -> pdf.moveLeft(repeat)
            KeyEvent.KEYCODE_DPAD_RIGHT -> pdf.moveRight(repeat)
            KeyEvent.KEYCODE_DPAD_UP -> pdf.moveUp(repeat)
            KeyEvent.KEYCODE_DPAD_DOWN -> pdf.moveDown(repeat)
            KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_CHANNEL_UP,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> pdf.previousPage()
            KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_CHANNEL_DOWN,
            KeyEvent.KEYCODE_MEDIA_NEXT -> pdf.nextPage()
            KeyEvent.KEYCODE_MEDIA_REWIND -> pdf.skipPages(-10)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> pdf.skipPages(10)
            else -> return false
        }
        return true
    }

    /** Back closes the toolbar first; returns false when the screen itself should close. */
    fun onBackPressed(): Boolean {
        if (toolbarVisible) {
            hideToolbar()
            return true
        }
        return false
    }

    // ---- toolbar ----

    private fun buildToolbar() {
        fun add(text: CharSequence, keepOpen: Boolean = true, action: () -> Unit): TextView {
            val chip = actions.addChip(text) {
                action()
                if (!keepOpen) hideToolbar()
            }
            if (firstAction == null) firstAction = chip
            return chip
        }
        add(activity.getString(R.string.toolbar_zoom_out)) { pdf.zoomOut() }
        add(activity.getString(R.string.toolbar_zoom_in)) { pdf.zoomIn() }
        fitButton = add(activity.getString(R.string.toolbar_fit_width)) { pdf.toggleFitMode() }
        twoPageButton = add(activity.getString(R.string.toolbar_two_pages_off)) { pdf.toggleTwoPage() }
        add(activity.getString(R.string.toolbar_go_to)) { showJumpDialog() }
        add(activity.getString(R.string.toolbar_rotate)) { pdf.rotateClockwise() }
        nightButton = add(activity.getString(R.string.toolbar_night_off)) { pdf.toggleNightMode() }
        add(activity.getString(R.string.toolbar_close), keepOpen = false) { listener.onCloseRequested() }
    }

    private fun refreshLabels() {
        pageInfo.text = pdf.statusText()
        fitButton.text = activity.getString(if (pdf.fitWidth) R.string.toolbar_fit_width else R.string.toolbar_fit_page)
        twoPageButton.text = activity.getString(if (pdf.twoPage) R.string.toolbar_two_pages_on else R.string.toolbar_two_pages_off)
        nightButton.text = activity.getString(if (pdf.nightMode) R.string.toolbar_night_on else R.string.toolbar_night_off)
    }

    private fun showToolbar() {
        if (toolbarVisible) return
        toolbarVisible = true
        Threads.main.removeCallbacks(hideHint)
        hint.fadeOut(120)
        refreshLabels()
        toolbar.animate().cancel()
        toolbar.translationY = activity.dp(32).toFloat()
        toolbar.alpha = 0f
        toolbar.visibility = View.VISIBLE
        toolbar.animate().translationY(0f).alpha(1f).setDuration(170).withEndAction(null).start()
        pdf.isFocusable = false // keep D-pad focus inside the toolbar
        firstAction?.requestFocus()
    }

    private fun hideToolbar() {
        if (!toolbarVisible) return
        toolbarVisible = false
        toolbar.animate().cancel()
        toolbar.animate().translationY(activity.dp(32).toFloat()).alpha(0f).setDuration(140).withEndAction {
            if (!toolbarVisible) toolbar.visibility = View.GONE
        }.start()
        pdf.isFocusable = true
        pdf.requestFocus()
    }

    private fun showJumpDialog() {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            hint = "1 – ${pdf.pageCount}"
            textSize = 22f
            gravity = Gravity.CENTER
            setText((pdf.currentPage + 1).toString())
            selectAll()
        }
        val container = FrameLayout(activity).apply {
            val pad = activity.dp(24)
            setPadding(pad, activity.dp(8), pad, 0)
            addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        fun go() {
            input.text.toString().toIntOrNull()?.let { pdf.goToPage(it - 1) }
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.jump_title)
            .setView(container)
            .setPositiveButton(R.string.jump_go) { _, _ -> go() }
            .setNegativeButton(R.string.jump_cancel, null)
            .setOnDismissListener { if (toolbarVisible) firstAction?.requestFocus() }
            .create()
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                go()
                dialog.dismiss()
                true
            } else {
                false
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private companion object {
        const val HINT_MS = 3800L
    }
}
