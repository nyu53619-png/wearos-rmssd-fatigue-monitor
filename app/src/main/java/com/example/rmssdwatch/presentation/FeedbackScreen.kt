package com.example.rmssdwatch.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.Text

@Composable
fun FeedbackScreen(state: HealthUiState, onResponse: (String) -> Unit) {
    TransformingLazyColumn(
        state = rememberTransformingLazyColumnState(),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text("LEVEL ${state.feedbackLevel} DEMO ALERT", fontWeight = FontWeight.Bold) }
        item { Text("Are you feeling well right now?") }
        item { Text("Respond within ${state.feedbackSecondsRemaining}s") }
        item {
            Text(
                "RMSSD ${state.feedbackRmssd?.let { "%.1f ms".format(it) } ?: "--"} | " +
                    "skin ${state.feedbackSkinTemperature?.let { "%.1f C".format(it) } ?: "--"} | " +
                    "baseline drop ${state.feedbackDeviationPercent?.let { "%.1f%%".format(it) } ?: "--"}",
            )
        }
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
}
