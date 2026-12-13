package com.skipflow.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 大圆形电源状态指示器（设计稿首页的核心视觉）。
 *
 * 设计意图：首页第一眼要看到「现在到底跑没跑」，所以用一个大尺寸的圆环
 * 承载状态，而不是一行小字。运行中时环是亮的品牌青蓝渐变，暂停时退回灰环。
 *
 * 三个层次：
 * 1. 外圈光晕（只运行时出现，很淡）—— 表示「活跃」
 * 2. 主环：渐变描边，运行中带一段更亮的高光弧
 * 3. 中心：电源图标
 *
 * 注意：方案《主题与视觉规范》§8 明确「不建议持续脉冲/呼吸灯作为运行状态
 * 唯一表达」。所以这里的光效**不是唯一的**状态信号 —— 下方始终有文字标题，
 * 环的颜色和亮度只是辅助。动画也只做很慢的旋转，不做脉冲。
 */
@Composable
fun PowerRing(
    running: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 180.dp,
    gradientStart: Color,
    gradientEnd: Color,
    idleColor: Color,
) {
    // 高光弧缓慢旋转，只在运行时转；暂停时完全静止，避免「伪活跃」暗示
    val transition = rememberInfiniteTransition(label = "powerRing")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 6000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "angle",
    )
    val ringAngle = if (running) angle else 0f

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(size)) {
            val stroke = this.size.minDimension * 0.035f
            val inset = stroke / 2f + this.size.minDimension * 0.02f
            val ringSize = Size(this.size.width - inset * 2, this.size.height - inset * 2)
            val topLeft = Offset(inset, inset)

            if (running) {
                // 外侧光晕：两层很淡的青色，制造「发光」而不是硬边
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            gradientEnd.copy(alpha = 0.16f),
                            Color.Transparent,
                        ),
                        center = center,
                        radius = this.size.minDimension / 2f,
                    ),
                    radius = this.size.minDimension / 2f,
                    center = center,
                )
            }

            // 底环：运行中是低透明品牌色，暂停是中性灰
            drawArc(
                color = if (running) gradientStart.copy(alpha = 0.22f) else idleColor.copy(alpha = 0.5f),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = ringSize,
                style = Stroke(width = stroke),
            )

            if (running) {
                // 主环：完整一圈渐变
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(gradientStart, gradientEnd, gradientStart),
                        center = center,
                    ),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = ringSize,
                    style = Stroke(width = stroke),
                )
                // 高光弧：一圈里更亮的一小段，缓慢旋转，暗示「正在工作」
                rotate(ringAngle) {
                    drawArc(
                        color = Color.White.copy(alpha = 0.55f),
                        startAngle = -90f,
                        sweepAngle = 42f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = ringSize,
                        style = Stroke(width = stroke * 0.9f),
                    )
                }
            }
        }

        Icon(
            imageVector = Icons.Filled.PowerSettingsNew,
            contentDescription = null,
            tint = if (running) gradientStart else idleColor,
            modifier = Modifier.size(size * 0.3f),
        )
    }
}
