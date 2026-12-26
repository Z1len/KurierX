package cz.courierledger.ui

import android.graphics.Paint
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

// Four equal intervals. Round in display units (crowns, hours or orders), not storage units.
private fun chartInterval(peak: Long, unit: Long): Long {
    val target = (peak.toDouble() / unit / 4).coerceAtLeast(1.0)
    val scale = 10.0.pow(floor(log10(target)))
    val factor = listOf(1.0, 1.25, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 6.0, 7.5, 8.0, 10.0)
        .firstOrNull { it * scale >= target } ?: 10.0
    return (ceil(factor * scale) * unit).toLong().coerceIn(1L, Long.MAX_VALUE / 4)
}

// Monotone cubic interpolation preserves plateaus on days off and never invents local peaks.
private fun chartPath(points: List<Offset>): Path = Path().apply {
    if (points.isEmpty()) return@apply
    moveTo(points.first().x, points.first().y)
    fun slope(i: Int): Float {
        val a = points.getOrNull(i - 1)?.let { points[i].y - it.y }
        val b = points.getOrNull(i + 1)?.let { it.y - points[i].y }
        return when {
            a == null -> b ?: 0f
            b == null -> a
            a * b <= 0f -> 0f
            else -> 2f * a * b / (a + b)
        }
    }
    for (i in 1 until points.size) {
        val a = points[i - 1]
        val b = points[i]
        val dx = (b.x - a.x) / 3f
        cubicTo(a.x + dx, a.y + slope(i - 1) / 3f, b.x - dx, b.y - slope(i) / 3f, b.x, b.y)
    }
}

@Composable
internal fun ReportChart(
    values: List<Long>,
    previous: List<Long>?,
    labels: List<String>,
    dates: List<String>,
    format: (Long) -> String,
    axisFormat: (Long) -> String,
    modifier: Modifier = Modifier,
    overlays: List<List<Long>> = emptyList(),
    overlayColors: List<Color> = emptyList(),
    axisUnit: Long = 1L,
    onSelection: (Int?) -> Unit = {}
) {
    if (labels.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val primary = colors.primary
    val paired = colors.tertiary
    val muted = colors.onSurfaceVariant
    val selection = remember(values, previous, dates, overlays, labels) { mutableStateOf<Int?>(null) }
    val notifySelection by rememberUpdatedState(onSelection)
    fun select(index: Int?) {
        if (selection.value == index) return
        selection.value = index
        notifySelection(index)
    }
    val step = remember(values, previous, overlays, axisUnit) {
        val peak = maxOf(values.maxOrNull() ?: 0L, previous?.maxOrNull() ?: 0L,
            overlays.maxOfOrNull { it.maxOrNull() ?: 0L } ?: 0L)
        chartInterval(peak, axisUnit.coerceAtLeast(1))
    }
    val ticks = (0..4).map { axisFormat(step * it) }
    val textPx = with(LocalDensity.current) { 12.sp.toPx() }
    val paint = remember(textPx, muted) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = textPx; color = muted.toArgb() }
    }
    val widestX = remember(labels, paint) { labels.maxOf { paint.measureText(it) } }
    val left = with(LocalDensity.current) {
        maxOf(38.dp.toPx(), ticks.maxOf { paint.measureText(it) } + 8.dp.toPx(), widestX / 2f + 1.dp.toPx())
    }
    val right = with(LocalDensity.current) { maxOf(10.dp.toPx(), widestX / 2f + 1.dp.toPx()) }
    fun nearest(x: Float, width: Int): Int {
        val progress = ((x - left) / (width - left - right).coerceAtLeast(1f)).coerceIn(0f, 1f)
        return (progress * labels.lastIndex).roundToInt()
    }
    fun date(i: Int) = dates.getOrNull(i) ?: labels[i]
    val selected = selection.value
    val focus = selected ?: values.lastIndex.coerceIn(0, labels.lastIndex)
    val description = buildString {
        append(date(focus))
        append(", ").append(values.getOrNull(focus)?.let(format) ?: "нет данных")
        previous?.getOrNull(focus)?.let { append(", прошлый период ").append(format(it)) }
    }

    Box(modifier.fillMaxWidth().height(190.dp)
        .semantics {
            contentDescription = "График по периодам"
            stateDescription = description
            customActions = buildList {
                if (focus > 0) add(CustomAccessibilityAction("Предыдущая точка") { select(focus - 1); true })
                if (focus < labels.lastIndex) add(CustomAccessibilityAction("Следующая точка") { select(focus + 1); true })
                if (selected != null) add(CustomAccessibilityAction("Снять выделение") { select(null); true })
            }
        }
        .pointerInput(selection, labels.size, left, right) {
            detectTapGestures { point ->
                val index = nearest(point.x, size.width)
                select(if (selection.value == index) null else index)
            }
        }
        .pointerInput(selection, labels.size, left, right) {
            // Let the parent list take vertical swipes.
            detectHorizontalDragGestures { change, _ -> select(nearest(change.position.x, size.width)) }
        }
        .drawWithCache {
            val top = maxOf(12.dp.toPx(), textPx * .72f)
            val bottom = size.height - maxOf(28.dp.toPx(), textPx + 12.dp.toPx())
            val width = size.width - left - right
            if (width <= 0f || bottom <= top) return@drawWithCache onDrawBehind {}
            fun x(i: Int) = left + if (labels.size == 1) width / 2 else width * i / labels.lastIndex
            fun position(i: Int, amount: Long): Offset {
                val ratio = (amount.toDouble() / (step * 4)).coerceIn(0.0, 1.0)
                return Offset(x(i), bottom - (bottom - top) * ratio.toFloat())
            }
            // Short months end at their actual last day, on the same axis as longer ones.
            fun points(row: List<Long>) = row.take(labels.size).mapIndexed(::position)
            val current = points(values)
            val prior = points(previous.orEmpty())
            val line = chartPath(current)
            val comparison = chartPath(prior)
            val others = overlays.map { row -> points(row).let { it to chartPath(it) } }
            val area = Path().apply {
                if (current.size > 1) {
                    addPath(line)
                    lineTo(current.last().x, bottom)
                    lineTo(current.first().x, bottom)
                    close()
                }
            }
            val shade = Brush.verticalGradient(listOf(primary.copy(alpha = .23f), primary.copy(alpha = .01f)), top, bottom)
            val grid = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
            val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
            val count = minOf(6, labels.size, 1 + (width / (widestX + 12.dp.toPx())).toInt())
            val tickIndices = List(count) {
                if (count == 1) labels.lastIndex else (it * labels.lastIndex.toDouble() / (count - 1)).roundToInt()
            }
            onDrawBehind {
                val canvas = drawContext.canvas.nativeCanvas
                paint.textAlign = Paint.Align.RIGHT
                ticks.forEachIndexed { index, text ->
                    val y = bottom - (bottom - top) * index / 4f
                    drawLine(muted.copy(alpha = .20f), Offset(left, y), Offset(left + width, y),
                        1.dp.toPx(), pathEffect = if (index == 0) null else grid)
                    canvas.drawText(text, left - 8.dp.toPx(), y - (paint.ascent() + paint.descent()) / 2, paint)
                }
                paint.textAlign = Paint.Align.CENTER
                for (i in tickIndices) {
                    canvas.drawText(labels[i], x(i), size.height - paint.descent() - 2.dp.toPx(), paint)
                }
                drawPath(area, shade)
                others.forEachIndexed { i, (row, path) ->
                    val tint = overlayColors.getOrNull(i) ?: muted
                    if (row.size == 1) drawCircle(tint, 2.5.dp.toPx(), row.first())
                    else drawPath(path, tint, alpha = .78f, style = Stroke(1.75.dp.toPx(), cap = StrokeCap.Round))
                }
                drawPath(comparison, paired, style = Stroke(2.3.dp.toPx(), cap = StrokeCap.Round, pathEffect = dash))
                drawPath(line, primary, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
                selected?.let {
                    drawLine(muted.copy(alpha = .65f), Offset(x(it), top), Offset(x(it), bottom),
                        1.dp.toPx(), pathEffect = grid)
                    others.forEachIndexed { i, (row, _) ->
                        row.getOrNull(it)?.let { p -> drawCircle(overlayColors.getOrNull(i) ?: muted, 3.dp.toPx(), p) }
                    }
                }
                prior.getOrNull(selected ?: prior.lastIndex)?.let { drawCircle(paired, 3.7.dp.toPx(), it) }
                current.getOrNull(selected ?: current.lastIndex)?.let {
                    drawCircle(primary.copy(alpha = .23f), 9.dp.toPx(), it)
                    drawCircle(colors.background, 5.5.dp.toPx(), it)
                    drawCircle(primary, 3.8.dp.toPx(), it)
                }
            }
        }
    ) {
        if (selected != null && selected in values.indices) {
            val side = if (selected * 2 < labels.lastIndex) Alignment.TopEnd else Alignment.TopStart
            Surface(Modifier.align(side).padding(top = 3.dp).clearAndSetSemantics {},
                shape = RoundedCornerShape(12.dp), color = colors.surfaceVariant, shadowElevation = 3.dp) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 7.dp)) {
                    Text(date(selected), color = colors.onSurface, fontSize = 13.sp, lineHeight = 17.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(format(values[selected]), color = primary, fontWeight = FontWeight.Bold,
                        fontSize = 15.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    previous?.getOrNull(selected)?.let {
                        Text(format(it), color = paired, fontSize = 14.sp, lineHeight = 19.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
