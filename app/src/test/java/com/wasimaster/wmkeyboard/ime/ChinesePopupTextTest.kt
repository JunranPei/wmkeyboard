package com.wasimaster.wmkeyboard.ime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChinesePopupTextTest {
    @Test
    fun `an explicitly picked Chinese popup capital is literal text`() {
        assertTrue(literalChinesePopupText("zh", true, "A"))
        assertTrue(literalChinesePopupText("zh", true, "Z"))
    }

    @Test
    fun `ordinary Pinyin and other keyboards keep their current handling`() {
        assertFalse(literalChinesePopupText("zh", true, "a"))
        assertFalse(literalChinesePopupText("zh", true, "nihao"))
        assertFalse(literalChinesePopupText("zh", false, "A"))
        assertFalse(literalChinesePopupText("en", false, "A"))
        assertFalse(literalChinesePopupText("ja", true, "A"))
        assertFalse(literalChinesePopupText("zh", true, ""))
    }
}
