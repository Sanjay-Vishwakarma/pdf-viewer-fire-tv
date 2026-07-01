package com.ippo561.firetvpdfviewer.epub

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import com.ippo561.firetvpdfviewer.viewer.DocumentPageView
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private enum class EpubFitMode { WIDTH, SCREEN }

private data class PaginationSpec(
    val width: Int,
    val height: Int,
    val density: Float,
    val fontScale: Float,
    val zoomStep: Int,
    val fitMode: EpubFitMode,
    val twoPageMode: Boolean,
    val rotation: Int
)

class EpubPageView(context: Context) : View(context), DocumentPageView {
    override val view: View
        get() = this

    override var onPageChanged: ((Int) -> Unit)? = null
    override var currentPage: Int = 0
        private set
    override var pageCount: Int = 0
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val taskVersion = AtomicInteger(0)
    private val zoomValues = floatArrayOf(0.75f, 0.9f, 1f, 1.2f, 1.45f, 1.75f)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
    }
    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val statusPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var title = ""
    private var text = ""
    private var pages: List<List<String>> = emptyList()
    private var paginationSpec: PaginationSpec? = null
    private var pendingSavedPage: Int? = null
    private var tempFile: File? = null
    private var zoomStep = 2
    private var fitMode = EpubFitMode.WIDTH
    private var twoPageMode = false
    private var rotation = 0
    private var nightMode = false
    private var isPaginating = false
    private var loadingMessage: String? = null
    private var errorMessage: String? = null
    private var pageTransitionText: String? = null
    private var pageTransitionUntilMs = 0L

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    override fun openDocument(file: File, savedPage: Int) {
        closeDocument()
        startLoad(savedPage) { file }
    }

    override fun openDocument(uri: Uri, savedPage: Int) {
        closeDocument()
        startLoad(savedPage) {
            File.createTempFile("external-", ".epub", context.cacheDir).also { localCopy ->
                context.contentResolver.openInputStream(uri)?.use { input ->
                    localCopy.outputStream().use { output -> input.copyTo(output) }
                } ?: error("Unable to open document")
                tempFile = localCopy
            }
        }
    }

    private fun startLoad(savedPage: Int, sourceFile: () -> File) {
        val version = taskVersion.incrementAndGet()
        loadingMessage = "Opening EPUB..."
        errorMessage = null
        currentPage = 0
        pageCount = 0
        pages = emptyList()
        paginationSpec = null
        invalidate()

        Thread {
            runCatching {
                val file = sourceFile()
                if (version != taskVersion.get()) {
                    if (file == tempFile) file.delete()
                    return@Thread
                }
                EpubParser.open(file)
            }.onSuccess { book ->
                mainHandler.post {
                    if (version != taskVersion.get()) return@post
                    title = book.title
                    text = book.text.ifBlank { "No readable text content found in this EPUB." }
                    pendingSavedPage = savedPage
                    loadingMessage = "Preparing pages..."
                    requestPagination()
                }
            }.onFailure { error ->
                mainHandler.post {
                    if (version != taskVersion.get()) return@post
                    loadingMessage = null
                    errorMessage = error.message ?: "Failed to open EPUB"
                    invalidate()
                }
            }
        }.apply {
            name = "EpubLoad"
            isDaemon = true
        }.start()
    }

    override fun closeDocument() {
        taskVersion.incrementAndGet()
        pages = emptyList()
        paginationSpec = null
        title = ""
        text = ""
        currentPage = 0
        pageCount = 0
        pendingSavedPage = null
        loadingMessage = null
        errorMessage = null
        isPaginating = false
        tempFile?.delete()
        tempFile = null
        invalidate()
    }

    override fun goToPage(page: Int) {
        if (pageCount == 0 || pages.isEmpty()) return
        val oldPage = currentPage
        currentPage = page.coerceIn(0, pageCount - 1)
        if (oldPage != currentPage) showPageTransition(oldPage, currentPage)
        onPageChanged?.invoke(currentPage)
        postInvalidateOnAnimation()
    }

    override fun panOrPreviousPage() {
        val step = if (twoPageMode) 2 else 1
        if (currentPage > 0) goToPage(currentPage - step)
    }

    override fun panOrNextPage() {
        val step = if (twoPageMode) 2 else 1
        if (currentPage < pageCount - 1) goToPage(currentPage + step)
    }

    override fun panVertical(direction: Int) {
        if (direction > 0) panOrNextPage() else panOrPreviousPage()
    }

    override fun zoomIn() = changeZoom(1)

    override fun zoomOut() = changeZoom(-1)

    private fun changeZoom(delta: Int) {
        val next = (zoomStep + delta).coerceIn(0, zoomValues.lastIndex)
        if (next == zoomStep) return
        zoomStep = next
        requestPagination()
    }

    override fun toggleFitMode() {
        fitMode = if (fitMode == EpubFitMode.WIDTH) EpubFitMode.SCREEN else EpubFitMode.WIDTH
        requestPagination()
    }

    override fun toggleTwoPageMode() {
        twoPageMode = !twoPageMode
        if (twoPageMode && currentPage % 2 != 0) currentPage -= 1
        requestPagination()
        onPageChanged?.invoke(currentPage)
    }

    override fun rotateClockwise() {
        rotation = (rotation + 90) % 360
        requestPagination()
    }

    override fun toggleNightMode() {
        nightMode = !nightMode
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) requestPagination()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(if (nightMode) Color.BLACK else Color.rgb(22, 24, 28))
        if (text.isNotBlank() && pages.isEmpty() && !isPaginating) requestPagination()

        if (pages.isEmpty()) {
            drawMessage(canvas, errorMessage ?: loadingMessage ?: "Preparing EPUB...")
            return
        }

        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.rotate(rotation.toFloat())
        canvas.translate(-width / 2f, -height / 2f)
        pageRects().forEachIndexed { index, rect ->
            val pageIndex = currentPage + index
            if (pageIndex < pageCount) drawPage(canvas, pageIndex, rect)
        }
        canvas.restore()

        drawStatus(canvas)
        drawPageTransition(canvas)
        if (isPaginating) drawReflowBadge(canvas)
    }

    private fun requestPagination() {
        if (width <= 0 || height <= 0 || text.isBlank()) {
            invalidate()
            return
        }

        val spec = currentSpec()
        if (spec == paginationSpec && pages.isNotEmpty()) return

        val sourceText = text
        val targetPage = pendingSavedPage ?: currentPage
        val version = taskVersion.incrementAndGet()
        isPaginating = true
        loadingMessage = if (pages.isEmpty()) "Preparing pages..." else "Reflowing EPUB..."
        errorMessage = null
        postInvalidateOnAnimation()

        Thread {
            runCatching {
                paginate(sourceText, spec)
            }.onSuccess { nextPages ->
                mainHandler.post {
                    if (version != taskVersion.get() || sourceText != text) return@post
                    pages = nextPages
                    pageCount = pages.size
                    currentPage = targetPage.coerceIn(0, max(0, pageCount - 1))
                    pendingSavedPage = null
                    paginationSpec = spec
                    isPaginating = false
                    loadingMessage = null
                    onPageChanged?.invoke(currentPage)
                    postInvalidateOnAnimation()
                }
            }.onFailure { error ->
                mainHandler.post {
                    if (version != taskVersion.get()) return@post
                    isPaginating = false
                    loadingMessage = null
                    errorMessage = error.message ?: "Failed to prepare EPUB"
                    postInvalidateOnAnimation()
                }
            }
        }.apply {
            name = "EpubPaginate"
            isDaemon = true
        }.start()
    }

    private fun paginate(source: String, spec: PaginationSpec): List<List<String>> {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
            textSize = sp(21f, spec) * zoomValues[spec.zoomStep]
        }
        val contentWidth = pageContentWidth(spec)
        val lineHeight = lineHeight(paint)
        val maxLines = max(1, (pageContentHeight(spec) / lineHeight).toInt())
        val lines = wrapText(source, contentWidth, paint)
        return lines.chunked(maxLines).ifEmpty { listOf(listOf("No readable text content found in this EPUB.")) }
    }

    private fun wrapText(source: String, maxWidth: Float, paint: Paint): List<String> {
        val output = mutableListOf<String>()
        source.split(PARAGRAPH_SPLIT).forEach { paragraph ->
            val words = paragraph.trim().split(SPACE_SPLIT).filter { it.isNotBlank() }
            var line = ""
            words.forEach { word ->
                val candidate = if (line.isBlank()) word else "$line $word"
                if (paint.measureText(candidate) <= maxWidth) {
                    line = candidate
                } else {
                    if (line.isNotBlank()) output.add(line)
                    line = appendLongWord(output, word, maxWidth, paint)
                }
            }
            if (line.isNotBlank()) output.add(line)
            output.add("")
        }
        while (output.isNotEmpty() && output.last().isBlank()) output.removeAt(output.lastIndex)
        return output.ifEmpty { listOf("No readable text content found in this EPUB.") }
    }

    private fun appendLongWord(output: MutableList<String>, word: String, maxWidth: Float, paint: Paint): String {
        if (paint.measureText(word) <= maxWidth) return word
        var remaining = word
        while (paint.measureText(remaining) > maxWidth) {
            val count = paint.breakText(remaining, true, maxWidth, null).coerceAtLeast(1)
            output.add(remaining.substring(0, count))
            remaining = remaining.substring(count)
        }
        return remaining
    }

    private fun drawPage(canvas: Canvas, pageIndex: Int, rect: RectF) {
        panelPaint.color = if (nightMode) Color.rgb(18, 20, 24) else Color.rgb(246, 242, 232)
        canvas.drawRoundRect(rect, dp(8), dp(8), panelPaint)

        configureTextPaint()
        textPaint.color = if (nightMode) Color.rgb(232, 236, 242) else Color.rgb(32, 29, 24)
        val inset = pageInset()
        val lines = pages.getOrNull(pageIndex).orEmpty()
        var y = rect.top + inset - textPaint.fontMetrics.ascent
        val lineHeight = lineHeight(textPaint)
        lines.forEach { line ->
            if (line.isNotBlank()) canvas.drawText(line, rect.left + inset, y, textPaint)
            y += lineHeight
        }

        statusPaint.color = if (nightMode) Color.rgb(150, 160, 176) else Color.rgb(100, 92, 82)
        statusPaint.textSize = sp(13f)
        canvas.drawText("${pageIndex + 1}", rect.right - pageInset(), rect.bottom - dp(18), statusPaint)
    }

    private fun drawStatus(canvas: Canvas) {
        statusPaint.color = Color.WHITE
        statusPaint.textSize = sp(18f)
        val mode = if (twoPageMode) "two-page" else fitMode.name.lowercase(Locale.US)
        val lastVisible = if (twoPageMode) min(pageCount, currentPage + 2) else currentPage + 1
        val pageLabel = if (twoPageMode && currentPage + 1 < lastVisible) {
            "${currentPage + 1}-$lastVisible"
        } else {
            "${currentPage + 1}"
        }
        val status = "EPUB Page $pageLabel/$pageCount   Text ${(zoomValues[zoomStep] * 100).roundToInt()}%   $mode"
        canvas.drawText(status, dp(24), height - dp(28), statusPaint)
        if (title.isNotBlank()) {
            statusPaint.textSize = sp(15f)
            statusPaint.color = Color.rgb(205, 214, 228)
            canvas.drawText(title.take(80), dp(24), dp(30), statusPaint)
        }
    }

    private fun drawMessage(canvas: Canvas, message: String) {
        statusPaint.textAlign = Paint.Align.CENTER
        statusPaint.color = if (errorMessage == null) Color.rgb(230, 236, 246) else Color.rgb(255, 170, 170)
        statusPaint.textSize = sp(22f)
        canvas.drawText(message, width / 2f, height / 2f, statusPaint)
        statusPaint.textAlign = Paint.Align.LEFT
    }

    private fun drawReflowBadge(canvas: Canvas) {
        val text = loadingMessage ?: return
        statusPaint.color = Color.rgb(225, 232, 244)
        statusPaint.textSize = sp(15f)
        canvas.drawText(text, dp(24), dp(58), statusPaint)
        postInvalidateOnAnimation()
    }

    private fun drawPageTransition(canvas: Canvas) {
        val text = pageTransitionText ?: return
        val remaining = pageTransitionUntilMs - System.currentTimeMillis()
        if (remaining <= 0L) {
            pageTransitionText = null
            return
        }
        statusPaint.color = Color.argb(min(220, max(0, remaining / 5).toInt()), 255, 255, 255)
        statusPaint.textSize = sp(16f)
        canvas.drawText(text, dp(24), dp(58), statusPaint)
        postInvalidateOnAnimation()
    }

    private fun showPageTransition(oldPage: Int, newPage: Int) {
        pageTransitionText = if (newPage > oldPage) {
            "Page ${oldPage + 1} finished  |  Page ${newPage + 1} starts"
        } else {
            "Page ${newPage + 1} starts"
        }
        pageTransitionUntilMs = System.currentTimeMillis() + 1400L
    }

    private fun currentSpec(): PaginationSpec {
        return PaginationSpec(
            width = width,
            height = height,
            density = resources.displayMetrics.density,
            fontScale = resources.configuration.fontScale,
            zoomStep = zoomStep,
            fitMode = fitMode,
            twoPageMode = twoPageMode,
            rotation = rotation
        )
    }

    private fun pageRects(): List<RectF> = pageRects(width, height, resources.displayMetrics.density, twoPageMode)

    private fun pageRects(spec: PaginationSpec): List<RectF> {
        return pageRects(spec.width, spec.height, spec.density, spec.twoPageMode)
    }

    private fun pageRects(width: Int, height: Int, density: Float, twoPageMode: Boolean): List<RectF> {
        val top = dp(48, density)
        val bottom = height - dp(66, density)
        val side = if (twoPageMode) dp(28, density) else dp(64, density)
        val gap = dp(24, density)
        return if (twoPageMode) {
            val paneWidth = (width - side * 2f - gap) / 2f
            listOf(
                RectF(side, top, side + paneWidth, bottom),
                RectF(side + paneWidth + gap, top, side + paneWidth * 2f + gap, bottom)
            )
        } else {
            listOf(RectF(side, top, width - side, bottom))
        }
    }

    private fun pageContentWidth(spec: PaginationSpec): Float {
        return max(1f, pageRects(spec).first().width() - pageInset(spec) * 2f)
    }

    private fun pageContentHeight(spec: PaginationSpec): Float {
        return max(1f, pageRects(spec).first().height() - pageInset(spec) * 2f - dp(20, spec.density))
    }

    private fun pageInset(): Float = if (fitMode == EpubFitMode.WIDTH) dp(34) else dp(54)

    private fun pageInset(spec: PaginationSpec): Float {
        return if (spec.fitMode == EpubFitMode.WIDTH) dp(34, spec.density) else dp(54, spec.density)
    }

    private fun configureTextPaint() {
        textPaint.textSize = sp(21f) * zoomValues[zoomStep]
    }

    private fun lineHeight(paint: Paint): Float {
        return (paint.fontMetrics.descent - paint.fontMetrics.ascent) * 1.28f
    }

    private fun dp(value: Int): Float = dp(value, resources.displayMetrics.density)

    private fun dp(value: Int, density: Float): Float = value * density

    private fun sp(value: Float): Float {
        return value * resources.displayMetrics.density * resources.configuration.fontScale
    }

    private fun sp(value: Float, spec: PaginationSpec): Float = value * spec.density * spec.fontScale

    companion object {
        private val PARAGRAPH_SPLIT = Regex("\\n+")
        private val SPACE_SPLIT = Regex("\\s+")
    }
}
