package com.skipflow.app.ui.subscribe

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skipflow.app.R
import com.skipflow.app.rules.RulePackage
import com.skipflow.app.rules.RuleSubscription
import com.skipflow.app.ui.components.source.CompactSourceRow
import com.skipflow.app.ui.components.source.isOfficialSource
import com.skipflow.app.ui.components.source.isSourceFailed
import com.skipflow.app.ui.components.source.sourceMetaLong
import com.skipflow.app.ui.components.source.sourceMetaShort
import com.skipflow.app.ui.components.source.sourceWarningCount
import com.skipflow.app.ui.kit.Chevron
import com.skipflow.app.ui.kit.ClickableToggle
import com.skipflow.app.ui.kit.Divider
import com.skipflow.app.ui.kit.Dot
import com.skipflow.app.ui.kit.SourceIcon
import com.skipflow.app.ui.kit.V3Card
import com.skipflow.app.ui.kit.V3SectionLabel
import com.skipflow.app.ui.theme.AppShape
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette

@Composable
internal fun FeaturedSourceCard(
    sub: RuleSubscription,
    pkg: RulePackage?,
    switchStates: Map<String, Boolean>,
    pendingVersion: String?,
    onOpen: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onRetry: () -> Unit,
    onUpdate: () -> Unit,
) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val failed = isSourceFailed(sub)
    val official = isOfficialSource(sub)
    val warningCount = sourceWarningCount(pkg)
    val stateText = when {
        !sub.enabled -> stringResource(R.string.source_disabled)
        failed -> stringResource(R.string.source_update_failed)
        warningCount > 0 -> stringResource(R.string.source_active_with_warnings, warningCount)
        official -> stringResource(R.string.source_active_official)
        else -> stringResource(R.string.source_active_third_party)
    }
    val meta = sourceMetaLong(ctx, sub, pkg)
    val switches = pkg?.switches.orEmpty().take(2)
    val shape = AppShape.hero
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.linearGradient(p.sourceHero.colors),
            )
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SourceIcon(sub = sub, size = 48.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = sub.name,
                    style = AppType.title.copy(fontSize = 20.sp, lineHeight = 25.sp),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(
                        color = when {
                            !sub.enabled -> Color.White.copy(alpha = 0.45f)
                            failed -> Color(0xFFFFB45E)
                            warningCount > 0 -> Color(0xFFFFB45E)
                            else -> p.brandGradientEnd
                        },
                        size = 6.dp,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = stateText,
                        style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White.copy(alpha = 0.9f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            ClickableToggle(checked = sub.enabled, onCheckedChange = onToggle)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = meta,
            style = AppType.caption,
            color = Color.White.copy(alpha = 0.68f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (warningCount > 0) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = pkg?.warnings?.firstOrNull().orEmpty(),
                style = AppType.caption,
                color = Color(0xFFFFB45E),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (failed) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = sub.lastError ?: stringResource(R.string.source_update_failed),
                    style = AppType.caption,
                    color = Color(0xFFFFB45E),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.source_retry),
                    style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(role = Role.Button, onClick = onRetry)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }
        if (pendingVersion != null) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable(role = Role.Button, onClick = onUpdate)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.source_update_available, pendingVersion.orEmpty()),
                    style = AppType.caption.copy(fontWeight = FontWeight.Medium),
                    color = Color.White,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.source_update_now),
                    style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                switches.forEach { sw ->
                    val on = switchStates[sw.id] ?: sw.defaultOn
                    Row(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.10f))
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Dot(
                            color = if (on) p.brandGradientEnd else Color.White.copy(alpha = 0.35f),
                            size = 5.dp,
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = sw.label,
                            style = AppType.caption.copy(fontWeight = FontWeight.Medium),
                            color = Color.White.copy(alpha = if (on) 0.92f else 0.55f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(role = Role.Button, onClick = onOpen)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.source_details),
                    style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                )
                Spacer(Modifier.width(3.dp))
                Chevron(color = Color.White.copy(alpha = 0.8f), size = 10.dp)
            }
        }
    }
}

@Composable
internal fun SmallSourceTile(
    sub: RuleSubscription,
    pkg: RulePackage?,
    states: Map<String, Boolean>,
    pendingVersion: String?,
    onOpen: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onUpdate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val shape = AppShape.tile
    val official = isOfficialSource(sub)
    val failed = isSourceFailed(sub)
    val warningCount = sourceWarningCount(pkg)
    val chipText: String
    val chipFg: Color
    val chipBg: Color
    when {
        !sub.enabled -> {
            chipText = stringResource(R.string.source_disabled)
            chipFg = p.inkMuted
            chipBg = p.sunken
        }
        failed -> {
            chipText = stringResource(R.string.source_update_failed)
            chipFg = p.danger
            chipBg = p.dangerSoft
        }
        warningCount > 0 -> {
            chipText = stringResource(R.string.source_rule_warnings, warningCount)
            chipFg = p.warn
            chipBg = p.warnSoft
        }
        pendingVersion != null -> {
            chipText = stringResource(R.string.source_update_to, pendingVersion.orEmpty())
            chipFg = p.tintText
            chipBg = p.tintSoft
        }
        else -> {
            if (official) {
                // 官方内置源始终显式标为「官方规则」，避免被首个开关文案盖住而像第三方源。
                chipText = stringResource(R.string.source_official)
                chipFg = p.success
                chipBg = p.successSoft
            } else {
                val first = pkg?.switches?.firstOrNull()
                if (first != null) {
                    val on = states[first.id] ?: first.defaultOn
                    chipText = first.label
                    chipFg = if (on) p.tintText else p.inkMuted
                    chipBg = if (on) p.tintSoft else p.sunken
                } else {
                    chipText = stringResource(R.string.source_third_party)
                    chipFg = p.inkSoft
                    chipBg = p.sunken
                }
            }
        }
    }
    Column(
        modifier = modifier
            .clip(shape)
            .background(p.card)
            .border(
                1.dp,
                p.hairline.copy(alpha = if (p.isDark) 0.55f else 0.78f),
                shape,
            )
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            SourceIcon(sub = sub, size = 42.dp)
            Spacer(Modifier.weight(1f))
            ClickableToggle(checked = sub.enabled, onCheckedChange = onToggle)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = sub.name,
            style = AppType.row.copy(fontWeight = FontWeight.SemiBold),
            color = if (sub.enabled) p.ink else p.inkMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = sourceMetaShort(ctx, sub, pkg),
            style = AppType.caption,
            color = p.inkMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.weight(1f))
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(chipBg)
                .then(
                    if (pendingVersion != null && sub.enabled && !failed && warningCount == 0) {
                        Modifier.clickable(role = Role.Button, onClick = onUpdate)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Dot(color = chipFg, size = 5.dp)
            Spacer(Modifier.width(5.dp))
            Text(
                text = chipText,
                style = AppType.caption.copy(fontWeight = FontWeight.Medium),
                color = chipFg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun MediumSourceList(
    others: List<RuleSubscription>,
    packages: Map<String, RulePackage?>,
    switchStates: Map<String, Map<String, Boolean>>,
    pendingUpdates: Map<String, String>,
    onOpen: (RuleSubscription) -> Unit,
    onToggle: (RuleSubscription, Boolean) -> Unit,
    onRetry: (RuleSubscription) -> Unit,
    onUpdate: (RuleSubscription) -> Unit,
) {
    val p = LocalPalette.current
    val active = others.filter { it.enabled }
    val disabled = others.filterNot { it.enabled }
    var disabledOpen by rememberSaveable { mutableStateOf(false) }

    V3SectionLabel(
        title = stringResource(R.string.subscribe_others),
        trailing = stringResource(R.string.subscribe_sources_count, others.size),
    )
    if (active.isNotEmpty()) {
        V3Card {
            Column {
                active.forEachIndexed { index, sub ->
                    if (index > 0) Divider()
                    CompactSourceRow(
                        sub = sub,
                        pkg = packages[sub.id],
                        pendingVersion = pendingUpdates[sub.id],
                        onOpen = { onOpen(sub) },
                        onToggle = { onToggle(sub, it) },
                        onRetry = { onRetry(sub) },
                        onUpdate = { onUpdate(sub) },
                    )
                }
            }
        }
    }
    if (disabled.isNotEmpty()) {
        if (active.isNotEmpty()) Spacer(Modifier.height(10.dp))
        V3Card {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { disabledOpen = !disabledOpen }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Dot(color = p.track, size = 6.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.source_disabled_count, disabled.size),
                        style = AppType.caption.copy(fontWeight = FontWeight.Medium),
                        color = p.inkMuted,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = if (disabledOpen) {
                            stringResource(R.string.common_collapse)
                        } else {
                            stringResource(R.string.common_expand)
                        },
                        style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = p.tintText,
                    )
                }
                if (disabledOpen) {
                    disabled.forEach { sub ->
                        Divider()
                        CompactSourceRow(
                            sub = sub,
                            pkg = packages[sub.id],
                            pendingVersion = pendingUpdates[sub.id],
                            onOpen = { onOpen(sub) },
                            onToggle = { onToggle(sub, it) },
                            onRetry = { onRetry(sub) },
                            onUpdate = { onUpdate(sub) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun LargeOverviewList(
    others: List<RuleSubscription>,
    packages: Map<String, RulePackage?>,
    switchStates: Map<String, Map<String, Boolean>>,
    pendingUpdates: Map<String, String>,
    onOpen: (RuleSubscription) -> Unit,
    onToggle: (RuleSubscription, Boolean) -> Unit,
    onRetry: (RuleSubscription) -> Unit,
    onUpdate: (RuleSubscription) -> Unit,
    total: Int,
    onOpenManager: () -> Unit,
) {
    val active = others.filter { it.enabled }
    V3SectionLabel(
        title = stringResource(R.string.detail_state_active),
        trailing = stringResource(R.string.subscribe_sources_count, active.size + 1),
    )
    if (active.isNotEmpty()) {
        V3Card {
            Column {
                active.take(4).forEachIndexed { index, sub ->
                    if (index > 0) Divider()
                    CompactSourceRow(
                        sub = sub,
                        pkg = packages[sub.id],
                        pendingVersion = pendingUpdates[sub.id],
                        onOpen = { onOpen(sub) },
                        onToggle = { onToggle(sub, it) },
                        onRetry = { onRetry(sub) },
                        onUpdate = { onUpdate(sub) },
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(16.dp))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(LocalPalette.current.card)
            .border(
                1.dp,
                LocalPalette.current.hairline,
                RoundedCornerShape(16.dp),
            )
            .clickable(role = Role.Button, onClick = onOpenManager)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.Tune,
            contentDescription = null,
            tint = LocalPalette.current.tintText,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = stringResource(R.string.source_manage_all, total),
            style = AppType.row.copy(fontWeight = FontWeight.SemiBold),
            color = LocalPalette.current.tintText,
            modifier = Modifier.weight(1f),
        )
        Chevron(color = LocalPalette.current.tintText, size = 11.dp)
    }
}

@Composable
internal fun DashedAddButton(onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clip(shape)
            .background(p.card)
            .drawBehind {
                val stroke = Stroke(
                    width = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(
                        floatArrayOf(7.dp.toPx(), 5.dp.toPx()),
                    ),
                )
                drawRoundRect(
                    color = p.tint.copy(alpha = 0.50f),
                    cornerRadius = CornerRadius(16.dp.toPx()),
                    style = stroke,
                )
            }
            .clickable(role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Add,
            contentDescription = null,
            tint = p.tintText,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = stringResource(R.string.subscribe_add),
            style = AppType.row.copy(fontWeight = FontWeight.SemiBold),
            color = p.tintText,
        )
    }
}
