package com.yourname.screenrecordx.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.yourname.screenrecordx.MainActivity
import com.yourname.screenrecordx.R
import com.yourname.screenrecordx.data.BufferDuration
import com.yourname.screenrecordx.data.FrameRate
import com.yourname.screenrecordx.data.RecordingSettings
import com.yourname.screenrecordx.data.VideoQuality
import com.yourname.screenrecordx.recording.BufferManager
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class ScreenCaptureService : Service() {
    companion object {
        private const val TAG = "ScreenCaptureService"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "replayx_recording_channel"
        
        const val ACTION_START = "com.yourname.screenrecordx.START"
        const val ACTION_STOP = "com.yourname.screenrecordx.STOP"
        const val ACTION_SAVE_CLIP = "com.yourname.screenrecordx.SAVE_CLIP"
        
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_SETTINGS = "settings"
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var bufferManager: BufferManager? = null
    private var encoder: MediaCodec? = null
    
    // Thread-safe recording state flag to prevent concurrent startRecording() calls
    private val isRecordingStarted = AtomicBoolean(false)
    
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var recordingJob: Job? = null
    
    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDensity = 0

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        updateScreenMetrics()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                }
                val settings = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_SETTINGS, RecordingSettings::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_SETTINGS)
                } ?: RecordingSettings()
                
                // Start foreground immediately to prevent Android from killing the service
                // Use temporary notification, will update later with actual one
                startForeground(NOTIFICATION_ID, createNotification(settings.bufferDuration))
                
                if (resultData != null) {
                    startRecording(resultCode, resultData, settings)
                } else {
                    Log.e(TAG, "No result data provided")
                    stopSelf()
                }
            }
            ACTION_STOP -> {
                stopRecording()
            }
            ACTION_SAVE_CLIP -> {
                val duration = intent.getIntExtra("duration", 30)
                Log.d(TAG, "=== ACTION_SAVE_CLIP received, duration=$duration seconds ===")
                Log.d(TAG, "Recording state: mediaProjection=${mediaProjection != null}, encoder=${encoder != null}, bufferManager=${bufferManager != null}")
                saveClip(duration)
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = getString(R.string.notification_channel_description)
                setShowBadge(true)
                enableVibration(false)
                enableLights(false)
            }
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun updateScreenMetrics() {
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val displayMetrics = DisplayMetrics()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val windowMetrics = windowManager.currentWindowMetrics
            val bounds = windowMetrics.bounds
            screenWidth = bounds.width()
            screenHeight = bounds.height()
            screenDensity = resources.displayMetrics.densityDpi
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getMetrics(displayMetrics)
            screenWidth = displayMetrics.widthPixels
            screenHeight = displayMetrics.heightPixels
            screenDensity = displayMetrics.densityDpi
        }
    }

    private fun startRecording(
        resultCode: Int,
        resultData: Intent?,
        settings: RecordingSettings
    ) {
        // Thread-safe check: only start recording if not already started
        // This prevents concurrent startRecording() calls that could cause issues
        if (!isRecordingStarted.compareAndSet(false, true)) {
            Log.w(TAG, "Recording already started - ignoring duplicate start request")
            return
        }
        
        // Double-check MediaProjection state (defensive programming)
        val existingProjection = mediaProjection
        if (existingProjection != null) {
            Log.w(TAG, "MediaProjection already exists, cleaning up before starting new recording")
            isRecordingStarted.set(false) // Reset flag
            try {
                existingProjection.stop()
            } catch (e: Exception) {
                Log.e(TAG, "Error stopping existing MediaProjection", e)
            }
            mediaProjection = null
            // Continue to create new recording
        }

        // Check if running on emulator
        val isEmulator = android.os.Build.FINGERPRINT.startsWith("generic")
            || android.os.Build.FINGERPRINT.startsWith("unknown")
            || android.os.Build.MODEL.contains("google_sdk")
            || android.os.Build.MODEL.contains("Emulator")
            || android.os.Build.MODEL.contains("Android SDK built for x86")
            || android.os.Build.MANUFACTURER.contains("Genymotion")
            || (android.os.Build.BRAND.startsWith("generic") && android.os.Build.DEVICE.startsWith("generic"))
            || "google_sdk" == android.os.Build.PRODUCT

        if (isEmulator) {
            Log.e(TAG, "MediaProjection does not work on emulators")
            // Send error broadcast
            val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                putExtra("error", "Screen recording is not supported on emulators. Please use a physical device.")
            }
            sendBroadcast(errorIntent)
            stopSelf()
            return
        }

        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val data = resultData ?: run {
            Log.e(TAG, "No result data provided")
            val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                putExtra("error", "No permission data received")
            }
            sendBroadcast(errorIntent)
            stopSelf()
            return
        }
        
        try {
            mediaProjection = projectionManager.getMediaProjection(resultCode, data)
                ?: run {
                    Log.e(TAG, "Failed to get media projection")
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", "Failed to start screen capture. MediaProjection may not be supported on this device.")
                    }
                    sendBroadcast(errorIntent)
                    stopSelf()
                    return
                }
        } catch (e: Exception) {
            Log.e(TAG, "Exception creating media projection", e)
            val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                putExtra("error", "Error starting recording: ${e.message}")
            }
            sendBroadcast(errorIntent)
            stopSelf()
            return
        }

        val cacheDir = File(cacheDir, "buffer")
        cacheDir.mkdirs()

        bufferManager = BufferManager(
            bufferDuration = settings.bufferDuration,
            videoQuality = settings.videoQuality,
            frameRate = settings.frameRate,
            cacheDir = cacheDir
        )

        // CRITICAL: Launch on Main thread to ensure VirtualDisplay creation works properly
        serviceScope.launch(Dispatchers.Main) {
            try {
                Log.d(TAG, "Recording setup coroutine started on thread: ${Thread.currentThread().name}")
                val actualWidth = if (settings.videoQuality == VideoQuality.ADAPTIVE) {
                    screenWidth
                } else {
                    settings.videoQuality.width
                }
                val actualHeight = if (settings.videoQuality == VideoQuality.ADAPTIVE) {
                    screenHeight
                } else {
                    settings.videoQuality.height
                }

                Log.d(TAG, "Starting recording with dimensions: ${actualWidth}x${actualHeight}")

                val currentBufferManager = bufferManager ?: run {
                    Log.e(TAG, "BufferManager is null")
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", "Buffer manager not initialized")
                    }
                    sendBroadcast(errorIntent)
                    stopSelf()
                    return@launch
                }

                Log.d(TAG, "=== Step 1: Starting BufferManager ===")
                val started = currentBufferManager.startRecording(actualWidth, actualHeight)
                if (!started) {
                    Log.e(TAG, "ERROR: BufferManager.startRecording() returned false")
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", "Failed to initialize video encoder. Your device may not support this recording configuration.")
                    }
                    sendBroadcast(errorIntent)
                    stopSelf()
                    return@launch
                }
                Log.d(TAG, "Step 1: BufferManager started successfully")

                // Small delay to ensure encoder is fully initialized
                kotlinx.coroutines.delay(100)

                Log.d(TAG, "=== Step 2: Getting encoder surface ===")
                // Get surface on IO thread (encoder operations)
                val surface = withContext(Dispatchers.IO) {
                    currentBufferManager.getEncoderSurface()
                }
                if (surface == null) {
                    Log.e(TAG, "ERROR: getEncoderSurface() returned null - encoder surface not created")
                    withContext(Dispatchers.IO) {
                        currentBufferManager.stopRecording()
                    }
                    isRecordingStarted.set(false) // Reset flag on failure
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", "Failed to create encoder surface")
                    }
                    sendBroadcast(errorIntent)
                    stopSelf()
                    return@launch
                }
                Log.d(TAG, "Step 2: Encoder surface retrieved successfully")
                
                // CRITICAL: Validate surface before using it for VirtualDisplay
                // VirtualDisplay requires a valid surface, otherwise recording won't work
                // Surface validation must be on Main thread
                val surfaceValid = withContext(Dispatchers.Main) {
                    surface.isValid
                }
                if (!surfaceValid) {
                    Log.e(TAG, "ERROR: Encoder surface is not valid - cannot create VirtualDisplay")
                    withContext(Dispatchers.IO) {
                        currentBufferManager.stopRecording()
                    }
                    isRecordingStarted.set(false) // Reset flag on failure
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", "Encoder surface is invalid. Please try restarting the app.")
                    }
                    sendBroadcast(errorIntent)
                    stopSelf()
                    return@launch
                }
                Log.d(TAG, "Surface validation passed: isValid=true")
                
                Log.d(TAG, "=== Step 3: Getting encoder reference ===")
                val currentEncoder = currentBufferManager.getEncoder()
                if (currentEncoder == null) {
                    Log.e(TAG, "ERROR: getEncoder() returned null - encoder not created")
                    currentBufferManager.stopRecording()
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", "Failed to get video encoder")
                    }
                    sendBroadcast(errorIntent)
                    stopSelf()
                    return@launch
                }
                Log.d(TAG, "Step 3: Encoder reference retrieved successfully")
                
                encoder = currentEncoder

                Log.d(TAG, "=== Step 4: Creating VirtualDisplay ===")
                Log.d(TAG, "Current thread: ${Thread.currentThread().name}")
                Log.d(TAG, "Parameters: name=ReplayX_Capture, size=${actualWidth}x${actualHeight}, density=$screenDensity")
                
                // Store local reference to MediaProjection for thread-safe access
                // Using local copy pattern to avoid smart cast issues with mutable property
                val currentMediaProjection = mediaProjection
                if (currentMediaProjection == null) {
                    Log.e(TAG, "ERROR: MediaProjection is null - cannot create VirtualDisplay")
                    withContext(Dispatchers.IO) {
                        currentBufferManager.stopRecording()
                    }
                    isRecordingStarted.set(false) // Reset flag on failure
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", "MediaProjection is null. Please restart the app and try again.")
                    }
                    sendBroadcast(errorIntent)
                    stopSelf()
                    return@launch
                }
                Log.d(TAG, "MediaProjection valid: true, hashCode=${currentMediaProjection.hashCode()}")
                
                // Re-validate surface on Main thread
                val surfaceStillValid = try {
                    surface.isValid
                } catch (e: Exception) {
                    Log.e(TAG, "Error checking surface validity: ${e.message}", e)
                    false
                }
                Log.d(TAG, "Surface valid: $surfaceStillValid, hashCode=${surface.hashCode()}")
                
                if (!surfaceStillValid) {
                    Log.e(TAG, "ERROR: Surface became invalid before VirtualDisplay creation")
                    withContext(Dispatchers.IO) {
                        currentBufferManager.stopRecording()
                    }
                    isRecordingStarted.set(false)
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", "Encoder surface became invalid. Please try again.")
                    }
                    sendBroadcast(errorIntent)
                    stopSelf()
                    return@launch
                }
                
                Log.d(TAG, "About to call createVirtualDisplay()...")
                
                // Small delay to ensure MediaProjection is fully ready
                delay(50)

                // Store created VirtualDisplay in a local variable first to avoid smart cast issues
                // This allows safe access after null check, since local val is immutable
                // Using local copy pattern for thread-safe initialization
                // CRITICAL: createVirtualDisplay must be called synchronously, not in async scope
                val createdVirtualDisplay = try {
                    Log.d(TAG, "Calling createVirtualDisplay() NOW...")
                    val display = currentMediaProjection.createVirtualDisplay(
                        "ReplayX_Capture",
                        actualWidth,
                        actualHeight,
                        screenDensity,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        surface,
                        null,
                        null
                    )
                    Log.d(TAG, "createVirtualDisplay() returned: ${display != null}")
                    display
                } catch (e: IllegalStateException) {
                    Log.e(TAG, "IllegalStateException during VirtualDisplay creation: ${e.message}", e)
                    e.printStackTrace()
                    null
                } catch (e: SecurityException) {
                    Log.e(TAG, "SecurityException during VirtualDisplay creation: ${e.message}", e)
                    e.printStackTrace()
                    null
                } catch (e: Exception) {
                    Log.e(TAG, "EXCEPTION: VirtualDisplay creation threw exception: ${e.javaClass.simpleName}: ${e.message}", e)
                    e.printStackTrace()
                    null
                }
                
                Log.d(TAG, "VirtualDisplay creation attempt completed. Result: ${createdVirtualDisplay != null}")

                // Assign to class property after successful creation (thread-safe assignment)
                virtualDisplay = createdVirtualDisplay

                if (createdVirtualDisplay == null) {
                    Log.e(TAG, "ERROR: createVirtualDisplay() returned null - FAILING FAST")
                    withContext(Dispatchers.IO) {
                        currentBufferManager.stopRecording()
                    }
                    isRecordingStarted.set(false) // Reset flag on failure
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", "Failed to create virtual display. Screen recording may not be supported on this device.")
                    }
                    sendBroadcast(errorIntent)
                    stopSelf()
                    return@launch
                }
                
                // Validate VirtualDisplay was created correctly
                val display = createdVirtualDisplay.display
                if (display == null) {
                    Log.e(TAG, "ERROR: VirtualDisplay.display is null - display not properly initialized")
                    createdVirtualDisplay.release()
                    virtualDisplay = null
                    currentBufferManager.stopRecording()
                    isRecordingStarted.set(false) // Reset flag on failure
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", "VirtualDisplay not properly initialized. Please try again.")
                    }
                    sendBroadcast(errorIntent)
                    stopSelf()
                    return@launch
                }

                Log.d(TAG, "Step 4: VirtualDisplay created successfully")
                // Use local immutable reference to avoid smart cast issues with mutable property
                // Local 'display' val is safe to use after null check above
                Log.d(TAG, "VirtualDisplay displayId: ${display.displayId}")
                Log.d(TAG, "VirtualDisplay name: ${display.name}")

                // Update foreground notification (already started in onStartCommand)
                val notificationManager = getSystemService(NotificationManager::class.java)
                notificationManager.notify(NOTIFICATION_ID, createNotification(settings.bufferDuration))
                
                startEncoderLoop()
                
                Log.d(TAG, "=== Recording setup complete ===")
                Log.d(TAG, "All components initialized:")
                Log.d(TAG, "  - Encoder: ${encoder != null}")
                Log.d(TAG, "  - Surface: ${surface.isValid}")
                // Use local reference instead of mutable property to avoid smart cast issues
                Log.d(TAG, "  - VirtualDisplay: ${createdVirtualDisplay != null}")
                Log.d(TAG, "Recording started successfully - waiting for frames...")
                
                // Broadcast success to update UI
                val successIntent = Intent("com.yourname.screenrecordx.RECORDING_STARTED")
                sendBroadcast(successIntent)
            } catch (e: Exception) {
                Log.e(TAG, "Exception during recording setup", e)
                e.printStackTrace()
                isRecordingStarted.set(false) // Reset flag on exception
                val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                    putExtra("error", "Error starting recording: ${e.message ?: "Unknown error"}")
                }
                sendBroadcast(errorIntent)
                bufferManager?.stopRecording()
                stopSelf()
            }
        }
    }

    private fun startEncoderLoop() {
        recordingJob = serviceScope.launch(Dispatchers.IO) {
            val currentEncoder = encoder ?: run {
                Log.e(TAG, "Encoder is null, cannot start encoder loop")
                return@launch
            }
            
            val currentBufferManager = bufferManager ?: run {
                Log.e(TAG, "BufferManager is null, cannot start encoder loop")
                return@launch
            }
            
            var framesProcessed = 0
            var formatChanged = false
            
            // Store local reference to mediaProjection to avoid smart cast issues in loop condition
            // This is safe because we check it once at the start of the loop
            val currentMediaProjection = mediaProjection
            if (currentMediaProjection == null) {
                Log.e(TAG, "MediaProjection is null, cannot start encoder loop")
                return@launch
            }
            
            try {
                Log.d(TAG, "Encoder loop started - beginning to process frames")
                
                var loopIterations = 0
                while (isActive) {
                    loopIterations++
                    if (loopIterations % 100 == 0) {
                        Log.d(TAG, "Encoder loop still running, iterations: $loopIterations, frames processed: $framesProcessed")
                    }
                    try {
                        val bufferInfo = MediaCodec.BufferInfo()
                        val outputBufferId = currentEncoder.dequeueOutputBuffer(bufferInfo, 10000)
                        
                        when {
                            outputBufferId == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                Log.d(TAG, "=== FIRST FRAME: Output format changed ===")
                                formatChanged = true
                                // Try to get format info
                                try {
                                    val format = currentEncoder.outputFormat
                                    Log.d(TAG, "Got output format: $format")
                                    Log.d(TAG, "This confirms encoder is receiving frames from VirtualDisplay")
                                } catch (e: Exception) {
                                    Log.w(TAG, "Could not get format yet", e)
                                }
                            }
                            outputBufferId == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                                // No output available yet, continue
                                kotlinx.coroutines.delay(5) // Small delay to avoid busy waiting
                            }
                            outputBufferId >= 0 -> {
                                val outputBuffer = currentEncoder.getOutputBuffer(outputBufferId)
                                if (outputBuffer != null && bufferInfo.size > 0) {
                                    if (framesProcessed == 0) {
                                        Log.d(TAG, "=== FIRST FRAME RECEIVED ===")
                                        Log.d(TAG, "Frame size: ${bufferInfo.size} bytes")
                                        Log.d(TAG, "Presentation time: ${bufferInfo.presentationTimeUs} us")
                                        Log.d(TAG, "Flags: ${bufferInfo.flags}")
                                    }
                                    currentBufferManager.processFrame(bufferInfo, outputBuffer)
                                    framesProcessed++
                                    if (framesProcessed == 1 || framesProcessed % 30 == 0) {
                                        Log.d(TAG, "Processed $framesProcessed frames")
                                    }
                                }
                                currentEncoder.releaseOutputBuffer(outputBufferId, false)
                                
                                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                    Log.d(TAG, "End of stream reached")
                                    break
                                }
                            }
                            else -> {
                                Log.w(TAG, "Unexpected outputBufferId: $outputBufferId")
                            }
                        }
                    } catch (e: IllegalStateException) {
                        // Encoder in wrong state - log but continue to prevent service crash
                        Log.e(TAG, "Encoder in illegal state (continuing to prevent service crash)", e)
                        // Don't break - allow loop to continue and potentially recover
                        kotlinx.coroutines.delay(100) // Brief delay before retry
                    } catch (e: Exception) {
                        // Catch all exceptions in encoder loop to prevent service crash
                        Log.e(TAG, "Error in encoder loop (continuing to prevent service crash)", e)
                        // Don't break - allow loop to continue
                        kotlinx.coroutines.delay(100) // Brief delay before retry
                    }
                }
                
                Log.d(TAG, "Encoder loop ended. Total frames processed: $framesProcessed")
            } catch (e: Exception) {
                Log.e(TAG, "Fatal error in encoder loop", e)
                e.printStackTrace()
                val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                    putExtra("error", "Recording error: ${e.message ?: "Unknown error"}")
                }
                sendBroadcast(errorIntent)
            }
        }
    }

    private fun stopRecording() {
        serviceScope.launch {
            // Reset recording state flag first to prevent concurrent access issues
            isRecordingStarted.set(false)
            
            // Store local references to avoid smart cast issues with mutable properties
            // Using local copy pattern to ensure safe access even if properties are modified concurrently
            val currentVirtualDisplay = virtualDisplay
            val currentMediaProjection = mediaProjection
            
            if (currentVirtualDisplay == null) {
                Log.w(TAG, "VirtualDisplay is null during stop - may have been already cleaned up")
            }
            if (currentMediaProjection == null) {
                Log.w(TAG, "MediaProjection is null during stop - may have been already cleaned up")
            }
            
            try {
                recordingJob?.cancel()
                recordingJob?.join() // Wait for job to complete
                recordingJob = null
                
                // Use local reference for safe release (avoids smart cast issues)
                currentVirtualDisplay?.release()
                virtualDisplay = null
                
                bufferManager?.stopRecording()
                bufferManager = null
                
                encoder = null
                
                // Use local reference for safe stop (avoids smart cast issues)
                // MediaProjection.stop() must be called to properly release resources
                currentMediaProjection?.stop()
                mediaProjection = null
                
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                
                Log.d(TAG, "Recording stopped successfully - all resources released")
            } catch (e: Exception) {
                Log.e(TAG, "Error stopping recording", e)
                e.printStackTrace()
                // Force cleanup - use local references to avoid smart cast issues
                try {
                    currentVirtualDisplay?.release()
                    bufferManager?.stopRecording()
                    encoder?.release()
                    currentMediaProjection?.stop()
                } catch (ex: Exception) {
                    Log.e(TAG, "Error during force cleanup", ex)
                }
                virtualDisplay = null
                bufferManager = null
                encoder = null
                mediaProjection = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun saveClip(durationSeconds: Int) {
        Log.d(TAG, "=== saveClip() START: duration=$durationSeconds seconds ===")
        Log.d(TAG, "CRITICAL: Save Clip does NOT modify service lifecycle - only reads/merges existing temp files")
        
        // Verify recording state - but do NOT modify it
        val isRecordingActive = mediaProjection != null && encoder != null && bufferManager != null
        Log.d(TAG, "Recording active check: mediaProjection=${mediaProjection != null}, encoder=${encoder != null}, bufferManager=${bufferManager != null}, isActive=$isRecordingActive")
        
        if (!isRecordingActive) {
            Log.e(TAG, "ERROR: Recording is not active. Cannot save clip.")
            showClipSaveFailedNotification()
            val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                putExtra("error", "Recording is not active. Please start recording first.")
            }
            sendBroadcast(errorIntent)
            return
        }
        
        // Launch save operation in background - wrapped in try-catch to prevent service crash
        serviceScope.launch(Dispatchers.IO) {
            try {
                val currentBufferManager = bufferManager
                if (currentBufferManager == null) {
                    Log.e(TAG, "ERROR: BufferManager is null")
                    showClipSaveFailedNotification()
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", "Buffer manager is null")
                    }
                    sendBroadcast(errorIntent)
                    return@launch
                }
                
                // Use Android 10+ compatible storage
                val clipsDir = getExternalFilesDir("clips")
                if (clipsDir == null) {
                    Log.e(TAG, "ERROR: getExternalFilesDir returned null")
                    showClipSaveFailedNotification()
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", "Cannot access storage directory")
                    }
                    sendBroadcast(errorIntent)
                    return@launch
                }
                
                clipsDir.mkdirs()
                if (!clipsDir.exists()) {
                    Log.e(TAG, "ERROR: Clips directory does not exist after mkdirs: ${clipsDir.absolutePath}")
                    showClipSaveFailedNotification()
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", "Cannot create storage directory")
                    }
                    sendBroadcast(errorIntent)
                    return@launch
                }
                
                if (!clipsDir.canWrite()) {
                    Log.e(TAG, "ERROR: Cannot write to clips directory: ${clipsDir.absolutePath}")
                    showClipSaveFailedNotification()
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", "No write permission to storage directory")
                    }
                    sendBroadcast(errorIntent)
                    return@launch
                }
                
                val outputFile = File(clipsDir, "clip_${System.currentTimeMillis()}.mp4")
                Log.d(TAG, "Output file path: ${outputFile.absolutePath}")
                
                // CRITICAL: Save Clip ONLY reads existing temp files - does NOT touch encoder/service
                // Encoder remains running, service remains running, recording continues uninterrupted
                Log.d(TAG, "Calling bufferManager.saveClip() - NO service lifecycle changes, encoder stays active")
                val success = currentBufferManager.saveClip(outputFile, durationSeconds)
                
                Log.d(TAG, "saveClip returned: success=$success")
                Log.d(TAG, "Output file check: exists=${outputFile.exists()}, size=${if (outputFile.exists()) outputFile.length() else 0L} bytes")
                
                if (success && outputFile.exists() && outputFile.length() > 0) {
                    val filePath = outputFile.absolutePath
                    Log.d(TAG, "=== SUCCESS: Clip saved to $filePath, Size: ${outputFile.length()} bytes ===")
                    showClipSavedNotification(outputFile)
                    val intent = Intent("com.yourname.screenrecordx.CLIP_SAVED").apply {
                        putExtra("file_path", filePath)
                    }
                    sendBroadcast(intent)
                } else {
                    val reason = when {
                        !success -> "BufferManager.saveClip() returned false"
                        !outputFile.exists() -> "Output file was not created"
                        outputFile.length() == 0L -> "Output file is empty (0 bytes)"
                        else -> "Unknown error"
                    }
                    Log.e(TAG, "=== FAILED: $reason ===")
                    showClipSaveFailedNotification()
                    val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                        putExtra("error", reason)
                    }
                    sendBroadcast(errorIntent)
                }
            } catch (e: Exception) {
                // CRITICAL: Catch ALL exceptions to prevent service crash
                // Save Clip failure must NOT affect recording service
                Log.e(TAG, "EXCEPTION during Save Clip - caught to prevent service crash", e)
                e.printStackTrace()
                showClipSaveFailedNotification()
                val errorIntent = Intent("com.yourname.screenrecordx.RECORDING_ERROR").apply {
                    putExtra("error", "Error saving clip: ${e.message ?: "Unknown error"}")
                }
                sendBroadcast(errorIntent)
                // Service continues running - recording is unaffected
            }
        }
    }

    private fun createNotification(bufferDuration: BufferDuration): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val saveClipIntent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ACTION_SAVE_CLIP
            putExtra("duration", bufferDuration.seconds)
        }
        val saveClipPendingIntent = PendingIntent.getService(
            this, 0, saveClipIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text, bufferDuration.displayName))
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pendingIntent)
            .addAction(
                android.R.drawable.ic_menu_save,
                getString(R.string.save_clip),
                saveClipPendingIntent
            )
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun showClipSavedNotification(file: File) {
        val notificationManager = getSystemService(NotificationManager::class.java)
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.clip_saved))
            .setContentText(file.name)
            .setSmallIcon(android.R.drawable.ic_menu_save)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(NOTIFICATION_ID + 1, notification)
    }

    private fun showClipSaveFailedNotification() {
        val notificationManager = getSystemService(NotificationManager::class.java)
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.clip_save_failed))
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(NOTIFICATION_ID + 1, notification)
    }

    override fun onDestroy() {
        super.onDestroy()
        stopRecording()
        serviceScope.cancel()
    }
}
