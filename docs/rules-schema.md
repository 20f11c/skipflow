# 规则包标准（schemaVersion 1）

这个文件是**唯一**的规则格式说明。官方源和第三方源用同一套格式，没有任何私有扩展。

- 官方源：`rules/com.phoenix.read.json`、`rules/com.ss.android.ugc.aweme.json`（本仓库，随仓库更新）
- 第三方源：任何人自己的 HTTPS 地址，返回同样结构的 JSON

**文件命名约定**：一个规则包只服务一个 App，文件名就用目标 App 的包名 —— `rules/<包名>.json`
（例：`rules/com.phoenix.read.json`）。这样看文件名就知道适配谁，多个 App 放同一目录也不会撞名；
改名后记得同步改订阅里的地址（App 内「订阅详情 → 编辑订阅地址」）。

---

## 1. 设计前提

规则包是**纯数据**。App 只读它、校验它、据它匹配界面节点，**永不执行其中任何内容**。

因此规则包里没有、也不允许出现：

- 表达式、脚本、宏、模板替换
- 回调 URL、webhook、上报地址
- 任何形式的 `eval` / `exec` / `Function` 语义

规则能表达的只有三件事：**在什么条件下、对什么节点、做什么动作**。

---

## 2. 顶层结构

```json
{
  "schemaVersion": 1,
  "name": "红果免费短剧",
  "package": "com.phoenix.read",
  "version": "2026.12.11",
  "minAppVersion": "1.4.0",
  "homepage": "https://github.com/20f11c/skipflow",
  "switches": [],
  "rules": []
}
```

| 字段 | 必填 | 说明 |
|---|---|---|
| `schemaVersion` | 是 | 当前只有 `1`。不是整数 1 → 整包拒收 |
| `name` | 是 | 订阅显示名，建议 ≤ 12 字 |
| `package` | 是 | 目标 App 包名。**规则只在这个包名位于前台时求值**；也决定检测器扫不扫这个 App。不支持通配 `*` 或逗号分隔，含此类值整包拒收。第三方源的目标包需用户在订阅详情中本地授权后才生效；官方源自动放行 |
| `version` | 是 | 规则包版本，**点分数字**，推荐 `YYYY.MM.DD`；同一天多次更新加序号：`2026.12.11` → `2026.12.11.2` → `2026.12.11.3`。不是点分数字只记警告，不拒收 |
| `minAppVersion` | 否 | 需要的最低 App 版本；当前 App 低于它 → 整包忽略，继续用旧缓存 |
| `homepage` | 否 | 作者主页，仅展示 |
| `switches` | 否 | 用户可切换的开关，见第 3 节 |
| `rules` | 是 | 规则数组，**上限 200 条**；超过整包拒收 |

单个文件 **≤ 256 KB**（`Content-Length` 与流式读取双重检查），超过直接拒收。
顶层 JSON 允许带 UTF-8 BOM。

---

## 3. 开关（`switches`）

规则包自己声明「用户可以关掉哪一类动作」，用户在 App 里按开关切换，不用关心具体是哪条规则。

```json
"switches": [
  {
    "id": "live",
    "label": "划走直播推荐",
    "description": "信息流里的直播推荐卡。要自己留着看就关掉。",
    "defaultOn": true
  }
]
```

| 字段 | 必填 | 说明 |
|---|---|---|
| `id` | 是 | 内部标识，规则的 `switch` 字段用它匹配 |
| `label` | 否 | 界面显示名，缺省用 `id` |
| `description` | 否 | 开关说明，界面上一行小字 |
| `defaultOn` | 否 | 默认是否开启，缺省 `false` |

规则与开关的对应关系写在规则的 `switch` 字段上（第 4 节）：

- `switch` 为空 → 这条规则**不可关闭**（基础规则，如广告标识）
- `switch` 指向未声明的 `id` → 该规则的 `switch` 被清空并记警告（否则这条规则永远不生效，用户也找不到开关）
- 开关状态在**每次求值时实时读取**，切换后立即生效，不需要重新拉规则

---

## 4. 规则通用字段

| 字段 | 必填 | 说明 |
|---|---|---|
| `id` | 是 | 包内唯一。日志、统计、本地改判据都按它定位 |
| `type` | 是 | 判据类型，见第 5 节；不支持的类型 → 丢弃该条 |
| `anchor` | 是 | 该类型的匹配条件；缺失 → 丢弃该条 |
| `action` | 是 | 命中后做什么，见第 6 节；不支持的动作 → 丢弃该条 |
| `switch` | 否 | 属于哪个开关（第 3 节）。空 = 不可关闭 |
| `immediate` | 否 | `true` = 越过「正剧保护」护栏（片尾续播用）；冷却与限流照旧 |
| `skipGuardrails` | 否 | `true` = 越过「列表页」与「正剧保护」两道护栏，见第 7 节。给信息流 App（抖音这类）用 |
| `cooldownMs` | 否 | **按规则动作冷却**：同一条规则（订阅 + 规则 id）动作后在该时长内不再命中，也不重复进入 confirm 等待；仍叠加第 7 节的订阅级限流 |
| `confirmMs` | 否 | 条件必须持续成立多久才算命中，默认 0；负数夹到 0。文案一变就重新计时 |
| `markAsAd` | 否 | 是否把这条规则的命中视为“当前页面是广告”。默认 `false`（`adBadge` 类型未写时按 `true`）。片尾续播、倒计时等非广告规则应保持 `false`；采集器用它决定是否写入 `source=rule` 的 `ad` 标签，主应用动作逻辑不受影响 |
| `note` | 否 | 人类可读说明，App 不解析；命中时用作日志里的动作原因 |

规则**按数组顺序**求值，第一条命中即执行并停止。所以把「最确定」的规则放前面，兜底规则放最后。

> 名为 `sparse-fallback` 的规则另有约定：`confirmMs` 由检测器统一做 800ms 确认，
> 引擎不重复计时（否则变 1.6s）。别的 id 不受影响。

---

## 5. 判据类型（`type`）

六种，全部只读界面节点树与拼接后的整页文案（所有可见节点的 `text` + `contentDescription`）。

### 5.1 `pageText` — 整页文案

```json
{"type": "pageText", "anchor": {"any": ["上滑继续观看", "待续播"]}, "action": "swipeUp"}
{"type": "pageText", "anchor": {"regex": ["(^|\\s)广告(\\s|$)"]}, "action": "swipeUp", "confirmMs": 800, "skipGuardrails": true}
{"type": "pageText", "anchor": {"contains": ["购买同款"]}, "action": "swipeUp"}
```

`anchor` 的判定顺序固定：

0. **`exclude` 非空且任一子串出现 → 整条不命中**（最先判断，一票否决）
1. `any` 非空且**任一子串**出现 → 命中
2. 否则 `regex` 非空且**任一正则**在文案里 `containsMatchIn` → 命中
3. 否则 `contains` 非空且**全部子串**都出现 → 命中（AND 语义，用来要求多个特征同时在场）
4. 三者都为空 → 永不命中

`any` / `regex` 是「或」，`contains` 是「且」，并且只有前两者都不存在时才轮到 `contains`。
一条规则里可以同时写 `any` 与 `regex`（都算或关系）；不要把期望 AND 的特征塞进 `any`。

#### `exclude` —— 页面级排除

同一个词在不同页面上的含义可能完全相反，这时用 `exclude` 把「不该处理的页面」排除掉，
**不需要改 App 代码**：

```json
{
  "id": "dy-live-card",
  "type": "pageText",
  "anchor": {
    "regex": ["直播中"],
    "exclude": ["回到首页", "购物车", "件热卖商品", "入会领"]
  },
  "action": "swipeUp"
}
```

上例中「直播中」在信息流直播卡上是广告特征，但在商品详情页/店铺主页是直播间入口 ——
后者的页面骨架（回到首页 / 购物车 / 件热卖商品）命中 `exclude`，规则直接不成立。

用 `exclude` 而不是把判据写进 App 的护栏层，是因为规则包是热更新的：
改一句 JSON 推上去，用户下次检查更新就生效；写进代码则要重新发版、用户重装。

#### 前置条件四原语（页面前置，与命中判据分离）

规则分「作用范围」和「命中条件」两层。下面四道前置条件决定这条规则**在哪些页面上才有意义**，
和具体判据（any/regex/contains）互不干扰。

| 原语 | 语义 | 典型用法 |
|---|---|---|
| `require` | 文案**必须全含**（AND） | `["首页","朋友"]` 确认是信息流视频页 |
| `requireState` | 树里**必须存在**该状态节点 | `"scrollable"` 确认是可滚动列表 |
| `minNodes` / `maxNodes` | 节点数区间 | `minNodes: 130` 信息流页节点不会少 |
| `minPageTextLen` / `maxPageTextLen` | 文案长度区间 | `minPageTextLen: 200` 信息流有长文案 |

对应的否定式：`exclude`（文案不得含）、`excludeState`（状态不得有）。

**为什么前置条件比排除条件优先**：`exclude` 要穷举「所有不该处理的页面」，
页面类型一多必然漏；`require*` 只描述「目标页面长什么样」，不满足就完全不动，
一次覆盖所有未知页面。

实测（25 个真实快照，含商品详情/店铺主页/店铺商品列表）：

| 判据组合 | 视频页通过 | 非视频页误通过 |
|---|---|---|
| `require: [首页, 朋友]` + `minNodes: 130` + `minPageTextLen: 200` | 8/8 | **0/10** |

#### `require` 详述

`exclude` 是「出现这些就排除」，属于否定式，**需要穷举所有不该处理的页面**。
页面类型一多（商品详情、店铺主页、商品列表、搜索结果、个人主页…）就会一直漏。

`require` 反过来：**先确认这就是要处理的那类页面**，不满足就完全不动。

```json
{
  "id": "dy-live-card",
  "anchor": {
    "require": ["首页", "朋友"],
    "regex": ["直播中"],
    "excludeState": "editable"
  },
  "action": "swipeUp"
}
```

`require` 的语义是「整页文案必须**全部**包含这些子串」，AND 关系。
上例读作：先确认底部导航有「首页」「朋友」（= 正在刷信息流视频），
再看有没有「直播中」，最后排除评论面板（有输入框）的情况。

实测数据（25 个真实快照，含商品页/店铺页）：

| 判据 | 视频页识别 | 非视频页误判 |
|---|---|---|
| `require: [首页, 朋友]` | 8/8 | **0/10** |
| 用 `exclude` 穷举 | — | 反复漏（新增页面类型就漏一次） |

**优先用 `require`**：它描述「目标页面长什么样」，而不是列举「哪些页面不要动」。

#### `excludeState` / `state` —— 按控件状态判断

有些判据看文案不靠谱，看**控件状态**才准。这类判断也能写在规则里：

```json
{
  "id": "dy-live-card",
  "anchor": {
    "regex": ["直播中"],
    "exclude": ["回到首页", "购物车"],
    "excludeState": "editable"
  },
  "action": "swipeUp"
}
```

`excludeState: "editable"` 的意思是：树里一旦出现输入框，这条规则就不成立。
评论区打开时底下视频的节点仍留在树里，文案判据会误命中 —— 有输入框就说明
用户正在评论/搜索面板上，这时不该替他滑走。控件的布尔属性不随版本改文案而变化，
比匹配「说点什么」这类提示语可靠。

支持的状态名（对应 `AccessibilityNodeInfo` 的布尔属性）：

| 名字 | 含义 |
|---|---|
| `editable` | 输入框 |
| `clickable` | 可点击 |
| `scrollable` | 可滚动 |
| `checkable` | 可选中控件（复选框/开关） |
| `selected` | 已选中 |
| `focused` | 已聚焦 |

另有一种判据类型 `nodeState`，语义是「树里存在该状态的节点 → 命中」：

```json
{"type": "nodeState", "anchor": {"state": "editable"}, "action": "none"}
```

### 5.2 `viewId` — 资源 ID

```json
{"type": "viewId", "anchor": {"any": ["ttlive_player_render_view"]}, "action": "swipeUp"}
```

对节点的 `viewIdResourceName` 做**后缀匹配**（`endsWith`），所以写 `ay0` 也能命中
`com.phoenix.read:id/ay0`。`any` 为空 → 永不命中。这是最稳的判据，但随目标 App 版本变化，需要维护。

### 5.3 `className` — 类名

```json
{"type": "className", "anchor": {"any": ["TextureView"], "maxPageTextLen": 24}, "action": "swipeUp"}
```

对节点 `className` 做**子串**匹配，`any` 里**任一**命中即可。
可选 `maxPageTextLen`：整页文案长度上限，**建议总是带上** —— 正剧播放器同样可能是 `TextureView`，
只有广告页才几乎没有文案。`any` 为空 → 永不命中。

> `contains` 在 `className` 上**不参与判定**（引擎只读 `any`），写了也不会报错，但规则不会命中。
> 官方红果规则曾经踩过这个坑：`playable-ad-texture` 写过 `contains`，等于一条永不触发的死规则，
> 2026.12.11.1 已改为 `any`。

### 5.4 `clickText` — 可点击文案

```json
{"type": "clickText", "anchor": {"any": ["跳过", "关闭"], "maxWidthRatio": 0.28, "maxHeightRatio": 0.10}, "action": "click"}
```

在节点的 `text` 或 `contentDescription` 含 `any` 任一项时，点击**该节点自身、或最多两层父节点里的可点击且可用（enabled）节点**
（文案常挂在 TextView 上，`clickable` 在外层容器）。

- 只能配 `action: "click"`，配别的动作整条丢弃（不替用户猜）
- `maxWidthRatio` / `maxHeightRatio`：命中节点相对屏幕的尺寸上限，缺省不限制。
  **建议总是写小值**（如 0.28 / 0.10），用来排除「整页创意容器」—— 点下去会进落地页或直播间
- 面积 ≥ 屏幕 60% 的节点一律不点（引擎护栏，见第 7 节）

### 5.5 `sparse` — 稀疏树兜底

```json
{"type": "sparse", "anchor": {"maxNodes": 50, "maxPageTextLen": 20}, "action": "swipeUp", "confirmMs": 800}
```

节点数少、文案几乎没有、且页面没有播放控件时成立。
`anchor` **必须同时给出** `maxNodes` 与 `maxPageTextLen`，缺一个就丢弃该条 —— 没有阈值的兜底等于
「任何页面都像广告」，比不生效危险得多。

这条应当**放在规则数组的最后**（按顺序求值，它就是兜底）；`confirmMs` 强烈建议 600–1000：广告切正剧的过渡帧只持续约 400ms。

### 5.6 `adBadge` — 广告角标

```json
{"type": "adBadge", "anchor": {"any": ["广告"], "region": "topRight"}, "action": "none"}
```

识别用，通常配 `action: "none"` 只做识别、不产生动作。

- 判定固定为「节点文案含**广告**二字」，`any` 目前不参与判定（保留字段与示例写法，兼容旧包）
- `region: "topRight"` 额外要求节点 `right > 屏幕宽 60%` 且 `top < 屏幕高 30%`
- `region` 取 `any` / `topLeft` 时等同不限区域；未知值按 `any` 处理并记警告

---

## 6. 动作（`action`）

| 值 | 含义 |
|---|---|
| `swipeUp` | 上滑一屏（网剧类广告页的标准划走动作；信息流里 = 下一条） |
| `swipeDown` | 下滑一屏 |
| `click` | 点击命中的节点（仅 `clickText`） |
| `back` | 系统返回 |
| `wait` | **不产生动作**：引擎视为「本条不命中」，继续看下一条 |
| `none` | **不产生动作**：同上，用来占位表达「这条只做识别」 |

`wait` / `none` 不是「记录日志的被动动作」——它们不会触发任何日志或统计。
倒计时窗口本身由护栏 3 处理（页面出现「N 秒 / NS」时任何滑动都被拒绝），不需要规则来「等」。

---

## 7. 引擎护栏：规则改不动

下面这些**写在 App 里，与规则包无关**。编号与 `RuleEngine` 的注释一致，顺序即求值顺序：

| # | 护栏 | 规则能否越过 |
|---|---|---|
| 0 | **开关闸门** —— `switch` 对应的开关关闭时整条跳过 | 否（开关就是给用户的） |
| 1 | **列表页** —— 文案含 搜索 / 首页 / 推荐 / 我的 / 历史 / 追剧 / 频道 / 榜单 任一，不触发任何动作 | `skipGuardrails: true` 可越过 |
| 2 | **正剧保护** —— 文案含 倍速 / 选集 / 暂停 / 播放 / 进度条 / 弹幕 / 评论 / 点赞 / 收藏 / 分享，或「第X集」，不触发任何动作 | `immediate: true` 或 `skipGuardrails: true` |
| 3 | **倒计时期间不滑动** —— 文案出现「数字 + 秒/s/S」时，所有 `swipe*` 一律拒绝（点击类不受影响） | 否 |
| 4 | **横屏只点按钮** —— 横屏下不允许任何滑动 | 否 |
| 5 | **过渡帧确认** —— 声明了 `confirmMs` 的规则必须条件持续成立才动作（`sparse-fallback` 除外，见第 4 节） | 否 |
| 6 | **限流** —— 单个订阅两次动作间隔 ≥ 1.5s、每分钟 ≤ 30 次，超限静默放弃本次动作 | 否 |

另外两道**在判据求值内部**、没有编号：

- `clickText`：命中节点面积 ≥ 屏幕 60% → 放弃点击（整页创意容器点了会进落地页）
- `sparse`：页面出现播放控件 → 不成立（兜底不能盖过正剧）

护栏 1、2 是按短剧 App 的词汇写的：抖音这类信息流 App 顶部必有「推荐 / 搜索」、侧边必有
「评论 / 分享」，套用会让规则永远不触发。所以给信息流规则显式打开 `skipGuardrails`；
代价是这两道护栏对那条规则失效，因此**信息流规则必须靠更硬的判据（`confirmMs` + 精确文案）自己保证精度**。

换句话说：**规则可以订阅，动作和护栏不可订阅。** 一份写得再激进的规则包，也做不到「在正剧页两秒滑一次」。

---

## 7.5 官方规则签名（sidecar）

官方源（随 App 打包、jsDelivr / raw 镜像）除规则包 JSON 外，还发布一个同名 `.sig` 文件，
内容为规则包**原始字节**的 ECDSA P-256 / SHA-256 签名的 Base64 文本。例如：

```text
rules/com.phoenix.read.json
rules/com.phoenix.read.json.sig
```

- 签名对象是文件的**原始字节**，不依赖 JSON 规范化，避免空格/字段顺序歧义。
- 验签公钥内置在 App（`core/rules` 的 `RuleSignature`），私钥只在发布流程持有、不入库。
- 官方源强制验签：`.sig` 下载失败或验签不过 → 该源被丢弃；全部官方源失败 → 沿用旧缓存。
- 内置 assets 规则同样带 `.sig`，APK 内验签失败 → 拒收（fail-closed，宁可不动作）。
- 信任状态分三态：`VERIFIED_OFFICIAL`（已验签官方）/ `UNVERIFIED`（未签名第三方）/ `INVALID`（签名无效）。
- **规则包里的 `signature` 字段不再作为可信凭据**：任何第三方写一行字段都不会显示「官方签名」。
- 第三方源允许未签名，可正常使用，但 UI 明确标注「未签名（第三方源）」。

**发布流程要求**：

1. 先定稿规则包 JSON（LF 换行，末尾换行固定），再对最终字节签 `.sig`；签名后**不得再改动规则包一个字节**（含空格/换行），否则验签失败。
2. `rules/` 与 `app/src/main/assets/rules/` 两份规则包与 `.sig` 必须逐字节一致；CI 应校验一致性。
3. `.sig` 在 `.gitattributes` 中标记为 binary，避免任何换行符转换或合并冲突破坏签名。
4. 官方源发布时，jsDelivr/raw 镜像需同时提供 `.json` 与 `.json.sig`；GitHub API 源不提供 sidecar，客户端会自动跳过该源。

---

## 8. 校验与失败处理

整包拒收（保留旧缓存，界面显示失败原因）：

| 情况 | 行为 |
|---|---|
| 拉取失败（网络 / 404 / 超时 / 非 2xx） | 沿用上一次成功缓存 |
| 超过 256 KB | 拒收 |
| 顶层不是 JSON 对象 / 缺 `schemaVersion` / `schemaVersion ≠ 1` | 拒收 |
| 缺 `name` / `package` / `version` / `rules` | 拒收 |
| `rules` 不是数组或超过 200 条 | 拒收 |
| `minAppVersion` 高于当前 App | 拒收（旧版 App 不会被新规则带崩） |

只丢单条（其余规则照常生效，日志与详情页记下被丢弃的 `id`）：

| 情况 | 行为 |
|---|---|
| 缺 `id` | 丢弃 |
| `type` 不支持 | 丢弃 |
| `action` 不支持 | 丢弃 |
| `clickText` 配了非 `click` 的动作 | 丢弃 |
| 缺 `anchor` | 丢弃 |
| `sparse` 缺 `maxNodes` 或 `maxPageTextLen` | 丢弃 |
| `anchor.regex` 里有编译不过的正则 | 丢弃整条（否则会静默永不命中） |
| `switch` 指向未声明的开关 | 清空 `switch`，规则保留 |

只警告、整包照收：`version` 不是点分数字；`anchor.region` 是未知值（按 `any` 处理）。

任何一次失败都不会让 App 停止工作 —— 最坏情况是沿用上一次的规则。

---

## 9. 版本

- `schemaVersion: 1` —— 本文档
- 新增判据类型或改变既有语义 → `schemaVersion` 升为 2，且 App 必须同时支持 1 和 2
- 仅新增可选字段 → 不升版本，旧 App 忽略未知字段即可
