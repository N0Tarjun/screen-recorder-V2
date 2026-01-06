package com.yourname.screenrecordx.data

enum class FrameRate(val fps: Int, val displayName: String) {
    FPS_30(30, "30 FPS"),
    FPS_60(60, "60 FPS");

    companion object {
        fun fromFps(fps: Int): FrameRate {
            return values().find { it.fps == fps } ?: FPS_30
        }
    }
}




