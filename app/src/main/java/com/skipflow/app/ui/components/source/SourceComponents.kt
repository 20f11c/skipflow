package com.skipflow.app.ui.components.source

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skipflow.app.R
import com.skipflow.app.rules.RulePackage
import com.skipflow.app.rules.RuleSubscription
import com.skipflow.app.ui.kit.ClickableToggle
import com.skipflow.app.ui.kit.Dot
import com.skipflow.app.ui.kit.SourceIcon
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import com.skipflow.app.util.relativeTime

/**
 * 规则来源的跨页面业务组件与元信息格式化。
 * 订阅页、全部来源管理页共用同一套来源状态判定与行样式。
 */
internal fun isOfficialSource(sub: RuleSubscription): Boolean =
    sub.url.contains("20f11c/skipflow")

internal fun isSourceFailed(sub: RuleSubscription): Boolean =
    sub.enabled && sub.lastError != null

internal fun sourceVersion(sub: RuleSubscription, pkg: RulePackage?): String? =
    sub.version ?: pkg?.version

internal fun sourceRuleCount(sub: RuleSubscription, pkg: RulePackage?): Int =
    pkg?.rules?.size ?: sub.ruleCount

internal fun sourceWarningCount(pkg: RulePackage?): Int = pkg?.warnings?.size ?: 0

internal fun sourceMetaLong(ctx: Context, sub: RuleSubscription, pkg: RulePackage?): String {
    val version = sourceVersion(sub, pkg)
    val rules = sourceRuleCount(sub, pkg)
    return buildString {
        if (version != null) {
            append("v").append(version)
        } else {
            append(ctx.getString(R.string.subscribe_no_rules_loaded))
        }
        if (rules > 0) append(ctx.getString(R.string.source_meta_rules_suffix, rules))
        append(" · ")
        if (sub.lastCheckedAt > 0L) {
            append(ctx.getString(R.string.source_meta_updated, relativeTime(sub.lastCheckedAt)))
        } else {
            append(ctx.getString(R.string.source_meta_never_updated))
        }
    }
}

internal fun sourceMetaShort(ctx: Context, sub: RuleSubscription, pkg: RulePackage?): String {
    val version = sourceVersion(sub, pkg)
    val rules = sourceRuleCount(sub, pkg)
    val warnings = sourceWarningCount(pkg)
    return listOfNotNull(
        if (warnings > 0) ctx.getString(R.string.source_rule_warnings_short, warnings) else null,
        version?.let { "v$it" },
        if (rules > 0) ctx.getString(R.string.source_meta_rules_short, rules) else null,
        if (sub.lastCheckedAt > 0L) relativeTime(sub.lastCheckedAt) else null,
    ).joinToString(" · ").ifEmpty { ctx.getString(R.string.source_meta_fallback) }
}

@Composable
internal fun CompactSourceRow(
    sub: RuleSubscription,
    pkg: RulePackage?,
    pendingVersion: String?,
    onOpen: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onRetry: () -> Unit,
    onUpdate: () -> Unit,
) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val failed = isSourceFailed(sub)
    val warningCount = sourceWarningCount(pkg)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SourceIcon(sub = sub, size = 40.dp)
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
                        warningCount > 0 -> p.warn
                        else -> p.success
                    },
                    size = 5.dp,
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = sourceMetaShort(ctx, sub, pkg),
                    style = AppType.caption,
                    color = p.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (failed) {
            Spacer(Modifier.width(4.dp))
            Text(
                text = stringResource(R.string.source_retry),
                style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                color = p.danger,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(role = Role.Button, onClick = onRetry)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
            )
        } else if (pendingVersion != null) {
            Spacer(Modifier.width(4.dp))
            Text(
                text = stringResource(R.string.source_update),
                style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
                color = p.tintText,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(role = Role.Button, onClick = onUpdate)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
            )
        }
        Spacer(Modifier.width(4.dp))
        ClickableToggle(checked = sub.enabled, onCheckedChange = onToggle)
    }
}
