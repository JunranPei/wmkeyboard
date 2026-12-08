package com.wasimaster.wmkeyboard.app

import androidx.compose.ui.res.stringResource
import com.wasimaster.wmkeyboard.R
import com.wasimaster.wmkeyboard.core.settings.LanguageKeySwipe
import com.wasimaster.wmkeyboard.core.settings.SettingsDefaults
import com.wasimaster.wmkeyboard.core.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun SettingsGroupScope.languageKeySwipeRow(
    settings: LiveSettings,
    repository: SettingsRepository,
    scope: CoroutineScope,
    visible: Boolean,
) {
    item(visible = visible, level = SettingLevel.STANDARD) {
        ChoiceSetting(
            R.string.smileboard_language_key_swipe_title,
            subtitle = stringResource(R.string.smileboard_language_key_swipe_subtitle),
            options = listOf(
                LanguageKeySwipe.OFF to stringResource(R.string.smileboard_language_key_swipe_off),
                LanguageKeySwipe.HORIZONTAL to stringResource(R.string.smileboard_language_key_swipe_horizontal),
                LanguageKeySwipe.VERTICAL to stringResource(R.string.smileboard_language_key_swipe_vertical),
                LanguageKeySwipe.BOTH to stringResource(R.string.smileboard_language_key_swipe_both),
            ),
            selected = settings.watch { it.layoutBehavior.languageKeySwipe },
            default = SettingsDefaults.layoutBehavior.languageKeySwipe,
        ) { mode -> scope.launch { repository.setLanguageKeySwipe(mode) } }
    }
}
