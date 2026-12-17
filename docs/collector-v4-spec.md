# SkipFlow Collector V4 规范

> 状态：架构与行为规范（待实施、待设备验证）。
> 版本关系：V4 在 V3.1 的白名单、Accessibility-only、Snapshot/Scene/Label/ContentSession、即时标注和 Dataset Builder 基础上进行运行时架构升级。V3.1 作为历史协议与迁移输入保留；V4 与 V3.1 冲突时，以本文对运行时行为、调度、变化检测和 Metrics 的定义为准。标签语义及原始数据不可篡改原则继续沿用 V3.1。
> 本文描述目标行为，不代表代码已实现或性能目标已达成。

## 1. 目标与非目标

### 1.1 目标

1. 将事件触发与周期检查统一到单一、可取消、可观测的调度系统。
2. 将“检查页面”和“保存 Snapshot”分离，避免每次检查都产生持久化记录。
3. 通过分层变化检测识别结构/语义变化，抑制无价值的动态噪声，同时不漏掉广告状态变化。
4. 让采集频率随页面稳定程度和运行资格自适应，降低无意义唤醒、节点树遍历和存储写入。
5. 建立可解释的 Metrics，能区分正常拒绝、调度抑制、采集失败和持久化失败。
6. 保持采集、人工标注、数据构建、模型推理和操作决策相互隔离。
7. 通过可重复的真实设备实验验证稳定性、延迟、资源占用与功耗。

### 1.2 非目标

- 不使用截图、OCR 或屏幕录制；输入仍仅限 Accessibility 结构化数据。
- Collector 不识别或写入广告标签，不因变化检测结果推断 ad/not_ad。
- 不把检查频率、Snapshot 数量或节点变化次数作为模型标签。
- 不允许模型预测直接触发无障碍操作；模型与决策/操作层仍严格分离。
- 不以提高轮询频率弥补事件监听缺陷。
- 不承诺仅凭应用内 Metrics 精确测量电池消耗；功耗必须通过设备实验评估。

## 2. 架构与职责边界

V4 运行时建议拆分为以下组件：

| 组件 | 唯一职责 | 不负责 |
|---|---|---|
| EligibilityGate | 白名单、前台包名、窗口归属和服务状态校验 | 调度与数据分类 |
| AccessibilityEventAdapter | 将系统事件归一化为变化提示 | 直接读取并保存 Snapshot |
| CollectionScheduler | 合并事件、定时检查、串行化任务、取消过期任务 | 节点特征解释 |
| SnapshotReader | 在资格校验通过后读取当前节点树 | 决定是否保存 |
| ChangeDetector | 对当前快照候选与基线比较，给出变化类型/证据 | 生成广告标签 |
| SnapshotPolicy | 根据变化类型、采样上限和策略决定是否持久化 | 修改原始节点内容 |
| StorageWriter | 原子/可恢复地写入 Snapshot、Scene、Label 等记录 | 改变标签语义 |
| MetricsAggregator | 聚合调度、采集、存储和资源指标 | 保存用户内容文本 |
| ContentSessionResolver | 可选地解析内容身份及 same/changed/uncertain | 判断广告状态 |
| Dataset Builder | 离线校验、脱敏、去重、分组和导出 | 改写原始采集事实 |

所有组件必须通过明确的数据对象和接口交互。AccessibilityNodeInfo 等平台对象不得跨越采集任务生命周期长期持有；节点遍历结束后及时释放引用。

## 3. EligibilityGate：采集资格与 fail-closed

沿用 V3.1 白名单要求，V4 将资格校验收敛为统一入口。

每次任务执行前至少验证：
- 无障碍服务处于可用状态；
- 当前前台应用包名存在且在用户白名单中；
- 当前窗口及根节点归属可确认；
- 根节点属于预期目标包名；
- 当前 Scene 与包名一致且仍处于 open 状态；
- 用户未暂停/停止采集。

任一条件不满足：
1. 不读取目标节点树；
2. 取消该 Scene 的待执行周期任务；
3. 按 V3.1 规则关闭当前 Scene，并记录明确 endReason；
4. 记录结构化拒绝原因，不将其计为节点读取故障。

多窗口场景必须逐窗口验证归属。系统弹窗、桌面、输入法、通知面板、采集器自身窗口不得混入目标节点树。白名单变更应立即触发重新校验。

建议资格结果枚举：
- `ELIGIBLE`
- `NOT_IN_ALLOWLIST`
- `NO_ACTIVE_WINDOW`
- `PACKAGE_UNCONFIRMED`
- `WINDOW_PACKAGE_MISMATCH`
- `SERVICE_UNAVAILABLE`
- `USER_PAUSED`
- `SCENE_CLOSED`

枚举可扩展，但不得把所有拒绝合并为一个 failedCheck。

## 4. CollectionScheduler：单一调度器

### 4.1 输入与任务模型

所有 Accessibility 事件、周期 tick、手动标注即时采集、服务恢复和窗口变化都必须进入统一调度入口。事件适配器只发送轻量提示，不直接创建采集线程或执行节点树遍历。

调度任务至少携带：
- `taskId`
- `reason`（event、poll、manual、resume 等）
- `pkg`
- `sceneId`
- `sceneGeneration`
- `requestedAtElapsedMs`
- `deadlineElapsedMs`
- `snapshotId`（仅手动流程在完成读取后产生）

### 4.2 串行化与合并

- 同一 Collector 实例同一时刻最多执行一个节点树读取任务。
- 高频事件在短去抖窗口内合并为一个待处理变化提示。
- 执行中到达的普通事件只设置 dirty/pending 标记，不再并发启动第二次读取。
- 手动标注任务具有明确优先级，但不能绕过 EligibilityGate；不得无限饿死普通调度。
- 周期 tick 与事件提示使用同一队列/状态机，不得各自维护独立定时器并竞争。
- 队列必须有界；超过容量时按 reason 合并或丢弃，并记录计数和原因。

### 4.3 过期与取消

任务开始前及读取完成后都必须验证：
- Scene ID 与 generation 未变化；
- 当前包名、窗口和白名单资格仍有效；
- deadline 未过期；
- 当前服务状态允许继续。

不满足时丢弃结果，不写入 Snapshot。不得把旧任务的 nodeIndex 用于新节点树。Snapshot/Label 仍须通过 snapshotId 锚定，禁止仅凭 nodeIndex 或时间近似关联。

### 4.4 状态机

建议调度器状态：
- `STOPPED`
- `IDLE`
- `SCHEDULED`
- `READING`
- `EVALUATING`
- `WRITING`
- `BACKOFF`

状态迁移必须可追踪；同一时刻不能出现两个有效 READING。取消、超时、异常和服务停止都必须有明确终态，不能遗留无限重试任务。

## 5. 自适应检查频率

检查频率与 Snapshot 保存频率必须分离。V4 不规定一个适用于所有应用的固定轮询间隔。

### 5.1 调度因素

下一次检查时间可以综合：
- 最近一段时间的结构/语义变化频率；
- 最近检查耗时和失败情况；
- Accessibility 事件密度；
- 当前是否处于视频播放、快速滚动等高变化状态（仅作为调度证据，不作为广告标签）；
- 设备/系统负载可获得的信号；
- 用户暂停、后台和窗口资格状态。

### 5.2 初始实验区间

以下仅为实验起点，不是最终要求：
- 事件后快速确认：约 500–1000ms 的短暂观察窗口；
- 页面持续变化：约 1–2s；
- 页面稳定：约 3–5s；
- 长时间稳定：约 5–10s 或更长；
- 失去资格：立即停止，不再轮询。

必须设置最小间隔、最大检查频率、退避上限和恢复条件。任何频率调整都要记录策略版本和原因，避免策略振荡。

### 5.3 事件驱动原则

Accessibility 事件是变化提示，不保证完整、准确或一对一对应页面变化。事件去抖不能导致无限延迟；周期检查用于补偿漏事件，但不能在无资格时运行。

## 6. ChangeDetector：分层变化检测

### 6.1 变化类型

ChangeDetector 输出变化证据，不输出广告结论。

- `STRUCTURAL`：节点新增/删除、父子关系、窗口根节点或显著布局结构变化。
- `SEMANTIC`：文本、contentDescription、资源 ID、可见性、可点击/可滚动等重要属性变化。
- `DYNAMIC`：播放进度、倒计时、计数器、时钟、动画状态等动态字段变化。
- `NO_CHANGE`：在当前比较规则下没有可识别变化。
- `UNKNOWN`：基线缺失、数据不完整或无法可靠比较。

同一轮可以同时包含多个变化维度，建议保存 `changeFlags` 数组，而不是强制互斥的单一类别。

### 6.2 规范化与签名

比较前构造规范化视图/签名：
- 忽略不稳定的运行时对象标识和不可复现字段；
- 将节点类型、稳定资源 ID、父子关系和关键属性纳入结构/语义签名；
- 对动态字段使用单独签名或字段级差异；
- 保留原始 Snapshot 内容，不因签名规范化而改写原始记录；
- 记录 `signatureVersion`，签名算法变化可离线重算。

不能仅依赖文本完全相同或整棵树哈希。动态字段白名单/黑名单必须版本化、可审计，避免把广告倒计时、广告状态或关键按钮变化误过滤。

当前版本（`signature-v4-layered`）只比较可见节点（`v=true`），并额外：
- 排除音源/原声展示节点（`contentDescription` 或文本为「音乐，…，按钮」/
  「音乐,…，按钮」的节点）：出现、消失、换歌都视为无变化；
- 不把节点坐标（`b`）纳入结构签名：动画、进度条和控件复用造成的几像素
  布局抖动不等于页面内容变化；位置仍完整保留在原始 Snapshot 中；
- 离屏/预加载节点（`v=false`）不参与比较：它们是信息流缓存，不是用户
  看到的页面状态，但原始节点仍完整写入 Snapshot。

音源只是当前 BGM 的展示元数据，不是页面状态或广告判据；原始节点始终完整
写入 Snapshot，供离线分析与特征构建使用。



### 6.3 检测结果

每次比较至少输出：
- `changeFlags`
- `structuralDelta`
- `semanticDelta`
- `dynamicDelta`
- `changedNodeCount`
- `baselineSnapshotId`
- `signatureVersion`
- `comparisonConfidence`

comparisonConfidence 仅表示比较结果可靠程度，不是广告概率。

## 7. SnapshotPolicy：检查不等于保存

### 7.1 保存决策

SnapshotPolicy 依据变化证据、来源、采样上限和数据完整性决定保存：
- STRUCTURAL：默认保存。
- SEMANTIC：默认保存；可通过经过验证的字段策略抑制低价值噪声。
- DYNAMIC：默认不因单纯动态变化持续保存；对明确需要保留的动态字段/状态变化采用受控采样。
- NO_CHANGE：默认不保存。
- UNKNOWN：根据来源和完整性采取保守策略；手动标注即时采集不得因签名不确定而静默复用旧快照。

### 7.2 关键例外

- 手动标注：必须即时读取并保存新的 Snapshot，随后才写入引用该 Snapshot ID 的 Label。
- 首次进入 Scene：保存基线 Snapshot。
- 结构或重要语义变化：保存。
- 广告覆盖层出现/消失：若在 Accessibility 结构或重要语义上可观察到变化，应保存；不得因为它不是内容身份变化而丢弃。
- 内容身份变化：若对应节点结构/语义变化，按正常变化策略处理；ContentSession 更新不能替代 Snapshot。
- 周期性抽样：允许按配置保存低频基准样本，以便还原长时间稳定页面；必须明确标记 reason，且设置上限。

### 7.3 标签优先级与人工纠错

页面级同一 Snapshot 的有效标签按来源取优先级：`manual`（人工）最高，
`manual_timeline`（人工结论的时间线回填）其次，`rule`（自动规则）最低；
同来源按时间取最新。

- 用户点「非广告」时，追加 `manual/not_ad`；同一 Scene、同可见文本、
  前后时间窗内的自动快照追加 `manual_timeline/not_ad`，用于纠正规则此前
  误标的 `rule/ad`；后续同文本自动快照继承 `not_ad`，规则不得再覆盖为 `ad`。
- 用户点「广告」时，同样追加 `manual/ad` 并对同文本自动快照回填
  `manual_timeline/ad`；人工已明确标注的快照不被时间线覆盖。
- 旧标签不删除，历史仍可追溯；运行时和离线读取都按上述优先级取当前有效结论。

### 7.4 去重语义

原始采集事实不得静默删除。运行时可抑制未落盘的重复候选；已保存记录由 Dataset Builder 进行完全/近重复分析并输出映射。去重算法、阈值和版本必须记录。相似度阈值不得未经验证地作为训练样本删除依据。

建议 Snapshot 增加可选元数据：
- `captureReason`
- `changeFlags`
- `baselineSnapshotId`
- `signatureVersion`
- `snapshotPolicyVersion`

原始节点字段和 V3.1 的 ID、seq、Scene 引用、Label 目标稳定性要求继续有效。

## 8. Scene 与 ContentSession 生命周期

Scene 仍表示同一包名下连续采集会话，不表示广告或单个内容。Scene 不跨包名；离开资格范围时关闭。

ContentSession 是可选派生实体：
- 可表示视频、剧集、商品、文章、帖子或 unknown；
- 仅在同一 Scene、同一包名内有效；
- 通过 same/changed/uncertain 表达内容身份变化；
- 广告覆盖层出现/消失不单独触发 ContentSession 切换；
- 内容检测失败不得阻断 Snapshot 采集；
- 内容类型识别置信度与身份匹配置信度必须分开表达。

剧集粒度等领域语义由 ContentStrategy 明确配置；不能将一个 unknown 类型与 0.95 身份置信度混为一谈。ContentSession 变更不产生广告标签。

## 9. Metrics V4：统一可观测性

Metrics 采用固定时间窗口聚合，默认不写入页面文本或不必要的个人内容。每个窗口记录起止时间、设备/应用版本、策略版本和采集状态。

### 9.1 Scheduler 指标

- `eventsReceived`
- `eventsCoalesced`
- `debounceSuppressed`
- `pollTicks`
- `tasksEnqueued`
- `tasksStarted`
- `tasksCompleted`
- `tasksCancelled`
- `tasksExpired`
- `queueDepthMax`
- `queueWaitMsP50/P95`
- `activeReadMax`（必须不大于 1）
- `taskConflict`（需定义具体冲突语义，不能只计数不解释）

### 9.2 Eligibility 与 Collector 指标

- 按拒绝原因统计 eligibility 结果；
- `checksStarted`、`checksSucceeded`、`checksFailed`；
- 节点树读取耗时 P50/P95/P99/max；
- 节点数分布、窗口数和根节点数；
- 节点遍历异常、超时、空根节点等分类计数。

正常的 NOT_IN_ALLOWLIST、USER_PAUSED 等拒绝不应计入 checksFailed。

### 9.3 Snapshot 与 Storage 指标

分别统计：
- 自动 Snapshot 候选数、保存数、抑制数；
- 手动即时 Snapshot 候选数、保存数、失败数；
- 按 STRUCTURAL/SEMANTIC/DYNAMIC/NO_CHANGE/UNKNOWN 分类的保存决策；
- 写入成功、失败、重试、恢复和损坏行数；
- JSONL 字节数、平均记录大小；
- Dataset Builder 完全重复/近重复统计（离线指标）。

`snapshotsSaved` 必须定义为总保存数，另设 `autoSnapshotsSaved` 与 `manualSnapshotsSaved`，避免手动标注快照被漏计或重复计数。

### 9.4 资源指标

可获得时记录：
- Collector 进程 CPU 时间增量；
- 采集任务累计耗时；
- 唤醒/定时器触发次数；
- 内存使用或峰值；
- 存储写入字节数。

若 Android 平台无法可靠提供某项指标，记录 unavailable，不得用估算值伪装精确值。Metrics 本身必须限频和聚合，避免产生新的高负载。

## 10. 功耗与性能验证

应用内工作耗时不等于 CPU 利用率，也不等于电池消耗。功耗结论必须来自真实设备对照实验。

### 10.1 实验矩阵

至少覆盖：
1. 采集服务关闭；
2. 服务开启但不在白名单应用；
3. 白名单应用前台、静态页面；
4. 白名单应用快速滚动/频繁内容变化；
5. 视频播放；
6. 屏幕关闭/息屏；
7. 白名单应用切换到非白名单应用；
8. 服务停止后观察是否仍有任务或唤醒。

### 10.2 控制变量

同一设备、相同系统版本、相同亮度/网络/音量/后台应用、相同测试时长和相同使用路径。每组重复多次，记录环境条件。对照采集开启/关闭，尽可能结合 Android 电池统计、Battery Historian/Perfetto 等系统级证据。

### 10.3 报告

报告必须包含：
- 检查频率、保存频率和节点树耗时；
- CPU 时间、唤醒次数、内存和写入量；
- 电量变化及测量方法；
- 设备、系统版本、测试时长和场景；
- 与关闭采集服务的基线差值；
- 测量误差、重复次数和限制。

不得仅凭一小时电量百分比或 Metrics 的 checkWorkMs 推断 Collector 是唯一耗电来源。

## 11. 隐私、稳定性与数据完整性

- 默认空白白名单；所有入口统一经过 EligibilityGate。
- 只采集 Accessibility 结构化数据，不截图、不 OCR。
- 原始数据默认本地保存；导出/上传须用户明确授权。
- 姓名、手机号、地址、账号、订单号等按版本化策略脱敏。
- 采集失败、写入失败、服务停止和进程重启均应可恢复。
- Snapshot 写入必须避免半行被误认为有效记录；建议临时缓冲/原子提交或可校验的行级恢复机制。
- Label 追加式保存；修订通过 supersedes 关联，不覆盖历史。
- 变化签名、采集策略、动态字段规则和 Metrics schema 都必须版本化。
- 任何失败都不得通过伪造 Snapshot、Label 或 Scene 记录来“补齐”数据。

## 12. Dataset Builder V4 要求

沿用 V3.1 Dataset Builder 规则，并增加：
1. 识别 V3.1 与 V4 Snapshot schema/可选元数据，拒绝未知版本或进入隔离区。
2. 验证 baselineSnapshotId 引用、Scene 边界和 signatureVersion。
3. 保留原始 Snapshot 与运行时抑制决策的区别；没有落盘的候选不得伪装成 Snapshot。
4. 将 changeFlags、captureReason、policyVersion 作为审计/分组特征，不映射成广告标签。
5. 自动统计按变化类型的保存率、候选抑制率和样本覆盖偏差。
6. 完全/近重复分析输出原始 ID 到 canonical ID 的映射，不删除原始事实。
7. 标签冲突、无效引用、隐私字段和内容素材泄漏风险继续按 V3.1 规则处理。
8. Scene/会话/内容素材分组拆分，不能按 Snapshot 随机拆分。
9. manifest 记录 Collector、schema、signature、SnapshotPolicy、脱敏和 Builder 版本。
10. 输出 quality-report，明确自动抑制造成的采样偏差及其限制。

未标注 Snapshot 仍不是 not_ad；变化类型不等于广告标签；ContentSession 不等于广告标签。

## 13. 兼容与迁移策略

- V3.1 原始文件只读保留，不原地升级或重写。
- V4 新采集使用新的 schemaVersion/可选字段版本；是否提升 Snapshot schemaVersion，由实现阶段根据字段兼容性确定，不能只因 Collector 主版本变化而机械改动。
- Dataset Builder 必须支持读取 V3.1 和 V4 数据，并统一映射到内部规范化模型。
- V3.1 中没有的变化签名、captureReason、Metrics 细分字段保持 null/unknown，不得回填推测值。
- V3.1 的 Scene、Snapshot、Label ID 和标签语义必须保留。
- V4 迁移输出应包含来源文件哈希、迁移工具版本、转换规则和异常报告。

## 14. 验收标准

### P0：资格与调度

1. 所有事件、轮询、手动标注入口都经过 EligibilityGate。
2. 同一时刻有效节点树读取数始终不大于 1。
3. 高频事件突发不会造成无界队列、线程或定时器。
4. 事件与周期检查不会并行读取同一窗口。
5. Scene 切换/关闭、白名单变化、服务停止后旧任务被取消或丢弃。
6. 正常资格拒绝与真正采集故障分开统计。

### P0：变化检测与保存策略

1. 检查和保存频率分离。
2. 完全无变化时默认不重复保存。
3. 结构和重要语义变化按策略保存。
4. 单纯动态噪声不会造成无界快照增长。
5. 广告覆盖层可观察的出现/消失不会被动态过滤规则误抑制。
6. 手动标注始终产生即时新 Snapshot，并只引用该 Snapshot ID。
7. 变化算法版本可追踪，原始节点树不被签名过程改写。

### P0：Metrics 与资源

1. 自动/手动 Snapshot 保存数量分别统计且总数可核对。
2. 任务冲突、事件合并、过期、取消、资格拒绝均有明确语义。
3. 读取耗时有分位数；失败原因可分类。
4. Metrics 聚合自身不会造成高频日志或明显额外负载。
5. 不将工作耗时误报为 CPU 利用率或电量。

### P0：设备验证

1. 完成静态页面、动态页面、视频、息屏、切换应用和停止服务测试。
2. 在相同条件下与关闭采集服务的基线对照。
3. 记录设备、系统、时长、重复次数和测量限制。
4. 未通过功耗/稳定性验证前，不宣称达到低功耗目标。

### P1：内容与数据集

1. ContentSession 仍可选且不阻断 Snapshot。
2. V3.1/V4 数据均可由 Dataset Builder 读取。
3. 标签语义、脱敏、防泄漏和质量报告保持一致。
4. 变化类型和策略字段不被当作广告监督标签。

## 15. 实施顺序

- **P0-1：基线与埋点核对**：确认当前 taskConflict、checkWorkMs、事件去抖、检查失败的真实代码语义。
- **P0-2：EligibilityGate 与单一 CollectionScheduler**：先解决并发、重复任务、取消和队列边界。
- **P0-3：检查/保存分离**：建立候选 Snapshot 与 SnapshotPolicy。
- **P0-4：ChangeDetector**：实现版本化结构/语义/动态差异，先影子运行并比较，不立即抑制保存。
- **P0-5：Metrics V4**：补齐自动/手动保存、拒绝原因、队列和资源指标。
- **P0-6：设备功耗实验**：使用相同场景对照，依据数据调整策略。
- **P1-1：ContentSession 语义与策略优化**。
- **P1-2：Dataset Builder V4 兼容、质量报告和采样偏差分析**。
- **P2：在数据量和标签质量足够后开展模型训练与设备端推理验证**。

实施必须按阶段提交，先审计现有实现，再提出迁移计划；禁止仅凭本文一次性重写整个采集器。每一阶段都应有单元测试、设备测试和回滚点。

## 16. 当前实测问题与设计依据

本节记录 2026-12-17 一批 V3 运行数据的审计结果，仅作为本次样本的证据，不代表所有设备或版本必然出现相同表现。

该批数据包含 1,089 条 Snapshot、1 条 Scene、1 条 ContentSession、4 条 Snapshot 级 Label 和 14 个 Metrics 窗口。结构关联与节点树基本校验通过；4 条人工标签均正确引用即时采集的 Snapshot，标签与快照时间差约 32–42ms。

Metrics 汇总显示：
- 1,552 次检查，约 846 秒窗口时长，约 1.83 次检查/秒；
- 1,085 条自动保存 Snapshot，另有 4 条手动标注 Snapshot；
- 761 次 Task Conflict；
- 6,080 次事件去抖；
- 2,314 次 scheduled wakeups；
- 中间窗口节点树读取耗时 P50 约 369–574ms，P95 最高约 884ms，最大约 1,097ms；
- 196 次 failedChecks 集中在采集开始和结束附近，现有汇总不足以判断它们是正常资格拒绝还是实际读取故障；
- Metrics 的 snapshotsSaved 为 1,085，与自动保存数相符，但未包含 4 条手动快照，说明字段口径需要明确；
- 1,089 条快照中有 1,087 种不同节点树，单纯整树完全相等判断不足以抑制动态噪声。

上述数据不能单独证明电池消耗由 Collector 引起，也不能把 checkWorkMs 直接解释为 CPU 利用率。V4 因此优先补齐调度语义、变化检测和可观测性，再开展设备级功耗对照。

## 17. 决策记录

- V4 是 V3.1 的演进，不是推翻重建。
- 白名单、Accessibility-only、fail-closed、标签语义和隐私原则保持不变。
- 单一调度器是强制架构约束；同一时刻最多一个有效节点树读取。
- 检查与保存分离；不要求每次检查都落盘。
- ChangeDetector 只描述变化，不推断广告。
- SnapshotPolicy 负责保存决策；原始记录与离线去重分开。
- ContentSession 是可选派生数据，不能阻断采集或产生广告标签。
- Metrics 必须区分自动/手动保存、资格拒绝、任务抑制和真实故障。
- 所有轮询参数、签名阈值和功耗目标都必须通过真实设备实验确定。
- 本规范完成不代表代码已实现；每项能力以代码、测试和设备报告为准。
