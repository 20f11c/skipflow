<div align="center">

# ⏭️ SkipFlow

**广告划走，下一集自动续上。**

规则驱动的 Android 无障碍自动化工具 —— 本机判定、不上传界面内容。
内置红果与抖音规则，装好就能用；引擎本身不绑定任何应用。

[![下载 APK](https://img.shields.io/badge/APK-1.0.22-007AFF?style=for-the-badge&logo=android&logoColor=white)](https://github.com/20f11c/skipflow/releases/latest)
[![官网](https://img.shields.io/badge/Website-20f11c.github.io%2Fskipflow-5856D6?style=for-the-badge&logo=github&logoColor=white)](https://20f11c.github.io/skipflow/)

[![CI](https://github.com/20f11c/skipflow/actions/workflows/android.yml/badge.svg)](https://github.com/20f11c/skipflow/actions/workflows/android.yml)
[![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Compose](https://img.shields.io/badge/Compose-BOM_2025.06-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![License](https://img.shields.io/badge/License-MIT-green)](LICENSE)

</div>

**官网 <https://20f11c.github.io/skipflow/>** —— 一页看完全部：支持的应用、护栏、安装方式。

<div align="center">

| 免 Root | 本地判定 | 开源 MIT | 应用内更新 |
|:---:|:---:|:---:|:---:|
| 只用系统无障碍 | 界面内容不上传 | 自由使用与修改 | 进度条 + 自动拉起安装 |

</div>

---

## 简介

Android 的自动化边界一直卡在「其它 App 的界面碰不到」。无障碍服务是唯一能拿到界面节点树、也能派发手势的正规通道，「SkipFlow」就是把这条路做成通用引擎：

- **引擎不绑定应用**：一次判定 = 读到的节点树 + 一份规则包。规则里写清「看到什么文案 / 控件就做什么动作」。
- **规则是数据不是代码**：App 按 URL 拉取 JSON，校验后缓存；失败沿用上次缓存，再失败回退内置规则。动作与安全护栏永远在本机代码里，远程规则改不动。
- **当前内置规则**解决短剧场景：片尾自动上滑下一集、跳过开屏/插屏/信息流广告。要适配别的应用，写一份新规则包即可，不用改 App。

> 一个踩过的坑：广告 SDK 会把浮层标记为「对无障碍不重要」，必须在 `accessibility_service_config.xml` 里带上 `flagIncludeNotImportantViews`，否则那些视图在节点树里**根本不存在**——早期版本据此错误地得出「无障碍读不到广告」的结论。

## 支持的应用

规则包是数据，适配一个应用 = 写一份规则包（格式见 [docs/rules-schema.md](docs/rules-schema.md)）。仓库内置并随 App 打包两份：

| 应用 | 包名 | 规则包 | 版本 | 覆盖场景 |
|---|---|---|---|---|
| 红果免费短剧 | `com.phoenix.read` | [rules/com.phoenix.read.json](rules/com.phoenix.read.json) | `2026.12.11.2` | 片尾自动上滑下一集；开屏 / 插屏 / 信息流广告、直播带货卡划过 |
| 抖音 | `com.ss.android.ugc.aweme` | [rules/com.ss.android.ugc.aweme.json](rules/com.ss.android.ugc.aweme.json) | `2026.12.11.3` | 信息流广告、带货视频、直播推荐卡上滑划过（两个开关默认打开：「划走直播推荐」「划走带货视频」） |

- 抖音的两个开关可在「订阅 → 详情」里单独关闭；自己点进直播间看的时候怕被划走，关掉「划走直播推荐」即可。
- 表里没有的应用就没有官方规则：引擎不认应用名，只认「节点树 + 规则包」，自己写一份对应的 JSON 就能接（包名由规则包里的 `package` 决定）。

## 功能

| | 功能 | 说明 |
|:---:|---|---|
| 🎬 | **片尾自动续播** | 一集结束出现「继续观看」就上滑，不等倒计时 |
| 🚫 | **广告跳过** | 开屏 / 插屏 / 信息流 / 直播带货卡，识别后划过 |
| 📱 | **抖音也适用** | 带货视频、直播推荐卡可划过；开关可单独关，自己看直播不受影响 |
| 🛡️ | **七道安全护栏** | 包名闸门、正剧保护、面积阈值、倒计时、限流等写死在引擎里 |
| 🔄 | **规则可订阅** | 两条官方规则内置；第三方 `https://` JSON 即填即用，失败自动回退缓存 |
| ⬇️ | **应用内更新** | 实时进度条、可取消、完成自动拉起安装界面 |
| 🔬 | **无障碍采集器** | 独立 App，点悬浮条抓取广告那一屏的节点树，先标注再找特征 |
| 📋 | **本机日志** | SQLite 存储，可搜索 / 筛选 / 复制 / 分享 |
| ☕ | **赞赏支持** | 完全自愿，二维码内置离线可用，不影响任何功能 |

完整讲讲几个重点：

- **规则引擎**：文本 / viewId / className / 正则 / 稀疏树等多种判据，命中才执行上滑、点击等动作。动作与安全护栏永远在本机代码里，远程规则改不动。
- **检查与更新分离**：「检查」只报告有新版本、不偷偷覆盖；三条源（jsDelivr / raw / GitHub API）并发拉取、按版本取最新。规则包版本号用日期格式 `YYYY.MM.DD`，同日多次更新追加 `.2`、`.3`。
- **采集器**（源码 [`capture/`](capture/)）：悬浮条可拖动、长按收起，点击有边框跑圈动画与触感反馈；数据写到 `Download/DSH-Go/capture/`，详见下方章节。

## 使用

支持 Android 7.0+（`minSdk 24`）。SkipFlow 本体不截图、不申请截图权限，判定只读无障碍节点树。

1. 装好后打开 App，首页会提示「已暂停」。
2. 点状态卡 → 或 设置 → 无障碍 → 「SkipFlow」，打开无障碍服务。
3. 返回首页，状态卡显示「正在续播」即生效。
4. 设置里打开「后台运行」（忽略电池优化）与通知，否则部分系统会冻结服务、收不到界面事件。

首页只回答一个问题：**现在生效吗**。点状态卡可直接跳到无障碍设置。

## 规则订阅

规则包格式见 [docs/rules-schema.md](docs/rules-schema.md)。官方源是仓库里的两份规则包：[红果](rules/com.phoenix.read.json)、[抖音](rules/com.ss.android.ugc.aweme.json)。**两条都随 App 打包并自动订阅，开箱即用，不用手动加地址**；首次安装没联网时也能用内置规则跑起来。

| 项 | 说明 |
|---|---|
| 主源 | jsDelivr 镜像 `cdn.jsdelivr.net/gh/20f11c/skipflow@main/rules/<包名>.json`（红果、抖音各一份） |
| 备源 | GitHub raw（国内多数网络不可达，仅作兜底） |
| 第三方源 | 任意 `https://` 开头的 JSON，无需签名 |
| 失败处理 | 沿用上次缓存 → 回退内置规则，界面显示失败原因并可就地重试 |

订阅页每行只显示「名字 + 状态」（生效中 / 已停用 / 更新失败），版本、包名、签名收在详情页的「高级信息」里。规则包版本号用日期格式 `YYYY.MM.DD`，同一天多次更新追加 `.2`、`.3`。实测分析见 [抖音广告特征报告](docs/douyin-feature-report.md)。

## 无障碍数据采集器

写规则的前提是知道「广告那一屏无障碍到底读到什么」。`capture/` 是一个独立 App（包名 `com.skipflow.capture`），只做采集，不参与 SkipFlow 的自动化：

1. 打开采集器，开启无障碍服务，选择要采集的应用（空白名单不采集任何内容），打开「标注悬浮条」（需要「显示在其他应用上层」授权）。
2. 打开目标应用正常刷，需要标注时点悬浮条上的「广告」或「非广告」。
3. 采集器按 V4 运行时协议自动监测界面变化：事件与定时检查进入单一可取消调度器，分层变化检测（结构 / 语义 / 动态 / 无变化）决定保存策略，只对可见节点比较，忽略节点坐标抖动、离屏预加载节点和音源展示文字；**只有可见内容变化才写入（无变化不写，也不做周期心跳补写）**；规则判断复用主应用的共享规则核心和同一份规则包（`core/rules` + `app/src/main/assets/rules`），命中广告规则时保存 Snapshot 并追加 `source=rule` 的 `ad` Label，未命中只保存 Snapshot。悬浮窗有「广告」和「非广告」两个按钮，用于补标规则漏判或误判；点任一按钮后，同 Scene、同可见文本、前后时间窗（默认 5 分钟，可在采集器设置）内的自动快照会追加相同结论的 `source=manual_timeline` Label（人工优先于时间线回填，时间线回填优先于规则标签），不需要再点结束。数据写到 `Download/DSH-Go/capture/`：
   - `snapshots-YYYY-MM-DD.jsonl`：一行一个 Snapshot（schemaVersion=3 兼容格式 + `collectorProtocolVersion=4` 可选元数据），含 sceneId、seq、windowId、roots、完整节点树，以及 `captureReason`、`changeFlags`、`baselineSnapshotId`、`signatureVersion`、`snapshotPolicyVersion`。
   - `scenes-v3-YYYY-MM-DD.jsonl`：每个 Scene 一条最终实体，运行中状态变化只覆盖该实体，不再追加重复状态行。
   - `labels-v3-YYYY-MM-DD.jsonl`：追加式 Label V3，支持页面级（`ad` / `not_ad` / `uncertain`）、时间段 Segment、节点级和 Scene 备注；修订用 `supersedesLabelId` 保留历史。`source` 区分 `manual`（人工点击）、`rule`（规则自动命中）和 `manual_timeline`（手动补标后的时间线回填）；手动结论优先，规则不会覆盖人工的 `not_ad`，便于训练时筛选。
   - `content-sessions-YYYY-MM-DD.jsonl`：可选的派生 ContentSession 关联（不产生广告标签，内容身份不确定时 contentId 为空）。
   - `metrics-YYYY-MM-DD.jsonl`：按分钟聚合的 V4 指标：事件合并、调度任务、资格拒绝原因、自动/手动快照保存数、失败原因、检查耗时 P50/P95/P99、写入与资源占位（平台不可得时为 null）。
   - `miss-YYYY-MM-DD.jsonl`：读不到节点时的诊断。
4. 旧版 `nodes-*` / `scenes-*` / `labels-*` V2 数据保留不混写；用 `ml/migrate_v2.py` 显式迁移，再用 `ml/dataset_builder.py` 校验、脱敏、去重和按 Scene/ContentSession 分组生成数据集（运行时协议见 [采集器 V4 规范](docs/collector-v4-spec.md)，标签语义见 [采集器 V3 规范](docs/collector-v3-spec.md)）。

悬浮条有「广告」「非广告」两个按钮：点击后有边框跑圈动画（抓取中）、成功闪绿 + 两下快震、失败闪红 + 抖动 + 一下长震；可拖动、长按收起。悬浮条同时显示今日统计（规则 / 手动 / 时间线回填 / 广告合计），主界面提供同样的完整统计。写入失败会明确提示，不会显示虚假的标注成功。

### 采集数据与训练资料

- 当前公开采集样本（2026-12-18）：[skipflow-capture-2026-12-18.zip](https://github.com/20f11c/skipflow/releases/download/data-2026-12-18/skipflow-capture-2026-12-18.zip)，校验清单见 [skipflow-capture-2026-12-18.manifest.json](https://github.com/20f11c/skipflow/releases/download/data-2026-12-18/skipflow-capture-2026-12-18.manifest.json)。
- 数据集与训练方案（按本轮实现重构）：[AI 数据集与训练方案](docs/ai-dataset-and-training.md)；端到端流程见 [AI 全流程规范](docs/ai-pipeline-spec.md)，模型与推理边界见 [AI 模型架构规范](docs/ai-model-architecture.md)。
- 采集数据含完整界面节点文本与公开视频作者/商家文案；已做手机号/邮箱模式检查，上传或再分发前仍请按隐私要求复核。

## 安全护栏

这些在引擎代码里，规则包改不动：

| 护栏 | 行为 |
|---|---|
| 包名闸门 | 只在前台是已订阅包名时判定 |
| 超大点击目标不点 | 面积 ≥ 屏幕 60% 的可点节点通常是整页广告容器，点了会进落地页 |
| 正剧保护优先 | 页面出现播放控件或集数文案时，广告动作一律不执行 |
| 倒计时等待 | `3s` 之类的倒计时窗口内不动作 |
| 横屏只点不划 | 横屏读不到文字，宁可不动 |
| 限流 | 单订阅 ≤1 次 / 1.5 秒、≤30 次 / 分钟，超限暂停并记日志 |
| 未知页面不动 | 没有命中规则就不执行任何手势 |

## 工作原理

```mermaid
flowchart LR
    A[界面事件 / 3 秒看门狗] --> B[遍历无障碍节点树<br/>含被标记为「不重要」的浮层]
    B --> C{规则引擎匹配<br/>文本 / viewId / 类名 / 正则}
    C -->|命中| D{七道护栏<br/>放行?}
    C -->|未命中| E[内置规则兜底]
    D -->|是| F[上滑 / 点小按钮]
    D -->|否| G[什么都不做]
    E --> F
    style F fill:#34C759,color:#fff
    style G fill:#8E8E93,color:#fff
```

判定全在本机：一次判定 = 当前节点树 + 一份规则包，不访问任何第三方服务端接口。

## 项目结构

```text
core/rules/              纯 Kotlin 规则核心（版本比较、规则包解析、节点求值，含 JVM 单测）
app/                     Android 客户端（Kotlin + Compose）
  accessibility/         无障碍服务、检测编排、看门狗、广告上滑链/橙条探测/横屏分类、节点树读取
  rules/                 规则拉取/缓存、匹配引擎适配、订阅持久化、开关、统计（解析与求值在 core/rules）
  ui/                    RootApp 导航外壳 + AppRoutes/AppActions + 各页面分包
  ui/theme/              设计令牌（颜色、字阶、形状、间距）
  ui/kit/                通用组件（Screen/Card/ListRow/Switch/Sheet…）
  ui/home/ subscribe/ settings/ components/   首页 / 订阅 / 设置诊断日志 / 通用业务组件
  updater/               应用内更新：检查 Release、带进度下载、拉起安装
capture/                 无障碍数据采集器（独立 App，悬浮条标记 + 节点树落盘）
rules/                   官方规则包（红果、抖音）
site/                    官网单页（GitHub Pages，纯静态、无构建）
scripts/release_notes.py 从 CHANGELOG 提取发行说明
CHANGELOG.md             正式版发行说明（CI 发布时读取）
docs/rules-schema.md     规则包标准
docs/architecture.md     当前模块划分、依赖方向与测试命令
docs/douyin-feature-report.md  抖音广告特征实测（100 屏标注数据）
docs/assets/             赞赏码等图片
```

## 从源码构建

```bash
# 需要 JDK 17–21、Android SDK 36
gradle :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> JDK 25 会让 Kotlin 2.2.0 在 `JavaVersion.parse` 崩溃（`What went wrong: 25.0.3`）。
> CI 用 JDK 17 + Gradle 8.14.3：推 `main` 构建正式版并发布 `v版本名+versionCode` release；推 `dev` 构建调试包并覆盖滚动 `debug` release（附带采集器 APK）。

## 开发与调试

```bash
adb logcat -s SDA11y:V DramaDetector:V SDRuleEngine:V
# 采集器（独立 App）单独看：
adb logcat --pid=$(adb shell pidof com.skipflow.capture)
```

- **版本号**：改版本号编辑 `app/build.gradle.kts` 顶部的版本常量，版本显示在 设置 → 版本。发布说明见 [CHANGELOG.md](CHANGELOG.md)。
- **深链直达**（调试版）：`--es screen devlog|a11y|subscribe|settings`。
- **不要用 `uiautomator dump` 观察本 App**：它走 UiAutomation，会抢占并踢掉无障碍连接，看到的是假「未连接」。
  `adb shell am force-stop <包名>` 也会把无障碍服务从系统设置里摘掉，需重新开启。

## 已知限制

- 引擎不绑定应用，**官方规则目前覆盖红果免费短剧（`com.phoenix.read`）与抖音（`com.ss.android.ugc.aweme`）**；其它应用需要自己或第三方提供规则包。抖音规则基于 100 屏人工标注数据重写，直播推荐卡占标记的 84%；「划走直播推荐」「划走带货视频」两个开关默认打开，自己点进直播间看时关掉前者。
- 部分系统（ColorOS / MIUI 等）会冻结后台服务，需允许「后台运行」，否则约 10–20 秒收不到事件。
- 颜色纯度不能作判据：同一橙色按钮 `adb screencap` 纯度 0.998，App 内 `takeScreenshot` 仅 0.68（Display P3 vs sRGB），只能用几何判据。
- 只有本机判定，不访问任何服务端接口。

## 常见问题

**只能用于短剧 App 吗？**
不是。引擎只认「节点树 + 规则」：只要无障碍能读到界面，就能写规则接入——视频、阅读、签到、任何「看到某段文字就做某个动作」的重复操作都可以。短剧续播只是内置的第一套规则。

**为什么一定要开无障碍？**
要在别的 App 里读界面、执行手势，Android 上只有无障碍服务能做到，普通 App 无法读取其它应用界面。

**会不会误点到广告？**
不会。引擎只执行「上滑」或「点小按钮」两种动作，且先用包名、正剧保护、面积、倒计时等多重护栏过滤；未命中规则时不动。

**装完为什么没反应？**
先看首页状态卡与 设置 → 无障碍与运行状态：服务未连接、后台被冻结、目标 App 未安装，都会在那里显示。

**会自动更新规则吗？**
会。启动和手动检查时拉取；「检查」只报告有新版本、不偷偷覆盖，你点更新才落盘；失败沿用缓存，可在订阅详情里「立即检查更新」或就地「重试」。

**App 本身怎么更新？**
正式版检查 GitHub Release 的 latest；调试版检查滚动 `debug` release。发现新版后应用内下载（有进度条、可取消），下载完自动拉起安装界面，最后一步「确认安装」由你点。Android 不允许普通 App 静默安装，所以到不了完全无人值守。

**会上传我的数据吗？**
不会。判定全在本机，只从你配置的 URL 拉取规则 JSON；日志只存在本机。

## 贡献

欢迎 Issue 与 PR：

- 反馈误判：请附 设置 → 运行日志 里对应时间段的日志（复制时注意脱敏）。
- 新增规则：改 `rules/*.json` 并附上真机验证说明。
- 改代码：保持 `gradle assembleDebug` 可编译，改动请顺带 +0.0.1。

## 致谢

检测策略与阈值参考了 [ad-auto](https://github.com/clarithromycine/ad-auto)，移植与差异见 [NOTICE.md](NOTICE.md)。

## 免责声明

本工具仅供个人自用，仅在本机做 UI 自动化，不访问第三方 App 的服务端接口。
自动化操作可能违反第三方用户协议；请勿用于售卖、代充或商业分发。使用本工具产生的一切后果由使用者自行承担。

## 赞赏

如果这个工具帮你省了点时间，可以请作者喝杯咖啡。**完全自愿，不影响任何功能。**

<img src="docs/assets/wechat-reward.png" alt="微信赞赏码" width="260">

## 许可

[MIT](LICENSE) —— 可以自由使用、修改、分发（包括商用），只需保留版权声明。

上方免责声明与 MIT 的 `AS IS` 条款共同构成责任限制：许可授予使用自由，
免责声明说明本工具仅在本机做 UI 自动化、可能违反第三方服务条款、后果由使用者自行承担。
免责声明限制的是作者责任，不构成对你使用权的额外限制。
