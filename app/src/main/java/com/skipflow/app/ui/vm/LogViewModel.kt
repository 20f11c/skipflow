package com.skipflow.app.ui.vm

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.skipflow.app.data.LogRepository
import com.skipflow.app.util.copyToClipboard
import com.skipflow.app.util.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 运行日志页的业务状态。
 *
 * 原来 LogScreen 自己用 LaunchedEffect 直接调 DevLog/LogDb 查库、导出、分享，
 * 页面组件因此与存储层耦合。现在查询与动作都收敛到这个 ViewModel，
 * 页面只接收一份 UiState。
 */
class LogViewModel(app: Application) : AndroidViewModel(app) {

    data class UiState(
        val entries: List<LogRepository.Entry> = emptyList(),
        val total: Long = 0L,
        val bytes: Long = 0L,
        val enabled: Boolean = false,
    )

    var uiState by mutableStateOf(UiState())
        private set

    var keyword by mutableStateOf("")
        private set
    var levelIndex by mutableStateOf(0)
        private set
    var limit by mutableStateOf(PAGE_SIZE)
        private set

    /**
     * 日志页可见期间的刷新循环（1.5 秒一次）。由日志页 Composable 启动，
     * 离开页面随协程取消，不在后台空转读库。
     */
    suspend fun poll() {
        while (currentCoroutineContext().isActive) {
            reload()
            delay(REFRESH_MS)
        }
    }

    private suspend fun reload() {
        val app = getApplication<Application>()
        val filter = LEVEL_VALUES.getOrNull(levelIndex)
        val kw = keyword.ifBlank { null }
        val lim = limit
        val snapshot = withContext(Dispatchers.IO) {
            val page = LogRepository.page(app, limit = lim, minLevel = filter, keyword = kw)
            UiState(
                entries = page.entries,
                total = page.total,
                bytes = page.bytes,
                enabled = LogRepository.isEnabled(app),
            )
        }
        uiState = snapshot
    }

    private fun reloadLater() {
        viewModelScope.launch { reload() }
    }


    fun onKeywordChange(value: String) {
        keyword = value
        limit = PAGE_SIZE
        reloadLater()
    }

    fun setLevel(index: Int) {
        levelIndex = index
        limit = PAGE_SIZE
        reloadLater()
    }

    fun loadMore() {
        limit += PAGE_SIZE
        reloadLater()
    }

    fun setEnabled(on: Boolean) {
        val app = getApplication<Application>()
        LogRepository.setEnabled(app, on)
        uiState = uiState.copy(enabled = on)
        reloadLater()
    }

    fun copy() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) { LogRepository.exportText(app) }
            copyToClipboard(app, text)
            toast(app, "运行日志已复制")
        }
    }

    fun share() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) { LogRepository.exportText(app) }
            LogRepository.shareText(app, text)
        }
    }

    fun clear() {
        val app = getApplication<Application>()
        LogRepository.clear()
        toast(app, "运行日志已清空")
        reloadLater()
    }

    companion object {
        const val PAGE_SIZE = 200
        const val REFRESH_MS = 1_500L
        val LEVEL_LABELS = listOf("全部", "信息+", "警告+", "错误")
        val LEVEL_VALUES = listOf<Char?>(null, 'I', 'W', 'E')
    }
}
