package com.wasimaster.wmkeyboard.ime.ui

import com.wasimaster.wmkeyboard.ime.PinyinGlideTrace

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wasimaster.wmkeyboard.core.icons.symbols.automirrored.outlined.Backspace
import com.wasimaster.wmkeyboard.core.input.composer.CandidateAdjustment
import com.wasimaster.wmkeyboard.core.feedback.KeySoundRole
import com.wasimaster.wmkeyboard.core.feedback.KeySoundTarget
import com.wasimaster.wmkeyboard.core.input.composer.PinyinComposer
import com.wasimaster.wmkeyboard.ime.KeyboardUiState
import com.wasimaster.wmkeyboard.ime.R
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val CandidateRailWidth = 52.dp
private val CandidateActionRailWidth = 54.dp
private const val GROUP_LEADING_PHRASES = 4

/**
 * Compact Gboard-style floating composing-syllable capsule rendered directly above the
 * keyboard's top-left edge in the transparent headroom band (0px added board height):
 * - Space-separated syllables (`ni jue de ne`).
 * - Locked syllables highlighted with primaryContainer; unlocked syllables underlined.
 * - Offsets cleanly past any left inverse-corner ear (`earLeftDp`) or convex top-left
 *   corner (`topLeftConvexDp`) so it never overlaps the ear or clips at the corner.
 */
@Composable
internal fun PinyinComposingPreviewBar(
    state: KeyboardUiState,
    surfaceColor: Color,
    earLeftDp: Int = 0,
    topLeftConvexDp: Int = 0,
    liveGlideWord: String = "",
    modifier: Modifier = Modifier,
) {
    if (state.composer !== PinyinComposer || !PinyinComposer.fullPinyin) return
    val fallback = state.composingPreview
    val liveGlide = remember(liveGlideWord) {
        if (liveGlideWord.isNotEmpty()) PinyinComposer.formatLiveGlidePreview(liveGlideWord) else ""
    }
    if (fallback.isEmpty() && liveGlide.isEmpty()) return
    // The editor can clear its composition before the conversion fields refresh.
    val staged = state.composingStagedHanzi.takeIf { fallback.isNotEmpty() }.orEmpty()
    val locked = state.composingLockedPrefix.takeIf { fallback.isNotEmpty() }.orEmpty().replace('\'', ' ').trim()
    val baseUnlocked = state.composingUnlockedSuffix.takeIf { fallback.isNotEmpty() }.orEmpty().replace('\'', ' ').trim()
    val unlocked = when {
        liveGlide.isEmpty() -> baseUnlocked
        baseUnlocked.isEmpty() -> liveGlide
        else -> "$baseUnlocked $liveGlide"
    }
    val fallbackText = fallback.replace('\'', ' ').trim()
    val startInset = when {
        earLeftDp > 0 -> earLeftDp.dp + 4.dp
        topLeftConvexDp > 0 -> maxOf(8.dp, (topLeftConvexDp * 0.65f).dp)
        else -> 4.dp
    }
    val flushBottom = topLeftConvexDp == 0
    val shape = if (flushBottom) {
        RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
    } else {
        RoundedCornerShape(12.dp)
    }
    val containerColor = if (flushBottom) surfaceColor else MaterialTheme.colorScheme.surfaceContainerHigh
    val lockedBg = MaterialTheme.colorScheme.secondaryContainer
    val lockedFg = MaterialTheme.colorScheme.onSecondaryContainer
    val unlockedFg = MaterialTheme.colorScheme.onSurface
    val label = buildAnnotatedString {
        if (staged.isNotEmpty()) {
            withStyle(SpanStyle(color = unlockedFg, fontWeight = FontWeight.Medium)) {
                append(staged)
            }
            if (locked.isNotEmpty() || unlocked.isNotEmpty()) append(' ')
        }
        if (locked.isNotEmpty()) {
            withStyle(SpanStyle(background = lockedBg, color = lockedFg, fontWeight = FontWeight.Medium)) {
                append(" $locked ")
            }
            if (unlocked.isNotEmpty()) {
                append(' ')
                withStyle(SpanStyle(color = unlockedFg, textDecoration = TextDecoration.Underline)) {
                    append(unlocked)
                }
            }
        } else if (unlocked.isNotEmpty() || staged.isEmpty()) {
            withStyle(SpanStyle(color = unlockedFg, textDecoration = TextDecoration.Underline)) {
                append(unlocked.ifEmpty { fallbackText })
            }
        }
    }
    Box(
        modifier = modifier
            .padding(start = startInset, end = 8.dp, bottom = if (flushBottom) 0.dp else 3.dp)
            .clip(shape)
            .background(containerColor)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = label,
            modifier = if (PinyinGlideTrace.enabled) PinyinGlideTrace.frame(
                "reading", PinyinGlideTrace.content(liveGlideWord, listOf(label.text)),
            ) else Modifier,
            fontSize = 13.sp,
            lineHeight = 16.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.StartEllipsis,
        )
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
        if (state.expandedCandidateReadings.size != state.expandedCandidates.size) return state.conversionReadings
        val present = state.expandedCandidateReadings.filterNotNull()
        val presentSet = present.toHashSet()
        val ordered = state.expandedCandidateGroups.filter { it in presentSet }
        return (state.conversionReadings + ordered + present).distinct()
    }

    /**
     * Right-side candidates for the expanded panel, matching Gboard's layout:
     * - In "单字" mode: all single characters across high-probability syllables in decoder order.
     * - In normal mode: full sentences and high-probability 2–3 char prefix words across plausible
     *   syllables interleaved with high-probability single characters (never discarding other
     *   high-probability syllables or burying prefix words behind dozens of single characters).
     */
    fun indices(state: KeyboardUiState): List<Int> {
        val grouped = state.settings.cjk.pinyinGroupedCandidates && state.composer === PinyinComposer &&
            PinyinComposer.fullPinyin && state.expandedCandidateReadings.size == state.expandedCandidates.size
        if (!grouped) return state.expandedCandidates.indices.toList()
        val phrases = ArrayList<Int>()
        val allSingles = ArrayList<Int>()
        val seen = HashSet<String>()
        for (index in state.expandedCandidates.indices) {
            val text = state.expandedCandidates[index]
            if (!seen.add(text)) continue
            val isSingle = text.codePointCount(0, text.length) == 1
            if (isSingle) {
                allSingles.add(index)
            } else if (!singleOnly) {
                phrases.add(index)
            }
        }
        if (singleOnly) return allSingles
        if (phrases.isEmpty()) return allSingles
        if (allSingles.isEmpty()) return phrases
        val out = ArrayList<Int>(phrases.size + allSingles.size)
        var pIdx = 0
        var sIdx = 0
        // Keep the top 2 phrases first, then interleave 1 high-probability single character
        // every 3 phrases so both 2–3 char prefix words and common single chars stay immediately visible.
        while (pIdx < phrases.size) {
            val batch = if (pIdx == 0) 2 else 3
            repeat(batch) {
                if (pIdx < phrases.size) out.add(phrases[pIdx++])
            }
            if (sIdx < allSingles.size) out.add(allSingles[sIdx++])
        }
        while (sIdx < allSingles.size) out.add(allSingles[sIdx++])
        return out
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
            }.maxOfOrNull { it.index + 1 } ?: if (info.visibleItemsInfo.isNotEmpty()) 1 else 0)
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
 * All lower rows, with the Gboard-style 3-column layout:
 * - Left rail: progressive syllable-locking options + bottom "单字" toggle.
 * - Center: scrollable candidate grid starting from the next unconverted syllable.
 * - Right rail: 4 vertical action buttons (Page Up ▲, Page Down ▼, Backspace/Unlock ⌫, Enter ↵).
 */
@Composable
internal fun CandidatePanelBody(
    state: KeyboardUiState,
    panel: CandidatePanelState,
    gridScroll: ScrollState,
    onPickReading: (String) -> Unit = {},
    onBackspace: () -> Unit = {},
    onEnter: () -> Unit = {},
    content: @Composable (List<Int>) -> Unit,
) {
    val syllables = panel.railSyllables(state)
    val showLeftRail = state.settings.cjk.pinyinGroupedCandidates && state.composer === PinyinComposer &&
        PinyinComposer.fullPinyin && (syllables.isNotEmpty() || state.lockedSyllableCount > 0)
    val showActionRail = state.composer.isConversion
    val pinned = state.settings.suggestionStrip.pinCandidateRow
    val indices = panel.indices(state).drop(if (pinned) panel.firstRowCount else 0)
    if (!showLeftRail && !showActionRail) {
        content(indices)
        return
    }
    val scope = rememberCoroutineScope()
    val roleFeedback = LocalKeyRoleFeedback.current
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().height(keyRowsHeight(state))) {
            if (showLeftRail) {
                Column(Modifier.width(CandidateRailWidth).fillMaxHeight().padding(horizontal = 3.dp)) {
                    key(state.lockedSyllableCount, state.composingLockedPrefix) {
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                            syllables.forEach { syllable ->
                                CandidateReadingFilter(syllable, selected = false) {
                                    onPickReading(syllable)
                                }
                            }
                        }
                    }
                    CandidateReadingFilter(stringResource(R.string.ime_pinyin_candidates_single), panel.singleOnly) {
                        panel.singleOnly = !panel.singleOnly
                    }
                }
                VerticalDivider()
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                key(state.lockedSyllableCount, state.composingLockedPrefix, panel.singleOnly) { content(indices) }
            }
            if (showActionRail) {
                val canPageUp = gridScroll.canScrollBackward
                val canPageDown = gridScroll.canScrollForward
                val actionBg = MaterialTheme.colorScheme.secondaryContainer
                val actionFg = MaterialTheme.colorScheme.onSecondaryContainer
                Column(
                    modifier = Modifier
                        .width(CandidateActionRailWidth)
                        .fillMaxHeight()
                        .padding(start = 4.dp, end = 6.dp, top = 4.dp, bottom = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // 1. Page Up (▲)
                    CandidateActionKey(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        background = actionBg.copy(alpha = if (canPageUp) 0.9f else 0.42f),
                        enabled = canPageUp,
                        onClick = {
                            val step = (gridScroll.viewportSize * 0.85f).roundToInt().coerceAtLeast(1)
                            scope.launch { gridScroll.animateScrollTo((gridScroll.value - step).coerceAtLeast(0)) }
                        },
                    ) {
                        TriangleGlyph(up = true, color = actionFg.copy(alpha = if (canPageUp) 1f else 0.35f))
                    }
                    // 2. Page Down (▼)
                    CandidateActionKey(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        background = actionBg.copy(alpha = if (canPageDown) 0.9f else 0.42f),
                        enabled = canPageDown,
                        onClick = {
                            val step = (gridScroll.viewportSize * 0.85f).roundToInt().coerceAtLeast(1)
                            scope.launch {
                                gridScroll.animateScrollTo((gridScroll.value + step).coerceAtMost(gridScroll.maxValue))
                            }
                        },
                    ) {
                        TriangleGlyph(up = false, color = actionFg.copy(alpha = if (canPageDown) 1f else 0.35f))
                    }
                    // 3. Backspace (⌫): unlocks the last locked syllable first; otherwise deletes a char.
                    CandidateActionKey(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        background = actionBg.copy(alpha = 0.9f),
                        enabled = true,
                        repeatOnHold = true,
                        repeatDelayMs = state.settings.keyRepeat.startDelayMs,
                        repeatIntervalMs = state.settings.keyRepeat.deleteMs,
                        onClick = {
                            roleFeedback(KeySoundTarget.of(KeySoundRole.DELETE))
                            if (state.lockedSyllableCount > 0) onPickReading("") else onBackspace()
                        },
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Backspace,
                            contentDescription = null,
                            tint = actionFg,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    // 4. Enter / Return (↵)
                    CandidateActionKey(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        background = MaterialTheme.colorScheme.primaryContainer,
                        cornerRadius = 18.dp,
                        enabled = true,
                        onClick = {
                            roleFeedback(KeySoundTarget.of(KeySoundRole.ENTER))
                            onEnter()
                        },
                    ) {
                        ReturnArrowGlyph(color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
            }
        }
    }
}

@Composable
private fun CandidateActionKey(
    modifier: Modifier,
    background: Color,
    cornerRadius: androidx.compose.ui.unit.Dp = 10.dp,
    enabled: Boolean,
    repeatOnHold: Boolean = false,
    repeatDelayMs: Int = 300,
    repeatIntervalMs: Int = 60,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val repeatScope = rememberCoroutineScope()
    val action = rememberUpdatedState(onClick)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(background)
            .then(
                if (!repeatOnHold) {
                    Modifier.clickable(enabled = enabled, onClick = onClick)
                } else {
                    Modifier.semantics {
                        onClick {
                            if (enabled) action.value()
                            enabled
                        }
                    }.pointerInput(enabled, repeatDelayMs, repeatIntervalMs) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (!enabled) return@awaitEachGesture
                            down.consume()
                            action.value()
                            val repeatJob = repeatScope.launch {
                                kotlinx.coroutines.delay(repeatDelayMs.toLong().coerceAtLeast(0L))
                                while (true) {
                                    action.value()
                                    kotlinx.coroutines.delay(repeatIntervalMs.toLong().coerceAtLeast(1L))
                                }
                            }
                            try {
                                waitForUpOrCancellation()
                            } finally {
                                repeatJob.cancel()
                            }
                        }
                    }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun TriangleGlyph(up: Boolean, color: Color) {
    Canvas(modifier = Modifier.size(12.dp)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            if (up) {
                moveTo(w / 2f, h * 0.22f)
                lineTo(w * 0.92f, h * 0.78f)
                lineTo(w * 0.08f, h * 0.78f)
            } else {
                moveTo(w * 0.08f, h * 0.22f)
                lineTo(w * 0.92f, h * 0.22f)
                lineTo(w / 2f, h * 0.78f)
            }
            close()
        }
        drawPath(path = path, color = color)
    }
}

@Composable
private fun ReturnArrowGlyph(color: Color) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val stroke = Stroke(width = 1.9.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        val shaft = Path().apply {
            moveTo(w * 0.78f, h * 0.26f)
            lineTo(w * 0.78f, h * 0.58f)
            lineTo(w * 0.24f, h * 0.58f)
        }
        drawPath(path = shaft, color = color, style = stroke)
        val head = Path().apply {
            moveTo(w * 0.42f, h * 0.40f)
            lineTo(w * 0.22f, h * 0.58f)
            lineTo(w * 0.42f, h * 0.76f)
        }
        drawPath(path = head, color = color, style = stroke)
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
