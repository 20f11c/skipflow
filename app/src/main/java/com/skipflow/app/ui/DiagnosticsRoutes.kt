package com.skipflow.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.skipflow.app.accessibility.AutoPlayAccessibilityService
import com.skipflow.app.ui.settings.DiagnosticsScreen
import com.skipflow.app.ui.settings.LogScreen
import com.skipflow.app.ui.vm.DiagnosticsViewModel
import com.skipflow.app.ui.vm.LogViewModel
import com.skipflow.app.util.openNotificationSettings
import com.skipflow.app.util.requestIgnoreBattery

@Composable
fun DiagnosticsRoute(
    bottomInset: Dp,
    onBack: () -> Unit,
    vm: DiagnosticsViewModel = viewModel(),
) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { vm.poll() }
    val state = vm.state
    DiagnosticsScreen(
        state = state,
        onBack = onBack,
        onOpenA11y = { AutoPlayAccessibilityService.openSettings(ctx) },
        onOpenBattery = { requestIgnoreBattery(ctx) },
        onOpenNotifications = { openNotificationSettings(ctx) },
        onScan = { vm.scanOnce() },
        bottomInset = bottomInset,
    )
}

@Composable
fun LogRoute(
    bottomInset: Dp,
    onBack: () -> Unit,
    vm: LogViewModel = viewModel(),
) {
    LaunchedEffect(Unit) { vm.poll() }
    val s = vm.uiState
    LogScreen(
        enabled = s.enabled,
        entries = s.entries,
        total = s.total,
        bytes = s.bytes,
        keyword = vm.keyword,
        levelIndex = vm.levelIndex,
        limit = vm.limit,
        maxAgeDays = com.skipflow.app.data.LogRepository.retentionDays,
        levelLabels = LogViewModel.LEVEL_LABELS,
        onKeywordChange = { vm.onKeywordChange(it) },
        onLevelChange = { vm.setLevel(it) },
        onLoadMore = { vm.loadMore() },
        onToggle = { vm.setEnabled(it) },
        onCopy = { vm.copy() },
        onShare = { vm.share() },
        onClear = { vm.clear() },
        onBack = onBack,
        bottomInset = bottomInset,
    )
}
