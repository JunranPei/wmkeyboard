package com.wasimaster.wmkeyboard.ime

import android.os.Build
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalView
import androidx.tracing.trace
import com.wasimaster.wmkeyboard.core.gesture.GesturePoint

/** Opt-in emulator replay diagnostics. Set log.tag.WMGlideQA before starting the process. */
internal object PinyinGlideTrace {
    val enabled = Log.isLoggable("WMGlideQA", Log.DEBUG)
    private val ids = LruCache<Any, Int>(1024)
    private var nextId = 0

    // These calls run on the main thread. Keys use full String/List equality;
    // the trace only contains process-local numeric IDs, never the input text.
    private fun id(value: Any): Int = ids.get(value) ?: (++nextId).also { ids.put(value, it) }

    fun content(reading: String, candidates: List<String>): String =
        "${id(reading)}/${id(candidates.firstOrNull().orEmpty())}/${id(candidates)}"

    fun sample(stage: String, generation: Int, points: List<GesturePoint>, result: String = "") {
        trace("WM:pyQA/$stage/$generation/${points.size}/${points.lastOrNull()?.t}/$result") {}
    }

    @Composable
    fun frame(surface: String, content: String): Modifier {
        val view = LocalView.current
        return remember(view, surface, content) {
            Modifier.drawWithContent {
                drawContent()
                trace("WM:pyQA/draw/$surface/$content") {}
                if (Build.VERSION.SDK_INT >= 29 && view.isHardwareAccelerated) {
                    view.viewTreeObserver.registerFrameCommitCallback {
                        trace("WM:pyQA/commit/$surface/$content") {}
                    }
                }
            }
        }
    }
}
