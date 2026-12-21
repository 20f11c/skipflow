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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.skipflow.app.R
import com.skipflow.app.AppSettings
import com.skipflow.app.BuildConfig
import com.skipflow.app.DevLog
import com.skipflow.app.accessibility.A11yState
import com.skipflow.app.accessibility.AutoPlayAccessibilityService
import com.skipflow.app.rules.RuleEngine
import com.skipflow.app.rules.RuleOverrideStore
import com.skipflow.app.rules.RulePackage
import com.skipflow.app.rules.RuleStore
import com.skipflow.app.rules.RuleSubscription
import com.skipflow.app.rules.StatsStore
import com.skipflow.app.state.SubscriptionController
import com.skipflow.app.ui.components.AppIcons
import com.skipflow.app.ui.components.StatusGlyphState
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
import com.skipflow.app.ui.subscribe.SourceManagerScreen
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
    var stack by rememberSaveable {
        val initialRoute = routeFor(initialExtra)
        val initialStack = if (
            initialRoute == ROUTE_HOME || initialRoute == ROUTE_SOURCES || initialRoute == ROUTE_SETTINGS
        ) {
            arrayListOf(initialRoute)
        } else {
            arrayListOf(ROUTE_HOME, initialRoute)
        }
        mutableStateOf(initialStack)
    }
    val route = stack.last()
    val tab = tabOf(route)

    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            tick++
        }
    }
    // 统计与最近活动用 2 秒节拍刷新：原来 statsTick 声明后从未自增（死状态），
    // 而 statsRows 等又把每秒的 tick 放进 key，等于每秒查一次 SQLite。
    // 现在让 statsTick 跟随每两拍变化，既修好「最近活动永不刷新」，又把查询频率降到设计值。
    val statsTick = tick / 2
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
    val scope = rememberCoroutineScope()
    val subs = remember(ctx.applicationContext) {
        SubscriptionController(ctx.applicationContext, scope)
    }
    val subscriptions = subs.subscriptions
    val packages = subs.packages
    val pendingUpdates = subs.pendingUpdates
    val checkingAll = subs.checkingAll
    val checkingOne = subs.checkingOne
    val pinnedSourceId = subs.pinnedSourceId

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

    var showAddSheet by remember { mutableStateOf(false) }
    var editingSubId by remember { mutableStateOf<String?>(null) }
    var addUrl by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf<String?>(null) }
    var ruleOverridesVersion by remember { mutableIntStateOf(0) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<Updater.Release?>(null) }
    // 应用内下载状态：null = 没在下载；非 null = 正在下载/完成/失败
    var downloadState by remember { mutableStateOf<Updater.DownloadResult?>(null) }
    var downloadSession by remember { mutableIntStateOf(0) }
    var showReward by remember { mutableStateOf(false) }
    var devLogEnabled by remember { mutableStateOf(DevLog.isEnabled(ctx)) }
    var logCount by remember { mutableLongStateOf(0L) }

    val enabledCount = subscriptions.count { it.enabled }
    val hasEnabledSources = enabledCount > 0
    val homeStatus = when {
        !targetInstalled -> StatusGlyphState.Blocked
        !hasEnabledSources -> StatusGlyphState.Paused
        a11yConnected -> StatusGlyphState.Running
        else -> StatusGlyphState.Paused
    }
    val running = homeStatus == StatusGlyphState.Running
    val p = LocalPalette.current

    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val isPrimaryRoute = route == ROUTE_HOME || route == ROUTE_SOURCES || route == ROUTE_SETTINGS
    val showBottomNav = stack.size <= 1 && isPrimaryRoute
    // 根 tab 为悬浮 dock 留空间；二级页只留系统导航栏与内容呼吸区。
    val bottomInset = if (showBottomNav) 64.dp + 14.dp + navInset + 8.dp else navInset + 16.dp

    val statsRows = remember(statsTick) { StatsStore.todayRows(ctx) }
    // 最近活动 = 最近日志（方案 §5.1 第 5 项）。只取信息级以上，避免被调试日志淹没。
    // 首页「最近活动」跟随 2 秒的 statsTick，且只在首页查询。
    val recentLogLines = remember(statsTick, route) {
        if (route != ROUTE_HOME) emptyList()
        else DevLog.query(limit = 12, minLevel = 'I', keyword = "[scan]")
            .asSequence()
            // [a11y] 镜像记录不带 [scan]，因此首页只查询 scan 类日志。
            .mapNotNull { entry ->
                val raw = entry.message.lineSequence().firstOrNull()?.trim().orEmpty()
                if (raw.isBlank()) return@mapNotNull null
                val category = Regex("^\\[([^]]+)]\\s*").find(raw)?.groupValues?.getOrNull(1)
                val body = raw.replaceFirst(Regex("^\\[[^]]+]\\s*"), "").trim()
                if (!category.equals("scan", ignoreCase = true)) return@mapNotNull null
                val summary = when {
                    body.startsWith("已执行:") ->
                        ctx.getString(R.string.home_activity_skipped, body.substringAfter(':').trim())
                    body == "动作执行失败" -> ctx.getString(R.string.home_activity_failed)
                    else -> return@mapNotNull null
                }
                "${relativeTime(entry.at)} · $summary"
            }
            .take(3)
            .toList()
    }
    val dailyTotals = remember(statsTick) { StatsStore.dailyTotals(ctx) }
    val totalToday = dailyTotals.lastOrNull() ?: 0
    val lastAt = remember(statsTick) { StatsStore.lastAt(ctx) }

    val homeSubtitle = when {
        !targetInstalled -> stringResource(R.string.state_no_target)
        !hasEnabledSources -> stringResource(R.string.rule_summary_none)
        a11yConnected -> stringResource(R.string.home_caption_connected, enabledCount)
        !a11yEnabledInSettings -> stringResource(R.string.state_a11y_off)
        else -> stringResource(R.string.state_running_waiting_a11y)
    }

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

    // 启动：种下默认订阅、加载缓存、补齐空缓存并静默检查可自动更新的源。
    LaunchedEffect(Unit) { subs.bootstrap() }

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
                status = homeStatus,
                subtitle = homeSubtitle,
                permissions = listOf(
                    PermissionRow(
                        title = stringResource(R.string.perm_battery),
                        subtitle = null,
                        value = if (batteryOk) {
                            stringResource(R.string.common_allowed)
                        } else {
                            stringResource(R.string.common_denied)
                        },
                        ok = batteryOk,
                        onClick = { requestIgnoreBattery(ctx) },
                    ),
                    PermissionRow(
                        title = stringResource(R.string.perm_notifications),
                        subtitle = null,
                        value = if (notificationsOk) {
                            stringResource(R.string.common_enabled)
                        } else {
                            stringResource(R.string.common_disabled)
                        },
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
                        ms < 0 -> ctx.getString(R.string.metric_no_data)
                        ms < 1000 -> "${ms}ms"
                        else -> String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)
                    }
                },
                weeklyCounts = dailyTotals,
                statsFootnote = buildString {
                    append(ctx.getString(R.string.stats_today_count, totalToday))
                    // 原来写的是「上次续播」—— 不准确：StatsStore.lastAt 记录的是
                    // **任意动作**的最后时间，跳过广告也算，不只是续播。
                    if (lastAt > 0) {
                        append(
                            ctx.getString(
                                R.string.stats_last_action,
                                relativeTime(lastAt),
                            ),
                        )
                    }
                },
                ruleSummary = if (enabledCount > 0) {
                    ctx.getString(R.string.rule_summary_enabled, enabledCount)
                } else {
                    ctx.getString(R.string.rule_summary_none)
                },
                ruleStatus = subscriptions.firstOrNull()?.let { sub ->
                    ctx.getString(R.string.subscribe_last_checked, relativeTime(sub.lastCheckedAt))
                } ?: ctx.getString(R.string.rule_go_subscribe),
                recentActivity = recentLogLines,
                onOpenSources = { push(ROUTE_SOURCES) },
                onOpenLog = { push(ROUTE_LOG) },
                onStatusClick = { AutoPlayAccessibilityService.openSettings(ctx) },
                bottomInset = bottomInset,
                a11yConnected = a11yConnected,
                statusActionLabel = if (targetInstalled && !hasEnabledSources) {
                    stringResource(R.string.rule_go_subscribe)
                } else {
                    null
                },
                onStatusAction = if (targetInstalled && !hasEnabledSources) {
                    { navigateTo(ROUTE_SOURCES) }
                } else {
                    null
                },
            )

            route == ROUTE_SOURCES -> SubscribeScreen(
                subscriptions = subscriptions,
                // 内联开关需要每个源的规则包与开关状态
                packages = packages,
                switchStates = remember(subscriptions, subs.switchRevision, packages) {
                    subscriptions.associate { sub -> sub.id to subs.switchStates(sub.id) }
                },
                onSwitchChange = { sub, switchId, on ->
                    subs.setSwitchState(sub.id, switchId, on)
                },
                checking = checkingAll,
                pendingUpdates = pendingUpdates,
                // 「全部检查」只报告，不落盘：有更新的源会在行内出现「更新到 vX」
                onRefreshAll = { subs.checkAll() },
                // 用户点「更新到 vX」：这时才真正拉取并落盘
                onUpdate = { sub -> subs.update(sub) },
                onAdd = {
                    editingSubId = null
                    addUrl = ""
                    addError = null
                    showAddSheet = true
                },
                onToggle = { sub, on ->
                    subs.setEnabled(sub, on)
                },
                onOpen = { sub -> push(DETAIL_PREFIX + sub.id) },
                lastCheckedText = relativeTime(subscriptions.maxOfOrNull { it.lastCheckedAt } ?: 0L),
                onRestoreOfficial = { subs.restoreOfficial() },
                onRetry = { sub -> subs.retry(sub) },
                bottomInset = bottomInset,
                pinnedId = subs.pinnedId,
                onOpenManager = { push(ROUTE_SOURCES_ALL) },
            )

            route == ROUTE_SOURCES_ALL -> SourceManagerScreen(
                subscriptions = subscriptions,
                packages = packages,
                checking = checkingAll,
                pendingUpdates = pendingUpdates,
                onBack = { pop() },
                onAdd = {
                    editingSubId = null
                    addUrl = ""
                    addError = null
                    showAddSheet = true
                },
                onToggle = { sub, on ->
                    subs.setEnabled(sub, on)
                },
                onOpen = { sub -> push(DETAIL_PREFIX + sub.id) },
                onRetry = { sub -> subs.retry(sub) },
                onUpdate = { sub -> subs.update(sub) },
                onBulkToggle = { ids, on ->
                    subs.setBulkEnabled(ids, on)
                },
                onBulkCheck = { ids -> subs.checkSelected(ids) },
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
                            is Updater.CheckResult.Latest ->
                                toast(ctx, ctx.getString(R.string.toast_up_to_date))
                            is Updater.CheckResult.Failed ->
                                toast(ctx, ctx.getString(R.string.toast_check_failed, r.reason))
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
                    toast(ctx, ctx.getString(R.string.toast_defaults_restored))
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
                    } ?: toast(ctx, ctx.getString(R.string.toast_service_not_connected))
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
                            toast(ctx, ctx.getString(R.string.toast_rules_saved))
                        },
                        onResetAll = {
                            RuleOverrideStore.clear(ctx, sub.id)
                            ruleOverridesVersion++
                            RuleEngine.invalidate()
                            toast(ctx, ctx.getString(R.string.toast_rules_restored))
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
                        toast(ctx, ctx.getString(R.string.toast_logs_copied))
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
                    toast(ctx, ctx.getString(R.string.toast_logs_cleared))
                },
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
                            subs.setEnabled(sub, on)
                        },
                        onAutoUpdateChange = { on ->
                            subs.setAutoUpdate(sub, on)
                        },
                        switchStates = remember(sub.id, subs.switchRevision, packages[sub.id]) {
                            subs.switchStates(sub.id)
                        },
                        onSwitchChange = { switchId, on ->
                            subs.setSwitchState(sub.id, switchId, on)
                        },
                        pendingVersion = subs.pendingUpdates[sub.id],
                        // 详情页检查同样只报告；更新走下面的 onUpdate
                        onCheckNow = { subs.checkOne(sub) },
                        onUpdate = { subs.update(sub) },
                        onViewRules = { push(RULES_PREFIX + sub.id) },
                        onEdit = {
                            editingSubId = sub.id
                            addUrl = sub.url
                            addError = null
                            showAddSheet = true
                        },
                        onRemove = {
                            subs.remove(sub) {
                                stack = arrayListOf(ROUTE_SOURCES)
                            }
                        },
                        bottomInset = bottomInset,
                        pinned = subs.pinnedSourceId == sub.id,
                        onPinToggle = { subs.togglePinned(sub.id) },
                        targetGranted = remember(sub.id, subs.switchRevision, packages[sub.id]) {
                            subs.isTargetGranted(sub)
                        },
                        targetPackage = subs.targetPackageOf(sub),
                        onGrantTarget = { subs.grantTarget(sub) },
                        onRevokeTarget = { subs.revokeTarget(sub) },
                    )
                }
            }
        }

        // 更新下载进度：浮在底栏正上方，任何页面都能看到
        UpdateDownloadBanner(
            state = downloadState,
            onCancel = {
                downloadSession += 1
                Updater.cancelDownload()
                downloadState = null
            },
            onDismiss = {
                downloadSession += 1
                downloadState = null
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = bottomInset),
        )

        if (showBottomNav) {
            Box(modifier = Modifier.align(Alignment.BottomCenter)) {
                BottomNav(
                    current = tab,
                    onSelect = { navigateTo(routeOf(it)) },
                )
            }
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
                subs.submitSubscription(
                    url = addUrl,
                    editingId = editingSubId,
                    onError = { addError = it },
                    onDone = {
                        showAddSheet = false
                        editingSubId = null
                    },
                )
            },
        )

        ConfirmDialog(
            visible = availableUpdate != null,
            title = stringResource(
                R.string.update_dialog_title,
                availableUpdate?.versionName ?: "",
            ),
            message = (availableUpdate?.notes ?: "")
                .ifBlank { stringResource(R.string.update_dialog_message) },
            confirmLabel = stringResource(R.string.update_dialog_confirm),
            onConfirm = {
                val rel = availableUpdate
                availableUpdate = null
                if (rel != null) {
                    val session = downloadSession + 1
                    downloadSession = session
                    downloadState = Updater.DownloadResult.Progress(0L, -1L)
                    scope.launch {
                        Updater.download(ctx, rel) { result ->
                            if (session != downloadSession) return@download
                            downloadState = com.skipflow.app.updater.resolveDownloadBannerState(
                                current = downloadState,
                                event = result,
                                eventSession = session,
                                activeSession = downloadSession,
                            )
                            when (result) {
                                is Updater.DownloadResult.Done -> {
                                    // 下载完成，自动拉起安装界面；清掉进度状态
                                    Updater.install(ctx, result.uri)
                                }
                                is Updater.DownloadResult.Failed -> {
                                    toast(ctx, result.reason)
                                }
                                is Updater.DownloadResult.Cancelled,
                                is Updater.DownloadResult.Progress -> Unit
                            }
                        }
                    }
                }
            },
            onDismiss = { availableUpdate = null },
        )

    }
}
