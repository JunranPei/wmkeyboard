package com.wasimaster.wmkeyboard.core.settings

import kotlin.math.abs

/** Axes accepted by a drag that starts on the language key. */
enum class LanguageKeySwipe {
    OFF, HORIZONTAL, VERTICAL, BOTH;

    fun direction(dx: Float, dy: Float, threshold: Float): Int {
        if (this == OFF || maxOf(abs(dx), abs(dy)) < threshold) return 0
        val horizontal = abs(dx) >= abs(dy)
        if (this == HORIZONTAL && !horizontal || this == VERTICAL && horizontal) return 0
        val distance = if (horizontal) dx else dy
        return if (distance < 0f) -1 else 1
    }
}
