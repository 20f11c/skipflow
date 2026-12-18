# 采集器 V2 规范

> 状态：历史版本规范（V2，待实施/已由 V3 继承）。本文保留 V2 的设计记录；新实现以 [采集器 V3 规范](collector-v3-spec.md) 为准，发生冲突时 V3 优先。
> 适用范围：独立 Capture 应用、Android AccessibilityService、离线数据采集与标注。

## 1. 目标与边界

1. 只采集用户明确选择的目标应用，不采集桌面、系统界面或采集器自身。
2. 只使用无障碍节点结构化信息；不截图、不 OCR、不要求截图权限。
3. 采集职责与规则开发职责分离：Android 负责采集和广告标注，规则开发离线使用这些界面数据。
4. 输出可版本化、可追溯的 JSONL 数据，支持快照、场景和标签独立演进。
5. 对前台应用或窗口归属无法确认的情况采取 fail-closed：停止本次采集，而不是放宽过滤。

## 2. 应用白名单

### 2.1 产品行为

采集器提供“采集应用”设置页，支持：
- 展示已安装且可从 Launcher 启动的应用；
- 搜索应用名称、显示图标、名称和包名；
- 多选目标应用；
- 持久化选择，重新启动后保持；
- 应用卸载后清理无效包名；
- 初始不默认选择全部应用，用户必须明确选择。

优先通过 Launcher Intent 查询可启动应用，避免仅为展示列表而申请 QUERY_ALL_PACKAGES。若 Android 版本或发行渠道的包可见性规则限制查询，应按平台要求声明最小化的 queries。

### 2.2 配置协议

建议持久化结构：

```json
{
  "schemaVersion": 1,
  "enabled": true,
  "selectedPackages": [
    "com.ss.android.ugc.aweme",
    "com.smile.gifmaker"
  ],
  "updatedAt": 1797121316007
}
```

字段：
- `schemaVersion`：配置结构版本。
- `enabled`：总开关；关闭时不采集任何应用。
- `selectedPackages`：允许采集的包名集合。
- `updatedAt`：配置更新时间，Unix 毫秒。

空白名单等价于不允许采集任何应用。不得将空白名单解释为“全部应用”。

### 2.3 采集入口强制校验

所有采集路径都必须经过同一策略：
- Accessibility 事件触发；
- 定时轮询；
- 手动采集/标记；
- 活动窗口读取；
- 多窗口或多根节点收集；
- 后台恢复和服务重连。

处理顺序：
1. 确认采集总开关已启用；
2. 确认当前前台包名可可靠取得；
3. 检查前台包名是否在白名单；
4. 检查待采集窗口/根节点所属包名；
5. 仅采集通过校验的目标应用节点树。

任一关键归属信息缺失或冲突，丢弃该次采集。不得仅凭“不是采集器包名”就认定它是目标应用。

系统权限弹窗、系统 UI、桌面、输入法、通知面板、采集器悬浮窗等不得混入目标应用节点树。多窗口场景必须逐个校验窗口归属，不能把不同包名的节点拼成同一快照。

### 2.4 白名单变化

白名单变更后立即重新检查当前前台应用：
- 当前应用仍在新白名单：允许后续采集；
- 当前应用不在新白名单：立即停止采集并关闭当前 Scene；
- 当前包名无法确认：立即停止采集并关闭当前 Scene。

手动标记不能绕过白名单。在桌面或非白名单应用中点击标记，不得生成快照或标签。

## 3. Scene 生命周期

Scene 表示同一目标应用中的一段连续采集过程，不等同于广告生命周期。

- 进入白名单应用且满足采集条件：创建 Scene。
- 同一应用内页面变化、广告出现/消失、视频切换：仍属于当前 Scene。
- 切换到桌面、非白名单应用、后台或停止采集：关闭当前 Scene。
- 从一个白名单应用切换到另一个白名单应用：关闭旧 Scene，创建新 Scene。
- Scene 不允许跨包名。

建议关闭原因 `endReason`：
`app_switched`、`left_allowlist`、`service_stopped`、`background`、`idle_timeout`、`permission_or_context_lost`。

长时间无有效事件可按超时关闭，初始实验值可设为 60 秒，但必须通过真实设备采集评估后再定，不应视为最终常量。

## 4. Snapshot V2 数据结构

采用 JSONL：每行一个完整 JSON 对象。每个实体包含自己的 `schemaVersion`。

建议结构：

```json
{
  "schemaVersion": 2,
  "id": "snapshot_uuid",
  "sceneId": "scene_uuid",
  "seq": 1,
  "ts": 1797121316007,
  "elapsedMs": 123456789,
  "pkg": "com.ss.android.ugc.aweme",
  "w": 1080,
  "h": 2400,
  "n": 2,
  "source": "auto",
  "eventType": "window_content_changed",
  "windowId": 12,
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

字段定义：
- `schemaVersion`：快照协议版本。
- `id`：快照唯一 ID，建议 UUID v7。
- `sceneId`：所属 Scene。
- `seq`：Scene 内单调递增序号。
- `ts`：墙上时钟 Unix 毫秒，用于跨记录时间关联。
- `elapsedMs`：Android `SystemClock.elapsedRealtime()`，用于同设备单调时间间隔计算；不能与 Unix 时间直接混算。
- `pkg`：已通过白名单校验的应用包名。
- `w`、`h`：采集坐标空间尺寸。
- `n`：节点数量，必须等于 `nodes.length`。
- `source`：`auto` 或 `manual`。
- `eventType`：触发本次采集的事件类型，可为空。
- `windowId`：平台提供且可用时记录窗口标识。
- `nodes`：按稳定遍历顺序输出的节点列表。

节点字段：
- `i`：本快照节点数组索引，从 0 连续递增。
- `p`：父节点的 `i`；根节点为 -1。
- `d`：深度。
- `cls`：节点 class 名。
- `id`：Resource ID。
- `t`：节点文本。
- `cd`：Content Description。
- `b`：边界框 `[left, top, right, bottom])，坐标空间必须与 `w/h` 一致。
- `c`：clickable。
- `s`：scrollable。
- `dis`：disabled。
- `v`：visibleToUser。
- `f`：focusable。
- `sel`：selected。
- `chk`：checkable。
- `checked`：checked。
- `focus`：focused。

可选属性缺失时应有明确的空值/缺省规则；不要把“无法读取”伪装成 false。实现时应在协议层决定统一表示方式。

### 4.1 节点关系不变量

- `i` 必须与数组下标一致。
- `p` 必须指向同一快照中存在的节点，或为 -1。
- 父节点应先于子节点输出。
- `d` 必须与父子关系一致。
- 不允许循环引用；每个节点最多一个父节点。
- 不得为无法确认的父子关系伪造边。
- `n == nodes.length`。
- 节点数组一旦被标签引用，不得原地重排。

Accessibility 数据可能出现多个根或多个窗口。不要强行假设整份快照永远只有一个根。后续实现应明确采用 `roots: [index...]` 或 virtual-root 规范，并定义窗口与根节点的归属；在此之前，多个根必须保留其真实关系，不能捏造父节点。

## 5. Scene V2 数据结构

```json
{
  "schemaVersion": 2,
  "id": "scene_uuid",
  "pkg": "com.ss.android.ugc.aweme",
  "startAt": 1797121316007,
  "endAt": null,
  "snapshotCount": 1,
  "firstSeq": 1,
  "lastSeq": 1,
  "status": "open",
  "endReason": null
}
```

字段说明：
- `id`：Scene 唯一 ID。
- `pkg`：Scene 固定所属包名。
- `startAt/endAt`：开始/结束 Unix 毫秒。
- `snapshotCount`：快照数量。
- `firstSeq/lastSeq`：序号范围。
- `status`：`open` 或 `closed`。
- `endReason`：结束原因；未关闭时为空。

Scene 关闭后不得继续追加快照。快照的 `sceneId` 和 `pkg` 必须与 Scene 一致。

## 6. 隐私与数据质量

- 仅采集白名单应用。
- 对文本中的手机号、姓名、地址、账号、订单号等个人信息做脱敏；默认不上传原始数据。
- 原始数据本地保存；只有用户明确授权时才导出或上传。
- 数据集构建阶段保留脱敏策略版本和处理记录。
- 不将未标注样本自动视为负样本。
- 不把相邻重复快照当成独立样本数量。
- 对采集失败、包名不匹配、窗口来源不明的记录直接丢弃或隔离，不能静默混入规则调试数据。

## 7. 迁移与兼容

V2 与旧格式并存时，通过 `schemaVersion` 分流解析。旧数据应由显式迁移器转换，不要在采集时悄悄混合新旧字段语义。迁移结果记录来源 ID、迁移器版本和校验结果。

## 8. 验收标准

1. 未选择任何应用时，桌面、系统 UI 和任意应用均不会生成快照。
2. 选择应用 A 后，只能产生包名为 A 的快照。
3. 从 A 切到桌面或非白名单 B 时，A 的 Scene 关闭，B 不生成快照。
4. 从白名单 A 切到白名单 B 时，两个应用属于不同 Scene。
5. 系统弹窗和采集器悬浮窗不会混入目标节点树。
6. 手动标记不能绕过白名单。
7. 无法确认前台包名或窗口归属时，采集失败关闭。
8. JSONL 每行可独立解析，节点关系和计数不变量通过校验。
