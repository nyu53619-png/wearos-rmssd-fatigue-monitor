package com.example.rmssdwatch.presentation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.example.rmssdwatch.health.SessionSummary

/** One active stage at a time; alerts interrupt the stage without changing the recording owner. */
@Composable
fun WearFlowScreens(
    state: HealthUiState,
    showTrend: Boolean,
    onRecordingChange: (Boolean) -> Unit,
    onTrendChange: (Boolean) -> Unit,
    onExport: () -> Unit,
    onManualSos: () -> Unit,
    onClearSos: () -> Unit,
    onFeedbackResponse: (String) -> Unit,
    onCalibrate: () -> Unit,
    onParticipantChange: (String) -> Unit,
    onDone: () -> Unit,
) {
    val participantIds = listOf("LEGACY") + (1..5).map { "P${it.toString().padStart(2, '0')}" }
    val participantIndex = participantIds.indexOf(state.participantId).coerceAtLeast(0)
    AppScaffold {
        when {
            state.feedbackPrompt || state.warningLevel == 3 -> AlertStage(
                state = state,
                onResponse = onFeedbackResponse,
                onCancel = onClearSos,
            )
            showTrend -> Column(Modifier.fillMaxSize().padding(8.dp)) {
                Button(onClick = { onTrendChange(false) }) { Text("Back") }
                TrendScreen(history = state.history, modifier = Modifier.weight(1f), onExport = onExport)
            }
            state.isCalibrating -> CalibrationStage(state) { onRecordingChange(false) }
            state.isRecording -> LiveStage(state) { onRecordingChange(false) }
            state.sessionResult != null -> ResultStage(state.sessionResult, onDone, onExport)
            else -> ReadyStage(
                state = state,
                canStart = state.participantId != "LEGACY",
                canGoBack = participantIndex > 0,
                canGoForward = participantIndex < participantIds.lastIndex,
                onPrevious = { onParticipantChange(participantIds[participantIndex - 1]) },
                onNext = { onParticipantChange(participantIds[participantIndex + 1]) },
                onStart = onCalibrate,
                onTrend = { onTrendChange(true) },
                onManualSos = onManualSos,
            )
        }
    }
}

@Composable
private fun ReadyStage(
    state: HealthUiState,
    canStart: Boolean,
    canGoBack: Boolean,
    canGoForward: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onStart: () -> Unit,
    onTrend: () -> Unit,
    onManualSos: () -> Unit,
) = Stage {
    Text("RMSSD BIOFEEDBACK", style = MaterialTheme.typography.titleSmall)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = onPrevious, enabled = canGoBack) { Text("‹") }
        Text(
            if (state.participantId == "LEGACY") "Legacy archive" else state.participantId,
            style = MaterialTheme.typography.titleMedium,
        )
        Button(onClick = onNext, enabled = canGoForward) { Text("›") }
    }
    Text(state.baselineStatus)
    Button(onClick = onStart, enabled = canStart, modifier = Modifier.fillMaxWidth()) { Text("START") }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Button(onClick = onTrend) { Text("Trends") }
        Button(onClick = onManualSos, enabled = canStart) { Text("Simulate SOS") }
    }
    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun CalibrationStage(state: HealthUiState, onStop: () -> Unit) {
    val fraction = (state.calibrationCount.toFloat() / state.calibrationTarget.coerceAtLeast(1))
        .coerceIn(0f, 1f)
    Stage {
        Text("RESTING CALIBRATION", style = MaterialTheme.typography.titleSmall)
        Text("Participant ${state.participantId}")
        Text("Sit still")
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(108.dp)) {
                drawArc(Color.DarkGray, -90f, 360f, false, style = Stroke(8.dp.toPx(), cap = StrokeCap.Round))
                drawArc(Color(0xFF80CBC4), -90f, 360f * fraction, false, style = Stroke(8.dp.toPx(), cap = StrokeCap.Round))
            }
            Text("${state.calibrationCount}/${state.calibrationTarget}")
        }
        Text(state.baselineStatus)
        Text(state.signalStatus)
        Button(onClick = onStop, modifier = Modifier.fillMaxWidth()) { Text("CANCEL") }
    }
}

@Composable
private fun LiveStage(state: HealthUiState, onStop: () -> Unit) = Stage {
    Text("LIVE · ${state.participantId}", style = MaterialTheme.typography.titleSmall)
    Text(state.heartRate?.let { "$it BPM" } ?: "HR —", style = MaterialTheme.typography.displaySmall)
    Text(state.rmssd?.let { "RMSSD ${"%.1f".format(it)} ms" } ?: "RMSSD —")
    Text(state.signalStatus)
    Text("Valid IBI readings: ${state.validIbiSampleCount}")
    state.skinTemperatureC?.let { Text("Wrist temperature %.1f °C".format(it)) }
    Button(onClick = onStop, modifier = Modifier.fillMaxWidth()) { Text("STOP") }
    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun AlertStage(state: HealthUiState, onResponse: (String) -> Unit, onCancel: () -> Unit) {
    val level = state.feedbackLevel.takeIf { it > 0 } ?: state.warningLevel
    val sos = level == 3
    Stage(modifier = if (sos) Modifier.background(Color(0xFF7F1D1D), CircleShape) else Modifier) {
        Text(
            if (sos) "LEVEL 3 · SOS SIMULATION" else "LEVEL $level BIOFEEDBACK",
            color = if (sos) Color.White else MaterialTheme.colorScheme.error,
            fontWeight = FontWeight.Bold,
        )
        if (sos) {
            Text("${state.feedbackSecondsRemaining}s", color = Color.White, style = MaterialTheme.typography.displaySmall)
            Text("No emergency services are contacted.", color = Color.White)
            Button(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("CANCEL SOS") }
        } else {
            Text(state.warningMessage)
            Text("Are you feeling well?")
            Button(onClick = { onResponse("Normal") }, modifier = Modifier.fillMaxWidth()) { Text("Normal") }
            Button(onClick = { onResponse("Not really") }, modifier = Modifier.fillMaxWidth()) { Text("Not well") }
            Text("${state.feedbackSecondsRemaining}s to respond")
        }
    }
}

@Composable
private fun ResultStage(summary: SessionSummary, onDone: () -> Unit, onExport: () -> Unit) = Stage {
    Text("SAVED", style = MaterialTheme.typography.titleLarge)
    Text("Participant ${summary.participantId}")
    Text("${summary.validReadingCount} valid readings")
    Text(summary.averageHeartRateBpm?.let { "Average HR %.1f BPM".format(it) } ?: "Average HR —")
    Text(summary.averageRmssdMs?.let { "Average RMSSD %.1f ms".format(it) } ?: "Average RMSSD —")
    Button(onClick = onExport) { Text("Export") }
    Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("DONE") }
}

@Composable
private fun Stage(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().then(modifier).padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
    ) { content() }
}
