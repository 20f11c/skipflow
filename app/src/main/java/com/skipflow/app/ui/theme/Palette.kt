package com.skipflow.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * 语义色板 — 对齐 Apple HIG 系统色。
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
    canvas = Color(0xFFF2F2F7),
    card = Color(0xFFFFFFFF),
    sunken = Color(0xFFEFEFF4),
    hairline = Color(0xFFE5E5EA),
    ink = Color(0xFF000000),
    inkSoft = Color(0xFF3C3C43),
    inkMuted = Color(0xFF6A6A70),
    tint = Color(0xFF007AFF),
    onTint = Color(0xFFFFFFFF),
    tintText = Color(0xFF0056B3),
    tintSoft = Color(0xFFE5F1FF),
    success = Color(0xFF1E7B34),
    successSoft = Color(0xFFE3F5E8),
    warn = Color(0xFF8A5A00),
    warnSoft = Color(0xFFFFF2D6),
    danger = Color(0xFFD70015),
    dangerSoft = Color(0xFFFFE5E6),
    track = Color(0xFFD1D1D6),
    scrim = Color(0x66000000),
    isDark = false,
)

val DarkPalette = Palette(
    canvas = Color(0xFF000000),
    card = Color(0xFF1C1C1E),
    sunken = Color(0xFF2C2C2E),
    hairline = Color(0xFF38383A),
    ink = Color(0xFFFFFFFF),
    inkSoft = Color(0xFFEBEBF5),
    inkMuted = Color(0xFFA1A1A6),
    tint = Color(0xFF0A84FF),
    onTint = Color(0xFF1A1200),
    tintText = Color(0xFF3E9BFF),
    tintSoft = Color(0xFF102A44),
    success = Color(0xFF30D158),
    successSoft = Color(0xFF12351F),
    warn = Color(0xFFFF9F0A),
    warnSoft = Color(0xFF3A2A0B),
    danger = Color(0xFFFF453A),
    dangerSoft = Color(0xFF3A1A18),
    track = Color(0xFF3A3A3C),
    scrim = Color(0x99000000),
    isDark = true,
)
