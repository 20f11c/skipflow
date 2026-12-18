# AI 数据集与训练方案（现行版）

> 状态：**训练文档重构版**。依据本轮采集器改动与真实采集结果更新；模型部分仍是实验方案，不代表已训练、已部署或已验证。
>
> 相关文档：采集协议与标签语义看 [Collector V4 规范](collector-v4-spec.md) 和 [Collector V3 规范](collector-v3-spec.md)；全链路工程约束看 [AI 全流程技术规范](ai-pipeline-spec.md)；模型与 Android 推理边界看 [AI 模型架构规范](ai-model-architecture.md)。

## 1. 目标、边界与当前结论

目标是用 Android Accessibility 节点树判断页面是否为广告，并在有可靠标注时定位广告相关节点，为后续独立决策引擎提供预测信号。

边界：

- **只用结构化节点数据**：文本、contentDescription、类名、资源 ID、可见性、控件状态、层级和坐标；不用截图、OCR、像素或音视频内容。
- **采集器只采集和生成规则/人工标签**，不训练、不推理、不执行动作。
- **模型与动作分离**：模型只输出预测；是否上滑/点击由独立 Decision Engine 判断。
- **原始数据不可变**：数据集构建只追加导出和隔离记录，不修改原始 JSONL。
- **未标注快照不是 not_ad**：训练样本的 `pageMask=0`，不得当作负类。
- **数据可能严重不足**：截至 2026-12-18，数据量只够做流程验收与基线探索，不足以证明模型泛化。

当前实现状态与待办：

| 项 | 状态 |
|---|---|
| 采集器 V4 运行时（调度、变化检测、保存策略、Metrics） | 已实现并设备运行 |
| 共享规则自动判广告 | 已实现，写 `source=rule` |
| 悬浮窗手动「广告 / 非广告」 | 已实现 |
| 手动广告/非广告时间线回填同文本自动快照 | 已实现 |
| 人工结论覆盖规则标签 | 已实现（manual > manual_timeline > rule） |
| Dataset Builder 校验、脱敏、映射、分组、导出 | 代码已完成，尚缺训练实验验收 |
| 训练、校准、模型注册、ONNX/Android 推理 | 尚未实现或尚未验证 |
| 节点级可靠标注和大规模数据 | 尚未具备 |

## 2. 数据实体与文件

| 实体 | 说明 |
|---|---|
| Snapshot | 一次节点树采集，原始页面状态事实；有 id、sceneId、seq、ts、pkg、changeFlags 等 |
| Scene | 同一目标 App 的连续采集过程，不跨包名；不代表广告状态 |
| ContentSession | Scene 内的可选内容分组（视频/剧集/商品等），不是广告标签 |
| Label | 绑定 Snapshot、Scene 片段或节点的判断；追加式写入 |
| Dataset Sample | Dataset Builder 生成的一条训练样本 |

采集器数据在手机的 `Download/DSH-Go/capture/`，按天一个文件：

```text
snapshots-YYYY-MM-DD.jsonl            # 一行一个 Snapshot，原始节点树完整保留
scenes-v3-YYYY-MM-DD.jsonl            # 每个 Scene 一条最终实体
labels-v3-YYYY-MM-DD.jsonl            # 追加式 Label V3
content-sessions-YYYY-MM-DD.jsonl     # 可选派生内容会话
metrics-YYYY-MM-DD.jsonl              # 按分钟聚合的 V4 运行指标
```

采集器版本 1.3.4 的 Snapshot 使用 `schemaVersion=3`、`collectorProtocolVersion=4`，包含：
`collectorVersion`、`captureReason`、`changeFlags`、`baselineSnapshotId`、`signatureVersion`、`snapshotPolicyVersion` 以及完整 `nodes/roots`。节点字段为 `i/p/d/cls/id/t/cd/b/c/s/dis/editable/v/f/sel/chk/checked/focus`；`b=[left,top,right,bottom]`。

## 3. 采集事实与训练使用边界

### 3.1 采集器当前行为（以 1.3.4 为准）

- 自动采集只在**可见节点**发生变化时保存；当前签名 `signature-v4-layered`。
- 比较时忽略：节点坐标（`b`）、离屏/预加载节点（`v=false`）、音源展示节点（文案为「音乐，…，按钮」或「音乐,…，按钮」）。因此音源换歌、坐标抖动、离屏预加载变化**不会触发新快照**。
- 普通动态字段（如播放进度、计数）单独变化也不触发保存；结构或语义变化仍保存。
- 原始 Snapshot 不改写，仍保留所有节点和坐标；以上只是**是否保存的判定**和**规范化签名**的差异。
- 规则判断复用主 App 的 `core/rules` 和 `app/src/main/assets/rules`：命中规则写 `source=rule / ad`；未命中不写标签。
- 手动「广告」或「非广告」会立即保存一条 `source=manual` 的 Snapshot 和 Label，并在前后时间窗内（默认 5 分钟，可配置；0 关闭）对同 Scene、同可见文本的自动快照追加相同结论的 `source=manual_timeline` Label。
- 手动结论优先于时间线回填，时间线回填优先于规则；同一 Snapshot 的当前有效标签按此顺序解析。规则不会覆盖人工的 `not_ad`。
- 没有 80MB 强制停止采集；此前代码的 80MB 只用于界面上限提示，不应被当成训练数据的硬约束。
- 不读取图片内容、不截图；只读取控件文本/描述/状态/资源 ID/坐标。

这些变化意味着：**快照数量低不代表页面没有变化**，而是无训练价值的坐标/音源/离屏抖动被抑制；数据构建和训练文档不应把被抑制的变化当成错误，也不应把音源文案作为广告判据。

### 3.2 数据规模与质量现状

2026-12-18 真实采集数据（未去重）：

- 582 条 Snapshot，9 个 Scene，2 个应用：抖音 375 条、红果 207 条；
- 约 403,205 个节点，平均每 Snap 693 个节点；
- 采集版本 1.3.3；SIG `signature-v4-layered`，策略 `snapshot-policy-v3`；
- `captureReason`：基线 9、结构变化 553、语义变化 13、手动 7；
- 125 条 Label：人工 7 条、规则 46 条、时间线回填 72 条，全部是 `ad`；
- 当前有效人工负向标注（`not_ad`）为 0，节点级标注为 0；
- 扫描原始节点文本未发现手机号、邮箱、身份证等模式，但仍有公开视频作者名、评论与商家文案，上传前仍应按隐私政策处理。

结论：数据只能用于流程验收和初步特征探索。只有 7 条人工广告标签、没有人工非广告和节点标签，不能拿来声称模型效果或完成训练目标。

## 4. Label 协议与有效标签

### 4.1 页面级标签

- `ad`：页面为广告；
- `not_ad`：明确不是广告；
- `uncertain`：无法确定，不参与二分类损失。
- 未标记快照是 unknown/unlabeled，**不能当作 not_ad 负类**。

### 4.2 标签来源与优先级

标注来源（`source`）：

1. `manual`：用户点悬浮窗「广告」「非广告」，最高优先级；
2. `manual_timeline`：由手动结论按同 Scene、同可见文本、前后时间窗继承到自动快照；优先级其次；
3. `rule`：共享规则自动命中；优先级最低。

同一 Snapshot 的读取规则：先比来源优先级，同来源取较新 `at`（再按 id 稳定排序）。
Dataset Builder 的 `_label_source_priority` 与运行时 `Labels.sourcePriority` 保持一致：manual=3、manual_timeline=2、rule/其他=1。规则标签不会覆盖人工 `not_ad`；时间线回填也不会覆盖已有人工标签。

### 4.3 节点级与片段级标签

- Node Label：`ad_related` / `not_ad_related` / `unknown`，绑定 snapshotId + nodeIndex；页面标签不得复制给全部节点。
- Segment Label：绑定 sceneId + 闭区间 startSeq/endSeq，不默认用于页面训练。
- Scene 级备注只表示会话元信息（例如“该 Scene 曾出现广告”），不得扩展为 Scene 内每张 Snapshot 的标签。
- 标签追加写入，修订用 `supersedesLabelId` 保留历史；冲突不静默覆盖，Dataset Builder 会隔离或按来源优先级处理低优先级规则标签。

## 5. Dataset Builder

当前脚本：`ml/dataset_builder.py`（Python 3 标准库，未在本轮训练前作为已验证交付；运行 `--help` 可查看参数）。

输入：原始采集目录或 `ml/migrate_v2.py` 生成的标准目录。输出：

- 校验与规范化记录；
- 原始记录的文件、行号、哈希；
- 隔离与冲突报告；
- 脱敏后的 `features`；
- 按 Scene/内容分组的 train/validation/test 划分；
- manifest、质量报告、重复映射和 source map。

样本字段（当前 builder 约定，训练前以实际导出的 featureVersion 为准）：

```json
{
  "sampleId": "sample-<hash>",
  "sceneId": "...",
  "pkg": "...",
  "snapshotId": "...",
  "pageTarget": 1,
  "pageMask": 1,
  "pageLabel": "ad",
  "nodeTargets": [-1, -1],
  "nodeMask": [0, 0],
  "features": {"nodes": [], "relations": []},
  "labelIds": ["..."],
  "audit": {"captureReason": "semantic_change", "changeFlags": ["SEMANTIC"]},
  "split": "train",
  "duplicateOf": null,
  "hasSupervision": true
}
```

映射：

- `pageTarget`: 1=ad, 0=not_ad, -1=unlabeled/uncertain/conflict；
- `pageMask`: 1 才参与页面监督；未标注和 uncertain 一律 mask=0，**不是负类**；
- `nodeTargets`: 1=ad_related, 0=not_ad_related, -1=unknown；`nodeMask` 只对明确节点标签置 1；
- `changeFlags`、`captureReason`、`signatureVersion`、`snapshotPolicyVersion` 只作审计/分组，**不得映射成广告标签**。

注意：`ml/dataset_builder.py` 当前在工作区存在但尚未提交（`ml/` 整体未入库）；上文描述的校验/标签优先级已在脚本中实现，提交前需纳入版本管理并补测试。

## 6. 数据拆分、重复与防泄漏

- 禁止按 Snapshot 随机拆分；相邻 Snapshot 往往属于同一页面或广告素材。
- 最低分组单位是 Scene；同一 Scene 的全部快照只进 train、validation、test 之一。
- 进一步按连续采集会话、ContentSession、可识别素材/活动分组。
- 跨应用评估必须留出未参与训练的应用；当前只有两款应用，不能用“已跨应用”表述泛化能力。
- 去重/近重复在 Dataset Builder 中分析并保留映射，不静默删除原始记录；`duplicateOf` 保留在样本中，是否降采样是训练配置问题。
- 运行时的扫描去重（可见节点、忽略坐标/音源/离屏）与离线近重复是两件事：前者控制采集量，后者控制训练集重复权重，不能互相替代。

## 7. 特征与模型输入（待实验）

只使用结构化节点数据。候选特征：

- 文本：`t`、`cd`，先脱敏/规范化，再字符或轻量子词编码；
- 节点类别：className、resourceId（分段/类别，避免死记应用专属 ID）；
- 节点状态：visible、clickable、enabled、focusable、selected、checkable、checked、focused、scrollable；
- 结构：depth、父子关系、兄弟顺序、子节点数、root；
- 布局：坐标按屏幕宽高归一化，保留宽度/高度/位置/面积；训练特征可保留坐标，**但采集去重签名当前不使用坐标**；
- 页面统计：节点数、文本节点比例、可见节点比例、按钮比例等；
- 包名：仅作为辅助/消融对照，不能成为硬规则；
- 音源文本：**不作为广告判据，且不用于触发快照**；若实验使用须单独消融并确认是否只是噪声。

模型输出必须为张量/数组协议，不得把 JSON 字符串直接作为输入；tokenizer、类别映射、归一化、截断和 padding 都必须带 `featureVersion`，与 Android 推理共用同一预处理。

## 8. 训练、评估与验收

训练前必须先完成：

1. Dataset Builder 的提交与测试；
2. 补足人工 `not_ad` 和节点级标注；
3. 按应用/场景检查正负样本分布；
4. 固定数据集版本、seed、分组和特征版本。

建议实验顺序：

1. LightGBM 页面聚合 baseline；
2. MLP/节点统计 baseline；
3. Tree-GNN/GraphSAGE 结构模型；
4. 数据充足且静态模型确有需要时再考虑时序模型。

页面级指标至少包括 Precision、Recall、F1、PR-AUC、混淆矩阵、按应用/Scene/时间切片和跨应用留出；阈值必须在验证集确定，测试集只做最终报告。模型不确定、数据不足或过期结果必须 fail-closed，不能直接触发操作。

## 9. 当前未决与下一步

- 训练代码、模型结构、tokenizer、校准、ONNX 导出和 Android Runtime 尚未实现/验证；
- 当前数据不足以训练可靠模型，先补人工标注与数据版本，不把规则标签数量当作人工监督数量；
- 规则标签与人工标签必须分开统计；训练时人工 `manual` 是主要监督，`manual_timeline` 是从人工结论继承的弱监督，`rule` 是自动规则标签，是否纳入训练必须通过实验和消融决定；
- 采集器只写入原始事实和标签，不应把变化签名、ContentSession 或音源文本直接当作广告标签；
- 数据上传、脱敏和公开仓库访问须由用户明确授权并保留文件哈希与导入清单。
