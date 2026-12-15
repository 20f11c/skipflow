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
- `ui/RootApp.kt`：根组合函数，持有页面导航、订阅刷新、更新下载与弹窗状态。
- `ui/AppRoutes.kt`：路由字符串 ↔ Tab/页面映射（纯函数）。
- `ui/AppActions.kt`：通用 UI 动作辅助函数。
- `ui/components/`：通用业务组件（图标、更新下载横幅）。
- `ui/home|subscribe|settings/`：各业务页面。
- `ui/kit/`、`ui/theme/`：设计系统通用组件与令牌。

## 构建与测试

```bash
# 依赖 JDK 17+ 与 Android SDK 36；AGP 9.5.3 需要 Gradle 9.6+
gradle :core:rules:test :app:testDebugUnitTest
gradle :app:assembleDebug
```

当前单测覆盖：版本比较、规则求值（整包/单条/开关/守卫/确认时长/限速）、
广告上滑链状态机、规则缓存读写与安全文件名、规则候选源推导、规则解析。
真机无障碍链路（节点匹配、横屏识别、广告上滑）需要在设备上冒烟验证。
