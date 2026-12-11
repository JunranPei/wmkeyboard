package com.wasimaster.wmkeyboard.ime.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.wasimaster.wmkeyboard.core.settings.LanguageKeySwipe
import kotlin.math.abs

/**
 * Handles gestures on the 🌐 language key:
 * - Quick flick (when [mode] is active and the picker has not opened): switches directly to prev/next layout.
 * - Hold until the language picker opens, then drag left/right or up/down: scrubs the highlighted language
 *   in real time and commits the highlighted language on release.
 * Ordinary taps and holds without dragging pass through unchanged.
 */
internal fun Modifier.languageKeySwipe(
    enabled: Boolean,
    mode: LanguageKeySwipe,
    layouts: List<String>,
    current: String,
    anchor: String?,
    onSelect: (String) -> Unit,
    isPickerOpen: () -> Boolean,
    onPickerHighlight: (Int?) -> Unit,
    onPickerCommit: (String) -> Unit,
    onStepHaptic: () -> Unit,
): Modifier {
    if (!enabled || mode == LanguageKeySwipe.OFF || layouts.size < 2) return this
    return pointerInput(mode, layouts, current, anchor) {
        val threshold = maxOf(viewConfiguration.touchSlop * 2f, 26.dp.toPx())
        val touchSlop = viewConfiguration.touchSlop
        val pickerStepPx = 40.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var direction = 0
            var pickerDragging = false
            var pickerAnchorX = down.position.x
            var pickerAnchorY = down.position.y
            var pickerVertical = false
            var pickerStartIndex = 0
            var pickerIndex = 0
            var pickerMoved = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.isConsumed && !pickerDragging) break
                if (!pickerDragging && direction == 0 && isPickerOpen()) {
                    pickerDragging = true
                    pickerAnchorX = change.position.x
                    pickerAnchorY = change.position.y
                    pickerStartIndex = (layouts.indexOf(current).takeIf { it >= 0 }
                        ?: anchor?.let(layouts::indexOf)?.takeIf { it >= 0 } ?: 0)
                    pickerIndex = pickerStartIndex
                }
                if (pickerDragging) {
                    val dx = change.position.x - pickerAnchorX
                    val dy = change.position.y - pickerAnchorY
                    if (!pickerMoved && (abs(dx) >= touchSlop || abs(dy) >= touchSlop)) {
                        pickerMoved = true
                        pickerVertical = abs(dy) > abs(dx)
                        onPickerHighlight(pickerIndex)
                    }
                    if (pickerMoved) {
                        val delta = if (pickerVertical) dy else dx
                        val nextIndex = (pickerStartIndex + (delta / pickerStepPx).toInt()).coerceIn(0, layouts.lastIndex)
                        if (nextIndex != pickerIndex) {
                            pickerIndex = nextIndex
                            onPickerHighlight(pickerIndex)
                            onStepHaptic()
                        }
                        change.consume()
                    }
                    if (!change.pressed) {
                        if (pickerMoved) {
                            onPickerCommit(layouts[pickerIndex])
                        }
                        break
                    }
                    continue
                }
                val offset = change.position - down.position
                if (direction == 0) direction = mode.direction(offset.x, offset.y, threshold)
                if (direction != 0) change.consume()
                if (!change.pressed) {
                    if (direction != 0) {
                        val at = layouts.indexOf(current).takeIf { it >= 0 }
                            ?: anchor?.let(layouts::indexOf)?.takeIf { it >= 0 } ?: 0
                        onSelect(layouts[(at + direction).mod(layouts.size)])
                    }
                    break
                }
            }
        }
    }
}
