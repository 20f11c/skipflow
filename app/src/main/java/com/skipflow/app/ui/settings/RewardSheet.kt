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

    Sheet(visible = visible, title = "支持一下", onDismiss = onDismiss) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Image(
                painter = painterResource(R.drawable.wechat_reward),
                contentDescription = "微信赞赏码",
                modifier = Modifier
                    .size(260.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        Toast.makeText(ctx, "长按图片可保存", Toast.LENGTH_SHORT).show()
                    },
            )
        }

        Spacer(Modifier.height(AppSpace.m))
        Text(
            text = "用微信「扫一扫」识别，或保存后从相册选择",
            style = AppType.note,
            color = p.inkSoft,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(AppSpace.l))

        Row(modifier = Modifier.fillMaxWidth()) {
            SecondaryButton(
                text = "保存到相册",
                onClick = {
                    val ok = Reward.saveToGallery(ctx)
                    Toast.makeText(
                        ctx,
                        if (ok) "已保存，打开微信扫一扫→相册选它" else "保存失败",
                        Toast.LENGTH_LONG,
                    ).show()
                },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(AppSpace.s))
            PrimaryButton(
                text = "分享给微信",
                onClick = { Reward.share(ctx) },
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(AppSpace.s))
        Text(
            text = if (Reward.isWechatInstalled(ctx)) {
                "提示：分享面板里选微信，发给自己后点开图片长按即可识别"
            } else {
                "未检测到微信，可先保存图片，装了微信后再从相册识别"
            },
            style = AppType.note,
            color = p.inkSoft,
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
