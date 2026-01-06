package com.yourname.screenrecordx.ui.viewmodel

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.projection.MediaProjectionManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.yourname.screenrecordx.data.PreferencesManager
import com.yourname.screenrecordx.data.RecordingSettings
import com.yourname.screenrecordx.service.ScreenCaptureService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class RecordingViewModel(private val preferencesManager: PreferencesManager) : ViewModel() {
    
    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()
    
    private val _recordingState = MutableStateFlow<RecordingState>(RecordingState.Idle)
    val recordingState: StateFlow<RecordingState> = _recordingState.asStateFlow()
    
    private val _settings = MutableStateFlow<RecordingSettings?>(null)
    val settings: StateFlow<RecordingSettings?> = _settings.asStateFlow()
    
    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()
    
    init {
        viewModelScope.launch {
            preferencesManager.settingsFlow.collect { settings ->
                _settings.value = settings
            }
        }
    }

    // Screen capture request is now handled via ActivityResultLauncher in MainActivity

    fun startRecording(context: Context, resultCode: Int, resultData: Intent) {
        viewModelScope.launch {
            try {
                _recordingState.value = RecordingState.Starting
                _errorMessage.value = null
                
                val settings = preferencesManager.getSettings()
                val intent = Intent(context, ScreenCaptureService::class.java).apply {
                    action = ScreenCaptureService.ACTION_START
                    putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, resultData)
                    putExtra(ScreenCaptureService.EXTRA_SETTINGS, settings)
                }
                
                try {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        context.startForegroundService(intent)
                    } else {
                        @Suppress("DEPRECATION")
                        context.startService(intent)
                    }
                } catch (e: IllegalStateException) {
                    // Service might already be running or context issue
                    android.util.Log.e("RecordingViewModel", "Cannot start service", e)
                    _isRecording.value = false
                    _recordingState.value = RecordingState.Error("Cannot start recording service: ${e.message}")
                    _errorMessage.value = "Cannot start recording service. Please try again."
                    return@launch
                } catch (e: SecurityException) {
                    // Permission issue
                    android.util.Log.e("RecordingViewModel", "Permission denied", e)
                    _isRecording.value = false
                    _recordingState.value = RecordingState.Error("Permission denied. Please grant screen recording permission.")
                    _errorMessage.value = "Permission denied. Please grant screen recording permission."
                    return@launch
                }
                
                // Give service a moment to start, then assume it's recording
                // The service will broadcast an error if something goes wrong
                kotlinx.coroutines.delay(500)
                
                // Only set as recording if no error occurred
                if (_recordingState.value !is RecordingState.Error) {
                    _isRecording.value = true
                    _recordingState.value = RecordingState.Recording()
                }
            } catch (e: Exception) {
                android.util.Log.e("RecordingViewModel", "Failed to start recording", e)
                _isRecording.value = false
                _recordingState.value = RecordingState.Error("Failed to start recording: ${e.message ?: "Unknown error"}")
                _errorMessage.value = "Failed to start recording: ${e.message ?: "Unknown error"}"
            }
        }
    }

    fun stopRecording(context: Context) {
        try {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_STOP
            }
            context.startService(intent)
            _isRecording.value = false
            _recordingState.value = RecordingState.Idle
        } catch (e: Exception) {
            android.util.Log.e("RecordingViewModel", "Failed to stop recording", e)
            _errorMessage.value = "Failed to stop recording: ${e.message}"
        }
    }

    fun saveClip(context: Context) {
        android.util.Log.d("RecordingViewModel", "=== SAVE CLIP PRESSED ===")
        viewModelScope.launch {
            val settings = preferencesManager.getSettings()
            val duration = settings.bufferDuration.seconds
            android.util.Log.d("RecordingViewModel", "Requesting save clip for duration: $duration seconds, isRecording: ${_isRecording.value}")
            
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_SAVE_CLIP
                putExtra("duration", duration)
            }
            context.startService(intent)
            android.util.Log.d("RecordingViewModel", "Save clip intent sent to service")
        }
    }
    
    fun clearError() {
        _errorMessage.value = null
        _recordingState.value = RecordingState.Idle
    }
    
    fun handleRecordingError(error: String) {
        _isRecording.value = false
        _recordingState.value = RecordingState.Error(error)
        _errorMessage.value = error
    }
    
    fun handleClipSaved(filePath: String) {
        _recordingState.value = RecordingState.ClipSaved(filePath)
    }
    
    fun isEmulator(): Boolean {
        return android.os.Build.FINGERPRINT.startsWith("generic")
            || android.os.Build.FINGERPRINT.startsWith("unknown")
            || android.os.Build.MODEL.contains("google_sdk")
            || android.os.Build.MODEL.contains("Emulator")
            || android.os.Build.MODEL.contains("Android SDK built for x86")
            || android.os.Build.MANUFACTURER.contains("Genymotion")
            || (android.os.Build.BRAND.startsWith("generic") && android.os.Build.DEVICE.startsWith("generic"))
            || "google_sdk" == android.os.Build.PRODUCT
    }

    fun updateBufferDuration(duration: com.yourname.screenrecordx.data.BufferDuration) {
        viewModelScope.launch {
            preferencesManager.updateBufferDuration(duration)
        }
    }

    fun updateVideoQuality(quality: com.yourname.screenrecordx.data.VideoQuality) {
        viewModelScope.launch {
            preferencesManager.updateVideoQuality(quality)
        }
    }

    fun updateFrameRate(frameRate: com.yourname.screenrecordx.data.FrameRate) {
        viewModelScope.launch {
            preferencesManager.updateFrameRate(frameRate)
        }
    }

    fun updateEnableAudio(enabled: Boolean) {
        viewModelScope.launch {
            preferencesManager.updateEnableAudio(enabled)
        }
    }

    fun updateEnableFloatingButton(enabled: Boolean) {
        viewModelScope.launch {
            preferencesManager.updateEnableFloatingButton(enabled)
        }
    }

    companion object {
        const val REQUEST_CODE_SCREEN_CAPTURE = 1000
    }
}

class RecordingViewModelFactory(
    private val preferencesManager: PreferencesManager
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(RecordingViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return RecordingViewModel(preferencesManager) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
