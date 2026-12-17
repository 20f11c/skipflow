package com.skipflow.capture

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 采集器主界面。
 *
 * 核心是那个「悬浮窗」开关：打开后刷目标应用时，
 * 屏幕上会常驻一个小条，看到广告点一下就能标记 ——
 * 不用切回本 App，目标应用保持前台，抓到的节点树就是当时那一屏。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { CaptureApp() }
    }
}

@Composable
private fun CaptureApp() {
    val ctx = LocalContext.current
    var connected by remember { mutableStateOf(CaptureService.instance != null) }
    var overlayOn by remember { mutableStateOf(MarkerOverlay.isShowing()) }
    var autoCapture by remember { mutableStateOf(CollectorPolicy.enabled(ctx)) }
    var selectedPackages by remember { mutableStateOf(CollectorPolicy.selected(ctx)) }
    var availableApps by remember { mutableStateOf(emptyList<CollectorApp>()) }
    var appQuery by remember { mutableStateOf("") }
    var showAppPicker by remember { mutableStateOf(false) }
    var count by remember { mutableIntStateOf(CaptureService.count) }
    var lines by remember { mutableIntStateOf(0) }
    var bytes by remember { mutableLongStateOf(0L) }
    var summary by remember { mutableStateOf(Labels.Summary()) }
    var ruleAdLabeling by remember { mutableStateOf(CollectorPolicy.ruleAdLabelingEnabled(ctx)) }
    var backfillMinutes by remember { mutableIntStateOf(CollectorPolicy.backfillWindowMinutes(ctx)) }
    var overLimit by remember { mutableStateOf(false) }
    var writeError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // 更新检查状态
    var checking by remember { mutableStateOf(false) }
    var downloadState by remember { mutableStateOf<Updater.Result?>(null) }
    // 启动时检查到的新版本；非空则在卡片上提示「有新版本 vX」
    var pendingUpdate by remember { mutableStateOf<Updater.Release?>(null) }

    /** 下载并安装指定版本。按钮两条路径（已知/新查到）共用。 */
    fun startDownload(rel: Updater.Release) {
        downloadState = Updater.Result.Progress(0, -1)
        // download() 在 IO 线程回调，Compose state 必须回主线程改
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        scope.launch {
            withContext(Dispatchers.IO) {
                Updater.download(ctx, rel.url) { r ->
                    main.post {
                        downloadState = r
                        if (r is Updater.Result.Done) Updater.install(ctx, r.uri)
                    }
                }
            }
        }
    }


    // 启动检查更新：每次打开都查（10 分钟内重复启动跳过），只提示不自动装。
    // 采集器是工具，用户通常希望及时拿到修复，但直接下载会打断当前采集，
    // 所以只标记「有新版本」，由用户点按钮决定何时更新。
    LaunchedEffect(Unit) {
        availableApps = withContext(Dispatchers.IO) { CollectorPolicy.launchableApps(ctx) }
        CollectorPolicy.pruneUninstalled(ctx)
        selectedPackages = CollectorPolicy.selected(ctx)
        if (Updater.shouldAutoCheck(ctx)) {
            val rel = withContext(Dispatchers.IO) { Updater.check(ctx) }
            Updater.markChecked(ctx)
            if (rel != null) pendingUpdate = rel
        }
    }

    LaunchedEffect(Unit) {
        var tick = 0
        while (true) {
            connected = CaptureService.instance != null
            overlayOn = MarkerOverlay.isShowing()
            count = CaptureService.count
            // 文件统计要读全量（十几 MB），绝对不能放在主线程 ——
            // 原来的写法每 3 秒在主线程扫一遍整份 jsonl，界面直接卡成 ANR。
            // 现在挪到 IO 线程，而且降到每 10 秒一次。
            if (tick % 10 == 0) {
                val (l, b, stats) = withContext(Dispatchers.IO) {
                    val (lines, bytes) = Capture.stats(ctx)
                    val stats = Labels.summary(ctx)
                    Triple(lines, bytes, stats)
                }
                lines = l
                bytes = b
                summary = stats
                overLimit = withContext(Dispatchers.IO) { Capture.overDailyLimit(ctx) }
                writeError = Jsonl.lastError
            }
            tick++
            delay(1000)
        }
    }

    MaterialTheme(colorScheme = lightColorScheme()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFFF2F2F7))
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
        ) {
            Text("无障碍采集", fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                "规则自动识别广告并标记；悬浮窗「广告 / 非广告」按钮用于补标规则漏判或误判。",
                fontSize = 13.sp,
                color = Color(0xFF6A6A70),
            )
            Spacer(Modifier.height(2.dp))
            // 版本号要能一眼看到：以前界面完全没有版本信息，装上后无从确认是不是新包
            Text(
                "版本 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                fontSize = 12.sp,
                color = Color(0xFF9A9AA0),
            )

            Spacer(Modifier.height(18.dp))

            // —— 服务状态 ——
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(10.dp).background(
                            if (connected) Color(0xFF1E7B34) else Color(0xFFD1D1D6),
                            RoundedCornerShape(50),
                        ),
                    )
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(
                            if (connected) "服务已连接" else "服务未连接",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            if (connected) "可以开始标记了" else "先到系统无障碍里开启本应用",
                            fontSize = 12.sp,
                            color = Color(0xFF6A6A70),
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("采集应用", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text("已选择 ${selectedPackages.size} 个应用；空白名单不会采集任何内容", fontSize = 12.sp, color = Color(0xFF6A6A70))
                    }
                    OutlinedButton(onClick = { showAppPicker = !showAppPicker }) {
                        Text(if (showAppPicker) "收起" else "选择")
                    }
                }
                if (showAppPicker) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = appQuery,
                        onValueChange = { appQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("搜索应用名称或包名") },
                        singleLine = true,
                    )
                    val filteredApps = availableApps.filter {
                        appQuery.isBlank() || it.label.contains(appQuery, true) || it.packageName.contains(appQuery, true)
                    }.take(80)
                    filteredApps.forEach { app ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Checkbox(
                                checked = app.packageName in selectedPackages,
                                onCheckedChange = { checked ->
                                    selectedPackages = (if (checked) selectedPackages + app.packageName else selectedPackages - app.packageName)
                                    CollectorPolicy.setSelected(ctx, selectedPackages)
                                    CaptureService.instance?.refreshPolicy()
                                },
                            )
                            Column {
                                Text(app.label, fontSize = 14.sp)
                                Text(app.packageName, fontSize = 11.sp, color = Color(0xFF6A6A70))
                            }
                        }
                    }
                    if (filteredApps.isEmpty()) Text("没有匹配的可启动应用", fontSize = 12.sp, color = Color(0xFF6A6A70))
                }
            }

            Spacer(Modifier.height(12.dp))

            // —— 核心：悬浮窗开关 ——
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("标注悬浮条", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "打开后屏幕上有个小条，点「广告」或「非广告」补标当前页",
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
                                    // 没授权时跳系统设置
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
            }

            Spacer(Modifier.height(12.dp))

            // —— 自动采集（可关） ——
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("启用采集", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "关闭后自动采集和手动标记都会停止",
                            fontSize = 12.sp,
                            color = Color(0xFF6A6A70),
                        )
                    }
                    Switch(
                        checked = autoCapture,
                        onCheckedChange = {
                            autoCapture = it
                            CollectorPolicy.setEnabled(ctx, it)
                            CaptureService.instance?.refreshPolicy()
                        },
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // —— 规则自动标记 ——
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("规则自动标记广告", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "自动采集接入同一套共享规则；命中广告规则时写入 source=rule 的 ad 标签",
                            fontSize = 12.sp,
                            color = Color(0xFF6A6A70),
                        )
                    }
                    Switch(
                        checked = ruleAdLabeling,
                        onCheckedChange = {
                            ruleAdLabeling = it
                            CollectorPolicy.setRuleAdLabelingEnabled(ctx, it)
                        },
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("手动补标时间窗", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "点「广告」或「非广告」后，前后这么多分钟内同 Scene、同可见文本的自动快照回填同结论；0 = 关闭",
                            fontSize = 12.sp,
                            color = Color(0xFF6A6A70),
                        )
                    }
                    OutlinedTextField(
                        value = backfillMinutes.toString(),
                        onValueChange = { value ->
                            val n = value.filter { it.isDigit() }.take(3).toIntOrNull() ?: 0
                            backfillMinutes = n.coerceIn(0, 240)
                            CollectorPolicy.setBackfillWindowMinutes(ctx, backfillMinutes)
                        },
                        modifier = Modifier.width(92.dp),
                        singleLine = true,
                        label = { Text("分钟") },
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // —— 统计 ——
            Card {
                StatRow("规则识别广告", "${summary.ruleAd} 条")
                StatRow("手动补标广告", "${summary.manualAd} 条")
                StatRow("时间线回填广告", "${summary.timelineAd} 条")
                StatRow("时间线回填非广告", "${summary.timelineNotAd} 条")
                StatRow("广告快照合计", "${summary.adSnapshots} 条")
                StatRow("手动非广告 / 不确定", "${summary.manualNotAd} / ${summary.manualUncertain} 条")
                StatRow("已标注快照", "${summary.labelledSnapshots} 条")
                StatRow("自动采集写入", "$count 次")
                StatRow("今日快照", "$lines 条 · ${formatBytes(bytes)}")
                if (!writeError.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "写入失败：$writeError",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = Color(0xFFD70015),
                    )
                }
                if (overLimit) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "已到今日采集上限（80MB），采集已暂停。\n" +
                            "需要继续采集请清空今日数据。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = Color(0xFFB25000),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // —— 采集器自身更新 ——
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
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
            }

            Spacer(Modifier.height(18.dp))

            // —— 用法 ——
            Card {
                Text("怎么用", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Step("1", "开启上面的「标注悬浮条」")
                Step("2", "打开目标应用，正常刷")
                Step("3", "规则漏判点「广告」，误判点「非广告」；前后时间窗内同文本自动快照会继承同结论")
                Step("4", "边框转一圈 = 正在抓；震两下 = 已标记；震一下长的 = 没抓到")
                Step("5", "拖动可以挪位置，长按收起悬浮条")
                Step("6", "标错了点下面的「撤销上一条」，会追加修订记录")
            }

            Spacer(Modifier.height(12.dp))

            Card {
                Text("为什么需要无障碍权限", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(
                    "要在别的应用里读界面，Android 只提供无障碍这一条正规通道。",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = Color(0xFF3C3C43),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "本应用只申请了「读取界面内容」，没有申请手势或截图权限：" +
                        "它不会点击、滑动，也不会截屏。",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = Color(0xFF3C3C43),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "服务配置带了 flagIncludeNotImportantViews —— " +
                        "广告 SDK 会把浮层标记成「对无障碍不重要」，不带这个 flag 时那些视图在节点树里根本不存在。",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = Color(0xFF3C3C43),
                )
            }

            Spacer(Modifier.height(12.dp))

            Card {
                Text("数据位置", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "/sdcard/Download/DSH-Go/capture/",
                    fontSize = 12.sp,
                    color = Color(0xFF0056B3),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "snapshots-*.jsonl 快照 · scenes-v3-*.jsonl 场景 · labels-v3-*.jsonl 标注",
                    fontSize = 12.sp,
                    color = Color(0xFF6A6A70),
                )
            }

            Spacer(Modifier.height(20.dp))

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

            OutlinedButton(
                onClick = {
                    scope.launch {
                        val id = withContext(Dispatchers.IO) { Labels.undoLast(ctx) }
                        summary = withContext(Dispatchers.IO) { Labels.summary(ctx) }
                        android.widget.Toast.makeText(
                            ctx,
                            if (id.isNullOrBlank()) "没有可撤销的标注" else "已撤销 $id",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF0056B3)),
            ) { Text("撤销上一条标注", fontSize = 15.sp) }

            Spacer(Modifier.height(10.dp))

            OutlinedButton(
                onClick = {
                    count = 0
                    summary = Labels.Summary()
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            Capture.clear(ctx)
                            Labels.clear(ctx)
                            EntityStore.clearCaches()
                        }
                        lines = 0
                        bytes = 0L
                    }
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFD70015)),
            ) { Text("清空今日数据", fontSize = 15.sp) }

            Spacer(Modifier.height(40.dp))
        }
    }
}

@Composable
private fun Card(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White, RoundedCornerShape(14.dp))
            .padding(16.dp),
        content = content,
    )
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, fontSize = 14.sp, color = Color(0xFF6A6A70))
        Text(value, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Step(num: String, text: String) {
    Row(modifier = Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.Top) {
        Text(
            num,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF0056B3),
            modifier = Modifier
                .background(Color(0xFFE5F1FF), RoundedCornerShape(50))
                .padding(horizontal = 7.dp, vertical = 2.dp),
        )
        Text(
            text,
            fontSize = 13.sp,
            color = Color(0xFF3C3C43),
            modifier = Modifier.padding(start = 10.dp),
        )
    }
}

private fun formatBytes(b: Long): String = when {
    b <= 0 -> "0 KB"
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "${b / 1024} KB"
    else -> String.format("%.1f MB", b / 1024.0 / 1024.0)
}
