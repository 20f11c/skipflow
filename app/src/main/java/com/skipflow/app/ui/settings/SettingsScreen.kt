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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.outlined.Brightness4
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box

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
        // 设计稿：三张可视化主题卡片（不是分段控件）。
        // 卡片能同时显示图标、名称、描述和选中勾，信息量比分段控件大得多，
        // 也让用户在点击前就知道每个选项是什么意思。
        SectionLabel("外观设置")
        Card {
            Column(modifier = Modifier.padding(AppSpace.l)) {
                Text(
                    text = "选择 SkipFlow 的界面主题",
                    style = AppType.caption,
                    color = p.inkMuted,
                )
                Spacer(Modifier.height(AppSpace.m))
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpace.s)) {
                    ThemeCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.Brightness4,
                        title = "跟随系统",
                        subtitle = "自动切换",
                        selected = themeMode == ThemeMode.SYSTEM,
                        onClick = { feedback.tap(); onThemeModeChange(ThemeMode.SYSTEM) },
                    )
                    ThemeCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.DarkMode,
                        title = "深色",
                        subtitle = "推荐",
                        selected = themeMode == ThemeMode.DARK,
                        onClick = { feedback.tap(); onThemeModeChange(ThemeMode.DARK) },
                    )
                    ThemeCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.LightMode,
                        title = "浅色",
                        subtitle = "明亮模式",
                        selected = themeMode == ThemeMode.LIGHT,
                        onClick = { feedback.tap(); onThemeModeChange(ThemeMode.LIGHT) },
                    )
                }
            }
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


/**
 * 主题选项卡片（设计稿设置页的三张卡）。
 *
 * 与分段控件的区别：卡片能放图标 + 名称 + 描述 + 选中勾，
 * 用户点之前就知道「跟随系统」是自动切换、「深色」是推荐。
 * 选中态同时用**边框 + 勾图标**双重标记，不只靠颜色（方案 §6）。
 */
@Composable
private fun ThemeCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) p.tintSoft else p.sunken)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) p.tint else p.hairline,
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = AppSpace.m),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) p.tintText else p.inkSoft,
                modifier = Modifier.size(26.dp),
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "已选中",
                    tint = p.tint,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
        Spacer(Modifier.height(AppSpace.s))
        Text(
            text = title,
            style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
            color = if (selected) p.tintText else p.ink,
            maxLines = 1,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = subtitle,
            style = AppType.caption.copy(fontSize = 10.sp),
            color = p.inkMuted,
            maxLines = 1,
        )
    }
}
