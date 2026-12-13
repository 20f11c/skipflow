package com.skipflow.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
    Screen(title = "诊断", onBack = onBack, bottomInset = bottomInset) {
        SectionLabel("运行")
        Card {
            ListRow(
                title = "连接",
                value = if (state.connected) "已连接" else "未连接",
                valueTone = if (state.connected) Tone.Success else Tone.Danger,
                showChevron = false,
            )
            Divider()
            ListRow(
                title = "检测结果",
                value = state.status.ifEmpty { "尚未开始" },
                showChevron = false,
            )
            Divider()
            ListRow(
                title = "前台应用",
                value = state.foreground.ifEmpty { "—" },
                showChevron = false,
            )
            Divider()
            ListRow(
                title = "节点数",
                value = if (state.nodeCount > 0) "${state.nodeCount}" else "—",
                showChevron = false,
            )
            if (state.lastAction.isNotEmpty()) {
                Divider()
                ListRow(
                    title = "最近动作",
                    value = state.lastAction,
                    valueTone = Tone.Success,
                    showChevron = false,
                )
            }
        }

        SectionLabel("权限")
        Card {
            ListRow(
                title = "无障碍服务",
                subtitle = when {
                    state.connected -> "正在运行，可以读到目标应用界面"
                    state.enabledInSettings -> "已勾选，等待系统连接"
                    else -> "未开启。没有它，规则一条都不会执行"
                },
                value = when {
                    state.connected -> "运行中"
                    state.enabledInSettings -> "连接中"
                    else -> "去开启"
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
                title = "后台运行",
                subtitle = if (state.batteryOk) {
                    "系统不会冻结本应用"
                } else {
                    "部分机型会冻结后台，收不到界面变化"
                },
                value = if (state.batteryOk) "已允许" else "去设置",
                valueTone = if (state.batteryOk) Tone.Success else Tone.Danger,
                onClick = onOpenBattery,
            )
            Divider()
            ListRow(
                title = "通知",
                subtitle = "前台服务保活提示需要它",
                value = if (state.notificationsOk) "已开启" else "去开启",
                valueTone = if (state.notificationsOk) Tone.Success else Tone.Danger,
                onClick = onOpenNotifications,
            )
        }

        if (state.lastText.isNotEmpty()) {
            SectionLabel("页面文本")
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

        SectionLabel("说明")
        Notice(
            text = "广告浮层常被标记为「对无障碍不重要」。不带 flagIncludeNotImportantViews 时，" +
                "它在节点树里根本不存在，看起来就像无障碍读不到广告。",
        )

        Spacer(Modifier.height(AppSpace.xl))
        Column(modifier = Modifier.padding(horizontal = AppSpace.l)) {
            SecondaryButton(text = "立即检测一次", onClick = onScan)
        }
    }
}
