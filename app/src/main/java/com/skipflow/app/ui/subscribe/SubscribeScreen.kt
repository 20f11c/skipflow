package com.skipflow.app.ui.subscribe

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
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skipflow.app.R
import com.skipflow.app.rules.RulePackage
import com.skipflow.app.rules.RuleSubscription
import com.skipflow.app.ui.components.source.CompactSourceRow
import com.skipflow.app.ui.components.source.isOfficialSource
import com.skipflow.app.ui.kit.CircleIconButton
import com.skipflow.app.ui.kit.Dot
import com.skipflow.app.ui.kit.PrimaryButton
import com.skipflow.app.ui.kit.Tone
import com.skipflow.app.ui.kit.V3Card
import com.skipflow.app.ui.kit.V3Container
import com.skipflow.app.ui.kit.V3Footnote
import com.skipflow.app.ui.kit.V3Notice
import com.skipflow.app.ui.kit.V3SectionLabel
import com.skipflow.app.ui.theme.AppShape
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import com.skipflow.app.util.relativeTime

/**
 * 订阅页（Bento Console）。
 *
 * 规模策略：≤4 双列磁贴 / 5–8 紧凑列表 / >8 只展示生效来源 + 独立管理页。
 * 主卡片只服务「今天最关心的那一条规则源」，其余来源退到磁贴或列表。
 */
@Composable
fun SubscribeScreen(
    subscriptions: List<RuleSubscription>,
    checking: Boolean,
    pendingUpdates: Map<String, String>,
    lastCheckedText: String,
    onRefreshAll: () -> Unit,
    onAdd: () -> Unit,
    onRestoreOfficial: () -> Unit,
    onToggle: (RuleSubscription, Boolean) -> Unit,
    onOpen: (RuleSubscription) -> Unit,
    onRetry: (RuleSubscription) -> Unit,
    onUpdate: (RuleSubscription) -> Unit,
    packages: Map<String, RulePackage?> = emptyMap(),
    switchStates: Map<String, Map<String, Boolean>> = emptyMap(),
    onSwitchChange: (RuleSubscription, String, Boolean) -> Unit = { _, _, _ -> },
    bottomInset: Dp,
    pinnedId: String? = null,
    onOpenManager: () -> Unit = {},
) {
    val p = LocalPalette.current
    val enabledCount = subscriptions.count { it.enabled }
    val total = subscriptions.size
    val warningsTotal = subscriptions.sumOf { packages[it.id]?.warnings?.size ?: 0 }

    if (subscriptions.isEmpty()) {
        V3Container(bottomInset = bottomInset) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.subscribe_title), style = AppType.display, color = p.ink)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        stringResource(R.string.subscribe_count, 0, 0),
                        style = AppType.note,
                        color = p.inkSoft,
                    )
                }
                CircleIconButton(
                    icon = Icons.Filled.Add,
                    label = stringResource(R.string.subscribe_add),
                    onClick = onAdd,
                )
            }
            Spacer(Modifier.height(16.dp))
            V3Card(shape = AppShape.hero) {
                Column(Modifier.padding(20.dp)) {
                    Text(stringResource(R.string.subscribe_empty_title), style = AppType.heading, color = p.ink)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.subscribe_empty_desc),
                        style = AppType.note,
                        color = p.inkSoft,
                    )
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton(text = stringResource(R.string.subscribe_restore_official), onClick = onRestoreOfficial)
                }
            }
            V3Footnote(stringResource(R.string.subscribe_footnote))
        }
        return
    }

    val featured = subscriptions.firstOrNull { it.id == pinnedId }
        ?: subscriptions.firstOrNull { it.enabled }
        ?: subscriptions.first()
    val others = subscriptions.filterNot { it.id == featured.id }
    val checkedAt = subscriptions.maxOfOrNull { it.lastCheckedAt } ?: 0L

    V3Container(bottomInset = bottomInset) {
        // 页头
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.subscribe_title), style = AppType.display, color = p.ink)
                Spacer(Modifier.height(2.dp))
                Text(
                    stringResource(R.string.subscribe_count, total, enabledCount),
                    style = AppType.note,
                    color = p.inkSoft,
                )
            }
            if (total > 8) {
                CircleIconButton(
                    icon = Icons.Outlined.Search,
                    label = stringResource(R.string.subscribe_search_manage),
                    onClick = onOpenManager,
                )
                Spacer(Modifier.width(8.dp))
            }
            CircleIconButton(
                icon = Icons.Filled.Add,
                label = stringResource(R.string.subscribe_add),
                onClick = onAdd,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Dot(color = if (checking) p.tint else p.success, size = 6.dp)
            Spacer(Modifier.width(7.dp))
            Text(
                text = if (checking) {
                    stringResource(R.string.subscribe_checking)
                } else {
                    stringResource(R.string.subscribe_last_checked, lastCheckedText)
                },
                style = AppType.caption,
                color = p.inkMuted,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            val canCheck = !checking && total > 0
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(enabled = canCheck, role = Role.Button, onClick = onRefreshAll)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Sync,
                    contentDescription = null,
                    tint = if (canCheck) p.tintText else p.inkMuted,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (checking) {
                        stringResource(R.string.subscribe_checking_short)
                    } else {
                        stringResource(R.string.subscribe_check_all)
                    },
                    style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = if (canCheck) p.tintText else p.inkMuted,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        if (warningsTotal > 0) {
            V3Notice(
                text = stringResource(R.string.subscribe_rule_warnings_notice, warningsTotal),
                tone = Tone.Danger,
            )
            Spacer(Modifier.height(12.dp))
        }

        // 置顶 / 第一个生效来源
        FeaturedSourceCard(
            sub = featured,
            pkg = packages[featured.id],
            switchStates = switchStates[featured.id].orEmpty(),
            pendingVersion = pendingUpdates[featured.id],
            onOpen = { onOpen(featured) },
            onToggle = { onToggle(featured, it) },
            onRetry = { onRetry(featured) },
            onUpdate = { onUpdate(featured) },
        )

        // 其余来源
        if (others.isNotEmpty()) {
            when {
                total <= 4 -> {
                    val otherOfficial = others.filter { isOfficialSource(it) }
                    val thirdParty = others.filterNot { isOfficialSource(it) }
                    listOf(
                        stringResource(R.string.source_official) to otherOfficial,
                        stringResource(R.string.subscribe_others) to thirdParty,
                    ).filter { (_, items) -> items.isNotEmpty() }.forEach { (sectionTitle, items) ->
                        V3SectionLabel(
                            title = sectionTitle,
                            trailing = stringResource(R.string.subscribe_sources_count, items.size),
                        )
                        items.chunked(2).forEachIndexed { rowIndex, pair ->
                            if (rowIndex > 0) Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (pair.size == 2) {
                                    pair.forEach { sub ->
                                        SmallSourceTile(
                                            sub = sub,
                                            pkg = packages[sub.id],
                                            states = switchStates[sub.id].orEmpty(),
                                            pendingVersion = pendingUpdates[sub.id],
                                            onOpen = { onOpen(sub) },
                                            onToggle = { onToggle(sub, it) },
                                            onUpdate = { onUpdate(sub) },
                                            modifier = Modifier.weight(1f).heightIn(min = 158.dp),
                                        )
                                    }
                                } else {
                                    // 奇数个时最后一个铺满整行，用常驻行样式，避免右侧留半截空位。
                                    val sub = pair.first()
                                    V3Card(modifier = Modifier.fillMaxWidth().heightIn(min = 84.dp)) {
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
                total <= 8 -> MediumSourceList(
                    others = others,
                    packages = packages,
                    switchStates = switchStates,
                    pendingUpdates = pendingUpdates,
                    onOpen = onOpen,
                    onToggle = onToggle,
                    onRetry = onRetry,
                    onUpdate = onUpdate,
                )
                else -> LargeOverviewList(
                    others = others,
                    packages = packages,
                    switchStates = switchStates,
                    pendingUpdates = pendingUpdates,
                    onOpen = onOpen,
                    onToggle = onToggle,
                    onRetry = onRetry,
                    onUpdate = onUpdate,
                    total = total,
                    onOpenManager = onOpenManager,
                )
            }
        }

        // 更新记录（添加入口统一保留在右上角 +，避免与页中虚线按钮重复）
        val records = subscriptions
            .filter { it.lastCheckedAt > 0L }
            .sortedByDescending { it.lastCheckedAt }
            .take(2)
        V3SectionLabel(
            title = stringResource(R.string.subscribe_update_records),
            trailing = stringResource(R.string.subscribe_all),
            trailingTint = true,
            onClick = onOpenManager,
        )
        if (records.isEmpty()) {
            Text(
                text = stringResource(R.string.subscribe_no_records),
                style = AppType.caption,
                color = p.inkMuted,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        } else {
            Column(Modifier.fillMaxWidth()) {
                records.forEach { sub ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Dot(
                            color = when {
                                !sub.enabled -> p.track
                                sub.lastError != null -> p.danger
                                else -> p.success
                            },
                            size = 6.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = sub.name,
                            style = AppType.note.copy(fontWeight = FontWeight.SemiBold),
                            color = p.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = sub.version?.let { "v$it" }
                                ?: stringResource(R.string.subscribe_no_rules_loaded),
                            style = AppType.caption,
                            color = p.inkMuted,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = relativeTime(sub.lastCheckedAt),
                            style = AppType.caption,
                            color = p.inkMuted,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        V3Footnote(stringResource(R.string.subscribe_footnote))
    }
}
