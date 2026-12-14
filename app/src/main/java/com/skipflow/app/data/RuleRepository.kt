package com.skipflow.app.data

import android.content.Context
import com.skipflow.app.rules.RuleEngine
import com.skipflow.app.rules.RulePackage
import com.skipflow.app.rules.RuleStore
import com.skipflow.app.rules.RuleSubscription
import com.skipflow.app.rules.SubscriptionStore
import com.skipflow.app.util.hostNameOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 规则与订阅的共享状态容器（阶段一从 MainActivity 抽出的那部分业务状态）。
 *
 * 首页、订阅页、设置页原来共用 MainActivity 里的一组 remember 变量；
 * 拆成多个 ViewModel 之后必须有一个共同的真相源，否则在一页改了订阅，
 * 另一页看到的还是旧数据。这里只负责「状态放哪、怎么同步」，
 * 真正的拉取/校验/缓存仍由 [RuleStore] / [SubscriptionStore] 承担；
 * 第三阶段再把存储访问收敛到 data 层。
 */
object RuleRepository {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _subscriptions = MutableStateFlow<List<RuleSubscription>>(emptyList())
    val subscriptions: StateFlow<List<RuleSubscription>> = _subscriptions.asStateFlow()

    private val _packages = MutableStateFlow<Map<String, RulePackage?>>(emptyMap())
    val packages: StateFlow<Map<String, RulePackage?>> = _packages.asStateFlow()

    /** subId → 远端新版本。检查只填这里，用户点更新才落盘。 */
    private val _pendingUpdates = MutableStateFlow<Map<String, String>>(emptyMap())
    val pendingUpdates: StateFlow<Map<String, String>> = _pendingUpdates.asStateFlow()

    private val _checkingAll = MutableStateFlow(false)
    val checkingAll: StateFlow<Boolean> = _checkingAll.asStateFlow()

    private val _checkingOne = MutableStateFlow(false)
    val checkingOne: StateFlow<Boolean> = _checkingOne.asStateFlow()

    private var initStarted = false

    /** 首次访问时种默认订阅、读缓存、补拉缺失的规则、静默检查可自动更新的源。 */
    fun ensureInitialized(ctx: Context) {
        if (initStarted) return
        initStarted = true
        val app = ctx.applicationContext
        scope.launch { initialize(app) }
    }

    private suspend fun initialize(ctx: Context) {
        val seeded = withContext(Dispatchers.IO) { SubscriptionStore.ensureSeeded(ctx) }
        _subscriptions.value = seeded
        val loaded = withContext(Dispatchers.IO) {
            seeded.associate { sub ->
                sub.id to (RuleStore.cached(ctx, sub.id)
                    ?: if (sub.id in RuleStore.OFFICIAL_IDS) RuleStore.builtIn(ctx, sub.id) else null)
            }
        }
        _packages.value = loaded

        // 完全没有缓存的（首次安装 / 新加的源）必须拉一次，否则规则是空的。
        // 已有缓存的只做静默检查，发现新版留给用户在列表里手动更新 —— 不在启动时偷偷改行为。
        val empty = seeded.filter { it.enabled && loaded[it.id] == null }
        if (empty.isNotEmpty()) {
            val updated = empty.map { refresh(ctx, it) }
            persist(ctx, seeded.map { s -> updated.firstOrNull { it.id == s.id } ?: s })
        }
        val checkable = seeded.filter { it.enabled && it.autoUpdate && loaded[it.id] != null }
        if (checkable.isNotEmpty()) {
            val found = HashMap<String, String>()
            for (sub in checkable) {
                RuleStore.checkOnly(ctx, sub).onSuccess { remote ->
                    if (remote.hasUpdate) found[sub.id] = remote.version
                }
            }
            if (found.isNotEmpty()) _pendingUpdates.value = found
        }
    }

    /**
     * 拉一个订阅并更新状态：成功清空 lastError，失败只写 lastError，不动已有版本信息。
     * 与旧 MainActivity 里的 refresh 行为一致。
     */
    suspend fun refresh(ctx: Context, sub: RuleSubscription): RuleSubscription {
        val result = withContext(Dispatchers.IO) { RuleStore.fetch(ctx, sub) }
        val now = System.currentTimeMillis()
        val updated = result.fold(
            onSuccess = { pkg ->
                _packages.value = _packages.value + (sub.id to pkg)
                RuleEngine.invalidate()
                sub.copy(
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
        return updated
    }

    fun persist(ctx: Context, list: List<RuleSubscription>) {
        _subscriptions.value = list
        RuleEngine.invalidate()
        val app = ctx.applicationContext
        scope.launch(Dispatchers.IO) { SubscriptionStore.save(app, list) }
    }

    fun updateEnabled(ctx: Context, sub: RuleSubscription, enabled: Boolean) {
        persist(
            ctx,
            _subscriptions.value.map { if (it.id == sub.id) it.copy(enabled = enabled) else it },
        )
    }

    fun updateAutoUpdate(ctx: Context, sub: RuleSubscription, on: Boolean) {
        persist(
            ctx,
            _subscriptions.value.map { if (it.id == sub.id) it.copy(autoUpdate = on) else it },
        )
    }

    /** 「全部检查」只报告、不落盘：有更新的源会在行内出现「更新到 vX」。 */
    fun checkAll(ctx: Context, onAllLatest: () -> Unit) {
        if (_checkingAll.value) return
        _checkingAll.value = true
        val app = ctx.applicationContext
        scope.launch {
            val subs = _subscriptions.value
            val found = HashMap<String, String>()
            for (sub in subs) {
                if (!sub.enabled) continue
                RuleStore.checkOnly(app, sub).onSuccess { remote ->
                    if (remote.hasUpdate) found[sub.id] = remote.version
                }
            }
            _pendingUpdates.value = found
            persist(
                app,
                subs.map {
                    if (it.enabled) it.copy(lastCheckedAt = System.currentTimeMillis()) else it
                },
            )
            _checkingAll.value = false
            if (found.isEmpty()) onAllLatest()
        }
    }

    /** 用户点「更新到 vX」：这时才真正拉取并落盘。 */
    fun update(ctx: Context, sub: RuleSubscription, onUpdated: (RuleSubscription) -> Unit) {
        val app = ctx.applicationContext
        scope.launch {
            val updated = refresh(app, sub)
            persist(app, _subscriptions.value.map { if (it.id == sub.id) updated else it })
            _pendingUpdates.value = _pendingUpdates.value - sub.id
            onUpdated(updated)
        }
    }

    fun retry(ctx: Context, sub: RuleSubscription) {
        val app = ctx.applicationContext
        scope.launch {
            val updated = refresh(app, sub)
            persist(app, _subscriptions.value.map { if (it.id == sub.id) updated else it })
        }
    }

    /** 详情页「立即检查」：同样只报告；成功时更新检查时间戳。 */
    fun checkOne(
        ctx: Context,
        sub: RuleSubscription,
        onResult: (Result<RuleStore.RemoteVersion>) -> Unit,
    ) {
        if (_checkingOne.value) return
        _checkingOne.value = true
        val app = ctx.applicationContext
        scope.launch {
            val result = RuleStore.checkOnly(app, sub)
            result.onSuccess { remote ->
                _pendingUpdates.value = if (remote.hasUpdate) {
                    _pendingUpdates.value + (sub.id to remote.version)
                } else {
                    _pendingUpdates.value - sub.id
                }
                persist(
                    app,
                    _subscriptions.value.map {
                        if (it.id == sub.id) it.copy(lastCheckedAt = System.currentTimeMillis()) else it
                    },
                )
            }
            _checkingOne.value = false
            onResult(result)
        }
    }

    /** 恢复两条官方源；已有缓存的保留用户开关设置。 */
    fun restoreOfficial(ctx: Context) {
        val app = ctx.applicationContext
        scope.launch {
            var list = withContext(Dispatchers.IO) { SubscriptionStore.load(app) }
            for (official in SubscriptionStore.defaults()) {
                list = withContext(Dispatchers.IO) { SubscriptionStore.upsert(app, official) }
            }
            val fetched = list.filter { it.id in RuleStore.OFFICIAL_IDS }.map { refresh(app, it) }
            persist(app, list.map { sub -> fetched.firstOrNull { it.id == sub.id } ?: sub })
        }
    }

    /** 新增或修改订阅后立刻拉一次，并写回列表；返回更新后的完整列表。 */
    suspend fun upsertAndFetch(
        ctx: Context,
        sub: RuleSubscription,
        clearCache: Boolean = false,
    ): List<RuleSubscription> {
        if (clearCache) RuleStore.clearCache(ctx, sub.id)
        val list = withContext(Dispatchers.IO) { SubscriptionStore.upsert(ctx, sub) }
        val fetched = refresh(ctx, sub)
        val next = list.map { if (it.id == sub.id) fetched else it }
        persist(ctx, next)
        return next
    }

    suspend fun remove(ctx: Context, subId: String): List<RuleSubscription> {
        RuleStore.clearCache(ctx, subId)
        val next = withContext(Dispatchers.IO) { SubscriptionStore.remove(ctx, subId) }
        _subscriptions.value = next
        // 保持旧实现行为：删除订阅本身不调用 RuleEngine.invalidate()，
        // 编译缓存按既有 TTL 自然过期（不在这里悄悄改变生效时机）。
        return next
    }
}
