package com.skipflow.app.state

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.skipflow.app.AppSettings
import com.skipflow.app.R
import com.skipflow.app.rules.RuleEngine
import com.skipflow.app.rules.RulePackage
import com.skipflow.app.rules.RuleStore
import com.skipflow.app.rules.RuleSubscription
import com.skipflow.app.rules.RuleSwitchStore
import com.skipflow.app.rules.SubscriptionStore
import com.skipflow.app.rules.TargetGrantStore
import com.skipflow.app.ui.hostNameOf
import com.skipflow.app.ui.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 订阅数据与操作的状态持有者。
 *
 * 负责订阅列表、已加载规则包、待更新版本、检查/更新流程、置顶来源与持久化。
 * [com.skipflow.app.ui.RootApp] 只负责页面导航、系统状态和界面组装。
 */
@Stable
class SubscriptionController(
    private val ctx: Context,
    private val scope: CoroutineScope,
) {
    var subscriptions by mutableStateOf<List<RuleSubscription>>(emptyList())
        private set
    var packages by mutableStateOf<Map<String, RulePackage?>>(emptyMap())
        private set
    /** subId → 远端新版本。检查只填这里，用户点更新才落盘。 */
    var pendingUpdates by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var checkingAll by mutableStateOf(false)
        private set
    var checkingOne by mutableStateOf(false)
        private set
    var pinnedSourceId by mutableStateOf(AppSettings.pinnedSource(ctx))
        private set
    /** 规则开关的持久化版本号，变化时页面重新读取 [switchStates]。 */
    var switchRevision by mutableIntStateOf(0)
        private set

    /** 当前置顶源；若已被删除则返回 null。 */
    val pinnedId: String?
        get() = pinnedSourceId?.takeIf { id -> subscriptions.any { it.id == id } }

    fun switchStates(subId: String): Map<String, Boolean> {
        val switches = packages[subId]?.switches.orEmpty()
        return RuleSwitchStore.snapshot(ctx, subId, switches)
    }

    /** 启动：种下默认订阅 → 读本地缓存 → 没缓存的静默拉一次，并检查可自动更新的源。 */
    suspend fun bootstrap() {
        val seeded = withContext(Dispatchers.IO) { SubscriptionStore.ensureSeeded(ctx) }
        subscriptions = seeded
        packages = withContext(Dispatchers.IO) {
            seeded.associate { sub ->
                val cached = RuleStore.cached(ctx, sub.id)
                val builtIn = if (sub.id in RuleStore.OFFICIAL_IDS) {
                    RuleStore.builtIn(ctx, sub.id)
                } else {
                    null
                }
                sub.id to RuleStore.preferNewerLocal(cached, builtIn)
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

    /**
     * 拉一个订阅并落库：成功清空 lastError，失败只写 lastError，不动已有版本信息。
     *
     * [forceReplace] 只用于用户修改订阅地址：新源版本号与旧源没有可比性，成功时强制覆盖缓存；
     * 失败时不删旧缓存，旧规则仍然可用。
     */
    private suspend fun refresh(
        sub: RuleSubscription,
        forceReplace: Boolean = false,
    ): RuleSubscription {
        val result = withContext(Dispatchers.IO) {
            RuleStore.fetch(ctx, sub, forceReplace = forceReplace)
        }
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
                    trust = pkg.trust,
                    lastCheckedAt = now,
                    lastError = null,
                )
            },
            onFailure = { err ->
                sub.copy(
                    lastCheckedAt = now,
                    lastError = err.message?.take(60) ?: ctx.getString(R.string.err_update_failed),
                )
            },
        )
    }

    private fun persist(list: List<RuleSubscription>) {
        subscriptions = list
        RuleEngine.invalidate()
        scope.launch(Dispatchers.IO) { SubscriptionStore.save(ctx, list) }
    }

    fun setEnabled(sub: RuleSubscription, on: Boolean) {
        persist(subscriptions.map { if (it.id == sub.id) it.copy(enabled = on) else it })
    }

    fun setAutoUpdate(sub: RuleSubscription, on: Boolean) {
        persist(subscriptions.map { if (it.id == sub.id) it.copy(autoUpdate = on) else it })
    }

    fun setBulkEnabled(ids: Set<String>, on: Boolean) {
        persist(subscriptions.map { if (it.id in ids) it.copy(enabled = on) else it })
    }

    /** 全部检查：只报告不落盘，有更新的源由页面展示「更新到 vX」。 */
    fun checkAll() {
        if (checkingAll) return
        checkingAll = true
        scope.launch {
            try {
                val found = HashMap<String, String>()
                var succeeded = 0
                var failed = 0
                for (sub in subscriptions) {
                    if (!sub.enabled) continue
                    RuleStore.checkOnly(ctx, sub).fold(
                        onSuccess = { remote ->
                            succeeded++
                            if (remote.hasUpdate) found[sub.id] = remote.version
                        },
                        onFailure = { failed++ },
                    )
                }
                pendingUpdates = found
                persist(
                    subscriptions.map {
                        if (it.enabled) it.copy(lastCheckedAt = System.currentTimeMillis()) else it
                    },
                )
                // 失败不能伪装成「全部最新」：只有全部成功且无更新才报最新。
                toastForCheckResult(succeeded, failed, found.isNotEmpty(), R.string.toast_all_up_to_date)
            } finally {
                checkingAll = false
            }
        }
    }

    /** 管理页批量检查；只更新所选来源的待更新版本与检查时间。 */
    fun checkSelected(ids: Set<String>) {
        if (checkingAll || ids.isEmpty()) return
        checkingAll = true
        scope.launch {
            try {
                val found = HashMap<String, String>()
                var succeeded = 0
                var failed = 0
                for (sub in subscriptions) {
                    if (sub.id !in ids || !sub.enabled) continue
                    RuleStore.checkOnly(ctx, sub).fold(
                        onSuccess = { remote ->
                            succeeded++
                            if (remote.hasUpdate) found[sub.id] = remote.version
                        },
                        onFailure = { failed++ },
                    )
                }
                pendingUpdates = pendingUpdates.filterKeys { it !in ids } + found
                persist(
                    subscriptions.map {
                        if (it.id in ids && it.enabled) {
                            it.copy(lastCheckedAt = System.currentTimeMillis())
                        } else {
                            it
                        }
                    },
                )
                toastForCheckResult(succeeded, failed, found.isNotEmpty(), R.string.toast_selected_up_to_date)
            } finally {
                checkingAll = false
            }
        }
    }

    /**
     * 汇总检查结果并给出与真实结果一致的提示。
     * 关键：检查失败绝不能显示成「已是最新」（Kimi优化方案 §3.5）。
     */
    private fun toastForCheckResult(succeeded: Int, failed: Int, hasUpdate: Boolean, allLatestRes: Int) {
        when {
            hasUpdate -> Unit // 有更新时列表行内已展示「更新到 vX」，不额外弹 toast
            failed > 0 && succeeded == 0 -> toast(ctx, ctx.getString(R.string.toast_check_all_failed))
            failed > 0 -> toast(ctx, ctx.getString(R.string.toast_check_partial_failed, failed, succeeded))
            succeeded > 0 -> toast(ctx, ctx.getString(allLatestRes))
            else -> Unit // 没有启用任何源，不打扰
        }
    }

    /** 详情页单源检查：只报告，不落盘版本。 */
    fun checkOne(sub: RuleSubscription) {
        if (checkingOne) return
        checkingOne = true
        scope.launch {
            try {
                RuleStore.checkOnly(ctx, sub).fold(
                    onSuccess = { remote ->
                        if (remote.hasUpdate) {
                            pendingUpdates = pendingUpdates + (sub.id to remote.version)
                            toast(ctx, ctx.getString(R.string.toast_new_version, remote.version))
                        } else {
                            pendingUpdates = pendingUpdates - sub.id
                            toast(ctx, ctx.getString(R.string.toast_is_up_to_date))
                        }
                        persist(
                            subscriptions.map {
                                if (it.id == sub.id) {
                                    it.copy(lastCheckedAt = System.currentTimeMillis())
                                } else {
                                    it
                                }
                            },
                        )
                    },
                    onFailure = { e ->
                        toast(
                            ctx,
                            e.message ?: ctx.getString(R.string.toast_check_failed_plain),
                        )
                    },
                )
            } finally {
                checkingOne = false
            }
        }
    }

    fun update(sub: RuleSubscription) {
        scope.launch {
            val updated = refresh(sub)
            persist(subscriptions.map { if (it.id == sub.id) updated else it })
            // 只有真正成功落库才清掉待更新标记；失败时保留，让用户可以重试。
            if (updated.lastError == null) {
                pendingUpdates = pendingUpdates - sub.id
                toast(ctx, ctx.getString(R.string.toast_updated_to, updated.version ?: "?"))
            } else {
                toast(ctx, ctx.getString(R.string.toast_check_failed, updated.lastError ?: ""))
            }
        }
    }

    fun retry(sub: RuleSubscription) {
        scope.launch {
            val updated = refresh(sub)
            persist(subscriptions.map { if (it.id == sub.id) updated else it })
            if (updated.lastError != null) {
                toast(ctx, ctx.getString(R.string.toast_check_failed, updated.lastError ?: ""))
            }
        }
    }

    fun remove(sub: RuleSubscription, onRemoved: () -> Unit) {
        RuleStore.clearCache(ctx, sub.id)
        if (pinnedSourceId == sub.id) {
            pinnedSourceId = null
            AppSettings.setPinnedSource(ctx, null)
        }
        scope.launch {
            val list = withContext(Dispatchers.IO) {
                SubscriptionStore.remove(ctx, sub.id)
            }
            subscriptions = list
            pendingUpdates = pendingUpdates - sub.id
            RuleEngine.invalidate()
            onRemoved()
        }
    }

    fun togglePinned(subId: String) {
        val next = if (pinnedSourceId == subId) null else subId
        pinnedSourceId = next
        AppSettings.setPinnedSource(ctx, next)
        toast(
            ctx,
            ctx.getString(
                if (next == null) R.string.toast_unpinned else R.string.toast_pinned,
            ),
        )
    }

    fun setSwitchState(subId: String, switchId: String, on: Boolean) {
        RuleSwitchStore.setOn(ctx, RuleSwitchStore.keyOf(subId, switchId), on)
        switchRevision++
    }

    /** 第三方源目标包是否已本地授权；官方源恒为 true。 */
    fun isTargetGranted(sub: RuleSubscription): Boolean {
        if (sub.id in RuleStore.OFFICIAL_IDS) return true
        val pkg = packages[sub.id] ?: return false
        return TargetGrantStore.isAllowed(ctx, sub.id, pkg.packageName, pkg.trust)
    }

    /** 目标包名（授权说明文案用）。 */
    fun targetPackageOf(sub: RuleSubscription): String? = packages[sub.id]?.packageName

    /** 用户确认授权目标包：写本地授权并使引擎重编译。 */
    fun grantTarget(sub: RuleSubscription) {
        val pkg = packages[sub.id] ?: return
        TargetGrantStore.grant(ctx, sub.id, pkg.packageName)
        RuleEngine.invalidate()
        switchRevision++
    }

    /** 撤销目标包授权。 */
    fun revokeTarget(sub: RuleSubscription) {
        val pkg = packages[sub.id] ?: return
        TargetGrantStore.revoke(ctx, sub.id, pkg.packageName)
        RuleEngine.invalidate()
        switchRevision++
    }

    /** 重新安装/恢复内置官方源；已有缓存的保留用户开关设置。 */
    fun restoreOfficial() {
        scope.launch {
            var list = withContext(Dispatchers.IO) { SubscriptionStore.load(ctx) }
            for (official in SubscriptionStore.defaults()) {
                list = SubscriptionStore.upsert(ctx, official)
            }
            val fetched = list.filter { it.id in RuleStore.OFFICIAL_IDS }
                .map { withContext(Dispatchers.IO) { refresh(it) } }
            persist(list.map { sub -> fetched.firstOrNull { it.id == sub.id } ?: sub })
        }
    }

    /**
     * 添加或编辑订阅地址。校验在状态层做，异步拉取完成后回调 [onDone]。
     * 地址非法或重复时通过 [onError] 回传文案，由输入框展示。
     */
    fun submitSubscription(
        url: String,
        editingId: String?,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val trimmed = url.trim()
        when {
            !trimmed.startsWith("https://") ->
                onError(ctx.getString(R.string.err_url_https))
            subscriptions.any { it.url == trimmed && it.id != editingId } ->
                onError(ctx.getString(R.string.err_url_duplicate))
            editingId != null -> {
                val old = subscriptions.firstOrNull { it.id == editingId }
                if (old == null) {
                    onDone()
                    return
                }
                // 改地址：不先清旧缓存，也不先把新 URL 落库 —— 只有新地址拉取并校验成功
                // 才持久化新 URL 并强制覆盖缓存；失败时保留原 URL + 旧缓存（只记 lastError），
                // 否则后续普通 retry 会用新 URL 去比旧缓存版本，可能被版本守卫永久挡住。
                val renamed = old.name == hostNameOf(old.url)
                val updated = old.copy(
                    url = trimmed,
                    name = if (renamed) hostNameOf(trimmed) else old.name,
                    lastError = null,
                )
                scope.launch {
                    val fetched = refresh(updated, forceReplace = true)
                    val persisted = resolveSubscriptionAfterEdit(old, fetched)
                    val list = withContext(Dispatchers.IO) {
                        SubscriptionStore.upsert(ctx, persisted)
                    }
                    persist(list)
                    onDone()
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
                    onDone()
                }
            }
        }
    }
}

/**
 * 修改订阅地址后的落库结果：
 * - 新地址拉取成功（lastError == null）→ 保存新 URL/名称/新规则元数据；
 * - 拉取失败 → 保留原订阅（原 URL、名称、版本等），只记录本次检查时间与错误。
 *   新 URL 不能落库，否则下次普通 retry 会在“新源版本低于旧缓存”时被版本守卫
 *   一直挡回旧缓存，且用户无法重试新源。
 */
internal fun resolveSubscriptionAfterEdit(
    old: RuleSubscription,
    fetched: RuleSubscription,
): RuleSubscription =
    if (fetched.lastError == null) {
        fetched
    } else {
        old.copy(
            lastCheckedAt = fetched.lastCheckedAt,
            lastError = fetched.lastError,
        )
    }
