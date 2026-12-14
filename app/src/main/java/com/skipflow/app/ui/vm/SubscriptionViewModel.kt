package com.skipflow.app.ui.vm

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.skipflow.app.data.RuleRepository
import com.skipflow.app.rules.RuleEngine
import com.skipflow.app.rules.RuleOverride
import com.skipflow.app.rules.RuleOverrideStore
import com.skipflow.app.rules.RulePackage
import com.skipflow.app.rules.RuleSubscription
import com.skipflow.app.rules.RuleSwitchStore
import com.skipflow.app.util.hostNameOf
import com.skipflow.app.util.toast
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * 订阅相关的一揽子业务状态。
 *
 * 原来这些逻辑散落在 MainActivity 的 7 个 handler 闭包里（使用 `scope.launch`、
 * 直接读写 SharedPreferences、直接拼 toast 文案）。现在 ViewModel 负责
 * 业务动作与提示，订阅页/详情页/规则编辑页共享同一个真相源 [RuleRepository]。
 */
class SubscriptionViewModel(app: Application) : AndroidViewModel(app) {

    val subscriptions: StateFlow<List<RuleSubscription>> = RuleRepository.subscriptions
    val packages: StateFlow<Map<String, RulePackage?>> = RuleRepository.packages
    val pendingUpdates: StateFlow<Map<String, String>> = RuleRepository.pendingUpdates
    val checkingAll: StateFlow<Boolean> = RuleRepository.checkingAll
    val checkingOne: StateFlow<Boolean> = RuleRepository.checkingOne

    var switchVersion by mutableStateOf(0)
        private set
    /** 规则覆盖被改动后自增，规则页据此重新读取。 */
    var overrideVersion by mutableStateOf(0)
        private set

    /** 添加/编辑订阅弹层。 */
    var showAddSheet by mutableStateOf(false)
        private set
    var editingSubId by mutableStateOf<String?>(null)
        private set
    var addUrl by mutableStateOf("")
        private set
    var addError by mutableStateOf<String?>(null)
        private set

    val isEditing: Boolean get() = editingSubId != null

    init {
        RuleRepository.ensureInitialized(app)
    }

    fun switchStates(subId: String): Map<String, Boolean> {
        // 读 switchVersion 只是为了让调用方在开关变化后重组（与旧实现一致）。
        switchVersion
        val app = getApplication<Application>()
        val sws = packages.value[subId]?.switches ?: return emptyMap()
        return sws.associate {
            it.id to RuleSwitchStore.isOn(app, RuleSwitchStore.keyOf(subId, it.id), it.defaultOn)
        }
    }

    fun isSwitchOn(subId: String, switchId: String, defaultOn: Boolean): Boolean =
        RuleSwitchStore.isOn(
            getApplication<Application>(),
            RuleSwitchStore.keyOf(subId, switchId),
            defaultOn,
        )

    fun setSwitch(subId: String, switchId: String, on: Boolean) {
        RuleSwitchStore.setOn(getApplication<Application>(), RuleSwitchStore.keyOf(subId, switchId), on)
        switchVersion++
    }

    fun setEnabled(sub: RuleSubscription, enabled: Boolean) =
        RuleRepository.updateEnabled(getApplication<Application>(), sub, enabled)

    fun setAutoUpdate(sub: RuleSubscription, on: Boolean) =
        RuleRepository.updateAutoUpdate(getApplication<Application>(), sub, on)

    fun refreshAll() {
        val app = getApplication<Application>()
        RuleRepository.checkAll(app) { toast(app, "全部已是最新") }
    }

    fun update(sub: RuleSubscription) {
        val app = getApplication<Application>()
        RuleRepository.update(app, sub) { updated ->
            toast(app, "已更新到 v${updated.version ?: "?"}")
        }
    }

    fun retry(sub: RuleSubscription) = RuleRepository.retry(getApplication<Application>(), sub)

    fun restoreOfficial() = RuleRepository.restoreOfficial(getApplication<Application>())

    fun checkOne(sub: RuleSubscription) {
        val app = getApplication<Application>()
        RuleRepository.checkOne(app, sub) { result ->
            result.fold(
                onSuccess = { remote ->
                    if (remote.hasUpdate) toast(app, "有新版本 v${remote.version}")
                    else toast(app, "已是最新")
                },
                onFailure = { e -> toast(app, e.message ?: "检查失败") },
            )
        }
    }

    fun remove(sub: RuleSubscription, onRemoved: () -> Unit) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            RuleRepository.remove(app, sub.id)
            onRemoved()
        }
    }

    // ------------------------------------------------------------ 添加/编辑

    fun openAdd() {
        editingSubId = null
        addUrl = ""
        addError = null
        showAddSheet = true
    }

    fun openEdit(sub: RuleSubscription) {
        editingSubId = sub.id
        addUrl = sub.url
        addError = null
        showAddSheet = true
    }

    /** 按订阅 id 打开编辑弹层（详情页回调只拿得到 id）。 */
    fun openEditId(subId: String) {
        subscriptions.value.firstOrNull { it.id == subId }?.let { openEdit(it) }
    }

    fun onUrlChange(value: String) {
        addUrl = value
        addError = null
    }

    fun cancelAdd() {
        showAddSheet = false
        editingSubId = null
    }

    /** 确认添加/编辑：校验 → 落库 → 拉取 → 关闭弹层。与旧逻辑逐条一致。 */
    fun confirmAdd() {
        val app = getApplication<Application>()
        val trimmed = addUrl.trim()
        val editing = editingSubId
        val subs = subscriptions.value
        when {
            !trimmed.startsWith("https://") -> {
                addError = "地址需要以 https:// 开头"
            }
            subs.any { it.url == trimmed && it.id != editing } -> {
                addError = "这个地址已经添加过了"
            }
            editing != null -> {
                val old = subs.firstOrNull { it.id == editing } ?: return
                val renamed = old.name == hostNameOf(old.url)
                val updated = old.copy(
                    url = trimmed,
                    name = if (renamed) hostNameOf(trimmed) else old.name,
                    lastError = null,
                )
                viewModelScope.launch {
                    RuleRepository.upsertAndFetch(app, updated, clearCache = true)
                    showAddSheet = false
                    editingSubId = null
                }
            }
            else -> {
                val sub = RuleSubscription(
                    id = "sub-" + System.currentTimeMillis().toString(36),
                    url = trimmed,
                    name = hostNameOf(trimmed),
                )
                viewModelScope.launch {
                    RuleRepository.upsertAndFetch(app, sub)
                    showAddSheet = false
                }
            }
        }
    }

    // ------------------------------------------------------------ 规则覆盖

    fun loadOverrides(subId: String): Map<String, RuleOverride> =
        RuleOverrideStore.load(getApplication<Application>(), subId)

    fun saveOverride(
        subId: String,
        ruleId: String,
        anyWords: List<String>,
        regexWords: List<String>,
    ) {
        val app = getApplication<Application>()
        val next = RuleOverrideStore.load(app, subId).toMutableMap().apply {
            put(ruleId, RuleOverride(any = anyWords, regex = regexWords))
        }
        RuleOverrideStore.save(app, subId, next)
        overrideVersion++
        RuleEngine.invalidate()
        toast(app, "规则已保存")
    }

    fun resetOverrides(subId: String) {
        val app = getApplication<Application>()
        RuleOverrideStore.clear(app, subId)
        overrideVersion++
        RuleEngine.invalidate()
        toast(app, "已恢复原始规则")
    }
}
