package com.skipflow.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skipflow.app.R
import com.skipflow.app.ui.kit.Card
import com.skipflow.app.ui.kit.Divider
import com.skipflow.app.ui.kit.ListRow
import com.skipflow.app.ui.kit.Notice
import com.skipflow.app.ui.kit.Screen
import com.skipflow.app.ui.kit.SecondaryButton
import com.skipflow.app.ui.kit.SectionLabel
import com.skipflow.app.ui.kit.Tone
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette

/** 诊断页要显示的一组实时状态，由 MainActivity 每秒喂一次。 */
data class DiagState(
    val connected: Boolean,
    val enabledInSettings: Boolean,
    val batteryOk: Boolean,
    val notificationsOk: Boolean,
    val status: String,
    val lastAction: String,
    val foreground: String,
    val nodeCount: Int,
    val lastText: String,
)

/**
 * 诊断。
 *
 * 这一页以前只能靠 `adb --es screen a11y` 打开，等于把排障信息藏起来了。
 * 现在它挂在设置的第一组：出问题时用户自己就能看到「服务连没连、看到了什么文本」。
 */
@Composable
fun DiagnosticsScreen(
    state: DiagState,
    onBack: () -> Unit,
    onOpenA11y: () -> Unit,
    onOpenBattery: () -> Unit,
    onOpenNotifications: () -> Unit,
    onScan: () -> Unit,
    bottomInset: Dp,
) {
    val p = LocalPalette.current
    Screen(title = stringResource(R.string.diag_title), onBack = onBack, bottomInset = bottomInset) {
        SectionLabel(stringResource(R.string.diag_section_run))
        Card {
            ListRow(
                title = stringResource(R.string.diag_connection),
                value = if (state.connected) {
                    stringResource(R.string.diag_connected)
                } else {
                    stringResource(R.string.diag_disconnected)
                },
                valueTone = if (state.connected) Tone.Success else Tone.Danger,
                showChevron = false,
            )
            Divider()
            ListRow(
                title = stringResource(R.string.diag_result),
                value = state.status.ifEmpty { stringResource(R.string.diag_not_started) },
                showChevron = false,
            )
            Divider()
            ListRow(
                title = stringResource(R.string.diag_foreground),
                value = state.foreground.ifEmpty { "—" },
                showChevron = false,
            )
            Divider()
            ListRow(
                title = stringResource(R.string.diag_nodes),
                value = if (state.nodeCount > 0) "${state.nodeCount}" else "—",
                showChevron = false,
            )
            if (state.lastAction.isNotEmpty()) {
                Divider()
                ListRow(
                    title = stringResource(R.string.diag_last_action),
                    value = state.lastAction,
                    valueTone = Tone.Success,
                    showChevron = false,
                )
            }
        }

        SectionLabel(stringResource(R.string.diag_section_perms))
        Card {
            ListRow(
                title = stringResource(R.string.diag_a11y),
                subtitle = when {
                    state.connected -> stringResource(R.string.diag_a11y_connected_sub)
                    state.enabledInSettings -> stringResource(R.string.diag_a11y_waiting_sub)
                    else -> stringResource(R.string.diag_a11y_off_sub)
                },
                value = when {
                    state.connected -> stringResource(R.string.diag_status_running)
                    state.enabledInSettings -> stringResource(R.string.diag_status_connecting)
                    else -> stringResource(R.string.diag_status_open)
                },
                valueTone = when {
                    state.connected -> Tone.Success
                    state.enabledInSettings -> Tone.Soft
                    else -> Tone.Danger
                },
                onClick = onOpenA11y,
            )
            Divider()
            ListRow(
                title = stringResource(R.string.perm_battery),
                subtitle = if (state.batteryOk) {
                    stringResource(R.string.diag_battery_ok_sub)
                } else {
                    stringResource(R.string.diag_battery_off_sub)
                },
                value = if (state.batteryOk) {
                    stringResource(R.string.common_allowed)
                } else {
                    stringResource(R.string.diag_battery_settings)
                },
                valueTone = if (state.batteryOk) Tone.Success else Tone.Danger,
                onClick = onOpenBattery,
            )
            Divider()
            ListRow(
                title = stringResource(R.string.perm_notifications),
                subtitle = stringResource(R.string.diag_notifications_sub),
                value = if (state.notificationsOk) {
                    stringResource(R.string.common_enabled)
                } else {
                    stringResource(R.string.diag_status_open)
                },
                valueTone = if (state.notificationsOk) Tone.Success else Tone.Danger,
                onClick = onOpenNotifications,
            )
        }

        if (state.lastText.isNotEmpty()) {
            SectionLabel(stringResource(R.string.diag_section_text))
            Card {
                Column(modifier = Modifier.fillMaxWidth().padding(AppSpace.l)) {
                    Text(
                        text = state.lastText,
                        style = AppType.mono,
                        color = p.inkSoft,
                    )
                }
            }
        }

        SectionLabel(stringResource(R.string.diag_section_notes))
        Notice(
            text = stringResource(R.string.diag_notes),
        )

        Spacer(Modifier.height(AppSpace.xl))
        Column(modifier = Modifier.padding(horizontal = AppSpace.l)) {
            SecondaryButton(text = stringResource(R.string.diag_scan), onClick = onScan)
        }
    }
}
