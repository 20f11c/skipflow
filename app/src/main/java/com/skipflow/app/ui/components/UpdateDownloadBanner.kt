package com.skipflow.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.skipflow.app.R
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import com.skipflow.app.updater.Updater

/**
 * 更新下载进度浮层：浮在底栏上方，下载中/完成/失败时显示。
 *
 * 用 LinearProgressIndicator 而不是自绘：Material3 组件自带 indeterminate 动画，
 * 服务器没返回 Content-Length 时（total < 0）自动走转圈模式，不用自己写动画。
 */
@Composable
internal fun UpdateDownloadBanner(
    state: Updater.DownloadResult?,
    onCancel: () -> Unit,
    onDismiss: () -> Unit = onCancel,
    modifier: Modifier = Modifier,
) {
    if (state == null) return
    val p = LocalPalette.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AppSpace.l),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(p.card)
                .padding(AppSpace.l),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = when (state) {
                        is Updater.DownloadResult.Progress ->
                            stringResource(R.string.update_dl_progress)
                        is Updater.DownloadResult.Done ->
                            stringResource(R.string.update_dl_done)
                        is Updater.DownloadResult.Failed ->
                            stringResource(R.string.update_dl_failed)
                        is Updater.DownloadResult.Cancelled ->
                            stringResource(R.string.common_cancel)
                    },
                    style = AppType.heading,
                    color = p.ink,
                    modifier = Modifier.weight(1f),
                )
                if (state is Updater.DownloadResult.Progress || state is Updater.DownloadResult.Failed) {
                    val isProgress = state is Updater.DownloadResult.Progress
                    Text(
                        text = stringResource(
                            if (isProgress) R.string.common_cancel else R.string.common_close,
                        ),
                        style = AppType.note,
                        color = p.inkSoft,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { if (isProgress) onCancel() else onDismiss() }
                            .padding(horizontal = AppSpace.s, vertical = AppSpace.xs),
                    )
                }
            }
            Spacer(Modifier.height(AppSpace.s))
            when (state) {
                is Updater.DownloadResult.Progress -> {
                    val pct = if (state.total > 0) {
                        (state.downloaded * 100 / state.total).toInt().coerceIn(0, 100)
                    } else -1
                    if (pct >= 0) {
                        LinearProgressIndicator(
                            progress = { pct / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(AppSpace.xs))
                        Text(
                            text = "$pct% · ${state.downloaded / 1024} KB" +
                                if (state.total > 0) " / ${state.total / 1024} KB" else "",
                            style = AppType.note,
                            color = p.inkSoft,
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(AppSpace.xs))
                        Text(
                            text = stringResource(
                                R.string.update_dl_downloaded,
                                state.downloaded / 1024,
                            ),
                            style = AppType.note,
                            color = p.inkSoft,
                        )
                    }
                }
                is Updater.DownloadResult.Done -> {
                    LinearProgressIndicator(
                        progress = { 1f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                is Updater.DownloadResult.Failed -> {
                    Text(text = state.reason, style = AppType.note, color = p.danger)
                }
                is Updater.DownloadResult.Cancelled -> Unit
            }
        }
    }
}
