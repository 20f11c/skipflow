package com.skipflow.app.ui.subscribe

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Sync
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skipflow.app.R
import com.skipflow.app.rules.RulePackage
import com.skipflow.app.rules.RuleSubscription
import com.skipflow.app.rules.RuleSwitch
import com.skipflow.app.rules.RuleTrust
import com.skipflow.app.ui.kit.Chevron
import com.skipflow.app.ui.kit.CircleIconButton
import com.skipflow.app.ui.kit.ClickableToggle
import com.skipflow.app.ui.kit.CompactButton
import com.skipflow.app.ui.kit.ConfirmDialog
import com.skipflow.app.ui.kit.Dot
import com.skipflow.app.ui.kit.Pill
import com.skipflow.app.ui.kit.PrimaryButton
import com.skipflow.app.ui.kit.SourceIcon
import com.skipflow.app.ui.kit.Tone
import com.skipflow.app.ui.kit.V3Card
import com.skipflow.app.ui.kit.V3Container
import com.skipflow.app.ui.kit.V3Footnote
import com.skipflow.app.ui.kit.V3Notice
import com.skipflow.app.ui.kit.V3SectionLabel
import com.skipflow.app.ui.theme.AppShape
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import com.skipflow.app.util.relativeTime

/**
 * 订阅详情：v3 Bento 布局。
 * 主 Tile（规则包）+ 双列开关 + 规则与设备列表，移除动作收到底部。
 */
@Composable
fun SubscriptionDetailScreen(
    sub: RuleSubscription,
    pkg: RulePackage?,
    checking: Boolean,
    onBack: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onAutoUpdateChange: (Boolean) -> Unit,
    onCheckNow: () -> Unit,
    /** 检查发现的远端新版本；非空时显示「更新到 vX」。 */
    pendingVersion: String?,
    onUpdate: () -> Unit,
    switchStates: Map<String, Boolean>,
    onSwitchChange: (switchId: String, on: Boolean) -> Unit,
    onViewRules: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
    bottomInset: Dp,
    pinned: Boolean = false,
    onPinToggle: (() -> Unit)? = null,
    /** 第三方源目标包是否已本地授权；官方源恒为 true。 */
    targetGranted: Boolean = true,
    /** 目标包名（用于授权说明文案）。 */
    targetPackage: String? = null,
    /** 用户确认授权目标应用。 */
    onGrantTarget: (() -> Unit)? = null,
    /** 用户撤销目标应用授权。 */
    onRevokeTarget: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    var confirmRemove by remember { mutableStateOf(false) }
    var confirmGrant by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }

    val official = sub.url.contains("20f11c/skipflow")
    val failed = sub.lastError != null
    val ruleCount = pkg?.rules?.size ?: sub.ruleCount
    val stateText = when {
        !sub.enabled -> stringResource(R.string.source_disabled)
        failed -> stringResource(R.string.source_update_failed)
        else -> stringResource(R.string.detail_state_active)
    }
    val version = sub.version ?: pkg?.version

    V3Container(bottomInset = bottomInset) {
        // 顶栏
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircleIconButton(
                icon = Icons.Outlined.ArrowBack,
                label = stringResource(R.string.common_back),
                onClick = onBack,
            )
            Text(
                text = stringResource(R.string.detail_title),
                style = AppType.heading,
                color = p.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            if (onPinToggle != null) {
                CompactButton(
                    text = if (pinned) {
                        stringResource(R.string.detail_pinned)
                    } else {
                        stringResource(R.string.detail_pin)
                    },
                    onClick = onPinToggle,
                )
            } else {
                Spacer(Modifier.width(40.dp))
            }
        }

        // 身份区
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SourceIcon(sub = sub, size = 56.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = sub.name,
                    style = AppType.display,
                    color = p.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(
                        color = when {
                            !sub.enabled -> p.track
                            failed -> p.danger
                            else -> p.success
                        },
                        size = 6.dp,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(
                            if (official) {
                                R.string.detail_subtitle_official
                            } else {
                                R.string.detail_subtitle_third
                            },
                            stateText,
                        ),
                        style = AppType.caption,
                        color = if (failed) p.danger else p.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (version != null) {
                Spacer(Modifier.width(8.dp))
                Pill(text = "v$version")
            }
        }

        // 第三方源目标包授权：远程规则不能自我授权操作某个 App（Kimi优化方案 §3.1）。
        if (!official && targetPackage != null) {
            Spacer(Modifier.height(10.dp))
            V3Notice(
                text = if (targetGranted) {
                    stringResource(R.string.detail_target_granted)
                } else {
                    stringResource(R.string.detail_target_grant_desc, targetPackage)
                },
                tone = if (targetGranted) Tone.Success else Tone.Danger,
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!targetGranted && onGrantTarget != null) {
                    PrimaryButton(
                        text = stringResource(R.string.detail_target_grant_action),
                        onClick = { confirmGrant = true },
                        modifier = Modifier.weight(1f),
                    )
                } else if (targetGranted && onRevokeTarget != null) {
                    CompactButton(
                        text = stringResource(R.string.detail_target_grant_revoke),
                        onClick = { onRevokeTarget() },
                    )
                }
            }
        }

        // Bento：规则包 Hero + 版本/来源
        Row(
            modifier = Modifier.fillMaxWidth().height(140.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1.55f)
                    .fillMaxHeight()
                    .clip(AppShape.tile)
            .background(Brush.linearGradient(p.hero.colors))
                    .padding(16.dp),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.detail_rule_package),
                            style = AppType.note,
                            color = Color.White.copy(alpha = 0.66f),
                        )
                        Spacer(Modifier.weight(1f))
                        ClickableToggle(checked = sub.enabled, onCheckedChange = onToggle)
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = if (sub.enabled) {
                            stringResource(R.string.detail_enabled)
                        } else {
                            stringResource(R.string.source_disabled)
                        },
                        style = AppType.title.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (sub.enabled) {
                            stringResource(R.string.detail_rules_matching, ruleCount)
                        } else {
                            stringResource(R.string.detail_enable_to_match)
                        },
                        style = AppType.caption,
                        color = Color.White.copy(alpha = 0.66f),
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SmallInfoCard(
                    label = stringResource(R.string.detail_version_label),
                    value = version?.let { "v$it" } ?: "—",
                    modifier = Modifier.weight(1f),
                )
                SmallInfoCard(
                    label = stringResource(R.string.detail_source_label),
                    value = stringResource(
                        if (official) R.string.detail_official_builtin else R.string.detail_third_party_sub,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (pendingVersion != null) {
            Spacer(Modifier.height(10.dp))
            V3Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onUpdate),
                background = p.tintSoft,
                borderColor = p.tint.copy(alpha = 0.28f),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.detail_pending_update, pendingVersion),
                            style = AppType.row,
                            color = p.ink,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.detail_update_hint),
                            style = AppType.caption,
                            color = p.inkMuted,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.source_update_now),
                        style = AppType.note.copy(fontWeight = FontWeight.SemiBold),
                        color = p.tintText,
                    )
                }
            }
        }

        if (failed) {
            Spacer(Modifier.height(10.dp))
            V3Notice(
                text = stringResource(R.string.detail_last_update_failed, sub.lastError.orEmpty()),
                tone = Tone.Danger,
            )
        }
        if (pkg != null && pkg.warnings.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            V3Notice(text = pkg.warnings.joinToString("\n") { "· $it" }, tone = Tone.Danger)
        }

        // 功能开关
        val switches = pkg?.switches.orEmpty()
        if (switches.isNotEmpty()) {
            Spacer(Modifier.height(AppSpace.l))
            V3SectionLabel(
                title = stringResource(R.string.detail_feature_switches),
                trailing = stringResource(R.string.detail_instant_effect),
            )
            Spacer(Modifier.height(AppSpace.s))
            switches.chunked(2).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    pair.forEach { sw ->
                        val on = switchStates[sw.id] ?: sw.defaultOn
                        SwitchTile(
                            sw = sw,
                            checked = on,
                            onCheckedChange = { on -> onSwitchChange(sw.id, on) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
            }
        }

        // 规则与设备
        Spacer(Modifier.height(AppSpace.m))
        V3SectionLabel(title = stringResource(R.string.detail_rules_devices))
        Spacer(Modifier.height(AppSpace.s))
        V3Card {
            Column(Modifier.fillMaxWidth()) {
                DetailRow(
                    title = stringResource(R.string.detail_current_version),
                    subtitle = if (sub.lastCheckedAt > 0L) {
                        stringResource(
                            R.string.detail_checked_at,
                            relativeTime(sub.lastCheckedAt),
                        )
                    } else {
                        stringResource(R.string.detail_never_checked)
                    },
                    value = version?.let { "v$it" } ?: "—",
                    onClick = null,
                )
                RowDivider()
                DetailRow(
                    title = stringResource(R.string.detail_update_source),
                    subtitle = if (official) {
                        stringResource(R.string.detail_use_builtin_official)
                    } else {
                        prettyUrl(sub.url)
                    },
                    value = stringResource(
                        if (official) R.string.detail_official_builtin else R.string.detail_third_party_short,
                    ),
                    onClick = onEdit,
                )
                RowDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.detail_auto_check),
                            style = AppType.row,
                            color = p.ink,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            stringResource(R.string.detail_auto_check_desc),
                            style = AppType.caption,
                            color = p.inkMuted,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    ClickableToggle(checked = sub.autoUpdate, onCheckedChange = onAutoUpdateChange)
                }
                RowDivider()
                DetailRow(
                    title = stringResource(R.string.detail_package_signature),
                    subtitle = pkg?.packageName
                        ?: stringResource(R.string.detail_no_pkg_info),
                    value = if (advanced) {
                        stringResource(R.string.common_collapse)
                    } else {
                        stringResource(R.string.common_expand)
                    },
                    showChevron = false,
                    onClick = { advanced = !advanced },
                )
                if (advanced) {
                    RowDivider()
                    DetailRow(
                        title = stringResource(R.string.detail_min_app_version),
                        value = pkg?.minAppVersion
                            ?: sub.minAppVersion
                            ?: stringResource(R.string.detail_not_limited),
                        onClick = null,
                    )
                    // 信任状态三态：已验证官方 / 未签名第三方 / 验证失败。
                    // 任何第三方源都不能靠一个 signature 字段或缺失的规则包显示绿色「官方签名」（Kimi优化方案 §3.1）。
                    val trust = com.skipflow.app.rules.resolveDisplayedTrust(pkg?.trust)
                    RowDivider()
                    DetailRow(
                        title = stringResource(R.string.detail_source_signature),
                        value = when (trust) {
                            RuleTrust.VERIFIED_OFFICIAL -> stringResource(R.string.detail_official_signature)
                            RuleTrust.INVALID -> stringResource(R.string.detail_signature_invalid)
                            else -> stringResource(R.string.detail_signature_unverified)
                        },
                        valueColor = when (trust) {
                            RuleTrust.VERIFIED_OFFICIAL -> p.success
                            RuleTrust.INVALID -> p.danger
                            else -> p.inkSoft
                        },
                        onClick = null,
                    )
                }
                RowDivider()
                DetailRow(
                    title = stringResource(R.string.detail_view_edit_rules),
                    subtitle = stringResource(R.string.detail_view_edit_rules_desc),
                    onClick = onViewRules,
                )
            }
            Spacer(Modifier.height(0.dp))
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AppShape.tileSmall)
                .background(p.sunken)
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                tint = p.inkMuted,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.detail_privacy_note),
                style = AppType.caption,
                color = p.inkMuted,
            )
        }

        Spacer(Modifier.height(AppSpace.l))
        PrimaryButton(
            text = if (checking) {
                stringResource(R.string.detail_checking)
            } else {
                stringResource(R.string.detail_check_updates)
            },
            enabled = !checking,
            onClick = onCheckNow,
        )

        Spacer(Modifier.height(AppSpace.s))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AppShape.button)
                .clickable(role = Role.Button) { confirmRemove = true }
                .padding(vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.detail_remove_source),
                style = AppType.note.copy(fontWeight = FontWeight.SemiBold),
                color = p.danger,
            )
        }
        Spacer(Modifier.height(2.dp))
        V3Footnote(stringResource(R.string.detail_footnote))
    }

    ConfirmDialog(
        visible = confirmRemove,
        title = stringResource(R.string.detail_remove_title, sub.name),
        message = stringResource(R.string.detail_remove_message),
        confirmLabel = stringResource(R.string.detail_remove_confirm),
        destructive = true,
        onConfirm = {
            confirmRemove = false
            onRemove()
        },
        onDismiss = { confirmRemove = false },
    )

    ConfirmDialog(
        visible = confirmGrant,
        title = stringResource(R.string.detail_target_grant_title),
        message = stringResource(
            R.string.detail_target_grant_desc,
            targetPackage ?: "",
        ),
        confirmLabel = stringResource(R.string.detail_target_grant_action),
        onConfirm = {
            confirmGrant = false
            onGrantTarget?.invoke()
        },
        onDismiss = { confirmGrant = false },
    )
}

@Composable
private fun SmallInfoCard(label: String, value: String, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    V3Card(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(label, style = AppType.caption, color = p.inkMuted)
            Spacer(Modifier.height(4.dp))
            Text(
                text = value,
                style = AppType.note.copy(fontWeight = FontWeight.SemiBold),
                color = p.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SwitchTile(
    sw: RuleSwitch,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val icon = when {
        sw.id.contains("next", ignoreCase = true) ||
            sw.label.contains("续播", ignoreCase = true) ||
            sw.label.contains("下一集", ignoreCase = true) -> Icons.Filled.SkipNext
        sw.id.contains("ad", ignoreCase = true) ||
            sw.label.contains("广告", ignoreCase = true) -> Icons.Filled.FastForward
        else -> Icons.Outlined.Sync
    }
    V3Card(
        modifier = modifier.heightIn(min = 116.dp),
        background = if (checked) p.tintSoft else p.card,
        borderColor = if (checked) p.tint.copy(alpha = 0.35f) else p.hairline,
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(AppShape.tileSmall)
                        .background(if (checked) p.tint else p.sunken),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (checked) p.onTint else p.inkMuted,
                        modifier = Modifier.size(17.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                ClickableToggle(checked = checked, onCheckedChange = onCheckedChange)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = sw.label,
                style = AppType.row,
                color = p.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = sw.description.ifBlank {
                    if (checked) {
                        stringResource(R.string.common_enabled)
                    } else {
                        stringResource(R.string.detail_switch_off)
                    }
                },
                style = AppType.caption,
                color = if (checked) p.tintText else p.inkMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 详情行：标题 + 可选副标题 + 可选右侧值 + 可选箭头。 */
@Composable
private fun DetailRow(
    title: String,
    subtitle: String? = null,
    value: String? = null,
    valueColor: Color? = null,
    showChevron: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = AppType.row, color = p.ink)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = AppType.caption,
                    color = p.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (value != null) {
            Spacer(Modifier.width(10.dp))
            Text(
                text = value,
                style = AppType.note.copy(fontWeight = FontWeight.Medium),
                color = valueColor ?: p.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onClick != null && showChevron) {
            Spacer(Modifier.width(4.dp))
            Chevron(color = p.inkMuted, size = 10.dp)
        }
    }
}

@Composable
private fun RowDivider() {
    val p = LocalPalette.current
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(1.dp)
            .background(p.hairline.copy(alpha = 0.7f)),
    )
}

/** 长 URL 压成「仓库 / 路径」的形式，详情页不用横向滚动。 */
private fun prettyUrl(url: String): String = url
    .removePrefix("https://")
    .removePrefix("http://")
    .replace("cdn.jsdelivr.net/gh/", "")
    .replace("raw.githubusercontent.com/", "")
