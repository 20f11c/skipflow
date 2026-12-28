package com.skipflow.app.rules

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.skipflow.app.BuildConfig
import com.skipflow.app.DevLog
import com.skipflow.app.accessibility.DramaAction
import com.skipflow.app.accessibility.DramaActionType
import com.skipflow.app.accessibility.DramaRules

/**
 * 声明式规则引擎：把订阅到的 [RuleSpec] 变成一次具体动作。
 *
 * 设计约束（见 docs/rules-schema.md §6）：
 *  - 规则只能描述「看到什么、做什么」，护栏一律留在引擎里，规则包改不动；
 *  - 引擎判断不出来时返回 null，由调用方回退到内置的 [DramaRules]；
 *  - 只读缓存，不发网络请求（拉取由 RuleStore 负责）。
 */
object RuleEngine {

    private const val TAG = "SDRuleEngine"

    /** 同一订阅两次动作之间的最小间隔。 */
    /**
     * 同一订阅两次动作之间的最小间隔。
     *
     * 和检测器的 MIN_ACTION_INTERVAL_MS 是两道独立限流，会叠加。
     * 原来是 1500 + 1500，最坏白等 3 秒；降到 600 后与检测器配合
     * 仍能保证动作不叠（手势本身 250ms，规则扫描最少 350ms）。
     */
    private const val MIN_GAP_MS = 600L

    /** 同一订阅每分钟最多动作次数（防失控保险丝；原 30 在密集连滑时容易把正常跳过冻到分钟末）。 */
    private const val MAX_PER_MINUTE = 60

    /**
     * 编译结果缓存兜底时长；所有规则/订阅/覆盖变更路径都会调用 [invalidate]，
     * 这里只防漏网之鱼，不需要每 60 秒重新读磁盘 JSON。
     */
    private const val CACHE_TTL_MS = 10 * 60_000L

    /**
     * 确认期容忍短暂漏读；必须大于官方规则里最大的 confirmMs（当前 800ms），
     * 否则在确认到期的重扫上恰好漏读一次，计时就已经过了宽限期而被清掉。
     * 2000ms 约等于看门狗周期的一半，覆盖动态页/广告渲染造成的数帧漏读。
     */
    private const val CONFIRM_MISS_GRACE_MS = 2_000L

    /**
     * 确认等待期间若某次扫描漏读，但仍在 missGrace 内，安排多快的补扫。
     * 不能等到宽限期末尾才扫；250ms 能在 2s 宽限内多取样几次。
     */
    private const val CONFIRM_GRACE_RETRY_MS = 250L

    /**
     * 编译好的一条规则。
     *
     * [regexes] 是**预编译**的正则：正则编译是匹配里最贵的一步，
     * 原来每帧、每条规则都 `Regex(pattern)` 一次（抖音 9 条正则 × 每次扫描），
     * 纯属浪费。编译时机改成「规则包编译时」，之后一直复用。
     * 规则包更新会改 [generation]，缓存自然重建，不会用到旧正则。
     */
    private data class Compiled(
        val subId: String,
        val packageName: String,
        val spec: RuleSpec,
        val regexes: List<Regex>,
        val cooldownKey: String,
    )

    // 这几个字段被无锁快路径读取（compiledRules 先在锁外判断缓存是否有效），
    // 必须 @Volatile 保证可见性 —— 否则扫描线程可能一直读到旧的空列表。
    @Volatile private var generation = 0
    @Volatile private var loadedGeneration = -1
    @Volatile private var loadedAt = 0L
    @Volatile private var compiled: List<Compiled> = emptyList()
    @Volatile private var compiledByPackage: Map<String, List<Compiled>> = emptyMap()
    @Volatile private var compiledWildcard: List<Compiled> = emptyList()

    private var lastThrottleLogAt = 0L
    private val rateLimiter = ActionRateLimiter(minGapMs = MIN_GAP_MS, maxPerWindow = MAX_PER_MINUTE)

    @Volatile
    var lastMatchThrottleKind: String? = null
        private set

    @Volatile
    var lastThrottleRemainMs: Long = 0L
        private set

    /** 开关 key → 规则包声明的默认值；编译时填充，匹配时用来判断「没存过时算开还是关」。 */
    @Volatile
    private var switchDefaults: Map<String, Boolean> = emptyMap()

    /**
     * 规则确认计时器：只看「这条规则的条件是否连续成立」，不再用整页
     * pageText 的指纹（点赞数/播放按钮等无关变化不再打断确认）。
     */
    private val confirmTracker = RuleConfirmationTracker(
        clock = { SystemClock.elapsedRealtime() },
        missGraceMs = CONFIRM_MISS_GRACE_MS,
    )

    /** 规则的 per-rule 动作冷却（cooldownMs）。 */
    private val ruleCooldown = RuleCooldownTracker { SystemClock.elapsedRealtime() }

    /** 本次扫描中判据仍然命中的规则 id；未命中的在扫描结束时清掉计时。 */
    private val matchedInScan = HashSet<String>()

    /** 本轮实际执行过判据求值的规则 id（提前返回后未求值的不计入）。 */
    private val evaluatedInScan = HashSet<String>()

    /** 最近一次判据命中但因确认未满足而中止的规则 id；没有则为空。 */
    @Volatile
    var lastPendingRuleId: String? = null
        private set

    /** 最近一次 match 中因确认等待而返回 null 时的剩余时间（毫秒）。 */
    @Volatile
    var lastPendingRemainMs: Long = 0L
        private set

    /**
     * 上一次 match 的结果分类。null/空 = 规则包未命中或未加载；
     * SUPPRESSED = 某条规则已命中判据，但被确认/冷却/限流抑制，调用方不能回退内置规则。
     */
    @Volatile
    var lastMatchSuppressedRuleId: String? = null
        private set

    @Volatile
    var lastMatchSuppressedReason: String? = null
        private set

    /** 是否有规则命中判据但被确认/冷却/限流抑制；这一轮应等待，不应回退内置规则。 */
    fun isLastMatchSuppressed(): Boolean = lastMatchSuppressedRuleId != null

    /**
     * 上一轮匹配里，离「确认满足」还差多久（毫秒）；0 表示没有等待中的规则。
     *
     * 检测器拿它安排一次精准重扫，避免干等界面事件或看门狗。
     */
    @Volatile
    private var pendingConfirmWait = 0L

    /** 产生 pendingConfirmWait 的前台包名，避免把 A 包的等待时间误用到 B 包。 */
    @Volatile
    private var pendingConfirmPackage: String? = null

    /**
     * 当前候选动作的首次命中计时。
     *
     * 绑定到产生命中的规则（stateKey）：确认等待期间同一规则重扫保留原起点，
     * 换成另一条规则/广告则重新起算；被冷却/限流拦截、规则失效或离开目标页时清空，
     * 避免上一次候选的起点污染下一次成功动作的响应耗时。
     */
    private val firstHit = FirstHitTracker { SystemClock.uptimeMillis() }

    /** 取出并清空首次命中时刻；没有则返回 0。 */
    fun consumeFirstHitAt(): Long = firstHit.consume()

    /** 丢弃尚未执行的候选计时（候选被拦截、离开目标页或检测器提前放弃动作时调用）。 */
    fun clearFirstHitAt() {
        firstHit.clear()
    }

    /** 因 App 版本过低被跳过的规则 id，供诊断页展示。 */
    @Volatile
    var skippedByVersion: Set<String> = emptySet()
        private set

    /** 还有多久该重扫（0 = 不需要）；只对产生等待的同一个包有效。 */
    fun pendingConfirmWaitMs(pkg: String): Long =
        if (pendingConfirmPackage == null || pendingConfirmPackage == pkg) pendingConfirmWait else 0L

    /** 因规则冷却/限流被抑制时的重扫建议间隔（毫秒）。 */
    fun suppressedRetryDelayMs(): Long = when (lastMatchSuppressedReason) {
        "confirm" -> lastPendingRemainMs.coerceAtLeast(60L)
        "cooldown" -> 250L
        "throttle" -> minOf(lastThrottleRemainMs, 5_000L).coerceAtLeast(60L)
        else -> 0L
    }

    /** 订阅被增删改或重新拉取后调用，下一次匹配重新编译。 */
    /**
     * 当前已加载规则覆盖的包名集合。
     *
     * 检测器用它判断「这个前台 App 要不要扫」—— 加订阅就能支持新 App，
     * 不需要在代码里维护白名单。
     */
    /**
     * 已加载规则覆盖的包名集合。
     *
     * 检测器每帧都会问一次「这个前台 App 要不要处理」，而原来每次调用都要
     * `compiledRules()`（@Synchronized 抢锁）+ `mapNotNull{}.toSet()`（新建集合）。
     * 结果只在规则重编译时才会变，缓存起来即可，缓存键用 generation。
     */
    fun compiledPackageNames(ctx: Context): Set<String> {
        val gen = generation
        if (gen == packageNamesGeneration) return packageNamesCache
        val names = compiledRules(ctx)
            .mapNotNullTo(HashSet()) { it.packageName.takeIf { p -> p.isNotBlank() } }
        packageNamesCache = names
        packageNamesGeneration = gen
        return names
    }

    @Volatile private var packageNamesCache: Set<String> = emptySet()
    @Volatile private var packageNamesGeneration = -1

    fun invalidate() {
        generation++
        // 规则包/开关被编辑后，上次扫描的确认计时、冷却和 pending 诊断已失去意义。
        confirmTracker.clearAll()
        ruleCooldown.clearAll()
        pendingConfirmWait = 0L
        pendingConfirmPackage = null
        lastPendingRuleId = null
        lastPendingRemainMs = 0L
        lastMatchSuppressedRuleId = null
        lastMatchSuppressedReason = null
        lastMatchThrottleKind = null
        lastThrottleRemainMs = 0L
        firstHit.clear()
    }

    /**
     * 用订阅规则匹配一次动作。返回 null 表示「规则包没命中」或「被护栏拦下」，
     * 调用方应当继续用内置规则兜底。
     *
     * 线程契约：必须在无障碍主线程调用（确认/冷却/限流状态非线程安全，debug 下会断言）。
     */
    fun match(
        ctx: Context,
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
        frameW: Int,
        frameH: Int,
        fgPkg: String,
        /**
         * 信息流「当前帖刚切换」信号：为真时跳过 confirmMs 等待，但仍保留冷却、
         * 护栏、限流。默认 false，保证非信息流调用与其它测试行为不变。
         */
        bypassConfirm: Boolean = false,
    ): DramaAction? {
        // 确认/冷却/限流状态是非线程安全的裸 HashMap；debug 下断言主线程契约，
        // 防止未来误从其它线程调用导致状态竞争（Kimi优化方案 §8.12）。
        if (BuildConfig.DEBUG) {
            check(Looper.myLooper() == Looper.getMainLooper()) {
                "RuleEngine.match 必须在主线程调用"
            }
        }
        matchedInScan.clear()
        evaluatedInScan.clear()
        pendingConfirmWait = 0L
        pendingConfirmPackage = null
        lastPendingRuleId = null
        lastPendingRemainMs = 0L
        lastMatchSuppressedRuleId = null
        lastMatchSuppressedReason = null
        try {
            if (frameW <= 0 || frameH <= 0) {
                firstHit.clear()
                return null
            }
            compiledRules(ctx)
            val rules = compiledByPackage[fgPkg] ?: compiledWildcard
            if (rules.isEmpty()) {
                firstHit.clear()
                return null
            }

            val landscape = frameW > frameH
            var hasControlsLoaded = false
            var hasControls = false
            var countdownLoaded = false
            var countdown: Int? = null
            var listingLoaded = false
            var listing = false
            val wrappedNodes = LazyRuleNodes(nodes)
            var switchCache: HashMap<String, Boolean>? = null

            for (rule in rules) {
                val spec = rule.spec
                // 确认计时键必须跨订阅隔离：两个订阅都用 sparse-fallback 这类同名 id 时，
                // 裸 spec.id 会让确认状态互相干扰。复用 cooldownKey（subId:ruleId）。
                val stateKey = rule.cooldownKey

                // 开关 0：实时判断规则开关。必须在匹配时读，不能放编译阶段 ——
                // 编译结果会缓存，放那里会让「切换开关」延迟到重新编译才生效。
                if (spec.switch.isNotEmpty()) {
                    val key = RuleSwitchStore.keyOf(rule.subId, spec.switch)
                    val cache = switchCache ?: HashMap<String, Boolean>(4).also { switchCache = it }
                    val on = cache.getOrPut(key) {
                        RuleSwitchStore.isOn(ctx, key, switchDefaults[key] ?: true)
                    }
                    if (!on) {
                        confirmTracker.clear(stateKey)
                        continue
                    }
                }

                // 护栏 1：列表页（首页/详情/剧场）不触发任何动作，避免误点导航
                // 抖音这类信息流 App 顶部必有「推荐/搜索」，规则显式声明 skipGuardrails 时跳过
                if (!spec.skipGuardrails) {
                    if (!listingLoaded) {
                        listing = DramaRules.isListingPage(pageText)
                        listingLoaded = true
                    }
                    if (listing) {
                        // 被通用护栏拦下 = 本轮条件不成立，确认计时必须清零，
                        // 不能把护栏期间的时间累计成“已确认”。
                        confirmTracker.clear(stateKey)
                        continue
                    }
                }

                // 护栏 2：正剧保护。只有 immediate 的规则（片尾）能越过它
                // 抖音侧边必有「评论/收藏/分享」，同样按 skipGuardrails 跳过
                if (!spec.immediate && !spec.skipGuardrails) {
                    if (!hasControlsLoaded) {
                        hasControls = DramaRules.hasPlaybackControls(pageText)
                        hasControlsLoaded = true
                    }
                    if (hasControls) {
                        confirmTracker.clear(stateKey)
                        continue
                    }
                }

                // 护栏 3：倒计时窗口内不滑动（点击「跳过」仍然允许）
                if (spec.action.startsWith("swipe")) {
                    if (!countdownLoaded) {
                        countdown = DramaRules.remainingCountdownSeconds(pageText)
                        countdownLoaded = true
                    }
                    if (countdown != null) {
                        confirmTracker.clear(stateKey)
                        continue
                    }
                }

                // 护栏 4：横屏只允许点击跳过按钮，不做任何滑动
                if (landscape && spec.action.startsWith("swipe")) {
                    confirmTracker.clear(stateKey)
                    continue
                }

                evaluatedInScan += stateKey
                val hit = evaluate(
                    spec, rule.regexes, wrappedNodes, pageText, frameW, frameH,
                )
                if (hit == null) {
                    // 规则本轮漏读，但之前命中留下的确认计时还在宽限期内：
                    // 保留计时并安排一次补扫，等 UI 树恢复后再继续累计。
                    val graceRemain = confirmTracker.graceRemainMs(stateKey)
                    if (graceRemain > 0L) {
                        val retry = minOf(graceRemain, CONFIRM_GRACE_RETRY_MS).coerceAtLeast(60L)
                        pendingConfirmWait =
                            if (pendingConfirmWait == 0L) retry else minOf(pendingConfirmWait, retry)
                        pendingConfirmPackage = fgPkg
                        if (lastPendingRuleId == null) lastPendingRuleId = spec.id
                        lastPendingRemainMs = pendingConfirmWait
                        if (lastMatchSuppressedRuleId == null) {
                            lastMatchSuppressedRuleId = spec.id
                            lastMatchSuppressedReason = "confirm"
                        }
                    }
                    continue
                }
                matchedInScan += stateKey
                // 记下第一次判据命中的时刻，供检测器算响应耗时
                firstHit.markHit(stateKey)

                // 规则自身的动作冷却：刚对同一规则动过手，在 cooldownMs 内
                // 不重新进入 confirm 等待，也不让更低优先级规则趁冷却期命中。
                val ruleKey = rule.cooldownKey
                if (!ruleCooldown.isReady(ruleKey, spec.cooldownMs)) {
                    confirmTracker.clear(stateKey)
                    pendingConfirmWait = 0L
                    pendingConfirmPackage = null
                    lastMatchSuppressedRuleId = spec.id
                    lastMatchSuppressedReason = "cooldown"
                    firstHit.clear()
                    return null
                }

                // 护栏 5：持久确认。同一规则条件连续存在够 confirmMs 才算数，
                // 用来吃掉「广告→正剧」那种只闪 400ms 的过渡帧。
                // 稀疏树除外：检测器那边已经有一份 800ms 确认，重复计时会变 1.6s。
                if (spec.confirmMs > 0 && spec.id != "sparse-fallback" && !bypassConfirm) {
                    val remain = confirmTracker.check(stateKey, spec.confirmMs)
                    if (remain > 0L) {
                        // 记下还要等多久，让检测器安排一次精准重扫。
                        lastPendingRuleId = spec.id
                        lastPendingRemainMs = remain
                        pendingConfirmWait = if (pendingConfirmWait == 0L) remain else minOf(pendingConfirmWait, remain)
                        pendingConfirmPackage = fgPkg
                        lastMatchSuppressedRuleId = spec.id
                        lastMatchSuppressedReason = "confirm"
                        return null
                    }
                }

                // 护栏 6：限流。只挡「真正要动手」的那一个，不挡扫描与判据。
                val decision = rateLimiter.tryAcquire(rule.subId, SystemClock.elapsedRealtime())
                if (!decision.allowed) {
                    val now = SystemClock.elapsedRealtime()
                    lastMatchThrottleKind = decision.reason
                    lastThrottleRemainMs = decision.remainMs
                    if (decision.reason == "window_cap" && now - lastThrottleLogAt >= 5_000L) {
                        lastThrottleLogAt = now
                        DevLog.w("SDLog", "[scan] 规则订阅触发分钟限流: ${spec.id} 还需 ${decision.remainMs}ms 恢复")
                    } else if (now - lastThrottleLogAt >= 2_000L) {
                        Log.d(TAG, "订阅 ${rule.subId} 触发限流，暂停 ${decision.remainMs}ms")
                    }
                    lastMatchSuppressedRuleId = spec.id
                    lastMatchSuppressedReason = "throttle"
                    firstHit.clear()
                    return null
                }

                ruleCooldown.markAction(ruleKey)
                val reason = reasonOf(spec)
                Log.i(TAG, "规则命中: ${spec.id} → ${spec.action} ($reason)")
                return DramaAction(
                    type = hit.first,
                    node = hit.second,
                    reason = reason,
                    immediate = spec.immediate,
                )
            }
            // 本轮没有任何候选命中（或候选已被护栏跳过）：不保留旧起点。
            firstHit.clear()
            return null
        } catch (t: Throwable) {
            // 异常同样不能把旧起点留给下一次成功动作。
            firstHit.clear()
            throw t
        } finally {
            // 只有本轮确实求值过且未命中的规则才清除确认计时。
            // 提前命中返回后，后面的规则本轮没有求值，不能当作“条件消失”：
            // 否则高优先级规则一出现，低优先级规则（如消费券浮层）的 400ms
            // 确认就被清零，高优先级规则结束时又重新打印“判据命中，等确认 400ms”。
            confirmTracker.clearEvaluatedMisses(evaluatedInScan, matchedInScan)
        }
    }

    /** 规则 id → 动作原因文案。片尾与稀疏树沿用内置常量，让检测器走同一套补扫逻辑。 */
    /**
     * 给日志看的原因文本。
     *
     * **不能用 spec.note** —— 那是规则作者写的设计说明，动辄三四百字
     * （抖音几条规则分别是 429/404/371/341 字）。把它塞进运行日志会让
     * 每条命中记录变成一个滚动的小作文，真正需要看的「命中了哪条规则、
     * 做了什么动作」反而找不到了。完整说明留在规则详情页，那里才是读它的地方。
     *
     * 内置规则用预定义短语，第三方规则用 id（简短且唯一，能反查）。
     */
    private fun reasonOf(spec: RuleSpec): String = when (spec.id) {
        "end-card-continue" -> DramaRules.REASON_END_CARD
        "sparse-fallback" -> DramaRules.REASON_SPARSE_AD
        "live-ad-render-view" -> DramaRules.REASON_LIVE_AD
        "playable-ad-texture" -> DramaRules.REASON_TEXTURE_AD
        "ad-container" -> DramaRules.REASON_AD_CONTAINER
        "ad-badge" -> DramaRules.REASON_AD_BADGE
        else -> spec.id.ifBlank { "未知规则" }
    }

    /**
     * Android 适配：把 AccessibilityNodeInfo 包装成纯 JVM 的 RuleNode，
     * 交给 RuleEvaluator 求值，再把命中的节点 id 映射回真实节点。
     */
    private fun evaluate(
        spec: RuleSpec,
        regexes: List<Regex>,
        nodes: LazyRuleNodes,
        pageText: String,
        frameW: Int,
        frameH: Int,
    ): Pair<DramaActionType, AccessibilityNodeInfo?>? {
        val result = RuleEvaluator.evaluate(spec, regexes, nodes, pageText, frameW, frameH)
            ?: return null
        val type = when (result.action) {
            RuleActionKind.CLICK -> DramaActionType.CLICK
            RuleActionKind.SWIPE_UP -> DramaActionType.SWIPE_UP
            RuleActionKind.SWIPE_DOWN -> DramaActionType.SWIPE_DOWN
            RuleActionKind.BACK -> DramaActionType.BACK
        }
        return type to result.clickNodeId?.let { nodes.clickNode(it) }
    }
    // ------------------------------------------------------- 规则编译

    /**
     * 取编译好的规则。
     *
     * **无锁快路径**：每帧都会调用，正常情况（缓存有效）根本不需要进
     * synchronized 块。原来整个方法都是 @Synchronized，等于每帧都要抢一次锁。
     * 现在先在锁外检查缓存，只有真的要重编译时才进锁。
     */
    private fun compiledRules(ctx: Context): List<Compiled> {
        val now = SystemClock.elapsedRealtime()
        if (loadedGeneration == generation && now - loadedAt < CACHE_TTL_MS) return compiled
        return compiledRulesLocked(ctx)
    }

    @Synchronized
    private fun compiledRulesLocked(ctx: Context): List<Compiled> {
        // 进锁后复查：可能别的线程刚刚编译完
        val now = SystemClock.elapsedRealtime()
        if (loadedGeneration == generation && now - loadedAt < CACHE_TTL_MS) return compiled

        val out = ArrayList<Compiled>()
        val defaults = HashMap<String, Boolean>()
        val skipped = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        runCatching {
            for (sub in SubscriptionStore.load(ctx)) {
                if (!sub.enabled) continue
                // 与 SubscriptionController.bootstrap 用同一套选择逻辑：取磁盘缓存与
                // APK 内置里版本较新的那份。原来这里只做「缓存优先」，导致 APK 内置了
                // 更高版本的新规则时，磁盘旧缓存仍然盖住它 —— 新规则永远不生效，
                // 且 UI（走 bootstrap）显示新版、引擎执行旧版，行为不一致。
                val cached = RuleStore.cached(ctx, sub.id)
                val builtIn = if (sub.id in RuleStore.OFFICIAL_IDS) {
                    RuleStore.builtIn(ctx, sub.id)
                } else {
                    null
                }
                val pkg = RuleStore.preferNewerLocal(cached, builtIn) ?: continue
                if (!versionAtLeast(pkg.minAppVersion)) continue
                // 本地包名授权：远程规则不能自我授权操作某个 App。
                // 未授权的包名在编译期整条丢弃，第三方源无法靠规则内容越过（Kimi优化方案 §3.1）。
                if (!TargetGrantStore.isAllowed(ctx, sub.id, pkg.packageName, pkg.trust)) {
                    Log.d(TAG, "订阅 ${sub.id} 目标包 ${pkg.packageName} 未授权，已跳过")
                    continue
                }
                // 套用用户本地编辑过的判据；未改过的规则保持源里的原样
                val overrides = RuleOverrideStore.load(ctx, sub.id)
                // 记录开关默认值，供 match 时判断（不参与过滤，只提供默认值）
                pkg.switches.forEach { sw ->
                    defaults[RuleSwitchStore.keyOf(sub.id, sw.id)] = sw.defaultOn
                }
                pkg.rules.forEach { spec ->
                    // 规则自身声明的最低版本：旧引擎看不懂新判据字段会静默忽略条件、
                    // 按旧逻辑误触发，所以宁可整条跳过。跳过单条而不是整包，
                    // 其它能用的规则不受影响。
                    if (spec.minAppVersion.isNotBlank() &&
                        !versionAtLeast(spec.minAppVersion)
                    ) {
                        skipped += spec.id
                        return@forEach
                    }
                    val edited = overrides[spec.id]
                    val effective = if (edited == null) {
                        spec
                    } else {
                        spec.copy(
                            any = edited.any.ifEmpty { spec.any },
                            regex = edited.regex.ifEmpty { spec.regex },
                        )
                    }
                    // 正则在这里编译一次，之后每次匹配复用；
                    // 坏正则已被 parseRule 提前丢弃，这里 runCatching 只是兜底。
                    // 本地覆盖同样会进入匹配路径，所以在执行边界再次应用安全限制。
                    val regexes = effective.regex
                        .takeIf(SafeRegex::isSafeList)
                        .orEmpty()
                        .mapNotNull { pat -> runCatching { Regex(pat) }.getOrNull() }
                    out.add(
                        Compiled(
                            subId = sub.id,
                            packageName = pkg.packageName,
                            spec = effective,
                            regexes = regexes,
                            cooldownKey = "${sub.id}:${effective.id}",
                        ),
                    )
                }
            }
        }
        val explicitPackages = out.mapNotNullTo(HashSet<String>()) {
            it.packageName.takeIf { pkg -> pkg != "*" }
        }
        val byPackage = HashMap<String, MutableList<Compiled>>(explicitPackages.size)
        for (pkg in explicitPackages) byPackage[pkg] = ArrayList()
        val wildcard = ArrayList<Compiled>()
        for (rule in out) {
            if (rule.packageName == "*") {
                wildcard += rule
                for (list in byPackage.values) list += rule
            } else {
                byPackage.getOrPut(rule.packageName) { ArrayList() } += rule
            }
        }
        compiledByPackage = byPackage
        compiledWildcard = wildcard
        compiled = out
        skippedByVersion = skipped.toSet()
        switchDefaults = defaults
        loadedGeneration = generation
        loadedAt = now
        if (out.isNotEmpty()) Log.d(TAG, "规则已编译: ${out.size} 条")
        return out
    }

    /**
     * 「1.4.0」这类版本号比较；缺省视为满足。
     *
     * 必须先去掉 `-debug` 后缀再比较。debug 版的 VERSION_NAME 形如 `1.0.20-debug`，
     * 直接 split('.') 会让最后一段 `20-debug` 的 toIntOrNull() 失败被丢弃，
     * 版本数组从 [1,0,20] 退化成 [1,0]；此时若规则包要求 minAppVersion=1.0.7，
     * 第三位 0 < 7 → 误判为版本不满足 → **整包规则被丢弃**（抖音规则 2026-12-11
     * 就是这样在 debug 版上静默失效的）。updater 早先踩过同一个坑，这里补齐。
     */
    private fun versionAtLeast(required: String?): Boolean =
        Version.atLeast(BuildConfig.VERSION_NAME, required)
}

/**
 * 响应耗时起点跟踪器（纯状态，时钟可注入，便于单测）。
 *
 * 语义：
 * - `markHit(key)`：同一条规则（key 相同）在确认等待期间重复命中，保留最早起点；
 *   换成另一条规则/另一个候选则从当前时刻重新起算。
 * - `clear()`：候选被拦截/放弃/离开目标页时丢弃起点。
 * - `consume()`：动作真正执行后取出起点并清空，返回 0 表示没有有效起点。
 */
internal class FirstHitTracker(private val clock: () -> Long) {
    private var key: String? = null
    private var hitAt: Long = 0L

    fun markHit(candidateKey: String) {
        if (key != candidateKey) {
            key = candidateKey
            hitAt = clock()
        }
    }

    fun clear() {
        key = null
        hitAt = 0L
    }

    fun consume(): Long {
        val value = hitAt
        clear()
        return value
    }
}
