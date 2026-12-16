package com.wasimaster.wmkeyboard.app

import android.text.format.Formatter
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.wasimaster.wmkeyboard.R
import com.wasimaster.wmkeyboard.common.R as CommonR
import com.wasimaster.wmkeyboard.core.input.composer.PinyinDecodingMode
import com.wasimaster.wmkeyboard.core.input.composer.PumpkinModelStore
import com.wasimaster.wmkeyboard.core.netlog.InternetPermission
import com.wasimaster.wmkeyboard.core.settings.MeteredDecision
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
                PinyinDecodingMode.FLASH to stringResource(R.string.smileboard_pinyin_model_flash),
                PinyinDecodingMode.PUMPKIN to stringResource(R.string.smileboard_pinyin_model_pumpkin),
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
    PumpkinModelStore.ModelKind.entries.forEach { kind ->
        item(level = SettingLevel.STANDARD, key = kind) { PinyinModelDownloadRow(kind, settings) }
    }
}

@Composable
private fun PinyinModelDownloadRow(kind: PumpkinModelStore.ModelKind, settings: LiveSettings) {
    val context = LocalContext.current
    val filesDir = context.filesDir
    val statuses by PumpkinModelStore.statuses.collectAsState()
    val status = statuses[kind] ?: PumpkinModelStore.Status.NotDownloaded
    var askMetered by remember { mutableStateOf(false) }
    var blocked by remember { mutableStateOf(false) }
    LaunchedEffect(filesDir) { PumpkinModelStore.refresh(filesDir) }
    val subtitle = when (val value = status) {
        PumpkinModelStore.Status.NotDownloaded -> stringResource(
            R.string.smileboard_pinyin_model_download_hint,
            Formatter.formatShortFileSize(context, kind.size),
        )
        is PumpkinModelStore.Status.Downloading -> stringResource(
            R.string.smileboard_pinyin_model_downloading,
            Formatter.formatShortFileSize(context, value.bytes),
            Formatter.formatShortFileSize(context, value.total),
        )
        is PumpkinModelStore.Status.Paused -> stringResource(
            R.string.smileboard_pinyin_model_paused,
            Formatter.formatShortFileSize(context, value.bytes),
        )
        PumpkinModelStore.Status.Downloaded -> stringResource(R.string.smileboard_pinyin_model_ready)
        is PumpkinModelStore.Status.Failed -> stringResource(R.string.smileboard_pinyin_model_failed)
    }
    WmRow(
        title = kind.displayName,
        subtitle = subtitle,
        trailing = {
            when (status) {
                is PumpkinModelStore.Status.Downloading -> TextButton(onClick = { PumpkinModelStore.cancel(kind) }) {
                    Text(stringResource(CommonR.string.common_cancel))
                }
                PumpkinModelStore.Status.Downloaded -> TextButton(onClick = { PumpkinModelStore.delete(filesDir, kind) }) {
                    Text(stringResource(CommonR.string.common_delete))
                }
                else -> TextButton(enabled = InternetPermission.granted, onClick = {
                    when (downloadDecisionNow(context, settings.value)) {
                        MeteredDecision.ALLOWED -> PumpkinModelStore.start(filesDir, kind)
                        MeteredDecision.ASK -> askMetered = true
                        MeteredDecision.BLOCKED -> blocked = true
                    }
                }) {
                    Text(stringResource(if (status is PumpkinModelStore.Status.Paused || status is PumpkinModelStore.Status.Failed) CommonR.string.common_retry else CommonR.string.common_download))
                }
            }
        },
    )
    if (askMetered) MeteredDownloadDialog(
        detail = Formatter.formatShortFileSize(context, kind.size),
        onConfirm = {
            askMetered = false
            PumpkinModelStore.start(filesDir, kind)
        },
        onDismiss = { askMetered = false },
    )
    if (blocked) MeteredBlockedDialog(onDismiss = { blocked = false })
}
