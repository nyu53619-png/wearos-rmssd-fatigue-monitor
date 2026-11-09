package com.example.rmssdwatch.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.Text
import androidx.compose.runtime.Composable

/** Level 3 is deliberately an unmistakable, dismissible software simulation. */
@Composable
fun EmergencySimulationScreen(
    state: HealthUiState,
    onResponse: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    TransformingLazyColumn(
        state = rememberTransformingLazyColumnState(),
        modifier = Modifier.fillMaxSize().background(Color(0xFF7F1D1D)),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text(
                "LEVEL 3 - SOS SIMULATION",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            Text(
                when {
                    state.feedbackPrompt -> "${state.feedbackSecondsRemaining}s remaining"
                    state.sosFallbackTriggered -> "Simulated fallback triggered"
                    else -> "Simulation active"
                },
                color = Color.White,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            Text(
                "No call or message is sent to emergency services.",
                color = Color.White,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (state.warningMessage.isNotBlank()) {
            item {
                Text(
                    state.warningMessage,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (state.feedbackPrompt) {
            item {
                Button(onClick = { onResponse("Normal") }, modifier = Modifier.fillMaxWidth()) {
                    Text("Normal")
                }
            }
            item {
                Button(onClick = { onResponse("Not really") }, modifier = Modifier.fillMaxWidth()) {
                    Text("Not well")
                }
            }
        }
        item {
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Text("Dismiss demo")
            }
        }
    }
}
