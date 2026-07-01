package com.ippo561.firetvpdfviewer.viewer

import android.net.Uri
import android.view.View
import java.io.File

interface DocumentPageView {
    val view: View
    var onPageChanged: ((Int) -> Unit)?
    val currentPage: Int
    val pageCount: Int

    fun openDocument(file: File, savedPage: Int)
    fun openDocument(uri: Uri, savedPage: Int)
    fun closeDocument()
    fun goToPage(page: Int)
    fun panOrPreviousPage()
    fun panOrNextPage()
    fun panVertical(direction: Int)
    fun zoomIn()
    fun zoomOut()
    fun toggleFitMode()
    fun toggleTwoPageMode()
    fun rotateClockwise()
    fun toggleNightMode()
}
