package com.wasimaster.wmkeyboard.app

import androidx.compose.ui.res.stringResource
import com.wasimaster.wmkeyboard.R
import com.wasimaster.wmkeyboard.core.settings.SettingsDefaults
import com.wasimaster.wmkeyboard.core.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Candidate presentation is independent of the selected language or decoder. */
internal fun SettingsGroupScope.candidatePanelRows(
    settings: LiveSettings,
    repository: SettingsRepository,
    scope: CoroutineScope,
) {
    item(level = SettingLevel.STANDARD) {
        ToggleSetting(
            R.string.smileboard_candidate_pin_row_title,
            stringResource(R.string.smileboard_candidate_pin_row_subtitle),
            settings.watch { it.suggestionStrip.pinCandidateRow },
            default = SettingsDefaults.suggestionStrip.pinCandidateRow,
        ) { on -> scope.launch { repository.setPinCandidateRow(on) } }
    }
    item(level = SettingLevel.STANDARD) {
        ToggleSetting(
            R.string.smileboard_candidate_instant_title,
            stringResource(R.string.smileboard_candidate_instant_subtitle),
            settings.watch { it.suggestionStrip.instantCandidateSwitch },
            default = SettingsDefaults.suggestionStrip.instantCandidateSwitch,
        ) { on -> scope.launch { repository.setInstantCandidateSwitch(on) } }
    }
}
