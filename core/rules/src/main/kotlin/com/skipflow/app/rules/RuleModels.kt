package com.skipflow.app.rules

/**
 * 规则数据层模型。
 *
 * 规则包是纯数据（见 docs/rules-schema.md）：这里只负责「拿进来、校验、展示」，
 * 不含任何匹配逻辑，也不允许出现可执行内容。
 */

/**
 * 一条订阅源，对应 UI 订阅列表的一行。
 *
 * 失败信息不回滚已有字段：`version` / `ruleCount` 表示**最近一次成功**的结果，
 * `lastError` 单独记录失败原因，这样「更新失败 · 沿用缓存」才有东西可展示。
 */
data class RuleSubscription(
    val id: String,
    /** 拉取地址。官方源的 CDN 地址在 [RuleStore] 里有 raw 回退，其余域名原样使用。 */
    val url: String,
    val name: String,
    val enabled: Boolean = true,
    /** 启动 / 手动刷新时是否顺带拉取。 */
    val autoUpdate: Boolean = true,
    /** 最近一次成功拉到的规则包版本，仅展示。 */
    val version: String? = null,
    val ruleCount: Int = 0,
    /** 规则包要求的最低 App 版本；高于当前版本时整包拒收（旧 App 不会被新规则带崩）。 */
    val minAppVersion: String? = null,
    /** 兼容旧字段：等于 trust == VERIFIED_OFFICIAL。新代码请用 [trust]。 */
    val signed: Boolean = false,
    /** 信任状态：已验证官方 / 未签名第三方 / 签名无效（Kimi优化方案 §3.1）。 */
    val trust: RuleTrust = RuleTrust.UNVERIFIED,
    val lastCheckedAt: Long = 0L,
    /** 最近一次失败原因，成功后清空。UI 折行显示，不要塞长堆栈。 */
    val lastError: String? = null,
)

/**
 * 一条规则：在什么条件下、对什么节点、做什么动作。
 *
 * 字段默认值就是「没有声明」时的语义：负数表示不约束，[region] = "any" 表示不限区域。
 */
data class RuleSpec(
    val id: String,
    /** pageText | viewId | className | clickText | sparse | adBadge */
    val type: String,
    /** swipeUp | swipeDown | click | back | wait | none */
    val action: String,
    /** 文案 / 资源 ID / 类名的「包含任一」集合。 */
    val any: List<String> = emptyList(),
    /** 正则判据。这里放原始串，编译由引擎负责（便于缓存序列化与日志复现）。 */
    val regex: List<String> = emptyList(),
    /** 类名子串判据。 */
    val contains: List<String> = emptyList(),
    /**
     * 排除条件：整页文案里**任一**出现，这条规则就不命中。
     *
     * 为什么需要它：规则原先只有「命中」判据，没有「反向」判据，
     * 于是「同一个词在 A 页面是广告特征、在 B 页面是正常 UI」这种情况
     * 没法用规则表达，只能去改 App 代码 —— 改一次代码要重发整个 App，
     * 而规则包本来就是热更新的。
     *
     * 典型用例（抖音）：
     * - 「直播中」在信息流直播卡上是广告特征，但在商品页/店铺页是直播间入口；
     * - 「已售5万+」在带货卡上是成交凭证，但在商品详情页是商品销量。
     * 有了 exclude，这些区分可以完全写在规则包里。
     */
    val exclude: List<String> = emptyList(),
    /**
     * 正向前置条件（文案版）：**整页文案必须全部包含这些子串**，否则整条不命中。
     *
     * 与 [exclude] 的区别是思路相反：
     * - `exclude` 是「出现这些就排除」，属于**否定式**，需要穷举所有不该处理的页面；
     * - `require` 是「必须先是这种页面」，属于**肯定式**，只需描述目标页面的骨架。
     *
     * 为什么需要 require：信息流之外还有很多页面类型（商品详情、店铺主页、
     * 商品列表、搜索结果…），用 exclude 一个个排除会一直漏。
     * 反过来先确认「这是信息流视频页」（有底部导航「首页」「朋友」），
     * 不满足就完全不动，能一次性覆盖所有非视频页。
     */
    val require: List<String> = emptyList(),
    /**
     * 排除条件（结构版）：树里存在处于该状态的节点时，整条不命中。
     *
     * 与 [exclude] 是同一语义的两个维度 —— 一个按文案排除，一个按控件状态排除。
     * 典型用例：评论区浮层打开时，底下视频的节点仍在树里，文案判据照样命中，
     * 但这时用户在看评论，不该动作。判定「浮层打开了」最稳的方式就是
     * `excludeState = "editable"`（有输入框 = 评论/搜索面板展开）。
     */
    val excludeState: String = "",
    /** 正向前置条件（结构版）：树里**必须存在**处于该状态的节点，否则整条不命中。 */
    val requireState: String = "",
    /** 整页文案长度上限，用来把「正剧播放器」和「几乎没有文案的广告页」区分开。 */
    val maxPageTextLen: Int = -1,
    /** 整页文案长度下限：文案太短说明不是信息流页（信息流必然有大段描述）。 */
    val minPageTextLen: Int = -1,
    /** 节点数上限，稀疏树兜底用。 */
    val maxNodes: Int = -1,
    /** 节点数下限：信息流视频页节点数不会太少（实测中位 150）。 */
    val minNodes: Int = -1,
    /** 命中节点相对屏幕的尺寸上限，用来排除整页创意容器。 */
    val maxWidthRatio: Float = -1f,
    val maxHeightRatio: Float = -1f,
    /**
     * `nodeState` 判据要匹配的节点状态名。
     *
     * 可选值对应 AccessibilityNodeInfo 上的布尔属性：
     * - `editable`   输入框（评论面板、搜索框打开时的典型标志）
     * - `clickable`  可点击
     * - `scrollable` 可滚动
     * - `checkable`  可选中的控件（复选框/开关）
     * - `selected`   已选中
     * - `focused`    已聚焦
     *
     * 这些是**结构判据**而不是文案判据：控件的属性不会随 App 改文案而失效，
     * 比猜「说点什么」这类提示语可靠得多。放进规则后，
     * 「评论区打开时不介入」这种事就不必写死在 App 里。
     */
    val state: String = "",
    /** any | topRight | topLeft */
    val region: String = "any",
    /** true = 不受动作冷却限制（片尾续播用）。 */
    val immediate: Boolean = false,
    val cooldownMs: Long = 1500L,
    /** 条件需持续成立多久才算命中，0 = 立即命中。 */
    val confirmMs: Long = 0L,
    /**
     * 这条规则是否用于判定“当前页面是广告”。
     *
     * 采集器会按它给快照打 `source=rule` 的 ad 标签；片尾续播、仅作倒计时等待等
     * 非广告规则必须保持 false，避免把正常内容标成广告。规则作者显式声明的值优先；
     * `adBadge` 这类只识别广告角标的规则默认按 true 处理（由采集器判定）。
     */
    val markAsAd: Boolean = false,
    /**
     * true = 跳过「列表页 / 正剧播放」两道通用护栏。
     * 这两道护栏是按短剧 App 的词汇设计的（推荐/首页=列表，倍速/选集=正剧），
     * 抖音等信息流 App 顶部必有「推荐/搜索」、侧边必有「评论/分享」，
     * 套用会导致规则永远不触发。只在规则显式声明时跳过，红果规则不受影响。
     */
    val skipGuardrails: Boolean = false,
    /**
     * 用户可切换的开关分组。
     *
     * 规则包自己声明「这条规则属于哪个开关」，用户在 App 里按开关名切换，
     * 不用关心具体规则。空字符串表示不可关闭（基础规则，如广告标识）。
     *
     * 例：抖音直播间引流属于「直播间」，默认关闭 —— 很多直播是正常内容，
     * 由用户决定要不要划走。
     */
    val switch: String = "",
    /**
     * 这条规则自身要求的最低 App 版本；不填表示跟随规则包的 minAppVersion。
     *
     * 为什么需要它：规则包级的 minAppVersion 是「整包丢弃」，
     * 一旦新规则用了旧引擎不认识的新判据字段，旧版会连**其它能用的规则**一起丢掉。
     * 而什么都不做又会让旧引擎静默忽略新字段、按旧逻辑误触发。
     *
     * 折中方案：包级 minAppVersion 保持宽松（让整包能加载），
     * 用到新能力的规则自己标一条 minRuleVersion，旧引擎精确跳过这几条。
     */
    val minAppVersion: String = "",
    val note: String = "",
)

/**
 * 规则包声明的开关。用户看到的是 [label]，切换后影响所有 [switch] 相同的规则。
 */
data class RuleSwitch(
    /** 内部标识，规则里的 `switch` 字段用它匹配。 */
    val id: String,
    /** 界面上显示的名字。 */
    val label: String,
    /** 说明这条开关控制什么。 */
    val description: String,
    /** 默认是否开启。 */
    val defaultOn: Boolean,
)

/**
 * 解析后的规则包。
 *
 * [warnings] 记录被丢弃的规则（含 id）和降级项：包整体可用，但不完整。
 * 解析失败返回 null，调用方继续用旧缓存。
 */
data class RulePackage(
    val schemaVersion: Int,
    val name: String,
    val packageName: String,
    val version: String,
    val minAppVersion: String?,
    val rules: List<RuleSpec>,
    /** 兼容旧字段：等于 trust == VERIFIED_OFFICIAL。新代码请用 [trust]。 */
    val signed: Boolean,
    /** 信任状态：已验证官方 / 未签名第三方 / 签名无效（Kimi优化方案 §3.1）。 */
    val trust: RuleTrust = RuleTrust.UNVERIFIED,
    /** 规则包声明的开关，UI 据此渲染；空表示这个包没有可切换项。 */
    val switches: List<RuleSwitch> = emptyList(),
    val warnings: List<String> = emptyList(),
    /** 本地缓存写入时间；从磁盘读出来时由 `<subId>.meta` 补齐。 */
    val fetchedAt: Long = 0L,
    /** 规则包声明的项目地址（homepage），设置页「已适配应用」每行点进去用。 */
    val homepage: String? = null,
)
