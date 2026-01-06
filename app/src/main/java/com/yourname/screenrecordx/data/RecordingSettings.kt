package com.yourname.screenrecordx.data

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

@Parcelize
data class RecordingSettings(
    val bufferDuration: BufferDuration = BufferDuration.SECONDS_30,
    val videoQuality: VideoQuality = VideoQuality.P720,
    val frameRate: FrameRate = FrameRate.FPS_30,
    val enableAudio: Boolean = false,
    val enableFloatingButton: Boolean = true
) : Parcelable
