package com.ippo561.firetvpdfviewer.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.Process
import com.ippo561.firetvpdfviewer.Threads
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Everything that identifies one rendered bitmap. Also used as the cache key by the view. */
data class RenderKey(
    val page: Int,
    val zoom: Float,
    val fitWidth: Boolean,
    val twoPage: Boolean,
    val rotation: Int,
    val viewWidth: Int,
    val viewHeight: Int,
    val pixelLimit: Int
)

class RenderResult(val key: RenderKey, val bitmap: Bitmap)

/**
 * Owns the [PdfRenderer] on a dedicated thread so opening and rasterising
 * pages never blocks the UI. All callbacks are delivered on the main thread.
 *
 * A page the user has already moved away from (no longer in [wanted]) is
 * skipped before any work is done, so rapid page flipping never queues up lag.
 */
class PdfRenderWorker(private val listener: Listener) {

    interface Listener {
        fun onOpened(pageCount: Int)
        fun onOpenFailed(error: Throwable)
        fun onRendered(result: RenderResult)
        fun onRenderSkipped(key: RenderKey)
        fun onRenderFailed(key: RenderKey, error: Throwable)
    }

    private val thread = HandlerThread("pdf-render", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Threads.main

    // Worker-thread state
    private var renderer: PdfRenderer? = null
    private var descriptor: ParcelFileDescriptor? = null
    private val pageSizes = HashMap<Int, IntArray>()

    /** Keys the view still wants. Read on the worker thread right before rendering. */
    @Volatile var wanted: Set<RenderKey> = emptySet()

    @Volatile private var closed = false

    fun open(opener: () -> ParcelFileDescriptor) {
        handler.post {
            if (closed) return@post
            try {
                val fd = opener()
                descriptor = fd
                renderer = PdfRenderer(fd)
                val count = renderer?.pageCount ?: 0
                main.post { if (!closed) listener.onOpened(count) }
            } catch (error: Throwable) {
                main.post { if (!closed) listener.onOpenFailed(error) }
            }
        }
    }

    /**
     * Queues one page. The queue is FIFO; a queued page that is no longer in
     * [wanted] when its turn comes is skipped in O(1), so stale work costs nothing.
     */
    fun render(key: RenderKey) {
        if (closed) return
        handler.post { renderNow(key) }
    }

    fun close() {
        closed = true
        handler.removeCallbacksAndMessages(null)
        handler.post {
            renderer?.close()
            renderer = null
            descriptor?.close()
            descriptor = null
            pageSizes.clear()
            thread.quitSafely()
        }
    }

    // ---- worker thread ----

    private fun renderNow(key: RenderKey) {
        if (closed) return
        if (key !in wanted) {
            main.post { if (!closed) listener.onRenderSkipped(key) }
            return
        }
        val pdf = renderer ?: return
        try {
            val size = pageSize(pdf, key.page)
            val target = targetSize(key, size[0], size[1])
            val bitmap = Bitmap.createBitmap(target[0], target[1], Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            pdf.openPage(key.page).use { page ->
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
            if (closed) {
                bitmap.recycle()
                return
            }
            main.post {
                if (closed) bitmap.recycle() else listener.onRendered(RenderResult(key, bitmap))
            }
        } catch (error: Throwable) {
            main.post { if (!closed) listener.onRenderFailed(key, error) }
        }
    }

    private fun pageSize(pdf: PdfRenderer, index: Int): IntArray {
        return pageSizes.getOrPut(index) {
            pdf.openPage(index).use { page -> intArrayOf(max(1, page.width), max(1, page.height)) }
        }
    }

    /** Bitmap size in pixels for a page of [pageWidth] x [pageHeight] points under the given view settings. */
    private fun targetSize(key: RenderKey, pageWidth: Int, pageHeight: Int): IntArray {
        val rotated = key.rotation % 180 != 0
        val shownWidth = if (rotated) pageHeight else pageWidth
        val shownHeight = if (rotated) pageWidth else pageHeight
        val gap = if (key.twoPage) TWO_PAGE_GAP_FRACTION * key.viewWidth else 0f
        val availableWidth = if (key.twoPage) (key.viewWidth - gap) / 2f else key.viewWidth.toFloat()
        val fitScale = if (key.fitWidth && !key.twoPage) {
            availableWidth / shownWidth
        } else {
            min(availableWidth / shownWidth, key.viewHeight.toFloat() / shownHeight)
        }
        val scale = fitScale * key.zoom
        var width = max(1, (pageWidth * scale).roundToInt())
        var height = max(1, (pageHeight * scale).roundToInt())
        val pixels = width.toFloat() * height.toFloat()
        if (pixels > key.pixelLimit) {
            val shrink = sqrt(key.pixelLimit / pixels)
            width = max(1, (width * shrink).roundToInt())
            height = max(1, (height * shrink).roundToInt())
        }
        return intArrayOf(width, height)
    }

    companion object {
        /** Gap between the two pages in two-page mode, as a fraction of the view width. */
        const val TWO_PAGE_GAP_FRACTION = 0.015f
    }
}
