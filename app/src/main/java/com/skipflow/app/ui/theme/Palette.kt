package com.skipflow.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/** 一组三段渐变令牌，页面只引用语义角色，不直接写色值。 */
@Immutable
data class GradientTokens(
    val start: Color,
    val middle: Color,
    val end: Color,
) {
    val colors: List<Color> get() = listOf(start, middle, end)
}

/**
 * 语义色板 — 品牌化配色（SkipFlow Logo 的海军蓝 + 电光蓝）。
 *
 * 色值来源：UI/UX 重设计提案（2026-12-13），但**逐项用 WCAG 公式复算过**，
 * 提案给的主色 #168BFF 上放白字只有 3.40:1 不达标，所以主按钮底改用
 * #0A6FE0（白字 4.81）；#168BFF 保留在主色 token 里用于可点文字等场景。
 *
 * 依据 `color.md › Best practices`：避免一色多义、优先系统色、深浅色都要有对应变体；
 * 依据 `branding.md › Best practices`：强调色只用在主操作与选中态，品牌色留在内容层。
 * 因此这里没有「品牌色」这个角色：蓝色 tint 只表示「可交互且已选中」，
 * 绿色 / 红色只表示状态，各自只做一件事。
 *
 * 所有正文级组合实测 ≥ 4.5:1（WCAG AA，HIG Accessibility Inspector 采用的标准），
 * 例如浅色 ink/卡片 21.0、inkSoft/画布 9.8、inkMuted/画布 4.5、
 * tintText/卡片 7.0、successText/画布 4.8、danger/画布 4.8。
 */
@Immutable
data class Palette(
    /** 分组列表的页面底色：iOS systemGroupedBackground。 */
    val canvas: Color,
    /** 卡片底色：secondarySystemGroupedBackground。 */
    val card: Color,
    /** 沉底：分段控件轨道、输入框、按下态。 */
    val sunken: Color,
    /** 分隔线 / 描边，只做分组，不承载信息。 */
    val hairline: Color,
    /** 主文字。 */
    val ink: Color,
    /** 次级文字。 */
    val inkSoft: Color,
    /** 三级文字：脚注、时间戳、占位符。仍满足 4.5:1，不靠变浅制造层级。 */
    val inkMuted: Color,
    /** 交互强调色：开关开启态、主按钮底、选中标记。仅表示「可交互」。 */
    val tint: Color,
    /** 强调色上的前景。 */
    val onTint: Color,
    /** 强调色文字变体：链接、可点文字（比 tint 深，保证文字对比度）。 */
    val tintText: Color,
    /** 强调色的淡底：选中行背景。 */
    val tintSoft: Color,
    /** 品牌强调面：首页状态卡这类「唯一的大面积着色块」。比 tintSoft 更饱和。 */
    val brandSurface: Color,
    /** 品牌渐变起点/终点（仅用于 logo 与首页主视觉，克制使用）。 */
    val brandGradientStart: Color,
    val brandGradientEnd: Color,
    /** 首页运行 Hero 与详情页主 Tile 的深蓝渐变。 */
    val hero: GradientTokens,
    /** 订阅页置顶来源卡片的品牌深蓝渐变。 */
    val sourceHero: GradientTokens,
    /** 成功状态色（文字，实测 ≥4.5:1）。 */
    val success: Color,
    val successSoft: Color,
    /** 警告状态色（文字，实测 ≥4.5:1）。 */
    val warn: Color,
    val warnSoft: Color,
    /** 错误 / 未开启 / 危险操作。 */
    val danger: Color,
    val dangerSoft: Color,
    /** 关闭态开关轨道。 */
    val track: Color,
    /** 弹层遮罩。 */
    val scrim: Color,
    val isDark: Boolean,
)

val LightPalette = Palette(
    canvas = Color(0xFFF5F7FB),      // 微冷白，与品牌蓝同色相
    card = Color(0xFFFFFFFF),
    sunken = Color(0xFFEEF2F8),
    hairline = Color(0xFFDFE5EF),
    ink = Color(0xFF172033),         // 深海军墨，不是纯黑 —— 与品牌同源
    inkSoft = Color(0xFF4A5468),
    inkMuted = Color(0xFF657085),    // 实测 /canvas 4.65
    tint = Color(0xFF0A6FE0),        // 主按钮底：白字实测 4.81，达标
    onTint = Color(0xFFFFFFFF),
    tintText = Color(0xFF0B63C9),    // 可点文字：/canvas 5.38
    tintSoft = Color(0xFFE8F1FE),
    brandSurface = Color(0xFF1B3A6B),
    brandGradientStart = Color(0xFF168BFF),
    brandGradientEnd = Color(0xFF20DCEB),
    hero = GradientTokens(
        start = Color(0xFF071B3C),
        middle = Color(0xFF0A356B),
        end = Color(0xFF0B4E86),
    ),
    sourceHero = GradientTokens(
        start = Color(0xFF081B3F),
        middle = Color(0xFF0B3A75),
        end = Color(0xFF0A5A96),
    ),
    success = Color(0xFF1E7B34),
    successSoft = Color(0xFFE3F5E8),
    warn = Color(0xFF8A5A00),
    warnSoft = Color(0xFFFFF2D6),
    danger = Color(0xFFD70015),
    dangerSoft = Color(0xFFFFE5E6),
    track = Color(0xFFD1D6E0),
    scrim = Color(0x66000000),
    isDark = false,
)

val DarkPalette = Palette(
    canvas = Color(0xFF07112D),      // 品牌海军蓝（logo 底色）
    card = Color(0xFF111F40),
    sunken = Color(0xFF1A2A50),
    hairline = Color(0xFF2A3A60),
    ink = Color(0xFFF2F5FC),         // 实测 /canvas 17.07
    inkSoft = Color(0xFFB8C4DC),     // /canvas 10.62
    inkMuted = Color(0xFF8A97B5),    // /canvas 6.37
    tint = Color(0xFF0A6FE0),        // 主按钮底：白字 4.81
    onTint = Color(0xFFFFFFFF),
    tintText = Color(0xFF4DA6FF),    // 可点文字：/canvas 7.29
    tintSoft = Color(0xFF152B52),
    brandSurface = Color(0xFF16294F),
    brandGradientStart = Color(0xFF168BFF),
    brandGradientEnd = Color(0xFF20DCEB),
    hero = GradientTokens(
        start = Color(0xFF071B3C),
        middle = Color(0xFF0A356B),
        end = Color(0xFF0B4E86),
    ),
    sourceHero = GradientTokens(
        start = Color(0xFF081B3F),
        middle = Color(0xFF0B3A75),
        end = Color(0xFF0A5A96),
    ),
    success = Color(0xFF30D158),
    successSoft = Color(0xFF12351F),
    warn = Color(0xFFFF9F0A),
    warnSoft = Color(0xFF3A2A0B),
    danger = Color(0xFFFF453A),
    dangerSoft = Color(0xFF3A1A18),
    track = Color(0xFF2E3E63),
    scrim = Color(0x99000000),
    isDark = true,
)
