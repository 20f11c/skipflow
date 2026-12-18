package com.skipflow.app.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.skipflow.app.R
import androidx.compose.ui.window.Dialog
import com.skipflow.app.ui.theme.AppShape
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette

/** 底部弹层。遮罩可点关闭；键盘弹出时整体上推。 */
@Composable
fun Sheet(
    visible: Boolean,
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!visible) return
    val p = LocalPalette.current
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(p.scrim)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .clip(AppShape.sheet)
                .background(p.card)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = AppSpace.xl, vertical = AppSpace.m),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(36.dp)
                    .height(5.dp)
                    .clip(CircleShape)
                    .background(p.hairline),
            )
            Spacer(Modifier.height(AppSpace.l))
            Text(text = title, style = AppType.title, color = p.ink)
            Spacer(Modifier.height(AppSpace.l))
            content()
            Spacer(Modifier.height(AppSpace.m))
        }
    }
}

/** 确认弹层。危险动作用 [destructive]，按钮换成危险色。 */
@Composable
fun ConfirmDialog(
    visible: Boolean,
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = false,
) {
    if (!visible) return
    val p = LocalPalette.current
    val feedback = rememberTapFeedback()
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(p.card)
                .padding(AppSpace.xl),
        ) {
            Text(text = title, style = AppType.heading, color = p.ink)
            Spacer(Modifier.height(AppSpace.s))
            Text(text = message, style = AppType.note, color = p.inkSoft)
            Spacer(Modifier.height(AppSpace.xl))
            Row(modifier = Modifier.fillMaxWidth()) {
                SecondaryButton(
                    text = stringResource(R.string.common_cancel),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(AppSpace.m))
                PrimaryButton(
                    text = confirmLabel,
                    onClick = {
                        feedback.strong()
                        onConfirm()
                    },
                    modifier = Modifier.weight(1f),
                    danger = destructive,
                )
            }
        }
    }
}

/** 三个一级入口。悬浮 Dock 始终出现在每个页面上，进详情也不收起。 */
enum class AppTab(val labelRes: Int) {
    Home(R.string.common_home),
    Sources(R.string.common_sources),
    Settings(R.string.common_settings),
}

private fun AppTab.icon(): ImageVector = when (this) {
    AppTab.Home -> Icons.Outlined.Home
    AppTab.Sources -> Icons.Outlined.List
    AppTab.Settings -> Icons.Outlined.Settings
}

@Composable
fun BottomNav(current: AppTab, onSelect: (AppTab) -> Unit) {
    val p = LocalPalette.current
    val feedback = rememberTapFeedback()
    val shape = RoundedCornerShape(32.dp)
    val activeBg = if (p.isDark) p.tint else p.ink
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .shadow(
                    elevation = if (p.isDark) 6.dp else 10.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = 0.14f),
                    spotColor = Color.Black.copy(alpha = 0.18f),
                )
                .clip(shape)
                .background(p.card)
                .padding(horizontal = 8.dp, vertical = 7.dp),
        ) {
            AppTab.entries.forEach { tab ->
                val active = tab == current
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(26.dp))
                        .background(if (active) activeBg else Color.Transparent),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .selectable(
                                selected = active,
                                role = Role.Tab,
                                onClick = {
                                    if (!active) feedback.tap()
                                    onSelect(tab)
                                },
                            ),
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = tab.icon(),
                            contentDescription = null,
                            tint = if (active) Color.White else p.inkMuted,
                            modifier = Modifier.size(21.dp),
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = stringResource(tab.labelRes),
                            style = if (active) {
                                AppType.note.copy(fontWeight = FontWeight.SemiBold)
                            } else {
                                AppType.note.copy(fontWeight = FontWeight.Medium)
                            },
                            color = if (active) Color.White else p.inkMuted,
                        )
                    }
                }
            }
        }
    }
}
