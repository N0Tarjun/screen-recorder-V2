package com.yourname.screenrecordx.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import android.util.Log

class RecordingsViewModel(
    private val context: android.content.Context?
) : ViewModel() {
    private val _recordings = MutableStateFlow<List<File>>(emptyList())
    val recordings: StateFlow<List<File>> = _recordings.asStateFlow()
    
    init {
        loadRecordings()
    }
    
    fun loadRecordings() {
        viewModelScope.launch {
            try {
                // Get the clips directory
                val clipsDir = getClipsDirectory()
                if (clipsDir != null && clipsDir.exists()) {
                    val files = clipsDir.listFiles { file ->
                        file.isFile && file.name.endsWith(".mp4", ignoreCase = true)
                    }?.sortedByDescending { it.lastModified() } ?: emptyList()
                    
                    _recordings.value = files.toList()
                    Log.d("RecordingsViewModel", "Loaded ${files.size} recordings")
                } else {
                    _recordings.value = emptyList()
                    Log.d("RecordingsViewModel", "Clips directory does not exist")
                }
            } catch (e: Exception) {
                Log.e("RecordingsViewModel", "Failed to load recordings", e)
                _recordings.value = emptyList()
            }
        }
    }
    
    fun deleteRecording(file: File) {
        viewModelScope.launch {
            try {
                if (file.exists() && file.delete()) {
                    Log.d("RecordingsViewModel", "Deleted recording: ${file.name}")
                    loadRecordings() // Reload list
                } else {
                    Log.w("RecordingsViewModel", "Failed to delete recording: ${file.name}")
                }
            } catch (e: Exception) {
                Log.e("RecordingsViewModel", "Error deleting recording", e)
            }
        }
    }
    
    private fun getClipsDirectory(): File? {
        if (context == null) return null
        
        // Try external files directory first (more reliable)
        val externalDir = context.getExternalFilesDir("clips")
        if (externalDir != null) {
            externalDir.mkdirs()
            return externalDir
        }
        
        // Fallback to internal files directory
        val internalDir = File(context.filesDir, "clips")
        internalDir.mkdirs()
        return internalDir
    }
    
    companion object {
        fun getClipsDirectory(context: android.content.Context): File {
            // Try external files directory first (more reliable)
            val externalDir = context.getExternalFilesDir("clips")
            if (externalDir != null) {
                externalDir.mkdirs()
                return externalDir
            }
            
            // Fallback to internal files directory
            val internalDir = File(context.filesDir, "clips")
            internalDir.mkdirs()
            return internalDir
        }
    }
}

class RecordingsViewModelFactory(
    private val context: android.content.Context
) : androidx.lifecycle.ViewModelProvider.Factory {
    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(RecordingsViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return RecordingsViewModel(context) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}

