# SkipFlow 优化方案

> 状态：原方案稿正文保留为历史证据与设计基准；**部分 P0 项已在当前代码与 CI 落地**，详见下方「当前落地状态核对」。
> 范围：`core/rules`、`app`、`capture` 三个模块与 CI/发布链路。不改变判定阈值、规则语义与动作类型的前提下做优化；确需调整语义的地方单独标注。

### 当前落地状态核对（2026-12-21）

> 按仓库当前代码与 `.github/workflows/` 核对；以下仅记录已确认事实，不重写下文历史证据。

| 项 | 状态 | 当前依据 |
|---|---|---|
| A1 规则包密码学验签 | 已落地 | `core/rules/.../RuleSignature.kt`（`SHA256withECDSA` P-256）及 `RuleSignatureTest.kt` |
| A2 目标包授权与 `skipGuardrails` | 部分落地 | 本地包名授权已落地（`app/.../rules/TargetGrantStore.kt`、`RuleEngine.kt:487`、`SubscriptionController.kt`、`AppRoot.kt:541`）；`skipGuardrails` 在 `RuleGuardrails.kt:43-44` 仍由规则字段直接控制 |
| A3 更新包身份校验 | 已落地 | 主 App 与 capture `Updater.kt` 均已校验 `packageName` 与 `GET_SIGNING_CERTIFICATES` SHA-256 指纹 |
| 更新包文件提交失败判定 | 已落地 | 两个 `Updater.kt` 共用本模块 `commitDownloadedApk`，检查删除/改名/最终文件长度；app 与 capture 均有失败路径测试 |
| 更新下载 UI 回调与取消状态 | 已落地 | 主 App 下载事件切回 Main；generation token 和独立 `.part` 文件隔离取消/重启竞态；Failed 浮层可关闭并有回归测试 |
| 订阅版本回退与换源失败 | 已落地 | `RuleStore` 只在远端更新或同版本内容变化时报告更新；低版本不覆盖缓存；换源成功后才落新 URL，失败保留旧订阅与缓存 |
| 平均响应计时候选隔离 | 已落地 | `FirstHitTracker` 按候选 key 记起点，拦截/放弃时清除，确认等待保留同候选起点 |
| 横屏截图资源释放 | 已落地 | `LandscapeAdProbe` 在成功与异常路径都回收包装 Bitmap 并关闭 `HardwareBuffer`，有回归测试 |
| 旧订阅签名字段迁移 | 已落地 | 缺失/无效 `trust` 回退 `UNVERIFIED`；legacy `signed` 不再升级信任，详情无缓存包时也 fail closed |
| D1 CI 执行 core/app/capture 单测 | 已落地 | `android.yml` 执行 `:core:rules:test :app:testDebugUnitTest :capture:testDebugUnitTest` |
| D2 签名校验不吞退出码 | 已落地 | `android.yml:128,180` 与 `capture-compile.yml:62` 均已直接执行 `apksigner verify --print-certs` |
| B1 规则编译移出主线程 | 待办 | `RuleEngine.kt` 已有 `@Volatile` 快路径，但失效/过期后仍同步编译 |
| 主线程 `LogDb.query` / `flush()` | 待办 | `AppRoot.kt:166` 仍在主线程调用 `DevLog.query`，且 `LogDb.kt:117,161` 同步调用 `flush()` |
| `SafeRegex` ReDoS 加固 | 已落地 | `SafeRegex.kt` 拒绝相邻重叠量词/重复点量词/超大重复上界；`SafeRegexTest` 有恶意样例与官方规则兼容用例 |
| `capture` 单测 / `lint` / `detekt` | 部分落地 | capture 已有 APK 文件提交失败路径单测并在 Android CI 执行；lint / detekt 和采集状态机覆盖仍待补 |
| Android CI 非构建文件过滤 | 已落地 | `android.yml` push 与 pull request 对 `site/**`、`docs/**`、`**.md` 使用 `paths-ignore` |
| 规则版本引用校验 | 已落地 | `scripts/check_rule_versions.py` 对照 `rules/*.json` 检查 README 与官网；独立轻量 workflow 监听相关文件 |

---

## 0. 摘要

| 维度 | 现状 | 目标 |
|---|---|---|
| 远程规则信任 | 「签名」只看字段是否存在，UI 显示绿色「官方签名」 | 密码学验签 + 本地包名授权，护栏不可被远程关闭 |
| 更新链路 | 只校验「是 ZIP 且含 AndroidManifest.xml」 | 校验包名 / versionCode / 签名证书指纹 |
| 主线程负载 | 规则编译（读盘+JSON+正则）、全树 IPC 扫描、SP 全量读、SQLite 查询都在主线程 | 主线程零磁盘 I/O、零阻塞 IPC 放大 |
| 单帧扫描开销 | 同一批节点属性被读 5–6 遍，规则数 × 节点数线性放大 | 采集一次快照，规则侧零 IPC |
| 护栏定义 | core 一份、app 内联一份、core 内部还有第三份关键词表 | 单一来源，采集器与主应用判定一致 |
| 规则资产 | `rules/*.json` 与 `app/src/main/assets/rules/*.json` 双份手工同步 | 单源生成 + CI 校验 |
| CI 门禁 | core 单测从不执行、0 处 lint、0 处依赖扫描 | 全量单测 + lint/detekt + 依赖锁定 |
| 发布链路 | 3 处「失败也不红」，main 每次 push 自动发正式版 | fail-closed + 显式审批发布 |
| UI 层 | AppRoot 637 行、每秒 tick 整页重组、31 处 remember vs 5 处 rememberSaveable | 页面 <250 行，状态可保存、重组可跳过 |

---

## 1. 审查范围与方法

- 模块：`core/rules`（纯 JVM）、`app`（Android 客户端）、`capture`（独立采集 App），共约 22.6k 行源码。
- 维度：① 无障碍检测热路径性能与运行时稳定性 ② 架构与模块依赖 ③ 测试/CI/构建/发布 ④ 安全、隐私、网络、存储、健壮性 ⑤ Compose UI 层。
- 方式：静态阅读 + 跨文件调用链核对 + 关键结论交叉复核。所有结论均给出 `文件:行` 证据，可逐条复核。
- 约束：全程只读，未修改任何代码。

### 1.1 量化基线

| 指标 | 数值 | 证据 |
|---|---|---|
| 源码总量 | 22,619 行（app 12.3k / capture 5.2k / core 1.3k + 资源与脚本） | `wc -l` |
| 最大文件 | `capture/CaptureService.kt` 1076、`app/accessibility/DramaDetector.kt` 692、`ui/home/HomeScreen.kt` 679、`ui/subscribe/SubscribeDetailScreen.kt` 647、`ui/AppRoot.kt` 637 | 同上 |
| 单测 | 8 个类 / 49 个 `@Test` / 803 行；**0 个 androidTest** | `find -name androidTest` |
| CI 实际执行 | 23/49 个测试方法（core 的 26 个从不运行） | `android.yml:94-95` + core 为 kotlin-jvm |
| lint / detekt / ktlint | 0 处调用、0 个配置文件 | 全仓扫描 |
| 依赖管理 | 无 version catalog、无 lockfile、无 Dependabot | `settings.gradle.kts` |
| 扫描节流 | 内容变化 350ms、看门狗 3s、最小空闲 2.5s | `DramaDetector.kt:39-49` |
| 单次扫描上限 | 400 节点，每节点 1 次 `getChild` IPC | `AccessibilityTreeReader.kt:15,274,299` |
| 规则规模 | 红果 11 条 / 抖音 8 条 | `rules/*.json` |
| UI 状态 | 31 处 `remember` vs 5 处 `rememberSaveable`；414 处裸 `dp` vs 103 处 `AppSpace` | grep |
| 文案资源 | 294 条 string；ui/ 目录硬编码中文 0 处（全项目约 60 处） | grep |

### 1.2 现有优点（改造时保留）

- `core/rules` 纯 JVM，主源集除 `org.json` 外零 Android 依赖；解析 / 求值 / 模型 / 版本 / 确认冷却 / 正则安全都只在 core 一份，`app/rules` 只剩 Android 适配与存储，**无重复实现**。
- 规则缓存文件名做了路径穿越清洗（`RuleCache.kt:61-64`）；下载有 256KB 双重限长（`RuleFetcher.kt:18,107,122`）；解析有动作白名单与 `MAX_RULES=200`（`RuleParser.kt:13,16-24,40`）。
- 节点遍历有 400 上限与句柄回收（`AccessibilityTreeReader.kt:15,274-277,321-324`）。
- 采集器无障碍配置刻意不申请手势与截图（`capture/.../accessibility_service_config.xml:10-13`）。
- `RuleEngine` 已做无锁快路径 + 预编译正则（`RuleEngine.kt:418-422,469-472`）；`AppIcons` 用 LruCache 挡住每秒一次的图标解析。
- 色板 token 化并逐项标注 WCAG 实测值；`SwitchRow` / `BottomNav` 正确使用 `toggleable` / `selectable`；`ClickableToggle` 把热区从 52×32 扩到 60×40。
- 实际代码风格事实上统一（无 CRLF、无通配符 import、无 TODO/FIXME、>120 字符仅 17 行）。

---

## 2. P0 — 本轮必做（约 1–2 周）

### A. 安全与信任

#### A1 规则包「签名」是假的，UI 还显示绿色「官方签名」
- **问题**：`signature` 字段只要存在就算「已签名」，不做任何密码学校验；详情页据此用绿色显示「来源签名 / 官方签名」。任何第三方源写一行 `"signature":"x"` 即可获得官方徽章。
- **证据**：`core/rules/.../RuleParser.kt:88-90`（注释自认不做密码学校验）；`app/.../ui/subscribe/SubscribeDetailScreen.kt:403-408`；`res/values/strings.xml:183-184`
- **方案**：
  1. 规则包新增顶层 `sig` 字段（Ed25519 或 ECDSA-P256），签名对象为「除 `sig` 外全部键按字典序排序后的紧凑 JSON」的 SHA-256；解析前先规范化 + 验签（纯 JVM，可单测）。
  2. App 内置 1–2 个公钥（正式源、调试源）。`signed` 改为三态 `verified / unverified / invalid`。
  3. UI 三态分别显示「已验证（官方公钥）」「未签名」「签名无效」；未签名源不再显示绿色，改为黄色并加一行「该源内容可被其服务器任意修改」。
  4. 官方源（`RuleStore.OFFICIAL_IDS`）强制验签通过才落盘，否则拒收并保留旧缓存。
  5. `RuleParser.parse` 增加 `verify: (String) -> Boolean` 参数，保持 core 无 Android 依赖。
- **收益**：信任模型从「信任 URL」升级为「信任公钥」，消除 UI 误导。
- **工作量**：2–3 天 ｜ **验收**：未签名源不再出现绿色徽章；篡改一个字节即 `invalid`。

#### A2 远程规则可关闭护栏、可指定任意目标包与动作
- **问题**：规则包能决定「对哪个 App 做哪个动作」，并可远程关闭两道护栏；目标包名完全由规则包声明，无本地白名单与「是否安装」校验。
- **证据**：`RuleParser.kt:171`（`skipGuardrails` 为远程布尔）；`RuleEngine.kt:253,262`（护栏 1 列表页、护栏 2 正剧保护被其越过）；`RuleEngine.kt:485-498`（支持未文档化的 `package:"*"` 通配）；`RuleEngine.kt:383-388`（动作含 `swipeDown` / `back`）；`DramaDetector.kt:632-637`（`isPackageSupported` 完全由规则包决定）
- **可达攻击链**：用户被诱导订阅一个「免费规则源」，或该源/CDN 被改写，即可用 `{"package":"<任意包名>","rules":[{"type":"clickText","anchor":{"any":["确认","同意","立即支付"]},"action":"click","skipGuardrails":true}]}` 在支付类 App 前台时点击其确认按钮。剩余本地约束只有面积 <60%、倒计时与横屏不滑动、每分钟 30 次限流，都不构成有效阻断。
- **方案**：
  1. 新增本地 `TargetGrantStore`：规则包里的 `package` 首次出现时，必须在订阅详情页弹一次授权确认（「这份规则将读取并操作 XXX 的界面」），未授权的包名在 `compiledRulesLocked` 整条丢弃。授权记录只由用户点击写入，远程数据无法自授权。
  2. `package:"*"` 在 `RuleParser` 层直接拒收（schema 同步补「不支持通配」）。
  3. `skipGuardrails` 改为「远程请求 + 本地开关批准」：解析保留字段但不再直接生效，由 `RuleSwitchStore` 的本地开关控制，默认关闭。
  4. `click` 动作加文案闸门：命中目标文案若不在本地白名单（跳过/关闭/知道了/继续/下一集…）内，需本地授权；`back` 动作要求本地开关。
  5. 同步修正 `README.md:38/70/189` 的绝对化表述（现与 `docs/rules-schema.md:338-339` 不符）。
- **收益**：把「远程可直接操控任意 App」降级为「远程只能请求，用户必须逐项批准」。
- **工作量**：3–4 天 ｜ **验收**：未授权包名的规则在编译期被丢弃且有诊断记录；`skipGuardrails` 默认不生效。

#### A3 更新包只校验「是不是个 ZIP」
- **问题**：下载的 APK 全部「校验」= `length() >= 100_000` + `ZipFile` 含 `AndroidManifest.xml`。下载链路被劫持（企业 TLS 代理、用户装过自签 CA、GitHub 账号失陷）即可让用户安装任意 APK；capture 版与 debug 版是不同包名/签名，覆盖安装不强制证书一致。
- **证据**：`app/.../updater/Updater.kt:275-288`；`capture/.../Updater.kt:159-171`；全仓无 `GET_SIGNING_CERTIFICATES` / 证书指纹
- **方案**：
  1. `renameTo` 前用 `PackageManager.getPackageArchiveInfo(partFile.path, GET_SIGNING_CERTIFICATES)` 解析，校验 `packageName == ctx.packageName` 且 `longVersionCode == release.versionCode`。
  2. 取 APK 签名证书 SHA-256 与**当前已安装应用**的证书指纹比对，不一致直接判失败。
  3. 可选：release body 写 `skipflow-sha256: <hex>`，与文件实际摘要比对。
  4. `capture/Updater.kt:88` 取到 `browser_download_url` 后强制 https + host 白名单。
- **收益**：安全边界从「信任网络」降到「信任本机已装证书」。
- **工作量**：1–2 天 ｜ **验收**：替换包 / 改包名 / 改签名三种情况均被判失败且 `.part` 被清理。

#### A4 ReDoS：一条坏正则可挂死无障碍主线程
- **问题**：`SafeRegex` 只拒绝「带量词的分组」和后向引用，`.*.*.*.*!`（4 个量词 + 必然失败的尾字）可通过校验，在 4096 字符输入上是 O(n⁴)；匹配发生在无障碍主线程且 `RuleEngine.match` 只有 `finally` 没有 `catch`。
- **证据**：`core/rules/.../SafeRegex.kt:7,28,43-46`；`RuleEvaluator.kt:212`（`MAX_REGEX_INPUT_LENGTH = 4096`）、`:80-83`；`SafeRegexTest.kt:34`（断言 4 量词合法）
- **方案**：① `MAX_QUANTIFIERS` 降到 2，并拒绝相邻量词（中间无字面量分隔）；② 更稳：换 `com.google.re2j` 无回溯引擎（纯 JVM），或给每条正则加执行预算（超时 50ms 即视为不命中）；③ 补恶意样例单测，断言 4096 字符输入 100ms 内返回。
- **工作量**：1–2 天 ｜ **验收**：新增恶意样例单测通过；扫描线程在坏正则下不阻塞超过 50ms。

### B. 稳定性与性能

#### B1 规则编译（读盘 + JSON + 正则）在无障碍主线程懒触发
- **问题**：`match` 每帧调用 `compiledRules(ctx)`，缓存失效时在**无障碍主线程**同步执行 `compiledRulesLocked`：`SubscriptionStore.load`（SP 读 + JSONArray 解析）、`RuleStore.cached`（**读文件 + 整包 JSON 解析**）、`RuleStore.builtIn`（读 assets + 解析）、`RuleOverrideStore.load`、`Regex()` 编译。
- **证据**：`RuleEngine.kt:224 → 418-508`（`434/437-438/442/469-472`）；`RuleEngine.kt:41`（`CACHE_TTL_MS = 10min`）；触发点 `DramaDetector.kt:335 → 635`、`SubscriptionController.kt:97/124/265`、`AppRoot.kt:467/473`
- **方案**：`invalidate()` 不再只 `generation++`，而是把重编译投递到专用单线程 executor；主线程 `match` / `compiledPackageNames` 只读已发布的 `@Volatile` 快照，缓存失效期间**沿用旧快照**（不再同步读盘）；`onServiceConnected` 起一次后台预热。保留 generation 校验避免读到过期正则。
- **收益**：最坏几十~几百 ms 的主线程停顿降为 0，ANR 风险从「存在」降为「无」。
- **工作量**：中 ｜ **验收**：StrictMode 下无障碍线程零磁盘读写；`invalidate()` 后首帧行为有单测覆盖。

#### B2 同一批节点每帧被遍历 5–6 遍，属性重复 IPC 读取
- **问题**：采集阶段已读过 text / desc / viewId / className 做 keep 判定但不保存；`DramaRules` 5 个 helper 各自重读一遍（其中 `hasAdItemContainer` 还额外 `mapNotNull{}.toSet()` 新建 List+Set）；`RuleEvaluator` 再按规则全量扫。`LazyRuleNodes` 每帧新建包装对象，构造时立即 `idOf()` 写两张 HashMap。
- **证据**：`AccessibilityTreeReader.kt:285-290`；`DramaRules.kt:151,162-166,171,232-233,257-258`；`RuleEvaluator.kt:91-107,115-126,150-156,168-177`；`AndroidRuleNode.kt:13-31,39-52,59`
- **方案**：采集阶段把 keep 节点的 text/desc/viewId/className/bounds/clickable/enabled 一次性写入可复用的 `NodeSnapshot` 数组（对象池或原始类型数组，避免每帧 new）；`RuleNode` 适配器与 `DramaRules` 全部改读快照；`nodeId` 改懒分配（仅 `clickText` 命中才需要）；`hasAdItemContainer` 改成一次遍历里用两个布尔标记；`matchAdBadge`（`RuleEvaluator.kt:151`）不再每节点拼接字符串。
- **收益**：400 节点场景单帧 CPU 降 3–5 倍，每帧少约 10 个集合/迭代器 + N 个字符串。
- **工作量**：中 ｜ **验收**：先写「旧实现 vs 快照实现」差分单测，行为逐条等价后才替换。

#### B3 `detectAndAct` 无重入保护，`scheduleRetry` 后一次覆盖前一次
- **问题**：contentScan / retry / resume / watchdog 四个 Runnable 各自直调 `detectAndAct`，只有 watchdog 看 `lastDetectAt`，同一帧可连扫两次（两次全树 IPC）。一次 `detectAndAct` 内 `scheduleRetry` 可被调 9 次，每次 `removeCallbacks + postDelayed`，**较短的重扫延迟被较长的覆盖**——响应变慢。`retryPending` 只写不读，是死状态。
- **证据**：`DramaDetector.kt:109-114 / 153-158 / 161-165 / 168-183`；`scheduleRetry` 调用点 `399/414/429/452/472/483/497/512/556`；`:620-624`；`retryPending` `152/257/622`
- **方案**：① 加 `scanning` 重入标志，或统一为「单一定时器 + 最早到期时间 `pendingScanAt`」模型（四个来源只更新它）；② `scheduleRetry` 取 `min(已有到期, 新到期)`；③ `lastDetectAt` 最小空闲判断统一应用到所有来源；④ 删除 `retryPending`。
- **收益**：最坏扫描次数降 30–50%，修掉隐性响应延迟 bug。
- **工作量**：低 ｜ **验收**：短延迟重扫不再被长延迟覆盖（单测覆盖）。

#### B4 异常边界缺口：崩了无痕
- **问题**：事件入口与三个 Runnable 均无 try/catch（只有 watchdog 有），`RuleEngine.match` 只有 `finally` 没有 `catch`；任何异常都会杀掉整个进程（无障碍服务与 UI 同进程），且无崩溃记录。全仓无 `setDefaultUncaughtExceptionHandler`。
- **证据**：`AutoPlayAccessibilityService.kt:152`；`DramaDetector.kt:109-114,153-158,161-165` vs `:168-183`；`RuleEngine.kt:222,339`
- **方案**：① 事件入口整体包 `runCatching` 并记 `DevLog.w`；② 三个 Runnable 各包 `try/catch(Throwable)`，`finally` 保持后续调度；③ `RuleEngine.match` 升级为 `try/catch/finally`，异常返回 null；④ 新增 `SkipFlowApp : Application`（Manifest 声明）装全局崩溃处理器，把异常类名 + 栈顶 20 行写进 `LogDb`，诊断页显示「上次崩溃于 X」。
- **收益**：从「静默崩、无痕迹」变成「崩了能自恢复、能定位」。
- **工作量**：1–2 天

#### B5 主线程 I/O 与句柄泄漏（成批小改动）
| 项 | 证据 | 方案 |
|---|---|---|
| `syncTicker` 每 2 秒 `rootInActiveWindow` 且**从不 recycle** | `AutoPlayAccessibilityService.kt:117-129` | 加回收；或改为「仅在最近 1 秒无窗口事件时补查」 |
| `LogDb.append` 满 16 条在调用线程同步开事务；`query` 先同步 `flush()` | `LogDb.kt:62-69,118` | 批量 flush 永远走 executor；`query` 只读已提交数据 |
| 首页主线程跑 SQLite 查询 | `AppRoot.kt:163-167` | 移入 `Dispatchers.IO` 或由 ViewModel 产出 `StateFlow` |
| `StatsStore.bump` 每次动作 `prefs.all` 整表拷贝 + 7 个 `SimpleDateFormat` | `StatsStore.kt:39-52,122-148` | 改为每 N 次或跨天才 prune；`dayKey` 用 `ThreadLocal<SimpleDateFormat>` |
| parent 句柄从不 recycle（API<33 会耗尽节点池） | `AndroidRuleNode.kt:168`；`DramaRules.kt:203-222` | `LazyRuleNodes` 生命周期结束统一回收；或并入 B2 的快照 |
| `LandscapeAdProbe.inFlight` 无超时 → 横屏探测**永久静默失效** | `LandscapeAdProbe.kt:30,40-42,77-83` | 加 3 秒超时复位 + `DevLog`；`close()` 置标志后回调丢弃结果 |
| `LandscapeAdClassifier` 每次探测 `createBitmap` 全分辨率副本（约 10MB）+ 逐行 `getPixels` + 每格 `intArrayOf` | `LandscapeAdClassifier.kt:31-43,63-64,119,54-59,97-99` | 先缩到 1/4 再一次性 `getPixels`；偏移量提常量；grid/visited/stack 线程局部复用 |
| `KeepAliveService` 从未被 stop | `AutoPlayAccessibilityService.kt:164-177` | `onDestroy` / `onUnbind` 里 stop，关闭无障碍后不残留常驻通知 |
| `onUnbind` 不 `release()` → 重绑后两个 detector 同时跑 | `AutoPlayAccessibilityService.kt:159-162` vs `:164-177` | `onUnbind` 也 `detector?.release()` |
| `pageText` 拼接无长度上限 → 长文本页 GC 抖动 | `AccessibilityTreeReader.kt:294-297` | 单节点 `take(256)`，总长上限 8192（同步 `RuleEvaluator` 的 4096 语义） |

- **工作量**：合计约 2 天

### C. 正确性缺陷（改动极小）

#### C1 `statsTick` 从未自增 → 首页「最近活动」永不刷新
- **证据**：`AppRoot.kt:79` 声明后全文无 `++`；`recentLogLines = remember(statsTick, route)`（:163）只在**路由切换**时重算；:161 注释声称「跟着 2 秒节拍走」是半成品。
- **方案**：短期把 key 改回 `tick`；长期按 D6 改成事件推送（`DevLog` 已有内存环形缓冲，加 `MutableStateFlow` 即可）。
- **工作量**：0.5 天 ｜ **验收**：停在首页时新日志会自动出现。

#### C2 `Field` 固定 `singleLine = true` → 规则编辑页「每行一个」无法输入
- **证据**：`Controls.kt:272`（`singleLine = true`）、`:278`（`KeyboardType.Uri`）vs `RulesScreen.kt:151-165`（「包含任一（每行一个）」「正则（每行一个）」）；日志搜索框也误弹 URI 键盘。
- **方案**：`Field` 增加 `label` / `singleLine` / `keyboardType` / `minLines` 参数；规则编辑页传 `singleLine = false, minLines = 3`；`label` 用于 `contentDescription`。
- **工作量**：0.5 天

#### C3 `ClickableToggle` 用 `clickable(role = Switch)` 而非 `toggleable` → TalkBack 念不出开/关
- **证据**：`V3.kt:239-259`（:245 `label` 是死参数、:251 用 `clickable`），全项目 7 处开关受影响；对照 `Surfaces.kt:298-340` 的 `SwitchRow` 是正确范式。
- **方案**：改 `Modifier.toggleable(value, enabled, role = Role.Switch, onValueChange)`，并把 `label` 用于 `Modifier.semantics { contentDescription = label }`（或删除该参数）。
- **工作量**：0.5 天

#### C4 `minAppVersion` 行为与文档不符 → 「更新成功但规则一条没生效」
- **证据**：`docs/rules-schema.md` §8 写「整包拒收并保留旧缓存」，实现是 `RuleEngine.kt:440` 编译期静默跳过整包（规则级有 `skippedByVersion`，包级没有）。
- **方案**：二选一——① `RuleStore.fetch` 解析后立刻判 `minAppVersion`，不满足则抛 `IOException("需要 App 版本 ≥ X")` 并在详情页显示；② 保持现状但在详情页与诊断页展示「本包因需要 App ≥ X 未生效」。推荐 ①。
- **工作量**：0.5 天

### D. 工程门禁

#### D1 `core:rules` 的 26 个单测在 CI 里从不执行
- **证据**：`core/rules/build.gradle.kts` 是 `kotlin.jvm`，没有 `testDebugUnitTest` 任务；CI 只有 `gradle testDebugUnitTest`（`android.yml:94-95`）；`docs/architecture.md:76` 写的却是 `gradle :core:rules:test :app:testDebugUnitTest`。
- **方案**：CI 改为 `gradle :core:rules:test :app:testDebugUnitTest :capture:testDebugUnitTest --no-daemon --stacktrace`，并 `if: always()` 上传各模块测试报告。
- **收益**：恢复 26/49（53%）测试方法的回归保护——版本比较、规则求值、正则安全这些「编得过但行为错」的逻辑重新进门禁。
- **工作量**：改 1 行

#### D2 正式版发布链路上有 3 处「失败也不红」
- **证据**：`android.yml:74-77`（keystore 缺失只 echo 后 `exit 0`）；`app/build.gradle.kts:120`（`signingConfig = signingConfigs.findByName("release")` 可为 null → 产出未签名包）；`android.yml:108/156`（`apksigner ... | head -6` 被管道吞掉退出码）；`android.yml:154`（`ls *.apk | head -1` 照样发布）。
- **方案**：① 所有 `run:` 步骤加 `set -euo pipefail`；② release 解 keystore 缺失即 `exit 1`；③ 校验步骤改为断言证书 SHA-256 指纹；④ 发布前 `test -f app-release.apk` 并拒绝 `-unsigned.apk`；⑤ `app/build.gradle.kts` release 分支加 `signingConfig ?: error("release 必须在有签名配置时构建")`。
- **工作量**：小 ｜ **验收**：人为去掉 keystore secret，CI 必须红。

#### D3 `rules/*.json` ↔ `app/src/main/assets/rules/*.json` 双份无任何校验
- **证据**：两处文件当前逐字节一致，但无机制保证；`capture/build.gradle.kts:93` 通过 `assets.srcDir("../app/src/main/assets")` 反向引用 app 源码树；`RuleParser.parse` 失败返回 null、`RuleStore` 静默回退缓存 → 坏 JSON 让 App「静默不工作」。
- **方案**：① CI 加 `diff -r rules app/src/main/assets/rules`（失败即红）；② core 新增 `RulesAssetsTest`：断言每个 `*.json` 可解析、`packageName` == 文件名去掉 `.json`、warnings 为空、`rules.size > 0`，并断言两目录文件集合与内容一致；③ 更彻底：以根 `rules/` 为唯一源，assets 由 `Sync` 任务生成（`generated/rule-assets/rules/`，保持 `assets.open("rules/…")` 路径不变），capture 指向同一 generated 目录，删除入库的 assets 副本。
- **工作量**：0.5–1 天 ｜ **验收**：改坏一个规则 JSON，CI 必红。

#### D4 规则 / 护栏 / 择优逻辑零测试覆盖
- **问题**：`RuleGuardrails`（纯 JVM）0 测试，而 `RuleEngine.kt:251-278` 又独立实现了一遍 0–4 号护栏，`RuleEvaluator.kt:207-211` 是第三份播放控件关键词表，`DramaRules.kt:181-196` 与 `RuleEvaluator.kt:200-205` 是两份面积判定；`DramaDetector`(692)、`Updater`(331)、`LogDb`(268)、`RuleStore` 三源择优全部 0 测试。
- **方案**：
  1. 立刻给 `RuleGuardrails` 补表驱动单测（listing / playback / countdown / landscape / switch_off / skipGuardrails / immediate 七分支），并加一条「与 `RuleEngine` 0–4 号护栏语义一致」的一致性测试。
  2. `DramaRules.match` 签名改 `List<RuleNode>`（复用 `RuleEvaluatorTest` 已有的 `FakeNode` + `AndroidRuleNode` 适配器）→ 纯 JVM 可测。
  3. `RuleStore.fetchCandidates(url, download: suspend (String) -> String)` 抽成纯函数，覆盖「三源并发、版本相同保留靠前、旧版本不覆盖缓存、全部失败抛异常」。
  4. `RuleEngine.takeToken` / 冷却改注入 clock（照抄 `RuleConfirmationTracker(clock)` 范式）。
  5. `DramaDetector` 的内容变化节流与用户回滑暂停抽成纯函数 `ScanThrottle` / `UserScrollGate`。
  6. 需要 Context 的（`LogDb`、`*Store`、`Updater`）加 Robolectric；下载链路用 MockWebServer 覆盖 256KB 超限、非 2xx、超时。
- **工作量**：可拆 5 个独立小 PR ｜ **验收**：护栏、节流、择优、限流四类逻辑有单测。

---

## 3. P1 — 结构性改造（2–6 周）

### 3.1 架构

| # | 项 | 问题与证据 | 方案 | 工作量 |
|---|---|---|---|---|
| E1 | **护栏单源化** | 同一套护栏写了两遍（`RuleGuardrails.kt:35-52` vs `RuleEngine.kt:229-278`），core 内部还有第三份关键词表；`RuleGuardrails.kt:4-8` 注释已把「采集器打标与主应用动作不一致」的训练数据偏差风险写明 | ① core 内先合并：`RuleEvaluator.matchSparse` 改调 `RuleGuardrails.hasPlaybackControls`，删私有副本；② core 新增 `GuardrailContext(pageText, frameW, frameH)` 预计算（listing / hasControls / countdown / landscape），`RuleGuardrails.skipReason(spec, ctx, switchOn)`；`RuleEngine` 每轮构造一次保持 O(1)，capture 的 `RuleAdJudge.kt:59` 改用同一入口；③ `DramaRules` 面积判定复用 core 版本 | 1 天（需先补 core 单测 + 热路径性能回归） |
| E2 | **抽 `:core:updater`** | `app/.../Updater.kt:213-330` 与 `capture/.../Updater.kt:113-211` 的下载/校验/安装/版本码读取/自动检查冷却几乎逐行重复（`.part` 临时文件、`length() < 100_000`、ZipFile 校验、FileProvider、grantUriPermission、resolveActivity 兜底） | 新增 `core:updater`（android library）：`ApkDownloader`（下载 + 进度节流 + 校验）、`ApkInstaller`、`UpdateClock`、`VersionCodeReader`；两个 App 各自保留 `check()` 与 Release 模型，注入 url/UA/文件名/authority | 1 天 |
| E3 | **`RuleEngine` 拆分** | 521 行 object、18 个 `@Volatile`，编译/匹配/护栏/限流/确认冷却/诊断状态混在一起，`match` 直读 6 个全局单例，无法单测 | 拆 `RuleCompiler`（纯逻辑可测）、`RuleMatcher`、`ActionThrottle`（时间注入）、`RuleDiagnostics`（`@Volatile` 改 data class 快照）；数据源抽象 `interface RuleSource`；保留 object 门面与无锁快路径 | 2–3 天 |
| E4 | **`DramaDetector` 拆分** | 692 行单类、27 个私有字段、6 种职责，`detectAndAct` 单函数 250 行；死状态 `retryPending` / `lastActionAt`，`scheduleRetry(delay, reason)` 的 `reason` 从未使用（8 个调用点传的诊断串全被丢弃） | 沿用已有 `AdSwipeChain` 纯状态机范式拆 `ScanScheduler` / `OrangeButtonTracker` / `CountdownWindow` / `ActionExecutor` / `ActionGate`，`DramaDetector` 只留编排与 report（目标 ~120 行）；`reason` 改为写 DevLog（否则删参数） | 2 天（**必须真机冒烟**） |
| E5 | **`AppRoot` 上帝组合 + state→ui 反向依赖** | `AppRoot` 637 行承担路由、4 条轮询、权限查询、订阅控制器创建、更新全流程、日志导出、规则覆盖读写（`:447-475` 直写 `RuleOverrideStore` + `RuleEngine.invalidate()`）；`SubscriptionController.kt:17-18` 直接 import ui 的 `hostNameOf`/`toast`，文件内 7 处弹 toast；控制器用 `remember` 创建，旋转后重跑 `bootstrap()` 网络请求 | ① `hostNameOf` 移到 util，toast 改 `UiEffect` Flow，state 包不再 import ui；② 规则覆盖读写收进控制器；③ 抽 `UpdateController` / `SystemStatusState` / `HomeStatsState`；④ `when(route)` 每分支拆 `<Page>Route.kt`，AppRoot 目标 <150 行；⑤ 控制器改 ViewModel，`bootstrap()` 只跑一次 | 2–3 天（分 4 个 PR） |
| E6 | **大 UI 文件拆分** | HomeScreen 679（18 个扁平参数、`:490` 硬编码「1万+」）、SubscribeDetailScreen 647（417 行单函数、`:98` 硬编码官方源判定、`:520-523` 用中文 label 猜图标）、SubscribeComponents 548（隐式 `take(2)`/`take(4)`）、SourceManagerScreen 444 | 统一 `XScreen(state: XUiState, onEvent: (XEvent) -> Unit)`；HomeScreen 拆 `HeroCard`/`TrendCard`/`PermissionCard`/`AppTile`/`RecentActivityList`；详情页拆 6 个组件；`isOfficial` 下沉到 `SubscriptionStore`/`TargetApps`；图标选择抽 `SwitchIcon.of(sw.id)` | 约 5 天 |
| E7 | **文档与代码不一致** | `docs/architecture.md:9` 依赖图漏 `capture→core` 与 capture→app assets；:12-16 只列 3 个 core 文件实际 8 个；:44 写 `ui/RootApp.kt` 实际 `ui/AppRoot.kt`；:55 写 `ui/Overlays.kt` 实际 `ui/kit/Overlays.kt`；:17「不再有集中式大文件」与 DramaDetector 692 / HomeScreen 679 矛盾；:80-81 单测清单漏 SafeRegex / RuleConfirmationTracker；`app/src/test/.../RuleParserTest.kt` 测的是 core 的类（放错模块，也是 app 引入 `org.json` 测试依赖的原因）。`docs/rules-schema.md:343` 写「间隔 ≥ 1.5s」而代码是 `MIN_GAP_MS = 600L`；:103 写 `note` 用作日志原因而 `RuleEngine.kt:349-358` 明确改用 id；判据类型写「六种」实际 7 种；未写 `cooldownMs` 默认 1500。README 项目结构未提 `capture/` 与 `app/state/` | 按现状改文档（不反向改代码）；把 `RuleParserTest` 移到 core | 0.5 天（收益高，建议提前） |

### 3.2 UI 层

| # | 项 | 问题与证据 | 方案 | 工作量 |
|---|---|---|---|---|
| F1 | **每秒 tick 整页重组 + 主线程磁盘/Binder IO** | `AppRoot.kt:78-85` 的 1s tick 在组合中被读取，每秒使整页失效；同时每秒 3 次 SP 全量读（`:159/168/170`）+ 1 次 PackageManager IPC（`:134-136`）+ 版本号查询（`:398-400`） | `A11yState` 的 `@Volatile` 改 `mutableStateOf`/`StateFlow`；统计改「服务写入时推一次」或 `StatsStore` 暴露 `Flow`；必须轮询的部分搬 `viewModelScope + repeatOnLifecycle(STARTED)`，读盘放 `Dispatchers.IO`；版本号用 `BuildConfig.VERSION_NAME`；`targetInstalled` 用 `remember(adaptedPackages)` | 2 天 |
| F2 | **不稳定参数导致子页面无法跳过重组** | 每次重组新建 `permissions`/`stats`/`weeklyCounts`/`recentActivity` 四个 `List`（`AppRoot.kt:239/263/284/306`）并重建局部函数与 lambda；`List` 是接口，新实例必然跳过失败 | 聚合进 `@Immutable HomeUiState`；回调 `remember` 稳定化或改单一 `HomeEvent` 入口；给 `PermissionRow`/`StatItem` 加 `@Immutable` | 与 F1 一起 |
| F3 | **配置变更 / 进程恢复** | 31 处 `remember` vs 5 处 `rememberSaveable`；进程被杀后 `stack` 恢复成 `detail|xxx` 但 `subscriptions` 尚空 → `LaunchedEffect { pop() }` 把用户踢回列表且 `when` 无 `else` 兜底（`AppRoot.kt:507-512/441-446`）；深链在热启动完全失效（`singleTask` 无 `onNewIntent`，`MainActivity.kt:69` 只在初始化读一次） | ViewModel + `SavedStateHandle`；页面 UI 状态改 `rememberSaveable`；`bootstrap()` 加「本进程已初始化」标记；`when` 补 `else`；加 `onNewIntent` + `LaunchedEffect(extra)`；补 `loading` 态消除冷启动错误空态 | 2 天 |
| F4 | **无生命周期感知的轮询** | Activity 停止但未销毁时 4 条 `while(true)` 循环继续跑，继续做 SP/SQLite/PackageManager 访问（`AppRoot.kt:80-94,172-177`；`LogScreen.kt:95-105`） | 改 `repeatOnLifecycle(STARTED)` / `LifecycleResumeEffect`（需加 `lifecycle-runtime-compose`） | 0.5 天 |
| F5 | **设计系统收敛** | legacy（`Screen/Card/ListRow/Notice/SectionLabel/Footnote`）与 V3（`V3Card/V3Container/...`）两套并存、4 种页面壳（`Surfaces.kt:68-125` 页边距 16dp/圆角 16dp vs `V3.kt:55-69` 页边距 20dp/圆角 22dp vs `SourceManagerScreen.kt:123-128` 自建）；3 套分隔线、3 套行组件、2 套提示条；414 处裸 `dp` vs 103 处 `AppSpace`；13 处 `.copy(fontSize=)` 绕过字阶（含 9/10/11sp）；7 处 theme 外硬编码色值 | `LogScreen`/`DiagnosticsScreen`/`RulesScreen` 迁到 V3 壳；`V3*` 改名回统一命名并删 legacy；魔数抽 `DockMetrics`；色值回 token；字阶补档不再 `.copy` | 2.5 天 |
| F6 | **可访问性** | 触摸目标 6 类 < 48dp（`CircleIconButton` 40dp `V3.kt:219`、`CompactButton` 36dp `Controls.kt:232`、`ClickableToggle` 60×40、文字按钮 4dp 内边距）；分段控件/筛选 chips 用 `clickable` 而非 `selectable`（`SettingsComponents.kt:53`、`SourceManagerScreen.kt:196`）；首页主按钮 `contentDescription` 是「暂停自动化」但实际打开无障碍设置（`HomeScreen.kt:401-410` vs `AppRoot.kt:314-315`）；`Sheet` 不是 Dialog 无焦点陷阱；趋势图无整体语义 | `defaultMinSize(minHeight = 48.dp)` 扩热区；改 `selectable` + `selectableGroup()`；修正 contentDescription；`Sheet` 改 `ModalBottomSheet` 或 `Dialog`；图表与卡片加 `mergeDescendants` | 约 2 天 |
| F7 | **本地化** | `util/TimeText.kt:13-21` 的 `relativeTime` 硬编码中文且写死 `Locale.US`（10 处调用）；全项目约 60 处硬编码字面量（`"1万+"`、`"0 KB"`、`"Star"` 用文案做逻辑判断、图标靠中文 label 子串匹配）；仅 `values/` 一个语言目录；4 条未引用 string | `relativeTime` 改 `@Composable` 返回资源化文案；`Star` 改枚举/布尔参数；图标匹配改用 `sw.id` 或显式 `icon` 字段；补 `values-en/` 或 `values-zh-rTW/`；删无用项并给不可翻译项加 `translatable="false"` | 1.5 天 |
| F8 | **列表与输入细节** | `LogScreen`：`LaunchedEffect(keyword)` 每敲一个字符立即查库（无防抖）、`items(entries)` 无 key（每 1.5 秒整体替换 → 可见行全部重建）、`dbBytes()` 在主线程；`RulesScreen`：规则列表用 `forEachIndexed` 全量渲染而非 LazyColumn；导航切换后滚动位置丢失（`when` 换分支销毁子树） | `snapshotFlow { keyword }.debounce(300)`；`items(entries, key = …)`；`dbBytes()` 移 IO；改 `LazyColumn` + `items(pkg.rules, key = { it.id })`；滚动状态按路由提升 | 1 天 |

### 3.3 工程

| # | 项 | 问题与证据 | 方案 | 工作量 |
|---|---|---|---|---|
| G1 | **lint / detekt / ktlint 门禁** | 0 处调用、无 `lint.xml`、无 `detekt.yml`、无 `.editorconfig`、无 CODEOWNERS | `android { lint { checkDependencies = true; abortOnError = true; baseline } }` + detekt（先只开 style/complexity 警告，`MaxLineLength: 120`）+ CI 上传报告；加 `.editorconfig` 与 `.github/CODEOWNERS`（保护 `rules/`、构建文件、workflows） | 1 天 |
| G2 | **Gradle Wrapper + version catalog + 依赖锁定** | 仓库无 `gradlew`/`gradle/`（CI 靠 `setup-gradle` 指定 9.9.4，本地靠 PATH）；依赖版本在 app 与 capture 各写一遍（`app:166-169` / `capture:98-100`）；无 lockfile、无 `verification-metadata.xml`、无 Dependabot | `gradle wrapper --gradle-version 9.9.4` 并提交；新建 `gradle/libs.versions.toml`；`dependencyLocking { lockAllConfigurations() }`；`.github/dependabot.yml`（gradle / weekly） | 1.5 天 |
| G3 | **发布流程** | main 每次 push 自动发正式版且 `--clobber` 会覆盖已发布 APK（版本常量未 bump 时 tag 不变 → 新二进制覆盖旧产物）；release keystore 缺失时静默产出未签名包；debug 滚动发布会把任意 dev push 推给所有调试版用户（`Updater.kt:36-38` 写死 `debug` tag）；`concurrency: cancel-in-progress: true` 可能中断发布留下半成品；job 级 `contents: write` 对 PR 也生效 | 发布拆独立 workflow（tag 触发或 `workflow_run` + `environment: production` 审批）；main 触发加 `paths-ignore`；发布前版本守卫（远端 code 未变大则失败）；去掉 `--clobber`（tag 已存在则失败）；`build`/`publish` 拆 job 最小权限；debug 包仅 `workflow_dispatch` 或按分支拆 tag | 2 天 |
| G4 | **release 产物校验** | R8 之后从未验证无障碍服务类还在、包名/版本号与常量一致；dev/PR 从不编译 release | CI 加：`dex` 中存在 `AutoPlayAccessibilityService`、`aapt2 dump badging` 断言包名与版本、`zipalign -c -v 4`；PR 上也编一次 release | 1 天 |
| G5 | **版本号提取方式** | CI 用 `grep -oP 'val RELEASE_VERSION_NAME = "\K[^"]+'` 从 build.gradle.kts 抠版本，格式一变就抠空 → `TAG="v+"`、更新器静默失效（`android.yml:131-132,158-159`） | 注册 `printVersion` 任务统一输出；或把版本常量迁到 `libs.versions.toml` | 0.5 天 |
| G6 | **更新器版本标记契约无测试** | CI 写 `skipflow-version:` / `skipflow-code:`，更新器用正则读回，两侧格式是隐式契约，任一侧改动 → 「永远认为已是最新」（工作流注释自己点出了这个风险） | `parseBodyVersion` / `parseVersion` 改 `internal` 并补单测（覆盖缺行、tag 有无 `+`、多标记取第一个）；CI 加一步从生成的 NOTES 回读并比对 | 0.5 天 |
| G7 | **capture 模块零测试零 CI** | 5162 行无 `testImplementation`、`capture-compile.yml` 仅手动触发；`CollectorRuntime`/`CollectionStrategy`/`CollectionScheduler` 是纯 JVM 逻辑；`CaptureService.kt:28-37` 声明的 fail-closed 边界只靠注释保证 | 加 junit 依赖；补 EligibilityGate 各 fail-closed 分支、CollectionScheduler 状态机、SnapshotPolicy 单测；进 CI 与 lint | 1 天 |
| G8 | **网络层加固** | `https://` 只在 UI 层校验（`SubscriptionController.kt:312`），`RuleFetcher.download` 本身不校验 scheme；`instanceFollowRedirects = true` 无目标主机限制；无 `networkSecurityConfig` | 入口 `require(url.startsWith("https://"))`；关闭自动重定向改手工循环（最多 3 次）+ host 白名单；加 `network_security_config.xml` 显式禁明文；Updater 同样限制到 github.com / objects.githubusercontent.com | 1 天 |
| G9 | **规则缓存原子性与并发** | `writeText` 非原子，进程被杀或并发写会留半截 JSON；`.sha` 只写不校验；`checkOnly` 与 `fetch` 可对同一 sub 并发 | 写 `.tmp` → `fd.sync()` → `renameTo`；`cached()` 读回比对 `.sha`，不一致按损坏处理并记日志；`RuleStore` 同 sub 加 `Mutex` | 1 天 |
| G10 | **存储与权限收窄** | `file_paths.xml:5-9` 保留历史遗留的 `external-files-path`（Updater 实际只写 `filesDir/updates/`）；Manifest 声明 `QUERY_ALL_PACKAGES` 而 `<queries>` 只列一个包；`LogDb` 无迁移路径（`onUpgrade` 单分支、DB version 固定 1）、helper 永不 close；`LogDb` 未在 Application 层初始化 → 未开无障碍时日志页永远空白 | 删 `external-files-path`；`QUERY_ALL_PACKAGES` 补用途说明或降级；`onUpgrade` 写按版本递增的幂等迁移；`DevLog.init` 移到 `Application`；补权限用途注释 | 1.5 天 |
| G11 | **隐私** | 每帧把第三方 App 全部可见文本存进 `A11yState.lastText`（400 字符）并显示在诊断页，debug 版还写 logcat（`DramaDetector.kt:366-381`）；采集器把节点树写到公共 `Download/DSH-Go/capture/` 且 `redact()` 只覆盖手机号邮箱（`capture/Jsonl.kt:37`、`Capture.kt:96-98`）；`EntityStore` 按天 Map 与 Jsonl 输出流永不淘汰 | 诊断页只展示长度与命中关键词摘要，原文导出改为显式确认动作；导出文本头部加脱敏提示；采集器默认写应用私有目录、扩展脱敏（身份证/银行卡/URL/输入框整体替换）、按天淘汰缓存 | 2 天 |
| G12 | **并发安全声明** | `RuleEngine` 的限流/确认状态用裸 `HashMap`/`HashSet`（`:68-71,87-90`），仅编译快照标了 `@Volatile`；当前只在主线程被调，风险未暴露，但 `match` 是 public API | 给 `match` 加 `@MainThread` + debug 断言，或把限流/确认状态挪进 `@Synchronized` 的 `ThrottleState` | 0.5 天 |

---

## 4. P2 — 长期（按需）

- **split package**：core 与 app 同为 `com.skipflow.app.rules` → core 改 `com.skipflow.core.rules`（0.5 天机械重构，需同步检查 proguard keep 规则）。
- **`CaptureService` 1076 行拆分**：`executeAuto`(173 行) 与 `executeManual`(177 行) 步骤同构、失败分支组合重复约 10 次 → 抽 `CaptureAttempt`（sealed：Saved/Failed/Stale/Expired）、`SceneRuntime`、`AdTimelineBackfiller`、`WindowRootsCollector`、`ManualWaiters`，目标 <300 行（2–3 天，先补测试再动）。
- **capture UI**：单个 500 行 Composable + 18 个 remember 状态 + 文案全硬编码（strings.xml 只有 2 条）。
- **死代码清理**：`AccessibilityTreeReader` 的 `activeWindow`/`foregroundPackage`/`screenFrame`/`collectFromAllWindows` 已无外部调用方（避免有人写回「一次扫描 3 次 IPC」的旧写法）；`PowerRing`（135 行零调用）；`AppIcons.isInstalled`（三份实现之一，零调用）；`logCount` 死状态 + 无用 2 秒轮询；`retryPending`/`lastActionAt`；4 条未引用 string。
- **构建加速**：三步合并为一次 gradle 调用、开 configuration cache、远程 build cache（`settings.gradle.kts` 加 `buildCache` 块）。
- **仪器化冒烟**：0 个 androidTest；加最小冒烟（启动 MainActivity + 断言无障碍服务 `AccessibilityServiceInfo` 可解析），`reactivecircus/android-emulator-runner` 夜间跑。
- **深色模式一致性**：`values-night/themes.xml` parent 是 `Theme.Material.Light.NoActionBar`（夜模式用亮主题），`windowBackground` 纯黑而 `DarkPalette.canvas` 是 `#07112D`；强制 LIGHT + 系统深色时冷启动会闪黑帧。
- **字体缩放**：多处固定 dp 高度 + 9/10/11sp 小字，fontScale 1.3+ 会裁切。
- **动态色（可选）**：`AppTheme` 未接 `dynamicLightColorScheme`，`MaterialTheme` 未传 `typography`。
- **JDK 矩阵**：README 声称 JDK 17–21 可用、JDK 25 会崩，CI 只跑 temurin 17。

---

## 5. 实施路线

| 批次 | 内容 | 周期 | 验收标准 |
|---|---|---|---|
| **① 止血** | D1 core 单测进 CI、D2 发布 fail-closed、D3 规则资产门禁、G6 版本标记契约测试、C1–C4 四个功能缺陷、B3 重入与重扫覆盖、B4 异常边界、B5 小改动 | 1 周 | CI 绿且 core 26 个测试被执行；首页最近活动会刷新；多行规则可输入；TalkBack 能念开关状态；去掉 keystore secret 时 CI 必红 |
| **② 稳定与信任** | B1 编译移出主线程、B2 节点快照化、A4 ReDoS、A3 更新包校验、A1+A2 规则签名与本地授权、G8/G9 网络与缓存加固 | 2–3 周 | StrictMode 下无障碍/UI 线程零磁盘写；单帧扫描 CPU 降 ≥3 倍；未签名源不再显示「官方签名」；替换 APK 必被判失败 |
| **③ 结构** | E1 护栏单源、E2 `:core:updater`、E3 RuleEngine 拆分、E4 DramaDetector 拆分、E5 AppRoot→ViewModel、F1/F2/F5 设计系统收敛与重组、G1 lint/detekt、G2 Wrapper + version catalog | 3–4 周 | 单文件 <300 行；护栏/节流/择优/限流有单测；lint 与 detekt 进 CI |
| **④ 长尾** | G3 发布流程改造、G7 capture 测试与 CI、G10/G11 存储隐私、E7 文档校正、P2 各项 | 按需 | 文档与代码零不一致；capture 进 CI；release 产物有校验 |

### 风险与回滚

- **②③ 批次的热路径改造**（B2 节点快照化、E1 护栏单源、E4 DramaDetector 拆分）必须先写「旧实现 vs 新实现」的差分单测，并按 `docs/architecture.md:80-82` 的要求在真机冒烟（红果片尾 / 开屏 / 横屏 + 抖音信息流 / 直播卡）后才能合入。
- **A1/A2 信任模型改造会改变现有第三方源的行为**（未签名源降级显示、未授权包名规则失效），属于预期的语义收紧；需在更新日志中说明，并保留「沿用上次缓存」的回退路径。
- **D3 若采用「单源生成」方案**，需保持 `generated/rule-assets/rules/` 子目录名不变，`assets.open("rules/…")` 路径才不会受影响；同时确认 app assets 目前只有 `rules/`，无其它资产会被误打包。
- 每项改造互相独立，建议单项独立 PR，任何一项出问题可单独回滚。

---

## 6. 附：优先修复清单（按 收益/成本 排序的前 12 项）

| 排序 | 项 | 类别 | 工作量 |
|---|---|---|---|
| 1 | D1 core 单测进 CI | 工程 | 改 1 行 |
| 2 | C1 `statsTick` 死变量 → 最近活动永不刷新 | 缺陷 | 0.5 天 |
| 3 | C2 `Field` 单行 → 多行规则无法输入 | 缺陷 | 0.5 天 |
| 4 | C3 开关无 toggleable 语义 | 可访问性 | 0.5 天 |
| 5 | B3 重入保护 + 重扫延迟覆盖 | 性能/正确性 | 低 |
| 6 | D2 发布链路 fail-closed | 工程 | 小 |
| 7 | D3 规则资产门禁 | 工程 | 0.5–1 天 |
| 8 | C4 `minAppVersion` 静默失效 | 缺陷 | 0.5 天 |
| 9 | B5 主线程 I/O 与句柄泄漏（成批） | 稳定性 | 2 天 |
| 10 | A3 更新包签名校验 | 安全 | 1–2 天 |
| 11 | A4 ReDoS | 安全/稳定性 | 1–2 天 |
| 12 | B1 规则编译移出主线程 | 稳定性 | 中 |
