package com.yingjing.pfa.ui.screens.market

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yingjing.pfa.domain.model.ReferenceLine
import com.yingjing.pfa.domain.model.SeriesPoint
import com.yingjing.pfa.ui.screens.sentiment.FearFormat
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** 宏观走势图配色（由调用方按主题解析）。 */
data class MacroChartColors(
    val line: Color,
    val axisText: Color,
    val grid: Color,
    val reference: Color,
    val negativeFill: Color,
    val crosshair: Color,
    val bubbleBg: Color,
    val bubbleText: Color,
)

/**
 * 宏观指标走势图（Canvas 自绘）：
 * - 自动「好看」的 Y 轴刻度（4–5 条）。
 * - 参考线：零轴（利差 / 偏离，负值区染色）、基期 100（粮食篮子）、1.0（VIX 期限结构）。
 * - 触摸 / 水平拖动显示十字准线与当日数值。
 */
@Composable
fun MacroChart(
    points: List<SeriesPoint>,
    reference: ReferenceLine,
    decimals: Int,
    colors: MacroChartColors,
    description: String,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    var touchX by remember(points) { mutableStateOf<Float?>(null) }
    val axisStyle = TextStyle(fontSize = 10.sp, color = colors.axisText)
    val bubbleStyle = TextStyle(fontSize = 11.sp, color = colors.bubbleText, fontWeight = FontWeight.SemiBold)

    Canvas(
        modifier
            .semantics { contentDescription = description }
            .pointerInput(points) {
                detectTapGestures(onPress = { pos ->
                    touchX = pos.x
                    tryAwaitRelease()
                    touchX = null
                })
            }
            .pointerInput(points) {
                // 只拦截水平拖动，竖向滑动留给页面滚动。
                detectHorizontalDragGestures(
                    onDragStart = { touchX = it.x },
                    onDragEnd = { touchX = null },
                    onDragCancel = { touchX = null },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        touchX = change.position.x
                    },
                )
            },
    ) {
        if (points.size < 2) return@Canvas
        val refValue = when (reference) {
            ReferenceLine.ZERO -> 0.0
            ReferenceLine.BASE_100 -> 100.0
            ReferenceLine.ONE -> 1.0
            ReferenceLine.NONE -> null
        }
        var lo = points.minOf { it.value }
        var hi = points.maxOf { it.value }
        refValue?.let {
            lo = minOf(lo, it)
            hi = maxOf(hi, it)
        }
        val scale = niceTicks(lo, hi)
        val leftW = 40.dp.toPx()
        val rightW = 10.dp.toPx()
        val top = 10.dp.toPx()
        val bottom = 20.dp.toPx()
        val plotW = size.width - leftW - rightW
        val plotH = size.height - top - bottom
        if (plotW <= 0 || plotH <= 0) return@Canvas
        val span = (scale.max - scale.min).takeIf { it > 0 } ?: 1.0
        fun xOf(i: Int) = leftW + plotW * i / (points.size - 1)
        fun yOf(v: Double) = top + plotH * (1 - (v - scale.min) / span).toFloat()

        // 负值区染色（零轴）
        if (reference == ReferenceLine.ZERO && scale.min < 0) {
            val y0 = yOf(0.0)
            drawRect(colors.negativeFill, Offset(leftW, y0), Size(plotW, top + plotH - y0))
            drawLine(colors.reference, Offset(leftW, y0), Offset(leftW + plotW, y0), strokeWidth = 1.2.dp.toPx())
        }
        // 网格与 Y 轴刻度
        scale.ticks.forEach { v ->
            val y = yOf(v)
            drawLine(
                colors.grid,
                Offset(leftW, y),
                Offset(leftW + plotW, y),
                strokeWidth = 1f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 5f)),
            )
            drawAxisText(measurer, formatTick(v, decimals), axisStyle, leftW - 5.dp.toPx(), y, alignRight = true)
        }
        // 基期 / 1.0 参考线
        if (refValue != null && reference != ReferenceLine.ZERO) {
            val y = yOf(refValue)
            drawLine(
                colors.reference,
                Offset(leftW, y),
                Offset(leftW + plotW, y),
                strokeWidth = 1.2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
            )
        }
        // 面积 + 线
        val linePath = Path().apply {
            points.forEachIndexed { i, p -> if (i == 0) moveTo(xOf(i), yOf(p.value)) else lineTo(xOf(i), yOf(p.value)) }
        }
        val area = Path().apply {
            addPath(linePath)
            lineTo(xOf(points.lastIndex), top + plotH)
            lineTo(xOf(0), top + plotH)
            close()
        }
        drawPath(
            area,
            Brush.verticalGradient(
                listOf(colors.line.copy(alpha = 0.20f), colors.line.copy(alpha = 0f)),
                startY = top,
                endY = top + plotH,
            ),
        )
        drawPath(linePath, colors.line, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(colors.line, 3.5.dp.toPx(), Offset(xOf(points.lastIndex), yOf(points.last().value)))
        // X 轴日期（首 / 中 / 尾）
        val labels = listOf(points.first(), points[points.size / 2], points.last())
        labels.forEachIndexed { i, p ->
            val text = FearFormat.axisDay(p.epochDay, points.last().epochDay - points.first().epochDay)
            val layout = measurer.measure(text, axisStyle)
            val x = when (i) {
                0 -> leftW
                2 -> leftW + plotW - layout.size.width
                else -> xOf(points.size / 2) - layout.size.width / 2f
            }
            drawText(layout, topLeft = Offset(x, top + plotH + 4.dp.toPx()))
        }
        // 十字准线 + 气泡
        touchX?.let { tx ->
            val idx = (((tx - leftW) / plotW) * (points.size - 1)).toInt().coerceIn(0, points.lastIndex)
            val p = points[idx]
            val x = xOf(idx)
            drawLine(colors.crosshair, Offset(x, top), Offset(x, top + plotH), strokeWidth = 1.5f)
            drawCircle(colors.line, 5.dp.toPx(), Offset(x, yOf(p.value)))
            val lines = listOf(FearFormat.day(p.epochDay), FearFormat.value(p.value, decimals))
            drawBubble(measurer, lines, bubbleStyle, colors, x, leftW, plotW, top)
        }
    }
}

internal data class TickScale(val min: Double, val max: Double, val ticks: List<Double>)

/** 「好看」的刻度：步长取 1/2/2.5/5/10 × 10^n，约 4 格。 */
internal fun niceTicks(rawMin: Double, rawMax: Double, target: Int = 4): TickScale {
    var lo = rawMin
    var hi = rawMax
    if (hi - lo < 1e-9) {
        val pad = if (abs(lo) < 1e-9) 1.0 else abs(lo) * 0.05
        lo -= pad
        hi += pad
    }
    val raw = (hi - lo) / target
    val mag = 10.0.pow(floor(log10(raw)))
    val step = listOf(1.0, 2.0, 2.5, 5.0, 10.0).map { it * mag }.first { it >= raw }
    val min = floor(lo / step) * step
    val max = ceil(hi / step) * step
    val ticks = generateSequence(min) { it + step }.takeWhile { it <= max + step / 2 }.toList()
    return TickScale(min, max, ticks)
}

private fun formatTick(v: Double, decimals: Int): String = when {
    abs(v) >= 1_000_000 -> String.format("%.1fM", v / 1_000_000)
    abs(v) >= 1_000 -> String.format("%.0fk", v / 1_000)
    else -> FearFormat.value(v, if (abs(v) < 10) maxOf(decimals, 1).coerceAtMost(2) else decimals.coerceAtMost(1))
}

private fun DrawScope.drawAxisText(
    measurer: TextMeasurer,
    text: String,
    style: TextStyle,
    x: Float,
    y: Float,
    alignRight: Boolean,
) {
    val layout = measurer.measure(text, style)
    val left = if (alignRight) x - layout.size.width else x
    drawText(layout, topLeft = Offset(left, y - layout.size.height / 2f))
}

private fun DrawScope.drawBubble(
    measurer: TextMeasurer,
    lines: List<String>,
    style: TextStyle,
    colors: MacroChartColors,
    anchorX: Float,
    plotLeft: Float,
    plotWidth: Float,
    top: Float,
) {
    val layouts = lines.mapIndexed { i, text ->
        measurer.measure(text, if (i == 0) style.copy(color = colors.bubbleText) else style.copy(color = colors.line))
    }
    val pad = 6.dp.toPx()
    val w = layouts.maxOf { it.size.width } + pad * 2
    val h = layouts.sumOf { it.size.height } + pad * 2
    val left = if (anchorX + 10.dp.toPx() + w <= plotLeft + plotWidth) {
        anchorX + 10.dp.toPx()
    } else {
        anchorX - 10.dp.toPx() - w
    }
    drawRoundRect(colors.bubbleBg, Offset(left, top + 2.dp.toPx()), Size(w, h), CornerRadius(8.dp.toPx()))
    var y = top + 2.dp.toPx() + pad
    layouts.forEach {
        drawText(it, topLeft = Offset(left + pad, y))
        y += it.size.height
    }
}
