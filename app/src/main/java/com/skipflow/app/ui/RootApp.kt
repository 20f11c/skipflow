package com.skipflow.app.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.skipflow.app.data.SettingsRepository
import com.skipflow.app.ui.home.HomeRoute
import com.skipflow.app.updater.Updater
import com.skipflow.app.ui.kit.BottomNav
import com.skipflow.app.ui.kit.ConfirmDialog
import com.skipflow.app.ui.navigation.NavState
import com.skipflow.app.ui.navigation.Routes
import com.skipflow.app.ui.navigation.rememberNavState
import com.skipflow.app.ui.settings.RewardSheet
import com.skipflow.app.ui.subscribe.AddSubscriptionSheet
import com.skipflow.app.ui.theme.AppSpace
import com.skipflow.app.ui.theme.AppType
import com.skipflow.app.ui.theme.LocalPalette
import com.skipflow.app.ui.theme.ThemeMode
import com.skipflow.app.ui.vm.AppViewModel
import com.skipflow.app.ui.vm.SubscriptionViewModel
import com.skipflow.app.util.toast

/**
 * 应用根节点：只负责路由分发、底部导航与全局弹层。
 *
 * 旧版这个函数有 700 多行，把订阅拉取、更新检查、日志导出、规则覆盖、
 * 权限查询都写在组合函数里。现在：
 * - 导航栈与路由映射在 [NavState] / [Routes]
 * - 各页业务状态在对应 ViewModel（HomeViewModel / SubscriptionViewModel / ...）
 * - 全局更新与主题状态在 [AppViewModel]
 * - 这里只剩「在哪个路由显示哪个页面」
 */
@Composable
fun RootApp(
    initialExtra: String?,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    appVm: AppViewModel,
    subVm: SubscriptionViewModel = viewModel(),
) {
    val ctx = LocalContext.current
    val nav = rememberNavState(initialExtra)
    val route = nav.route

    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // 56 = 底栏高度，再留一点呼吸；底栏自己处理 navigationBars 内边距
    val bottomInset = 56.dp + navInset + 8.dp

    var rewardVisible by remember { mutableStateOf(false) }

    BackHandler(
        enabled = subVm.showAddSheet || nav.stack.size > 1 || nav.tab != com.skipflow.app.ui.kit.AppTab.Home,
    ) {
        when {
            subVm.showAddSheet -> subVm.cancelAdd()
            nav.pop() -> Unit
            else -> nav.navigateTo(Routes.HOME)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(LocalPalette.current.canvas)) {
        when {
            route == Routes.HOME -> HomeRoute(
                bottomInset = bottomInset,
                onOpenSources = { nav.push(Routes.SOURCES) },
                onOpenLog = { nav.push(Routes.LOG) },
            )

            route == Routes.SOURCES -> SubscribeRoute(
                bottomInset = bottomInset,
                onOpenDetail = { id -> nav.push(Routes.DETAIL_PREFIX + id) },
            )

            route == Routes.SETTINGS -> SettingsRoute(
                themeMode = themeMode,
                onThemeModeChange = onThemeModeChange,
                bottomInset = bottomInset,
                onOpenRules = { nav.push(Routes.SOURCES) },
                onOpenDiagnostics = { nav.push(Routes.DIAG) },
                onOpenReward = { rewardVisible = true },
                onResetDefaults = {
                    SettingsRepository.setA11yMode(ctx, true)
                    toast(ctx, "已恢复默认设置")
                },
                checkingUpdate = appVm.checkingUpdate,
                onCheckUpdate = { appVm.checkUpdateManually() },
            )

            route == Routes.DIAG -> DiagnosticsRoute(
                bottomInset = bottomInset,
                onBack = { nav.pop() },
            )

            route == Routes.LOG -> LogRoute(
                bottomInset = bottomInset,
                onBack = { nav.pop() },
            )

            route.startsWith(Routes.RULES_PREFIX) -> RulesRoute(
                subId = route.removePrefix(Routes.RULES_PREFIX),
                bottomInset = bottomInset,
                onBack = { nav.pop() },
            )

            route.startsWith(Routes.DETAIL_PREFIX) -> {
                val detailId = route.removePrefix(Routes.DETAIL_PREFIX)
                SubscriptionDetailRoute(
                    subId = detailId,
                    bottomInset = bottomInset,
                    onBack = { nav.pop() },
                    onViewRules = { nav.push(Routes.RULES_PREFIX + detailId) },
                    onRemoved = { nav.navigateTo(Routes.SOURCES) },
                )
            }
        }

        // 更新下载进度：浮在底栏正上方，任何页面都能看到
        UpdateDownloadBanner(
            state = appVm.downloadState,
            onCancel = { appVm.cancelDownload() },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = bottomInset),
        )

        Box(modifier = Modifier.align(Alignment.BottomCenter)) {
            BottomNav(
                current = nav.tab,
                onSelect = { nav.navigateTo(Routes.of(it)) },
            )
        }

        RewardSheet(visible = rewardVisible, onDismiss = { rewardVisible = false })

        AddSubscriptionSheet(
            visible = subVm.showAddSheet,
            isEdit = subVm.isEditing,
            url = subVm.addUrl,
            onUrlChange = { subVm.onUrlChange(it) },
            error = subVm.addError,
            onCancel = { subVm.cancelAdd() },
            onConfirm = { subVm.confirmAdd() },
        )

        ConfirmDialog(
            visible = appVm.availableUpdate != null,
            title = "发现新版本 ${appVm.availableUpdate?.versionName ?: ""}",
            message = (appVm.availableUpdate?.notes ?: "")
                .ifBlank { "有新版本可用，是否下载并安装？" },
            confirmLabel = "下载并安装",
            onConfirm = { appVm.confirmDownload() },
            onDismiss = { appVm.dismissUpdateDialog() },
        )
    }
}

/**
 * 更新下载进度浮层：浮在底栏上方，下载中/完成/失败时显示。
 */
@Composable
private fun UpdateDownloadBanner(
    state: Updater.DownloadResult?,
    onCancel: () -> Unit,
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
                        is Updater.DownloadResult.Progress -> "正在下载更新…"
                        is Updater.DownloadResult.Done -> "下载完成，正在安装"
                        is Updater.DownloadResult.Failed -> "下载失败"
                    },
                    style = AppType.heading,
                    color = p.ink,
                    modifier = Modifier.weight(1f),
                )
                if (state is Updater.DownloadResult.Progress) {
                    Text(
                        text = "取消",
                        style = AppType.note,
                        color = p.inkSoft,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onCancel() }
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
                            text = "已下载 ${state.downloaded / 1024} KB",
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
            }
        }
    }
}
