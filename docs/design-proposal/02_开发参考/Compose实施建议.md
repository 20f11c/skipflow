# Jetpack Compose 实施建议

> 以下是建议的实施方向。具体 API、模块位置、状态流和持久化方式必须先核对当前分支源码，不应仅凭本提案直接改动。

## 1. 先做源码盘点

开发前建议检查：
- `app/ui/theme/` 当前 ColorScheme、Typography、Shapes 与主题入口。
- `app/ui/kit/` 当前 Screen、Card、ListRow、Switch、Sheet 等组件。
- 各页面状态由 ViewModel、Repository 还是本地状态提供。
- 主题偏好是否已有 DataStore/Preferences 存储。
- 主 App 与 capture 独立 App 是否共用或复制主题资源。
- 当前 Material 版本与 Compose BOM。

输出一份简短盘点：可复用、需调整、缺失、潜在破坏性改动。

## 2. 主题模型建议

推荐使用枚举或等价语义模型：
- `SYSTEM`
- `DARK`
- `LIGHT`

避免用单个 Boolean 表示主题，因为 Boolean 无法表达系统跟随。

Compose 入口可按当前项目架构实现类似逻辑（伪代码，仅示意）：

```kotlin
enum class ThemeMode {
    SYSTEM, DARK, LIGHT
}

@Composable
fun SkipFlowTheme(
    themeMode: ThemeMode,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }

    val colorScheme = if (darkTheme) {
        skipFlowDarkColorScheme()
    } else {
        skipFlowLightColorScheme()
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = SkipFlowTypography,
        shapes = SkipFlowShapes,
        content = content
    )
}
```

实际项目可能已经有 `AppTheme` 或其他封装，应优先扩展现有入口，不要平行创建第二套主题系统。

## 3. Design Tokens

建议集中定义：
- 颜色：Light/Dark ColorScheme。
- 字体：Typography。
- 形状：Shapes。
- 间距：统一 spacing 常量或 CompositionLocal（按现有项目习惯选择）。
- 组件：按钮、卡片、列表项、状态标签、空状态、错误提示。

避免在业务页面直接写 `Color(0xFF...)`。但不要为了“完全 token 化”引入过度抽象；简单且稳定的 token 层即可。

## 4. 状态驱动 UI

首页、订阅和诊断应尽量由现有业务状态驱动：
- UI 不应自行猜测无障碍是否可用。
- 不应通过动画计时器推断服务存活。
- 不应把“订阅启用”直接映射成“当前正在执行”。
- 对未知状态保留中性展示。

如果现有 ViewModel 已提供状态流，优先使用现有状态流；新增 UI 状态应与业务状态分层。

## 5. 主题偏好持久化

若当前没有主题偏好，可评估使用项目已有持久化方案（例如 Preferences DataStore）。实施前检查项目依赖与架构，避免为了主题引入重复存储框架。

建议：
- 存储字符串/枚举值。
- 对未知或损坏值回退 `SYSTEM`。
- 旧版本缺失值按评审决定迁移。
- 主题更新只影响 Compose UI，不触发服务重启。

## 6. Logo 资源接入

`03_品牌资源/` 中的 PNG 是设计提案资产，不是现成的 Android Studio patch。
- 先由维护者批准 Logo 及授权/署名方式。
- 依据现有 `mipmap` / `drawable` 资源结构生成适配资源。
- Adaptive Icon 前景、背景、monochrome 图层分别验证。
- 检查 Android 版本、图标遮罩、安全区与启动器显示。
- 不要直接把 1024px 预览图当作所有设备的唯一资源。

## 7. 建议实施阶段

### Phase 0：评估（不改业务）
- 盘点现有主题与组件。
- 确认主题默认值。
- 对现有页面截图并建立回归基线。
- 估算影响模块。

### Phase 1：设计系统
- 完成浅色/深色 ColorScheme。
- 主题模式持久化与系统跟随。
- 统一 Typography、Shapes、Spacing。
- 改造通用组件并验证页面兼容。

### Phase 2：首页
- 调整状态信息层级。
- 保留所有现有状态与入口。
- 覆盖无障碍未连接、暂停、运行中、异常等状态。

### Phase 3：订阅
- 列表和详情视觉升级。
- 保留 URL 添加、校验、更新和缓存行为。

### Phase 4：日志、诊断、设置
- 提升筛选与状态可读性。
- 保留原有数据和系统跳转。

### Phase 5：采集器与收尾
- 评估独立采集器是否需要同步品牌样式。
- 做多设备、主题、无障碍与性能回归。

## 8. 风险控制

- UI PR 与自动化引擎 PR 尽量分离。
- 不改规则执行代码和安全护栏。
- 不在主题切换时重建 AccessibilityService。
- 不修改日志 schema，除非另立需求。
- 不改变订阅网络请求和更新确认语义。
- 每个阶段可独立回滚。
- 先做截图对比和功能回归，再合并。

## 9. 粗略工作量（需源码评估后修订）

| 阶段 | 预估 | 备注 |
|---|---:|---|
| 源码盘点与设计确认 | 0.5–1.5 人日 | 取决于现有组件成熟度 |
| 主题与基础组件 | 1–3 人日 | 含持久化与切换测试 |
| 首页 | 1–2 人日 | 状态分支越多工作量越高 |
| 订阅页与详情 | 1–3 人日 | 不含规则业务逻辑重写 |
| 日志、诊断、设置 | 2–4 人日 | 取决于页面数量与状态复杂度 |
| 回归与修正 | 1–3 人日 | 多设备、主题、TalkBack |

以上只是规划区间，不是对当前代码库的实际工时承诺。开发者完成源码盘点后应重新估算。
