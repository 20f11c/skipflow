# AI 数据集与训练方案

> 状态：第一版设计方案（待数据积累、实现和实验验证）。文中的模型配置是实验起点，不是已验证的最优参数。
> 采集与标注协议：标签语义及原始数据规则沿用 [采集器 V3 规范](collector-v3-spec.md)，运行时调度、变化检测、Snapshot 保存策略和 Metrics 以 [采集器 V4 规范](collector-v4-spec.md) 为准。本文保留数据集构建和训练方案；协议冲突时按上述版本职责分别解释。

## 1. 目标与原则

目标是利用 Accessibility 节点树识别广告页面，并定位与广告相关的节点，供后续独立决策引擎参考。

核心原则：
- 输入仅为无障碍节点结构化数据，不使用截图或 OCR。
- 采集、人工标注、数据集构建、训练、评估、模型部署分层。
- 页面标签和节点标签是不同监督信号，不相互替代。
- 未标注不等于负样本。
- 数据划分必须避免同一 Scene 的相邻快照泄漏到训练集和测试集。
- 数据规模不足时先做基线，不因追求复杂模型而跳过验证。

## 2. 数据实体与文件组织

核心实体：
- Snapshot：一次节点树采集，是原始页面状态的事实记录。
- Scene：同一目标应用中的连续采集过程。
- ContentSession：Scene 内可选的派生内容分组，可代表视频、剧集、商品、文章、帖子或 unknown；不代表广告状态。
- Label：对页面、节点或时间片段的人工标注。
- Dataset Sample：由构建器生成的训练样本。

建议目录：

```text
dataset/
  manifest.json
  raw/
    snapshots/snapshots.jsonl
    scenes/scenes.jsonl
    content-sessions/content-sessions.jsonl
  labels/
    labels.jsonl
  export/
    exported_manifest.json

ml/
  dataset/
    processed/
    train.jsonl
    validation.jsonl
    test.jsonl
  features/
  training/
  evaluation/
  models/
  export/
```

每个 JSONL 文件一行一个对象。实体各自具有 `schemaVersion`。ID 建议使用 UUID v7；所有导出数据需保留来源 ID，便于追溯。

## 3. Label 协议

Label 与 Snapshot 分离，标签拥有自己的 ID，并通过目标类型和目标 ID 关联。

### 3.1 页面标签

页面标签：
- `ad)：广告页面。
- `not_ad)：非广告页面。
- `uncertain)：人工无法确定，不参与二分类监督损失。

### 3.2 节点标签

节点标签：
- `ad_related)：与广告内容或广告行为相关。
- `not_ad_related)：明确与广告无关。
- `unknown)：未标注或无法判断，不参与节点监督损失。

“广告相关”不是“可点击”：
- 广告标题可能相关但不可点击；
- 广告按钮可能相关且可点击；
- 评论、点赞、返回等控件可能可点击但不属于广告相关节点。

第一版只监督广告相关性，不训练操作目标分类。

### 3.3 Label 示例

页面级：

```json
{
  "schemaVersion": 1,
  "id": "label_uuid",
  "targetType": "snapshot",
  "targetId": "snapshot_uuid",
  "label": "ad",
  "source": "manual",
  "at": 1797121316007,
  "supersedesLabelId": null
}
```

节点级：

```json
{
  "schemaVersion": 1,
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

时间片段级：

```json
{
  "schemaVersion": 1,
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

segment 的起止序号为闭区间。若同时支持 scene 整体标注，使用 `targetType: "scene"` 和 `targetId`。页面标签与节点标签必须独立保存，不要把页面 ad 标签复制给该页面的全部节点。

### 3.4 标签引用与修订

- 节点标签通过 `snapshotId + nodeIndex` 定位。
- `nodeIndex` 必须指向该快照的 `nodes[i]`。
- 已被标签引用的快照节点数组不得重新排序。
- 如需修正快照，创建新快照版本并保留旧 ID 到新 ID/节点索引的映射。
- 标签修订创建新 Label，通过 `supersedesLabelId` 指向被替代标签；不覆盖历史记录。
- 对页面级 not_ad，不得自动把所有节点标成 not_ad_related，除非人工明确逐节点确认。

## 4. Dataset Builder

Dataset Builder 将 Snapshot、Scene、可选 ContentSession、Label 转换为训练样本，职责包括：
1. 校验 schemaVersion 和引用关系；
2. 按 sceneId 聚合快照；
3. 校验 ContentSession 的 Scene 引用、包名、序号边界及 Snapshot contentId 关联；
4. 将 segment 标签展开到对应序号范围；
5. 将标签映射到训练目标；
6. 脱敏并记录脱敏策略版本；
7. 去重或标记高度相似的连续快照；
8. 按 Scene、连续采集会话及可识别的同一内容/广告素材分组拆分数据；
9. 输出数据集 manifest 和统计报告。

建议样本结构：

```json
{
  "sampleId": "sample_uuid",
  "sceneId": "scene_uuid",
  "pkg": "com.ss.android.ugc.aweme",
  "snapshotIds": ["snapshot_uuid"],
  "labelSource": "manual",
  "pageTarget": 1,
  "nodeTargets": [ -1, 1, 0 ],
  "nodeMask": [ 0, 1, 1 ],
  "features": {
    "nodes": [],
    "relations": []
  }
}
```

映射：
- `pageTarget`：1=ad，0=not_ad；uncertain 样本不进入页面二分类损失。
- `nodeTargets`：1=ad_related，0=not_ad_related，-1=unknown。
- `nodeMask`：1=参与节点损失，0=忽略。
- 节点标签数组长度必须与对应快照节点数量一致。
- 不能把 unknown 编码成负类。

对于未标注快照，可以保留为待标注数据或无监督分析数据，但不能进入有监督负样本集合。

## 5. 数据拆分与防泄漏

禁止对快照逐条随机拆分。相邻快照往往来自同一页面或同一广告素材，随机拆分会造成严重数据泄漏。

最低要求：
- 以 Scene 为分组单位拆分 train/validation/test；
- 同一 Scene 的所有快照只出现在一个集合；
- 如多个 Scene 来自同一连续采集会话，应进一步按会话分组；
- 对重复广告素材、相同活动或高度相似内容，增加按素材/活动分组的泛化测试；
- 评估通用模型时，必须设置未参与训练的应用作为跨应用留出集。

数据量不足时不强行固定比例。优先确保测试集独立且具有代表性，并在 manifest 中记录实际分组策略、随机种子、标签分布和数据版本。

## 6. 数据质量与隐私

当前已知的早期样本统计为两个节点 JSONL 文件合计 56 条快照记录，其中一个文件 43 条（含 25 条抖音样本），另一个文件 13 条；标签文件只有 1 条。此统计来自此前对样本的检查，后续应重新扫描仓库数据确认是否变化。

56 条快照不等于 56 个独立训练样本：连续快照可能高度重复，且当前标签量远不足以训练可信模型。商品页、个人主页或评论区域可能包含姓名、手机号、地址、账号等个人信息，必须脱敏。

要求：
- 原始数据默认本地保存；
- 上传/导出须由用户明确授权；
- 脱敏处理可复现，并记录策略版本；
- 训练集不得含不必要的个人信息；
- 未标注数据不能自动视为 not_ad；
- 数据集报告应统计重复率、缺失字段、无效节点关系、标签覆盖率和类别分布。

## 7. 训练阶段规划

### 阶段 0：数据基线

先完成协议校验、脱敏、人工标注流程、Dataset Builder 和数据质量报告。标注指南应提供正负例边界、混合页面处理方式和 uncertain 使用条件。

### 阶段 1：简单基线

先使用可解释、低成本模型建立 baseline：
- LightGBM：基于页面聚合特征、节点文本统计、节点类别、布局与交互状态；
- MLP：基于节点特征及简单结构聚合。

基线用于回答“当前数据是否包含可泛化信号”，不应直接用于自动操作。

### 阶段 2：图结构模型

在数据量和标注质量达到要求后验证 Tree-GNN / GraphSAGE：
- 节点编码器提取文本、类别、结构和状态特征；
- 图消息传递利用父子和同级关系；
- 图池化形成页面表示；
- 共享主干同时训练页面级与节点级任务。

### 阶段 3：时序模型

只有在连续 Scene 数据充足且静态模型的错误确实需要时序信息解决时，再考虑 GRU 等时序模块。需要显式处理时间间隔、重复快照、缺失事件和 Scene 边界。

## 8. 训练目标

页面级二分类使用 BCE：

`L_page = BCE(y_page, yhat_page)`

节点级二分类使用 mask：

`L_node = sum(mask_i * BCE(y_i, yhat_i)) / max(1, sum(mask_i))`

总损失：

`L = L_page + lambda * L_node`

初始实验可取 `lambda = 0.5`，之后依据验证集调整。uncertain 页面和 unknown 节点不参与对应损失。

类别不平衡先观察数据分布，再尝试 class weights；必要时再比较 Focal Loss。第一版不引入复杂的一致性约束损失，避免在标签稀缺时引入难以验证的假设。

## 9. 评估要求

至少报告：
- 页面级 Precision、Recall、F1、PR-AUC；
- 节点级 Precision、Recall、F1、PR-AUC；
- 不同应用上的分组表现；
- 未见应用留出集表现；
- 按 Scene/素材分组后的泛化表现；
- 置信度校准指标和可靠性图；
- 推理延迟、内存、模型大小和设备功耗。

不能只报告总体 Accuracy。阈值应根据误跳过和漏检的业务代价选择。模型概率需在独立验证数据上校准，不能直接把 sigmoid/softmax 输出当作可信置信度。

## 10. 当前完成状态

已完成：第一版协议与方案设计。

待实施：标注工具/指南、Dataset Builder、脱敏流水线、数据质量检查、训练代码、评估脚本、模型导出和设备端验证。

待验证：所需样本量、基线效果、GNN 是否优于简单模型、跨应用泛化能力、置信度校准与部署性能。


## 12. 采集器 V3 协议引用

采集器 V3 已明确 Snapshot、Scene、Segment、Node 的职责与标签语义。Dataset Builder 必须遵守 V3 的持久化规则、标签映射、引用校验和质量报告要求。特别注意：Scene 级“曾出现广告”信息不得扩展为该 Scene 全部 Snapshot 的页面广告标签；未标注数据不得当作负样本。最新测试数据审计结论见 [采集器 V3 规范第 11 节](collector-v3-spec.md#11-对当前采集数据的审计结论)。


## 13. 采集调度与内容会话补充

采集调度与内容身份识别以 [采集器 V3 规范第 16～18 节](collector-v3-spec.md#16-v31-通用采集调度协议) 为准。

关键约束：
- 通用采集不得依赖视频识别或应用专属广告时间规律。
- 采用持续监测、按需保存；检查频率与 Snapshot 保存频率分离。
- Accessibility 事件只是变化提示，必须与定时检测配合，并经统一调度器合并、去抖和控制并发。
- ContentSession 是可选的派生分组信息，不是 Snapshot 的替代品，也不是广告标签。
- 内容身份不确定时 contentId 可以为空；不得因此丢弃有效 Snapshot。
- 广告浮层出现/消失不等于新内容；内容切换也不意味着广告。
- 应用专属策略只优化采集调度和内容变化证据，不得绕过白名单或直接写入人工标签。

## 14. 手动标注与训练数据入口补充

页面级人工标注应遵循 [采集器 V3 规范第 19 节](collector-v3-spec.md#19-v31-手动即时标注流程)：
- 用户标记当前页面时，优先立即采集一条 Snapshot。
- 只有 Snapshot 成功保存后，才追加引用其 Snapshot ID 的 Label。
- ad、not_ad、uncertain 是明确的人工标签；未操作的记录仍为 unknown，不得推断为 not_ad。
- 标注采集期间若窗口、白名单或 Scene 状态失效，应拒绝写入并提示用户。
- 第一阶段优先完成页面级标注；Segment 和 Node 标注后续独立实现。

ContentSession、内容指纹和内容检测置信度只能作为数据分组、审计和防泄漏辅助信息，不得映射为 pageTarget 或 nodeTargets。

## 15. 内容素材分组与防泄漏补充

除 Scene/采集会话分组外，Dataset Builder 应尽可能识别同一内容素材或重复广告素材在不同 Scene 中的重复采集，并将可确认的同素材样本放入同一数据集合。内容身份检测不可靠时，不得伪称已完全消除素材泄漏；应在质量报告中披露识别覆盖率和限制。

ContentSession 关联本身是派生数据，manifest 应记录内容检测器版本、指纹算法版本和关联策略版本。升级算法时允许重新生成关联，但不得修改原始 Snapshot 或人工 Label。


## 18. 采集器 V4 运行时协议补充

运行时调度、变化检测、Snapshot 保存策略和 Metrics 以 [采集器 V4 规范](collector-v4-spec.md) 为准。Dataset Builder 应额外遵守：

- 区分“检查次数”“Snapshot 候选数”和“实际保存数”，不能将每次检查视为训练样本。
- 自动与手动 Snapshot 保存数量分别统计，并保证总数可核对。
- 将 `changeFlags`、`captureReason`、`signatureVersion` 和 `snapshotPolicyVersion` 作为审计元数据，不得映射为广告标签。
- 对 V3.1 与 V4 数据统一规范化，但不能为旧数据推测补造变化签名、采集原因或 Metrics 字段。
- 保留原始 Snapshot；完全/近重复检测输出映射和质量报告，不静默删除原始记录。
- 分析自适应采集和运行时抑制造成的采样偏差，尤其关注短暂广告状态是否可能被漏采。
- 变化检测结果、ContentSession 和运行频率都不是人工监督标签；未标注仍然不是负样本。

V4 实施与设备验证完成前，本文的模型训练规划仍属于待验证方案，不应把 V4 设计能力描述为已经上线。
