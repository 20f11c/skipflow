package com.skipflow.capture

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 极简采集器主界面：只控制「复制全部节点」悬浮条。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                Screen()
            }
        }
    }
}

@Composable
private fun Screen() {
    val ctx = LocalContext.current
    var overlayOn by remember { mutableStateOf(MarkerOverlay.isShowing()) }
    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFFF7F8FA))
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
    ) {
        Text("节点复制悬浮条", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "打开悬浮条后，在任意应用点一下即可把当前界面的完整无障碍节点树复制到剪贴板。",
            fontSize = 13.sp,
            color = Color(0xFF6A6A70),
        )
        Spacer(Modifier.height(18.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color.White, RoundedCornerShape(14.dp))
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("悬浮条", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Text(
                    "打开后屏幕上出现「复制全部节点」按钮；拖动可挪位置，长按收起",
                    fontSize = 12.sp,
                    color = Color(0xFF6A6A70),
                )
            }
            Switch(
                checked = overlayOn,
                onCheckedChange = { on ->
                    if (on) {
                        if (Settings.canDrawOverlays(ctx)) {
                            overlayOn = MarkerOverlay.show(ctx)
                            if (!overlayOn) {
                                android.widget.Toast.makeText(ctx, "悬浮窗启动失败", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            ctx.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${ctx.packageName}"),
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    } else {
                        MarkerOverlay.hide()
                        overlayOn = false
                    }
                },
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            "还需要在系统「无障碍」中开启本服务，悬浮条才能读取节点树。",
            fontSize = 12.sp,
            color = Color(0xFF6A6A70),
        )
    }
}
