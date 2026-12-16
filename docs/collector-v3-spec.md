# 采集器 V3 规范

> 状态：设计规范（待实施）。本文是采集器 V3 的目标行为与数据协议，不代表代码已经实现。
> 适用范围：Android Capture 应用、AccessibilityService、人工标注、JSONL 持久化与离线数据集构建。
> 版本关系：V3 继承 V2 已有的应用白名单、无障碍节点树采集和基础 Snapshot/Scene 数据结构，并修订 Scene 语义、标注粒度、持久化和数据质量规则。本文与 V2 冲突时以 V3 为准。

## 1. V3 目标与非目标

### 1.1 目标

1. 只采集用户明确选择的目标应用，不采集桌面、系统界面或采集器自身。
2. 只使用 Accessibility 节点结构化信息；不截图、不 OCR、不要求截图权限。
3. 忠实记录当前界面状态，不由采集器推断页面是否为广告。
4. 将采集、人工标注、Scene 管理、数据集构建和模型训练分层。
5. 支持页面级 Snapshot 标签、连续时间段 Segment 标签和节点级标签。
6. 输出可校验、可追溯、可版本化的 JSONL 数据。
7. 对前台应用或窗口归属无法确认的情况采取 fail-closed。

### 1.2 非目标

- 采集器不负责自动识别广告，不得把模型预测写成人工标签。
- Scene 不代表广告生命周期，也不代表 Scene 内所有页面具有相同标签。
- 采集器不负责决定是否点击、跳过或执行其他无障碍操作。
- 未标注数据不自动作为负样本。
- 不为满足训练需要而伪造节点关系、补造标签或修改原始采集事实。

## 2. 核心概念与职责

| 实体/模块 | 定义 | 职责 |
|---|---|---|
| Snapshot | 某一时刻采集到的一份节点树 | 记录当时页面结构与采集元数据 |
| Scene | 同一目标应用中的连续采集会话 | 组织快照，不表达广告状态 |
| Segment | Scene 内一段连续时间/序号范围 | 表达这段期间页面处于某种状态 |
| Label | 人工对目标对象作出的判断 | 保存标注目标、结果、来源和修订关系 |
| Dataset Builder | 离线数据集构建器 | 校验、映射标签、脱敏、去重和拆分样本 |

职责边界：
- Collector：采集 Snapshot，管理 Scene 生命周期；不推断广告标签。
- Labeling UI：让用户对当前 Snapshot、时间段或具体节点标注。
- Storage：按实体语义持久化，不把状态更新误当作多个独立 Scene。
- Dataset Builder：将原始记录和标签转换为训练样本。
- Trainer：只消费经过校验的数据集，不直接读取含义不明的原始日志作为监督标签。

## 3. 应用白名单与采集边界

沿用 V2 的白名单原则：
- 默认空白名单；空白名单表示不允许采集任何应用。
- 用户可从已安装且可启动的应用中搜索、多选和持久化目标包名。
- 优先通过 Launcher Intent 查询可启动应用，避免仅为展示列表而申请 QUERY_ALL_PACKAGES。
- 白名单校验必须覆盖无障碍事件、定时轮询、手动采集/标记、活动窗口、多窗口/多根节点和服务重连等所有入口。
- 当前前台包名或窗口归属无法可靠确认时，丢弃本次采集并停止当前 Scene。
- 系统弹窗、桌面、输入法、通知面板、采集器悬浮窗等不得混入目标应用节点树。
- 手动标记不能绕过白名单；标记动作必须绑定一个已成功采集且归属校验通过的 Snapshot。
- 白名单变化后立即重新校验当前前台应用；不符合时停止采集并关闭当前 Scene。

具体配置字段和应用选择 UI 沿用 `docs/collector-v2-spec.md` 第 2 节；如有冲突，以本 V3 规范为准。

## 4. Scene 生命周期：只表示采集会话

### 4.1 定义

Scene 是同一包名下连续采集活动的容器。它不表示广告状态，也不表示一个固定页面。

同一个 Scene 内可以出现：
- 非广告页面；
- 广告页面；
- 广告出现、消失和再次出现；
- 视频/剧集切换；
- 页面内容滚动或局部刷新。

因此，Scene 级 `ad` 标签不得自动传播到该 Scene 的全部 Snapshot。

### 4.2 创建与关闭

创建 Scene：
- 进入白名单应用且前台包名、窗口归属校验通过；
- 当前不存在可继续使用的同包名开放 Scene。

关闭 Scene：
- 切换到桌面、非白名单应用或其他包名；
- 应用进入不符合采集策略的后台状态；
- 用户停止采集或无障碍服务停止；
- 前台包名/窗口归属丢失或发生冲突；
- 经验证的空闲超时策略触发。

从白名单应用 A 切换到白名单应用 B，必须关闭 A 的 Scene 并为 B 创建新 Scene。Scene 不得跨包名。

### 4.3 页面变化与 Scene 的关系

页面变化、广告出现/消失、视频切换、内容滚动不自动创建新 Scene。它们产生新的 Snapshot（具体采集频率由采集策略控制），由 Snapshot/Segment 标签表达页面状态变化。

空闲超时初始可用 60 秒作为实验值，但必须通过真实设备数据评估；不得将其作为未经验证的永久常量。

### 4.4 Scene 状态与持久化

Scene 实体至少包含：
```json
{
  "schemaVersion": 3,
  "id": "scene_uuid",
  "pkg": "com.example.target",
  "startAt": 1797121316007,
  "endAt": null,
  "snapshotCount": 0,
  "firstSeq": null,
  "lastSeq": null,
  "status": "open",
  "endReason": null
}
```

字段：
- `id`：Scene 唯一 ID。
- `pkg`：固定包名，Scene 生命周期内不可改变。
- `startAt/endAt`：开始/结束 Unix 毫秒。
- `snapshotCount`：该 Scene 当前累计快照数。
- `firstSeq/lastSeq`：已写入快照的序号边界。
- `status`：`open` 或 `closed`。
- `endReason`：关闭原因；开放状态为空。

**推荐持久化语义：**
- Snapshot：追加式，一条快照一行，不原地改写。
- Label：追加式，修订时新增 Label 并通过 `supersedesLabelId` 关联旧标签。
- Scene：逻辑上是一条实体记录；运行中可在内存/数据库事务中更新，关闭时写出最终实体。若因崩溃恢复需要保存中间状态，必须明确标记为状态事件/版本记录，不能让读取方误把每次更新都当成一个独立 Scene。
- 导出 JSONL 默认每个 Scene ID 只输出一条最终实体记录。若导出的是事件日志，必须使用独立文件或明确的记录类型和版本字段。

同一 Scene 的多条状态更新不能被统计为多个 Scene，也不能作为多份训练样本。

## 5. Snapshot V3 与节点树约束

Snapshot 继续采用一行一个完整对象的 JSONL 形式。V3 的 Snapshot 版本号使用 3；字段语义沿用 V2，建议结构如下：

```json
{
  "schemaVersion": 3,
  "id": "snapshot_uuid",
  "sceneId": "scene_uuid",
  "seq": 1,
  "ts": 1797121316007,
  "elapsedMs": 123456789,
  "pkg": "com.example.target",
  "w": 1080,
  "h": 2400,
  "n": 2,
  "source": "auto",
  "eventType": "window_content_changed",
  "windowId": 12,
  "roots": [0],
  "nodes": [
    {
      "i": 0,
      "p": -1,
      "d": 0,
      "cls": "android.widget.FrameLayout",
      "id": "",
      "t": "",
      "cd": "",
      "b": [0, 0, 1080, 2400],
      "c": false,
      "s": false,
      "dis": false,
      "v": true,
      "f": false,
      "sel": false,
      "chk": false,
      "checked": false,
      "focus": false
    },
    {
      "i": 1,
      "p": 0,
      "d": 1,
      "cls": "android.widget.TextView",
      "id": "com.example:id/title",
      "t": "示例内容",
      "cd": "",
      "b": [20, 100, 500, 160],
      "c": false,
      "s": false,
      "dis": false,
      "v": true,
      "f": false,
      "sel": false,
      "chk": false,
      "checked": false,
      "focus": false
    }
  ]
}
```

字段语义：
- `schemaVersion`：Snapshot 协议版本。
- `id`：Snapshot 唯一 ID。
- `sceneId`：所属 Scene。
- `seq`：Scene 内严格递增序号。
- `ts`：Unix 毫秒。
- `elapsedMs`：Android `SystemClock.elapsedRealtime()`；只用于同设备单调时间差，不与 Unix 时间直接混算。
- `pkg`：已通过白名单与窗口归属校验的应用包名。
- `w/h`：节点边界框使用的坐标空间尺寸。
- `n`：必须等于 `nodes.length`。
- `source`：`auto` 或 `manual`。
- `eventType`：触发采集的事件类型。
- `windowId`：可用时记录窗口 ID。
- `roots`：所有真实根节点的索引；不得为了单根结构而伪造 virtual root。
- `nodes`：按稳定遍历顺序排列的节点数组。

节点字段沿用 V2：`i,p,d,cls,id,t,cd,b,c,s,dis,v,f,sel,chk,checked,focus`。缺失属性必须按统一协议表达，不能把“无法读取”伪装成 false。

### 5.1 节点关系不变量

1. `i` 必须与数组下标一致且连续。
2. `p` 必须为 -1 或指向同一快照中存在的节点。
3. 父节点必须先于子节点输出。
4. `d` 必须与真实父子关系一致。
5. 不允许循环；每个节点最多一个父节点。
6. `roots` 必须恰好列出所有 `p == -1` 的节点，且索引有效、不重复。
7. `n == nodes.length`。
8. 多窗口/多根节点必须保留真实归属，不得跨窗口拼接出虚假父子关系。
9. 一旦 Snapshot 被 Label 的 `nodeIndex` 引用，节点数组顺序不可改变；修复数据应生成新版本并保留映射。

### 5.2 Snapshot 采集频率与重复数据

- 采集频率由明确的策略控制，不把每个无障碍事件都无条件转换成快照。
- 允许保留相邻重复快照用于还原采集过程，但必须能识别完全重复/高度相似记录。
- 重复快照不等于独立训练样本；去重决策由 Dataset Builder 完成，原始采集记录不应被静默删除。
- Snapshot 的时间戳和 Scene 序号必须能稳定排序；同一 Scene 内不得出现重复 seq。

## 6. 标注模型：Snapshot、Segment、Node

### 6.1 标注基本原则

- 标注表达人工判断，不是采集器推断。
- 页面标签和节点标签是独立监督信号。
- 未标注不等于负类。
- 不确定时使用 `uncertain` 或 `unknown`，不强迫标注者二选一。
- 每个 Label 都有独立 ID、目标引用、标注来源、时间和修订关系。
- 标签修订新增记录，不覆盖旧记录。

### 6.2 页面级 Snapshot 标签

用于标记某一份 Snapshot 对应的页面状态：

```json
{
  "schemaVersion": 3,
  "id": "label_uuid",
  "targetType": "snapshot",
  "targetId": "snapshot_uuid",
  "label": "ad",
  "source": "manual",
  "at": 1797121316007,
  "supersedesLabelId": null
}
```

页面标签枚举：
- `ad`：当前 Snapshot 所代表的页面状态是广告。
- `not_ad`：当前 Snapshot 所代表的页面状态不是广告。
- `uncertain`：无法可靠判断，不参与页面二分类损失。

手动标记“当前页面是广告”必须绑定当前可见且已成功保存的 Snapshot，不能只写一个没有快照锚点的 Scene 标签。

### 6.3 Segment 时间段标签

用于标记同一 Scene 内一段连续页面状态。Segment 采用闭区间序号：

```json
{
  "schemaVersion": 3,
  "id": "label_uuid",
  "targetType": "segment",
  "sceneId": "scene_uuid",
  "startSeq": 10,
  "endSeq": 14,
  "label": "ad",
  "source": "manual",
  "at": 1797121316007,
  "supersedesLabelId": null
}
```

约束：
- `startSeq <= endSeq`，且两个边界都必须存在于该 Scene。
- Segment 不得跨 Scene 或跨包名。
- Segment 代表标注者确认的状态区间，不意味着区间内每一帧都必然完全相同；如果中间存在已知状态变化，应拆分为多个 Segment。
- 仅当用户明确选择“从当前时刻开始标记一段广告”时，才创建开放中的标注操作；结束时必须由用户明确结束或按清晰定义的交互规则收尾。
- 如果标注者只知道某个快照是广告，不应自动扩展成时间段。

### 6.4 节点级标签

用于标记具体节点与广告的相关性：

```json
{
  "schemaVersion": 3,
  "id": "label_uuid",
  "targetType": "node",
  "targetId": "snapshot_uuid",
  "nodeIndex": 12,
  "label": "ad_related",
  "source": "manual",
  "at": 1797121316007,
  "supersedesLabelId": null
}
```

节点标签枚举：
- `ad_related`：节点与广告内容或广告行为相关。
- `not_ad_related`：已确认与广告无关。
- `unknown`：未标注或无法判断，不参与节点损失。

节点标签必须引用具体 Snapshot 和该快照中的节点索引。节点数组不得重排。节点“广告相关”不等于“可点击”或“可执行操作”；V3 不训练操作目标分类。

### 6.5 Scene 级标签的限制

V3 不把 Scene 级 `ad/not_ad` 作为默认页面训练标签。

如果保留 Scene 级人工备注，只能用于描述整个采集会话的元信息，例如“本 Scene 曾出现广告”，必须使用独立的会话属性/备注语义，不能将其转换成所有 Snapshot 的 pageTarget。

当前已检查的数据中，Scene 级 `ad` 标签对应的 Scene 内同时存在广告和非广告内容，因此这些标签不能直接用于页面级监督训练。

### 6.6 标注交互建议

标注界面至少区分以下操作，不使用含义模糊的单一“标记广告”按钮：
1. **标记当前页面为广告/非广告/不确定**：创建 Snapshot 标签，锚定当前 Snapshot。
2. **开始/结束广告时间段**：创建 Segment 标签，记录开始和结束 seq。
3. **标记广告相关节点**：在当前 Snapshot 节点树中选择节点，创建 Node 标签。

标注操作必须显示其作用范围（当前快照、时间段或节点）。标注发生时如果没有可用 Snapshot、当前 Scene 已关闭或应用归属校验失败，应拒绝写入并提示原因。

## 7. JSONL 持久化与文件语义

建议导出目录：

```text
dataset/
  raw/
    snapshots/snapshots.jsonl
    scenes/scenes.jsonl
  labels/
    labels.jsonl
  export/
    manifest.json
    quality-report.json
```

文件规则：
- `snapshots.jsonl`：每行一个 Snapshot，追加写入。
- `scenes.jsonl`：每个 Scene ID 默认一行最终实体；不要把每次 snapshotCount 更新都作为一条新 Scene 实体导出。
- `labels.jsonl`：每行一个 Label，追加写入；修订通过新 Label 记录表达。
- 所有文件 UTF-8，每行独立 JSON 对象；单行损坏应能定位，不应导致整份文件无法诊断。
- 每个实体必须有 `schemaVersion` 和稳定 ID。
- 导出时生成 manifest，记录导出时间、协议版本、记录数、文件哈希、来源设备/采集版本（不包含不必要的个人信息）和脱敏策略版本。
- 写入应具备崩溃恢复能力；不得将半写入 JSON 行当作有效记录。
- Scene 状态恢复和中间日志若确有需要，应使用独立事件类型/文件，并明确事件序号、版本和最终状态归并规则。

## 8. Dataset Builder 输入与标签映射

Dataset Builder 必须先校验原始实体，再生成训练样本。

处理步骤：
1. 校验 JSONL 每行可解析、schemaVersion 可识别。
2. 校验 Snapshot ID 唯一、Scene ID 唯一、Label ID 唯一。
3. 校验 Snapshot 的 sceneId 存在，pkg 与 Scene.pkg 一致。
4. 校验 Scene 的 snapshotCount、firstSeq、lastSeq 与实际 Snapshot 集合一致。
5. 校验 Scene 内 seq 唯一且递增。
6. 校验节点数量、索引、roots、父子关系和深度。
7. 校验 Label 目标存在；Segment 边界有效；Node 的 nodeIndex 有效。
8. 检测标签冲突、重叠 Segment 和 supersedes 链异常；冲突不得静默覆盖。
9. 脱敏并记录策略版本。
10. 统计重复/近重复 Snapshot，保留原始 ID 和去重映射。
11. 按 Scene/采集会话/素材分组拆分数据。
12. 输出数据集 manifest 与质量报告。

训练目标映射：
- Snapshot 标签 `ad` -> `pageTarget=1`。
- Snapshot 标签 `not_ad` -> `pageTarget=0`。
- Snapshot 标签 `uncertain` -> 页面 mask=0。
- Segment 标签按闭区间映射到该 Scene 对应 seq 的 Snapshot；未覆盖 Snapshot 不自动产生标签。
- Node 标签映射为 `nodeTargets`：`ad_related=1`、`not_ad_related=0`、`unknown=-1`；`nodeMask` 仅对明确标注的节点置 1。
- Scene 备注“曾出现广告”不映射为 pageTarget。
- 页面级标签不自动扩展为节点标签。

建议训练样本字段：
- `sampleId`
- `sceneId`
- `pkg`
- `snapshotId`
- `labelIds`
- `pageTarget` 与 `pageMask`
- `nodeTargets` 与 `nodeMask`
- `features`
- `sourceSchemaVersion`
- `featureVersion`

同一 Snapshot 可以有页面标签和部分节点标签；未标注节点保持 mask=0。

## 9. 数据质量报告与隔离规则

每次导出必须生成质量报告，至少包含：

### 9.1 结构完整性
- JSONL 解析成功/失败行数；
- 各 schemaVersion 记录数；
- Snapshot、Scene、Label 唯一 ID 数与重复数；
- Snapshot -> Scene 引用完整率；
- Scene 统计字段与实际快照数量的一致性；
- seq 缺失、重复或乱序数量；
- 节点 n、i、p、d、roots 校验结果；
- 多窗口/多根节点归属异常数量。

### 9.2 标签质量
- Snapshot/Segment/Node/Scene 各类型标签数量；
- ad/not_ad/uncertain 和 ad_related/not_ad_related/unknown 分布；
- 无效 target、无效 nodeIndex、无效 Segment 边界数量；
- 冲突标签、重叠区间、失效 supersedes 引用数量；
- 已标注 Snapshot 覆盖率、已标注节点覆盖率；
- 每个 Scene 的标签覆盖分布。

### 9.3 数据多样性与重复
- 包名分布、Scene 数、Snapshot 数；
- 每 Scene 快照数量与持续时间分布；
- 完全重复和近重复 Snapshot 比例；
- 不同应用、不同页面状态、不同广告形态的覆盖情况。

质量策略：
- 结构损坏、引用无效、窗口归属不明的记录进入隔离区，不进入训练集。
- 标签冲突不得静默采用“最后写入优先”；必须保留并报告。
- 未标注数据可以保留用于后续标注或无监督分析，但不进入有监督负样本。
- 数据质量报告必须随数据集版本一起保存。

## 10. 隐私要求

- 只采集白名单应用。
- 对手机号、姓名、地址、账号、订单号等个人信息做脱敏。
- 原始数据默认本地保存；上传/导出须由用户明确授权。
- 脱敏过程可复现，记录策略版本。
- 训练数据不保留不必要的个人信息。
- 不因脱敏而破坏节点 ID、节点索引、父子关系和标签引用。

## 11. 对当前采集数据的审计结论

本节记录 V3 设计的直接依据，属于对当前测试数据的审计结果，不代表所有版本采集器都必然存在同样问题。

本次检查的三个 JSONL 文件：
- Snapshot：115 条，ID 无重复；所有记录包名均为 `com.phoenix.read`。
- Scene 文件：121 行，但只有 3 个唯一 Scene ID，说明同一 Scene 的状态更新被重复追加导出。
- Label：2 条，均为 Scene 级 `ad` 标签，没有 Snapshot、Segment 或 Node 级标签。
- 节点数组的 `n`、连续索引、父索引和深度关系检查通过；Snapshot 的 Scene 引用有效，roots 检查通过。
- 三个 Scene 的快照数分别为 8、2、105；最长 Scene 约 108 秒。
- 最长 Scene 中同时出现广告商品内容与短剧正文，广告状态并非覆盖整个 Scene。
- 两条 Scene 标签的标记时间与对应手动采集时间接近，说明手动动作与采集时间关联的基础能力可继续保留。

结论：
1. 节点树采集与基础结构校验结果总体符合预期，不需要推翻重做。
2. Scene 的会话容器语义必须与广告状态标签分离。
3. 当前 Scene 级标签不能作为 Snapshot 页面标签使用。
4. 需要增加 Snapshot、Segment、Node 标注能力，才能形成页面级和节点级监督数据。
5. Scene JSONL 的重复状态记录语义必须明确，默认导出应归并为每个 Scene 一条最终实体。
6. 当前数据只有一个应用包名，不能用于验证跨应用泛化。
7. 目前仅有两条 Scene 级标签，不能训练可靠的页面/节点双任务模型，尤其不能训练节点级 Head。

## 12. V2 数据迁移

- V2 Snapshot 可由显式迁移器转换为 V3 Snapshot；迁移器必须保留原始 ID 或建立稳定映射，并记录来源版本、迁移器版本和校验结果。
- V2 Scene 重复状态行必须按 Scene ID 归并；不能把每行当成独立 Scene。
- V2 Scene 标签不得自动转成该 Scene 所有 Snapshot 的 `ad` 标签。
- 如果原始标记时间能与某个 Snapshot 可靠匹配，可由人工确认后生成 Snapshot 标签；不能只凭时间接近就静默升级为确定标签。
- 如果标注者能确认广告开始/结束范围，可重新创建 Segment 标签；不能从 Scene 级标签推断时间段边界。
- 无法确认语义的旧标签保留为旧格式/待复核数据，不进入页面级监督训练。
- Node 标签只能由人工对具体 Snapshot 节点明确标注，不得从页面或 Scene 标签推导。

## 13. 验收标准

### 13.1 采集边界
1. 空白名单时不产生任何目标快照。
2. 只采集白名单应用；桌面、系统 UI、采集器自身不进入节点树。
3. 包名/窗口归属无法确认时 fail-closed。
4. 白名单应用之间切换时关闭旧 Scene 并创建新 Scene。
5. Scene 不跨包名；关闭后不能继续追加 Snapshot。
6. 手动采集和标注不能绕过白名单与窗口归属检查。

### 13.2 数据协议
1. Snapshot ID、Scene ID、Label ID 唯一。
2. Snapshot 的 sceneId/pkg 引用一致。
3. Scene 最终记录每个 ID 一条，统计字段与 Snapshot 集合一致。
4. Scene 内 seq 唯一且递增。
5. 节点 n、i、p、d、roots 全部通过校验。
6. 标签目标、Segment 边界和 Node 索引全部有效。
7. Snapshot 节点数组在标签创建后不重排。
8. JSONL 不包含半写入或不可定位的损坏记录。

### 13.3 标注语义
1. 当前页面标记生成 Snapshot 标签。
2. 时间段标记生成明确 startSeq/endSeq 的 Segment 标签。
3. 节点标记生成 snapshotId + nodeIndex 的 Node 标签。
4. Scene 级“曾出现广告”备注不会传播为全 Scene 的页面标签。
5. 未标注和 uncertain/unknown 不会被当作负样本。
6. 标签修订保留历史并建立 supersedes 关系。

### 13.4 数据集
1. Dataset Builder 对结构、引用、标签、重复和隐私进行校验。
2. 无效记录进入隔离区并在报告中计数。
3. 输出 manifest 和质量报告。
4. 同一 Scene/会话不能跨训练、验证和测试集合。
5. 跨应用评估必须有未参与训练的应用留出集；单一应用数据不得宣称通过跨应用验证。

## 14. 实施顺序

建议按依赖关系实施，避免同时改动所有模块：

1. **P0：协议与存储修正** — 固化 Snapshot/Scene/Label V3 schema、唯一 ID、Scene 最终实体导出和 V2 迁移策略。
2. **P1：采集边界回归** — 对白名单、窗口归属、Scene 切换和 fail-closed 做自动化/设备验收。
3. **P2：Snapshot 标注** — 当前页面标记必须锚定 Snapshot。
4. **P3：Segment 标注** — 支持广告时间段开始/结束和边界校验。
5. **P4：Node 标注** — 支持节点选择、索引锚定和标签修订。
6. **P5：Dataset Builder 与质量报告** — 只有通过校验的数据才进入训练流水线。
7. **P6：扩大采集覆盖** — 增加不同应用和不同广告形态的数据，再评估模型训练条件。

每个阶段完成后先验收协议与数据，不以“UI 可点击”或“文件能导出”作为完成标准。

## 15. 与其他文档的关系

- `docs/collector-v2-spec.md`：历史 V2 规范；V3 冲突项以本文为准。
- `docs/ai-dataset-and-training.md`：训练数据映射和拆分原则；标注粒度及标签语义以本文为准。
- `docs/ai-model-architecture.md`：模型结构和推理边界；本文只定义采集与标注输入协议。


## 16. V3.1 通用采集调度协议

### 16.1 设计目标

采集必须在不了解目标应用业务规律的情况下正常工作。应用是否存在视频、广告定时出现机制或特定页面结构，不得成为采集功能成立的前提。

采集调度采用“持续监测、按需保存”：
- 监测：在采集条件有效时，按调度策略读取当前窗口和节点树，判断是否有值得进一步处理的变化。
- 保存：只有满足快照保存条件时，才生成并持久化 Snapshot。
- 监测频率与快照保存频率是两个独立参数，不得将每次 Accessibility 事件都直接转换为 Snapshot。
- 内容识别失败、内容类型未知或策略插件不可用，不得阻止通用 Snapshot 采集。

### 16.2 采集触发来源

统一处理两类触发：
1. Accessibility 事件：窗口状态、窗口内容、滚动、窗口集合等事件。事件仅作为“可能发生变化”的提示，不直接代表页面变化或内容切换。
2. 定时检测：用于弥补事件缺失或不完整。定时检测必须受前台应用、窗口归属、白名单和服务状态约束。

事件应进行合并与去抖，避免短时间内大量重复事件触发并发节点树遍历。所有采集任务经单一调度器串行化或受控限并发；同一窗口同一时刻最多存在一个有效采集任务。旧任务结果过期时丢弃，不得覆盖较新的窗口状态。

### 16.3 初始调度参数

以下仅为第一轮设备实验起点，不是跨设备、跨应用的固定承诺：
- 进入有效白名单应用：立即执行一次采集。
- 稳定页面的周期检查：初始尝试 3～5 秒。
- 收到有效内容变化事件：合并事件后尽快检查。
- 疑似内容切换或页面高变化阶段：临时缩短检查间隔。
- 长时间稳定：逐步延长检查间隔，但必须有最大间隔上限。
- 失去采集资格：立即取消后续检测并关闭 Scene。

实际参数应由设备实测决定，并在配置/质量报告中记录策略版本和参数版本。不得把“每秒一次”作为所有应用的永久默认值。

### 16.4 Snapshot 保存条件

满足以下任一条件时，可以保存新 Snapshot：
- 首次进入目标应用或新窗口状态需要建立基线；
- 节点树的稳定特征发生有意义变化；
- 页面/内容切换被确认或高度怀疑，需要保留变化前后的状态；
- 用户执行手动标注，要求采集当前状态；
- 明确配置的低频心跳快照到期，且该快照对还原状态有价值。

仅播放进度、时钟、倒计时、动画或其他高频易变字段变化时，默认不应持续生成快照。变化比较必须使用版本化的规范化特征，不能为了去重而修改原始节点树。

### 16.5 采集任务有效性

每次采集开始和完成时均应校验：
- AccessibilityService 仍处于有效状态；
- 当前前台包名仍在白名单；
- 窗口 ID 与窗口所属包名仍匹配；
- Scene 仍处于 open 状态；
- 采集任务的窗口/场景代次没有过期。

任何校验失败都应丢弃本次结果，不得将跨窗口、跨应用或过期节点树写入当前 Scene。

## 17. V3.1 内容会话与内容变化检测

### 17.1 ContentSession 的定位

ContentSession 是可选的派生关联实体，用于把同一 Scene 内可能属于同一内容单元的 Snapshot 组织在一起。它不是 Snapshot 的替代品，不是广告标签，也不是采集正确性的前提。

不同应用的内容单元可以是视频、剧集、商品详情、文章、帖子、信息流条目或 unknown。不得把 Video 作为通用核心实体。

### 17.2 ContentSession 生命周期

- Scene 创建后可以暂时没有 ContentSession。
- 当通用检测器获得足够证据时，创建 ContentSession 并关联后续 Snapshot。
- 内容切换被确认时，关闭旧 ContentSession，并创建新 ContentSession。
- 广告浮层、广告卡片、播放器控件、播放进度或局部刷新本身不得自动创建新 ContentSession。
- 内容身份不确定时，Snapshot 的 contentId 可以为空；采集和保存仍必须继续。
- ContentSession 不得跨 Scene 或跨包名。
- 内容关联可在离线阶段重新计算；修订应保留版本和来源，不能改写原始 Snapshot。

### 17.3 建议字段

ContentSession 文件建议使用独立 schema 版本，初始结构如下：

```json
{
  "schemaVersion": 1,
  "id": "content_uuid",
  "sceneId": "scene_uuid",
  "pkg": "com.example.target",
  "contentType": "video",
  "fingerprint": "versioned_fingerprint",
  "identityConfidence": 0.0,
  "startSeq": 10,
  "endSeq": null,
  "status": "active",
  "detectionSource": "generic",
  "detectorVersion": "content-detector-v1"
}
```

字段约束：
- contentType 只描述内容形态，可用值包括 video、drama_episode、product、article、feed_item、unknown；枚举允许后续扩展。
- fingerprint 必须带算法/特征版本，不能只存一个无法解释的散列值。
- identityConfidence 是内容身份判断的内部置信度，不是广告概率，也不能直接作为自动操作许可。
- detectionSource 记录 generic 或具体策略标识；不得将包名硬编码规则伪装成通用判断。
- startSeq/endSeq 使用所属 Scene 的 Snapshot 序号；endSeq 为空表示当前仍开放。
- 同一 Snapshot 最多关联一个当前有效的主 ContentSession；无法确定时不关联。

### 17.4 内容身份特征

通用检测器可以组合使用：
- 稳定文本：标题、剧集名称、商品名称、文章标题、作者等；
- 稳定节点属性：resource-id、class、节点层级和容器结构；
- 内容布局：主要内容区域、关键节点位置和容器结构；
- 变化过程：页面跳转、滚动、核心文本变化、内容容器替换等。

应降低或排除播放进度、时钟、倒计时、动画状态、播放器按钮状态和临时覆盖层等易变特征的权重。特征提取必须遵守隐私脱敏规则，不应为了构造指纹而额外保存敏感原文。

Accessibility 节点树不保证提供真实视频 ID 或稳定业务 ID。若证据不足，必须返回 uncertain，不得声称已准确识别内容身份。

### 17.5 内容变化结果

检测器输出：
- same：当前内容与现有 ContentSession 高度一致；
- changed：有足够证据确认内容身份已切换；
- uncertain：证据不足或相互冲突。

单次节点树变化、布局变化或出现广告内容不应单独构成 changed。检测器应综合稳定身份特征与连续变化证据，并允许策略返回 uncertain。

### 17.6 广告与内容身份分离

广告出现、消失或覆盖内容属于页面状态变化，不等于内容身份变化。一个 ContentSession 可以包含广告前、广告中和广告后的多个 Snapshot。内容切换也不意味着新页面一定是广告。

ContentSession 不能自动产生 ad/not_ad 标签，不能代替人工标注，也不能被用于推断所有关联 Snapshot 的广告状态。

## 18. V3.1 可插拔采集策略

### 18.1 策略职责

策略只能向通用调度器提供建议，例如：
- 建议下一次检查间隔；
- 提供内容变化的辅助证据；
- 标记当前状态为疑似高变化阶段；
- 提供适用于某类页面的规范化特征提取建议。

策略不得：
- 绕过白名单、窗口归属和隐私校验；
- 自行写入 Snapshot 或人工 Label；
- 直接判定广告并写入 ad/not_ad；
- 阻止通用采集机制运行；
- 使采集器必须依赖某个包名才能工作。

### 18.2 默认策略优先

第一版只要求实现 DefaultStrategy。默认策略必须能够在没有任何应用专属配置的情况下完成监测、变化比较和 Snapshot 保存。

后续可按真实数据增加 VideoFeedStrategy、DramaStrategy、ECommerceStrategy 等。应用策略是可选优化，不是采集主流程的依赖。

### 18.3 建议接口边界

接口可以按项目实际 Kotlin 架构调整，但职责应保持单向：

```kotlin
interface CollectionStrategy {
    fun suggestNextInterval(context: CollectionContext): Long?

    fun assessContentChange(
        previous: SnapshotSummary?,
        current: SnapshotSummary
    ): ContentChangeAssessment
}
```

策略返回建议和证据；CollectionEngine 仍负责最终调度、资格校验、采集执行和持久化。策略异常或超时应回退到 DefaultStrategy，不能导致采集停止或绕过安全边界。

## 19. V3.1 手动即时标注流程

### 19.1 当前页面标注

悬浮窗的“标记广告”操作必须锚定一个与用户点击时刻尽可能接近、且成功保存的 Snapshot。建议流程：
1. 接收用户标注动作，记录点击时间和当前窗口/Scene 代次。
2. 立即发起一次手动 Snapshot 采集，而不是无条件引用几秒前的最近快照。
3. 采集前后校验白名单、前台包名、窗口归属和 Scene 状态。
4. 成功持久化 Snapshot 后，再追加 Label，targetType=snapshot、targetId=该 Snapshot ID、source=manual。
5. Snapshot 或 Label 任一写入失败时，报告失败并保证可恢复；不得显示标注成功。
6. 若采集期间窗口切换、Scene 关闭或任务过期，丢弃结果并提示用户重试。

手动采集不得绕过通用采集资格校验。若当前节点树读取失败，不得把旧 Snapshot 冒充成当前页面。

### 19.2 广告与非广告标记

页面级第一阶段支持 ad、not_ad、uncertain 三种明确结果：
- ad：人工确认当前 Snapshot 是广告页面；
- not_ad：人工确认当前 Snapshot 不是广告页面；
- uncertain：用户无法判断，不参与页面二分类训练。

未点击标注按钮的 Snapshot 保持 unknown/无 Label。不得把“用户没有标记广告”推断为 not_ad。

悬浮窗可以将主要操作保持轻量；若不适合同时展示三个按钮，可将 not_ad 和 uncertain 放入次级操作，但交互必须明确显示标注范围和结果。

### 19.3 未来扩展

Segment 和 Node 标注继续遵循第 6 节定义。第一阶段不要求悬浮窗承担复杂节点选择或区间编辑；可在独立数据管理界面实现。页面标签不得自动复制为该 Snapshot 所有节点的标签。

## 20. V3.1 数据目录与 Dataset Builder 扩展

建议原始目录增加内容会话数据：

```text
dataset/
  raw/
    scenes/scenes.jsonl
    snapshots/snapshots.jsonl
    content-sessions/content-sessions.jsonl
  labels/
    labels.jsonl
  export/
    manifest.json
    quality-report.json
    training-data.jsonl
```

ContentSession 是可重建的派生数据。manifest 必须记录内容检测器版本、指纹算法版本和内容关联策略版本。若内容关联算法升级，应能重新生成 ContentSession 关联而不改写原始 Snapshot。

Dataset Builder 增加以下步骤：
1. 校验 ContentSession 的 Scene 引用、包名、序号边界和状态；
2. 校验 Snapshot 的 contentId（若存在）指向同一 Scene、同一包名的有效 ContentSession；
3. 检测 ContentSession 重叠、重复 ID、无效边界和孤立引用；
4. 对无法确定内容身份的 Snapshot 保留空 contentId，不得隔离或丢弃仅因内容识别不确定而产生的有效 Snapshot；
5. 将 ContentSession、指纹版本和关联置信度作为分组/审计元数据，而不是广告训练标签；
6. 按 Scene、连续采集会话以及可识别的同一内容/广告素材进行分组，避免近重复样本跨训练、验证和测试集合。

同一 ContentSession 内的 Snapshot 默认不得跨数据集合。若同一内容素材被多个 Scene 重复采集，数据集构建器应尽可能识别并按素材分组；无法可靠识别时，应在质量报告中说明该限制，不得声称已完全消除素材泄漏。

## 21. V3.1 性能、功耗与可观测性

采集器必须记录聚合性能指标，默认不记录不必要的用户内容：
- 每次节点树读取耗时及分位数；
- 每分钟检查次数、成功次数和失败次数；
- 每分钟 Snapshot 保存数量；
- 节点数量的均值、分位数和峰值；
- 事件合并/去抖次数；
- 采集任务并发冲突、过期结果丢弃次数；
- CPU 时间或可获得的采集工作量指标；
- 定时唤醒次数；
- 数据写入失败和恢复次数。

性能日志应按时间窗口聚合，避免自身产生大量日志。不得将无法由 Android 平台可靠取得的电量/CPU 数据伪装成精确值；设备功耗应通过可重复的真实设备对照实验评估。

优化要求：
- 单一调度器管理采集任务，避免每个事件创建线程或定时器；
- 对高频 Accessibility 事件合并与去抖；
- 避免在未变化时反复做完整、昂贵的特征计算；
- 节点树遍历完成后及时释放 AccessibilityNodeInfo 等节点引用；
- 长时间稳定时降低检查频率，并设置合理上限；
- 离开白名单应用或失去窗口资格后停止周期任务；
- 不以无限提高后台轮询频率弥补事件监听缺陷。

## 22. V3.1 验收标准与实施顺序补充

### 22.1 通用采集与调度验收

1. 不配置任何应用专属策略时，白名单应用仍可完成自动采集。
2. Accessibility 事件突发时，不产生无界并发采集任务。
3. 定时检查和事件检查共用调度器，过期结果不会覆盖新状态。
4. 稳定页面不会因每次时钟、进度或动画变化而持续保存重复 Snapshot。
5. 内容检测器失败、超时或返回 uncertain 时，通用采集仍继续。
6. 失去白名单或窗口资格时，周期检测被取消，当前 Scene 按规则关闭。

### 22.2 ContentSession 验收

1. ContentSession 不跨 Scene 或包名。
2. 无法识别内容身份时允许 contentId 为空。
3. 广告覆盖层出现或消失不会仅凭这一变化创建新 ContentSession。
4. 播放进度等动态字段不会单独导致内容切换。
5. 内容检测器输出 same/changed/uncertain，并记录版本。
6. ContentSession 不产生或传播广告标签。

### 22.3 手动标注验收

1. 点击标注后优先即时采集当前 Snapshot。
2. Label 只在 Snapshot 成功保存后引用其 ID。
3. 采集过程中窗口或 Scene 过期时拒绝写入。
4. ad、not_ad、uncertain 语义明确；无标注仍为 unknown。
5. 标注失败必须向用户反馈，不能显示虚假的成功状态。

### 22.4 性能验收

1. 统计检查次数、Snapshot 数、读取耗时、失败率和任务过期数。
2. 在相同设备、相同应用和相同使用时长下，对比采集开启/关闭时的功耗。
3. 分别测试稳定页面、快速滚动、视频播放、频繁页面切换和长时间运行。
4. 采集频率参数必须来自测试结果，不以未经测量的固定值作为最终配置。

### 22.5 更新后的实施顺序

1. P0：固化 Snapshot/Scene/Label 协议和存储语义。
2. P1：完成通用采集资格校验、事件合并、单一调度器和周期检查。
3. P2：完成 Snapshot 变化比较、重复检测和基础性能指标。
4. P3：完成通用 ContentSession 与 same/changed/uncertain 检测；内容识别不确定不得阻断采集。
5. P4：完成手动即时采集及 Snapshot 页面标签关联。
6. P5：完成 Dataset Builder、脱敏、质量报告和按 Scene/内容素材分组。
7. P6：在真实设备上完成稳定性与功耗实验。
8. P7：依据实际数据增加应用专属策略和更高级的 Segment/Node 标注。

上述顺序允许在 P3 内容识别尚不完善时继续推进 P4/P5；ContentSession 不是页面级数据集生产的阻塞依赖。
