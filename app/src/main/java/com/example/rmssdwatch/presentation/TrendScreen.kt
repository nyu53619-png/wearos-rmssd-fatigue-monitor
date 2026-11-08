package com.example.rmssdwatch.presentation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.example.rmssdwatch.health.Measurement
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Reads only the completed measurements already held in the watch's local history. */
@Composable
fun TrendScreen(
    history: List<Measurement>,
    modifier: Modifier = Modifier,
    onExport: () -> Unit = {},
) {
    val readings = history.filter { it.rmssd.isFinite() && it.rmssd >= 0.0 && it.heartRate > 0 }
        .sortedBy { it.timestamp }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Trends", fontWeight = FontWeight.Bold)
        if (history.isNotEmpty()) {
            Button(onClick = onExport, modifier = Modifier.fillMaxWidth()) { Text("Export CSV") }
        }
        if (readings.isEmpty()) {
            Text("Not enough data")
            Text("Complete a measurement to see averages and trends.")
            return@Column
        }

        Text("${readings.size} saved readings")
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Avg RMSSD")
                Text("${"%.1f".format(Locale.getDefault(), readings.map { it.rmssd }.average())} ms", fontWeight = FontWeight.Bold)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text("Avg HR")
                Text("${"%.1f".format(Locale.getDefault(), readings.map { it.heartRate }.average())} bpm", fontWeight = FontWeight.Bold)
            }
        }

        if (readings.size < 2) {
            Text("Not enough data for a trend")
            Text("Save at least two readings to see changes over time.")
        } else {
            TrendChart("RMSSD", readings, readings.map { it.rmssd.toFloat() }, "ms", MaterialTheme.colorScheme.primary)
            TrendChart("Heart rate", readings, readings.map { it.heartRate.toFloat() }, "bpm", MaterialTheme.colorScheme.secondary)
            Text("${formatChartTime(readings.first().timestamp)} to ${formatChartTime(readings.last().timestamp)}")
        }
    }
}

@Composable
private fun TrendChart(
    title: String,
    readings: List<Measurement>,
    values: List<Float>,
    unit: String,
    color: Color,
) {
    val minimum = values.minOrNull() ?: return
    val maximum = values.maxOrNull() ?: return
    Column(modifier = Modifier.fillMaxWidth()) {
        Text("$title ($unit)")
        Canvas(modifier = Modifier.fillMaxWidth().height(76.dp).padding(vertical = 4.dp)) {
            val range = (maximum - minimum).takeIf { it > 0f } ?: 1f
            val start = readings.first().timestamp
            val duration = (readings.last().timestamp - start).takeIf { it > 0L }
            val path = Path()
            values.forEachIndexed { index, value ->
                val x = if (duration == null) {
                    index * size.width / (values.size - 1)
                } else {
                    (readings[index].timestamp - start).toFloat() / duration.toFloat() * size.width
                }
                val y = size.height - ((value - minimum) / range * size.height)
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                drawCircle(color = color, radius = 3.5f, center = Offset(x, y))
            }
            drawPath(path, color, style = Stroke(width = 3f, cap = StrokeCap.Round))
        }
        Text("${"%.1f".format(Locale.getDefault(), minimum)}–${"%.1f".format(Locale.getDefault(), maximum)} $unit")
    }
}

private fun formatChartTime(timestamp: Long): String =
    SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(timestamp))
