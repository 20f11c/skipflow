package com.skipflow.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skipflow.app.DevLog
import com.skipflow.app.log.LogDb
import com.skipflow.app.ui.kit.Card
import com.skipflow.app.ui.kit.ConfirmDialog
import com.skipflow.app.ui.kit.Divider
import com.skipflow.app.ui.kit.Field
import com.skipflow.app.ui.kit.Screen
import com.skipflow.app.ui.kit.SectionLabel
import com.skipflow.app.ui.kit.SegmentedControl
import com.skipflow.app.ui.kit.SwitchRow
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip

private const val PAGE_SIZE = 200
private val LEVEL_LABELS = listOf("全部", "信息+", "警告+", "错误")
private val LEVEL_VALUES = listOf<Char?>(null, 'I', 'W', 'E')

/**
 * 运行日志。
 *
 * 数据在 SQLite（`dev_log.db`），重启不丢；这里只负责读、筛、复制、分享。
 * 清空是危险动作，走确认弹层——它是排障证据，误点一下就没了。
 */
@Composable
fun LogScreen(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit,
    bottomInset: Dp,
) {
    val p = LocalPalette.current
    val listState = rememberLazyListState()

    var keyword by remember { mutableStateOf("") }
    var levelIndex by remember { mutableStateOf(0) }
    var limit by remember { mutableStateOf(PAGE_SIZE) }
    var entries by remember { mutableStateOf(listOf<DevLog.Entry>()) }
    var total by remember { mutableLongStateOf(0L) }
    var bytes by remember { mutableLongStateOf(0L) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(enabled, keyword, levelIndex, limit) {
        while (true) {
            val filter = LEVEL_VALUES[levelIndex]
            entries = withContext(Dispatchers.IO) {
                DevLog.query(limit = limit, minLevel = filter, keyword = keyword)
            }
            total = withContext(Dispatchers.IO) { DevLog.rowCount(filter, keyword) }
            bytes = DevLog.dbBytes()
            delay(1_500)
        }
    }

    // 日志是二级页面：从首页「最近活动 → 查看全部」进入，所以需要返回按钮。
    // 普通用户不会主动看日志，单独占一级 tab 会挤压日常入口。
    Screen(
        title = "运行日志",
        onBack = onBack,
        scroll = false,
        bottomInset = bottomInset,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Card {
                SwitchRow(
                    title = "记录运行日志",
                    subtitle = if (enabled) "正在写入本机数据库" else "开启后写入本机数据库，重启不丢",
                    checked = enabled,
                    onCheckedChange = onToggle,
                )
                Divider()
                Row(modifier = Modifier.fillMaxWidth()) {
                    LogAction("复制", onCopy, Modifier.weight(1f))
                    VerticalHairline()
                    LogAction("分享", onShare, Modifier.weight(1f))
                    VerticalHairline()
                    LogAction("清空", {
                        confirmClear = true
                    }, Modifier.weight(1f), danger = true)
                }
                Divider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = AppSpace.l, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${formatBytes(bytes)} · 共 $total 条",
                        style = AppType.caption,
                        color = p.inkMuted,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "留 ${LogDb.MAX_AGE_DAYS} 天",
                        style = AppType.caption,
                        color = p.inkMuted,
                    )
                }
            }

            Spacer(Modifier.height(AppSpace.m))
            Column(modifier = Modifier.padding(horizontal = AppSpace.l)) {
                Field(
                    value = keyword,
                    onValueChange = {
                        keyword = it
                        limit = PAGE_SIZE
                    },
                    placeholder = "搜索 tag 或日志内容",
                    imeAction = ImeAction.Search,
                )
            }
            Spacer(Modifier.height(AppSpace.s))
            SegmentedControl(
                options = LEVEL_LABELS,
                selectedIndex = levelIndex,
                onSelect = {
                    levelIndex = it
                    limit = PAGE_SIZE
                },
            )

            SectionLabel(
                text = "日志",
                trailing = if (total > entries.size) "${entries.size} / $total" else null,
            )

            Card(modifier = Modifier.weight(1f)) {
                when {
                    entries.isEmpty() -> Box(
                        modifier = Modifier.fillMaxSize().padding(AppSpace.xl),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = when {
                                !enabled -> "开发者日志未开启"
                                keyword.isNotBlank() -> "没有匹配「$keyword」的日志"
                                levelIndex > 0 -> "该级别下还没有日志"
                                else -> "等待日志…触发一次动作后会自动记录"
                            },
                            style = AppType.note,
                            color = p.inkMuted,
                            textAlign = TextAlign.Center,
                        )
                    }

                    else -> LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(horizontal = AppSpace.m, vertical = AppSpace.s),
                    ) {
                        items(entries) { entry ->
                            SelectionContainer {
                                TimelineRow(entry = entry, palette = p)
                            }
                        }
                        if (total > entries.size) {
                            item {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { limit += PAGE_SIZE }
                                        .padding(vertical = AppSpace.m),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "加载更多（还有 ${total - entries.size} 条）",
                                        style = AppType.note,
                                        color = p.ink,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(bottomInset))
        }
    }

    ConfirmDialog(
        visible = confirmClear,
        title = "清空运行日志？",
        message = "本机保存的 $total 条日志会被删除，无法恢复。排障前建议先复制或分享。",
        confirmLabel = "清空",
        destructive = true,
        onConfirm = {
            confirmClear = false
            onClear()
        },
        onDismiss = { confirmClear = false },
    )
}

@Composable
private fun LogAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
) {
    val p = LocalPalette.current
    Box(
        modifier = modifier.clickable(onClick = onClick).padding(vertical = 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = AppType.body.copy(fontWeight = FontWeight.Medium),
            color = if (danger) p.danger else p.ink,
        )
    }
}

@Composable
private fun VerticalHairline() {
    val p = LocalPalette.current
    Box(
        modifier = Modifier
            .padding(vertical = 10.dp)
            .width(1.dp)
            .height(22.dp)
            .background(p.hairline),
    )
}

private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

private fun timeOf(at: Long): String = timeFormat.format(Date(at))

private fun formatBytes(bytes: Long): String = when {
    bytes <= 0L -> "0 KB"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
}

/**
 * 时间线一行（设计稿：左侧彩色圆形状态图标，右侧事件 + 时间）。
 *
 * 设计稿用 ! / i 两种图标区分「警告 / 信息」，比纯文字等级（I/W/E）直观，
 * 而且图标形状本身是第二重信号 —— 色觉障碍用户也能靠形状分辨
 * （方案 §6 要求状态不能只靠颜色）。
 */
@Composable
private fun TimelineRow(
    entry: DevLog.Entry,
    palette: com.skipflow.app.ui.theme.Palette,
) {
    val iconColor = when (entry.level) {
        'E' -> palette.danger
        'W' -> palette.warn
        else -> palette.tint
    }
    val symbol = if (entry.level == 'I') "i" else "!"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp, horizontal = AppSpace.s),
    ) {
        Box(
            modifier = Modifier
                .padding(top = 2.dp)
                .size(20.dp)
                .clip(CircleShape)
                .background(iconColor.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = symbol,
                style = AppType.caption.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                color = iconColor,
            )
        }
        Spacer(Modifier.width(AppSpace.m))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    text = entry.tag,
                    style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(AppSpace.s))
                Text(text = timeOf(entry.at), style = AppType.caption, color = palette.inkMuted)
            }
            Spacer(Modifier.height(2.dp))
            Text(text = entry.message, style = AppType.note, color = palette.inkSoft)
        }
    }
}
