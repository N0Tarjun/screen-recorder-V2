package com.yourname.screenrecordx.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.yourname.screenrecordx.ui.viewmodel.RecordingState
import com.yourname.screenrecordx.ui.viewmodel.RecordingViewModel

@Composable
fun MainScreen(
    viewModel: RecordingViewModel,
    onRequestPermission: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToRecordings: () -> Unit
) {
    val isRecording by viewModel.isRecording.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val recordingState by viewModel.recordingState.collectAsState()
    val isEmulator = viewModel.isEmulator()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "ReplayX",
            style = MaterialTheme.typography.displayMedium
        )
        
        // Emulator warning
        if (isEmulator) {
            Spacer(modifier = Modifier.height(16.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp)
                ) {
                    Text(
                        text = "⚠️ Emulator Detected",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Screen recording is not supported on emulators. Please use a physical Android device to test this feature.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }
        
        Spacer(modifier = Modifier.height(16.dp))
        
        // Show error message if any
        errorMessage?.let { error ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { viewModel.clearError() }) {
                        Text("✕")
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
        
        // Recording status
        when (val state = recordingState) {
            is RecordingState.Starting -> {
                CircularProgressIndicator(modifier = Modifier.size(48.dp))
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Starting recording...",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            is RecordingState.Recording -> {
                Text(
                    text = "Recording Active",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            is RecordingState.ClipSaved -> {
                Text(
                    text = "Clip saved!",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(8.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Text(
                            text = "Location:",
                            style = MaterialTheme.typography.labelSmall
                        )
                        Text(
                            text = state.filePath,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }
            is RecordingState.Error -> {
                Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
            else -> {
                Text(
                    text = "Recording Inactive",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
        
        settings?.let { currentSettings ->
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Buffer: ${currentSettings.bufferDuration.displayName}",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        
        Spacer(modifier = Modifier.height(48.dp))
        
        val context = LocalContext.current
        
        Button(
            onClick = {
                if (isRecording) {
                    viewModel.stopRecording(context)
                } else {
                    // Manual start if auto-start failed
                    onRequestPermission()
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            ),
            enabled = recordingState !is RecordingState.Starting
        ) {
            Text(
                text = if (isRecording) "Stop Recording" else "Start Recording (Auto-start on launch)",
                style = MaterialTheme.typography.titleMedium
            )
        }
        
        Spacer(modifier = Modifier.height(16.dp))
        
        OutlinedButton(
            onClick = { viewModel.saveClip(context) },
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            enabled = isRecording
        ) {
            Text("Save Clip")
        }
        
        Spacer(modifier = Modifier.height(16.dp))
        
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TextButton(
                onClick = onNavigateToRecordings,
                modifier = Modifier.weight(1f)
            ) {
                Text("My Recordings")
            }
            
            TextButton(
                onClick = onNavigateToSettings,
                modifier = Modifier.weight(1f)
            ) {
                Text("Settings")
            }
        }
    }
}
