package com.skipflow.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skipflow.app.ui.kit.Card
import com.skipflow.app.ui.kit.ConfirmDialog
import com.skipflow.app.ui.kit.Divider
import com.skipflow.app.ui.kit.Footnote
import com.skipflow.app.ui.kit.ListRow
import com.skipflow.app.ui.kit.Screen
import com.skipflow.app.ui.kit.SectionLabel
import com.skipflow.app.ui.kit.SwitchRow
import com.skipflow.app.ui.kit.Tone
import com.skipflow.app.ui.kit.rememberTapFeedback
import com.skipflow.app.ui.kit.SegmentedControl
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import com.skipflow.app.ui.theme.ThemeMode
import com.skipflow.app.util.relativeTime

/** 设置页「已适配应用」一行的数据，来自规则包。 */
data class AdaptedApp(
    val label: String,
    val packageName: String,
    /** 规则包更新时间（RulePackage.fetchedAt），0 表示从未更新过。 */
    val updatedAt: Long,
    /** 规则包声明的项目地址。 */
    val homepage: String?,
)

/**
 * 设置页只放"偏好"与"诊断入口"。
 *
 * 权限与运行状态一律在首页（单一真相源）；规则更新策略在每个订阅的详情页。
 * 这里出现这三类内容都是重复。
 *
 * 「外观」分组提供三态：跟随系统 / 深色 / 浅色。
 * 上一版做过三段控件但又撤掉，因为选了深色时状态栏图标还是黑的 ——
 * 根因是 enableEdgeToEdge() 没传 SystemBarStyle，现在已在 MainActivity 里
 * 随主题显式指定，这个问题已解决。
 */
@Composable
fun SettingsScreen(
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    devLogEnabled: Boolean,
    logCount: Long,
    onDevLogToggle: (Boolean) -> Unit,
    onOpenLog: () -> Unit,
    onOpenRules: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onCheckUpdate: () -> Unit,
    checkingUpdate: Boolean,
    versionName: String,
    adaptedApps: List<AdaptedApp>,
    onOpenReward: () -> Unit,
    developer: String,
    repository: String,
    onOpenDeveloper: () -> Unit,
    onOpenRepository: () -> Unit,
    onResetDefaults: () -> Unit,
    bottomInset: Dp,
) {
    val feedback = rememberTapFeedback()
    val p = LocalPalette.current
    var confirmReset by remember { mutableStateOf(false) }
    var appsExpanded by remember { mutableStateOf(false) }

    Screen(title = "设置", bottomInset = bottomInset) {
        SectionLabel("外观")
        Card {
            SegmentedControl(
                options = listOf("跟随系统", "深色", "浅色"),
                selectedIndex = when (themeMode) {
                    ThemeMode.SYSTEM -> 0
                    ThemeMode.DARK -> 1
                    ThemeMode.LIGHT -> 2
                },
                onSelect = { index ->
                    feedback.tap()
                    onThemeModeChange(
                        when (index) {
                            1 -> ThemeMode.DARK
                            2 -> ThemeMode.LIGHT
                            else -> ThemeMode.SYSTEM
                        },
                    )
                },
            )
            Spacer(Modifier.height(AppSpace.s))
            Text(
                text = "「跟随系统」会随 Android 的深色模式自动切换",
                style = AppType.caption,
                color = p.inkMuted,
            )
        }

        // —— 运行：方案 §5.5 要求「运行与权限」单独一组 ——
        SectionLabel("运行")
        Card {
            ListRow(
                title = "无障碍与运行状态",
                subtitle = "连接、检测结果、节点数",
                onClick = onOpenDiagnostics,
            )
        }

        // —— 更新：方案要求「应用更新与规则更新入口区分」 ——
        SectionLabel("更新")
        Card {
            ListRow(
                title = "应用更新",
                subtitle = "检查 SkipFlow 新版本",
                value = if (checkingUpdate) "检查中…" else null,
                onClick = onCheckUpdate,
            )
            Divider()
            ListRow(
                title = "规则更新",
                subtitle = "在订阅页检查各规则源",
                value = "${adaptedApps.size} 个应用",
                onClick = onOpenRules,
            )
        }

        // —— 日志 ——
        SectionLabel("日志")
        Card {
            ListRow(
                title = "运行日志",
                value = if (logCount > 0) "$logCount 条" else null,
                onClick = onOpenLog,
            )
            Divider()
            SwitchRow(
                title = "记录运行日志",
                subtitle = "写入本机 SQLite，重启不丢",
                checked = devLogEnabled,
                onCheckedChange = onDevLogToggle,
            )
        }

        SectionLabel("关于")
        Card {
            ListRow(title = "版本", value = versionName, showChevron = false)
            Divider()
            // 已适配应用：默认收起，点标题展开。每行 = 应用名 / 规则更新时间 / 项目地址(Star)
            ListRow(
                title = "已适配应用",
                subtitle = if (adaptedApps.isEmpty()) {
                    "由规则包决定，可在订阅页添加更多"
                } else {
                    "点击展开 ${adaptedApps.size} 个应用"
                },
                value = if (adaptedApps.isEmpty()) null else "${adaptedApps.size} 个",
                showChevron = false,
                onClick = if (adaptedApps.isEmpty()) null else { { appsExpanded = !appsExpanded } },
                trailing = if (adaptedApps.isEmpty()) null else {
                    {
                        Icon(
                            imageVector = if (appsExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = if (appsExpanded) "收起" else "展开",
                            tint = LocalPalette.current.inkSoft,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
            )
            if (appsExpanded && adaptedApps.isNotEmpty()) {
                Divider()
                adaptedApps.forEachIndexed { index, app ->
                    AdaptedAppRow(app = app)
                    if (index < adaptedApps.size - 1) Divider()
                }
            }
            Divider()
            ListRow(
                title = "赞赏支持",
                subtitle = "请作者喝杯咖啡",
                onClick = onOpenReward,
            )
            Divider()
            ListRow(
                title = "开发者",
                value = developer,
                onClick = onOpenDeveloper,
            )
            Divider()
            ListRow(
                title = "项目地址",
                subtitle = "github.com/20f11c/skipflow",
                showChevron = false,
                trailing = {
                    Text(
                        text = "Star",
                        style = AppType.row,
                        color = LocalPalette.current.tint,
                    )
                },
                onClick = onOpenRepository,
            )
            Divider()
            ListRow(
                title = "恢复默认设置",
                subtitle = "无障碍模式回到开启状态",
                titleTone = Tone.Danger,
                showChevron = false,
                onClick = {
                    feedback.strong()
                    confirmReset = true
                },
            )
        }
        Footnote("权限与运行状态见首页 · 规则更新见订阅详情")
    }

    ConfirmDialog(
        visible = confirmReset,
        title = "恢复默认设置？",
        message = "无障碍模式会回到开启状态，其他设置不受影响。",
        confirmLabel = "恢复",
        destructive = true,
        onConfirm = {
            confirmReset = false
            onResetDefaults()
        },
        onDismiss = { confirmReset = false },
    )
}

/**
 * 「已适配应用」的一行。
 *
 * 左：应用名（规则包包名取到的系统显示名）+ 更新时间（取规则包 fetchedAt，
 * 也就是这条规则最近一次下载时间；"从未"表示内置规则还没拉过更新）。
 * 右：项目地址入口，用 Star 图标 —— 点一下打开规则包 homepage。
 */
@Composable
private fun AdaptedAppRow(app: AdaptedApp) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !app.homepage.isNullOrBlank()) {
                val url = app.homepage ?: return@clickable
                runCatching {
                    ctx.startActivity(
                        android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(url),
                        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }.onFailure {
                    android.widget.Toast.makeText(ctx, "打不开浏览器", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            .padding(horizontal = AppSpace.l, vertical = AppSpace.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = app.label, style = AppType.row, color = p.ink)
            Spacer(Modifier.height(AppSpace.xs))
            Text(
                text = "规则更新于 ${relativeTime(app.updatedAt)}",
                style = AppType.note,
                color = p.inkSoft,
            )
        }
        Spacer(Modifier.width(AppSpace.s))
        Text(
            text = app.homepage
                ?.removePrefix("https://")
                ?.removePrefix("http://")
                ?: "—",
            style = AppType.note,
            color = if (app.homepage.isNullOrBlank()) p.inkMuted else p.tint,
            maxLines = 1,
        )
    }
}
