package com.yourname.screenrecordx.data

enum class VideoQuality(val width: Int, val height: Int, val bitrate: Int, val displayName: String) {
    P720(1280, 720, 4_000_000, "720p"),
    P1080(1920, 1080, 8_000_000, "1080p"),
    ADAPTIVE(0, 0, 0, "Adaptive");

    companion object {
        fun fromDisplayName(name: String): VideoQuality {
            return values().find { it.displayName == name } ?: P720
        }
    }
}




