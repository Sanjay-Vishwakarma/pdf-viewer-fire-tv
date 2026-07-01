package com.ippo561.firetvpdfviewer.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.view.View
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private enum class FitMode { WIDTH, SCREEN }

private data class CacheKey(
    val page: Int,
    val zoomStep: Int,
    val fitMode: FitMode,
    val twoPageMode: Boolean,
    val rotation: Int,
    val width: Int,
    val height: Int
)

private data class DrawPage(val bitmap: Bitmap, val centerX: Float, val centerY: Float)

class PdfPageView(context: Context) : View(context), DocumentPageView {
    override val view: View
        get() = this

    override var onPageChanged: ((Int) -> Unit)? = null
    override var currentPage: Int = 0
        private set
    override var pageCount: Int = 0
        private set

    private var fileDescriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var bitmap: Bitmap? = null
    private var activeKey: CacheKey? = null
    private val cache = LinkedHashMap<CacheKey, Bitmap>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var zoomStep = 2
    private var fitMode = FitMode.WIDTH
    private var twoPageMode = false
    private var rotation = 0
    private var nightMode = false
    private var panX = 0f
    private var panY = 0f
    private var contentWidth = 0f
    private var contentHeight = 0f
    private var pageTransitionText: String? = null
    private var pageTransitionUntilMs = 0L
    private val zoomValues = floatArrayOf(0.5f, 0.75f, 1f, 1.5f, 2f, 3f)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    override fun openDocument(file: File, savedPage: Int) {
        closeDocument()
        fileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        openRenderer(savedPage)
    }

    override fun openDocument(uri: Uri, savedPage: Int) {
        closeDocument()
        fileDescriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: error("Unable to open document")
        openRenderer(savedPage)
    }

    private fun openRenderer(savedPage: Int) {
        renderer = PdfRenderer(fileDescriptor!!)
        pageCount = renderer?.pageCount ?: 0
        currentPage = savedPage.coerceIn(0, max(0, pageCount - 1))
        resetPan()
        invalidateRender()
    }

    override fun closeDocument() {
        bitmap = null
        activeKey = null
        cache.values.forEach { it.recycle() }
        cache.clear()
        renderer?.close()
        renderer = null
        fileDescriptor?.close()
        fileDescriptor = null
    }

    override fun goToPage(page: Int) {
        if (pageCount == 0) return
        val oldPage = currentPage
        currentPage = page.coerceIn(0, pageCount - 1)
        if (oldPage != currentPage) showPageTransition(oldPage, currentPage)
        resetPan()
        invalidateRender()
        onPageChanged?.invoke(currentPage)
    }

    override fun panOrPreviousPage() {
        if (canPanHorizontal(-1)) {
            panX = (panX + width * 0.18f).coerceIn(-maxPanX(), maxPanX())
            postInvalidateOnAnimation()
            return
        }
        val step = if (twoPageMode) 2 else 1
        if (currentPage > 0) goToPage(currentPage - step)
    }

    override fun panOrNextPage() {
        if (canPanHorizontal(1)) {
            panX = (panX - width * 0.18f).coerceIn(-maxPanX(), maxPanX())
            postInvalidateOnAnimation()
            return
        }
        val step = if (twoPageMode) 2 else 1
        if (currentPage < pageCount - 1) goToPage(currentPage + step)
    }

    override fun panVertical(direction: Int) {
        val minPan = minPanY()
        val maxPan = maxPanY()
        if (minPan < maxPan) {
            val canMoveDown = direction > 0 && panY > minPan
            val canMoveUp = direction < 0 && panY < maxPan
            if (canMoveDown || canMoveUp) {
                panY = (panY - direction * height * 0.12f).coerceIn(minPan, maxPan)
                postInvalidateOnAnimation()
                return
            }
        }

        if (direction > 0 && currentPage < pageCount - 1) {
            goToPage(currentPage + if (twoPageMode) 2 else 1)
        } else if (direction < 0 && currentPage > 0) {
            goToPage(currentPage - if (twoPageMode) 2 else 1)
        }
    }

    override fun zoomIn() = changeZoom(1)

    override fun zoomOut() = changeZoom(-1)

    private fun changeZoom(delta: Int) {
        val next = (zoomStep + delta).coerceIn(0, zoomValues.lastIndex)
        if (next == zoomStep) return
        zoomStep = next
        resetPan()
        clearCache()
        invalidateRender()
    }

    override fun toggleFitMode() {
        fitMode = if (fitMode == FitMode.WIDTH) FitMode.SCREEN else FitMode.WIDTH
        resetPan()
        clearCache()
        invalidateRender()
    }

    override fun toggleTwoPageMode() {
        twoPageMode = !twoPageMode
        if (twoPageMode && currentPage % 2 != 0) currentPage -= 1
        resetPan()
        clearCache()
        invalidateRender()
        onPageChanged?.invoke(currentPage)
    }

    override fun rotateClockwise() {
        rotation = (rotation + 90) % 360
        resetPan()
        clearCache()
        invalidateRender()
    }

    override fun toggleNightMode() {
        nightMode = !nightMode
        paint.colorFilter = if (nightMode) {
            ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f
            )))
        } else {
            null
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) {
            resetPan()
            clearCache()
            invalidateRender()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(if (nightMode) Color.BLACK else Color.rgb(22, 24, 28))
        val pages = ensureDrawPages()
        if (pages.isEmpty()) return

        canvas.save()
        canvas.translate(width / 2f + panX, pageGroupCenterY() + panY)
        canvas.rotate(rotation.toFloat())
        pages.forEach { page ->
            canvas.drawBitmap(page.bitmap, page.centerX - page.bitmap.width / 2f, page.centerY - page.bitmap.height / 2f, paint)
        }
        canvas.restore()

        val mode = if (twoPageMode) "two-page" else fitMode.name.lowercase()
        val lastVisible = if (twoPageMode) min(pageCount, currentPage + 2) else currentPage + 1
        val pageLabel = if (twoPageMode && currentPage + 1 < lastVisible) "${currentPage + 1}-$lastVisible" else "${currentPage + 1}"
        val status = "Page $pageLabel/$pageCount   Zoom ${(zoomValues[zoomStep] * 100).roundToInt()}%   $mode"
        val statusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 18f * resources.displayMetrics.density
        }
        canvas.drawText(status, 24f, height - 28f, statusPaint)
        drawPageTransition(canvas)
        clampPanIfNeeded()
    }

    private fun ensureDrawPages(): List<DrawPage> {
        val pdf = renderer ?: return emptyList()
        if (width <= 0 || height <= 0 || pageCount <= 0) return emptyList()
        val pageIndexes = if (twoPageMode) {
            listOf(currentPage, currentPage + 1).filter { it in 0 until pageCount }
        } else {
            listOf(currentPage)
        }
        val bitmaps = pageIndexes.mapNotNull { pageIndex ->
            val key = cacheKeyFor(pdf, pageIndex) ?: return@mapNotNull null
            val pageBitmap = cache[key] ?: renderPage(pdf, pageIndex, key).also { cache[key] = it }
            if (pageIndex == currentPage) {
                bitmap = pageBitmap
                activeKey = key
            }
            pageBitmap
        }
        if (bitmaps.isEmpty()) return emptyList()

        val gap = if (twoPageMode && bitmaps.size > 1) 24f * resources.displayMetrics.density else 0f
        contentWidth = bitmaps.sumOf { shownWidth(it).toDouble() }.toFloat() + gap
        contentHeight = bitmaps.maxOf { shownHeight(it) }.toFloat()
        var cursor = -contentWidth / 2f
        val drawPages = bitmaps.map { pageBitmap ->
            val pageShownWidth = shownWidth(pageBitmap).toFloat()
            val centerX = cursor + pageShownWidth / 2f
            cursor += pageShownWidth + gap
            DrawPage(pageBitmap, centerX, 0f)
        }
        pruneCache()
        return drawPages
    }

    private fun cacheKeyFor(pdf: PdfRenderer, pageIndex: Int): CacheKey? {
        val page = pdf.openPage(pageIndex)
        return try {
            val pageWidth = page.width
            val pageHeight = page.height
            val rotatedWidth = if (rotation % 180 == 0) pageWidth else pageHeight
            val rotatedHeight = if (rotation % 180 == 0) pageHeight else pageWidth
            val gap = if (twoPageMode) 24f * resources.displayMetrics.density else 0f
            val availableWidth = if (twoPageMode) (width - gap) / 2f else width.toFloat()
            val fitScale = if (fitMode == FitMode.WIDTH && !twoPageMode) {
                availableWidth / rotatedWidth.toFloat()
            } else {
                min(availableWidth / rotatedWidth.toFloat(), height.toFloat() / rotatedHeight.toFloat())
            }
            val scale = fitScale * zoomValues[zoomStep]
            var targetWidth = max(1, (pageWidth * scale).roundToInt())
            var targetHeight = max(1, (pageHeight * scale).roundToInt())
            val pixelLimit = 7_000_000f
            val pixels = targetWidth.toFloat() * targetHeight.toFloat()
            if (pixels > pixelLimit) {
                val shrink = kotlin.math.sqrt(pixelLimit / pixels)
                targetWidth = max(1, (targetWidth * shrink).roundToInt())
                targetHeight = max(1, (targetHeight * shrink).roundToInt())
            }
            CacheKey(pageIndex, zoomStep, fitMode, twoPageMode, rotation, targetWidth, targetHeight)
        } finally {
            page.close()
        }
    }

    private fun renderPage(pdf: PdfRenderer, pageIndex: Int, key: CacheKey): Bitmap {
        val page = pdf.openPage(pageIndex)
        return try {
            Bitmap.createBitmap(key.width, key.height, Bitmap.Config.ARGB_8888).also { output ->
                output.eraseColor(Color.WHITE)
                page.render(output, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        } finally {
            page.close()
        }
    }

    private fun pruneCache() {
        val allowedPages = if (twoPageMode) {
            setOf(currentPage - 2, currentPage - 1, currentPage, currentPage + 1, currentPage + 2)
        } else {
            setOf(currentPage - 1, currentPage, currentPage + 1)
        }
        val iterator = cache.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key.page !in allowedPages ||
                entry.key.zoomStep != zoomStep ||
                entry.key.fitMode != fitMode ||
                entry.key.twoPageMode != twoPageMode ||
                entry.key.rotation != rotation
            ) {
                if (entry.value != bitmap) entry.value.recycle()
                iterator.remove()
            }
        }
    }

    private fun clearCache() {
        bitmap = null
        activeKey = null
        cache.values.forEach { it.recycle() }
        cache.clear()
    }

    private fun invalidateRender() {
        bitmap = null
        activeKey = null
        postInvalidateOnAnimation()
    }

    private fun resetPan() {
        panX = 0f
        panY = 0f
    }

    private fun clampPanIfNeeded() {
        panX = panX.coerceIn(-maxPanX(), maxPanX())
        panY = panY.coerceIn(minPanY(), maxPanY())
    }

    private fun maxPanX(): Float = max(0f, (contentWidth - width) / 2f)

    private fun maxPanY(): Float = 0f

    private fun minPanY(): Float = -max(0f, contentHeight - availablePageHeight())

    private fun availablePageHeight(): Float = max(1f, height - bottomSafeArea())

    private fun bottomSafeArea(): Float = 56f * resources.displayMetrics.density

    private fun pageGroupCenterY(): Float {
        return if (contentHeight <= availablePageHeight()) {
            availablePageHeight() / 2f
        } else {
            contentHeight / 2f
        }
    }

    private fun shownWidth(rendered: Bitmap): Int = if (rotation % 180 == 0) rendered.width else rendered.height

    private fun shownHeight(rendered: Bitmap): Int = if (rotation % 180 == 0) rendered.height else rendered.width

    private fun canPanHorizontal(direction: Int): Boolean {
        val maxPan = maxPanX()
        if (maxPan <= 0f) return false
        return if (direction < 0) panX < maxPan else panX > -maxPan
    }

    private fun showPageTransition(oldPage: Int, newPage: Int) {
        pageTransitionText = if (newPage > oldPage) {
            "Page ${oldPage + 1} finished  |  Page ${newPage + 1} starts"
        } else {
            "Page ${newPage + 1} starts"
        }
        pageTransitionUntilMs = System.currentTimeMillis() + 1400L
    }

    private fun drawPageTransition(canvas: Canvas) {
        val text = pageTransitionText ?: return
        val remaining = pageTransitionUntilMs - System.currentTimeMillis()
        if (remaining <= 0L) {
            pageTransitionText = null
            return
        }
        val alpha = min(220, max(0, remaining / 5).toInt())
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(alpha, 116, 205, 255)
            strokeWidth = 2f * resources.displayMetrics.density
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(alpha, 255, 255, 255)
            textSize = 16f * resources.displayMetrics.density
        }
        val y = 58f * resources.displayMetrics.density
        canvas.drawLine(24f, y, width - 24f, y, linePaint)
        canvas.drawText(text, 24f, y - 10f * resources.displayMetrics.density, textPaint)
        postInvalidateOnAnimation()
    }
}
