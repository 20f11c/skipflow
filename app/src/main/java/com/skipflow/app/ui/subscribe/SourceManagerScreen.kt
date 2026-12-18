package com.skipflow.app.ui.subscribe

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skipflow.app.R
import com.skipflow.app.rules.RulePackage
import com.skipflow.app.rules.RuleSubscription
import com.skipflow.app.ui.components.source.isSourceFailed
import com.skipflow.app.ui.components.source.sourceMetaShort
import com.skipflow.app.ui.kit.Chevron
import com.skipflow.app.ui.kit.CircleIconButton
import com.skipflow.app.ui.kit.ClickableToggle
import com.skipflow.app.ui.kit.CompactButton
import com.skipflow.app.ui.kit.Dot
import com.skipflow.app.ui.kit.Field
import com.skipflow.app.ui.kit.SourceIcon
import com.skipflow.app.ui.kit.V3Card
import com.skipflow.app.ui.kit.V3Container
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette

private enum class SourceFilter(val labelRes: Int) {
    ALL(R.string.subscribe_all),
    ENABLED(R.string.mgr_filter_enabled),
    DISABLED(R.string.source_disabled),
}

/**
 * 全部来源管理页：搜索 / 状态筛选 / 批量启用停用检查。
 * 只在来源超过 8 个时从订阅页顶部入口进入，但任何规模都可从「管理」进入。
 */
@Composable
fun SourceManagerScreen(
    subscriptions: List<RuleSubscription>,
    packages: Map<String, RulePackage?>,
    checking: Boolean,
    pendingUpdates: Map<String, String>,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onToggle: (RuleSubscription, Boolean) -> Unit,
    onOpen: (RuleSubscription) -> Unit,
    onRetry: (RuleSubscription) -> Unit,
    onUpdate: (RuleSubscription) -> Unit,
    onBulkToggle: (Set<String>, Boolean) -> Unit,
    onBulkCheck: (Set<String>) -> Unit,
    bottomInset: Dp,
) {
    val p = LocalPalette.current
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(SourceFilter.ALL) }
    var selectMode by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    val total = subscriptions.size
    val enabled = subscriptions.count { it.enabled }

    fun exitSelect() {
        selectMode = false
        selected = emptySet()
    }

    val filtered = remember(subscriptions, packages, query, filter) {
        val q = query.trim()
        subscriptions
            .filter { sub ->
                when (filter) {
                    SourceFilter.ALL -> true
                    SourceFilter.ENABLED -> sub.enabled
                    SourceFilter.DISABLED -> !sub.enabled
                }
            }
            .filter { sub ->
                q.isEmpty() ||
                    sub.name.contains(q, ignoreCase = true) ||
                    sub.id.contains(q, ignoreCase = true) ||
                    sub.url.contains(q, ignoreCase = true) ||
                    packages[sub.id]?.packageName?.contains(q, ignoreCase = true) == true
            }
            .sortedWith(compareByDescending<RuleSubscription> { it.enabled }.thenBy { it.name })
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvas)
            .statusBarsPadding(),
    ) {
        // 顶栏
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircleIconButton(
                icon = Icons.Outlined.ArrowBack,
                label = stringResource(R.string.common_back),
                onClick = {
                    if (selectMode) exitSelect() else onBack()
                },
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.mgr_title), style = AppType.title, color = p.ink)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.mgr_summary, total, enabled),
                    style = AppType.caption,
                    color = p.inkMuted,
                )
            }
            CircleIconButton(
                icon = Icons.Filled.Add,
                label = stringResource(R.string.subscribe_add),
                onClick = onAdd,
            )
            Spacer(Modifier.width(8.dp))
            CompactButton(
                text = if (selectMode) {
                    stringResource(R.string.common_done)
                } else {
                    stringResource(R.string.mgr_multi_select)
                },
                onClick = {
                    if (selectMode) exitSelect() else selectMode = true
                },
            )
        }

        // 搜索框
        Box(Modifier.padding(horizontal = 20.dp)) {
            Field(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(R.string.mgr_search_placeholder),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(10.dp))

        // 筛选 chips
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SourceFilter.entries.forEach { option ->
                val active = filter == option
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (active) p.tint else p.card)
                        .border(
                            1.dp,
                            if (active) p.tint else p.hairline.copy(alpha = 0.85f),
                            RoundedCornerShape(50),
                        )
                        .clickable(role = Role.Tab) { filter = option }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(option.labelRes),
                        style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = if (active) p.onTint else p.inkSoft,
                    )
                }
            }
        }

        if (selectMode) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (selected.isEmpty()) {
                        stringResource(R.string.mgr_select_hint)
                    } else {
                        stringResource(R.string.mgr_selected_count, selected.size)
                    },
                    style = AppType.caption,
                    color = p.inkMuted,
                    modifier = Modifier.weight(1f),
                )
                CompactButton(
                    text = stringResource(R.string.mgr_action_enable),
                    enabled = selected.isNotEmpty(),
                    onClick = {
                        onBulkToggle(selected, true)
                        selected = emptySet()
                    },
                )
                Spacer(Modifier.width(6.dp))
                CompactButton(
                    text = stringResource(R.string.mgr_action_disable),
                    enabled = selected.isNotEmpty(),
                    onClick = {
                        onBulkToggle(selected, false)
                        selected = emptySet()
                    },
                )
                Spacer(Modifier.width(6.dp))
                CompactButton(
                    text = if (checking) {
                        stringResource(R.string.common_checking)
                    } else {
                        stringResource(R.string.common_check)
                    },
                    enabled = selected.isNotEmpty() && !checking,
                    onClick = { onBulkCheck(selected) },
                )
            }
        }

        Spacer(Modifier.height(6.dp))
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 4.dp,
                bottom = bottomInset + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (filtered.isEmpty()) {
                item {
                    V3Card {
                        Column(Modifier.padding(20.dp)) {
                            Text(
                                text = if (total == 0) {
                                    stringResource(R.string.mgr_empty_no_sources)
                                } else {
                                    stringResource(R.string.mgr_empty_no_match)
                                },
                                style = AppType.row,
                                color = p.ink,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = if (total == 0) {
                                    stringResource(R.string.mgr_empty_no_sources_desc)
                                } else {
                                    stringResource(R.string.mgr_empty_no_match_desc)
                                },
                                style = AppType.note,
                                color = p.inkSoft,
                            )
                        }
                    }
                }
            } else {
                items(filtered, key = { it.id }) { sub ->
                    ManagerSourceRow(
                        sub = sub,
                        pkg = packages[sub.id],
                        pendingVersion = pendingUpdates[sub.id],
                        selectMode = selectMode,
                        selected = sub.id in selected,
                        onToggleSelect = {
                            selected = if (sub.id in selected) selected - sub.id else selected + sub.id
                        },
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

@Composable
private fun ManagerSourceRow(
    sub: RuleSubscription,
    pkg: RulePackage?,
    pendingVersion: String?,
    selectMode: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit,
    onOpen: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onRetry: () -> Unit,
    onUpdate: () -> Unit,
) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val failed = isSourceFailed(sub)
    val meta = buildString {
        if (!sub.enabled) append(stringResource(R.string.source_disabled)).append(" · ")
        append(sourceMetaShort(ctx, sub, pkg))
    }
    V3Card(
        modifier = Modifier.heightIn(min = 76.dp),
        background = if (selected && selectMode) p.tintSoft else p.card,
        borderColor = if (selected && selectMode) p.tint.copy(alpha = 0.45f) else null,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    role = if (selectMode) Role.Checkbox else Role.Button,
                ) {
                    if (selectMode) onToggleSelect() else onOpen()
                }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectMode) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (selected) p.tint else p.sunken)
                        .border(
                            1.dp,
                            if (selected) p.tint else p.hairline,
                            CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = stringResource(R.string.mgr_selected_cd),
                            tint = p.onTint,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
            }
            SourceIcon(sub = sub, size = 42.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = sub.name,
                    style = AppType.row,
                    color = if (sub.enabled) p.ink else p.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(
                        color = when {
                            !sub.enabled -> p.track
                            failed -> p.danger
                            else -> p.success
                        },
                        size = 5.dp,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = meta,
                        style = AppType.caption,
                        color = if (failed) p.danger else p.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!selectMode && failed) {
                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable(role = Role.Button, onClick = onRetry)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.common_retry),
                            style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = p.danger,
                        )
                        Spacer(Modifier.width(2.dp))
                        Chevron(color = p.danger, size = 9.dp)
                    }
                } else if (!selectMode && pendingVersion != null) {
                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable(role = Role.Button, onClick = onUpdate)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.source_update_to, pendingVersion),
                            style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = p.tintText,
                        )
                        Spacer(Modifier.width(2.dp))
                        Chevron(color = p.tintText, size = 9.dp)
                    }
                }
            }
            if (!selectMode) {
                Spacer(Modifier.width(8.dp))
                ClickableToggle(checked = sub.enabled, onCheckedChange = onToggle)
            }
        }
    }
}
