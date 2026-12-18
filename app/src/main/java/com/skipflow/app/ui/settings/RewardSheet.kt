package com.skipflow.app.ui.settings

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skipflow.app.R
import com.skipflow.app.ui.kit.PrimaryButton
import com.skipflow.app.ui.kit.SecondaryButton
import com.skipflow.app.ui.kit.Sheet
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import com.skipflow.app.util.Reward

/**
 * 赞赏弹层：展示打包进 App 的微信赞赏码，提供三条路。
 *
 * 不能直接让微信「识别这个二维码」——微信没有开放这样的接口。
 * 所以给：保存相册（微信扫一扫→相册选图）、分享到微信、以及提示说明，
 * 让用户自己完成最后一步，而不是假装一键跳过去。
 */
@Composable
fun RewardSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val p = LocalPalette.current

    Sheet(
        visible = visible,
        title = stringResource(R.string.reward_title),
        onDismiss = onDismiss,
    ) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Image(
                painter = painterResource(R.drawable.wechat_reward),
                contentDescription = stringResource(R.string.reward_qr_cd),
                modifier = Modifier
                    .size(260.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        Toast.makeText(
                            ctx,
                            ctx.getString(R.string.reward_long_press_toast),
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
            )
        }

        Spacer(Modifier.height(AppSpace.m))
        Text(
            text = stringResource(R.string.reward_hint),
            style = AppType.note,
            color = p.inkSoft,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(AppSpace.l))

        Row(modifier = Modifier.fillMaxWidth()) {
            SecondaryButton(
                text = stringResource(R.string.reward_save),
                onClick = {
                    val ok = Reward.saveToGallery(ctx)
                    Toast.makeText(
                        ctx,
                        ctx.getString(
                            if (ok) R.string.reward_saved else R.string.reward_save_failed,
                        ),
                        Toast.LENGTH_LONG,
                    ).show()
                },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(AppSpace.s))
            PrimaryButton(
                text = stringResource(R.string.reward_share),
                onClick = { Reward.share(ctx) },
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(AppSpace.s))
        Text(
            text = if (Reward.isWechatInstalled(ctx)) {
                stringResource(R.string.reward_share_hint)
            } else {
                stringResource(R.string.reward_no_wechat)
            },
            style = AppType.note,
            color = p.inkSoft,
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
