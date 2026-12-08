package com.wasimaster.wmkeyboard.core.settings

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class SmileBoardSettingsTest {
    @Test
    fun `every swipe direction selects the expected neighbour`() {
        assertEquals(-1, LanguageKeySwipe.BOTH.direction(-80f, 5f, 40f))
        assertEquals(1, LanguageKeySwipe.BOTH.direction(80f, 5f, 40f))
        assertEquals(-1, LanguageKeySwipe.BOTH.direction(5f, -80f, 40f))
        assertEquals(1, LanguageKeySwipe.BOTH.direction(5f, 80f, 40f))
    }

    @Test
    fun `the axis choice and off setting leave other movements alone`() {
        assertEquals(0, LanguageKeySwipe.OFF.direction(80f, 0f, 40f))
        assertEquals(0, LanguageKeySwipe.HORIZONTAL.direction(5f, 80f, 40f))
        assertEquals(0, LanguageKeySwipe.VERTICAL.direction(80f, 5f, 40f))
        assertEquals(0, LanguageKeySwipe.BOTH.direction(20f, -15f, 40f))
    }

    @Test
    fun `a diagonal uses its dominant axis`() {
        assertEquals(-1, LanguageKeySwipe.HORIZONTAL.direction(-80f, 45f, 40f))
        assertEquals(1, LanguageKeySwipe.VERTICAL.direction(-45f, 80f, 40f))
    }

    @Test
    fun `new settings survive the existing backup format with both boolean values`() {
        for (value in listOf(false, true)) {
            val prefs = mutablePreferencesOf(
                booleanPreferencesKey("smileboard_pinyin_enhanced_decoding") to value,
                booleanPreferencesKey("smileboard_pinyin_grouped_candidates") to !value,
                booleanPreferencesKey("smileboard_pin_candidate_row") to value,
                booleanPreferencesKey("smileboard_instant_candidate_switch") to !value,
                stringPreferencesKey("smileboard_language_key_swipe") to LanguageKeySwipe.VERTICAL.name,
            )
            val decoded = SettingsBackup.decode(SettingsBackup.encode(prefs, false, 49, "0.6.8"))
            assertNotNull(decoded)
            val restored = decoded!!.entries.associate { it.name to it.value }
            assertEquals(5, restored.size)
            assertEquals(value, restored["smileboard_pinyin_enhanced_decoding"])
            assertEquals(!value, restored["smileboard_pinyin_grouped_candidates"])
            assertEquals(value, restored["smileboard_pin_candidate_row"])
            assertEquals(!value, restored["smileboard_instant_candidate_switch"])
            assertEquals("VERTICAL", restored["smileboard_language_key_swipe"])
        }
    }
}
