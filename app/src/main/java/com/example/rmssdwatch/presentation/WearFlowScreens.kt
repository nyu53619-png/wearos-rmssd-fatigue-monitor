package com.example.rmssdwatch.presentation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.example.rmssdwatch.health.SessionSummary
import java.util.Locale
import kotlinx.coroutines.delay

/** One active stage at a time; alerts interrupt the stage without changing the recording owner. */
@Composable
fun WearFlowScreens(
    state: HealthUiState,
    showTrend: Boolean,
    onRecordingChange: (Boolean) -> Unit,
    onPauseToggle: () -> Unit,
    onTrendChange: (Boolean) -> Unit,
    onExport: () -> Unit,
    onManualSos: () -> Unit,
    onClearSos: () -> Unit,
    onFeedbackResponse: (String) -> Unit,
    onCalibrate: () -> Unit,
    onRecalibrate: () -> Unit,
    onParticipantChange: (String) -> Unit,
    onParticipantConfirm: () -> Unit,
    onParticipantAdd: (String) -> Unit,
    onParticipantDelete: (String) -> Unit,
    onSessionDelete: (String) -> Unit,
    onDone: () -> Unit,
    onEnterResearchDemo: (Int) -> Unit,
) {
    var showSettings by remember { mutableStateOf(false) }
    var confirmRecalibration by remember { mutableStateOf(false) }
    AppScaffold {
        when {
            state.feedbackPrompt || state.warningLevel == 3 -> AlertStage(
                state = state,
                onResponse = onFeedbackResponse,
                onCancel = onClearSos,
            )
            showTrend -> Stage {
                Button(onClick = { onTrendChange(false) }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("BACK") }
                TrendScreen(history = state.history, onExport = onExport)
            }
            state.isCalibrating -> CalibrationStage(state) { onRecordingChange(false) }
            state.isRecording -> LiveStage(state, onPauseToggle) { onRecordingChange(false) }
            state.sessionResult != null -> ResultStage(state.sessionResult, onDone, onExport)
            showSettings -> SettingsStage(state, onBack = { showSettings = false },
                onSelect = onParticipantChange, onConfirm = onParticipantConfirm,
                onAdd = onParticipantAdd, onDeleteParticipant = onParticipantDelete,
                onDeleteSession = onSessionDelete,
                onEnterResearchDemo = onEnterResearchDemo)
            !state.isParticipantConfirmed -> ParticipantConfirmationStage(state,
                onSelect = onParticipantChange, onConfirm = onParticipantConfirm,
                onSettings = { showSettings = true })
            else -> ReadyStage(
                state = state,
                onStart = onCalibrate,
                onRecalibrate = { confirmRecalibration = true },
                onTrend = { onTrendChange(true) },
                onManualSos = onManualSos,
                onSettings = { showSettings = true },
            )
        }
        if (confirmRecalibration) {
            androidx.wear.compose.material3.AlertDialog(
                visible = true,
                onDismissRequest = { confirmRecalibration = false },
                title = { Text("Replace baseline?") },
                text = { Text("Your current baseline stays active unless all 30 new samples are saved.") },
                confirmButton = {
                    Button(onClick = { confirmRecalibration = false; onRecalibrate() }) { Text("RECALIBRATE") }
                },
                dismissButton = {
                    Button(onClick = { confirmRecalibration = false }) { Text("CANCEL") }
                },
            )
        }
    }
}

@Composable
private fun ReadyStage(
    state: HealthUiState,
    onStart: () -> Unit,
    onRecalibrate: () -> Unit,
    onTrend: () -> Unit,
    onManualSos: () -> Unit,
    onSettings: () -> Unit,
) = Stage {
    Text("PARTICIPANT", style = MaterialTheme.typography.labelLarge)
    Text(state.participantId, style = MaterialTheme.typography.titleLarge)
    Button(onClick = onStart, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("START") }
    if (state.hasValidBaseline) {
        Button(onClick = onRecalibrate, modifier = Modifier.fillMaxWidth().height(44.dp)) { Text("Recalibrate Baseline") }
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Button(onClick = onTrend, modifier = Modifier.weight(1f).height(48.dp)) { Text("Trends") }
        Button(onClick = onSettings, modifier = Modifier.weight(1f).height(48.dp)) { Text("Settings") }
    }
    Button(onClick = onManualSos, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("SOS demo") }
    Text(state.baselineStatus, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
}

@Composable
private fun ParticipantConfirmationStage(
    state: HealthUiState,
    onSelect: (String) -> Unit,
    onConfirm: () -> Unit,
    onSettings: () -> Unit,
) = Stage {
    Text("SELECT PARTICIPANT", style = MaterialTheme.typography.titleSmall)
    Text(state.participantId, style = MaterialTheme.typography.titleLarge)
    Button(onClick = onConfirm, enabled = state.participantId != "LEGACY",
        modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("CONFIRM") }
    state.participantIds.forEach { id ->
        Button(onClick = { onSelect(id) }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text(id) }
    }
    Button(onClick = onSettings, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Manage IDs") }
    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun SettingsStage(
    state: HealthUiState,
    onBack: () -> Unit,
    onSelect: (String) -> Unit,
    onConfirm: () -> Unit,
    onAdd: (String) -> Unit,
    onDeleteParticipant: (String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onEnterResearchDemo: (Int) -> Unit,
) {
    var newId by remember { mutableStateOf("") }
    var pendingParticipant by remember { mutableStateOf<String?>(null) }
    var pendingSession by remember { mutableStateOf<String?>(null) }
    Stage {
        Button(onClick = onBack, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("BACK") }
        Text("PARTICIPANTS", style = MaterialTheme.typography.titleSmall)
        Text("Selected: ${state.participantId}", style = MaterialTheme.typography.titleMedium)
        if (!state.isParticipantConfirmed && state.participantId != "LEGACY") {
            Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("CONFIRM ID") }
        }
        state.participantIds.forEach { id ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = { onSelect(id) }, modifier = Modifier.weight(1f).height(48.dp)) { Text(id) }
                Button(onClick = { pendingParticipant = id }, modifier = Modifier.size(48.dp)) { Text("X") }
            }
        }
        if (pendingParticipant != null) {
            Text("Remove $pendingParticipant from the list? Its baseline and data stay saved. The ID cannot be reused.",
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            Button(onClick = {
                pendingParticipant?.let(onDeleteParticipant)
                pendingParticipant = null
            }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("REMOVE ID") }
            Button(onClick = { pendingParticipant = null }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("KEEP ID") }
        }
        Text("Add ID (1-10: A-Z, 0-9, _)", style = MaterialTheme.typography.bodySmall)
        BasicTextField(value = newId, onValueChange = { newId = it.take(20) }, singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            textStyle = TextStyle(color = Color.White, textAlign = TextAlign.Center),
            modifier = Modifier.fillMaxWidth().background(Color.DarkGray, CircleShape).padding(10.dp))
        Button(onClick = { onAdd(newId); newId = "" }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("ADD ID") }
        Button(onClick = { onSelect("LEGACY") }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Legacy archive") }
        Text("SESSIONS · ${state.participantId}", style = MaterialTheme.typography.titleSmall)
        if (!state.isParticipantConfirmed) Text("Confirm this ID to manage sessions", style = MaterialTheme.typography.bodySmall)
        if (state.sessions.isEmpty()) Text("No saved sessions", style = MaterialTheme.typography.bodySmall)
        state.sessions.asReversed().forEach { session ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${session.validReadingCount} readings", modifier = Modifier.weight(1f))
                Button(onClick = { pendingSession = session.sessionId }, enabled = state.isParticipantConfirmed,
                    modifier = Modifier.size(48.dp)) { Text("X") }
            }
        }
        if (pendingSession != null) {
            Text("Delete this session, its measurements and feedback on watch and phone? This cannot be undone. Exported copies remain.",
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            Button(onClick = {
                pendingSession?.let(onDeleteSession)
                pendingSession = null
            }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("DELETE SESSION") }
            Button(onClick = { pendingSession = null }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("KEEP SESSION") }
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (state.researchDemoAvailable && !state.isCalibrating && !state.isRecording &&
            !state.feedbackPrompt && state.warningLevel == 0) {
            Text("RESEARCH DEMO", style = MaterialTheme.typography.titleSmall)
            Text("DEMO — SIMULATED DATA", color = MaterialTheme.colorScheme.error)
            Button(onClick = { onEnterResearchDemo(1); pendingSession = null },
                modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Demo Level 1") }
            Button(onClick = { onEnterResearchDemo(2); pendingSession = null },
                modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Demo Level 2") }
        }
    }
}

@Composable
private fun CalibrationStage(state: HealthUiState, onStop: () -> Unit) {
    val fraction = (state.calibrationCount.toFloat() / state.calibrationTarget.coerceAtLeast(1))
        .coerceIn(0f, 1f)
    var stalled by remember(state.baselineStatus, state.calibrationCount) { mutableStateOf(false) }
    LaunchedEffect(state.baselineStatus, state.calibrationCount) {
        delay(8_000L)
        stalled = true
    }
    FixedStage {
        Text("SIT STILL  ·  ${state.participantId}", style = MaterialTheme.typography.titleSmall)
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(72.dp)) {
                drawArc(Color.DarkGray, -90f, 360f, false, style = Stroke(7.dp.toPx(), cap = StrokeCap.Round))
                drawArc(Color(0xFF80CBC4), -90f, 360f * fraction, false, style = Stroke(7.dp.toPx(), cap = StrokeCap.Round))
            }
            Text("${state.calibrationCount}/${state.calibrationTarget}", style = MaterialTheme.typography.titleLarge)
        }
        Text(if (stalled) "Waiting for valid readings. Check watch fit and stay still."
            else calibrationStatus(state), maxLines = 2, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
        Button(onClick = onStop, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("CANCEL") }
    }
}

@Composable
private fun LiveStage(state: HealthUiState, onPauseToggle: () -> Unit, onStop: () -> Unit) = FixedStage {
    Text(if (state.isPaused) "PAUSED  ·  ${state.participantId}" else "RECORDING  ·  ${state.participantId}",
        style = MaterialTheme.typography.titleSmall, maxLines = 1)
    Text(state.heartRate?.let { "$it BPM" } ?: "HR --", style = MaterialTheme.typography.displaySmall)
    Text(state.rmssd?.let { "RMSSD ${"%.1f".format(Locale.getDefault(), it)} ms" } ?: "RMSSD --",
        style = MaterialTheme.typography.titleMedium, maxLines = 1)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        Button(onClick = onPauseToggle, modifier = Modifier.weight(1f).height(52.dp)) {
            Text(if (state.isPaused) "RESUME" else "PAUSE", style = MaterialTheme.typography.labelMedium)
        }
        Button(onClick = onStop, modifier = Modifier.weight(1f).height(52.dp)) {
            Text("STOP", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun AlertStage(state: HealthUiState, onResponse: (String) -> Unit, onCancel: () -> Unit) {
    val level = state.feedbackLevel.takeIf { it > 0 } ?: state.warningLevel
    val sos = level == 3
    FixedStage(modifier = if (sos) Modifier.background(Color(0xFF7F1D1D), CircleShape) else Modifier) {
        if (state.isResearchDemo) {
            Text("DEMO — SIMULATED DATA", color = Color.Yellow, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
        Text(
            if (sos) "LEVEL 3  ·  SOS DEMO" else "LEVEL $level ALERT",
            color = if (sos) Color.White else MaterialTheme.colorScheme.error,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        if (sos) {
            Text("${state.feedbackSecondsRemaining}s", color = Color.White, style = MaterialTheme.typography.displaySmall)
            Text("Simulation only", color = Color.White, style = MaterialTheme.typography.bodySmall)
            Button(onClick = onCancel, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("CANCEL SOS") }
        } else {
            Text("How do you feel?", style = MaterialTheme.typography.titleMedium)
            Text("${state.feedbackSecondsRemaining}s", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = { onResponse("Normal") }, modifier = Modifier.weight(1f).height(52.dp)) { Text("Normal", style = MaterialTheme.typography.labelMedium) }
                Button(onClick = { onResponse("Not really") }, modifier = Modifier.weight(1f).height(52.dp)) { Text("Not well", style = MaterialTheme.typography.labelMedium) }
            }
        }
    }
}

@Composable
private fun ResultStage(summary: SessionSummary, onDone: () -> Unit, onExport: () -> Unit) = Stage {
    Text("SAVED", style = MaterialTheme.typography.titleLarge)
    Text(summary.participantId, style = MaterialTheme.typography.titleMedium)
    Button(onClick = onDone, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("DONE") }
    Text("Session details", style = MaterialTheme.typography.titleSmall)
    Text("${summary.validReadingCount} valid readings")
    Text(summary.averageHeartRateBpm?.let { "Average HR %.1f BPM".format(it) } ?: "Average HR —")
    Text(summary.averageRmssdMs?.let { "Average RMSSD %.1f ms".format(it) } ?: "Average RMSSD —")
    Button(onClick = onExport, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Export") }
}

private fun calibrationStatus(state: HealthUiState): String = when {
    state.error != null -> state.error
    state.baselineStatus.startsWith("Settling") -> "Settling signal. Keep still."
    state.calibrationCount == 0 -> "Waiting for valid IBI readings"
    else -> "Collecting valid readings"
}

/** Scrollable content stays inside the usable center of a round display. */
@Composable
private fun Stage(content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = maxWidth * 0.14f, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) { content() }
    }
}

/** Critical controls never depend on scrolling. */
@Composable
private fun FixedStage(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().then(modifier)) {
        Column(
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = maxWidth * 0.14f, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) { content() }
    }
}
