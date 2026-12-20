package com.skipflow.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/** 首页 Hero 卡片的三类运行状态。 */
enum class StatusGlyphState {
    Running,
    Paused,
    Blocked,
}

/**
 * 「运行状态」的统一图形表达：
 * - Running：四根缓慢起伏的声波柱；
 * - Paused：静止的低位波动条；
 * - Blocked：静止低条 + 斜杠，表示当前无法运行。
 *
 * 状态文字通过 [contentDescription] 交给无障碍服务，右上角状态胶囊仍保留文字。
 */
@Composable
fun StatusGlyph(
    state: StatusGlyphState,
    modifier: Modifier = Modifier,
    color: Color = Color.White,
    width: Dp = 48.dp,
    height: Dp = 26.dp,
    contentDescription: String? = null,
) {
    val label = contentDescription
    val canvasModifier = modifier
        .size(width = width, height = height)
        .then(
            if (label != null) {
                val accessibleLabel = label
                Modifier.semantics { this.contentDescription = accessibleLabel }
            } else {
                Modifier
            },
        )

    when (state) {
        StatusGlyphState.Running -> RunningBars(canvasModifier, color)
        StatusGlyphState.Paused -> StaticBars(canvasModifier, color, blocked = false)
        StatusGlyphState.Blocked -> StaticBars(canvasModifier, color, blocked = true)
    }
}

@Composable
private fun RunningBars(modifier: Modifier, color: Color) {
    val transition = rememberInfiniteTransition(label = "statusGlyph")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "statusGlyphPhase",
    )
    Canvas(modifier) {
        drawBars(color) { i ->
            val wave = 0.5f + 0.5f * sin(phase - i * 0.85f)
            Bar(heightFraction = 0.32f + 0.68f * wave, alpha = 0.72f + 0.28f * wave)
        }
    }
}

@Composable
private fun StaticBars(modifier: Modifier, color: Color, blocked: Boolean) {
    Canvas(modifier) {
        drawBars(color.copy(alpha = 0.55f)) { i ->
            Bar(heightFraction = 0.42f + if (i % 2 == 0) 0.14f else 0f, alpha = 1f)
        }
        if (blocked) {
            drawLine(
                color = color.copy(alpha = 0.82f),
                start = Offset(size.width * 0.12f, size.height * 0.90f),
                end = Offset(size.width * 0.88f, size.height * 0.10f),
                strokeWidth = size.height * 0.09f,
            )
        }
    }
}

private data class Bar(val heightFraction: Float, val alpha: Float)

private fun DrawScope.drawBars(
    color: Color,
    bar: (index: Int) -> Bar,
) {
    val count = 4
    val barWidth = size.width / (count * 1.7f)
    val gap = (size.width - barWidth * count) / (count - 1).coerceAtLeast(1)
    for (i in 0 until count) {
        val spec = bar(i)
        val barHeight = size.height * spec.heightFraction
        drawRoundRect(
            color = color.copy(alpha = color.alpha * spec.alpha),
            topLeft = Offset(i * (barWidth + gap), (size.height - barHeight) / 2f),
            size = Size(barWidth, barHeight),
            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
        )
    }
}
