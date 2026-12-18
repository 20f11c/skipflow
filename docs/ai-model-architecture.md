# AI 模型架构与 Android 推理规范

> 状态：第一版架构设计（待实现与实验验证）。本文描述目标结构和接口边界，不代表模型已训练、已部署或已达到可用精度。
> 数据与标签协议以 [AI 数据集与训练方案](ai-dataset-and-training.md) 和 [Collector V4 规范](collector-v4-spec.md) 为准；当前采集器去重只比较可见节点，忽略坐标/离屏/音源展示文字，但原始快照仍保留完整节点和坐标，训练特征是否使用坐标必须经消融验证。

## 1. 目标

从 Android Accessibility 节点树识别：
1. 页面是否为广告页面；
2. 哪些节点与广告内容/广告行为相关。

模型仅提供预测结果，不拥有无障碍操作权限。是否执行任何操作由独立决策引擎判断。

输入不包含截图、OCR 或图像特征，只使用经过脱敏的节点文本、控件类型、布局边界、层级关系和状态属性。

## 2. 总体数据流

```text
AccessibilityService
        |
        v
Snapshot Collector
        |
        v
Schema Validation + Privacy Filter
        |
        v
Feature Encoder
        |
        v
Shared Tree-GNN
       / \
      v   v
Page Head   Node Head
      \   /
       v v
Calibrated Predictions
        |
        v
Decision Engine
        |
        v
Action Controller
```

职责边界：
- Collector：采集节点和 Scene/Snapshot 元数据。
- Schema Validator：验证快照版本、节点索引、父子关系和包名白名单。
- Privacy Filter：按约定脱敏。
- Feature Encoder：将节点字段转换为模型输入张量。
- Inference：只输出预测值和来源快照标识。
- Decision Engine：结合阈值、页面状态、节点属性、时效性和策略决定是否执行。
- Action Controller：执行经过授权的操作，并再次验证目标节点仍然有效。

模型本身不得直接调用 AccessibilityNodeInfo.performAction，也不得绕过决策层。

## 3. 通用模型策略

采用一个跨应用共享的通用模型：
- 所有应用共用同一核心网络；
- 包名仅作为辅助特征，不作为广告识别的硬规则；
- 不为每个应用训练独立模型；
- 不采用共享主干加应用专属输出头。

必须设置未见过的应用作为留出测试集，验证模型是否真正学习到广告结构和语义，而不是记忆特定应用的包名、资源 ID 或固定布局。

## 4. 第一版静态多任务模型

### 4.1 Node Feature Encoder

将每个节点编码为统一维度向量。初始实验配置可尝试：
- 文本 embedding：64 维；
- 节点类型/ClassName/Resource ID 类别特征：16 维；
- 结构特征：32 维；
- 节点状态特征：16 维；
- 拼接或投影后形成约 128 维节点表示。

这些维度只是起始超参数，需要根据样本规模和设备性能验证，不是协议强制字段。

特征建议：
- 文本：轻量中文字符或子词 embedding；第一版不引入大型 BERT。
- 类别：ClassName、Resource ID 规范化编码，避免把应用特定 ID 当作唯一识别依据。
- 结构：节点深度、父子关系、兄弟位置、子节点数等。
- 布局：bounds 按屏幕宽高归一化，保留宽高、中心点、面积、相对位置。注意：采集器 V4 的**保存去重签名**不使用坐标，避免动画/控件复用造成重复快照；这不等于训练特征禁止使用坐标，坐标作为训练特征需单独消融并验证泛化。
- 状态：clickable、scrollable、disabled、visible、focusable、selected、checkable、checked、focused。
- 包名：作为辅助类别特征，避免模型仅凭包名判断广告。

对文本和资源标识进行脱敏与规范化；空值、未知类别和截断文本要有稳定编码规则，并纳入特征编码器版本。

### 4.2 Shared Tree-GNN

第一版验证双向父子消息传递，并可加入同级关系：
- 初始层数：2；
- 隐藏维度：128；
- 聚合：Mean + Max；
- 激活：ReLU；
- Dropout：0.2。

建议先实现简单、可复现的 Tree-GNN/GraphSAGE 变体，再通过消融实验验证同级边是否有收益。节点图必须严格使用采集协议中真实存在的关系，不得为了模型方便伪造父子关系。

### 4.3 Graph Pooling

将节点表示汇总为页面向量，可比较：
- Attention Pooling；
- Mean Pooling；
- Max Pooling。

可将三种结果拼接或投影得到页面表示。Attention 权重只能作为模型内部权重参考，不应解释为严格因果解释或可靠的人类可解释性证据。

### 4.4 双任务输出头

共享 Encoder/GNN 后接两个独立 Head：

**页面级 Head**
- 输入：页面图表示。
- 输出：广告页面概率。
- 逻辑目标：`page_ad_probability`。

**节点级 Head**
- 输入：每个节点的 GNN 表示。
- 输出：该节点属于广告相关节点的概率。
- 输出长度与输入节点数一致。
- 逻辑目标：`node_ad_related_probability[i]`。

节点级输出不是操作目标分类。是否 clickable、是否仍存在、是否适合执行动作由决策层独立判断。

## 5. 模型输入与输出契约

推理输入必须包含：
- `schemaVersion`；
- `snapshotId`；
- `pkg`；
- `w/h`；
- 按协议顺序排列的节点特征；
- 节点父子/图关系；
- Feature Encoder 版本。

推理输出建议：

```json
{
  "modelVersion": "0.1.0",
  "snapshotId": "snapshot_uuid",
  "pageAdProbability": 0.93,
  "nodePredictions": [
    {
      "nodeIndex": 12,
      "adRelatedProbability": 0.97
    }
  ],
  "inferenceAtElapsedMs": 123456999
}
```

输出必须携带原始 `snapshotId` 和 `nodeIndex`，不得返回或缓存可跨快照使用的 AccessibilityNodeInfo 对象。节点索引只在所属快照内有效。

## 6. 损失函数

页面级：

`L_page = BCE(y_page, yhat_page)`

节点级：

`L_node = sum(mask_i * BCE(y_i, yhat_i)) / max(1, sum(mask_i))`

总损失：

`L = L_page + lambda * L_node`

初始实验 `lambda = 0.5`，以验证集调参。页面 uncertain 和节点 unknown 不参与相应损失。类别不平衡先评估分布，再比较 class weights；Focal Loss 作为后续实验选项。

第一版暂不加入页面/节点强制一致性损失。页面广告不意味着所有节点都与广告相关；非广告页面也可能存在被误标或语义上类似广告的节点。

## 7. 时序模型规划

第一版先做单快照静态模型，避免在数据稀少时同时引入图结构和时序复杂度。

后续如有充分 Scene 序列，可在静态图编码器后增加 GRU：
- 对每个快照生成页面/节点表示；
- 使用 Scene 内时间序列学习变化；
- 显式编码时间间隔；
- 处理重复快照、缺失事件、窗口切换和 Scene 结束；
- 不能跨 Scene 拼接序列。

是否引入 GRU，必须由静态模型错误分析证明时序信息确有增益后再决定。

## 8. 训练与导出

训练端：
- Python + PyTorch；
- 固定数据集 manifest、随机种子、特征编码器版本；
- Scene/会话分组拆分；
- 独立应用留出评估；
- 页面级、节点级分别校准概率；
- 记录训练参数、数据版本、代码版本和指标。

Android 推理：
- Kotlin；
- ONNX Runtime Mobile 作为候选方案；
- 先用 FP32 建立正确性和性能基准；
- 再比较动态/静态量化；
- 验证算子支持、数值误差、模型大小、内存、推理延迟和实际耗电；
- 不预先假设量化一定更快或更省电，必须在目标设备上测量。

模型发布包应包含 manifest，至少记录：
- `modelVersion`；
- `schemaVersion`；
- Feature Encoder 版本；
- 训练数据集版本/manifest 哈希；
- 模型文件哈希；
- 训练代码版本；
- 评估指标与校准信息；
- 运行时和算子要求；
- 最低应用/模型接口版本。

模型与特征编码器必须成套版本化，不能只替换模型文件而沿用不兼容的特征映射。

## 9. 决策引擎安全边界

模型概率不等于操作许可。决策引擎至少检查：
1. 页面级概率是否达到经过验证的阈值；
2. 节点级概率是否达到对应阈值；
3. 当前快照是否仍是推理结果对应的快照；
4. 前台包名是否仍在采集/操作允许范围；
5. 目标节点是否仍存在且属性符合动作要求；
6. 当前界面是否发生变化；
7. 是否满足用户设置和动作冷却/频率限制。

若界面发生变化或结果过期，丢弃旧结果并重新采集。绝不能用旧 `nodeIndex` 对新节点树执行操作。

第一版可采用保守策略：不确定时不自动执行。阈值应根据验证集上的误操作代价确定，不凭经验随意设定。

## 10. 评估与上线门槛

离线评估：
- 页面和节点分别报告 Precision、Recall、F1、PR-AUC；
- 报告跨应用留出结果；
- 报告概率校准；
- 分析误报/漏报案例；
- 与 LightGBM/MLP baseline 对比；
- 做特征、图层数、Pooling 等消融实验。

设备评估：
- 模型大小；
- 冷启动和热推理延迟；
- 峰值内存；
- CPU 使用；
- 连续运行耗电；
- 量化前后输出偏差。

在跨应用评估、置信度校准和设备性能没有达到预先定义的门槛前，不应启用自动操作。先以影子模式记录预测和人工结果，验证稳定后再逐步开放。

## 11. 当前状态

已确定：通用共享模型方向、页面/节点双任务、静态图模型优先、时序模型后置、模型与决策层分离、Android 本地推理方向。

已实现的采集侧前提：V4 调度、可见节点变化检测（忽略坐标/离屏/音源展示节点）、规则自动广告标签、手动广告/非广告按钮及时间线回填（manual > manual_timeline > rule）。

待实现：Feature Encoder、Tree-GNN、训练脚本、校准、ONNX 导出、Kotlin Runtime 封装、Decision Engine 接口和影子模式。

待验证：样本规模、GNN 相对基线的收益、跨应用泛化、阈值、算子兼容、设备延迟/内存/功耗。当前数据量（582 条快照、7 条人工广告、0 条人工非广告和节点标签）不足以证明任何模型效果。
