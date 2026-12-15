package com.skipflow.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 六档字阶。屏幕里不再出现裸 sp —— 需要新层级先在这里加一档，
 * 否则「每个页面自己定一个 12.5sp」的日子会立刻回来。
 *
 * 最小 12sp：低于它中文正文在手机上就开始糊了。行高统一按 1.45 左右给，
 * 放大字号时不会因为行高写死而叠字。
 */
object AppType {
    /** 页面大标题。34sp 是 iOS 大标题的尺寸，字距归零——中文不需要负字距。 */
    val display = TextStyle(
        fontSize = 34.sp,
        lineHeight = 41.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.sp,
    )

    /** 状态读数、弹层标题。 */
    val title = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
    )

    /** 主按钮、卡片内小节标题。 */
    val heading = TextStyle(
        fontSize = 17.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
    )

    /** 行标题。 */
    val row = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium,
    )

    /** 正文、输入框。 */
    val body = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
    )

    /** 副标题、说明。 */
    val note = TextStyle(
        fontSize = 13.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
    )

    /** 脚注、时间戳、胶囊。 */
    val caption = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal,
    )

    /** 日志：等宽，11sp 是可读下限，再小就只能扫形状了。 */
    val mono = TextStyle(
        fontSize = 12.sp,
        lineHeight = 17.sp,
        fontFamily = FontFamily.Monospace,
    )

    /** 行内数字（统计次数），等宽体让数字纵向对齐。 */
    val number = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

/** 圆角只有四档：卡片 16、按钮 14、输入 12、弹层顶 24。 */
object AppShape {
    val card = RoundedCornerShape(16.dp)
    val button = RoundedCornerShape(14.dp)
    val field = RoundedCornerShape(12.dp)
    val segment = RoundedCornerShape(10.dp)
    val sheet = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    /** Bento 布局：主状态卡、应用磁贴、小卡片与悬浮 Dock。 */
    val hero = RoundedCornerShape(26.dp)
    val tile = RoundedCornerShape(22.dp)
    val tileSmall = RoundedCornerShape(18.dp)
    val dock = RoundedCornerShape(32.dp)
}

/** 间距 4 的倍数，页面里不写魔法数字。 */
object AppSpace {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 20.dp
    val xxl = 24.dp
}
