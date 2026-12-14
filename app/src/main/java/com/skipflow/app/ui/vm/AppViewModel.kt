package com.skipflow.app.ui.vm

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.skipflow.app.updater.Updater
import com.skipflow.app.ui.theme.ThemeMode
import com.skipflow.app.ui.theme.currentThemeMode
import com.skipflow.app.ui.theme.saveThemeMode
import com.skipflow.app.util.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 应用级状态：主题、应用更新、赞赏弹层。
 *
 * 原来这些状态都写在 MainActivity 的 RootApp 里，Activity 一重组就散落成
 * 一堆 remember 变量。挪到 ViewModel 后屏幕旋转/重建也能保留，
 * 更新下载的过程也不会因为重组而中断。
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {

    var themeMode by mutableStateOf<ThemeMode>(currentThemeMode(app))
        private set

    /** 应用自更新：检查结果与下载状态。 */
    var checkingUpdate by mutableStateOf(false)
        private set
    var availableUpdate by mutableStateOf<Updater.Release?>(null)
        private set
    var downloadState by mutableStateOf<Updater.DownloadResult?>(null)
        private set

    var showReward by mutableStateOf(false)

    init {
        // 启动静默检查更新（10 分钟内重复启动跳过）。失败不打扰用户。
        viewModelScope.launch {
            if (Updater.shouldAutoCheck(app)) {
                when (val r = Updater.check(app)) {
                    is Updater.CheckResult.Update -> availableUpdate = r.release
                    else -> Unit
                }
            }
        }
    }

    /** 外观切换：落盘并立即重组。只重建 Compose，不碰无障碍服务。 */
    fun onThemeModeChange(mode: ThemeMode) {
        saveThemeMode(getApplication<Application>(), mode)
        themeMode = mode
    }

    /** 设置页「应用更新」：手动检查，失败要把原因告诉用户。 */
    fun checkUpdateManually() {
        checkingUpdate = true
        viewModelScope.launch {
            when (val r = Updater.check(getApplication<Application>())) {
                is Updater.CheckResult.Update -> availableUpdate = r.release
                is Updater.CheckResult.Latest -> toast(getApplication<Application>(), "已是最新版本")
                is Updater.CheckResult.Failed -> toast(getApplication<Application>(), "检查失败：${r.reason}")
            }
            checkingUpdate = false
        }
    }

    fun dismissUpdateDialog() {
        availableUpdate = null
    }

    /**
     * 用户确认下载更新：下载回调在 IO 线程，状态更新切回主线程。
     * 完成后自动拉起系统安装界面，并清空进度条。
     */
    fun confirmDownload() {
        val rel = availableUpdate ?: return
        availableUpdate = null
        downloadState = Updater.DownloadResult.Progress(0L, -1L)
        val app = getApplication<Application>()
        viewModelScope.launch {
            Updater.download(app, rel) { result ->
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    downloadState = result
                    when (result) {
                        is Updater.DownloadResult.Done -> {
                            Updater.install(app, result.uri)
                            downloadState = null
                        }
                        is Updater.DownloadResult.Failed -> toast(app, result.reason)
                        is Updater.DownloadResult.Progress -> Unit
                    }
                }
            }
        }
    }

    fun cancelDownload() {
        Updater.cancelDownload()
        downloadState = null
    }
}
