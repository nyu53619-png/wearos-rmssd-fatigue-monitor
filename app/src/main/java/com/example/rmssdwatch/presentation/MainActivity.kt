/* While this template provides a good starting point for using Wear Compose, you can always
 * take a look at https://github.com/android/wear-os-samples/tree/main/ComposeStarter to find the
 * most up to date changes to the libraries and their usages.
 */

package com.example.rmssdwatch.presentation

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import androidx.wear.compose.ui.tooling.preview.WearPreviewDevices
import androidx.wear.compose.ui.tooling.preview.WearPreviewFontScales
import com.example.rmssdwatch.health.Measurement
import com.example.rmssdwatch.health.MeasurementCsvExporter
import com.example.rmssdwatch.health.SessionSummary
import com.example.rmssdwatch.presentation.theme.RMSSDWatchTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class HealthUiState(
    val participantId: String = "P01",
    val participantIds: List<String> = emptyList(),
    val isParticipantConfirmed: Boolean = false,
    val sessions: List<SessionSummary> = emptyList(),
    val isCalibrating: Boolean = false,
    val calibrationCount: Int = 0,
    val calibrationTarget: Int = 30,
    val sessionResult: SessionSummary? = null,
    val connection: String = "Sensors idle",
    val isRecording: Boolean = false,
    val isPaused: Boolean = false,
    val heartRate: Int? = null,
    val rmssd: Double? = null,
    val error: String? = null,
    val warningLevel: Int = 0,
    val warningMessage: String = "",
    val skinTemperatureC: Double? = null,
    val ambientTemperatureC: Double? = null,
    val feedbackPrompt: Boolean = false,
    val isResearchDemo: Boolean = false,
    val researchDemoAvailable: Boolean = false,
    val feedbackLevel: Int = 0,
    val feedbackSecondsRemaining: Int = 0,
    val feedbackRmssd: Double? = null,
    val feedbackSkinTemperature: Double? = null,
    val feedbackDeviationPercent: Double? = null,
    val feedbackTimestamp: Long? = null,
    val sosFallbackTriggered: Boolean = false,
    val baselineStatus: String = "No resting baseline. Calibrate before automatic warnings.",
    val hasValidBaseline: Boolean = false,
    val baselineVersionId: String? = null,
    val validIbiSampleCount: Int = 0,
    val signalStatus: String = "",
    val history: List<Measurement> = emptyList(),
)

class MainActivity : ComponentActivity() {
    private var uiState by mutableStateOf(HealthUiState())
    private var showTrend by mutableStateOf(false)
    private var recordingService: RecordingService? = null
    private var serviceBound = false
    private val stateObserver: (HealthUiState) -> Unit = {
        if (it.calibrationCount != uiState.calibrationCount || it.isCalibrating != uiState.isCalibrating) {
            Log.i("RmssdCalibrationDiag", "activityProgress=${it.calibrationCount}/${it.calibrationTarget} calibrating=${it.isCalibrating}")
        }
        uiState = it
    }
    private val serviceConnection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: android.content.ComponentName, binder: android.os.IBinder) {
            recordingService = (binder as RecordingService.LocalBinder).service.also {
                it.requireParticipantConfirmation()
                it.observe(stateObserver)
            }
        }

        override fun onServiceDisconnected(name: android.content.ComponentName) {
            recordingService = null
            uiState = uiState.copy(connection = "Measurement service disconnected", isRecording = false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sensorPermissions = if (Build.VERSION.SDK_INT >= 36) {
            arrayOf(
                "android.permission.health.READ_HEART_RATE",
                "android.permission.health.READ_SKIN_TEMPERATURE",
                Manifest.permission.ACTIVITY_RECOGNITION,
            )
        } else {
            arrayOf(Manifest.permission.BODY_SENSORS, Manifest.permission.ACTIVITY_RECOGNITION)
        }
        val requiredPermissions = if (Build.VERSION.SDK_INT >= 33)
            sensorPermissions + Manifest.permission.POST_NOTIFICATIONS else sensorPermissions
        val missingPermissions = requiredPermissions.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missingPermissions.isNotEmpty()) requestPermissions(missingPermissions.toTypedArray(), 100)
        setContent {
            WearFlowScreens(
                state = uiState,
                showTrend = showTrend,
                onRecordingChange = { recording ->
                    if (recording) launchRecordingAction(RecordingService.ACTION_START)
                    else recordingService?.stopRecording()
                },
                onPauseToggle = { recordingService?.togglePause() },
                onTrendChange = { showTrend = it },
                onExport = ::exportHistory,
                onManualSos = { launchRecordingAction(RecordingService.ACTION_MANUAL_SOS) },
                onClearSos = { recordingService?.dismissSos() },
                onFeedbackResponse = { recordingService?.respond(it) },
                onCalibrate = { if (uiState.hasValidBaseline) launchRecordingAction(RecordingService.ACTION_START)
                    else launchRecordingAction(RecordingService.ACTION_CALIBRATE) },
                onRecalibrate = { launchRecordingAction(RecordingService.ACTION_CALIBRATE) },
                onParticipantChange = { id -> recordingService?.selectParticipant(id) },
                onParticipantConfirm = { recordingService?.confirmParticipant() },
                onParticipantAdd = { id -> recordingService?.addParticipant(id) },
                onParticipantDelete = { id -> recordingService?.retireParticipant(id) },
                onSessionDelete = { id -> recordingService?.deleteSession(id) },
                onDone = { recordingService?.clearSessionResult() },
                onEnterResearchDemo = { level -> recordingService?.startResearchDemo(level) },
            )
        }
    }

    override fun onStart() {
        super.onStart()
        serviceBound = bindService(
            Intent(this, RecordingService::class.java),
            serviceConnection,
            BIND_AUTO_CREATE,
        )
        if (!serviceBound) uiState = uiState.copy(error = "Could not connect to measurement service")
    }

    override fun onStop() {
        recordingService?.removeObserver(stateObserver)
        recordingService = null
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
        }
        super.onStop()
    }

    private fun launchRecordingAction(action: String) {
        runCatching {
            startForegroundService(Intent(this, RecordingService::class.java).setAction(action))
        }.onFailure { uiState = uiState.copy(error = it.message ?: "Could not start measurement service") }
    }

    private fun exportHistory() {
        if (uiState.history.isEmpty()) {
            uiState = uiState.copy(error = "No saved readings to export")
            return
        }
        val file = MeasurementCsvExporter.createCsvFile(this, uiState.history)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_SUBJECT, "RMSSD Watch measurement history")
            putExtra(Intent.EXTRA_STREAM, MeasurementCsvExporter.contentUri(this@MainActivity, file))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, "Export CSV"))
    }
}

@Composable
fun WearApp(
    state: HealthUiState,
    showTrend: Boolean = false,
    onRecordingChange: (Boolean) -> Unit,
    onTrendChange: (Boolean) -> Unit = {},
    onExport: () -> Unit = {},
    onManualSos: () -> Unit = {},
    onClearSos: () -> Unit = {},
    onFeedbackResponse: (String) -> Unit = {},
    onCalibrate: () -> Unit = {},
    onRecalibrate: () -> Unit = {},
) {
    RMSSDWatchTheme {
        AppScaffold {
            if (state.warningLevel == 3) {
                EmergencySimulationScreen(
                    state = state,
                    onResponse = onFeedbackResponse,
                    onDismiss = onClearSos,
                )
                return@AppScaffold
            }
            if (state.feedbackPrompt) {
                FeedbackScreen(state = state, onResponse = onFeedbackResponse)
                return@AppScaffold
            }
            val listState = rememberTransformingLazyColumnState()
            val transformationSpec = rememberTransformationSpec()
            ScreenScaffold(
                scrollState = listState,
                edgeButton = {
                    EdgeButton(
                        onClick = { onTrendChange(!showTrend) },
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ),
                    ) {
                        Text(if (showTrend) "Live" else "Trend")
                    }
                },
            ) { contentPadding -> // ScreenScaffold provides default padding; adjust as needed
                TransformingLazyColumn(contentPadding = contentPadding, state = listState) {
                    if (showTrend) {
                        item {
                            TrendScreen(
                                history = state.history,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                                onExport = onExport,
                            )
                        }
                    } else {
                    item {
                        ListHeader(
                            modifier =
                                Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                            transformation = SurfaceTransformation(transformationSpec),
                        ) {
                            Text(text = "RMSSD Watch")
                        }
                    }
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .padding(horizontal = 8.dp)
                                .transformedHeight(this, transformationSpec),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(state.connection)
                            Text(state.baselineStatus)
                            if (state.isRecording) Text("Valid IBI samples: ${state.validIbiSampleCount}")
                            if (state.signalStatus.isNotEmpty()) Text(state.signalStatus)
                            Text(state.heartRate?.let { "$it bpm" } ?: "Heart rate —")
                            Text(state.rmssd?.let { "RMSSD ${"%.1f".format(it)} ms" } ?: "RMSSD —")
                            Text(state.skinTemperatureC?.let { "Wrist skin ${"%.1f".format(it)} °C" } ?: "Wrist skin temp —")
                            Text(state.ambientTemperatureC?.let { "Ambient ${"%.1f".format(it)} °C" } ?: "Ambient temp —")
                            Text("Prototype; relative mock thresholds for statistical/biofeedback evaluation only. No diagnosis or fever detection.")
                            if (state.warningLevel > 0) {
                                Text("DEMO ALERT — LEVEL ${state.warningLevel}: ${state.warningMessage}", color = MaterialTheme.colorScheme.error)
                            }
                            state.error?.let { Text("Error: $it") }
                        }
                    }
                    item {
                        Button(onClick = onCalibrate, modifier = Modifier.fillMaxWidth()) {
                            Text("Start resting baseline")
                        }
                    }
                    item {
                        Button(
                            onClick = { onRecordingChange(!state.isRecording) },
                            modifier = Modifier.fillMaxWidth()
                                .transformedHeight(this, transformationSpec),
                            transformation = SurfaceTransformation(transformationSpec),
                        ) {
                            Text(if (state.isRecording) "Stop" else "Start")
                        }
                    }
                    item {
                        Button(onClick = onManualSos, modifier = Modifier.fillMaxWidth()) {
                            Text("Simulate SOS (demo)")
                        }
                    }
                    item {
                        Text(
                            text = "History",
                            modifier = Modifier.fillMaxWidth()
                                .padding(top = 8.dp)
                                .transformedHeight(this, transformationSpec),
                        )
                    }
                    if (state.history.isEmpty()) {
                        item {
                            Text(
                                text = "No saved readings",
                                modifier = Modifier.fillMaxWidth()
                                    .transformedHeight(this, transformationSpec),
                            )
                        }
                    } else {
                        state.history.forEach { measurement ->
                            item {
                                Text(
                                    text = "${formatTimestamp(measurement.timestamp)}  " +
                                        "${measurement.heartRate} bpm  RMSSD ${"%.1f".format(measurement.rmssd)} ms",
                                    modifier = Modifier.fillMaxWidth()
                                        .transformedHeight(this, transformationSpec),
                                )
                            }
                        }
                    }
                    }

                }
            }
        }
    }
}

private fun formatTimestamp(timestamp: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))

@WearPreviewDevices
@WearPreviewFontScales
@Composable
fun DefaultPreview() {
    WearFlowScreens(
        state = HealthUiState(connection = "Connected"),
        showTrend = false,
        onRecordingChange = {},
        onPauseToggle = {},
        onTrendChange = {},
        onExport = {},
        onManualSos = {},
        onClearSos = {},
        onFeedbackResponse = {},
        onCalibrate = {},
                onRecalibrate = {},
        onParticipantChange = {},
        onParticipantConfirm = {},
        onParticipantAdd = {},
        onParticipantDelete = {},
        onSessionDelete = {},
        onDone = {},
        onEnterResearchDemo = {},
    )
}
