package com.yourname.screenrecordx.data

enum class BufferDuration(val seconds: Int, val displayName: String) {
    SECONDS_15(15, "15 seconds"),
    SECONDS_30(30, "30 seconds"),
    MINUTES_1(60, "1 minute"),
    MINUTES_2(120, "2 minutes"),
    MINUTES_5(300, "5 minutes");

    companion object {
        fun fromSeconds(seconds: Int): BufferDuration {
            return values().find { it.seconds == seconds } ?: SECONDS_30
        }
    }
}




