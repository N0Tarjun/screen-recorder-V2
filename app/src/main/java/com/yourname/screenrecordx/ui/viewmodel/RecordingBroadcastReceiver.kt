package com.yourname.screenrecordx.ui.viewmodel

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class RecordingBroadcastReceiver(
    private val onError: (String) -> Unit,
    private val onClipSaved: (String) -> Unit
) : BroadcastReceiver() {
    companion object {
        private const val TAG = "RecordingBroadcastReceiver"
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        when (intent?.action) {
            "com.yourname.screenrecordx.RECORDING_ERROR" -> {
                val error = intent.getStringExtra("error") ?: "Unknown error"
                Log.e(TAG, "Recording error: $error")
                onError(error)
            }
            "com.yourname.screenrecordx.CLIP_SAVED" -> {
                val filePath = intent.getStringExtra("file_path") ?: ""
                Log.d(TAG, "Clip saved: $filePath")
                onClipSaved(filePath)
            }
        }
    }
}




