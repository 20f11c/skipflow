# SkipFlow · Kimi优化方案

> 文档性质：架构与机制优化建议，**不包含代码改动，也不要求一次性重构**。
>
> 审查日期：2026-12-20
>
> 审查范围：`core/rules`、`app`、`capture`、官方规则资产、Gradle 配置、GitHub Actions 与现有文档。
>
> 说明：结论主要来自当前代码的静态审查；文中性能数值均为后续验收预算，不是已实测结果。已有的《优化方案》和《APK 更新链路可靠性与完整性》继续作为专项实施参考，本文负责统一目标架构、优先级和迁移顺序。

---

## 0. 执行摘要

SkipFlow 已经具备几个很好的基础：纯 JVM 规则核心、声明式规则包、本地护栏、内置规则离线兜底、节点数上限、采集器资格闸门与有界调度器。当前不需要推倒重写，真正需要解决的是以下四组结构性问题：

1. **信任边界没有完全闭合**：远程规则不仅能描述匹配，还能指定包名、动作以及部分护栏绕过；`signature` 目前不是密码学签名，却可能展示为“官方签名”。
2. **运行时仍由多个全局状态和多个定时回调共同驱动**：规则编译可能在无障碍主线程读盘，扫描入口存在重入和重扫覆盖风险，匹配结果依赖 `null + last*` 状态补充语义。
3. **主应用与采集器尚未形成完整的同源回归闭环**：采集器已有较清晰的纯状态机，但主应用没有复用其调度思路；快照也尚未成为主应用规则变更的标准回归输入。
4. **工程门禁低于代码复杂度**：49 个 JVM 测试中，`core/rules` 的 26 个未被当前 CI 命令覆盖；`capture` 没有测试与常规 CI，发布链路仍有失败不中断或覆盖既有产物的路径。

建议采用 **“先收口边界，再统一运行时，最后拆分 UI”** 的顺序，而不是先做大文件搬家或增加大量 Gradle 模块。

| 优先级 | 目标 | 核心结果 |
|---|---|---|
| P0 | 可信、可恢复、可验证 | 规则与 APK 有明确信任边界；扫描单线程串行；异常可诊断；核心测试和发布校验全部进入 CI |
| P1 | 热路径清晰且可回归 | 后台发布不可变规则快照；单帧只采集一次；匹配返回结构化 Decision；主应用与采集器共用护栏和回放样本 |
| P2 | 状态与 UI 可长期维护 | ViewModel/StateFlow 取代根组合轮询；订阅、更新、统计、系统状态分属明确；页面只消费 UiState |
| P3 | 工程与产品体验持续演进 | 依赖可复现、规则资产单源、隐私默认最小化、可访问性和设计系统统一 |

### 建议首先落地的八项

1. CI 显式执行 `:core:rules:test`，并给 `capture` 纯逻辑补测试后纳入同一门禁。
2. 官方规则密码学验签；第三方规则采用“未签名但经用户授权”的独立状态，不能显示官方徽章。
3. 增加本地目标包与动作能力授权，禁止远程通配包名和默认绕过护栏。
4. 更新 APK 校验大小、SHA-256、包名、versionCode 与签名身份，发布清单从实际 APK 生成。
5. 将主应用多个扫描回调合并为“单调度器、单活动扫描、最早到期优先”。
6. 规则编译移出无障碍主线程，失效期间继续使用上一份完整快照。
7. 把 `NoMatch`、`Rejected`、`Suppressed`、`Action`、`Error` 分开，消除 `null` 与全局 `last*` 的组合语义。
8. 建立“真实快照回放 + 差分结果对比”门禁，再开展节点快照化和检测器拆分。

---

## 1. 当前架构评估

### 1.1 量化基线

| 项目 | 当前情况 | 架构含义 |
|---|---|---|
| 主源码规模 | 三个模块主源码约 18,370 行 Kotlin | 已需要明确运行时边界，但尚不需要大规模微模块化 |
| 较大文件 | `CaptureService` 1,076 行、`DramaDetector` 692 行、`HomeScreen` 679 行、`AppRoot` 637 行、`RuleEngine` 521 行 | 风险主要来自职责耦合，不只是行数 |
| JVM 测试 | 49 个 `@Test`：core 26、app 23 | 核心测试数量已有基础，但 CI 执行范围不完整 |
| Android 仪器测试 | 未发现 `androidTest` | 无障碍服务、APK 升级和 Compose 生命周期缺少设备级兜底 |
| capture 测试 | 未发现测试源集和测试依赖 | 已有纯状态机却没有转化为回归资产 |
| 单帧节点上限 | 400 | 有界扫描方向正确，应保留 |
| 主应用扫描节奏 | 内容变化最小间隔 350ms，看门狗 3s | 参数不应先改，先修正调度语义再测性能 |
| 构建复现 | 未提交 Gradle Wrapper、version catalog、依赖锁定 | 本地与 CI 的依赖解析和构建入口不够稳定 |

### 1.2 值得保留的设计

- `core/rules` 保持纯 JVM，规则模型、解析、求值、版本比较、确认与冷却均具备较好的可测试性。
- 规则包有 256 KB 下载上限、200 条规则上限、动作白名单、正则预编译与安全检查。
- 规则拉取失败后可沿用缓存，再回退内置资产，符合“不确定就不动作”的产品方向。
- 节点遍历有 400 节点上限，并对多数节点句柄做了回收。
- `DramaRules` 的列表页、播放控件和倒计时判断已经委托给 `RuleGuardrails`，说明护栏单源化已经开始，不需要重复建设一套关键词体系。
- `capture/CollectionScheduler.kt` 已具备单一 pending 槽、有界手动队列、任务代次、取消和最早到期语义，可作为主应用调度改造的参考实现。
- `capture/CollectorRuntime.kt` 的资格判定、变化检测和保存策略均为纯逻辑；`MetricsAggregator` 已采用聚合指标而非默认保存页面文本，这一方向应反哺主应用。

### 1.3 当前主要矛盾

当前架构同时存在两种演进方向：

- 一边是“通用规则引擎”：订阅包决定支持哪些应用，`core/rules` 提供通用求值。
- 另一边是“红果专用内置策略”：`DramaRules`、横屏橙色探测、特定原因字符串和特殊规则 id 仍参与通用流程。

这并非必须立即删除的历史包袱，但需要明确为 **LocalRuleProvider / DeviceSpecificStrategy** 等受控扩展，而不是继续与通用匹配流程交叉判断。否则每新增一种场景，都可能再增加一个特殊 id、一个额外重扫入口和一套旁路状态。

---

## 2. 建议的目标架构

### 2.1 总体依赖方向

```mermaid
flowchart TB
    UI[Compose 页面\n只渲染 UiState / 发送 UiEvent] --> VM[ViewModel / Feature Controller]
    VM --> REPO[Subscription / Update / Stats Repository]
    REPO --> STORE[SharedPreferences / Cache / SQLite]

    A11Y[AutoPlayAccessibilityService\n生命周期与系统 API 适配] --> SCHED[ScanScheduler\n单活动扫描 / 最早到期]
    SCHED --> FRAME[FrameReader\n一次采集 FrameSnapshot]
    FRAME --> SESSION[DetectionSession\n场景与代次隔离]
    SESSION --> DECISION[Rule Decision\nAction / NoMatch / Rejected / Suppressed / Error]
    DECISION --> GATE[ActionGate\n授权 / 护栏 / 确认 / 冷却 / 限流]
    GATE --> EXEC[ActionExecutor\n唯一动作出口]

    RS[RuleRepository\nIO 拉取 / 原子缓存] --> COMPILER[RuleCompiler\n后台编译]
    COMPILER --> SNAP[Immutable CompiledSnapshot\n原子发布]
    SNAP --> SESSION

    CORE[core:rules\n模型 / 解析 / 求值 / 护栏 / 状态机] --> SESSION
    CORE --> CAPTURE[capture\n采集 / 标注 / 回放]
    FIXTURE[匿名化快照与期望结果] --> CORE
    FIXTURE --> CAPTURE
```

实施时先按包和接口完成边界，不必立刻新增很多模块。建议只保留以下模块决策：

- `core/rules`：继续承载所有可脱离 Android 的规则语义。
- `app`：承载 Android 节点适配、动作执行、数据持久化与 UI。
- `capture`：继续作为独立采集工具，但复用 core、测试夹具和更新核心语义。
- `core/updater`：仅在主应用和采集器更新状态机统一后再抽模块，避免先抽模块、后改协议造成二次返工。

### 2.2 五类状态必须分开

| 状态 | 生命周期 | 唯一所有者 | 不允许承担的责任 |
|---|---|---|---|
| `CompiledSnapshot` | 一次规则配置代次 | RuleRepository / RuleCompiler | 不读取 AccessibilityNodeInfo，不持有 UI 状态 |
| `FrameSnapshot` | 一次扫描 | FrameReader / 当前扫描任务 | 不跨帧保存原始页面文本，不持有 Service |
| `DetectionSession` | 前台包 + 窗口/场景代次 | DetectionSession | 不直接读 SharedPreferences，不触发网络 |
| `ActionState` | 订阅/规则/会话作用域 | ActionGate | 不作为全局诊断字符串的替代品 |
| `UiState` | ViewModel 生命周期 | 各 Feature ViewModel | 不直接遍历节点树，不执行 APK 或规则文件 I/O |

当前 `RuleEngine` 同时持有编译、匹配、确认、冷却、限流和诊断状态，`AppRoot` 同时持有导航、轮询、更新、日志和订阅入口。上述拆分的关键不是类的数量，而是让每一类状态只有一个明确的生命周期和写入口。

### 2.3 一次扫描的目标流程

```text
事件/看门狗/手动检测
  → ScanScheduler 合并请求，保证最多一个活动扫描
  → 读取前台身份并建立/校验 DetectionSession
  → 一次生成有界 FrameSnapshot
  → 使用当前 CompiledSnapshot 求值
  → 返回结构化 Decision 与下一次建议扫描时间
  → ActionGate 做本地授权、确认、冷却和限流
  → ActionExecutor 执行并回传真实结果
  → 记录一次结构化 ActionEvent
  → 所有节点、父节点和截图资源在统一边界释放
```

核心原则是：**匹配只产出建议，本地 ActionGate 才决定是否允许动作；执行结果再反向更新状态，不能在匹配阶段提前记为成功。**

---

## 3. P0：可信边界与运行稳定性

### 3.1 规则信任从“URL 信任”升级为“签名 + 本地授权”

**当前证据**

- `RuleParser.kt:88-90`：只要存在 `signature` 字段就设置 `signed=true`，不做密码学校验。
- `SubscribeDetailScreen.kt:403-408`：`signed` 可显示为“官方签名”。
- `RuleParser.kt:148-175`：远程包可声明动作、`immediate` 和 `skipGuardrails`。
- `RuleEngine.kt:485-498`：存在 `package="*"` 的通配规则路径。
- `RuleEngine.kt:632-636` 所在检测链路与 `DramaDetector.kt:632-636`：包名支持范围来自已编译规则。

**建议机制**

1. 将信任状态改为 `VerifiedOfficial`、`UnsignedThirdParty`、`VerifiedThirdParty`、`InvalidSignature`，不能再以单个 Boolean 表达。
2. 官方源必须验签通过才进入新缓存；签名失败保留旧快照，不得回退到“未签名也接受”。
3. 签名内容使用明确的规范化规则和算法套件，并带 `keyId`，支持公钥轮换；不要在每个调用点自行拼接签名字段。
4. 新增本地 `TargetGrant`：首次出现目标包时，由用户明确允许“读取该应用节点并执行所列动作”。授权至少绑定订阅 id、目标包名和规则内容代次。
5. 将动作拆成能力：滑动、点击、小尺寸关闭按钮点击、系统返回。系统返回和护栏绕过默认不授予第三方源。
6. 禁止远程通配包名；确需通用规则时，应让用户在本地选择目标包，而不是由规则包声明 `*`。
7. `skipGuardrails` 不应是远程布尔开关。建议改为“规则请求的能力”，最终由本地策略决定；官方规则也应受到同一模型约束。
8. 本地规则覆盖是用户主动编辑，仍应经过相同解析、正则安全和本地授权检查。

**推荐策略矩阵**

| 能力 | 官方已验签 | 第三方已授权 | 未授权或签名无效 |
|---|---:|---:|---:|
| 在已批准包名内做只读匹配 | 是 | 是 | 否 |
| 小按钮点击、普通滑动 | 是 | 按本地授权 | 否 |
| `back`、跨包、通配包 | 默认否 | 默认否 | 否 |
| 绕过列表页/正剧保护 | 本地策略明确批准 | 默认否 | 否 |
| 自动启用新增高风险开关 | 否 | 否 | 否 |

**迁移与验收**

- 旧第三方订阅可继续展示，但未完成包授权前保持只读或不启用，并给出一次性迁移说明。
- 篡改签名内容、伪造 `signature`、声明新包名、声明通配包名均不能获得额外权限。
- 删除订阅或更换 URL 后，旧授权不能无条件继承给不同内容。
- 官方内置资产与远程官方规则使用同一信任策略，内置包也应有可验证的来源元数据。

### 3.2 更新链路采用“清单—校验—原子提交—待安装”协议

**当前证据**

- `app/updater/Updater.kt:131-135`：版本仍依赖 Release HTML/正文标记。
- `Updater.kt:198-204`：对象级全局取消标志，多任务之间可能相互影响。
- `Updater.kt:275-288`：APK 校验主要是最小长度和 ZIP 中存在 `AndroidManifest.xml`。
- `Updater.kt:290-298`：旧 final 删除和 `renameTo` 返回值未形成可靠的原子提交语义。
- `capture/Updater.kt` 与主应用存在另一套相似实现。

**方案**

直接按现有 `docs/optimization-updater.md` 的专项设计推进，本文补充两条架构约束：

1. 更新核心只依赖 `UpdateChannel` 配置，不应知道 Compose、Toast 或具体页面；主应用与采集器共享状态转换和测试夹具。
2. `ReadyToInstall` 只代表安装包已验证，返回 App 后重新读取已安装 versionCode 才能转为 `Installed`。

**最低验收**

- 截断、超长、哈希错误、包名错误、低版本、串渠道、错误签名全部在安装前失败。
- 取消、旋转、切后台、旧任务回调和残留 part 不会覆盖新任务状态。
- 检查失败不能显示“已是最新”，打开系统安装器不能显示“安装成功”。
- 正式版缺少签名材料、APK 验证失败或清单与 APK 不一致时，发布任务必须失败。

### 3.3 建立统一异常边界和完整服务生命周期

**当前证据**

- `DramaDetector.kt:109-183`：只有看门狗 Runnable 有较完整的异常保护，其余扫描入口没有同等保护。
- `RuleEngine.kt:206-345`：`match` 有 `finally`，没有统一异常结果；异常可能穿过检测入口。
- `AutoPlayAccessibilityService.kt:159-162`：`onUnbind` 未释放 detector。
- `AutoPlayAccessibilityService.kt:164-177`：销毁时未明确停止 KeepAliveService。
- `AutoPlayAccessibilityService.kt:117-129`：`syncTicker` 获取 root 后未在该路径统一回收。
- `LandscapeAdProbe.kt:37-83`：若系统始终不回调，`inFlight` 可能长期保持 true。
- `AndroidRuleNode.kt:165-171` 与 `DramaRules.kt:203-221`：父节点句柄需要纳入统一所有权。

**建议机制**

- 服务入口、调度器、单帧采集、规则求值、动作执行分别设置异常边界；最外层兜底不能代替内层错误分类。
- 用统一 `close/release` 所有权处理 detector、Handler 回调、截图执行器、前台服务和节点句柄；`onUnbind` 与 `onDestroy` 都走幂等释放。
- 每帧使用 `FrameResources` 或等效作用域登记原生节点和临时父节点，扫描结束统一释放；动作需要节点时，仅将目标句柄所有权转交给 ActionExecutor。
- 截图请求带超时、代次和 closed 标志；超时或旧代次回调必须释放资源并丢弃结果。
- 记录结构化错误码、阶段、包名和规则 id，不默认记录完整页面文本。
- 全局崩溃记录只能作为最后兜底，不能用 `catch Throwable` 掩盖编程错误；恢复后必须重建一致的 Session。

**验收**

- 在事件入口、正则求值、节点读取、截图回调和动作执行分别注入异常，服务不进入无声死状态，后续看门狗仍能工作。
- 重复解绑/销毁/重绑后最多存在一个 detector、一个 watchdog 和一个保活服务。
- 连续扫描与点击父节点场景下，节点句柄和截图资源不持续增长。

### 3.4 主应用调度改为单状态机

**当前证据**

- `DramaDetector.kt:107-183`：contentScan、retry、resume、watchdog 四类 Runnable 都能进入 `detectAndAct`。
- `DramaDetector.kt:620-624`：每次 `scheduleRetry` 都移除旧回调，后到的较长延迟可能覆盖较早需求。
- `DramaDetector.kt:399-556`：单轮检测存在多个重扫原因，但 `reason` 未真正进入调度决策和诊断。
- `capture/CollectionScheduler.kt:38-47,90-183,233-365`：已经有可复用的单 pending、有界串行和 nextDue 思路。

**建议状态**

`STOPPED / IDLE / SCHEDULED / READING / EVALUATING / ACTING / BACKOFF`。

**建议规则**

1. 所有来源只提交 `ScanRequest(reason, requestedAt, dueAt, sessionKey, priority)`，不直接执行扫描。
2. 同时最多一个活动扫描；扫描中到达的新事件只更新 pending，不并发读取第二棵树。
3. pending 采用最早到期优先；手动扫描可抢占尚未开始的自动任务，但不能留下半截帧。
4. 每个任务带代次，窗口切换、用户回滑、规则快照更新和服务释放都能使旧任务失效。
5. `nextWakeUpAt` 由状态机统一计算，Handler 只负责唤醒，不承载业务状态。
6. 用户主动操作期间不累计确认时间，恢复时创建新扫描，而不是补做旧帧动作。

**验收**

- 任意事件风暴下活动扫描数始终不超过 1。
- 先排 1300ms 再排 50ms，最终必须在约 50ms 后扫描，不能被长任务覆盖。
- 服务停止后不再产生新扫描；旧任务完成不能修改新 Session。
- 用纯 JVM 测试覆盖事件合并、看门狗、确认等待、冷却、横屏探测、用户暂停和释放。

### 3.5 修复“结果被吞掉”的业务语义

**当前证据**

- `SubscriptionController.kt:147-160`：批量检查忽略单源失败，若没有发现更新可能提示全部最新。
- `SubscriptionController.kt:234-250`：更新/重试后未严格按刷新结果区分成功与失败。
- `RuleStore.kt:111-115`：缓存写入被 `runCatching` 吞掉，调用方仍可能得到成功包。
- `RuleEngine.kt:433-484`：整个订阅编译循环共用一个 `runCatching`，单个源异常可能使后续源未编译，却仍发布部分结果。
- `AppRoot.kt:79,159-176`：`statsTick` 声明后未自增，最近活动不会按注释所述自动刷新。

**建议机制**

- 网络、解析、兼容性、授权、落盘分别返回明确结果；`Latest` 只能由成功的远端检查产生。
- 批量结果使用 `AllLatest / PartialSuccess / AllFailed / UpdatesAvailable`，不能用空更新列表代表全部成功。
- 新规则只有在“内容验证通过且缓存提交成功”后才算更新成功；若产品决定允许仅内存生效，UI 必须明确标为“本次有效，未持久化”。
- 编译按订阅隔离失败，发布结果带每源状态；部分成功必须可诊断，不能静默变成完整快照。
- 首页统计与最近活动改为事件驱动刷新，先修复死状态，再移除重复轮询。

### 3.6 CI 与发布先 fail-closed

**当前证据**

- `.github/workflows/android.yml:94-95` 只运行 `testDebugUnitTest`，不会覆盖纯 JVM 模块的 `:core:rules:test`。
- `capture/build.gradle.kts:96-103` 无测试依赖；`capture-compile.yml:3-4` 仅手动触发。
- `android.yml:105-108,154-156` 的签名验证经过 `head` 管道，需避免管道吞掉真实失败。
- `android.yml:172-179` 允许同 tag 编辑并 `--clobber` 上传，既有正式产物可被覆盖。
- `app/build.gradle.kts:112-121` 与 `android.yml:71-77` 允许缺少正式签名时继续产出 release。

**建议门禁**

1. PR 与 push 统一执行 core、app、capture 的 JVM 测试；测试报告无论成功失败均上传。
2. 增加 Android lint，逐步加入 detekt/ktfmt；先建立 baseline，再收紧新增代码，不用一次性清理全部历史告警阻塞项目。
3. 规则 JSON 必须解析成功、文件名与 package 一致、无未知必填字段、无危险正则，并验证规则资产单源。
4. release 构建必须签名；`apksigner`、`zipalign`、包名、versionCode、minSdk 和关键无障碍服务存在性都作为硬门禁。
5. 构建与发布拆 job：构建只读，发布最小写权限；正式发布采用 tag 或人工 environment 审批，不覆盖既有不可变资产。
6. 版本信息由 Gradle 任务或实际 APK 生成，不再通过正则从构建脚本截取作为唯一来源。

---

## 4. P1：规则运行时与热路径重构

### 4.1 规则编译采用后台构建、原子发布、旧快照服务

**当前证据**

- `RuleEngine.kt:418-428`：缓存失效时在调用线程进入同步编译。
- `RuleEngine.kt:434-472`：编译包含 SharedPreferences、缓存/assets 读取、JSON 解析、覆盖读取和正则编译。
- `RuleEngine.kt:189-200`：`invalidate()` 目前主要递增代次并清状态，没有主动后台预热。

**目标机制**

- `RuleRepository` 在 IO 层加载原始订阅、缓存、内置资产和本地覆盖。
- `RuleCompiler` 为纯逻辑：输入不可变原始配置，输出完整 `CompiledSnapshot` 和每源诊断。
- 编译完成后一次性原子发布；读取侧只取一次 `@Volatile`/StateFlow 快照引用。
- 编译期间继续使用旧快照；首次无快照时宁可不动作，也不能在无障碍主线程同步读盘。
- 服务连接时预热，UI 修改只触发失效和后台请求，不直接参与编译。
- 快照包含 `generation`、来源版本、目标包索引、开关默认值、规则内容哈希和编译诊断，便于复现问题。

**验收预算**

- 无障碍线程与 Compose 主线程无规则磁盘 I/O、JSON 解析和正则编译。
- 连续快速修改订阅时只保留最新代次，旧编译结果不能覆盖新结果。
- 某个第三方源损坏不影响其它源；旧官方快照始终可用于回退。

### 4.2 单帧快照化，减少重复 Binder/IPC 与对象分配

**当前证据**

- `AccessibilityTreeReader.kt:285-297` 已读取 text、desc、viewId、className，但只保留原节点和拼接文本。
- `DramaRules.kt:149-172,224-289` 的内置策略会再次读取节点属性，并产生中间集合。
- `AndroidRuleNode.kt:55-184` 通过懒缓存降低部分读取，但不同策略之间仍不是同一份不可变帧数据。
- `RuleEvaluator.kt:47-55` 会按规则遍历节点，复杂页面存在规则数 × 节点数放大。

**建议数据层次**

- `FrameSnapshot`：包名、窗口/场景代次、屏幕尺寸、方向、节点列表、长度受限 pageText、采集耗时和截断标志。
- `NodeSnapshot`：稳定帧内 id、文本、描述、viewId、className、bounds、状态位和父节点帧内 id。
- `ClickTargetRef`：只对最终点击目标保留原生句柄引用，其余节点求值完全不依赖 Android 对象。
- 预计算帧级事实：节点状态位图、viewId/className 索引、广告关键词位置、列表页/播放控件/倒计时等，只计算一次。
- 对 pageText 设置总量预算并保留“已截断”事实；截断后不能继续宣称完成了全页精确判断，必要时降级为不动作。

**实施顺序**

1. 先为旧路径建立输入输出差分测试。
2. 新 FrameSnapshot 与旧节点列表并行求值，只比较 Decision，不改变动作。
3. 真实快照回放一致后，再切换主路径。
4. 最后删除重复读取和不再需要的懒包装，不在第一步追求对象池等微优化。

**建议验收预算**

以下预算需在参考设备上先采样，再作为固定门禁：

- 200 个有效节点的常规页面，单帧 P95 不超过 16ms，P99 不超过 32ms。
- 单轮扫描只遍历节点树一次；同一节点属性不在不同策略间重复做 Binder 读取。
- 400 节点截断、长文本、不可见子树、多窗口和异常节点均有测试。
- 优化前后同一批回放样本的 Action、Rejected、Suppressed 结果一致；有意的语义变化必须单独列清单。

### 4.3 用结构化 Decision 取代 `null + last*`

**当前证据**

- `RuleEngine.kt:92-159` 通过多个 `lastPending*`、`lastMatchSuppressed*` 和 pending 包名补充匹配结果。
- `RuleEngine.kt:203-205` 的注释把未命中与护栏拦截都归为 null。
- `DramaDetector.kt:383-415` 需要再次读取 RuleEngine 全局状态，决定是否回退和何时重扫。

**建议结果类型**

| 结果 | 含义 | 是否允许内置兜底 | 是否调度重扫 |
|---|---|---:|---:|
| `Action` | 已找到可进入 ActionGate 的候选 | 否 | 由动作结果决定 |
| `NoMatch` | 当前快照没有任何条件命中 | 是 | 事件/看门狗驱动 |
| `Rejected` | 被开关、授权、护栏或兼容性明确拒绝 | 默认否 | 通常否 |
| `Suppressed` | 条件命中，但确认、冷却或限流暂未放行 | 否 | 是，携带剩余时间 |
| `Error` | 单帧或规则求值失败 | 否，保守停止 | 按退避策略 |

每个结果应携带 `frameId/sessionKey/ruleKey/reasonCode/nextScanAfterMs`，诊断信息随结果返回，不再依赖下一次读取全局变量。

额外需要统一规则键：当前 `RuleConfirmation.kt:16-43` 只按 `ruleId` 管理确认，而 `RuleEngine.kt:302-304` 传入 `spec.id`。不同订阅若使用同名 id，状态可能互相影响。建议统一使用 **订阅 id + 规则包内容代次 + 规则 id + Session id**；冷却是否跨 Session 保留，应由策略明确，而不是偶然取决于全局 Map。

### 4.4 护栏、内置规则和特殊策略统一决策顺序

**当前证据**

- `RuleGuardrails.kt:35-52` 已有统一 `skipReason`，但主应用 `RuleEngine.kt:228-277` 自己实现流程，采集器 `RuleAdJudge.kt:58-65` 调另一入口。
- `RuleEvaluator.kt:128-142,207-211` 仍保留一份稀疏树播放控件判断。
- `DramaDetector.kt:383-390` 在订阅规则与 `DramaRules` 之间做额外回退。
- `rules-schema.md` 对 `sparse-fallback` 有特殊 id 约定，橙色探测则只在 Detector 中出现。

**建议机制**

1. core 内只保留一份 `GuardrailPolicy`，输入预计算 FrameFacts，输出稳定 reasonCode。
2. 主应用和采集器都走同一个 `evaluatePackage`，差异只通过运行模式参数表达：主应用可生成动作，采集器只生成标签。
3. 将内置规则封装为本地、版本化、可测试的 `LocalRuleProvider`，其优先级和回退条件显式声明。
4. 将 `sparse-fallback` 的特殊确认从“按 id 特判”迁移为规则策略元数据或本地策略类型，避免第三方恰好使用同名 id 得到不同语义。
5. 横屏橙色探测属于设备/场景策略，应作为独立 `LandscapeStrategy`，输出候选证据，再由同一个 ActionGate 决定，不自行安排一套旁路动作链。
6. 规则包 schema、采集标签和主应用执行必须共享语义版本；样本记录该版本，避免新版引擎回放旧样本时误把差异当回归。

### 4.5 正则安全采用“可证明有界”而不是继续堆黑名单

**当前证据**

- `SafeRegex.kt:5-36` 主要通过长度、数量、量词分组和后向引用等静态规则限制。
- `RuleEvaluator.kt:76-86` 对输入长度有 4096 上限并捕获匹配异常，但无法给回溯匹配设置执行时间预算。

**方案选择**

- 首选在 core 引入线性时间正则引擎（如 RE2/J 语义）并做 Android 包体与兼容性评估。
- 若短期继续使用 Kotlin Regex，则进一步限制量词组合、嵌套/相邻重复和复杂度，并把恶意样例纳入性能测试。
- 不建议在无边界线程池上简单用超时包裹 Java Regex：超时不能可靠停止底层计算，还可能积累工作线程。
- 本地覆盖、第三方规则和官方规则走完全相同的正则安全检查。

**验收**

- 恶意正则集合在输入上限内有明确执行预算，不阻塞扫描线程。
- 所有现有官方规则在替换引擎后匹配结果一致；不支持的语法在解析阶段给出明确 warning。

---

## 5. P1：数据、订阅与缓存机制

### 5.1 RuleRepository 成为规则状态唯一入口

建议将当前 `RuleStore + SubscriptionStore + RuleCache + RuleEngine.invalidate` 的协作收口为 Repository 用例：

- `observeSubscriptions()`：向 UI 提供 StateFlow。
- `observeCompiledSnapshot()`：向运行时提供只读快照。
- `check(sourceId)`：只检查，不修改生效内容。
- `applyUpdate(sourceId, expectedRemoteVersion/contentHash)`：应用用户刚看到的那个版本，避免检查与更新之间远端变化造成“更新了另一版”。
- `setEnabled/setSwitch/setOverride`：本地写操作，统一触发新代次。
- `restoreOfficial`：明确哪些字段保留、哪些授权需要重新确认。

同一 sourceId 的 check/apply/edit 需要串行化或代次控制；不同源可并行。所有旧任务回调在提交前检查代次。

### 5.2 缓存采用完整代次提交

**当前证据**

- `RuleCache.kt:35-40`：JSON、meta、checksum 分三次直接写，不是同一原子提交。
- `RuleCache.kt:15-22`：读取时只解析 JSON，不校验已保存 checksum。
- `RuleCache.kt:66-72`：校验和只有 SHA-256 前 16 位，可用于变化提示，但不应被当作安全签名。

**建议**

- 每个来源以代次目录或临时文件组写入，全部校验成功后在同文件系统提交。
- 元数据包含原始内容完整 SHA-256、抓取时间、来源 URL、签名状态、schema 版本、App 兼容性和生效代次。
- 启动读取时验证完整性和元数据一致性；损坏时隔离坏文件并回退，不覆盖最后一个好版本。
- checksum 只负责损坏检测和变化判断，信任仍由密码学签名与本地授权负责。
- `minAppVersion` 在更新应用前判断，不能让 UI 显示更新成功而运行时才静默跳过整包。

### 5.3 本地覆盖使用显式 Patch 语义

`RuleEngine.kt:457-465` 当前以“空列表就沿用原值”合并覆盖，这意味着用户无法表达“清空某个条件”。建议将覆盖模型改为：

- 未设置：字段不参与覆盖。
- 显式设置为空：清空原字段，但需通过规则可执行性校验。
- 显式设置非空：替换原字段。

覆盖应绑定规则包内容哈希或版本；远端规则结构发生实质变化时，提示用户重新确认，而不是把旧 Patch 机械套到新规则上。

### 5.4 “自动更新”产品语义需要拆清

当前 `autoUpdate` 在 `SubscriptionController.kt:78-87` 主要触发检查，真正更新仍由用户点击。建议区分：

- **自动检查**：定期检查并提示，默认开启。
- **自动应用官方规则**：仅对已验签、同目标包、无新增高权限能力的官方规则开放，可作为后续选项。
- **自动应用第三方规则**：默认不提供；至少需要用户再次确认新增包名、动作能力和护栏变化。

这样可以避免设置名称与实际行为不一致，也为未来真正的自动更新保留安全边界。

### 5.5 统计和日志来自同一个 ActionEvent

建议动作成功后生成一条结构化事件，至少包含时间、包名、规则键、动作类型、结果、识别耗时和规则版本。统计聚合、首页最近活动和诊断日志都消费这一事件：

- StatsStore 负责聚合，不再由 UI 定时扫描 SharedPreferences 全表推导是否有变化。
- LogDb 负责详细诊断和查询，不作为首页统计的轮询来源。
- 内存 StateFlow 只发布轻量增量，页面可见时才订阅详细日志。
- 若统计写失败，不回滚已执行动作，但要记录聚合不可用状态；不能将动作成功与统计成功混为一个结果。

---

## 6. P2：UI 状态管理与产品体验

### 6.1 从 RootApp 轮询中心改为 Feature State

**当前证据**

- `AppRoot.kt:68-188`：根组合管理 1 秒/5 秒 tick、订阅控制器、统计、日志、启动更新和大量弹窗状态。
- `AppRoot.kt:220-552`：路由分支同时负责数据读取、业务写入和页面组装。
- `AppRoot.kt:447-475`：UI 直接读写 RuleOverrideStore 并使 RuleEngine 失效。
- `SubscriptionController.kt:17-18`：状态层反向依赖 UI 工具函数；`AppRoot.kt:106-108` 通过 remember 创建控制器，配置变更后可能重新 bootstrap。

**建议拆分**

| 状态持有者 | 职责 |
|---|---|
| `AppViewModel` | 导航、一次性深链、跨页事件，不承载所有业务细节 |
| `SubscriptionViewModel` | 订阅列表、检查/更新、开关、覆盖、授权和 UiEffect |
| `SystemStatusViewModel` | 无障碍、通知、电池、目标安装状态，生命周期感知刷新 |
| `HomeViewModel` | 首页统计、趋势、最近活动，由事件驱动 |
| `UpdateViewModel` | 检查、下载、校验、取消、待安装状态 |
| `LogViewModel` | 日志搜索、分页、导出、清理和存储占用 |

页面统一采用 `Screen(state, onEvent)`；Toast、分享、跳转等一次性行为通过 UiEffect，不让 Repository/状态层 import Compose UI 工具。

### 6.2 生命周期与恢复

- 使用 ViewModel + SavedStateHandle 保存业务状态，`rememberSaveable` 只保存轻量界面状态。
- 轮询若短期保留，必须受 `repeatOnLifecycle(STARTED)` 或等效生命周期约束；后台不继续无意义读 SP、SQLite 和 PackageManager。
- 深链需要处理 `singleTask` 的 `onNewIntent`，不能只读创建时的 Intent。
- 订阅加载增加 Loading 状态，避免进程恢复时详情页因列表尚未加载而立即 pop。
- 配置变化不重新发起 bootstrap、更新检查或下载；下载任务由仓库层持有并可重新订阅。

### 6.3 Compose 性能与可访问性

- 将首页、订阅详情和来源管理的大参数列表聚合为稳定 UiState，减少每次重组创建新列表和新 lambda。
- 设计系统逐步收敛 legacy 与 V3，不以一次性全量改写为目标；新页面先用统一组件，旧页面按修改触达迁移。
- `Controls.kt:270-279` 的通用 Field 固定单行和 URI 键盘，应通过参数适配规则多行输入和普通日志搜索。
- `V3.kt:240-258` 的 ClickableToggle 应使用完整 toggleable 语义并提供标签；图标按钮和开关扩大触摸热区到至少 48dp。
- 字体放大、深色模式、TalkBack、屏幕旋转和系统返回纳入页面冒烟测试。

### 6.4 诊断默认最小化隐私暴露

**当前证据**

- `DramaDetector.kt:366-380` 保存并可能在 debug 日志输出页面文本。
- `A11yState.kt:20-21` 保存最近 400 字符页面文本。
- `DiagnosticsScreen.kt:151-160` 直接展示这些文本。

建议默认只显示包名、节点数、文本长度、命中规则、护栏原因和耗时。完整文本仅在用户主动进入调试模式、短时间授权后生成，并在复制/分享前再次提示脱敏。日志默认记录结构化事件，不记录输入框内容、完整 URL、账号、订单等页面原文。

---

## 7. capture：从独立工具升级为规则质量闭环

### 7.1 保留并测试已有纯逻辑

优先为以下现有对象补表驱动测试，而不是先拆 `CaptureService`：

- `EligibilityGate`：无窗口、包名不明、窗口不一致、Scene 过期、用户暂停、服务停止等 fail-closed 分支。
- `CollectionScheduler`：事件合并、手动优先、活动任务冲突、停止/重启、旧任务完成、退避和 nextDue。
- `ChangeDetector` / `SnapshotPolicy`：基线缺失、动态噪声、结构/语义变化、采样上限和 UNKNOWN 保守保存。
- `MetricsAggregator`：窗口重置、分位数、失败类型和“资格拒绝不算检查失败”的口径。

这些测试应进入常规 PR CI。完成后再按任务边界拆 `CaptureService`，可避免在大文件重构时失去行为约束。

### 7.2 建立共享回放夹具

建议定义脱敏后的 `RuleReplayCase`：

- 输入：目标包、屏幕尺寸、可见节点、父节点关系、页面文本、规则包版本、开关与授权状态。
- 环境：时间序列、窗口/Scene 代次、前一帧 Decision。
- 期望：规则键、Decision 类型、护栏/抑制原因、下一扫描时间、是否产生广告标签。
- 标签：真实设备、目标 App 版本、采集器协议版本、人工审核状态和隐私级别。

主应用和采集器都运行同一批核心用例。对于确认、冷却和用户回滑等时序行为，再增加主应用专属序列测试。

### 7.3 规则发布采用质量门禁

官方规则发布前至少检查：

1. Schema 与正则静态验证。
2. 正例召回：历史应命中样本不能无故退化。
3. 保护集零误动作：正剧、评论输入、店铺、支付/确认、系统弹窗等样本不得产生动作。
4. 差分报告：逐条列出新增、消失和原因变化，而不是只给一个总准确率。
5. 真机冒烟：红果片尾/开屏/横屏，抖音信息流/直播卡/带货卡，以及用户主动回滑。
6. 规则版本与内容哈希绑定，可快速回滚到上一份官方签名包。

### 7.4 采集存储与隐私

`Jsonl.kt:36-38,68-108` 默认向公共 Download 目录写入并在失败时回退私有目录。建议：

- 默认使用应用私有存储，用户主动导出时才写公共目录或 SAF 目标。
- 对输入框整体脱敏，扩展手机号、邮箱、身份证、银行卡、令牌和 URL 参数等规则。
- 明确保留天数、容量上限和导出格式版本；缓存按天淘汰，避免 `EntityStore` 按天 Map 长期增长。
- 公共导出文件包含协议版本和脱敏说明，不把“无法写入公共目录但已写私有目录”简单等同于用户可见导出成功。

---

## 8. 工程、构建与发布优化

### 8.1 可复现构建

- 提交 Gradle Wrapper，统一本地和 CI 的 Gradle 版本。
- 使用 version catalog 管理 AGP、Kotlin、AndroidX 和 Compose BOM；主应用与采集器共用版本。
- 对关键配置启用依赖锁定和依赖验证，升级依赖通过独立 PR。
- 开启并验证 configuration cache；在稳定后再评估远程构建缓存，不先引入复杂基础设施。
- 文档中的构建命令、CI 实际命令和 Wrapper 保持一致。

### 8.2 规则资产单源

当前根目录 `rules/` 与 `app/src/main/assets/rules/` 双份存在，`capture/build.gradle.kts:92-94` 又反向引用 app assets。建议以根 `rules/` 为唯一源，构建时生成两个应用所需 assets：

- app 与 capture 只消费同一生成结果，不互相引用源码树。
- CI 校验生成结果与提交规则一致，并验证文件名、包名和解析结果。
- 在迁移期先加逐字节一致性检查，再切生成任务，降低一次性变更风险。

### 8.3 发布职责与权限

- PR：测试、lint、规则回放、debug 编译，不写 Release。
- main：构建并验证 release 候选产物，不自动覆盖已发布版本。
- 正式发布：tag 或人工审批触发，使用 environment 最小权限，版本守卫确保 versionCode 严格递增。
- 调试发布：使用版本化不可变资产和独立清单；滚动标签只负责指向清单元数据，不覆盖同名 APK 造成清单/内容窗口不一致。
- app 与 capture 的发布清单、资产和签名校验完全隔离，不能互相覆盖正文关键元数据。

### 8.4 文档治理

`docs/architecture.md` 应成为模块边界和依赖方向的权威说明，`rules-schema.md` 成为规则语义权威说明，README 只保留用户视角摘要。每次语义 PR 同步更新：

- schema/协议版本；
- 规则 Decision 与护栏语义；
- CI 实际执行命令；
- 模块与文件路径；
- 迁移和回滚行为。

建议给文档增加简短“最后核对版本/日期”，并在 CI 对规则示例做解析验证，减少示例与实现漂移。

---

## 9. 测试与量化验收体系

### 9.1 测试金字塔

| 层级 | 重点 | 门禁建议 |
|---|---|---|
| core 纯 JVM | 解析、schema、求值、护栏、确认、冷却、版本、正则安全 | 每个 PR 必跑 |
| app/capture 纯 JVM | 调度、订阅状态、缓存代次、更新状态机、统计聚合 | 每个 PR 必跑 |
| 快照回放 | 主应用与采集器 Decision/标签一致性、历史误动作保护 | 每个规则或引擎 PR 必跑 |
| Robolectric/MockWebServer | SharedPreferences、SQLite、网络错误、限长、重定向、文件故障 | 每个 PR 或夜间 |
| Android 仪器测试 | 服务生命周期、APK 身份校验、深链、进程恢复、TalkBack | 夜间 + 发布前 |
| 真机矩阵 | 无障碍节点差异、ROM 保活、手势、截图、目标 App 版本 | 发布前人工/半自动 |

### 9.2 建议 SLO 与运行指标

以下为首轮建议预算，应先采集基线再定最终阈值：

| 指标 | 建议目标 |
|---|---|
| 活动扫描数 | 任意时刻 ≤ 1 |
| 调度正确性 | 最早到期请求不被更晚请求覆盖 |
| 主线程 I/O | 无障碍线程与 Compose 主线程不做规则/日志/统计阻塞读写 |
| 单帧耗时 | 200 节点参考场景 P95 ≤ 16ms、P99 ≤ 32ms |
| 帧资源 | 节点、父节点、截图 buffer 在成功/失败/取消路径均可释放 |
| 规则发布 | 新代次原子可见；编译期间旧快照继续服务 |
| 误动作 | 保护样本集 0 个非预期 Action |
| 检查更新语义 | 失败与 Latest 100% 可区分 |
| 更新包身份 | 非预期包名、版本、渠道、签名 100% 拒绝 |
| 崩溃恢复 | 故障注入后 watchdog 和后续扫描仍可运行 |

### 9.3 主应用应增加的轻量聚合指标

参考 capture 的 MetricsAggregator，但默认只记录计数和耗时：

- 扫描请求数、合并数、实际扫描数、冲突/过期任务数。
- 扫描、求值、动作各阶段 P50/P95/P99。
- Decision 类型与 reasonCode 分布。
- 节点数、文本截断次数、窗口数和帧资源释放失败数。
- 规则快照代次、编译失败源、缓存回退次数。
- 用户回滑暂停、手势失败、截图超时和服务重绑次数。

这些指标用于本地诊断，不需要新增上传通道。

---

## 10. 分阶段实施路线

### 阶段 A：基线与低风险止血（建议 3–5 天）

| 工作 | 退出条件 |
|---|---|
| core 26 个测试进入 CI，capture 纯逻辑建立首批测试 | PR 能真实执行并上传全部测试报告 |
| 修复 statsTick、检查结果误报、缓存写失败仍成功等明确问题 | 每类失败都有可区分 UI 状态和测试 |
| CI 发布 fail-closed、正式产物不可覆盖 | 缺签名/错包/错版本时任务必红 |
| 建立性能与 Decision 基线 | 保存参考设备、典型页面和回放结果 |

### 阶段 B：信任与故障边界（建议 1–2 周）

| 工作 | 退出条件 |
|---|---|
| 官方规则验签、第三方授权状态、目标包和能力授权 | 伪造签名、换包、通配和新增能力均被阻断 |
| APK 清单、完整校验、原子提交和统一更新状态机 | 专项更新测试全部通过 |
| 服务生命周期、异常边界、截图超时和句柄所有权 | 故障注入后服务可恢复，无残留任务 |
| 网络安全配置与 HTTPS/重定向约束 | 非预期协议和主机不能进入下载链路 |

### 阶段 C：运行时统一（建议 2–3 周）

| 工作 | 退出条件 |
|---|---|
| 主应用 ScanScheduler 单状态机 | 活动扫描 ≤ 1，最早到期语义测试通过 |
| 后台 RuleCompiler + 不可变快照 | 主线程零编译 I/O，旧代次不能覆盖新代次 |
| 结构化 Decision + Session 隔离 | 不再依赖全局 last* 决定回退和重扫 |
| FrameSnapshot 差分上线 | 回放结果一致，达到性能预算 |
| 护栏与采集判定统一 | 同一输入在主应用/采集器中的语义一致 |

### 阶段 D：UI 与数据状态（建议 2 周，可与 C 后半段并行）

| 工作 | 退出条件 |
|---|---|
| Subscription/Update/Home/SystemStatus ViewModel | 旋转和进程恢复不重复任务，不错误 pop |
| StateFlow/UiEffect 替代根组合轮询和 UI 反向依赖 | 页面只消费状态，后台不继续无效轮询 |
| ActionEvent 驱动统计与最近活动 | 新动作后首页无需切路由即可更新 |
| 多行输入、开关语义、触摸热区和隐私展示 | TalkBack、字体放大和脱敏冒烟通过 |

### 阶段 E：长期质量闭环（持续）

- capture 全量纯逻辑测试与常规 CI。
- 规则资产单源、回放集扩充和规则灰度/回滚。
- Wrapper、version catalog、依赖锁定、lint/detekt 完整门禁。
- 按实际维护痛点继续拆 CaptureService 和大页面，而非以行数作为唯一目标。

---

## 11. 风险、兼容与回滚

| 风险 | 控制方式 | 回滚单位 |
|---|---|---|
| 行为回归 | 新旧实现并行回放，先比较 Decision 再切动作 | 单个策略或单个 provider |
| 官方签名迁移导致旧规则不可用 | 保留最后已验证缓存和内置签名包，提供公钥轮换期 | 规则代次与 keyId |
| 第三方授权收紧影响老用户 | 一次性说明并保留源，不静默删除；按能力逐项授权 | 单订阅授权状态 |
| 调度改造改变响应速度 | 固定事件序列测试 + 真机时延对比，不先改阈值 | ScanScheduler 独立回滚 |
| 快照化遗漏节点属性 | 新旧双跑差分，覆盖点击父节点和多窗口 | FrameReader 适配层 |
| 更新协议切换影响旧客户端 | 新旧清单并存若干发布周期，旧协议不降低新校验 | 清单资产与渠道配置 |
| UI 状态拆分范围过大 | 先 Subscription/Update，再 Home/SystemStatus，逐页面迁移 | 单 Feature ViewModel |
| capture 数据格式变化 | 协议版本化、保留读取旧格式、导出迁移工具 | 采集协议版本 |

每个阶段都应能独立发布和回滚。不要为了“架构统一”把规则信任、扫描调度、节点快照和 UI 重写塞进同一个 PR。

---

## 12. 推荐决策清单

若后续进入实施，建议直接采用以下默认值：

1. **不做全量重写**，以现有 core 和 capture 纯状态机为基础演进。
2. **官方规则必须验签**；第三方规则允许未签名，但必须明确标识并经过本地授权。
3. **包名与高风险能力由本地授权**，远程规则只提出请求，不能自我授权。
4. **默认不自动应用第三方规则**；官方自动应用也不允许静默获得新增能力。
5. **不引入自建服务端**，继续使用 GitHub Releases、CDN 与本地诊断。
6. **主应用仍以事件驱动为主、看门狗为辅**，但全部请求进入同一个调度器。
7. **先差分测试再做性能优化**，不通过降低护栏、确认或节点上限换取表面时延。
8. **诊断默认不展示完整页面文本**，采集默认私有存储，导出必须显式触发。
9. **模块拆分服从稳定接口**，不为了形式上的“ Clean Architecture ”一次增加大量模块。
10. **规则质量以保护集零误动作为硬门槛**，召回提升不能抵消高风险误动作。

---

## 13. 与现有专项文档的关系

- `docs/optimization-plan.md`：包含较细的问题证据和长尾清单，适合实施时逐项核对；其中部分结论需随代码变化再验证，例如 `DramaRules` 的通用护栏关键词已经委托给 core。
- `docs/optimization-updater.md`：APK 更新链路的详细协议、故障测试和迁移方案，应作为更新改造的直接实施依据。
- 本文：确定跨模块目标架构、状态所有权、统一 Decision、信任边界、实施顺序和退出门禁。

建议后续每完成一个阶段，只更新对应专项文档的实施状态和架构文档，不再新增重叠的总方案，避免多份“现状”继续漂移。

---

## 结论

SkipFlow 下一阶段最有价值的优化，不是单纯减少文件行数或继续增加识别规则，而是让系统做到三件事：

1. **任何远程内容都不能越过本地信任与动作边界。**
2. **任何一帧都能解释“为什么动作、为什么不动作、下一次何时检查”。**
3. **任何规则或引擎变更都能用同一批真实快照证明没有引入误动作。**

完成这三点后，节点快照化、Compose 状态拆分、采集器重构和构建加速才会成为低风险、可度量的工程改进，而不是反复修补全局状态。

---

## 14. 实施进度记录

> 本节记录各阶段的实际落地状态。每项标注改动文件与验证方式；未在本机编译的改动以 CI 为准。

### 阶段 A：基线与低风险止血 — 已完成（2026-12-20）

| 项 | 状态 | 改动说明 | 验证 |
|---|---|---|---|
| `statsTick` 死状态 | ✅ | `AppRoot.kt`：`statsTick` 改为 `tick / 2` 派生；首页统计/最近活动查询键去掉每秒 `tick`，降到 2 秒 | 静态核对；真机观察首页最近活动随动作刷新 |
| 检查结果误报 | ✅ | `SubscriptionController.kt`：批量检查用 `fold` 区分成功/失败；新增 `toastForCheckResult`；`update`/`retry` 失败不再报「已更新」 | 静态核对；断网时批量检查不再显示「全部最新」 |
| 缓存写失败仍报成功 | ✅ | `RuleStore.fetch`：落盘失败抛 `IOException`，`refresh` 记为 `lastError` | 静态核对；注入不可写缓存目录验证 |
| 采集器 80MB 上限 | ✅ | `Capture.kt`：`save()` 写入前用 `isDailyLimitReached()` 实时判断；UI 的 `overDailyLimit()` 保留 60s 缓存 | 静态核对；达到上限后服务不再写入，文案与行为一致 |
| 服务异常边界 | ✅ | `AutoPlayAccessibilityService.onUnbind/onDestroy` 释放 detector 与保活服务、回收 `syncTicker` root；`DramaDetector` 四个扫描入口加 try/catch | 静态核对；重复解绑/绑定后无双 detector |
| 新增字符串 | ✅ | `strings.xml`：`toast_check_partial_failed` / `toast_check_all_failed` | — |
| C2 规则多行输入 | ✅ | `Controls.Field` 加 `singleLine/minHeight/keyboardType` 参数（默认保持原行为）；`RulesScreen` 两个「每行一个」输入传 `singleLine=false, minHeight=100.dp` | 静态核对；规则编辑可换行、日志搜索不再强制 URI 键盘 |
| C3 开关语义 | ✅ | `V3.ClickableToggle` 从 `clickable(role)` 改为 `toggleable`，`label` 参数用 contentDescription 生效 | 静态核对；TalkBack 能念开关名称与状态 |
| C4 minAppVersion | ✅ | `RuleStore.fetch` 解析后立即判 `minAppVersion`，不满足抛明确异常（UI 显示失败原因），不再编译期静默跳过 | 静态核对；包版本要求过高时更新失败并提示 |

**本阶段未纳入的项（按用户要求，不配置 Gradle）**：core 26 个单测显式进 CI、capture 首批纯逻辑测试、发布 fail-closed。这些属于构建/CI 配置，留待在具备 Gradle/SDK 的环境统一处理。

**环境说明**：本机有 Java 17，但无 `gradle` 命令、无 Android SDK、无 `kotlinc`，因此所有改动均未在本机编译。CI 验证是唯一编译途径。

### 阶段 B：信任与故障边界 — 已完成（2026-12-20）

| 项 | 状态 | 改动说明 | 验证 |
|---|---|---|---|
| 截图探测超时/关闭 | ✅ | `LandscapeAdProbe.kt`：加 `inFlightSince` 超时复位、`closed` 标志，close 后丢弃旧回调 | 静态核对；系统不回调时 8s 后自恢复 |
| 网络层 HTTPS/重定向 | ✅ | `RuleFetcher.download`：关闭自动重定向，逐跳校验 HTTPS、最多 3 跳；非 https 源拒绝 | 静态核对；明文/超跳重定向被拒 |
| 主应用 APK 身份校验 | ✅ | `app/Updater.kt`：ZIP 校验后增加包名、versionCode、签名证书 SHA-256 与当前安装比对 | 静态核对；错包/错版本/错签名均拒绝 |
| 采集器 APK 身份校验 | ✅ | `capture/Updater.kt`：同上；`download` 改接收 `Release` 以传版本码；调用点同步更新 | 静态核对 |
| 规则包密码学验签 | ✅ | `core/RuleSignature.kt`（ECDSA P-256 + 内置 Base64 解码器）；规则包 sidecar `.sig`；RuleStore 官方源强制验签、内置包验签；RuleParser/RuleCache/SubscriptionStore 三态信任；UI 三态展示 | 已用 Java 独立验证签名/篡改/两种规则包；本机无 gradle，业务层靠 CI |
| 本地包名/能力授权 | ✅ | 新增 `TargetGrantStore.kt`：第三方源目标包需本地授权；RuleParser 拒收通配包名；RuleEngine 编译期丢弃未授权订阅；订阅详情页授权/撤销入口 | 静态核对；官方源自动放行保持开箱即用，第三方源未授权不生效 |

**环境说明**：本机无 gradle/SDK，所有改动未经编译，靠 CI 验证；已做括号配平静态核对。

### 阶段 C：运行时统一 — 进行中（2026-12-20）

| 项 | 状态 | 改动说明 | 验证 |
|---|---|---|---|
| 重扫最早到期语义 | ✅ | `DramaDetector`：`retryPending` 死状态改为 `pendingRetryDueAt`；`nextRetryDue()` 提取为纯函数；`scheduleRetry` 最早到期优先，短延迟不被长延迟覆盖 | 新增 `DramaDetectorSchedulingTest` 6 个用例 |
| 护栏单源化（部分） | ✅ | `RuleEvaluator.matchSparse` 删除私有播放控件关键词表，复用 `RuleGuardrails.hasPlaybackControls`；新增 `RuleGuardrailsTest` 表驱动覆盖 listing/回放/倒计时/横屏/开关/immediate/skipGuardrails 全分支 | 既有 `RuleEvaluatorTest` + 新增 `RuleGuardrailsTest`；预期值已独立验证 |
| 确认状态跨订阅隔离 | ✅ | `RuleEngine` 确认计时键从裸 `spec.id` 改为 `cooldownKey`（subId:ruleId），消除同名规则 id 串扰；`match` 加 debug 主线程断言（移除了 `@MainThread` 注解以消除 `androidx.annotation` 依赖不确定性） | 新增 `RuleConfirmationTrackerTest` 跨订阅隔离用例 |
| ScanScheduler 单状态机 | ⏳ | 待做：需把四类 Runnable 收口为单一状态机，改动大且需真机验证 | — |
| 后台 RuleCompiler + 不可变快照 | ⏳ | 待做：编译移出无障碍主线程 | — |
| 结构化 Decision + Session 隔离 | 🔶 前置完成 | core 新增 `RuleDecision.kt`（DecisionKind 五态 + DecisionReason + 工厂 + allowFallback/shouldRescan 策略）与 `RuleDecisionTest`（8 用例）；**仅定义模型，未接入 RuleEngine，运行时行为不变** | 预期已脚本核对；后续接入时对照本模型 |
| FrameSnapshot 差分上线 | ⏳ | 待做：需真实快照回放门禁 | — |

### 更新链路加固（2026-12-20，第 13 轮）

- `app/Updater.kt` 与 `capture/Updater.kt` 的 `check()` 把无上限 `readText()` 改为 `readLimited()`（1MB 上限），防止异常响应吃满内存（方案 B5 / optimization-updater §0.2）。
- app 超限返回明确 `CheckResult.Failed`；capture 超限由 `runCatching` 吞为 null（检查失败），与现有语义一致。
- `AccessibilityTreeReader` 的 pageText 拼接加限长：单节点 256 字符、整页 8192 字符，防止长文本页 GC 抖动（方案 B5）；上限远大于所有规则的 pageTextLen 阈值与 4096 正则输入上限，不影响现有匹配语义。
- `StatsStore`：`prune` 从「每次动作全表过滤」改为「仅跨天时执行」；`dayKey` 的 `SimpleDateFormat` 改用 ThreadLocal 复用，减少高频分配（方案 B5）。
- `LogDb.append`：满批时的 SQLite 事务从调用线程移到单线程 executor，消除无障碍线程做磁盘写（方案 B5）。

### 静态一致性审查（2026-12-20，第 7 轮）

本机无 gradle/SDK，无法编译。为降低 CI 首次编译失败风险，对累计改动做全局静态核对：

| 检查项 | 结果 |
|---|---|
| `R.string.xxx` 引用完整性 | 296 个引用全部有定义，无缺失 |
| 格式化字符串占位符 | 新增的 `%1$d/%2$d`、`%1$s` 与调用参数数量/类型一致 |
| 跨模块符号（RuleTrust/RuleSignature） | core 定义、app 依赖 `:core:rules`，引用与 import 齐全 |
| Compose 组件 import（授权卡片） | Arrangement/PrimaryButton/CompactButton/V3Notice/Tone 均已 import |
| 非局部返回语义（builtIn/fetchCandidates） | `return null` / `return@runCatching null` 语义正确 |
| 验签算法链路 | Java 独立程序复跑：两份规则包 true、篡改 false、Base64 解码与标准库一致 |
| 验签逻辑 CI 固化 | 新增 `RuleSignatureTest`（合法/篡改内容/篡改签名/畸形/空白 5 个向量），全部用 Java 复刻同逻辑验证预期正确 |
| 第 17-18 轮深度静态审查 | 全量检查重复 import（33 文件无重复）、package 路径一致性（全部一致）、RuleSpec 必填参数、Field 参数名；修复两处潜在编译风险：`BasicTextField.minLines` → `Modifier.heightIn`（版本无关）、可空 `label` 跨 lambda smart cast → `label?.let{}` |
| 第 19 轮调度逻辑修正 | `nextRetryDue` 原实现 `existingDue in 1..due` 无法替换已过期任务，且与 `expiredExisting` 测试预期冲突；改为 `existingDue > now && existingDue <= due`；7 个用例已用脚本逐一验证通过 |
| 第 20 轮测试预期核验 | 用脚本逐一验证所有新增/修改测试的预期与实现一致：跨订阅隔离（4 断言）、护栏 skipReason（12 分支）、调度（7 用例）、RuleCache meta 格式、验签（5 向量，第8轮已验证）；无 CI 测试失败风险 |
| 第 22 轮 CHANGELOG | 新增「未发布」段落汇总全部优化（信任/稳定性/工程三类），不伪造版本号；验证 release_notes.py 对既有版本提取不受影响 |
| 第 23 轮端到端验签确认 | 从 Kotlin 源码提取真实内置公钥常量，与原始公钥逐字节一致；用真实公钥 + assets 规则包/签名模拟首启验签，两份内置规则均通过（确认 fail-closed 不会导致首启无规则） |
| 第 27 轮正确性审查 | 确认 `Version.atLeast` 对 debug 版本号后缀（`1.1.18-debug`）处理正确，minAppVersion 检查安全；确认签名对象为原始字节（含 BOM）与 parser 的 BOM 移除无关，语义一致；新增代码无 TODO/FIXME、无残留变量 |
| 改动文件括号配平 | 全部通过（2 处为字符串字面量误报） |

结论：未发现编译级集成问题。所有 `⏳` 项均需具备构建环境后做差分测试与真机回放。

### 签名发布工具链（2026-12-20，第 11 轮）

- 新增 `scripts/sign_rules.py`：从环境变量 `RULE_SIGNING_KEY` 读取 ECDSA-P256 私钥（不入库），对规则包原始字节签名生成 `.sig`。
- 修复 ECDSA 随机 nonce 陷阱：同一内容签两次字节不同，脚本改为**只签一次 rules/ 规范源，再复制到 assets**，保证两处逐字节一致。已实测统一后一致性与验签均通过。
- 更新 README 规则订阅表：官方源有验签、第三方源需本地授权；签名流程指向 rules-schema §7.5 与签名脚本。

> 用户边界（第 28/30 轮确认）：**编译只走 GitHub Actions，禁止在本地下载编译器或尝试编译**。
> 所有验证只能是静态审查 + 独立脚本复刻逻辑 + CI 实际运行。

### 阶段 E：CI 门禁（2026-12-20，第 28 轮，用户确认编译走 GitHub Actions）

| 项 | 状态 | 改动说明 | 验证 |
|---|---|---|---|
| core 测试进 CI | ✅ | `android.yml`：测试步骤改为 `gradle :core:rules:test :app:testDebugUnitTest`；`capture-compile.yml` 加 `:core:rules:test` | YAML 语法校验通过。此前 core 26+ 个测试（现含验签/护栏/Decision/确认）从不运行 |
| 规则资产门禁 | ✅ | `android.yml` 新增步骤：`cmp` 校验 rules/ 与 assets/ 的 json 与 .sig 逐字节一致、签名文件非空 | 静态核对 |
| 发布 fail-closed | ✅ | release keystore 缺失 `exit 1`（原 exit 0）；`apksigner verify`/签名验证去掉 `\| head` 吞退出码；正式发布前断言 APK 存在且非 unsigned、版本常量非空 | 静态核对 |
| 正式产物不可覆盖 | ✅ | 正式版 tag 已存在即 `exit 1`（原 `gh release edit` + `--clobber` 会静默覆盖旧产物）；debug 滚动发布保留 `--clobber`（符合方案） | grep 确认 clobber 仅 debug 保留；YAML 校验通过 |
| 未做（需运行环境） | ⏳ | detekt/ktlint、依赖锁定、Gradle Wrapper 提交、发布拆 job/审批：涉及工具链配置，留待后续 | — |

> 用户边界：不改 Gradle 构建文件、不在本机编译；CI 走 GitHub Actions，故只改工作流 YAML。

### 阶段 D–E

未开始。按方案第 10 节顺序推进，每阶段独立 PR、独立回滚。

---

## 15. 变更清单与回滚映射

> 截至第 24 轮，除两份前置专项方案稿外共约 44 个文件变动（33 个修改 + 11 个新增）。按功能分组，便于分批合并与独立回滚。
> 新增文件（untracked）标注 `新增`；其余为修改。

### 15.1 信任链（阶段 B，最高优先级，整体回滚需成套处理）

| 功能 | 文件 |
|---|---|
| 验签核心 | `core/rules/.../RuleSignature.kt`（新增）、`core/rules/.../RuleModels.kt`、`RuleParser.kt`、`RuleEvaluator.kt` |
| 验签接入 | `app/.../rules/RuleStore.kt`、`RuleFetcher.kt`、`RuleCache.kt`、`SubscriptionStore.kt` |
| 信任 UI/授权 | `app/.../state/SubscriptionController.kt`、`ui/subscribe/SubscribeDetailScreen.kt`、`rules/TargetGrantStore.kt`（新增） |
| 签名资产 | `rules/*.sig`、`app/src/main/assets/rules/*.sig`（4 个新增）、`.gitattributes` |
| 签名工具/文档 | `scripts/sign_rules.py`（新增）、`docs/rules-schema.md`、`README.md` |
| 验签测试 | `core/rules/src/test/.../RuleSignatureTest.kt`、`RuleGuardrailsTest.kt`（新增）、`app/src/test/.../RuleParserTest.kt`、`RuleCacheTest.kt`、`RuleFetcherTest.kt` |

> 回滚注意：验签是成套机制。若只回退代码不回退 `.sig` 资产，规则包会多出无害的 `.sig` 文件；
> 若只回退 `.sig` 不回退代码，内置规则验签会失败导致首启无规则。必须成套回滚。

### 15.2 更新链路（阶段 B，独立）

| 功能 | 文件 |
|---|---|
| 主应用更新 | `app/.../updater/Updater.kt` |
| 采集器更新 | `capture/.../Updater.kt`、`capture/.../MainActivity.kt` |

> 两者各自独立：APK 身份校验、限长读取、下载签名（`download` 改接 `Release`）均在各自文件内。

### 15.3 检测与调度（阶段 A/C，独立）

| 功能 | 文件 |
|---|---|
| 服务生命周期/异常边界 | `app/.../accessibility/AutoPlayAccessibilityService.kt` |
| 扫描调度 | `app/.../accessibility/DramaDetector.kt`、`app/src/test/.../DramaDetectorSchedulingTest.kt`（新增） |
| 截图探测 | `app/.../accessibility/LandscapeAdProbe.kt` |
| 节点采集限长 | `app/.../accessibility/AccessibilityTreeReader.kt` |
| 引擎状态隔离 | `app/.../rules/RuleEngine.kt` |
| 确认状态测试 | `core/rules/src/test/.../RuleConfirmationTrackerTest.kt` |
| 结构化 Decision 模型（前置） | `core/rules/.../RuleDecision.kt`（新增）、`core/rules/src/test/.../RuleDecisionTest.kt`（新增） |
| 接入可行性核对 | `RuleActionKind`（4 值）到 `DramaActionType`（6 值）的 when 映射穷尽，无需 else，Decision.action 后续接入类型完整 |

### 15.4 统计与日志（阶段 A/B5，独立）

| 功能 | 文件 |
|---|---|
| 首页统计刷新 | `app/.../ui/AppRoot.kt` |
| 统计热路径 | `app/.../rules/StatsStore.kt` |
| 日志异步写 | `app/.../log/LogDb.kt` |
| 检查结果语义 | `app/.../state/SubscriptionController.kt`（与上组共用文件，回滚需留意） |

### 15.5 UI 细节（阶段 A，独立）

| 功能 | 文件 |
|---|---|
| 多行输入 | `app/.../ui/kit/Controls.kt`、`ui/subscribe/RulesScreen.kt` |
| 开关语义 | `app/.../ui/kit/V3.kt` |
| 字符串资源 | `app/src/main/res/values/strings.xml` |

### 15.6 采集器（阶段 A，独立）

| 功能 | 文件 |
|---|---|
| 80MB 上限 | `capture/.../Capture.kt` |

### 15.7 文档

| 文件 | 说明 |
|---|---|
| `docs/Kimi优化方案.md`（新增） | 本方案与全部实施记录 |
| `CHANGELOG.md` | 未发布段落 |
| `docs/optimization-plan.md`、`docs/optimization-updater.md`（新增） | 前置专项方案稿 |

### 15.8 回滚顺序建议

1. **失败隔离**：CI 编译失败时，先看是否集中在某一组（信任链 / 更新 / 调度 / UI），只回滚该组。
2. **信任链最后回滚**：它跨 core、app、assets 三层，且规则缓存格式（meta 加 trust）与订阅列表格式（加 trust 字段）有兼容处理，单独回滚代码不会崩溃，但会改变信任展示。
3. **资产与代码同步**：回滚验签代码时，`.sig` 可保留（无害）；恢复验签代码时必须确保 `.sig` 与规则包匹配（用 `scripts/sign_rules.py` 重签）。
4. **测试文件随之回滚**：每组代码回滚时，对应新增/修改的测试文件一并回滚，避免测试引用已删除符号。
