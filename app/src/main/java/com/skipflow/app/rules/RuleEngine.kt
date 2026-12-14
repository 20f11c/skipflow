package com.skipflow.app.rules

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.skipflow.app.BuildConfig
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

    /** 同一订阅每分钟最多动作次数，超出自动停到下一分钟。 */
    private const val MAX_PER_MINUTE = 30

    /** 编译结果缓存时长；[invalidate] 会立刻失效。 */
    private const val CACHE_TTL_MS = 60_000L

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
    )

    // 这几个字段被无锁快路径读取（compiledRules 先在锁外判断缓存是否有效），
    // 必须 @Volatile 保证可见性 —— 否则扫描线程可能一直读到旧的空列表。
    @Volatile private var generation = 0
    @Volatile private var loadedGeneration = -1
    @Volatile private var loadedAt = 0L
    @Volatile private var compiled: List<Compiled> = emptyList()

    private val lastActionAt = HashMap<String, Long>()
    private val windowStart = HashMap<String, Long>()
    private val windowCount = HashMap<String, Int>()
    private var lastThrottleLogAt = 0L

    /** 开关 key → 规则包声明的默认值；编译时填充，匹配时用来判断「没存过时算开还是关」。 */
    @Volatile
    private var switchDefaults: Map<String, Boolean> = emptyMap()

    /**
     * ruleId → (文案指纹, 首次见到的时间)，用于 confirmMs 持久确认。
     *
     * 指纹用 `hashCode + 长度` 而不是整段字符串：原来每个规则都存一份
     * 766 字符的 pageText 做整串比较，既占内存、比较也慢。判断「是不是同一屏」
     * 用指纹完全够 —— 万一撞上（概率极低），后果只是多等一个确认周期，不会误动作。
     */
    private val confirmSince = HashMap<String, Pair<Long, Long>>()

    /**
     * 上一轮匹配里，离「确认满足」还差多久（毫秒）；0 表示没有等待中的规则。
     *
     * 检测器拿它安排一次精准重扫，避免干等界面事件或看门狗。
     */
    @Volatile
    private var pendingConfirmWait = 0L

    /**
     * 规则首次命中的时刻（uptimeMillis）。
     *
     * 用来算「识别到广告 → 动作发出」的真实耗时。起点放在**首次判据命中**，
     * 不是动作执行前 —— 后者只能测出手势耗时（几毫秒），没有意义。
     */
    @Volatile
    private var firstHitAt = 0L

    /** 取出并清空首次命中时刻；没有则返回 0。 */
    fun consumeFirstHitAt(): Long {
        val v = firstHitAt
        firstHitAt = 0L
        return v
    }

    /** 因 App 版本过低被跳过的规则 id，供诊断页展示。 */
    @Volatile
    var skippedByVersion: Set<String> = emptySet()
        private set

    /** 还有多久该重扫（0 = 不需要）。 */
    fun pendingConfirmWaitMs(pkg: String): Long = pendingConfirmWait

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
    }

    /**
     * 用订阅规则匹配一次动作。返回 null 表示「规则包没命中」或「被护栏拦下」，
     * 调用方应当继续用内置规则兜底。
     */
    fun match(
        ctx: Context,
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
        frameW: Int,
        frameH: Int,
        fgPkg: String,
    ): DramaAction? {
        if (frameW <= 0 || frameH <= 0) return null
        val all = compiledRules(ctx)
        if (all.isEmpty()) return null

        pendingConfirmWait = 0L
        val landscape = frameW > frameH
        val hasControls = DramaRules.hasPlaybackControls(pageText)
        val countdown = DramaRules.remainingCountdownSeconds(pageText)
        val listing = DramaRules.isListingPage(pageText)

        for (rule in all) {
            if (rule.packageName != fgPkg && rule.packageName != "*") continue
            val spec = rule.spec

            // 开关 0：实时判断规则开关。必须在匹配时读，不能放编译阶段 ——
            // 编译结果有 60 秒缓存，放那里会让「切换开关」延迟一分钟才生效。
            if (spec.switch.isNotEmpty()) {
                val key = RuleSwitchStore.keyOf(rule.subId, spec.switch)
                val defaultOn = switchDefaults[key] ?: true
                if (!RuleSwitchStore.isOn(ctx, key, defaultOn)) continue
            }

            // 护栏 1：列表页（首页/详情/剧场）不触发任何动作，避免误点导航
            // 抖音这类信息流 App 顶部必有「推荐/搜索」，规则显式声明 skipGuardrails 时跳过
            if (listing && !spec.skipGuardrails) continue

            // 护栏 2：正剧保护。只有 immediate 的规则（片尾）能越过它
            // 抖音侧边必有「评论/收藏/分享」，同样按 skipGuardrails 跳过
            if (hasControls && !spec.immediate && !spec.skipGuardrails) continue

            // 护栏 3：倒计时窗口内不滑动（点击「跳过」仍然允许）
            if (countdown != null && spec.action.startsWith("swipe")) continue

            // 护栏 4：横屏只允许点击跳过按钮，不做任何滑动
            if (landscape && spec.action.startsWith("swipe")) continue

            val hit = evaluate(spec, rule.regexes, nodes, pageText, frameW, frameH) ?: continue
            // 记下第一次判据命中的时刻，供检测器算响应耗时
            if (firstHitAt == 0L) firstHitAt = SystemClock.uptimeMillis()

            // 护栏 5：持久确认。同一段文案必须连续存在够 confirmMs 才算数，
            // 用来吃掉「广告→正剧」那种只闪 400ms 的过渡帧。
            // 稀疏树除外：检测器那边已经有一份 800ms 确认，重复计时会变 1.6s。
            if (spec.confirmMs > 0 && spec.id != "sparse-fallback" &&
                !confirmHeld(spec.id, pageText, spec.confirmMs)
            ) {
                // 记下还要等多久，让检测器安排一次精准重扫。
                // 判据命中了、只是确认没等够 —— 这时如果直接 return，
                // 下一次扫描要等界面事件或看门狗，响应会明显变慢。
                val remain = confirmRemainMs(spec.id, spec.confirmMs)
                if (remain > 0L && (pendingConfirmWait == 0L || remain < pendingConfirmWait)) {
                    pendingConfirmWait = remain
                }
                return null
            }

            // 护栏 6：限流。只挡「真正要动手」的那一个，不挡扫描与判据。
            if (!takeToken(rule.subId)) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastThrottleLogAt >= 2_000L) {
                    lastThrottleLogAt = now
                    Log.d(TAG, "订阅 ${rule.subId} 触发限流，暂停 ${MIN_GAP_MS}ms")
                }
                return null
            }

            val reason = reasonOf(spec)
            Log.i(TAG, "规则命中: ${spec.id} → ${spec.action} ($reason)")
            return DramaAction(
                type = hit.first,
                node = hit.second,
                reason = reason,
                immediate = spec.immediate,
            )
        }
        return null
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

    private fun evaluate(
        spec: RuleSpec,
        regexes: List<Regex>,
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
        frameW: Int,
        frameH: Int,
    ): Pair<DramaActionType, AccessibilityNodeInfo?>? {
        val action = actionTypeOf(spec.action) ?: return null

        // ===== 页面前置条件（与具体判据无关，先统一过一遍）=====
        // 设计原则：这些原语描述「这是不是一个该处理的页面」，与「是不是广告」分开。
        // 规则作者先框定作用范围，再写命中判据，两者互不干扰。

        // 1) 文案必须全含（肯定式）：描述目标页面骨架，如信息流底部的「首页」「朋友」
        if (spec.require.isNotEmpty() &&
            !spec.require.all { it.isNotBlank() && pageText.contains(it) }
        ) return null

        // 2) 控件状态必须存在（肯定式）：如「必须有可滚动容器」
        if (spec.requireState.isNotBlank() &&
            !matchNodeStateNamed(spec.requireState, nodes)
        ) return null

        // 3) 数量区间：文案/节点太少说明不是信息流页，太多说明是长列表
        if (spec.minPageTextLen >= 0 && pageText.length < spec.minPageTextLen) return null
        if (spec.minNodes >= 0 && nodes.size < spec.minNodes) return null

        // 排除条件优先于一切判据：命中任一就整条不成立。
        // 放在最前面是为了让语义最简单 —— 「这一页不是我要处理的那类页面」，
        // 后面所有判据都不用再算。
        if (spec.exclude.any { it.isNotBlank() && pageText.contains(it) }) return null
        // 结构化排除：树里有对应状态的节点就整条不成立。
        // 评论区/搜索面板打开时会出现 isEditable 输入框，用它排除比匹配提示语可靠。
        if (spec.excludeState.isNotBlank() &&
            matchNodeStateNamed(spec.excludeState, nodes)
        ) return null
        val matched = when (spec.type) {
            "pageText" -> matchText(spec, regexes, pageText)
            "viewId" -> matchViewId(spec, nodes)
            "className" -> matchClassName(spec, nodes, pageText)
            "sparse" -> matchSparse(spec, nodes, pageText)
            "adBadge" -> matchAdBadge(spec, nodes, frameW, frameH)
            "nodeState" -> matchNodeState(spec, nodes)
            "clickText" -> return clickTarget(spec, nodes, frameW, frameH)
                ?.let { action to it }
            else -> false
        }
        if (!matched) return null
        // 滑动手势不需要节点；点击类已经在上面返回
        return action to null
    }

    private fun matchText(spec: RuleSpec, regexes: List<Regex>, pageText: String): Boolean {
        val anyHit = spec.any.any { it.isNotBlank() && pageText.contains(it) }
        if (anyHit && spec.any.isNotEmpty()) return true
        // 预编译正则：不再每帧 Regex(pattern) 重编（编译比匹配本身贵得多）
        val regexHit = regexes.any { r ->
            runCatching { r.containsMatchIn(pageText) }.getOrDefault(false)
        }
        if (regexHit && regexes.isNotEmpty()) return true
        if (spec.contains.isEmpty() && spec.any.isEmpty() && spec.regex.isEmpty()) return false
        return spec.contains.all { pageText.contains(it) } && spec.contains.isNotEmpty()
    }

    private fun matchViewId(spec: RuleSpec, nodes: List<AccessibilityNodeInfo>): Boolean {
        if (spec.any.isEmpty()) return false
        return nodes.any { node ->
            val id = node.viewIdResourceName ?: return@any false
            spec.any.any { it.isNotBlank() && id.endsWith(it) }
        }
    }

    private fun matchClassName(
        spec: RuleSpec,
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
    ): Boolean {
        if (spec.any.isEmpty()) return false
        // 文案太长说明是内容页（正剧播放器也是 TextureView），不当广告处理
        if (spec.maxPageTextLen >= 0 && pageText.length > spec.maxPageTextLen) return false
        return nodes.any { node ->
            val cls = node.className?.toString() ?: return@any false
            spec.any.any { it.isNotBlank() && cls.contains(it) }
        }
    }

    /**
     * 结构判据：树里是否存在处于某个状态的节点。
     *
     * 之所以单独做一种判据类型：页面文案会随版本改，控件的布尔属性不会。
     * 「评论面板打开」最稳的判据是树里出现了 isEditable 的输入框，
     * 这比匹配「说点什么」之类提示语可靠。做成规则后，
     * 这类判断不必再写死在 App 的护栏层里。
     */
    private fun matchNodeState(spec: RuleSpec, nodes: List<AccessibilityNodeInfo>): Boolean =
        matchNodeStateNamed(spec.state, nodes)

    /** 树里是否有节点处于 [stateName] 描述的状态。 */
    private fun matchNodeStateNamed(
        stateName: String,
        nodes: List<AccessibilityNodeInfo>,
    ): Boolean {
        if (stateName.isBlank()) return false
        return nodes.any { node ->
            runCatching {
                when (stateName) {
                    "editable" -> node.isEditable
                    "clickable" -> node.isClickable
                    "scrollable" -> node.isScrollable
                    "checkable" -> node.isCheckable
                    "selected" -> node.isSelected
                    "focused" -> node.isFocused
                    else -> false
                }
            }.getOrDefault(false)
        }
    }

    private fun matchSparse(
        spec: RuleSpec,
        nodes: List<AccessibilityNodeInfo>,
        pageText: String,
    ): Boolean {
        if (spec.maxNodes >= 0 && nodes.size > spec.maxNodes) return false
        if (spec.maxPageTextLen >= 0 && pageText.length > spec.maxPageTextLen) return false
        if (DramaRules.hasPlaybackControls(pageText)) return false
        return true
    }

    private fun matchAdBadge(
        spec: RuleSpec,
        nodes: List<AccessibilityNodeInfo>,
        frameW: Int,
        frameH: Int,
    ): Boolean {
        val rect = android.graphics.Rect()
        return nodes.any { node ->
            val text = node.text?.toString().orEmpty() + node.contentDescription?.toString().orEmpty()
            if (!text.contains("广告")) return@any false
            if (spec.region != "topRight") return@any true
            node.getBoundsInScreen(rect)
            rect.right > frameW * 0.6f && rect.top < frameH * 0.3f
        }
    }

    /** 找到可点的「跳过 / 关闭」类小按钮；尺寸超限或整屏容器一律拒绝。 */
    private fun clickTarget(
        spec: RuleSpec,
        nodes: List<AccessibilityNodeInfo>,
        frameW: Int,
        frameH: Int,
    ): AccessibilityNodeInfo? {
        if (spec.any.isEmpty()) return null
        val maxW = if (spec.maxWidthRatio > 0f) frameW * spec.maxWidthRatio else frameW.toFloat()
        val maxH = if (spec.maxHeightRatio > 0f) frameH * spec.maxHeightRatio else frameH.toFloat()
        val rect = android.graphics.Rect()
        for (node in nodes) {
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            if (!spec.any.any { it.isNotBlank() && (text.contains(it) || desc.contains(it)) }) continue
            if (DramaRules.isOversizedClickTarget(node, frameW, frameH)) continue
            node.getBoundsInScreen(rect)
            if (rect.width() > maxW || rect.height() > maxH) continue
            val target = clickableSelfOrAncestor(node, frameW, frameH) ?: continue
            return target
        }
        return null
    }

    private fun clickableSelfOrAncestor(
        node: AccessibilityNodeInfo,
        frameW: Int,
        frameH: Int,
    ): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 3) {
            if (cur.isClickable && cur.isEnabled &&
                !DramaRules.isOversizedClickTarget(cur, frameW, frameH)
            ) {
                return cur
            }
            cur = cur.parent
            depth++
        }
        return null
    }

    private fun actionTypeOf(action: String): DramaActionType? = when (action) {
        "swipeUp" -> DramaActionType.SWIPE_UP
        "swipeDown" -> DramaActionType.SWIPE_DOWN
        "click" -> DramaActionType.CLICK
        "back" -> DramaActionType.BACK
        else -> null // wait / none 不是动作
    }

    // ------------------------------------------------------------ 限流

    private fun takeToken(subId: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        val last = lastActionAt[subId] ?: 0L
        if (now - last < MIN_GAP_MS) return false
        val start = windowStart[subId] ?: now
        if (now - start >= 60_000L) {
            windowStart[subId] = now
            windowCount[subId] = 0
        }
        val count = (windowCount[subId] ?: 0) + 1
        if (count > MAX_PER_MINUTE) return false
        windowCount[subId] = count
        lastActionAt[subId] = now
        return true
    }

    private fun releaseToken(subId: String) {
        lastActionAt[subId] = 0L
        val count = windowCount[subId] ?: return
        if (count > 0) windowCount[subId] = count - 1
    }

    /** 距离该规则确认满足还差多少毫秒；没在计时中返回 [confirmMs]（即需重新开始）。 */
    private fun confirmRemainMs(ruleId: String, confirmMs: Long): Long {
        val prev = confirmSince[ruleId] ?: return confirmMs
        val elapsed = SystemClock.elapsedRealtime() - prev.second
        return (confirmMs - elapsed).coerceAtLeast(0L)
    }

    /** 页面文案的指纹：hashCode 拼上长度，几乎不会碰撞，又不用存整串。 */
    private fun fingerprintOf(pageText: String): Long =
        (pageText.hashCode().toLong() shl 32) or (pageText.length.toLong() and 0xFFFFFFFFL)

    /**
     * 同一段文案连续保持够时长才算命中；文案一变就重新计时。
     *
     * **重要前提**：调用间隔由检测器的节流决定（内容事件最少隔 350ms 一次），
     * 也就是说「又扫到一次」本身已经证明了文案持续存在。
     *
     * 早先的实现要求「首帧记录 + 再等够 confirmMs」，于是 400ms 的确认
     * 实际要等两次扫描（≥700ms），500ms 的要 ≥850ms —— 白白多一倍。
     * 现在改成：只要文案没变，就用「首帧到现在」的真实时长判断，
     * 一次扫描也能过（首次记录时差值从 0 开始，若 confirmMs 小于扫描间隔，
     * 第二次扫到就直接满足）。响应因此快一个扫描周期。
     */
    private fun confirmHeld(ruleId: String, pageText: String, confirmMs: Long): Boolean {
        val now = SystemClock.elapsedRealtime()
        val fp = fingerprintOf(pageText)
        val prev = confirmSince[ruleId]
        if (prev == null || prev.first != fp) {
            confirmSince[ruleId] = fp to now
            // 文案刚变：除非规则要求 0 确认，否则至少要看一眼它是否稳住
            return confirmMs <= 0L
        }
        if (now - prev.second >= confirmMs) {
            confirmSince.remove(ruleId)
            return true
        }
        return false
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
                // 缓存优先；官方源还没拉过时用打包进 APK 的那份，保证首启可用
                val pkg = RuleStore.cached(ctx, sub.id)
                    ?: (if (sub.id in RuleStore.OFFICIAL_IDS) RuleStore.builtIn(ctx, sub.id) else null)
                    ?: continue
                if (!versionAtLeast(pkg.minAppVersion)) continue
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
                    val regexes = effective.regex.mapNotNull { pat ->
                        runCatching { Regex(pat) }.getOrNull()
                    }
                    out.add(Compiled(sub.id, pkg.packageName, effective, regexes))
                }
            }
        }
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
