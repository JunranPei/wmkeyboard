package com.wasimaster.wmkeyboard.app

import androidx.compose.ui.res.stringResource
import com.wasimaster.wmkeyboard.R
import com.wasimaster.wmkeyboard.core.settings.LanguageKeySwipe
import com.wasimaster.wmkeyboard.core.settings.SettingsDefaults
import com.wasimaster.wmkeyboard.core.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun SettingsGroupScope.languageKeySwipeRow(
    mode: LanguageKeySwipe,
    repository: SettingsRepository,
    scope: CoroutineScope,
    globeDragActive: Boolean,
) {
    val enabled = mode != LanguageKeySwipe.OFF
    item(level = SettingLevel.ADVANCED) {
        ToggleSetting(
            R.string.smileboard_language_key_swipe_title,
            stringResource(
                if (globeDragActive) R.string.smileboard_language_key_swipe_subtitle_conflict
                else R.string.smileboard_language_key_swipe_subtitle,
            ),
            enabled,
            info = stringResource(R.string.smileboard_language_key_swipe_info),
            default = SettingsDefaults.layoutBehavior.languageKeySwipe != LanguageKeySwipe.OFF,
        ) { on ->
            scope.launch {
                repository.setLanguageKeySwipe(if (on) LanguageKeySwipe.HORIZONTAL else LanguageKeySwipe.OFF)
            }
        }
    }
    if (enabled) {
        item(level = SettingLevel.ADVANCED) {
            ChoiceSetting(
                R.string.smileboard_language_key_swipe_direction_title,
                subtitle = stringResource(R.string.smileboard_language_key_swipe_direction_subtitle),
                options = listOf(
                    LanguageKeySwipe.HORIZONTAL to stringResource(R.string.smileboard_language_key_swipe_horizontal),
                    LanguageKeySwipe.VERTICAL to stringResource(R.string.smileboard_language_key_swipe_vertical),
                    LanguageKeySwipe.BOTH to stringResource(R.string.smileboard_language_key_swipe_both),
                ),
                selected = mode,
                default = LanguageKeySwipe.HORIZONTAL,
            ) { chosen -> scope.launch { repository.setLanguageKeySwipe(chosen) } }
        }
    }
}
