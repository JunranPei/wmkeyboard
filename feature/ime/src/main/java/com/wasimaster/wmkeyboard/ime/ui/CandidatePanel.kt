package com.wasimaster.wmkeyboard.ime.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wasimaster.wmkeyboard.core.icons.symbols.automirrored.outlined.ArrowBack
import com.wasimaster.wmkeyboard.core.input.composer.CandidateAdjustment
import com.wasimaster.wmkeyboard.core.input.composer.PinyinComposer
import com.wasimaster.wmkeyboard.ime.KeyboardUiState
import com.wasimaster.wmkeyboard.ime.PanelMode
import com.wasimaster.wmkeyboard.ime.readingInKeyboard
import com.wasimaster.wmkeyboard.ime.R

private val CandidateRailWidth = 48.dp
private const val GROUP_LEADING_PHRASES = 4

/** Shared by the normal strip, its pinned expanded row and the remaining grid. */
internal class CandidatePanelState {
    val list = LazyListState()
    private var previousCandidates: List<String>? = null

    /** Opening the overflow extends the same list, so keep its scroll position. */
    fun changedReading(candidates: List<String>): Boolean {
        val previous = previousCandidates
        previousCandidates = candidates
        val common = minOf(previous?.size ?: 0, candidates.size)
        return previous == null || common == 0 || previous.take(common) != candidates.take(common)
    }

    private var buffer: String? = null

    fun resetForReading(value: String) {
        if (buffer == value) return
        buffer = value
        reading = null
        singleOnly = false
    }

    var reading by mutableStateOf<String?>(null)
    var singleOnly by mutableStateOf(false)
    var firstRowCount by mutableIntStateOf(0)

    fun groups(state: KeyboardUiState): List<String> {
        if (!state.settings.cjk.pinyinGroupedCandidates || state.composer !== PinyinComposer ||
            !PinyinComposer.fullPinyin || state.expandedCandidateReadings.size != state.expandedCandidates.size
        ) return emptyList()
        val present = state.expandedCandidateReadings.filterNotNull().distinct()
        if (present.isEmpty()) return emptyList()
        val presentSet = present.toHashSet()
        val ordered = state.expandedCandidateGroups.filter { it in presentSet }
        return if (ordered.size == present.size) ordered else (ordered + present).distinct()
    }

    fun indices(state: KeyboardUiState): List<Int> {
        val groups = groups(state)
        if (groups.isEmpty()) return state.expandedCandidates.indices.toList()
        val selected = reading?.takeIf { it in groups }
        if (selected != null) {
            val singles = ArrayList<Int>()
            val phrases = ArrayList<Int>()
            val seen = HashSet<String>()
            for (index in state.expandedCandidates.indices) {
                if (state.expandedCandidateReadings[index] != selected) continue
                val text = state.expandedCandidates[index]
                if (!seen.add(text)) continue
                if (text.codePointCount(0, text.length) == 1) singles.add(index)
                else if (!singleOnly) phrases.add(index)
            }
            return if (singleOnly) singles else phrases.take(GROUP_LEADING_PHRASES) + singles + phrases.drop(GROUP_LEADING_PHRASES)
        }
        val seen = HashSet<String>()
        val result = ArrayList<Int>()
        for (index in state.expandedCandidates.indices) {
            val text = state.expandedCandidates[index]
            if (singleOnly) {
                if (state.expandedCandidateReadings[index] == null || text.codePointCount(0, text.length) != 1) continue
            }
            if (seen.add(text)) result.add(index)
        }
        return result
    }
}

internal val LocalCandidatePanelState = staticCompositionLocalOf<CandidatePanelState?> { null }

@Composable
internal fun rememberCandidatePanelState(state: KeyboardUiState): CandidatePanelState =
    remember(state.composingPreview, state.settings.cjk.pinyinGroupedCandidates) { CandidatePanelState() }

/** Remember the complete words in the first row before its overflow opens. */
@Composable
internal fun ObserveCandidateFirstRow(list: LazyListState) {
    val panel = LocalCandidatePanelState.current ?: return
    LaunchedEffect(list, panel) {
        snapshotFlow {
            val info = list.layoutInfo
            (info.visibleItemsInfo.filter {
                it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset
            }.maxOfOrNull { it.index + 1 } ?: 0)
        }.collect { count -> panel.firstRowCount = count }
    }
}

/** The first candidate row stays in the strip; no toolbar replaces it. */
@Composable
internal fun CandidatePanelHeader(
    state: KeyboardUiState,
    panel: CandidatePanelState,
    onCandidate: (String, Int) -> Unit,
    onClose: () -> Unit,
    onAdjust: (String, Int, CandidateAdjustment) -> Unit,
) {
    val indices = panel.indices(state)
    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Ltr,
        LocalCandidatePanelState provides panel,
    ) {
        Row(
            Modifier.fillMaxWidth().height(stripHeight(state)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(CandidateRailWidth).fillMaxHeight(), contentAlignment = Alignment.Center) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.ime_panel_back_desc))
                }
            }
            CandidateStrip(
                candidates = indices.map { state.expandedCandidates[it] },
                enabled = true,
                alpha = { 1f },
                textScale = state.settings.suggestionStrip.textScaleFor(state.language.id),
                hints = if (panel.reading == null && !panel.singleOnly) suggestionHintPlan(state) else null,
                highlighted = indices.indexOf(state.candidateCursor),
                adjustable = state.composer.isConversion && state.composer.adjustsChoices,
                reading = if (state.readingInKeyboard()) state.composingPreview else "",
                room = stripRoom(state),
                onCandidate = { text, index -> onCandidate(text, indices[index]) },
                onExpand = onClose,
                onAdjust = { text, index, adjustment -> onAdjust(text, indices[index], adjustment) },
                expanded = true,
            )
        }
    }
}

/** All lower rows, optionally narrowed by the independent Pinyin reading rail. */
@Composable
internal fun CandidatePanelBody(
    state: KeyboardUiState,
    panel: CandidatePanelState,
    content: @Composable (List<Int>) -> Unit,
) {
    val groups = panel.groups(state)
    val pinned = state.settings.suggestionStrip.pinCandidateRow
    val indices = panel.indices(state).drop(if (pinned) panel.firstRowCount else 0)
    if (groups.isEmpty() && !pinned) {
        content(indices)
        return
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().height(keyRowsHeight(state))) {
            if (groups.isNotEmpty()) {
                Column(Modifier.width(CandidateRailWidth).fillMaxHeight().padding(horizontal = 3.dp)) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        CandidateReadingFilter(stringResource(R.string.ime_pinyin_candidates_all), panel.reading !in groups) {
                            panel.reading = null
                        }
                        groups.forEach { syllable ->
                            CandidateReadingFilter(syllable, panel.reading == syllable) { panel.reading = syllable }
                        }
                    }
                    CandidateReadingFilter(stringResource(R.string.ime_pinyin_candidates_single), panel.singleOnly) {
                        panel.singleOnly = !panel.singleOnly
                    }
                }
                VerticalDivider()
            } else {
                // Keep every row aligned with the first row's back button.
                Box(Modifier.width(CandidateRailWidth).fillMaxHeight())
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                key(panel.reading, panel.singleOnly) { content(indices) }
            }
        }
    }
}

@Composable
private fun CandidateReadingFilter(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = 42.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .selectable(selected, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
