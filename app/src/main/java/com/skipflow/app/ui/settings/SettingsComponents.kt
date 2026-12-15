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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skipflow.app.R
import com.skipflow.app.ui.openUrl
import com.skipflow.app.ui.kit.Chevron
import com.skipflow.app.ui.theme.AppShape
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import com.skipflow.app.util.relativeTime

@Composable
internal fun ThemeSegment(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) p.ink else Color.Transparent)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) p.canvas else p.inkMuted,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = AppType.caption.copy(fontWeight = FontWeight.SemiBold),
            color = if (selected) p.canvas else p.inkSoft,
            maxLines = 1,
        )
    }
}

@Composable
internal fun BentoActionTile(
    title: String,
    big: String,
    caption: String,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    val contentColor = if (highlighted) Color.White else p.ink
    val subColor = if (highlighted) Color.White.copy(alpha = 0.78f) else p.inkMuted
    Column(
        modifier = modifier
            .heightIn(min = 130.dp)
            .clip(AppShape.tile)
            .background(if (highlighted) p.tint else p.card)
            .border(1.dp, if (highlighted) p.tint else p.hairline, AppShape.tile)
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = AppType.caption, color = subColor)
            Spacer(Modifier.weight(1f))
            if (onClick != null) {
                Chevron(color = subColor, size = 9.dp)
            }
        }
        Spacer(Modifier.weight(1f))
        Text(
            text = big,
            style = AppType.title,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = caption,
            style = AppType.caption,
            color = subColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun SettingsRow(
    title: String,
    subtitle: String? = null,
    value: String? = null,
    onClick: (() -> Unit)? = null,
    danger: Boolean = false,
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
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = AppType.row,
                color = if (danger) p.danger else p.ink,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = AppType.caption, color = p.inkMuted)
            }
        }
        if (value != null) {
            Spacer(Modifier.width(10.dp))
            Text(
                value,
                style = AppType.note.copy(fontWeight = FontWeight.Medium),
                color = if (value == "Star") p.tintText else p.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onClick != null) {
            Spacer(Modifier.width(4.dp))
            Chevron(color = p.inkMuted, size = 9.dp)
        }
    }
}

@Composable
internal fun SettingsDivider() {
    val p = LocalPalette.current
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .height(1.dp)
            .background(p.hairline.copy(alpha = 0.7f)),
    )
}

@Composable
internal fun AdaptedAppRow(app: AdaptedApp) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !app.homepage.isNullOrBlank()) {
                val url = app.homepage ?: return@clickable
                openUrl(ctx, url)
            }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(app.label, style = AppType.row, color = p.ink)
            Spacer(Modifier.height(2.dp))
            Text(
                text = stringResource(
                    R.string.settings_rules_updated_at,
                    relativeTime(app.updatedAt),
                ),
                style = AppType.caption,
                color = p.inkMuted,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = app.homepage
                ?.removePrefix("https://")
                ?.removePrefix("http://")
                ?: "—",
            style = AppType.caption,
            color = if (app.homepage.isNullOrBlank()) p.inkMuted else p.tintText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
