# SkipFlow 架构

本文记录 2026-12 结构化重构后的模块边界。目标是在 `:app` 内部做出清晰分层，
不改变任何运行时行为（判定阈值、规则语义、无障碍触发条件均保持原样）。

## 模块与依赖方向

```text
app ──► core:rules
```

- `core/rules`：纯 Kotlin/JVM，不依赖 Android 或 Compose。
  - `RuleModels.kt`：规则包数据模型（`RuleSpec`、`RulePackage`、`RuleSwitch` 等）。
  - `Version.kt`：点分版本比较。
  - `RuleEvaluator.kt`：纯节点匹配器（`RuleNode` 抽象 + `PageContext`）。
  - 单测：`VersionTest`、`RuleEvaluatorTest`。
- `app`：Android 客户端，按职责分包，不再有集中式大文件。

## 规则链路

```text
RuleStore（订阅/拉取/缓存/版本择优）
  └─ RuleFetcher（候选源、限长下载）
  └─ RuleCache（磁盘缓存、安全文件名、校验和）
  └─ RuleParser（JSON → RulePackage，整包/单条合法性）
RuleEngine（守卫、确认时长、限速/冷却）
  └─ RuleEvaluator（core:rules，纯匹配）
  └─ AndroidRuleNode（AccessibilityNodeInfo 适配）
DramaDetector（内置兜底 + 规则引擎 + 横屏/橙条/上滑链策略）
```

## 无障碍层

- `AutoPlayAccessibilityService.kt`：服务生命周期、事件入口、动作执行。
- `DramaDetector.kt`：检测策略编排与调度（看门狗、防抖、冷却、用户手势暂停）。
- `AccessibilityTreeReader.kt`：窗口/包名/屏幕区域查询与节点树采集（带节点上限与回收）。
- `AdSwipeChain.kt`：广告连续上滑链纯状态机（间隔、次数、时间预算、重置）。
- `LandscapeAdClassifier.kt` / `LandscapeAdProbe.kt`：横屏广告页判定与跨轮确认。
- `LandscapeAdClassifier` 与 `AdSwipeChain` 时间由调用方传入，可直接单测。

## UI 层

- `MainActivity.kt`：只负责主题外壳、系统栏样式与把 Intent 入口交给 `RootApp`。
- `ui/RootApp.kt`：根组合函数，持有页面导航、更新下载、弹窗与系统状态；
  订阅状态和动作委托给 `SubscriptionController`。
- `state/SubscriptionController.kt`：订阅与规则源的单一状态入口（加载、检查/更新、
  启用/自动更新、置顶、功能开关、添加/编辑、恢复官方源、一次性 toast/回调）；
  内部使用 `RuleStore`、`RuleEngine`、`RuleSwitchStore`。
- `ui/AppRoutes.kt`：路由字符串 ↔ Tab/页面映射（纯函数）。
- `ui/AppActions.kt`：通用 UI 动作辅助函数。
- `ui/kit/V3.kt`：Bento 设计系统容器（`V3Container`、`V3Card`、`V3SectionLabel`、
  `BrandMark`、`SourceIcon`、`CircleIconButton`、`ClickableToggle`、`V3Notice`、`V3Footnote`）。
- `ui/components/`：通用业务组件（更新下载横幅等）；`components/source/SourceComponents.kt`
  统一来源状态判定、元信息格式化和跨页 `CompactSourceRow`。
- `ui/Overlays.kt`：浮动 Dock 底部导航（64dp 药丸、选中态胶囊）。
- `ui/home/HomeScreen.kt`：Bento 首页（Hero 控制卡、今日跳过/平均响应/7 天趋势/权限、
  我的应用磁贴、最近活动）。
- `ui/subscribe/SubscribeScreen.kt`：按来源数量自适应展示——≤4 用磁贴网格，5–8 用常驻列表，
  >8 用概览 + 「全部来源」管理页；支持置顶来源作为主卡。卡片组件在 `SubscribeComponents.kt`。
- `ui/subscribe/SourceManagerScreen.kt`：全部来源管理（搜索、全部/生效中/已停用筛选、
  多选批量开关与检查、单项置顶/入口）。
- `ui/subscribe/SubscribeDetailScreen.kt`：订阅详情（规则包主卡、功能开关、规则与设备、置顶/移除）。
- `ui/settings/SettingsScreen.kt`：外观分段、2×2 Bento 状态磁贴（诊断/更新/规则/已适配应用）与折叠关于卡；
  分段/磁贴/设置行等私有组件在 `SettingsComponents.kt`。
- `ui/theme/`：设计令牌（`Palette`、`GradientTokens`、`AppType`、`AppShape`、`AppSpace`）。
  主卡与来源主卡的渐变统一走 `Palette.hero` / `Palette.sourceHero`。
- 界面文案统一放在 `res/values/strings.xml`（按页面分组：`subscribe_*`、`source_*`、`mgr_*`、
  `detail_*`、`settings_*`、`diag_*`、`log_*`、`add_*`、`rules_*`、`common_*`）；
  `ui/` 下的 Compose 页面已不再硬编码中文文案。规则包数据中的 `label`/`description`
  与用于匹配的 `exclude`/`excludeState` 属于数据，不在资源化范围内。

## 构建与测试

```bash
# 依赖 JDK 17+ 与 Android SDK 36；AGP 9.5.3 需要 Gradle 9.6+
gradle :core:rules:test :app:testDebugUnitTest
gradle :app:assembleDebug
```

当前单测覆盖：版本比较、规则求值（整包/单条/开关/守卫/确认时长/限速）、
广告上滑链状态机、规则缓存读写与安全文件名、规则候选源推导、规则解析。
真机无障碍链路（节点匹配、横屏识别、广告上滑）需要在设备上冒烟验证。
