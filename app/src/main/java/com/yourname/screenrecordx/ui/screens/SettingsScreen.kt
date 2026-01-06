package com.yourname.screenrecordx.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.yourname.screenrecordx.data.*
import com.yourname.screenrecordx.ui.viewmodel.RecordingViewModel

@OptIn(ExperimentalMaterial3Api::class)

@Composable
fun SettingsScreen(
    viewModel: RecordingViewModel,
    onBack: () -> Unit
) {
    val settings by viewModel.settings.collectAsState()
    
    if (settings == null) {
        CircularProgressIndicator()
        return
    }

    val currentSettings = settings!!

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        // Top App Bar with back button
        TopAppBar(
            title = { Text("Settings") },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            }
        )
        
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
        
        // Buffer Duration
        SettingsSection(title = "Buffer Duration") {
            BufferDuration.values().forEach { duration ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(duration.displayName)
                    RadioButton(
                        selected = currentSettings.bufferDuration == duration,
                        onClick = { viewModel.updateBufferDuration(duration) }
                    )
                }
            }
        }
        
        Spacer(modifier = Modifier.height(24.dp))
        
        // Video Quality
        SettingsSection(title = "Video Quality") {
            VideoQuality.values().forEach { quality ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(quality.displayName)
                    RadioButton(
                        selected = currentSettings.videoQuality == quality,
                        onClick = { viewModel.updateVideoQuality(quality) }
                    )
                }
            }
        }
        
        Spacer(modifier = Modifier.height(24.dp))
        
        // Frame Rate
        SettingsSection(title = "Frame Rate") {
            FrameRate.values().forEach { frameRate ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(frameRate.displayName)
                    RadioButton(
                        selected = currentSettings.frameRate == frameRate,
                        onClick = { viewModel.updateFrameRate(frameRate) }
                    )
                }
            }
        }
        
        Spacer(modifier = Modifier.height(24.dp))
        
        // Toggles
        SettingsSection(title = "Options") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Record Audio")
                Switch(
                    checked = currentSettings.enableAudio,
                    onCheckedChange = { viewModel.updateEnableAudio(it) }
                )
            }
            
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Floating Button")
                Switch(
                    checked = currentSettings.enableFloatingButton,
                    onCheckedChange = { viewModel.updateEnableFloatingButton(it) }
                )
            }
        }
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            content()
        }
    }
}
