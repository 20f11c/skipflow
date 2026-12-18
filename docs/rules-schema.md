# 规则包格式（schemaVersion 1）

规则包是纯数据，官方源和第三方源使用同一格式。文件名一般为目标 App 包名，例如 `rules/com.phoenix.read.json`；通过「订阅」页的 HTTPS 地址加载。

规则包只读界面节点树和整页可见文本，不执行脚本或表达式。规则按数组顺序求值，第一条命中即停止。

## 最小示例

```json
{
  "schemaVersion": 1,
  "name": "红果免费短剧",
  "package": "com.phoenix.read",
  "version": "2026.12.11",
  "rules": [
    {
      "id": "ad-badge",
      "type": "adBadge",
      "anchor": {"region": "topRight"},
      "action": "none",
      "markAsAd": true
    },
    {
      "id": "skip-text",
      "type": "pageText",
      "anchor": {"any": ["广告", "立即下载"]},
      "action": "swipeUp",
      "confirmMs": 800
    }
  ]
}
```

## 顶层字段

| 字段 | 必填 | 说明 |
|---|---|---|
| `schemaVersion` | 是 | 当前仅为 `1`，不匹配则整包拒收 |
| `name` | 是 | 订阅显示名 |
| `package` | 是 | 目标 App 包名；只在前台包名匹配时求值 |
| `version` | 是 | 推荐点分数字，如 `2026.12.11`；同一天更新可加 `.2` |
| `minAppVersion` | 否 | 低于该版本时整包忽略 |
| `homepage` | 否 | 作者主页，仅展示 |
| `switches` | 否 | 用户可切换的开关列表 |
| `rules` | 是 | 规则数组，最多 200 条 |

单文件不得超过 256 KB。`rules` 超过上限、缺少必填字段或版本不兼容时整包拒收。

## 开关 `switches`

```json
"switches": [
  {"id": "live", "label": "划走直播推荐", "defaultOn": true}
]
```

规则用 `switch: "live"` 绑定开关。`switch` 为空表示不可关闭；引用了未声明的开关时，该规则的 `switch` 会被清空并记录警告。开关切换实时生效。

## 规则通用字段

| 字段 | 必填 | 说明 |
|---|---|---|
| `id` | 是 | 包内唯一，日志和统计用它定位 |
| `type` | 是 | 判据类型，见下 |
| `anchor` | 是 | 判据条件 |
| `action` | 是 | `swipeUp` / `swipeDown` / `click` / `back` / `wait` / `none` |
| `switch` | 否 | 绑定开关 |
| `confirmMs` | 否 | 条件需持续成立的毫秒数，默认 0 |
| `cooldownMs` | 否 | 同规则动作冷却，默认 1500 ms |
| `immediate` | 否 | `true` 可越过正剧保护护栏（片尾续播等） |
| `skipGuardrails` | 否 | `true` 可越过列表页和正剧保护护栏（信息流规则常用） |
| `markAsAd` | 否 | 是否视为广告；默认 `false`，`adBadge` 未写时默认 `true` |
| `note` | 否 | 人类可读说明 |

规则顺序很重要：最确定的判据放前面，`sparse` 这类兜底放最后。`wait` / `none` 不产生动作，只用于识别。

## `anchor` 公共条件

`anchor` 中的条件先判断，全部满足后才进入具体 `type` 判据：

| 字段 | 语义 |
|---|---|
| `require` | 整页文本必须**全部**包含这些子串 |
| `exclude` | 整页文本出现任一子串则整条不命中 |
| `requireState` | 树中必须存在指定状态的节点 |
| `excludeState` | 树中出现指定状态的节点则整条不命中 |
| `minNodes` / `maxNodes` | 节点数上下限 |
| `minPageTextLen` / `maxPageTextLen` | 整页文本长度上下限 |

状态名支持：`editable`、`clickable`、`scrollable`、`checkable`、`selected`、`focused`。

优先描述目标页面的正向特征（`require` / `requireState`）；否定条件适合排除少数已知页面，不适合穷举所有普通页面。

## 判据类型

### `pageText`

```json
{"type": "pageText", "anchor": {"any": ["上滑继续观看"]}, "action": "swipeUp"}
{"type": "pageText", "anchor": {"contains": ["购买同款", "包邮"]}, "action": "swipeUp"}
```

`pageText` 按以下顺序判断：

1. `any` 非空且任一子串出现，命中；
2. 否则 `regex` 非空且任一正则匹配，命中；
3. 否则 `contains` 非空且所有子串都出现，命中；
4. 三者都为空则不命中。

`any` / `regex` 是 OR，`contains` 是 AND。

### `viewId`

```json
{"type": "viewId", "anchor": {"any": ["ttlive_player_render_view"]}, "action": "swipeUp"}
```

对 `viewIdResourceName` 做后缀匹配；`any` 为空时不命中。

### `className`

```json
{"type": "className", "anchor": {"any": ["TextureView"], "maxPageTextLen": 24}, "action": "swipeUp"}
```

对类名做子串匹配，`any` 任一出现即可。建议同时设置 `maxPageTextLen`，避免把正剧播放器误判为广告。此类判据只读 `any`，不要用 `contains`。

### `clickText`

```json
{"type": "clickText", "anchor": {"any": ["跳过", "关闭"], "maxWidthRatio": 0.28, "maxHeightRatio": 0.10}, "action": "click"}
```

匹配节点的文本或 `contentDescription`，点击节点自身或最多两层父节点中的可点击且启用节点。只能配 `click`；命中的节点面积达到屏幕 60% 时放弃点击。

### `sparse`

```json
{"type": "sparse", "anchor": {"maxNodes": 50, "maxPageTextLen": 20}, "action": "swipeUp", "confirmMs": 800}
```

`maxNodes` 和 `maxPageTextLen` 必须同时提供；页面有播放控件时不成立。应放在规则数组末尾，`confirmMs` 建议 600–1000 ms。

### `adBadge`

```json
{"type": "adBadge", "anchor": {"region": "topRight"}, "action": "none", "markAsAd": true}
```

识别文案中包含「广告」的角标。`region` 可设为 `topRight`（右上方）或其他值（不限区域）。`any` 当前不参与判定。

### `nodeState`

```json
{"type": "nodeState", "anchor": {"state": "editable"}, "action": "none"}
```

树中存在指定状态的节点时命中，常用于识别输入框、可滚动列表等。

## 判据检查顺序

一次求值依次检查：

1. `require`
2. `requireState`
3. `minPageTextLen`
4. `minNodes`
5. `exclude`
6. `excludeState`
7. 具体 `type` 判据

任何前置条件失败，规则立即不命中。

## App 护栏

以下行为由 App 代码控制，规则只能通过明确字段跳过部分护栏：

- 开关关闭的规则不执行；
- 列表页和正剧保护默认阻止动作，`skipGuardrails: true` 可跳过；`immediate: true` 可越过正剧保护；
- 倒计时期间不执行滑动；
- 横屏不执行滑动；
- 单订阅动作限流：间隔至少 1.5 秒、每分钟最多 30 次；
- `clickText` 不点击面积 ≥ 屏幕 60% 的节点；
- `sparse` 不覆盖正在播放的页面。

信息流规则通常包含「推荐 / 搜索 / 评论」等词，需要显式设置 `skipGuardrails`，并用更精确的文案和 `confirmMs` 保证精度。

## 校验与失败处理

整包拒收的情况：网络拉取失败、超过 256 KB、不是 JSON 对象、`schemaVersion` 不是 1、缺少 `name` / `package` / `version` / `rules`、`rules` 超过 200 条、`minAppVersion` 高于当前 App。拒收时继续使用上次成功缓存。

单条丢弃的情况：缺少 `id`、不支持的 `type` / `action`、缺少 `anchor`、`clickText` 配了非 `click` 动作、`sparse` 缺少 `maxNodes` 或 `maxPageTextLen`、正则数量/长度/复杂度超限或正则无法编译。其余规则继续生效。

只警告不拒收：`version` 不是点分数字、未知 `region`（按不限区域处理）。

## 版本

当前唯一格式为 `schemaVersion: 1`。新增只读的可选字段可保持版本 1；改变既有语义或新增判据类型时，应升级版本并让 App 同时兼容旧版。
