package com.skipflow.app.ui.subscribe

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.skipflow.app.R
import com.skipflow.app.ui.kit.Field
import com.skipflow.app.ui.kit.PrimaryButton
import com.skipflow.app.ui.kit.SecondaryButton
import com.skipflow.app.ui.kit.Sheet
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette

/**
 * 添加 / 编辑订阅。
 *
 * 刻意不自动弹键盘：一进来就顶起半个屏幕，用户还没看清这页要什么。
 * 输入框的 IME 动作直接提交，省一次点按。
 */
@Composable
fun AddSubscriptionSheet(
    visible: Boolean,
    url: String,
    onUrlChange: (String) -> Unit,
    error: String?,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    isEdit: Boolean = false,
) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val pasteFromClipboard: () -> Unit = {
        val text = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.text?.toString()?.trim()
        if (!text.isNullOrEmpty()) onUrlChange(text)
    }
    Sheet(
        visible = visible,
        title = if (isEdit) {
            stringResource(R.string.add_title_edit)
        } else {
            stringResource(R.string.add_title_add)
        },
        onDismiss = onCancel,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = stringResource(R.string.add_label_url), style = AppType.caption, color = p.inkMuted)
                Spacer(Modifier.weight(1f))
                Text(
                    text = stringResource(R.string.add_paste),
                    style = AppType.caption.copy(fontWeight = FontWeight.Medium),
                    color = p.ink,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = pasteFromClipboard)
                        .padding(horizontal = AppSpace.s, vertical = 2.dp),
                )
            }
            Spacer(Modifier.height(AppSpace.s))
            Field(
                value = url,
                onValueChange = onUrlChange,
                placeholder = "https://example.com/rules.json",
                error = error != null,
                imeAction = ImeAction.Done,
                onDone = onConfirm,
            )
            if (error != null) {
                Spacer(Modifier.height(AppSpace.s))
                Text(text = error, style = AppType.caption, color = p.danger)
            }
            Spacer(Modifier.height(AppSpace.m))
            Text(
                text = stringResource(R.string.add_hint),
                style = AppType.caption,
                color = p.inkSoft,
            )
            Spacer(Modifier.height(AppSpace.xl))
            Row(modifier = Modifier.fillMaxWidth()) {
                SecondaryButton(
                    text = stringResource(R.string.common_cancel),
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(AppSpace.m))
                PrimaryButton(
                    text = if (isEdit) {
                        stringResource(R.string.common_save)
                    } else {
                        stringResource(R.string.common_add)
                    },
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                    enabled = url.isNotBlank(),
                )
            }
        }
    }
}
