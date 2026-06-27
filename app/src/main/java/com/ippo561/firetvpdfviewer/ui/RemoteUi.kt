package com.ippo561.firetvpdfviewer.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

fun Context.label(text: String, sp: Int, color: Int, bold: Boolean = false): TextView {
    return TextView(this).apply {
        this.text = text
        textSize = sp.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(4), 0, dp(4))
    }
}

fun Context.sectionTitle(text: String): TextView = label(text, 18, Color.rgb(116, 205, 255), bold = true).apply {
    setPadding(0, dp(18), 0, dp(8))
}

fun Context.browserRow(text: String): RemoteTextButton = remoteButton(text, 20).apply {
    setPadding(dp(18), dp(13), dp(18), dp(13))
}

fun Context.chip(text: String): RemoteTextButton = remoteButton(text, 16).apply {
    maxLines = 1
    setPadding(dp(18), dp(10), dp(18), dp(10))
    layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
        setMargins(0, 0, dp(12), 0)
    }
}

fun Context.overlayAction(text: String, onClick: () -> Unit): RemoteTextButton = remoteButton(text, 17).apply {
    gravity = Gravity.CENTER
    setPadding(dp(18), dp(11), dp(18), dp(11))
    setOnClickListener { onClick() }
    layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
        setMargins(0, 0, dp(10), 0)
    }
}

private fun Context.remoteButton(text: String, sp: Int): RemoteTextButton {
    return RemoteTextButton(this).apply {
        this.text = text
        textSize = sp.toFloat()
        isFocusable = true
        isFocusableInTouchMode = false
        isClickable = true
        updateVisualState()
    }
}

class RemoteTextButton(context: Context) : TextView(context) {
    private val normalText = Color.WHITE
    private val focusText = Color.BLACK
    private val normalBackground = Color.rgb(33, 42, 56)
    private val focusBackground = Color.rgb(116, 205, 255)
    private val pressedBackground = Color.rgb(255, 217, 102)

    init {
        setTextColor(normalText)
        setOnFocusChangeListener { _, _ -> updateVisualState() }
        setOnKeyListener { _, keyCode, event ->
            if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) &&
                event.action == KeyEvent.ACTION_UP
            ) {
                performClick()
                true
            } else {
                false
            }
        }
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        updateVisualState()
    }

    fun updateVisualState() {
        val bgColor = when {
            isPressed -> pressedBackground
            isFocused -> focusBackground
            else -> normalBackground
        }
        val strokeColor = if (isFocused) Color.WHITE else Color.rgb(73, 86, 108)
        setTextColor(if (isFocused || isPressed) focusText else normalText)
        background = GradientDrawable().apply {
            cornerRadius = resources.displayMetrics.density * 8f
            setColor(bgColor)
            setStroke((resources.displayMetrics.density * if (isFocused) 3f else 1f).roundToInt(), strokeColor)
        }
        scaleX = if (isFocused) 1.08f else 1f
        scaleY = if (isFocused) 1.08f else 1f
    }
}
