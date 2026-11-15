package com.ippo561.firetvpdfviewer.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.ippo561.firetvpdfviewer.R
import kotlin.math.roundToInt

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

/** Gently enlarges a view while it has D-pad focus. Shared, stateless, cheap. */
object FocusScale : View.OnFocusChangeListener {
    private const val SCALE = 1.05f
    private const val DURATION_MS = 130L

    override fun onFocusChange(view: View, hasFocus: Boolean) {
        val scale = if (hasFocus) SCALE else 1f
        view.animate().cancel()
        view.animate().scaleX(scale).scaleY(scale).setDuration(DURATION_MS).start()
    }
}

/** Inflates a pill-shaped focusable chip (used for locations and toolbar actions). */
fun ViewGroup.addChip(text: CharSequence, iconRes: Int = 0, onClick: () -> Unit): TextView {
    val chip = LayoutInflater.from(context).inflate(R.layout.item_chip, this, false) as TextView
    chip.text = text
    if (iconRes != 0) chip.setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
    chip.onFocusChangeListener = FocusScale
    chip.setOnClickListener { onClick() }
    addView(chip)
    return chip
}

fun View.fadeIn(durationMs: Long = 160L) {
    animate().cancel()
    if (visibility != View.VISIBLE) {
        alpha = 0f
        visibility = View.VISIBLE
    }
    animate().alpha(1f).setDuration(durationMs).withEndAction(null).start()
}

fun View.fadeOut(durationMs: Long = 160L, endVisibility: Int = View.GONE) {
    animate().cancel()
    if (visibility != View.VISIBLE) return
    animate().alpha(0f).setDuration(durationMs).withEndAction {
        visibility = endVisibility
        alpha = 1f
    }.start()
}
