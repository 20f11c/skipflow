package com.skipflow.app.rules

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.skipflow.app.BuildConfig

/**
 * 规则加载、缓存与编译（从 [RuleEngine] 分离）。
 *
 * 读订阅 → 读缓存/内置包 → 版本门槛 → 套用用户覆盖 → 预编译正则，
 * 结果缓存 [CACHE_TTL_MS]，[invalidate] 立刻失效。只读、不匹配、不发网络。
 */
object RuleCompiler {

    private const val TAG = "SDRuleCompiler"

    /** 编译结果缓存时长；[invalidate] 会立刻失效。 */
    private const val CACHE_TTL_MS = 60_000L

    @Volatile private var generation = 0
    @Volatile private var loadedGeneration = -1
    @Volatile private var loadedAt = 0L
    @Volatile private var compiled: List<CompiledRule> = emptyList()

    @Volatile private var packageNamesCache: Set<String> = emptySet()
    @Volatile private var packageNamesGeneration = -1

    /** 开关 key → 规则包声明的默认值；编译时填充。 */
    @Volatile
    var switchDefaults: Map<String, Boolean> = emptyMap()
        private set

    /** 因 App 版本过低被跳过的规则 id，供诊断页展示。 */
    @Volatile
    var skippedByVersion: Set<String> = emptySet()
        private set

    /** 订阅被增删改或重新拉取后调用，下一次匹配重新编译。 */
    fun invalidate() {
        generation++
    }

    /** 已加载规则覆盖的包名集合（带 generation 缓存，避免每帧重建集合）。 */
    fun packageNames(ctx: Context): Set<String> {
        val gen = generation
        if (gen == packageNamesGeneration) return packageNamesCache
        val names = compiledRules(ctx)
            .mapNotNullTo(HashSet()) { it.packageName.takeIf { p -> p.isNotBlank() } }
        packageNamesCache = names
        packageNamesGeneration = gen
        return names
    }

    /**
     * 取编译好的规则。
     *
     * **无锁快路径**：每帧都会调用，正常情况（缓存有效）根本不需要进
     * synchronized 块。重新编译时战锁后再复查一次。
     */
    fun compiledRules(ctx: Context): List<CompiledRule> {
        val now = SystemClock.elapsedRealtime()
        if (loadedGeneration == generation && now - loadedAt < CACHE_TTL_MS) return compiled
        return compiledRulesLocked(ctx)
    }

    @Synchronized
    private fun compiledRulesLocked(ctx: Context): List<CompiledRule> {
        val now = SystemClock.elapsedRealtime()
        if (loadedGeneration == generation && now - loadedAt < CACHE_TTL_MS) return compiled

        val out = ArrayList<CompiledRule>()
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
                    // 按旧逻辑误触发，所以宁可整条跳过。跳过单条而不是整包。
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
                    val regexes = effective.regex.mapNotNull { pat ->
                        runCatching { Regex(pat) }.getOrNull()
                    }
                    out.add(CompiledRule(sub.id, pkg.packageName, effective, regexes))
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

    private fun versionAtLeast(required: String?): Boolean =
        Version.atLeast(BuildConfig.VERSION_NAME, required)
}
