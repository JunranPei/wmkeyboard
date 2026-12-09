package com.wasimaster.wmkeyboard.ime.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wasimaster.wmkeyboard.core.icons.symbols.automirrored.outlined.ArrowBack
import com.wasimaster.wmkeyboard.core.input.composer.CandidateAdjustment
import com.wasimaster.wmkeyboard.core.input.composer.PinyinComposer
import com.wasimaster.wmkeyboard.ime.KeyboardUiState
import com.wasimaster.wmkeyboard.ime.R

private val CandidateRailWidth = 52.dp
private const val GROUP_LEADING_PHRASES = 4

/**
 * Compact composing-syllable preview bar rendered directly above the candidate strip
 * (similar to Gboard / Samsung Keyboard) so the user always sees segmented Pinyin syllables,
 * with locked syllables highlighted separately from unlocked ones.
 */
@Composable
internal fun PinyinComposingPreviewBar(
    state: KeyboardUiState,
    onUnlockReading: () -> Unit,
) {
    if (state.composer !== PinyinComposer || !PinyinComposer.fullPinyin) return
    val fallback = state.composingPreview
    if (fallback.isEmpty()) return
    val locked = state.composingLockedPrefix
    val unlocked = state.composingUnlockedSuffix
    val primaryColor = MaterialTheme.colorScheme.primary
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val label = buildAnnotatedString {
        if (locked.isNotEmpty()) {
            withStyle(SpanStyle(color = primaryColor, fontWeight = FontWeight.SemiBold)) {
                append(locked)
            }
            if (unlocked.isNotEmpty()) {
                withStyle(SpanStyle(color = mutedColor)) {
                    append('\'')
                    append(unlocked)
                }
            }
        } else {
            withStyle(SpanStyle(color = mutedColor)) {
                append(unlocked.ifEmpty { fallback })
            }
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp)
            .then(
                if (state.lockedSyllableCount > 0) Modifier.clickable(onClick = onUnlockReading)
                else Modifier,
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.StartEllipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (state.lockedSyllableCount > 0) {
            Text(
                text = " ↩",
                color = primaryColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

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
        singleOnly = false
    }

    var singleOnly by mutableStateOf(false)
    var firstRowCount by mutableIntStateOf(0)

    fun railSyllables(state: KeyboardUiState): List<String> {
        if (!state.settings.cjk.pinyinGroupedCandidates || state.composer !== PinyinComposer || !PinyinComposer.fullPinyin) {
            return emptyList()
        }
        if (state.conversionReadings.isNotEmpty()) return state.conversionReadings
        if (state.lockedSyllableCount > 0) return emptyList()
        if (state.expandedCandidateReadings.size != state.expandedCandidates.size) return emptyList()
        val present = state.expandedCandidateReadings.filterNotNull().distinct()
        if (present.isEmpty()) return emptyList()
        val presentSet = present.toHashSet()
        val ordered = state.expandedCandidateGroups.filter { it in presentSet }
        return if (ordered.size == present.size) ordered else (ordered + present).distinct()
    }

    /**
     * Right-side candidates for the next unconverted syllable (constrained by all locked syllables):
     * top few high-probability phrases followed by the full single-character list for that syllable.
     */
    fun indices(state: KeyboardUiState): List<Int> {
        val grouped = state.settings.cjk.pinyinGroupedCandidates && state.composer === PinyinComposer &&
            PinyinComposer.fullPinyin && state.expandedCandidateReadings.size == state.expandedCandidates.size
        if (!grouped) return state.expandedCandidates.indices.toList()
        val targetSyllable = state.composingLockedPrefix.substringBefore('\'').takeIf { it.isNotEmpty() }
            ?: state.expandedCandidateGroups.firstOrNull()
            ?: state.expandedCandidateReadings.firstOrNull { it != null }
        val phrases = ArrayList<Int>()
        val targetSingles = ArrayList<Int>()
        val otherSingles = ArrayList<Int>()
        val seen = HashSet<String>()
        for (index in state.expandedCandidates.indices) {
            val text = state.expandedCandidates[index]
            val reading = state.expandedCandidateReadings[index]
            if (!seen.add(text)) continue
            val isSingle = text.codePointCount(0, text.length) == 1
            if (isSingle) {
                if (reading == null) continue
                if (targetSyllable == null || reading == targetSyllable) targetSingles.add(index)
                else otherSingles.add(index)
            } else if (!singleOnly) {
                phrases.add(index)
            }
        }
        val singles = if (targetSingles.isNotEmpty()) targetSingles else otherSingles
        if (singleOnly) return singles
        return phrases.take(GROUP_LEADING_PHRASES) + singles + phrases.drop(GROUP_LEADING_PHRASES)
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
                hints = if (!panel.singleOnly) suggestionHintPlan(state) else null,
                highlighted = indices.indexOf(state.candidateCursor),
                adjustable = state.composer.isConversion && state.composer.adjustsChoices,
                reading = "",
                room = stripRoom(state),
                onCandidate = { text, index -> onCandidate(text, indices[index]) },
                onExpand = onClose,
                onAdjust = { text, index, adjustment -> onAdjust(text, indices[index], adjustment) },
                expanded = true,
            )
        }
    }
}

/**
 * All lower rows, with the progressive syllable-locking rail on the left:
 * tapping a syllable locks it and advances the left rail to the next unlocked syllable,
 * while the right grid always offers candidates starting from the next unconverted syllable.
 */
@Composable
internal fun CandidatePanelBody(
    state: KeyboardUiState,
    panel: CandidatePanelState,
    onPickReading: (String) -> Unit = {},
    content: @Composable (List<Int>) -> Unit,
) {
    val syllables = panel.railSyllables(state)
    val showRail = state.settings.cjk.pinyinGroupedCandidates && state.composer === PinyinComposer &&
        PinyinComposer.fullPinyin && (syllables.isNotEmpty() || state.lockedSyllableCount > 0)
    val pinned = state.settings.suggestionStrip.pinCandidateRow
    val indices = panel.indices(state).drop(if (pinned) panel.firstRowCount else 0)
    if (!showRail && !pinned) {
        content(indices)
        return
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().height(keyRowsHeight(state))) {
            if (showRail) {
                Column(Modifier.width(CandidateRailWidth).fillMaxHeight().padding(horizontal = 3.dp)) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        if (state.lockedSyllableCount > 0) {
                            CandidateReadingFilter(stringResource(R.string.ime_pinyin_candidates_undo), selected = true) {
                                onPickReading("")
                            }
                        }
                        syllables.forEach { syllable ->
                            CandidateReadingFilter(syllable, selected = false) {
                                onPickReading(syllable)
                            }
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
                key(state.lockedSyllableCount, state.composingLockedPrefix, panel.singleOnly) { content(indices) }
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
