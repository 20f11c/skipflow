package com.skipflow.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Brightness4
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skipflow.app.R
import com.skipflow.app.ui.kit.BrandMark
import com.skipflow.app.ui.kit.Chevron
import com.skipflow.app.ui.kit.ConfirmDialog
import com.skipflow.app.ui.kit.Pill
import com.skipflow.app.ui.kit.V3Card
import com.skipflow.app.ui.kit.V3Container
import com.skipflow.app.ui.kit.V3Footnote
import com.skipflow.app.ui.theme.AppShape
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
 * 设置页：v3 Bento 风格。
 * 外观分段 + 2×2 功能磁贴 + 可展开的关于卡片，移除类动作降级为文字行。
 */
@Composable
fun SettingsScreen(
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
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
    val p = LocalPalette.current
    var confirmReset by remember { mutableStateOf(false) }
    var appsExpanded by remember { mutableStateOf(false) }
    var aboutExpanded by remember { mutableStateOf(false) }

    V3Container(bottomInset = bottomInset) {
        // 页头
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_title), style = AppType.display, color = p.ink)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.settings_subtitle),
                    style = AppType.caption,
                    color = p.inkMuted,
                )
            }
            Pill(text = "v$versionName")
        }

        // 外观
        V3Card {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.settings_appearance), style = AppType.row, color = p.ink)
                    Spacer(Modifier.weight(1f))
                    Text(
                        stringResource(R.string.settings_appearance_hint),
                        style = AppType.caption,
                        color = p.inkMuted,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(p.sunken)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ThemeSegment(
                        label = stringResource(R.string.theme_system),
                        icon = Icons.Outlined.Brightness4,
                        selected = themeMode == ThemeMode.SYSTEM,
                        onClick = { onThemeModeChange(ThemeMode.SYSTEM) },
                        modifier = Modifier.weight(1f),
                    )
                    ThemeSegment(
                        label = stringResource(R.string.theme_light),
                        icon = Icons.Outlined.LightMode,
                        selected = themeMode == ThemeMode.LIGHT,
                        onClick = { onThemeModeChange(ThemeMode.LIGHT) },
                        modifier = Modifier.weight(1f),
                    )
                    ThemeSegment(
                        label = stringResource(R.string.theme_dark),
                        icon = Icons.Outlined.DarkMode,
                        selected = themeMode == ThemeMode.DARK,
                        onClick = { onThemeModeChange(ThemeMode.DARK) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        Spacer(Modifier.height(AppSpace.l))

        // 2×2 功能磁贴
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BentoActionTile(
                title = stringResource(R.string.settings_runtime_title),
                big = stringResource(R.string.settings_runtime_big),
                caption = stringResource(R.string.settings_runtime_sub),
                highlighted = true,
                onClick = onOpenDiagnostics,
                modifier = Modifier.weight(1f),
            )
            BentoActionTile(
                title = stringResource(R.string.settings_app_update_title),
                big = if (checkingUpdate) {
                    stringResource(R.string.common_checking)
                } else {
                    "v$versionName"
                },
                caption = if (checkingUpdate) {
                    stringResource(R.string.settings_app_update_wait)
                } else {
                    stringResource(R.string.settings_app_update_sub)
                },
                onClick = onCheckUpdate,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BentoActionTile(
                title = stringResource(R.string.settings_rules_update_title),
                big = stringResource(R.string.settings_rules_update_big, adaptedApps.size),
                caption = stringResource(R.string.settings_rules_update_sub),
                onClick = onOpenRules,
                modifier = Modifier.weight(1f),
            )
            BentoActionTile(
                title = stringResource(R.string.settings_adapted_title),
                big = stringResource(R.string.settings_adapted_big, adaptedApps.size),
                caption = if (adaptedApps.isEmpty()) {
                    stringResource(R.string.settings_adapted_sub)
                } else {
                    adaptedApps.take(2).joinToString(" · ") { it.label }
                },
                onClick = if (adaptedApps.isEmpty()) null else { { appsExpanded = !appsExpanded } },
                modifier = Modifier.weight(1f),
            )
        }

        if (appsExpanded && adaptedApps.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            V3Card {
                Column(Modifier.fillMaxWidth()) {
                    adaptedApps.forEachIndexed { index, app ->
                        if (index > 0) SettingsDivider()
                        AdaptedAppRow(app = app)
                    }
                }
            }
        }

        Spacer(Modifier.height(AppSpace.l))

        // 关于（折叠卡片）
        V3Card {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { aboutExpanded = !aboutExpanded }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(AppShape.tileSmall)
                            .background(p.sunken),
                        contentAlignment = Alignment.Center,
                    ) {
                        BrandMark(size = 26.dp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_about), style = AppType.row, color = p.ink)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            stringResource(R.string.settings_about_sub),
                            style = AppType.caption,
                            color = p.inkMuted,
                        )
                    }
                    Text(
                        text = "v$versionName",
                        style = AppType.note.copy(fontWeight = FontWeight.Medium),
                        color = p.inkMuted,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = if (aboutExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = if (aboutExpanded) {
                            stringResource(R.string.common_collapse)
                        } else {
                            stringResource(R.string.common_expand)
                        },
                        tint = p.inkMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (aboutExpanded) {
                    SettingsDivider()
                    SettingsRow(
                        stringResource(R.string.settings_developer),
                        value = developer,
                        onClick = onOpenDeveloper,
                    )
                    SettingsDivider()
                    SettingsRow(
                        stringResource(R.string.settings_project_url),
                        subtitle = "github.com/20f11c/skipflow",
                        value = "Star",
                        onClick = onOpenRepository,
                    )
                    SettingsDivider()
                    SettingsRow(
                        stringResource(R.string.settings_reward),
                        subtitle = stringResource(R.string.settings_reward_sub),
                        onClick = onOpenReward,
                    )
                }
            }
        }

        Spacer(Modifier.height(AppSpace.l))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                tint = p.inkMuted,
                modifier = Modifier.size(13.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                stringResource(R.string.settings_local_note),
                style = AppType.caption,
                color = p.inkMuted,
            )
        }
        Spacer(Modifier.height(AppSpace.m))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AppShape.button)
                .clickable(role = Role.Button) { confirmReset = true }
                .padding(vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.settings_reset),
                style = AppType.note.copy(fontWeight = FontWeight.SemiBold),
                color = p.danger,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(AppSpace.s))
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BrandMark(size = 32.dp)
            Spacer(Modifier.height(8.dp))
            V3Footnote(stringResource(R.string.settings_footer, versionName))
        }
    }

    ConfirmDialog(
        visible = confirmReset,
        title = stringResource(R.string.settings_reset_title),
        message = stringResource(R.string.settings_reset_message),
        confirmLabel = stringResource(R.string.settings_reset_confirm),
        destructive = true,
        onConfirm = {
            confirmReset = false
            onResetDefaults()
        },
        onDismiss = { confirmReset = false },
    )
}
