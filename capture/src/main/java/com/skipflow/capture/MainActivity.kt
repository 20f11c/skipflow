package com.skipflow.capture

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 极简采集器主界面：无障碍服务开关 + 「复制全部节点」悬浮条开关 + 应用内更新。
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
    val scope = rememberCoroutineScope()
    var connected by remember { mutableStateOf(CaptureService.instance != null) }
    var overlayOn by remember { mutableStateOf(MarkerOverlay.isShowing()) }

    // 更新检查状态
    var checking by remember { mutableStateOf(false) }
    var downloadState by remember { mutableStateOf<Updater.Result?>(null) }
    var pendingUpdate by remember { mutableStateOf<Updater.Release?>(null) }

    fun startDownload(rel: Updater.Release) {
        downloadState = Updater.Result.Progress(0, -1)
        // download() 在 IO 线程回调，Compose state 必须回主线程改
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        scope.launch {
            withContext(Dispatchers.IO) {
                Updater.download(ctx, rel) { r ->
                    main.post {
                        downloadState = r
                        if (r is Updater.Result.Done) Updater.install(ctx, r.uri)
                    }
                }
            }
        }
    }

    // 启动检查更新：每次打开都查（10 分钟内重复启动跳过），只提示不自动装。
    LaunchedEffect(Unit) {
        if (Updater.shouldAutoCheck(ctx)) {
            val rel = withContext(Dispatchers.IO) { Updater.check(ctx) }
            Updater.markChecked(ctx)
            if (rel != null) pendingUpdate = rel
        }
    }

    // 每秒刷新服务连接状态和悬浮条状态
    LaunchedEffect(Unit) {
        while (true) {
            connected = CaptureService.instance != null
            overlayOn = MarkerOverlay.isShowing()
            delay(1_000L)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFFF7F8FA))
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
    ) {
        Text("节点复制", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "开启无障碍服务与悬浮条后，在任意应用点一下即可把当前界面的完整无障碍节点树复制到剪贴板。",
            fontSize = 13.sp,
            color = Color(0xFF6A6A70),
        )
        Spacer(Modifier.height(18.dp))

        // —— 无障碍服务状态 ——
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color.White, RoundedCornerShape(14.dp))
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(10.dp).background(
                    if (connected) Color(0xFF1E7B34) else Color(0xFFD1D1D6),
                    RoundedCornerShape(50),
                ),
            )
            Column(Modifier.padding(start = 12.dp)) {
                Text(
                    if (connected) "无障碍服务已连接" else "无障碍服务未连接",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (connected) "可以开始复制节点了" else "先到系统无障碍里开启本应用",
                    fontSize = 12.sp,
                    color = Color(0xFF6A6A70),
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        // —— 开启无障碍入口 ——
        if (!connected) {
            Button(
                onClick = {
                    ctx.startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("去开启无障碍服务", fontSize = 16.sp) }
            Spacer(Modifier.height(12.dp))
        }

        // —— 悬浮条开关 ——
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color.White, RoundedCornerShape(14.dp))
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("复制全部节点悬浮条", fontSize = 16.sp, fontWeight = FontWeight.Medium)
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

        // —— 采集器自身更新 ——
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color.White, RoundedCornerShape(14.dp))
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("检查更新", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Text(
                    when (val st = downloadState) {
                        is Updater.Result.Progress -> {
                            val pct = if (st.total > 0) {
                                " ${st.downloaded * 100 / st.total}%"
                            } else ""
                            "下载中$pct · ${formatBytes(st.downloaded)}"
                        }
                        is Updater.Result.Done -> "下载完成，正在安装"
                        is Updater.Result.Failed -> "失败：${st.reason}"
                        null -> when {
                            checking -> "检查中…"
                            pendingUpdate != null ->
                                "有新版本 ${pendingUpdate?.versionName}，点击更新"
                            else -> "采集器版本 ${BuildConfig.VERSION_NAME}"
                        }
                    },
                    fontSize = 12.sp,
                    color = Color(0xFF6A6A70),
                )
            }
            OutlinedButton(
                onClick = {
                    if (downloadState is Updater.Result.Progress) {
                        Updater.cancel()
                        downloadState = null
                        return@OutlinedButton
                    }
                    // 启动时已经查到新版本就直接用，避免点一下又白等一轮网络
                    val known = pendingUpdate
                    if (known != null) {
                        pendingUpdate = null
                        startDownload(known)
                        return@OutlinedButton
                    }
                    checking = true
                    downloadState = null
                    scope.launch {
                        val rel = withContext(Dispatchers.IO) { Updater.check(ctx) }
                        checking = false
                        if (rel == null) {
                            android.widget.Toast.makeText(
                                ctx, "已是最新版 ${BuildConfig.VERSION_NAME}",
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        } else {
                            startDownload(rel)
                        }
                    }
                },
                enabled = !checking,
            ) {
                Text(
                    if (downloadState is Updater.Result.Progress) "取消" else "检查更新",
                    fontSize = 13.sp,
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        Text(
            "还需在系统「无障碍」中开启本服务，悬浮条才能读取节点树。",
            fontSize = 12.sp,
            color = Color(0xFF6A6A70),
        )
    }
}

private fun formatBytes(b: Long): String = when {
    b <= 0 -> "0 KB"
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "${b / 1024} KB"
    else -> String.format("%.1f MB", b / 1024.0 / 1024.0)
}
