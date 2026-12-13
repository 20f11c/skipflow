package com.skipflow.app.ui.kit

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
    // 按钮前景色按实测对比度取：白字压浅蓝只有 4.02:1，所以浅色主按钮底加深到 #0062CC（5.80:1）；
    // 深色亮红底压白字只有 3.41:1，改用墨色字（5.45:1）。
    val bg = when {
        !enabled -> p.sunken
        danger -> p.danger
        p.isDark -> p.tint
        else -> Color(0xFF0062CC)
    }
    val ink = when {
        !enabled -> p.inkMuted
        danger && p.isDark -> Color(0xFF1A1200)
        danger -> Color.White
        else -> Color.White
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
