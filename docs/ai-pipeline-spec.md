# SkipFlow AI 全流程技术规范：数据集、训练、评估、部署与推理

> 状态：工程流程规范（重构版，2026-12-18）。本文定义从采集数据到 Android 本地推理的完整链路；采集器 V4 运行时、共享规则标注、人工广告/非广告覆盖和 Dataset Builder 已有实现，模型训练、评估、导出与 Android 推理仍是待实施/待验证方案。
> 上游采集协议：[Collector V4](collector-v4-spec.md)。当前数据集、标签与训练状态：[AI 数据集与训练方案](ai-dataset-and-training.md)。

## 1. 目标与边界

建立可重复、可追溯、可增量更新的 AI 工程流水线：

`原始采集数据 → 数据校验与清洗 → 标签映射 → 特征构建 → 数据集版本 → 数据划分 → 模型训练 → 评估与验收 → 模型导出 → Android 本地推理 → 运行反馈与数据回流`

核心约束：

- 模型输入仅使用 Accessibility 结构化节点数据；不使用截图、OCR 或屏幕录制。
- 原始采集数据是事实来源，永不因清洗、去重、训练或模型升级而被覆盖。
- Collector 负责采集，不负责生成模型预测或操作决策。
- Dataset Builder 负责把原始记录转换为可训练样本；训练代码不得直接读取并解释原始 JSONL。
- 模型预测、动作决策和 Accessibility 操作严格分层。
- 模型输出不能直接触发跳过、点击、滑动等操作。
- 每个数据集、实验、模型和部署包必须能够追溯到确切版本。
- 新数据可以持续进入数据集；模型更新必须经过固定评估和发布门槛。

## 2. 总体架构与模块职责

| 模块 | 输入 | 输出 | 职责 |
|---|---|---|---|
| Raw Data Store | Collector JSONL | 不可变原始分区 | 保存 Snapshot、Scene、Label、Metrics 等事实 |
| Ingestion & Validator | 日期分区文件 | 标准化记录、校验报告 | 文件发现、解析、schema 与引用校验 |
| Label Resolver | Label、Snapshot | 页面目标及标签来源 | 根据当前标签协议解析最终监督目标 |
| Privacy Processor | 原始节点字段 | 脱敏记录 | 删除/掩码不必要个人信息，记录策略版本 |
| Dataset Builder | 标准化记录 | Dataset Samples | 特征构建、样本映射、重复分析、分组 |
| Dataset Registry | Dataset manifest | 不可变数据集版本 | 记录来源、配置、哈希、统计和拆分 |
| Trainer | 数据集版本、训练配置 | checkpoint、日志 | 训练模型、保存实验参数 |
| Evaluator | 模型、验证/测试集 | 指标与错误分析 | 评估效果、泛化、校准和阈值 |
| Model Registry | 通过验收的模型 | 模型版本 | 保存模型、元数据、兼容性信息 |
| Exporter | 模型 checkpoint | ONNX 等部署产物 | 导出、图优化、量化和一致性验证 |
| Android Runtime | 模型包、当前节点树 | 预测结果 | 本地预处理、推理、输出有效性校验 |
| Decision Engine | 预测、当前 UI 状态、策略 | 许可/拒绝动作 | 独立判断是否允许操作 |
| Feedback & Audit | 运行结果、用户反馈 | 新标注/审计记录 | 形成后续数据回流，不自动污染标签 |

## 3. 原始数据存储与增量导入

### 3.1 日期分区保留

继续按日期存储，不要求采集器改变为模型专用格式。日期只是物理分区，不是训练集边界。

示例：

```text
data/
  raw/
    2026-12-17/
      snapshots.jsonl
      scenes.jsonl
      content-sessions.jsonl
      labels.jsonl
      metrics.jsonl
    2026-12-18/
      ...
```

原始文件只追加或按采集协议生成新分区。禁止 Dataset Builder 原地改写原始文件。

### 3.2 导入登记

每次导入记录：

- 文件相对路径、大小、SHA-256；
- 日期分区、Collector 版本、schemaVersion；
- 首次发现时间、导入时间；
- 解析记录数、成功数、失败数；
- 重复文件/重复记录识别结果；
- 导入器版本与校验报告 ID。

通过文件哈希和稳定记录 ID 实现幂等导入。同一文件重复扫描不能重复生成训练样本。

### 3.3 版本兼容

支持已定义的 V3.1/V4 数据格式。内部建立规范化数据模型；旧数据缺少的字段保持 null/unknown，不推测补造。未知 schemaVersion 默认隔离并报告，不静默按最新格式解析。

## 4. 校验、清洗与隐私处理

处理顺序：

1. JSONL 行解析和字段类型校验；
2. schemaVersion 校验；
3. Snapshot ID、Scene ID、ContentSession ID、Label 引用完整性校验；
4. 节点数量、节点索引、父节点索引、深度、根节点校验；
5. 时间戳、seq、包名、Scene 边界一致性校验；
6. 无效记录隔离，保留原始行和错误原因；
7. 隐私字段检测与脱敏；
8. 生成可复现的规范化记录。

清洗不得改变页面语义。特别是：

- 不得随意删除广告文案、倒计时、按钮文字、可见性或关键状态字段；
- 不得将动态字段统一清空；
- 不得将 Resource ID 全部删除；应按隐私风险和跨应用泛化策略处理；
- 个人姓名、电话、地址、账号、订单号等不必要字段必须脱敏；
- 脱敏策略需版本化，并可从原始数据重新生成。

数据质量报告应统计解析错误、无效引用、节点结构错误、脱敏命中、空文本比例、节点数分布和异常包名。

## 5. 标签解析协议

### 5.1 页面级二分类语义

**当前实现与 Dataset Builder 采用以下保守规则（2026-12-18 核对）：**

- 有效的页面级 `ad` 标记：`pageTarget = 1`，`pageMask = 1`。
- 有效的页面级 `not_ad` 标记：`pageTarget = 0`，`pageMask = 1`。
- 未标注（unlabeled）、`uncertain` 或无法解决的冲突：`pageTarget = -1`，`pageMask = 0`，**不参与损失，也不当作负类**。

以前文档曾写“没有 ad 标记就按非广告处理”，这与当前 Dataset Builder 和采集器实际行为冲突；以本节为准。未来若要改变未标注语义，必须先修改标签协议、Dataset Builder、质量报告与训练代码并一起做实验验证，不能只在训练脚本里改。

### 5.2 标签优先级与修订

- 同一 Snapshot 的有效页面标签按来源优先级解析：`manual`（3） > `manual_timeline`（2） > `rule`/其他（1）；同来源按时间取最新。该规则与采集器 `Labels.sourcePriority` 和 Dataset Builder `_label_source_priority` 保持一致。
- 人工标签优先：规则自动 `ad` 不得覆盖人工 `not_ad`；人工结论变化后，时间线回填同结论并用于纠正规则此前误标。
- 重复标签应幂等处理，不重复增加样本权重；低优先级冲突标签由标注解析按规则隔离，不得静默改写人工标签。
- 如果存在标签撤销、修订或冲突，必须按明确的 supersedes/修订协议解析；不能依赖 JSONL 行顺序猜测。
- Scene 级“曾出现广告”不得自动扩展为 Scene 内全部 Snapshot 的 ad 标签。
- Label 与 Snapshot 的关联必须使用稳定 ID，不得用近似时间戳或 nodeIndex 关联。

### 5.3 其他标签

- 页面级 uncertain 若仍存在于旧数据中，按项目当前二分类规则之外的显式例外处理并报告，不可静默当成 ad；其是否排除应由标签修订协议明确。默认建议将显式 uncertain 隔离，不用于二分类，避免与“未标记即 not_ad”混淆。
- 节点级 ad_related/not_ad_related 是独立任务标签；页面级标签不得复制给所有节点。
- 倒计时状态、ContentSession 类型、变化检测结果都不是页面广告标签。

### 5.4 标签覆盖审计

每个数据集版本报告：

- 页面 ad 数量、not_ad 数量、显式 uncertain 数量、冲突数量；
- 按应用、日期、Scene、广告场景分布；
- 自动采集与手动即时标注快照分布；
- 每个标签对应的来源 Snapshot；
- 标签规则版本。

## 6. 样本构建与重复数据处理

### 6.1 样本粒度

第一阶段页面分类以单个 Snapshot 为一个样本。每个样本至少保留：

- sampleId、snapshotId、sceneId、pkg；
- capture timestamp、seq、captureReason；
- pageTarget、label provenance；
- 原始节点数量和有效节点数量；
- 特征版本、脱敏版本；
- duplicateGroupId（若可识别）；
- splitGroupId。

### 6.2 重复和近重复

连续 Snapshot 可能来自同一广告或同一页面。必须区分：

- 原始记录：永久保留；
- 完全重复：相同内容/规范化签名；
- 近重复：结构和语义高度相似；
- 同一素材重复出现：跨 Scene/日期再次出现的相同广告素材。

Dataset Builder 生成 canonical 映射和重复报告，不删除原始数据。训练时可按策略降采样重复组，避免一个长时间页面支配训练。

不得仅因倒计时数字变化就把样本判定为完全重复；倒计时及广告状态变化可能具有训练价值。

### 6.3 分组与防泄漏

禁止 Snapshot 逐条随机切分。

优先构造分组层级：

1. 同一 Scene；
2. 同一连续采集会话；
3. 可识别的同一广告素材/活动；
4. 可识别的同一内容页面/剧集。

同组样本只能进入 train、validation、test 中的一个集合。跨应用泛化测试应留出未参与训练的应用；在当前只有两个应用时，报告按应用留一测试的结果和局限，不夸大泛化结论。

## 7. 特征工程与模型输入协议

### 7.1 特征类别

第一阶段候选特征：

- 节点文本：text、contentDescription，经过脱敏、规范化和文本编码；
- 节点类型：className 的类别编码；
- 资源标识：resourceId 的分段/哈希/类别表示，避免模型只记住应用专属 ID；
- 节点状态：visible、clickable、enabled、focusable、scrollable 等；
- 树结构：depth、childCount、parent/child/sibling 关系、root；
- 页面统计：节点总数、文本节点比例、按钮比例、可见节点比例等；
- 时间动态：倒计时文本及状态变化可作为特征，但不得将时间规律本身当作广告标签；
- 应用包名：仅可作为受控辅助特征，必须有不使用包名的消融实验，不允许应用专属规则替代通用识别。

### 7.2 特征版本化

所有文本清洗、词表/tokenizer、类别映射、Resource ID 处理、数值归一化、节点截断策略必须有 featureVersion。训练和 Android 推理必须使用同一份预处理定义和参数文件。

### 7.3 模型输入

不得把 JSON 字符串直接作为模型输入。Dataset Builder 应输出明确、可校验的张量/数组协议，例如：

- nodeFeatures：`[N, F]`
- edgeIndex 或 parentIndex：描述节点关系
- nodeMask：`[N]`
- pageFeatures：`[P]`
- textTokenIds：按模型需要提供
- metadata：只供审计，不默认进入模型

N 为节点数，F 为节点特征维度。Padding、截断、Mask、未知类别和空文本的处理必须固定并版本化。具体维度由选定模型配置定义，并写入模型 manifest。

## 8. 数据集版本与 Manifest

每次构建输出不可变版本，例如：

```text
datasets/
  dataset-v0001/
    manifest.json
    quality-report.json
    samples/
    splits/
      train.*
      validation.*
      test.*
    mappings/
      source-map.json
      duplicate-map.json
```

Manifest 至少包含：

- datasetVersion、createdAt、builderVersion；
- 输入文件路径和哈希；
- schema、标签规则、脱敏、特征和去重版本；
- 样本总数及各类别/应用/日期/Scene 分布；
- 分组算法、拆分策略、随机种子；
- train/validation/test 样本数和分布；
- 无效/隔离记录统计；
- 数据集内容哈希。

同一配置和同一原始输入应尽可能生成可复现的数据集版本。

## 9. 训练实验规范

### 9.1 模型阶段

当前不把某个网络宣称为最终最佳模型。建议实验顺序：

1. LightGBM：基于页面聚合和节点统计特征建立低成本 baseline；
2. MLP：验证结构化特征的神经网络基线；
3. GraphSAGE/Tree-GNN：利用节点树关系，作为重点候选进行对照；
4. 时序模型（如 GRU）：只有在静态模型错误明确需要时序上下文解决后再研究。

模型比较必须使用相同数据集版本、相同分组划分和明确记录的特征版本。

### 9.2 训练配置

每次实验记录：

- experimentId、datasetVersion、modelType、modelConfig；
- featureVersion、labelRuleVersion、代码 commit；
- randomSeed、optimizer、learningRate、batchSize、epochs；
- class weights/sampling strategy；
- loss、scheduler、early stopping；
- 训练环境、依赖版本、硬件信息；
- checkpoint、日志和评估结果路径。

超参数不得只存在于临时命令行或开发人员记忆中。

### 9.3 类别不平衡

先报告真实类别分布，不通过复制少数类制造虚假的独立样本量。再对比 class weights、balanced sampling 等方法。所有采样只在训练集内执行；验证集和测试集保持自然分布。

### 9.4 增量训练与重训

- 数据导入和 Dataset Builder 支持增量处理，只处理新文件及受影响的派生记录。
- 数据集版本仍应描述完整的累计样本视图，而不是只包含某一天的增量。
- 模型更新优先比较“累计数据重新训练”与“旧模型继续训练”两种方案。
- 继续训练必须保留旧样本回放或等效防遗忘评估。
- 每次模型更新都使用固定测试集和新增时间切片评估。
- 新模型未通过门槛不得替换当前发布模型。

## 10. 评估与模型验收

页面级至少报告：

- Precision、Recall、F1、PR-AUC；
- confusion matrix、误报率、漏报率；
- 按应用、Scene、广告类型和时间切片的分组表现；
- 置信度校准结果；
- 推理耗时、内存、模型大小。

不能只报告 Accuracy。阈值根据误报/漏报成本在验证集确定，测试集只用于最终报告。模型置信度不是操作许可。

对于两个应用的当前阶段，应分别报告应用内验证和跨应用留一测试；若训练数据只覆盖其中一个应用，不能声称已证明跨应用泛化。

节点级任务仅在拥有可靠节点级标签后启用。页面 ad 标签不生成节点标签。页面与节点多任务共享 Encoder 的方案可在数据满足条件后实施。

## 11. 模型注册与版本

通过验收的模型必须生成 Model Manifest，至少记录：

- modelVersion、modelType、architectureConfig；
- datasetVersion、experimentId、训练代码 commit；
- featureVersion、labelRuleVersion、preprocessingVersion；
- 输入/输出名称、形状、数据类型；
- 输出语义、阈值和校准参数；
- 模型文件哈希、格式、opset/运行时兼容信息；
- 训练评估报告、已知限制、发布日期。

模型与预处理配置必须作为一个整体版本管理。禁止只替换模型文件而沿用不兼容的旧预处理逻辑。

## 12. 导出与 Android 部署

### 12.1 导出流程

训练框架模型 → ONNX 导出（若选用 ONNX Runtime Mobile）→ 图检查 → 数值一致性测试 → 可选量化 → Android 设备测试 → 发布模型包。

ONNX 是候选部署格式，最终以 Android 实测的算子支持、包体积、延迟和内存决定。

### 12.2 导出验收

同一批固定输入在训练框架与导出模型上比较：

- 输出维度和语义一致；
- 数值误差在约定容差内；
- 边界样本、空文本、最大节点数、截断和 Mask 测试通过；
- FP32 为基准，再评估动态/静态量化；
- 量化后重新评估 Precision、Recall、校准和跨应用表现。

### 12.3 Android 模型包

模型包至少包含：

- model 文件；
- manifest；
- tokenizer/词表/类别映射；
- 数值归一化参数；
- 阈值和校准参数；
- 兼容的 preprocessingVersion；
- 文件哈希和签名/完整性信息。

Android Runtime 启动时校验模型包完整性和版本兼容。版本不匹配时 fail-closed，不执行推理或操作。

## 13. Android 本地推理协议

推理链路：

1. EligibilityGate 确认当前应用和窗口符合采集/推理资格；
2. SnapshotReader 获取当前 Accessibility 节点树；
3. Preprocessor 按模型包内固定规则生成输入张量；
4. InferenceRuntime 执行本地推理；
5. PredictionValidator 校验输出、时间和 Snapshot 身份；
6. 将预测交给独立 Decision Engine；
7. Decision Engine 结合当前实时 UI 状态、动作许可条件和安全策略作出决定。

预测结果必须携带：

- modelVersion；
- snapshotId；
- sceneId/sceneGeneration；
- createdAt/expiry；
- pageAdProbability 或模型定义的输出；
- 可选 node scores；
- preprocessingVersion。

如果 Snapshot 已过期、Scene generation 改变、当前界面发生变化或模型输出无效，必须丢弃结果并重新采集。禁止将旧 nodeIndex 用于新节点树。

## 14. 模型预测与动作决策的边界

模型回答“页面/节点像不像广告”；决策引擎回答“当前是否允许执行某种动作”。

模型不能单独决定跳过。动作执行前必须由独立逻辑验证：

- 当前仍处于同一有效 Snapshot/Scene；
- 倒计时状态（若相关）已经结束；
- 目标控件确实存在且当前可见、可用；
- 目标控件语义与预期动作一致；
- 当前节点引用仍然有效；
- 策略允许该动作。

倒计时结束不等于按钮可点击；“READY”与“ACTIONABLE”必须区分。对于“上滑继续观看”等状态，动作类型可能是滑动而不是点击。未知或不确定状态一律不执行自动动作。

## 15. 运行监控、反馈与数据回流

运行时可记录模型版本、耗时、输出分布、无效输出、Decision Engine 拒绝原因和用户纠正反馈。默认不上传原始节点树；数据导出/上传必须获得用户明确授权并执行脱敏。

线上反馈不能未经审核直接改写历史标签。经确认的反馈作为新 Label/审计事件追加，再进入下一版 Dataset Builder。

监控重点：

- 输入 schema/特征版本不匹配；
- 节点数量和文本分布漂移；
- 模型输出分布漂移；
- 各应用误报/漏报反馈；
- 推理延迟、内存和崩溃；
- 模型包加载失败和运行时不兼容。

## 16. 增量流水线与自动化边界

每次新增日期数据到达后：

1. 登记文件与哈希；
2. 幂等导入并校验；
3. 生成清洗/脱敏派生记录；
4. 解析标签并生成新增样本；
5. 更新重复组和分组索引；
6. 生成新的累计 Dataset Version；
7. 输出数据质量与分布变化报告。

数据集生成可以自动化；模型训练可以按计划或手动触发；模型发布必须经过评估验收，不允许新数据到达就自动替换 Android 生产模型。

## 17. 测试与验收阶段

### P0：数据集生成

- 能读取日期分区中的多天 JSONL；
- 重复导入幂等；
- V3.1/V4 schema 校验和规范化通过；
- 标签规则按第 5 节执行；
- 原始文件不被修改；
- 无效记录隔离并可追溯；
- 输出 manifest、quality report、source map；
- 相同输入和配置可复现相同数据集内容哈希。

### P1：训练与评估

- 固定数据集版本可重复训练；
- 训练、验证、测试按分组隔离；
- 指标和错误样本可追溯；
- 模型与特征版本绑定；
- 不通过验收的模型不能注册为可发布版本。

### P2：导出与 Android 推理

- 导出模型与训练模型输出一致；
- Android 预处理与训练预处理一致；
- 最大/最小输入、空节点、异常节点和过期结果测试通过；
- 实测推理耗时、内存、包体积和功耗；
- 预测与动作决策严格隔离；
- 任何不确定或失效状态均 fail-closed。

## 18. 当前实施顺序

1. 先实现数据导入、校验、标签解析和 Dataset Builder。
2. 用现有两款应用的数据生成第一个可追溯 Dataset Version。
3. 审计类别分布、重复率、应用分布和采样偏差。
4. 建立 LightGBM baseline，再与 MLP、GraphSAGE/Tree-GNN 按阶段比较。
5. 固化训练实验管理和模型评估。
6. 模型达到验收要求后，再实现 ONNX/其他部署格式导出。
7. 实现 Android 预处理和本地推理。
8. 最后接入独立 Decision Engine，先影子模式，再谨慎开放动作。

第一阶段交付物是可复现的数据集生成器及其测试、manifest 和质量报告，不是立即训练或部署模型。

## 19. 重要未决项

以下事项必须在对应阶段通过数据或实验确定，不在规范中伪装成既定事实：

- 最终模型架构、层数、隐藏维度和聚合方式；
- 文本编码器/tokenizer；
- 最大节点数、截断与采样策略；
- 训练超参数和类别不平衡策略；
- 数据集拆分比例及当前两应用的可行性；
- 置信度校准方法和决策阈值；
- ONNX Runtime Mobile 与具体算子兼容性；
- FP32/量化方案及 Android 性能门槛。

所有决策需记录实验依据、版本和回滚方式。
