package com.yourname.screenrecordx.ui.viewmodel

sealed class RecordingState {
    object Idle : RecordingState()
    object Starting : RecordingState()
    data class Recording(val message: String = "Recording active") : RecordingState()
    data class Error(val message: String) : RecordingState()
    data class ClipSaved(val filePath: String) : RecordingState()
}




