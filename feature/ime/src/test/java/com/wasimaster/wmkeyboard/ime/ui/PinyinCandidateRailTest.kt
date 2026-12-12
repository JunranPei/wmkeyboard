package com.wasimaster.wmkeyboard.ime.ui

import com.wasimaster.wmkeyboard.core.input.composer.PinyinComposer
import com.wasimaster.wmkeyboard.ime.KeyboardUiState
import org.junit.Assert.assertEquals
import org.junit.Test

class PinyinCandidateRailTest {
    @Test
    fun expandedCandidatesAddSyllablesMissingFromTheStrip() {
        val state = KeyboardUiState(
            composer = PinyinComposer,
            conversionReadings = listOf("bai"),
            expandedCandidates = listOf("白河院", "包", "包含"),
            expandedCandidateReadings = listOf("bai", "bao", "bao"),
            expandedCandidateGroups = listOf("bai", "bao"),
        )
        assertEquals(listOf("bai", "bao"), CandidatePanelState().railSyllables(state))
    }

    @Test
    fun railKeepsNextSyllablesFromTheStripAndExpandedGridAfterALock() {
        val state = KeyboardUiState(
            composer = PinyinComposer,
            lockedSyllableCount = 1,
            conversionReadings = listOf("yu", "yuan"),
            expandedCandidates = listOf("白宇", "白院", "白燕", "白"),
            expandedCandidateReadings = listOf("yu", "yuan", "yan", null),
            expandedCandidateGroups = listOf("bai", "yan", "yuan"),
        )
        assertEquals(listOf("yu", "yuan", "yan"), CandidatePanelState().railSyllables(state))
    }
}
