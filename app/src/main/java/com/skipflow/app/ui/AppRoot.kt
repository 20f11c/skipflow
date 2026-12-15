package com.skipflow.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.skipflow.app.AppSettings
import com.skipflow.app.BuildConfig
import com.skipflow.app.DevLog
import com.skipflow.app.accessibility.A11yState
import com.skipflow.app.accessibility.AutoPlayAccessibilityService
import com.skipflow.app.rules.RuleEngine
import com.skipflow.app.rules.RuleOverrideStore
import com.skipflow.app.rules.RuleSwitchStore
import com.skipflow.app.rules.RulePackage
import com.skipflow.app.rules.RuleStore
import com.skipflow.app.rules.RuleSubscription
import com.skipflow.app.rules.StatsStore
import com.skipflow.app.rules.SubscriptionStore
import com.skipflow.app.ui.components.AppIcons
import com.skipflow.app.ui.components.UpdateDownloadBanner
import com.skipflow.app.ui.home.HomeScreen
import com.skipflow.app.ui.home.PermissionRow
import com.skipflow.app.ui.home.StatItem
import com.skipflow.app.ui.kit.AppTab
import com.skipflow.app.ui.kit.BottomNav
import com.skipflow.app.ui.kit.ConfirmDialog
import com.skipflow.app.ui.settings.AdaptedApp
import com.skipflow.app.ui.settings.DiagState
import com.skipflow.app.ui.settings.DiagnosticsScreen
import com.skipflow.app.ui.settings.LogScreen
import com.skipflow.app.ui.settings.RewardSheet
import com.skipflow.app.ui.settings.SettingsScreen
import com.skipflow.app.ui.subscribe.AddSubscriptionSheet
import com.skipflow.app.ui.subscribe.RulesScreen
import com.skipflow.app.ui.subscribe.SubscribeScreen
import com.skipflow.app.ui.subscribe.SubscriptionDetailScreen
import com.skipflow.app.ui.theme.LocalPalette
import com.skipflow.app.ui.theme.ThemeMode
import com.skipflow.app.updater.Updater
import com.skipflow.app.util.relativeTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
@Composable
fun RootApp(
    initialExtra: String?,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
) {
    val ctx = LocalContext.current
    var stack by rememberSaveable { mutableStateOf(arrayListOf(routeFor(initialExtra))) }
    val route = stack.last()
    val tab = tabOf(route)

    var tick by remember { mutableIntStateOf(0) }
    var statsTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            tick++
        }
    }
    // 系统权限查询（无障碍是否启用、电池优化、通知）走 Binder，开销比读内存大得多。
    // 每秒查一遍毫无必要 —— 这些状态几秒内不会变。单独用 5 秒的慢节拍。
    var slowTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000)
            slowTick++
        }
    }

    val a11yConnected = remember(tick) { A11yState.connected }
    // 这三个都走系统服务（Binder 往返），用 5 秒节拍而不是每秒
    val a11yEnabledInSettings = remember(slowTick) {
        AutoPlayAccessibilityService.isEnabledInSettings(ctx)
    }
    val batteryOk = remember(slowTick) { isIgnoringBattery(ctx) }
    val notificationsOk = remember(slowTick) {
        NotificationManagerCompat.from(ctx).areNotificationsEnabled()
    }
    var subscriptions by remember { mutableStateOf<List<RuleSubscription>>(emptyList()) }
    var packages by remember { mutableStateOf<Map<String, RulePackage?>>(emptyMap()) }

    // 适配哪些应用由规则包决定：规则里声明了哪些 packageName，就检查哪些
    // 每行同时带规则包更新时间（fetchedAt）和项目地址（homepage），设置页展示。
    val adaptedApps = remember(packages) {
        packages.values.filterNotNull()
            .filter { it.packageName.isNotBlank() }
            .distinctBy { it.packageName }
            .map { pkg ->
                AdaptedApp(
                    label = AppIcons.label(ctx, pkg.packageName, pkg.packageName),
                    packageName = pkg.packageName,
                    updatedAt = pkg.fetchedAt,
                    homepage = pkg.homepage,
                )
            }
    }
    val adaptedPackages = remember(adaptedApps) {
        adaptedApps.map { it.packageName }
    }
    val targetInstalled = remember(tick, adaptedPackages) {
        adaptedPackages.ifEmpty { listOf(FALLBACK_TARGET_PKG) }.any { isInstalled(ctx, it) }
    }

    var checkingAll by remember { mutableStateOf(false) }
    /** subId → 远端新版本。检查只填这里，用户点更新才落盘。 */
    var pendingUpdates by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var checkingOne by remember { mutableStateOf(false) }
    var showAddSheet by remember { mutableStateOf(false) }
    var editingSubId by remember { mutableStateOf<String?>(null) }
    var addUrl by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf<String?>(null) }
    var ruleOverridesVersion by remember { mutableIntStateOf(0) }
    var switchVersion by remember { mutableIntStateOf(0) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<Updater.Release?>(null) }
    // 应用内下载状态：null = 没在下载；非 null = 正在下载/完成/失败
    var downloadState by remember { mutableStateOf<Updater.DownloadResult?>(null) }
    var showReward by remember { mutableStateOf(false) }
    var devLogEnabled by remember { mutableStateOf(DevLog.isEnabled(ctx)) }

    var logCount by remember { mutableLongStateOf(0L) }

    val scope = rememberCoroutineScope()
    val enabledCount = subscriptions.count { it.enabled }
    val running = a11yConnected
    val p = LocalPalette.current

    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // 56 = 底栏高度，再留一点呼吸；底栏自己处理 navigationBars 内边距
    val bottomInset = 56.dp + navInset + 8.dp

    val statsRows = remember(tick, statsTick) { StatsStore.rows(ctx) }
    // 最近活动 = 最近日志（方案 §5.1 第 5 项）。只取信息级以上，避免被调试日志淹没。
    // 首页「最近活动」：原来每秒查一次 SQLite。改成跟着 2 秒的 statsTick 走，
    // 而且只在首页才需要 —— 其它页面白查。
    val recentLogLines = remember(statsTick, route) {
        if (route != ROUTE_HOME) emptyList()
        else DevLog.query(limit = 3, minLevel = 'I')
            .map { "${relativeTime(it.at)} · ${it.message.take(28)}" }
    }
    val totalToday = remember(tick, statsTick) { StatsStore.totalToday(ctx) }
    val lastAt = remember(tick, statsTick) { StatsStore.lastAt(ctx) }

    LaunchedEffect(Unit) {
        while (true) {
            logCount = withContext(Dispatchers.IO) { DevLog.rowCount() }
            delay(2000)
        }
    }

    // 启动检查更新：每次打开都查（10 分钟内重复启动会跳过），有新版本弹提示。
    // 失败静默 —— 启动时弹「网络不可用」是打扰，用户并没主动要求检查。
    LaunchedEffect(Unit) {
        if (Updater.shouldAutoCheck(ctx)) {
            when (val r = Updater.check(ctx)) {
                is Updater.CheckResult.Update -> availableUpdate = r.release
                else -> Unit
            }
        }
    }

    /** 拉一个订阅并落库：成功清空 lastError，失败只写 lastError，不动已有版本信息。 */
    suspend fun refresh(sub: RuleSubscription): RuleSubscription {
        val result = withContext(Dispatchers.IO) { RuleStore.fetch(ctx, sub) }
        val now = System.currentTimeMillis()
        return result.fold(
            onSuccess = { pkg ->
                packages = packages + (sub.id to pkg)
                RuleEngine.invalidate()
                sub.copy(
                    // 名字还是域名（自动生成的）时，换成规则包自己的名字（如「抖音」）
                    name = if (sub.name.isBlank() || sub.name == hostNameOf(sub.url)) {
                        pkg.name
                    } else {
                        sub.name
                    },
                    version = pkg.version,
                    ruleCount = pkg.rules.size,
                    minAppVersion = pkg.minAppVersion,
                    signed = pkg.signed,
                    lastCheckedAt = now,
                    lastError = null,
                )
            },
            onFailure = { err ->
                sub.copy(
                    lastCheckedAt = now,
                    lastError = err.message?.take(60) ?: "更新失败",
                )
            },
        )
    }

    fun persist(list: List<RuleSubscription>) {
        subscriptions = list
        RuleEngine.invalidate()
        scope.launch(Dispatchers.IO) { SubscriptionStore.save(ctx, list) }
    }

    fun navigateTo(target: String) {
        stack = arrayListOf(target)
    }

    fun push(target: String) {
        stack = ArrayList(stack).apply { add(target) }
    }

    fun pop(): Boolean {
        if (stack.size <= 1) return false
        stack = ArrayList(stack.dropLast(1))
        return true
    }

    // 启动：种下默认订阅 → 读本地缓存 → 没缓存的静默拉一次
    LaunchedEffect(Unit) {
        val seeded = withContext(Dispatchers.IO) { SubscriptionStore.ensureSeeded(ctx) }
        subscriptions = seeded
        packages = withContext(Dispatchers.IO) {
            seeded.associate { sub ->
                sub.id to (RuleStore.cached(ctx, sub.id)
                    ?: if (sub.id in RuleStore.OFFICIAL_IDS) RuleStore.builtIn(ctx, sub.id) else null)
            }
        }
        // 完全没有缓存的（首次安装 / 新加的源）必须拉一次，否则规则是空的。
        // 已有缓存的只做静默检查，发现新版留给用户在列表里手动更新 —— 不在启动时偷偷改行为。
        val empty = seeded.filter { it.enabled && packages[it.id] == null }
        if (empty.isNotEmpty()) {
            val updated = empty.map { refresh(it) }
            persist(seeded.map { s -> updated.firstOrNull { it.id == s.id } ?: s })
        }
        val checkable = seeded.filter { it.enabled && it.autoUpdate && packages[it.id] != null }
        if (checkable.isNotEmpty()) {
            val found = HashMap<String, String>()
            for (sub in checkable) {
                RuleStore.checkOnly(ctx, sub).onSuccess { remote ->
                    if (remote.hasUpdate) found[sub.id] = remote.version
                }
            }
            if (found.isNotEmpty()) pendingUpdates = found
        }
    }

    BackHandler(
        enabled = showAddSheet || stack.size > 1 || tab != AppTab.Home,
    ) {
        when {
            showAddSheet -> {
                showAddSheet = false
                editingSubId = null
            }
            pop() -> Unit
            else -> navigateTo(ROUTE_HOME)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(p.canvas)) {
        when {
            route == ROUTE_HOME -> HomeScreen(
                running = running,
                headline = when {
                    !targetInstalled -> "无法运行"
                    // 「正在续播」不准确：这个 App 做的事包括续播和跳过广告，
                    // 状态是「服务在工作」而不是「正在续播某部剧」。
                    // 设计稿用的也是「正在运行」。
                    running -> "正在运行"
                    else -> "已暂停"
                },
                subtitle = when {
                    !targetInstalled -> "没有找到目标应用，装上后回来"
                    running -> buildSubtitle(enabledCount, a11yConnected)
                    !a11yEnabledInSettings -> "无障碍服务未开启，规则一条都不会执行"
                    else -> "无障碍已连接，等待目标应用出现"
                },
                permissions = listOf(
                    PermissionRow(
                        title = "后台运行",
                        subtitle = null,
                        value = if (batteryOk) "已允许" else "未允许",
                        ok = batteryOk,
                        onClick = { requestIgnoreBattery(ctx) },
                    ),
                    PermissionRow(
                        title = "通知",
                        subtitle = null,
                        value = if (notificationsOk) "已开启" else "未开启",
                        ok = notificationsOk,
                        onClick = { openNotificationSettings(ctx) },
                    ),
                ),
                stats = statsRows.take(4).mapIndexed { index, row ->
                    val label = AppIcons.label(ctx, row.packageName, row.label)
                    StatItem(
                        label = label,
                        packageName = row.packageName,
                        short = label.take(1),
                        count = row.count,
                        fallbackColor = STAT_COLORS[index % STAT_COLORS.size],
                    )
                },
                totalToday = totalToday,
                // 平均响应耗时（真实测量）。原来这里是「节省时间 = 次数 × 3 分钟」，
                // 那个 3 分钟系数没有任何依据，属于编出来的数字。
                avgLatencyText = run {
                    val ms = StatsStore.averageLatencyMs(ctx)
                    when {
                        ms < 0 -> "暂无数据"
                        ms < 1000 -> "${ms}ms"
                        else -> String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)
                    }
                },
                weeklyBars = run {
                    val rows = StatsStore.rows(ctx)
                    val max = (rows.maxOfOrNull { it.count } ?: 1).coerceAtLeast(1)
                    rows.take(7).map { it.count.toFloat() / max }
                },
                statsFootnote = buildString {
                    append("今日 $totalToday 次")
                    // 原来写的是「上次续播」—— 不准确：StatsStore.lastAt 记录的是
                    // **任意动作**的最后时间，跳过广告也算，不只是续播。
                    if (lastAt > 0) {
                        append(" · 上次动作 ${relativeTime(lastAt)}")
                    }
                },
                ruleSummary = if (enabledCount > 0) "$enabledCount 个规则源生效" else "没有启用的规则源",
                ruleStatus = subscriptions.firstOrNull()?.let { sub ->
                    "最近检查 ${relativeTime(sub.lastCheckedAt)}"
                } ?: "去订阅页添加规则",
                recentActivity = recentLogLines,
                onOpenSources = { push(ROUTE_SOURCES) },
                onOpenLog = { push(ROUTE_LOG) },
                actionLabel = when {
                    !targetInstalled -> null
                    !a11yEnabledInSettings -> "开启无障碍服务"
                    else -> null
                },
                onAction = { AutoPlayAccessibilityService.openSettings(ctx) },
                onStatusClick = { AutoPlayAccessibilityService.openSettings(ctx) },
                bottomInset = bottomInset,
            )

            route == ROUTE_SOURCES -> SubscribeScreen(
                subscriptions = subscriptions,
                // 内联开关需要每个源的规则包与开关状态
                packages = packages,
                switchStates = remember(subscriptions, switchVersion, packages) {
                    subscriptions.associate { sub ->
                        sub.id to RuleSwitchStore.snapshot(
                            ctx,
                            sub.id,
                            packages[sub.id]?.switches.orEmpty(),
                        )
                    }
                },
                onSwitchChange = { sub, switchId, on ->
                    RuleSwitchStore.setOn(ctx, RuleSwitchStore.keyOf(sub.id, switchId), on)
                    switchVersion++
                },
                checking = checkingAll,
                pendingUpdates = pendingUpdates,
                // 「全部检查」只报告，不落盘：有更新的源会在行内出现「更新到 vX」
                onRefreshAll = {
                    checkingAll = true
                    scope.launch {
                        val found = HashMap<String, String>()
                        for (sub in subscriptions) {
                            if (!sub.enabled) continue
                            RuleStore.checkOnly(ctx, sub).onSuccess { remote ->
                                if (remote.hasUpdate) found[sub.id] = remote.version
                            }
                        }
                        pendingUpdates = found
                        // 只更新时间戳，不动版本
                        persist(
                            subscriptions.map {
                                if (it.enabled) it.copy(lastCheckedAt = System.currentTimeMillis()) else it
                            },
                        )
                        checkingAll = false
                        if (found.isEmpty()) toast(ctx, "全部已是最新")
                    }
                },
                // 用户点「更新到 vX」：这时才真正拉取并落盘
                onUpdate = { sub ->
                    scope.launch {
                        val updated = refresh(sub)
                        persist(subscriptions.map { if (it.id == sub.id) updated else it })
                        pendingUpdates = pendingUpdates - sub.id
                        toast(ctx, "已更新到 v${updated.version ?: "?"}")
                    }
                },
                onAdd = {
                    editingSubId = null
                    addUrl = ""
                    addError = null
                    showAddSheet = true
                },
                onToggle = { sub, on ->
                    persist(subscriptions.map { if (it.id == sub.id) it.copy(enabled = on) else it })
                },
                onOpen = { sub -> push(DETAIL_PREFIX + sub.id) },
                lastCheckedText = relativeTime(subscriptions.maxOfOrNull { it.lastCheckedAt } ?: 0L),
                onRestoreOfficial = {
                    scope.launch {
                        // 两条官方源（红果、抖音）都恢复；已有缓存的保留用户开关设置。
                        var list = withContext(Dispatchers.IO) { SubscriptionStore.load(ctx) }
                        for (official in SubscriptionStore.defaults()) {
                            list = SubscriptionStore.upsert(ctx, official)
                        }
                        val fetched = list.filter { it.id in RuleStore.OFFICIAL_IDS }
                            .map { withContext(Dispatchers.IO) { refresh(it) } }
                        persist(
                            list.map { sub ->
                                fetched.firstOrNull { it.id == sub.id } ?: sub
                            },
                        )
                    }
                },
                onRetry = { sub ->
                    scope.launch {
                        val updated = refresh(sub)
                        persist(subscriptions.map { if (it.id == sub.id) updated else it })
                    }
                },
                bottomInset = bottomInset,
            )

            route == ROUTE_SETTINGS -> SettingsScreen(
                themeMode = themeMode,
                onThemeModeChange = onThemeModeChange,
                onOpenRules = { push(ROUTE_SOURCES) },
                onOpenDiagnostics = { push(ROUTE_DIAG) },
                onCheckUpdate = {
                    checkingUpdate = true
                    scope.launch {
                        // 手动检查不经过冷却，且失败要明确告诉用户原因
                        when (val r = Updater.check(ctx)) {
                            is Updater.CheckResult.Update -> availableUpdate = r.release
                            is Updater.CheckResult.Latest -> toast(ctx, "已是最新版本")
                            is Updater.CheckResult.Failed -> toast(ctx, "检查失败：${r.reason}")
                        }
                        checkingUpdate = false
                    }
                },
                checkingUpdate = checkingUpdate,
                versionName = runCatching {
                    ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
                }.getOrNull() ?: BuildConfig.VERSION_NAME,
                adaptedApps = adaptedApps,
                onOpenReward = { showReward = true },
                developer = "@20f11c",
                repository = "https://github.com/20f11c/skipflow",
                onOpenDeveloper = { openUrl(ctx, "https://github.com/20f11c") },
                onOpenRepository = {
                    openUrl(ctx, "https://github.com/20f11c/skipflow")
                },
                onResetDefaults = {
                    AppSettings.setA11yMode(ctx, true)
                    toast(ctx, "已恢复默认设置")
                },
                bottomInset = bottomInset,
            )

            route == ROUTE_DIAG -> DiagnosticsScreen(
                state = DiagState(
                    connected = a11yConnected,
                    enabledInSettings = a11yEnabledInSettings,
                    batteryOk = batteryOk,
                    notificationsOk = notificationsOk,
                    status = A11yState.status,
                    lastAction = A11yState.lastAction,
                    foreground = A11yState.foregroundPackage,
                    nodeCount = A11yState.lastNodeCount,
                    lastText = A11yState.lastText,
                ),
                onBack = { pop() },
                onOpenA11y = { AutoPlayAccessibilityService.openSettings(ctx) },
                onOpenBattery = { requestIgnoreBattery(ctx) },
                onOpenNotifications = { openNotificationSettings(ctx) },
                onScan = {
                    AutoPlayAccessibilityService.instance?.scanOnce { msg ->
                        A11yState.status = msg
                        toast(ctx, msg)
                    } ?: toast(ctx, "服务尚未连接")
                },
                bottomInset = bottomInset,
            )

            route.startsWith(RULES_PREFIX) -> {
                val id = route.removePrefix(RULES_PREFIX)
                val sub = subscriptions.firstOrNull { it.id == id }
                if (sub == null) {
                    LaunchedEffect(id) { pop() }
                } else {
                    val overrides = remember(sub.id, ruleOverridesVersion) {
                        RuleOverrideStore.load(ctx, sub.id)
                    }
                    RulesScreen(
                        subName = sub.name,
                        pkg = packages[sub.id],
                        overrides = overrides,
                        onBack = { pop() },
                        onSave = { ruleId, anyWords, regexWords ->
                            val next = overrides.toMutableMap().apply {
                                put(
                                    ruleId,
                                    RuleOverrideStore.Override(
                                        any = anyWords,
                                        regex = regexWords,
                                    ),
                                )
                            }
                            RuleOverrideStore.save(ctx, sub.id, next)
                            ruleOverridesVersion++
                            RuleEngine.invalidate()
                            toast(ctx, "规则已保存")
                        },
                        onResetAll = {
                            RuleOverrideStore.clear(ctx, sub.id)
                            ruleOverridesVersion++
                            RuleEngine.invalidate()
                            toast(ctx, "已恢复原始规则")
                        },
                        bottomInset = bottomInset,
                    )
                }
            }

            route == ROUTE_LOG -> LogScreen(
                enabled = devLogEnabled,
                onToggle = { on ->
                    DevLog.setEnabled(ctx, on)
                    devLogEnabled = on
                },
                onCopy = {
                    scope.launch {
                        val text = withContext(Dispatchers.IO) { DevLog.exportText(ctx) }
                        copyToClipboard(ctx, text)
                        toast(ctx, "运行日志已复制")
                    }
                },
                onShare = {
                    scope.launch {
                        val text = withContext(Dispatchers.IO) { DevLog.exportText(ctx) }
                        DevLog.shareText(ctx, text)
                    }
                },
                onClear = {
                    DevLog.clear()
                    toast(ctx, "运行日志已清空")
                },
                onBack = { pop() },
                bottomInset = bottomInset,
            )

            route.startsWith(DETAIL_PREFIX) -> {
                val id = route.removePrefix(DETAIL_PREFIX)
                val sub = subscriptions.firstOrNull { it.id == id }
                if (sub == null) {
                    LaunchedEffect(id) { pop() }
                } else {
                    SubscriptionDetailScreen(
                        sub = sub,
                        pkg = packages[sub.id],
                        checking = checkingOne,
                        onBack = { pop() },
                        onToggle = { on ->
                            persist(
                                subscriptions.map {
                                    if (it.id == sub.id) it.copy(enabled = on) else it
                                },
                            )
                        },
                        onAutoUpdateChange = { on ->
                            persist(
                                subscriptions.map {
                                    if (it.id == sub.id) it.copy(autoUpdate = on) else it
                                },
                            )
                        },
                        switchStates = remember(sub.id, switchVersion, packages[sub.id]) {
                            packages[sub.id]?.switches?.associate { it.id to RuleSwitchStore.isOn(
                                ctx, RuleSwitchStore.keyOf(sub.id, it.id), it.defaultOn
                            ) } ?: emptyMap()
                        },
                        onSwitchChange = { switchId, on ->
                            RuleSwitchStore.setOn(ctx, RuleSwitchStore.keyOf(sub.id, switchId), on)
                            switchVersion++
                        },
                        pendingVersion = pendingUpdates[sub.id],
                        // 详情页检查同样只报告；更新走下面的 onUpdate
                        onCheckNow = {
                            checkingOne = true
                            scope.launch {
                                RuleStore.checkOnly(ctx, sub).fold(
                                    onSuccess = { remote ->
                                        if (remote.hasUpdate) {
                                            pendingUpdates = pendingUpdates + (sub.id to remote.version)
                                            toast(ctx, "有新版本 v${remote.version}")
                                        } else {
                                            pendingUpdates = pendingUpdates - sub.id
                                            toast(ctx, "已是最新")
                                        }
                                        persist(
                                            subscriptions.map {
                                                if (it.id == sub.id) {
                                                    it.copy(lastCheckedAt = System.currentTimeMillis())
                                                } else it
                                            },
                                        )
                                    },
                                    onFailure = { e ->
                                        toast(ctx, e.message ?: "检查失败")
                                    },
                                )
                                checkingOne = false
                            }
                        },
                        onUpdate = {
                            scope.launch {
                                val updated = refresh(sub)
                                persist(subscriptions.map { if (it.id == sub.id) updated else it })
                                pendingUpdates = pendingUpdates - sub.id
                                toast(ctx, "已更新到 v${updated.version ?: "?"}")
                            }
                        },
                        onViewRules = { push(RULES_PREFIX + sub.id) },
                        onEdit = {
                            editingSubId = sub.id
                            addUrl = sub.url
                            addError = null
                            showAddSheet = true
                        },
                        onRemove = {
                            RuleStore.clearCache(ctx, sub.id)
                            scope.launch {
                                val list = withContext(Dispatchers.IO) {
                                    SubscriptionStore.remove(ctx, sub.id)
                                }
                                subscriptions = list
                                stack = arrayListOf(ROUTE_SOURCES)
                            }
                        },
                        bottomInset = bottomInset,
                    )
                }
            }
        }

        // 更新下载进度：浮在底栏正上方，任何页面都能看到
        UpdateDownloadBanner(
            state = downloadState,
            onCancel = {
                Updater.cancelDownload()
                downloadState = null
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = bottomInset),
        )

        Box(modifier = Modifier.align(Alignment.BottomCenter)) {
            BottomNav(
                current = tab,
                onSelect = { navigateTo(routeOf(it)) },
            )
        }

        RewardSheet(visible = showReward, onDismiss = { showReward = false })

        AddSubscriptionSheet(
            visible = showAddSheet,
            isEdit = editingSubId != null,
            url = addUrl,
            onUrlChange = {
                addUrl = it
                addError = null
            },
            error = addError,
            onCancel = {
                showAddSheet = false
                editingSubId = null
            },
            onConfirm = {
                val trimmed = addUrl.trim()
                val editing = editingSubId
                when {
                    !trimmed.startsWith("https://") -> {
                        addError = "地址需要以 https:// 开头"
                    }
                    subscriptions.any { it.url == trimmed && it.id != editing } -> {
                        addError = "这个地址已经添加过了"
                    }
                    editing != null -> {
                        // 改地址：清掉旧缓存，按新地址重新拉；没拉到的先沿用旧规则，不打断使用。
                        val old = subscriptions.firstOrNull { it.id == editing }
                        if (old != null) {
                            val renamed = old.name == hostNameOf(old.url)
                            val updated = old.copy(
                                url = trimmed,
                                name = if (renamed) hostNameOf(trimmed) else old.name,
                                lastError = null,
                            )
                            RuleStore.clearCache(ctx, editing)
                            scope.launch {
                                val list = withContext(Dispatchers.IO) {
                                    SubscriptionStore.upsert(ctx, updated)
                                }
                                val fetched = refresh(updated)
                                persist(list.map { if (it.id == editing) fetched else it })
                                showAddSheet = false
                                editingSubId = null
                            }
                        }
                    }
                    else -> {
                        val sub = RuleSubscription(
                            id = "sub-" + System.currentTimeMillis().toString(36),
                            url = trimmed,
                            name = hostNameOf(trimmed),
                        )
                        scope.launch {
                            val list = withContext(Dispatchers.IO) {
                                SubscriptionStore.upsert(ctx, sub)
                            }
                            val fetched = refresh(sub)
                            persist(list.map { if (it.id == sub.id) fetched else it })
                            showAddSheet = false
                        }
                    }
                }
            },
        )

        ConfirmDialog(
            visible = availableUpdate != null,
            title = "发现新版本 ${availableUpdate?.versionName ?: ""}",
            message = (availableUpdate?.notes ?: "")
                .ifBlank { "有新版本可用，是否下载并安装？" },
            confirmLabel = "下载并安装",
            onConfirm = {
                val rel = availableUpdate
                availableUpdate = null
                if (rel != null) {
                    downloadState = Updater.DownloadResult.Progress(0L, -1L)
                    scope.launch {
                        Updater.download(ctx, rel) { result ->
                            downloadState = result
                            when (result) {
                                is Updater.DownloadResult.Done -> {
                                    // 下载完成，自动拉起安装界面；清掉进度状态
                                    Updater.install(ctx, result.uri)
                                    downloadState = null
                                }
                                is Updater.DownloadResult.Failed -> {
                                    toast(ctx, result.reason)
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            },
            onDismiss = { availableUpdate = null },
        )

    }
}
