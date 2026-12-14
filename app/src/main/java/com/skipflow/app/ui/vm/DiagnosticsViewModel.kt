package com.skipflow.app.ui.vm

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.skipflow.app.accessibility.A11yState
import com.skipflow.app.accessibility.AutoPlayAccessibilityService
import com.skipflow.app.ui.settings.DiagState
import com.skipflow.app.util.areNotificationsEnabled
import com.skipflow.app.util.isIgnoringBattery
import com.skipflow.app.util.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 诊断页业务状态。
 *
 * 原来 MainActivity 每秒从 A11yState 拼一份 DiagState 传给页面，
 * 页面再通过回调触发扫描。现在状态归 ViewModel 管，诊断页只读 [state]。
 */
class DiagnosticsViewModel(app: Application) : AndroidViewModel(app) {

    var state by mutableStateOf(initialState(app))
        private set

    var scanning by mutableStateOf(false)
        private set

    /**
     * 诊断页可见期间的刷新循环：连接状态每秒，系统权限 5 秒。
     * 由诊断页 Composable 启动，离开页面随协程取消。
     */
    suspend fun poll() {
        val app = getApplication<Application>()
        var lastSlow = -1L
        while (currentCoroutineContext().isActive) {
            val now = android.os.SystemClock.elapsedRealtime()
            val runtime = readAccessibilityState()
            if (lastSlow < 0 || now - lastSlow >= 5_000L) {
                lastSlow = now
                state = runtime.copy(
                    enabledInSettings = AutoPlayAccessibilityService.isEnabledInSettings(app),
                    batteryOk = isIgnoringBattery(app),
                    notificationsOk = areNotificationsEnabled(app),
                )
            } else {
                // 只刷新 A11yState 部分，系统权限沿用上一次的慢查询结果。
                state = runtime.copy(
                    enabledInSettings = state.enabledInSettings,
                    batteryOk = state.batteryOk,
                    notificationsOk = state.notificationsOk,
                )
            }
            delay(1_000)
        }
    }

    /** 「立即检测」：调用无障碍服务抓一次当前屏幕。 */
    fun scanOnce() {
        val app = getApplication<Application>()
        val service = AutoPlayAccessibilityService.instance
        if (service == null) {
            toast(app, "服务尚未连接")
            return
        }
        scanning = true
        viewModelScope.launch(Dispatchers.Main.immediate) {
            service.scanOnce { msg ->
                A11yState.status = msg
                state = state.copy(status = msg)
                toast(app, msg)
                scanning = false
            }
        }
    }

    private companion object {
        /** 只读内存里的运行状态，不触发任何 Binder / 系统服务查询。 */
        fun readAccessibilityState(): DiagState = DiagState(
            connected = A11yState.connected,
            enabledInSettings = false,
            batteryOk = false,
            notificationsOk = false,
            status = A11yState.status,
            lastAction = A11yState.lastAction,
            foreground = A11yState.foregroundPackage,
            nodeCount = A11yState.lastNodeCount,
            lastText = A11yState.lastText,
        )

        /** 进入诊断页的第一帧就显示真实权限状态（与旧实现首次组合时查询一致）。 */
        fun initialState(app: Application): DiagState = readAccessibilityState().copy(
            enabledInSettings = AutoPlayAccessibilityService.isEnabledInSettings(app),
            batteryOk = isIgnoringBattery(app),
            notificationsOk = areNotificationsEnabled(app),
        )
    }
}
