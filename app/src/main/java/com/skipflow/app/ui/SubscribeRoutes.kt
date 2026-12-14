package com.skipflow.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.skipflow.app.ui.components.AppIcons
import com.skipflow.app.ui.settings.AdaptedApp
import com.skipflow.app.ui.settings.SettingsScreen
import com.skipflow.app.ui.subscribe.RulesScreen
import com.skipflow.app.ui.subscribe.SubscribeScreen
import com.skipflow.app.ui.subscribe.SubscriptionDetailScreen
import com.skipflow.app.ui.theme.ThemeMode
import com.skipflow.app.ui.vm.SubscriptionViewModel
import com.skipflow.app.BuildConfig
import com.skipflow.app.util.openUrl
import com.skipflow.app.util.relativeTime

/**
 * 订阅域的路由壳：只做「ViewModel 状态 → 页面参数」的映射。
 *
 * 页面 Composable 保持纯参数接口，不访问存储；所有业务动作都走 ViewModel。
 */

@Composable
fun SubscribeRoute(
    bottomInset: Dp,
    onOpenDetail: (String) -> Unit,
    vm: SubscriptionViewModel = viewModel(),
) {
    val subscriptions by vm.subscriptions.collectAsStateWithLifecycle()
    val packages by vm.packages.collectAsStateWithLifecycle()
    val pendingUpdates by vm.pendingUpdates.collectAsStateWithLifecycle()
    val checkingAll by vm.checkingAll.collectAsStateWithLifecycle()
    // 开关状态在 switchVersion 变化后重新读取（与旧实现一致）。
    val switchStates = remember(subscriptions, vm.switchVersion, packages) {
        subscriptions.associate { sub -> sub.id to vm.switchStates(sub.id) }
    }

    SubscribeScreen(
        subscriptions = subscriptions,
        packages = packages,
        switchStates = switchStates,
        onSwitchChange = { sub, switchId, on -> vm.setSwitch(sub.id, switchId, on) },
        checking = checkingAll,
        pendingUpdates = pendingUpdates,
        onRefreshAll = { vm.refreshAll() },
        onUpdate = { sub -> vm.update(sub) },
        onAdd = { vm.openAdd() },
        onToggle = { sub, on -> vm.setEnabled(sub, on) },
        onOpen = { sub -> onOpenDetail(sub.id) },
        lastCheckedText = relativeTime(subscriptions.maxOfOrNull { it.lastCheckedAt } ?: 0L),
        onRestoreOfficial = { vm.restoreOfficial() },
        onRetry = { sub -> vm.retry(sub) },
        bottomInset = bottomInset,
    )
}

@Composable
fun SubscriptionDetailRoute(
    subId: String,
    bottomInset: Dp,
    onBack: () -> Unit,
    onViewRules: () -> Unit,
    onRemoved: () -> Unit,
    vm: SubscriptionViewModel = viewModel(),
) {
    val subscriptions by vm.subscriptions.collectAsStateWithLifecycle()
    val packages by vm.packages.collectAsStateWithLifecycle()
    val pendingUpdates by vm.pendingUpdates.collectAsStateWithLifecycle()
    val checkingOne by vm.checkingOne.collectAsStateWithLifecycle()

    val sub = subscriptions.firstOrNull { it.id == subId }
    if (sub == null) {
        LaunchedEffect(subId) { onBack() }
        return
    }
    val pkg = packages[sub.id]
    val switchStates = remember(sub.id, vm.switchVersion, pkg) {
        vm.switchStates(sub.id)
    }

    SubscriptionDetailScreen(
        sub = sub,
        pkg = pkg,
        checking = checkingOne,
        onBack = onBack,
        onToggle = { on -> vm.setEnabled(sub, on) },
        onAutoUpdateChange = { on -> vm.setAutoUpdate(sub, on) },
        onCheckNow = { vm.checkOne(sub) },
        pendingVersion = pendingUpdates[sub.id],
        onUpdate = { vm.update(sub) },
        switchStates = switchStates,
        onSwitchChange = { switchId, on -> vm.setSwitch(sub.id, switchId, on) },
        onViewRules = onViewRules,
        onEdit = { vm.openEdit(sub) },
        onRemove = {
            vm.remove(sub) {
                onRemoved()
            }
        },
        bottomInset = bottomInset,
    )
}

@Composable
fun RulesRoute(
    subId: String,
    bottomInset: Dp,
    onBack: () -> Unit,
    vm: SubscriptionViewModel = viewModel(),
) {
    val subscriptions by vm.subscriptions.collectAsStateWithLifecycle()
    val packages by vm.packages.collectAsStateWithLifecycle()
    val sub = subscriptions.firstOrNull { it.id == subId }
    if (sub == null) {
        LaunchedEffect(subId) { onBack() }
        return
    }
    val pkg = packages[sub.id]
    // overrideVersion 参与 key：保存/恢复后重新读取覆盖。
    val overrides = remember(sub.id, vm.overrideVersion) { vm.loadOverrides(sub.id) }
    RulesScreen(
        subName = sub.name,
        pkg = pkg,
        overrides = overrides,
        onBack = onBack,
        onSave = { ruleId, anyWords, regexWords ->
            vm.saveOverride(sub.id, ruleId, anyWords, regexWords)
        },
        onResetAll = { vm.resetOverrides(sub.id) },
        bottomInset = bottomInset,
    )
}

@Composable
fun SettingsRoute(
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    bottomInset: Dp,
    onOpenRules: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenReward: () -> Unit,
    onResetDefaults: () -> Unit,
    checkingUpdate: Boolean,
    onCheckUpdate: () -> Unit,
    vm: SubscriptionViewModel = viewModel(),
) {
    val ctx = LocalContext.current
    val packages by vm.packages.collectAsStateWithLifecycle()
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
    SettingsScreen(
        themeMode = themeMode,
        onThemeModeChange = onThemeModeChange,
        onOpenRules = onOpenRules,
        onOpenDiagnostics = onOpenDiagnostics,
        onCheckUpdate = onCheckUpdate,
        checkingUpdate = checkingUpdate,
        versionName = runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        }.getOrNull() ?: BuildConfig.VERSION_NAME,
        adaptedApps = adaptedApps,
        onOpenReward = onOpenReward,
        developer = "@20f11c",
        repository = "https://github.com/20f11c/skipflow",
        onOpenDeveloper = { openUrl(ctx, "https://github.com/20f11c") },
        onOpenRepository = { openUrl(ctx, "https://github.com/20f11c/skipflow") },
        onResetDefaults = onResetDefaults,
        bottomInset = bottomInset,
    )
}
