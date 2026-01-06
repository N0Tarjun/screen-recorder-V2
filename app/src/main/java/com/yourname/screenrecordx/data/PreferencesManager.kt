package com.yourname.screenrecordx.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "replayx_settings")

class PreferencesManager(private val context: Context) {
    companion object {
        private val BUFFER_DURATION_KEY = intPreferencesKey("buffer_duration")
        private val VIDEO_QUALITY_KEY = intPreferencesKey("video_quality")
        private val FRAME_RATE_KEY = intPreferencesKey("frame_rate")
        private val ENABLE_AUDIO_KEY = booleanPreferencesKey("enable_audio")
        private val ENABLE_FLOATING_BUTTON_KEY = booleanPreferencesKey("enable_floating_button")
    }

    val settingsFlow: Flow<RecordingSettings> = context.dataStore.data.map { preferences ->
        RecordingSettings(
            bufferDuration = BufferDuration.fromSeconds(
                preferences[BUFFER_DURATION_KEY] ?: BufferDuration.SECONDS_30.seconds
            ),
            videoQuality = VideoQuality.values()[
                preferences[VIDEO_QUALITY_KEY] ?: VideoQuality.P720.ordinal
            ],
            frameRate = FrameRate.fromFps(
                preferences[FRAME_RATE_KEY] ?: FrameRate.FPS_30.fps
            ),
            enableAudio = preferences[ENABLE_AUDIO_KEY] ?: false,
            enableFloatingButton = preferences[ENABLE_FLOATING_BUTTON_KEY] ?: true
        )
    }

    suspend fun updateBufferDuration(duration: BufferDuration) {
        context.dataStore.edit { preferences ->
            preferences[BUFFER_DURATION_KEY] = duration.seconds
        }
    }

    suspend fun updateVideoQuality(quality: VideoQuality) {
        context.dataStore.edit { preferences ->
            preferences[VIDEO_QUALITY_KEY] = quality.ordinal
        }
    }

    suspend fun updateFrameRate(frameRate: FrameRate) {
        context.dataStore.edit { preferences ->
            preferences[FRAME_RATE_KEY] = frameRate.fps
        }
    }

    suspend fun updateEnableAudio(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[ENABLE_AUDIO_KEY] = enabled
        }
    }

    suspend fun updateEnableFloatingButton(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[ENABLE_FLOATING_BUTTON_KEY] = enabled
        }
    }

    suspend fun getSettings(): RecordingSettings {
        return settingsFlow.first()
    }
}
