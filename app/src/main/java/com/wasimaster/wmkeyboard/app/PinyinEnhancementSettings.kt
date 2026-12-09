package com.wasimaster.wmkeyboard.app

import androidx.compose.ui.res.stringResource
import com.wasimaster.wmkeyboard.R
import com.wasimaster.wmkeyboard.core.input.composer.PinyinDecodingMode
import com.wasimaster.wmkeyboard.core.settings.SettingsDefaults
import com.wasimaster.wmkeyboard.core.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Fork-specific controls kept outside the upstream language settings body. */
internal fun SettingsGroupScope.pinyinEnhancementRows(
    settings: LiveSettings,
    repository: SettingsRepository,
    scope: CoroutineScope,
) {
    item(level = SettingLevel.STANDARD) {
        ChoiceSetting(
            R.string.smileboard_pinyin_decoder_title,
            subtitle = stringResource(R.string.smileboard_pinyin_decoder_subtitle),
            options = listOf(
                PinyinDecodingMode.ORIGINAL to stringResource(R.string.smileboard_pinyin_decoder_standard),
                PinyinDecodingMode.ENHANCED to stringResource(R.string.smileboard_pinyin_decoder_joint),
                PinyinDecodingMode.LIBIME to stringResource(R.string.smileboard_pinyin_decoder_libime),
            ),
            selected = settings.watch { it.cjk.pinyinDecodingMode },
            default = SettingsDefaults.cjk.pinyinDecodingMode,
        ) { mode -> scope.launch { repository.setPinyinDecodingMode(mode) } }
    }
    item(level = SettingLevel.STANDARD) {
        ToggleSetting(
            R.string.smileboard_pinyin_panel_title,
            stringResource(R.string.smileboard_pinyin_panel_subtitle),
            settings.watch { it.cjk.pinyinGroupedCandidates },
            default = SettingsDefaults.cjk.pinyinGroupedCandidates,
        ) { on -> scope.launch { repository.setPinyinGroupedCandidates(on) } }
    }
}
