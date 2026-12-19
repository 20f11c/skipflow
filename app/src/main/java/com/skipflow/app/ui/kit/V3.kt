package com.skipflow.app.ui.kit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skipflow.app.rules.RuleSubscription
import com.skipflow.app.ui.STAT_COLORS
import com.skipflow.app.ui.components.rememberAppIcon
import com.skipflow.app.ui.theme.AppShape
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import kotlin.math.absoluteValue

/**
 * Bento Console 共用壳：20dp 页边距、状态栏留白、可滚动内容。
 * bottomInset 应已包含悬浮 Dock 与导航栏高度，这里再补 16dp 呼吸空间。
 */
@Composable
fun V3Container(
    bottomInset: Dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = LocalPalette.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvas)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = bottomInset + 16.dp),
        content = content,
    )
}

/** V3 卡片：不自带外边距，也不做横向内边距，由调用方决定。 */
@Composable
fun V3Card(
    modifier: Modifier = Modifier,
    shape: Shape = AppShape.tile,
    background: Color? = null,
    borderColor: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = LocalPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background ?: p.card)
            .border(
                width = 1.dp,
                color = borderColor ?: p.hairline.copy(alpha = if (p.isDark) 0.55f else 0.78f),
                shape = shape,
            ),
        content = content,
    )
}

/** 区块标题：左侧标题，右侧可选文字链接（带 Chevron）。 */
@Composable
fun V3SectionLabel(
    title: String,
    trailing: String? = null,
    trailingTint: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    Row(
        modifier = modifier.fillMaxWidth().padding(top = 20.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = AppType.heading.copy(fontSize = 16.sp),
            color = p.ink,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            val color = if (onClick != null || trailingTint) p.tintText else p.inkMuted
            if (onClick != null) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(role = Role.Button, onClick = onClick)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = trailing,
                        style = AppType.note.copy(fontWeight = FontWeight.SemiBold),
                        color = color,
                    )
                    Spacer(Modifier.size(4.dp))
                    Chevron(color = color, size = 10.dp)
                }
            } else {
                Text(text = trailing, style = AppType.caption, color = color)
            }
        }
    }
}

/** 品牌标：圆角方块内的 play + bar 图形。 */
@Composable
fun BrandMark(size: Dp = 34.dp, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.28f))
            .background(Brush.linearGradient(listOf(p.brandGradientStart, p.brandGradientEnd))),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size * 0.56f)) {
            val w = this.size.width
            val h = this.size.height
            val barW = w * 0.22f
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(w * 0.58f, 0f),
                size = Size(barW, h),
                cornerRadius = CornerRadius(barW / 2f),
            )
            val path = Path().apply {
                moveTo(0f, 0f)
                lineTo(w * 0.44f, h / 2f)
                lineTo(0f, h)
                close()
            }
            drawPath(path, Color.White)
        }
    }
}

/** 规则来源图标：有真图标用真图标，没有则用取色首字。 */
@Composable
fun SourceIcon(
    sub: RuleSubscription,
    size: Dp = 44.dp,
    modifier: Modifier = Modifier,
) {
    val pkg = if (sub.id.contains('.') && !sub.id.startsWith("http")) sub.id else ""
    val px = with(LocalDensity.current) { size.roundToPx() }
    val icon = rememberAppIcon(pkg, px)
    val bg = STAT_COLORS[(sub.id.hashCode().absoluteValue) % STAT_COLORS.size]
    val shape = RoundedCornerShape(size * 0.28f)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(if (icon == null) bg else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Image(
                bitmap = icon,
                contentDescription = null,
                modifier = Modifier.size(size).clip(shape),
            )
        } else {
            Text(
                text = sub.name.trim().take(1).ifEmpty { "?" },
                style = AppType.heading.copy(fontSize = size.value.times(0.42f).sp),
                color = Color.White,
            )
        }
    }
}

/** 圆形图标按钮，用于返回、日志、添加等顶栏操作。 */
@Composable
fun CircleIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val feedback = rememberTapFeedback()
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(p.card)
            .border(1.dp, p.hairline.copy(alpha = if (p.isDark) 0.6f else 0.85f), CircleShape)
            .clickable(role = Role.Button) {
                feedback.tap()
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = p.ink,
            modifier = Modifier.size(19.dp),
        )
    }
}

/** 可点击的 Toggle（视觉仍是 Controls.Toggle，点击区扩到 56×40）。 */
@Composable
fun ClickableToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: String? = null,
) {
    val feedback = rememberTapFeedback()
    val labelModifier = label?.let { Modifier.semantics { contentDescription = it } } ?: Modifier
    Box(
        modifier = modifier
            .clip(CircleShape)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { value ->
                    feedback.tap()
                    onCheckedChange(value)
                },
            )
            // label 之前是死参数：用 contentDescription 让 TalkBack 念出开关名称与状态（Kimi优化方案 C3）。
            .then(labelModifier)
            .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        Toggle(checked = checked, enabled = enabled)
    }
}

/** V3 提示条：无外边距，颜色由 tone 决定。 */
@Composable
fun V3Notice(
    text: String,
    tone: Tone = Tone.Muted,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val bg = when (tone) {
        Tone.Danger -> p.dangerSoft
        Tone.Success -> p.successSoft
        else -> p.sunken
    }
    val fg = when (tone) {
        Tone.Danger -> p.danger
        Tone.Success -> p.success
        else -> p.inkSoft
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(AppShape.tileSmall)
            .background(bg)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Dot(color = fg, size = 6.dp)
        Spacer(Modifier.size(10.dp))
        Text(text = text, style = AppType.note, color = fg)
    }
}

/** V3 脚注。 */
@Composable
fun V3Footnote(text: String, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Text(
        text = text,
        style = AppType.caption,
        color = p.inkMuted,
        modifier = modifier.padding(top = 12.dp),
    )
}
