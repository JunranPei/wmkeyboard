package com.wasimaster.wmkeyboard.ime.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.wasimaster.wmkeyboard.core.settings.LanguageKeySwipe

/** Claim only a deliberate swipe; ordinary taps and holds reach the original key handler. */
internal fun Modifier.languageKeySwipe(
    enabled: Boolean,
    mode: LanguageKeySwipe,
    layouts: List<String>,
    current: String,
    anchor: String?,
    onSelect: (String) -> Unit,
): Modifier {
    if (!enabled || mode == LanguageKeySwipe.OFF || layouts.size < 2) return this
    return pointerInput(mode, layouts, current, anchor) {
        val threshold = maxOf(viewConfiguration.touchSlop * 2f, 26.dp.toPx())
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var direction = 0
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.isConsumed) break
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
