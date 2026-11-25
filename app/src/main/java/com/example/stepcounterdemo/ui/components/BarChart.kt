package com.example.stepcounterdemo.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

data class BarEntry(val label: String, val value: Int)

object BarChartMath {

    fun indexAt(x: Float, width: Float, count: Int): Int? {
        if (count <= 0 || width <= 0f || x < 0f || x >= width) return null
        return (x / (width / count)).toInt().coerceIn(0, count - 1)
    }

    /** Smallest 1/2/5 x 10^n that is >= [maxValue]; 10 when there is no data. */
    fun niceMax(maxValue: Int): Int {
        if (maxValue <= 0) return 10
        val magnitude = 10.0.pow(floor(log10(maxValue.toDouble())))
        for (step in listOf(1.0, 2.0, 5.0, 10.0)) {
            val candidate = step * magnitude
            if (candidate >= maxValue) return candidate.toInt()
        }
        return (10 * magnitude).toInt()
    }
}

@Composable
fun BarChart(
    entries: List<BarEntry>,
    modifier: Modifier = Modifier,
    labelEvery: Int = 1,
    goalLine: Int? = null,
) {
    var selected by remember(entries.size) { mutableStateOf<Int?>(null) }
    val barColor = MaterialTheme.colorScheme.primary
    val accentColor = MaterialTheme.colorScheme.tertiary
    val axisColor = MaterialTheme.colorScheme.outlineVariant
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val measurer = rememberTextMeasurer()
    val maxValue = BarChartMath.niceMax(maxOf(entries.maxOfOrNull { it.value } ?: 0, goalLine ?: 0))
    val step = labelEvery.coerceAtLeast(1)

    Column(modifier) {
        val sel = selected?.let { entries.getOrNull(it) }
        Text(
            text = sel?.let { "${it.label}: ${it.value}" } ?: " ",
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Canvas(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .pointerInput(entries.size) {
                    detectTapGestures { offset ->
                        val i = BarChartMath.indexAt(offset.x, size.width.toFloat(), entries.size)
                        selected = if (i == selected) null else i
                    }
                }
        ) {
            if (entries.isEmpty()) return@Canvas
            val labelHeight = 16.dp.toPx()
            val chartHeight = size.height - labelHeight
            val slot = size.width / entries.size
            val barWidth = (slot * 0.7f).coerceAtLeast(1f)
            drawLine(axisColor, Offset(0f, chartHeight), Offset(size.width, chartHeight), strokeWidth = 1.dp.toPx())
            entries.forEachIndexed { i, e ->
                val h = chartHeight * e.value / maxValue
                drawRect(
                    color = if (i == selected) accentColor else barColor,
                    topLeft = Offset(i * slot + (slot - barWidth) / 2f, chartHeight - h),
                    size = Size(barWidth, h)
                )
                if (i % step == 0) {
                    val layout = measurer.measure(e.label, labelStyle)
                    val maxX = (size.width - layout.size.width).coerceAtLeast(0f)
                    val x = (i * slot + slot / 2f - layout.size.width / 2f).coerceIn(0f, maxX)
                    drawText(layout, topLeft = Offset(x, chartHeight + 2.dp.toPx()))
                }
            }
            goalLine?.let { g ->
                val y = chartHeight - chartHeight * g / maxValue
                drawLine(
                    accentColor, Offset(0f, y), Offset(size.width, y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
                )
            }
        }
    }
}
