package com.ippo561.firetvpdfviewer.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws the current page(s) of a PDF. Rendering happens on [PdfRenderWorker];
 * this view only blits cached bitmaps, so D-pad input always stays responsive.
 */
class PdfPageView(context: Context) : View(context), PdfRenderWorker.Listener {

    interface Listener {
        fun onDocumentOpened(pageCount: Int)
        fun onDocumentFailed(error: Throwable)
        fun onPageChanged(page: Int)
        fun onViewStateChanged()
    }

    var listener: Listener? = null

    var currentPage: Int = 0
        private set
    var pageCount: Int = 0
        private set
    var fitWidth: Boolean = true
        private set
    var twoPage: Boolean = false
        private set
    var nightMode: Boolean = false
        private set
    val zoomPercent: Int get() = (zoomValues[zoomStep] * 100).roundToInt()
    val isOpen: Boolean get() = pageCount > 0

    private var worker: PdfRenderWorker? = null
    private val cache = HashMap<RenderKey, Bitmap>()
    private val pending = HashSet<RenderKey>()
    private val failedPages = HashSet<Int>()
    private var fallback: Bitmap? = null
    private var fallbackKey: RenderKey? = null
    private var pixelLimit = 6_000_000

    private val zoomValues = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)
    private var zoomStep = 2
    private var pageRotation = 0

    private var panX = 0f
    private var panY = 0f
    private var targetPanX = 0f
    private var targetPanY = 0f
    private var contentWidth = 0f
    private var contentHeight = 0f
    private var alignBottomOnArrive = false

    private val density = resources.displayMetrics.density
    private val pagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val placeholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 36, 46) }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 7, 11, 17) }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 15f * density
    }
    private val barTrackPaint = Paint().apply { color = Color.argb(90, 255, 255, 255) }
    private val barPaint = Paint().apply { color = Color.rgb(79, 195, 247) }
    private val spinnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(79, 195, 247)
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val tmpRect = RectF()
    private var spinnerAngle = 0f
    private var statusShownAt = 0L
    private val invertFilter = ColorMatrixColorFilter(
        ColorMatrix(
            floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    // ---- document lifecycle ----

    fun open(startPage: Int, opener: () -> ParcelFileDescriptor) {
        close()
        currentPage = max(0, startPage)
        worker = PdfRenderWorker(this).also { it.open(opener) }
    }

    fun close() {
        worker?.close()
        worker = null
        pageCount = 0
        pending.clear()
        failedPages.clear()
        clearCache(keepCurrentAsFallback = false)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        close()
    }

    override fun onOpened(pageCount: Int) {
        this.pageCount = pageCount
        currentPage = currentPage.coerceIn(0, max(0, pageCount - 1))
        if (twoPage && currentPage % 2 != 0) currentPage -= 1
        resetPan()
        showStatus()
        requestRenders()
        invalidate()
        listener?.onDocumentOpened(pageCount)
    }

    override fun onOpenFailed(error: Throwable) {
        listener?.onDocumentFailed(error)
    }

    override fun onRendered(result: RenderResult) {
        pending.remove(result.key)
        val key = result.key
        if (!matchesCurrentSettings(key) || key.page !in keepWindow()) {
            result.bitmap.recycle()
            requestRenders()
            return
        }
        cache.remove(key)?.recycle()
        cache[key] = result.bitmap
        failedPages.remove(key.page)
        if (key.page == currentPage) dropFallback()
        pruneCache()
        requestRenders()
        invalidate()
    }

    override fun onRenderSkipped(key: RenderKey) {
        pending.remove(key)
        requestRenders()
    }

    override fun onRenderFailed(key: RenderKey, error: Throwable) {
        pending.remove(key)
        if (error is OutOfMemoryError) {
            pixelLimit = max(1_500_000, pixelLimit / 2)
            clearCache(keepCurrentAsFallback = false)
        } else {
            failedPages.add(key.page)
        }
        requestRenders()
        invalidate()
    }

    // ---- navigation ----

    fun goToPage(page: Int, alignBottom: Boolean = false) {
        if (pageCount == 0) return
        var target = page.coerceIn(0, pageCount - 1)
        if (twoPage && target % 2 != 0) target -= 1
        if (target == currentPage) return
        currentPage = target
        alignBottomOnArrive = alignBottom
        dropFallback()
        resetPan()
        pruneCache()
        showStatus()
        requestRenders()
        invalidate()
        listener?.onPageChanged(currentPage)
    }

    fun nextPage(alignBottom: Boolean = false) = goToPage(currentPage + pageStep(), alignBottom)

    fun previousPage(alignBottom: Boolean = false) = goToPage(currentPage - pageStep(), alignBottom)

    fun skipPages(delta: Int) = goToPage(currentPage + delta)

    /** D-pad left: pan when zoomed past the width, otherwise previous page. */
    fun moveLeft(repeat: Boolean) {
        if (!panHorizontal(-1, repeat)) previousPage()
    }

    fun moveRight(repeat: Boolean) {
        if (!panHorizontal(1, repeat)) nextPage()
    }

    /** D-pad up: scroll up, and at the top of the page jump to the bottom of the previous one. */
    fun moveUp(repeat: Boolean) {
        if (!panVertical(-1, repeat)) {
            if (!repeat) previousPage(alignBottom = true)
        }
    }

    fun moveDown(repeat: Boolean) {
        if (!panVertical(1, repeat)) {
            if (!repeat) nextPage()
        }
    }

    private fun pageStep() = if (twoPage) 2 else 1

    private fun panHorizontal(direction: Int, repeat: Boolean): Boolean {
        val limit = maxPanX()
        if (limit <= 0f) return false
        val step = width * (if (repeat) 0.10f else 0.25f)
        val next = (targetPanX - direction * step).coerceIn(-limit, limit)
        if (abs(next - targetPanX) < 0.5f) return false
        targetPanX = next
        showStatus()
        postInvalidateOnAnimation()
        return true
    }

    private fun panVertical(direction: Int, repeat: Boolean): Boolean {
        val minPan = minPanY()
        if (minPan >= 0f) return false
        val step = height * (if (repeat) 0.10f else 0.33f)
        val next = (targetPanY - direction * step).coerceIn(minPan, 0f)
        if (abs(next - targetPanY) < 0.5f) return false
        targetPanY = next
        showStatus()
        postInvalidateOnAnimation()
        return true
    }

    // ---- view settings ----

    fun zoomIn() = setZoomStep(zoomStep + 1)

    fun zoomOut() = setZoomStep(zoomStep - 1)

    private fun setZoomStep(step: Int) {
        val next = step.coerceIn(0, zoomValues.lastIndex)
        if (next == zoomStep) return
        zoomStep = next
        settingsChanged()
    }

    fun toggleFitMode() {
        fitWidth = !fitWidth
        settingsChanged()
    }

    fun toggleTwoPage() {
        twoPage = !twoPage
        if (twoPage && currentPage % 2 != 0) currentPage -= 1
        settingsChanged()
        listener?.onPageChanged(currentPage)
    }

    fun rotateClockwise() {
        pageRotation = (pageRotation + 90) % 360
        settingsChanged()
    }

    fun toggleNightMode() {
        nightMode = !nightMode
        val filter = if (nightMode) invertFilter else null
        pagePaint.colorFilter = filter
        fallbackPaint.colorFilter = filter
        invalidate()
        listener?.onViewStateChanged()
    }

    private fun settingsChanged() {
        clearCache(keepCurrentAsFallback = true)
        resetPan()
        showStatus()
        requestRenders()
        invalidate()
        listener?.onViewStateChanged()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) {
            clearCache(keepCurrentAsFallback = true)
            resetPan()
            requestRenders()
        }
    }

    // ---- render scheduling ----

    private fun keyFor(page: Int) = RenderKey(page, zoomValues[zoomStep], fitWidth, twoPage, pageRotation, width, height, pixelLimit)

    private fun matchesCurrentSettings(key: RenderKey): Boolean =
        key.zoom == zoomValues[zoomStep] && key.fitWidth == fitWidth && key.twoPage == twoPage &&
            key.rotation == pageRotation && key.viewWidth == width && key.viewHeight == height && key.pixelLimit == pixelLimit

    private fun visiblePages(): IntArray {
        if (pageCount == 0) return IntArray(0)
        return if (twoPage && currentPage + 1 < pageCount) intArrayOf(currentPage, currentPage + 1) else intArrayOf(currentPage)
    }

    private fun neighbourPages(): List<Int> {
        val step = pageStep()
        val candidates = if (twoPage) {
            listOf(currentPage + step, currentPage + step + 1, currentPage - step, currentPage - step + 1)
        } else {
            listOf(currentPage + 1, currentPage - 1)
        }
        return candidates.filter { it in 0 until pageCount }
    }

    private fun keepWindow(): IntRange {
        val step = pageStep()
        return (currentPage - step)..(currentPage + step + (if (twoPage) 1 else 0))
    }

    private fun requestRenders() {
        val w = worker ?: return
        if (width <= 0 || height <= 0 || pageCount == 0) return
        val visible = visiblePages().map(::keyFor)
        val neighbours = neighbourPages().map(::keyFor)
        w.wanted = (visible + neighbours).toHashSet()
        visible.forEach { key ->
            if (key !in cache && key !in pending && key.page !in failedPages) {
                pending.add(key)
                w.render(key)
            }
        }
        if (visible.all { it in cache }) {
            neighbours.forEach { key ->
                if (key !in cache && key !in pending && key.page !in failedPages) {
                    pending.add(key)
                    w.render(key)
                }
            }
        }
    }

    private fun pruneCache() {
        val window = keepWindow()
        val iterator = cache.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (!matchesCurrentSettings(entry.key) || entry.key.page !in window) {
                entry.value.recycle()
                iterator.remove()
            }
        }
    }

    private fun clearCache(keepCurrentAsFallback: Boolean) {
        val currentKey = cache.keys.firstOrNull { it.page == currentPage }
        dropFallback()
        if (keepCurrentAsFallback && currentKey != null) {
            fallback = cache.remove(currentKey)
            fallbackKey = currentKey
        }
        cache.values.forEach { it.recycle() }
        cache.clear()
    }

    private fun dropFallback() {
        fallback?.recycle()
        fallback = null
        fallbackKey = null
    }

    // ---- drawing ----

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(if (nightMode) Color.BLACK else Color.rgb(16, 18, 22))
        if (pageCount == 0) return

        val pages = visiblePages()
        val bitmaps = arrayOfNulls<Bitmap>(pages.size)
        for (i in pages.indices) bitmaps[i] = cache[keyFor(pages[i])]
        val current = bitmaps[0]

        if (current != null) {
            drawPages(canvas, bitmaps)
        } else {
            drawWaiting(canvas)
        }
        drawStatus(canvas)
    }

    private fun drawPages(canvas: Canvas, bitmaps: Array<Bitmap?>) {
        val gap = if (bitmaps.size > 1) PdfRenderWorker.TWO_PAGE_GAP_FRACTION * width else 0f
        var total = 0f
        var tallest = 0f
        bitmaps.forEach { bitmap ->
            if (bitmap != null) {
                total += shownWidth(bitmap)
                tallest = max(tallest, shownHeight(bitmap))
            }
        }
        if (bitmaps.size > 1) total += gap
        contentWidth = total
        contentHeight = tallest

        if (alignBottomOnArrive) {
            alignBottomOnArrive = false
            targetPanY = minPanY()
            panY = targetPanY
        }
        stepPan()

        val originX = width / 2f - contentWidth / 2f + panX
        val originY = if (contentHeight <= height) (height - contentHeight) / 2f else panY
        var cursor = originX
        bitmaps.forEach { bitmap ->
            if (bitmap == null) {
                // Second page still rendering: leave its slot empty.
                return@forEach
            }
            val w = shownWidth(bitmap)
            val cx = cursor + w / 2f
            val cy = originY + contentHeight / 2f
            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(pageRotation.toFloat())
            canvas.drawBitmap(bitmap, -bitmap.width / 2f, -bitmap.height / 2f, pagePaint)
            canvas.restore()
            cursor += w + gap
        }
        if (bitmaps.size > 1 && bitmaps[1] == null) drawSpinner(canvas, width * 0.75f, height / 2f)
    }

    private fun drawWaiting(canvas: Canvas) {
        val fb = fallback
        val fbKey = fallbackKey
        if (fb != null && fbKey != null && fbKey.page == currentPage && !fb.isRecycled) {
            val sameLayout = fbKey.fitWidth == fitWidth && fbKey.twoPage == twoPage && fbKey.rotation == pageRotation &&
                fbKey.viewWidth == width && fbKey.viewHeight == height
            val scale = if (sameLayout) zoomValues[zoomStep] / fbKey.zoom else 1f
            val w = shownWidth(fb) * scale
            val h = shownHeight(fb) * scale
            contentWidth = w
            contentHeight = h
            stepPan()
            val cx = width / 2f + panX
            val cy = if (h <= height) height / 2f else panY + h / 2f
            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(pageRotation.toFloat())
            canvas.scale(scale, scale)
            fallbackPaint.alpha = 200
            canvas.drawBitmap(fb, -fb.width / 2f, -fb.height / 2f, fallbackPaint)
            canvas.restore()
        } else if (currentPage in failedPages) {
            val message = "This page could not be rendered"
            val tw = textPaint.measureText(message)
            canvas.drawText(message, (width - tw) / 2f, height / 2f, textPaint)
            return
        } else {
            val w = if (contentWidth > 0f) min(contentWidth, width * 0.9f) else width * 0.5f
            val h = if (contentHeight > 0f) min(contentHeight, height * 0.9f) else height * 0.85f
            tmpRect.set((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
            canvas.drawRoundRect(tmpRect, 6f * density, 6f * density, placeholderPaint)
        }
        drawSpinner(canvas, width / 2f, height / 2f)
    }

    private fun drawSpinner(canvas: Canvas, cx: Float, cy: Float) {
        val radius = 16f * density
        tmpRect.set(cx - radius, cy - radius, cx + radius, cy + radius)
        canvas.drawArc(tmpRect, spinnerAngle, 270f, false, spinnerPaint)
        spinnerAngle = (spinnerAngle + 9f) % 360f
        postInvalidateOnAnimation()
    }

    private fun drawStatus(canvas: Canvas) {
        val elapsed = SystemClock.uptimeMillis() - statusShownAt
        val alpha = when {
            elapsed < STATUS_VISIBLE_MS -> 255
            elapsed < STATUS_VISIBLE_MS + STATUS_FADE_MS -> (255 * (1f - (elapsed - STATUS_VISIBLE_MS).toFloat() / STATUS_FADE_MS)).roundToInt()
            else -> 0
        }

        // Thin reading-progress line along the bottom edge: always faintly visible.
        val barHeight = 3f * density
        val progress = if (pageCount <= 1) 1f else (lastVisiblePage() + 1).toFloat() / pageCount
        barTrackPaint.alpha = 40 + (50 * alpha / 255)
        barPaint.alpha = 110 + (145 * alpha / 255)
        canvas.drawRect(0f, height - barHeight, width.toFloat(), height.toFloat(), barTrackPaint)
        canvas.drawRect(0f, height - barHeight, width * progress, height.toFloat(), barPaint)

        if (alpha <= 0) return
        val text = statusText()
        val padX = 14f * density
        val padY = 9f * density
        val textWidth = textPaint.measureText(text)
        val left = 24f * density
        val bottom = height - 18f * density - barHeight
        val top = bottom - textPaint.textSize - padY * 2
        tmpRect.set(left, top, left + textWidth + padX * 2, bottom)
        pillPaint.alpha = 200 * alpha / 255
        textPaint.alpha = alpha
        canvas.drawRoundRect(tmpRect, tmpRect.height() / 2f, tmpRect.height() / 2f, pillPaint)
        canvas.drawText(text, left + padX, bottom - padY - textPaint.descent() + 2f * density, textPaint)
        textPaint.alpha = 255

        // While fading, redraw every frame; while fully visible, a single delayed
        // redraw is scheduled from showStatus(), so nothing is wasted here.
        if (elapsed >= STATUS_VISIBLE_MS) postInvalidateOnAnimation()
    }

    private fun lastVisiblePage(): Int = visiblePages().lastOrNull() ?: currentPage

    fun statusText(): String {
        val last = lastVisiblePage()
        val pages = if (last != currentPage) "Pages ${currentPage + 1}–${last + 1} of $pageCount" else "Page ${currentPage + 1} of $pageCount"
        return "$pages   ·   $zoomPercent%"
    }

    private val startStatusFade = Runnable { postInvalidateOnAnimation() }

    private fun showStatus() {
        statusShownAt = SystemClock.uptimeMillis()
        removeCallbacks(startStatusFade)
        postDelayed(startStatusFade, STATUS_VISIBLE_MS)
    }

    // ---- pan maths ----

    private fun stepPan() {
        targetPanX = targetPanX.coerceIn(-maxPanX(), maxPanX())
        targetPanY = targetPanY.coerceIn(minPanY(), 0f)
        val dx = targetPanX - panX
        val dy = targetPanY - panY
        if (abs(dx) > 0.5f || abs(dy) > 0.5f) {
            panX += dx * PAN_SMOOTHING
            panY += dy * PAN_SMOOTHING
            postInvalidateOnAnimation()
        } else {
            panX = targetPanX
            panY = targetPanY
        }
    }

    private fun resetPan() {
        panX = 0f
        panY = 0f
        targetPanX = 0f
        targetPanY = 0f
    }

    private fun maxPanX(): Float = max(0f, (contentWidth - width) / 2f)

    private fun minPanY(): Float = -max(0f, contentHeight - height)

    private fun shownWidth(bitmap: Bitmap): Float = (if (pageRotation % 180 == 0) bitmap.width else bitmap.height).toFloat()

    private fun shownHeight(bitmap: Bitmap): Float = (if (pageRotation % 180 == 0) bitmap.height else bitmap.width).toFloat()

    private companion object {
        const val STATUS_VISIBLE_MS = 2200L
        const val STATUS_FADE_MS = 450L
        const val PAN_SMOOTHING = 0.38f
    }
}
