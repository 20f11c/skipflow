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
- `ad)：当前 Snapshot 所代表的页面状态是广告。
- `not_ad)：当前 Snapshot 所代表的页面状态不是广告。
- `uncertain)：无法可靠判断，不参与页面二分类损失。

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
- `startSeq <= endSeq)，且两个边界都必须存在于该 Scene。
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
- `ad_related)：节点与广告内容或广告行为相关。
- `not_ad_related)：已确认与广告无关。
- `unknown)：未标注或无法判断，不参与节点损失。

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
- Node 标签映射为 `nodeTargets`：`ad_related=1`、`not_ad_related=0)、`unknown=-1`；`nodeMask` 仅对明确标注的节点置 1。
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
