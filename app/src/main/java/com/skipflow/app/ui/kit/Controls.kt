package com.skipflow.app.ui.kit

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skipflow.app.ui.theme.AppShape
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import androidx.compose.foundation.layout.Column

/**
 * 开关。[checked] 只决定外观，语义与点击都在外层的 [SwitchRow] 上——
 * 这样读屏念的是「自动续播，去片尾自动上滑，已选中，双击切换」，
 * 而不是一个没有名字的开关。
 */
@Composable
fun Toggle(checked: Boolean, enabled: Boolean = true) {
    val p = LocalPalette.current
    val knobOffset by animateDpAsState(
        targetValue = if (checked) 20.dp else 0.dp,
        animationSpec = tween(durationMillis = 160),
        label = "toggleKnob",
    )
    Box(
        modifier = Modifier
            .size(width = 52.dp, height = 32.dp)
            .clip(CircleShape)
            .background(
                when {
                    !enabled -> p.sunken
                    checked -> p.tint
                    else -> p.track
                },
            )
            .padding(2.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = knobOffset)
                .size(28.dp)
                .shadow(1.dp, CircleShape)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

/** 主按钮：强调色底 + 高对比文字，按钮前后景都按实测对比度选。 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val p = LocalPalette.current
    // 按钮配色全部走 token，不再分深浅两套硬编码。
    // 新色板里 p.tint（#0A6FE0）实测白字 4.81:1，深浅主题都能直接用；
    // 危险色深色底压白字只有 3.41:1，改用墨色字。
    val bg = when {
        !enabled -> p.sunken
        danger -> p.danger
        else -> p.tint
    }
    val ink = when {
        !enabled -> p.inkMuted
        danger && p.isDark -> Color(0xFF1A1200)
        else -> p.onTint
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(AppShape.button)
            .background(bg)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = AppSpace.xl, vertical = AppSpace.l),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, style = AppType.heading, color = ink, textAlign = TextAlign.Center)
    }
}

/** 次要动作：描边按钮。 */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val p = LocalPalette.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(AppShape.button)
            .border(1.dp, p.hairline, AppShape.button)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = AppSpace.xl, vertical = AppSpace.m),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = AppType.body.copy(fontWeight = FontWeight.Medium),
            color = if (enabled) p.ink else p.inkMuted,
            textAlign = TextAlign.Center,
        )
    }
}

/** 分段控件：轨道沉底、选中块浮起，选中项 40dp 高（热区 46）。 */
@Composable
fun SegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val feedback = rememberTapFeedback()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AppSpace.l)
            .clip(AppShape.field)
            .background(p.sunken)
            .padding(3.dp),
    ) {
        options.forEachIndexed { index, label ->
            val active = index == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(AppShape.segment)
                    .background(if (active) p.card else Color.Transparent)
                    .selectable(
                        selected = active,
                        role = Role.Tab,
                        onClick = {
                            feedback.tap()
                            onSelect(index)
                        },
                    )
                    .heightIn(min = 40.dp)
                    .padding(vertical = AppSpace.s, horizontal = AppSpace.xs),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = if (active) AppType.note.copy(fontWeight = FontWeight.SemiBold) else AppType.note,
                    color = if (active) p.ink else p.inkSoft,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 状态胶囊。文字用主文字色，颜色只做底与点。 */
@Composable
fun Pill(text: String, tone: Tone = Tone.Ink) {
    val p = LocalPalette.current
    val bg = when (tone) {
        Tone.Danger -> p.dangerSoft
        Tone.Success -> p.successSoft
        else -> p.tintSoft
    }
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Dot(color = if (tone == Tone.Ink) p.tint else tone.color(p), size = 7.dp)
        Spacer(Modifier.width(6.dp))
        Text(text = text, style = AppType.caption.copy(fontWeight = FontWeight.SemiBold), color = p.ink)
    }
}

/** 标题栏右侧的图标按钮：48dp 热区，22dp 图形。 */
@Composable
fun IconAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) p.ink else p.inkMuted,
            modifier = Modifier.size(22.dp),
        )
    }
}

/** 小尺寸文字按钮：用在卡片行尾（全部检查、重试这类局部动作）。热区仍有 36dp。 */
@Composable
fun CompactButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val p = LocalPalette.current
    Box(
        modifier = modifier
            .clip(AppShape.segment)
            .border(1.dp, p.hairline, AppShape.segment)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 36.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = AppType.note.copy(fontWeight = FontWeight.Medium),
            color = if (enabled) p.ink else p.inkMuted,
        )
    }
}

/** 输入框：无边框，沉底底色；占位符是独立节点，读屏不会念两遍。 */
@Composable
fun Field(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    error: Boolean = false,
    imeAction: ImeAction = ImeAction.Done,
    onDone: () -> Unit = {},
    focusRequester: FocusRequester? = null,
) {
    val p = LocalPalette.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(AppShape.field)
            .background(p.sunken)
            .then(if (error) Modifier.border(1.dp, p.danger, AppShape.field) else Modifier)
            .heightIn(min = 52.dp)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(text = placeholder, style = AppType.body, color = p.inkMuted, maxLines = 1)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = AppType.body.copy(color = p.ink),
            cursorBrush = SolidColor(p.tint),
            keyboardOptions = KeyboardOptions(
                imeAction = imeAction,
                keyboardType = KeyboardType.Uri,
            ),
            keyboardActions = KeyboardActions(
                onDone = { onDone() },
                onGo = { onDone() },
            ),
            modifier = Modifier
                .fillMaxWidth()
                .then(if (focusRequester == null) Modifier else Modifier.focusRequester(focusRequester)),
        )
    }
}

/** 一小段留白，页面里用。 */
@Composable
fun Gap(height: Dp) {
    Spacer(Modifier.height(height))
}

@Composable
fun HGap(width: Dp) {
    Spacer(Modifier.width(width))
}


/**
 * 渐变主按钮（设计稿的「暂停自动化」「添加第三方规则」）。
 *
 * 为什么单独一个组件而不是给 PrimaryButton 加参数：
 * 纯色按钮是常规操作，渐变按钮是**页面唯一的主行动**，两者语义不同。
 * 混在一起会让每个页面都想用渐变色，最终失去强调作用。
 */
@Composable
fun GradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
) {
    val p = LocalPalette.current
    val feedback = rememberTapFeedback()

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(AppShape.button)
            .background(
                Brush.horizontalGradient(
                    listOf(p.brandGradientStart, p.brandGradientEnd),
                ),
            )
            .clickable(role = Role.Button) {
                feedback.strong()
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(AppSpace.s))
            }
            Text(
                text = text,
                style = AppType.heading,
                color = Color.White,
            )
        }
    }
}


/**
 * 状态徽章（设计稿的绿色「运行中」胶囊）。
 *
 * 比单纯一个圆点信息量大：圆点只能表示「有无」，徽章能写清状态文字，
 * 方案 §6 要求「状态不能只靠颜色单独传达」，文字是必需的。
 */
@Composable
fun StatusBadge(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = AppSpace.s, vertical = 3.dp),
    ) {
        Text(
            text = text,
            style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
            color = color,
        )
    }
}

/**
 * 带前置图标的列表行（设计稿设置页每行左侧有图标）。
 *
 * 与 ListRow 的区别：那个是纯文字行。带图标时视觉重量不同，
 * 需要额外的左内边距和图标尺寸约束，混在一起会让两种行的基线对不齐。
 */
@Composable
fun IconListRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    title: String,
    subtitle: String? = null,
    value: String? = null,
    valueTone: Tone = Tone.Muted,
    showChevron: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick)
                else Modifier,
            )
            .heightIn(min = 56.dp)
            .padding(horizontal = AppSpace.l, vertical = AppSpace.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(p.sunken),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = p.tintText,
                    modifier = Modifier.size(19.dp),
                )
            }
            Spacer(Modifier.width(AppSpace.m))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = AppType.row, color = p.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Spacer(Modifier.height(AppSpace.xs))
                Text(
                    text = subtitle,
                    style = AppType.caption,
                    color = p.inkMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (value != null) {
            Spacer(Modifier.width(AppSpace.m))
            Text(text = value, style = AppType.body, color = valueTone.color(p), maxLines = 1)
        }
        if (showChevron) {
            Spacer(Modifier.width(AppSpace.s))
            Chevron(color = p.inkMuted)
        }
    }
}
