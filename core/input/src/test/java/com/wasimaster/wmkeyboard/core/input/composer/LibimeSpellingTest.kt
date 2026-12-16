package com.wasimaster.wmkeyboard.core.input.composer

import org.junit.Assert.*
import org.junit.Test

class LibimeSpellingTest {
    private fun stroke(start: Int, typed: String, alternative: String, cost: Double = -0.5) =
        PinyinGlide.Stroke(start, typed, listOf(PinyinGlide.Alternative(alternative, cost)))

    @Test fun localSyllableCannotOutrankEvidenceFromTheWholeStroke() {
        val full = listOf(PinyinGlide.Alternative("niao", -1.75), PinyinGlide.Alternative("jiao", -3.39))
        val local = PinyinGlide.Slot(0, "ni", listOf(PinyinGlide.Alternative("jiu", -0.61)))
        val stroke = PinyinGlide.Stroke(0, "nihao", full, listOf(local))
        val paths = LibimePinyin.spellings(stroke.typed, listOf(stroke), emptyList()).associateBy { it.text }
        assertEquals(0.0, paths.getValue("nihao").penalty, 0.0)
        assertEquals(-1.75, paths.getValue("niao").penalty, 0.0)
        assertEquals(-3.39, paths.getValue("jiuhao").penalty, 0.0)
    }

    @Test fun literalIsAlwaysRetained() {
        val paths = LibimePinyin.spellings("liqnbi", listOf(stroke(0, "liqn", "lian")), emptyList())
        assertEquals("liqnbi", paths[0].text)
        assertArrayEquals(intArrayOf(0, 1, 2, 3, 4, 5, 6), paths[0].offsets)
        assertEquals(-0.5, paths.first { it.text == "lianbi" }.penalty, 0.0)
    }

    @Test fun changedStrokePreservesCorrectedTailAfterPrefixCommit() {
        val alternative = LibimePinyin.spellings("nho", listOf(stroke(0, "nho", "nihao")), emptyList()).last()
        assertEquals("nihao", alternative.text)
        // Choosing 你 consumes the original stroke and restores hao to the composing buffer.
        assertEquals(3, alternative.offsets[2])
        assertEquals("hao", alternative.text.substring(2))
        assertEquals(3, alternative.offsets.last())
    }

    @Test fun twoStrokesKeepOriginalOffsetsAndSumEvidence() {
        val paths = LibimePinyin.spellings("nhozt", listOf(stroke(0, "nho", "nihao"), stroke(3, "zt", "zhong", -0.7)), emptyList())
        val both = paths.first { it.text == "nihaozhong" }
        assertEquals(-1.2, both.penalty, 0.00001)
        assertEquals(3, both.offsets[5])
        assertEquals(5, both.offsets.last())
        assertEquals(both.text.length + 1, both.offsets.size)
        assertTrue(both.offsets.asList().zipWithNext().all { (a,b) -> a<=b })
    }

    @Test fun partialPickFromAnAlternateSpellingKeepsTheOriginalSyllableBoundary() {
        val previous = PinyinSyllables.valid
        try {
            PinyinSyllables.valid = setOf("bai", "bao", "he", "yuan", "yan")
            val paths = LibimePinyin.spellings("baiheyuan", listOf(stroke(0, "baiheyuan", "baoheyan")), emptyList())
            val alternative = paths.first { it.text == "baoheyan" }
            assertEquals(5, alternative.offsets[5])
            assertEquals(9, alternative.offsets.last())
        } finally {
            PinyinSyllables.valid = previous
        }
    }

    @Test fun aSplitSyllableKeepsTheBoundaryBeforeAnUnchangedSuffix() {
        val previous = PinyinSyllables.valid
        try {
            PinyinSyllables.valid = setOf("yuan", "yu", "yan", "ma")
            val paths = LibimePinyin.spellings("yuanma", listOf(stroke(0, "yuanma", "yuyanma")), emptyList())
            val alternative = paths.first { it.text == "yuyanma" }
            assertEquals(4, alternative.offsets[5])
            assertEquals(6, alternative.offsets[7])
        } finally {
            PinyinSyllables.valid = previous
        }
    }

    @Test fun repairsDoNotOverrideTrajectorySpan() {
        val paths = LibimePinyin.spellings("liqnbi", listOf(stroke(0, "liqn", "lian")), listOf(stroke(0, "liqn", "lin", -2.3)))
        assertFalse(paths.any { it.text == "linbi" })
    }

    @Test fun staleAndInvalidEvidenceIsIgnored() {
        val strokes = listOf(stroke(0, "other", "lian"), stroke(0, "liqn", "lian", Double.NaN), stroke(0, "liqn", "lian", 1.0))
        assertEquals(listOf("liqn"), LibimePinyin.spellings("liqn", strokes, emptyList()).map { it.text })
    }

    @Test fun correctionAfterChangedLengthStrokeUsesOriginalOffsets() {
        val paths = LibimePinyin.spellings("nhoqign",listOf(stroke(0,"nho","nihao")),listOf(stroke(3,"qign","qing",-2.3)))
        val combined = paths.first { it.text == "nihaoqing" }
        assertEquals(-2.8,combined.penalty,0.00001)
        assertEquals(3,combined.offsets[5])
        assertEquals(7,combined.offsets.last())
    }

    @Test fun overlappingStaleStrokeCannotCorruptThePositionMap() {
        val paths = LibimePinyin.spellings("nho",listOf(stroke(1,"ho","hao"),stroke(0,"nho","nihao")),emptyList())
        assertTrue(paths.all { it.offsets.size == it.text.length + 1 && it.offsets.last() == 3 })
    }

    @Test fun decodingModeDefaultsToOriginalAndCompatSwitchSyncs() {
        val previous = CjkConfig.pinyinDecodingMode
        try {
            assertEquals(PinyinDecodingMode.ORIGINAL, previous)
            CjkConfig.pinyinEnhancedDecoding = true
            assertEquals(PinyinDecodingMode.LIBIME, CjkConfig.pinyinDecodingMode)
            CjkConfig.pinyinDecodingMode = PinyinDecodingMode.ENHANCED
            assertTrue(CjkConfig.pinyinEnhancedDecoding)
            CjkConfig.pinyinEnhancedDecoding = false
            assertEquals(PinyinDecodingMode.ORIGINAL, CjkConfig.pinyinDecodingMode)
        } finally {
            CjkConfig.pinyinDecodingMode = previous
        }
    }
}
