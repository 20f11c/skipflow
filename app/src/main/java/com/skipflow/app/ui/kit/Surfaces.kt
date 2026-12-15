package com.skipflow.app.ui.kit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skipflow.app.R
import com.skipflow.app.ui.theme.AppShape
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import com.skipflow.app.ui.theme.Palette

/**
 * 语义色相。屏幕上所有"有色文字"都从这里取，不在别处手写 Color。
 * 按 `color.md › Inclusive color`：颜色不是唯一载体，每个状态同时有文字说明。
 */
enum class Tone { Ink, Soft, Muted, Danger, Success }

fun Tone.color(p: Palette): Color = when (this) {
    Tone.Ink -> p.ink
    Tone.Soft -> p.inkSoft
    Tone.Muted -> p.inkMuted
    Tone.Danger -> p.danger
    Tone.Success -> p.success
}

/**
 * 一个页面：状态栏留白 + （可选）返回行 + 大标题 + 内容。
 *
 * 内容默认滚动；[scroll] = false 时内容自己占满剩余高度（日志页要在里面放 weight 列表）。
 */
@Composable
fun Screen(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    scroll: Boolean = true,
    bottomInset: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = LocalPalette.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvas)
            .statusBarsPadding(),
    ) {
        if (onBack != null) BackBar(onBack)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = AppSpace.l,
                    end = AppSpace.m,
                    top = if (onBack == null) AppSpace.s else 0.dp,
                    bottom = AppSpace.m,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = AppType.display,
                    color = p.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                if (subtitle != null) {
                    Spacer(Modifier.height(AppSpace.xs))
                    Text(text = subtitle, style = AppType.note, color = p.inkSoft)
                }
            }
            actions()
        }
        if (scroll) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = bottomInset + AppSpace.s),
                content = content,
            )
        } else {
            Column(modifier = Modifier.fillMaxWidth().weight(1f), content = content)
        }
    }
}

@Composable
private fun BackBar(onBack: () -> Unit) {
    val p = LocalPalette.current
    Box(modifier = Modifier.fillMaxWidth().padding(start = AppSpace.s, top = AppSpace.xs)) {
        Row(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clip(AppShape.button)
                .clickable(role = Role.Button, onClick = onBack)
                .padding(horizontal = AppSpace.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Chevron(color = p.inkMuted, flipX = true)
            Spacer(Modifier.width(AppSpace.xs))
            Text(text = stringResource(R.string.common_back), style = AppType.body, color = p.ink)
        }
    }
}

/** 分组标题。中文不做全大写、不做字距拉伸。 */
@Composable
fun SectionLabel(text: String, trailing: String? = null, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = AppSpace.l, end = AppSpace.l, top = AppSpace.xxl, bottom = AppSpace.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = text, style = AppType.caption, color = p.inkMuted, modifier = Modifier.weight(1f))
        if (trailing != null) {
            Text(text = trailing, style = AppType.caption, color = p.inkMuted)
        }
    }
}

/** 卡片容器：亮色靠 1dp 描边分层，暗色靠底色亮度分层。 */
@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AppSpace.l)
            .clip(AppShape.card)
            .background(p.card)
            .then(if (p.isDark) Modifier else Modifier.border(1.dp, p.hairline, AppShape.card)),
        content = content,
    )
}

/** 卡片内分隔线，左侧缩进 16，和行文字对齐。 */
@Composable
fun Divider(startInset: Dp = AppSpace.l) {
    val p = LocalPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = startInset)
            .height(1.dp)
            .background(p.hairline),
    )
}

/** 细箭头。比 Material 的 KeyboardArrowRight 更接近系统控件的笔画。 */
@Composable
fun Chevron(color: Color, size: Dp = 12.dp, flipX: Boolean = false) {
    Canvas(modifier = Modifier.size(size)) {
        scale(scaleX = if (flipX) -1f else 1f, scaleY = 1f, pivot = center) {
            val w = this.size.width
            val h = this.size.height
            val stroke = 1.8.dp.toPx()
            drawLine(
                color = color,
                start = Offset(w * 0.30f, h * 0.06f),
                end = Offset(w * 0.74f, h * 0.5f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = color,
                start = Offset(w * 0.74f, h * 0.5f),
                end = Offset(w * 0.30f, h * 0.94f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
fun Dot(color: Color, size: Dp = 9.dp) {
    Box(modifier = Modifier.size(size).clip(CircleShape).background(color))
}

/**
 * 一行。
 *
 * [onClick] 非空时整行可点并带 ripple；整行语义合并，读屏会一次念完
 * 「标题 + 副标题 + 右侧值」，而不是拆成三个无主节点。
 */
@Composable
fun ListRow(
    title: String,
    subtitle: String? = null,
    value: String? = null,
    valueTone: Tone = Tone.Muted,
    subtitleTone: Tone = Tone.Muted,
    titleTone: Tone = Tone.Ink,
    showChevron: Boolean = true,
    minHeight: Dp = 56.dp,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val p = LocalPalette.current
    val click = if (onClick != null && enabled) {
        Modifier.clickable(role = Role.Button, onClick = onClick)
    } else {
        Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(click)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = minHeight)
            .padding(horizontal = AppSpace.l, vertical = AppSpace.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = AppType.row,
                color = if (enabled) titleTone.color(p) else p.inkMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(AppSpace.xs))
                Text(
                    text = subtitle,
                    style = AppType.note,
                    color = subtitleTone.color(p),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (value != null) {
            Spacer(Modifier.width(AppSpace.m))
            Text(
                text = value,
                style = AppType.body,
                color = valueTone.color(p),
                maxLines = 1,
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(AppSpace.m))
            trailing()
        }
        if (showChevron && trailing == null) {
            Spacer(Modifier.width(AppSpace.s))
            Chevron(color = p.inkMuted)
        }
    }
}

/** 开关行：整行都是热区（52dp 的小球不是唯一目标），切换带触感。 */
@Composable
fun SwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val p = LocalPalette.current
    val feedback = rememberTapFeedback()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = {
                    feedback.tap()
                    onCheckedChange(it)
                },
            )
            .semantics(mergeDescendants = true) {}
            .heightIn(min = 60.dp)
            .padding(horizontal = AppSpace.l, vertical = AppSpace.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = AppType.row,
                color = if (enabled) p.ink else p.inkMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(AppSpace.xs))
                Text(text = subtitle, style = AppType.note, color = p.inkMuted, maxLines = 3)
            }
        }
        Spacer(Modifier.width(AppSpace.m))
        Toggle(checked = checked, enabled = enabled)
    }
}

/** 空态：说清为什么空、下一步做什么。 */
@Composable
fun EmptyState(
    title: String,
    message: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = AppSpace.xxl, vertical = AppSpace.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text = title, style = AppType.heading, color = p.ink, textAlign = TextAlign.Center)
        Spacer(Modifier.height(AppSpace.s))
        Text(text = message, style = AppType.note, color = p.inkMuted, textAlign = TextAlign.Center)
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(AppSpace.l))
            SecondaryButton(text = actionLabel, onClick = onAction, modifier = Modifier.width(200.dp))
        }
    }
}

/** 行内说明 / 警告。永远带圆点，不靠底色单独表意。 */
@Composable
fun Notice(text: String, tone: Tone = Tone.Muted) {
    val p = LocalPalette.current
    val tinted = tone == Tone.Danger || tone == Tone.Success
    val bg = when (tone) {
        Tone.Danger -> p.dangerSoft
        Tone.Success -> p.successSoft
        else -> p.card
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AppSpace.l)
            .clip(AppShape.card)
            .background(bg)
            .then(if (tinted) Modifier else Modifier.border(1.dp, p.hairline, AppShape.card))
            .padding(AppSpace.l),
        verticalAlignment = Alignment.Top,
    ) {
        Box(modifier = Modifier.padding(top = 6.dp)) {
            Dot(color = tone.color(p), size = 7.dp)
        }
        Spacer(Modifier.width(AppSpace.s))
        Text(text = text, style = AppType.note, color = p.inkSoft)
    }
}

/** 页面底部的灰色小字。 */
@Composable
fun Footnote(text: String, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Text(
        text = text,
        style = AppType.caption,
        color = p.inkMuted,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = AppSpace.l, end = AppSpace.l, top = AppSpace.m, bottom = AppSpace.s),
    )
}

/** 内容区留白，避免最后一个元素贴住底栏。 */
@Composable
fun BottomSpacer(height: Dp) {
    Spacer(Modifier.height(height))
}
