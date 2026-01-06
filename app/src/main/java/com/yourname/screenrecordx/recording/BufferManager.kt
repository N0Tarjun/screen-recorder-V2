package com.yourname.screenrecordx.recording

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.util.Log
import com.yourname.screenrecordx.data.BufferDuration
import com.yourname.screenrecordx.data.FrameRate
import com.yourname.screenrecordx.data.VideoQuality
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Rolling buffer manager using temp files.
 * Keeps last N files, deletes oldest when full.
 * On save, merges last X files.
 */
class BufferManager(
    private val bufferDuration: BufferDuration,
    private val videoQuality: VideoQuality,
    private val frameRate: FrameRate,
    private val cacheDir: File
) {
    companion object {
        private const val TAG = "BufferManager"
        private const val MIME_TYPE = "video/avc"
        private const val I_FRAME_INTERVAL = 1
    }

    // Rolling buffer: list of temp files, oldest first
    private val tempFiles = mutableListOf<File>()
    private val mutex = Mutex()
    private val isRecording = AtomicBoolean(false)
    
    private var encoder: MediaCodec? = null
    private var inputSurface: android.view.Surface? = null
    private var currentMuxer: MediaMuxer? = null
    private var currentTempFile: File? = null
    private var videoTrackIndex = -1
    private var muxerStarted = false
    private var currentChunkStartTime: Long = 0
    
    private val maxFiles: Int // Maximum number of temp files to keep
    private val chunkDurationSeconds: Int = 5 // Each chunk is 5 seconds
    
    init {
        // Calculate max files needed for buffer duration
        maxFiles = ((bufferDuration.seconds / chunkDurationSeconds) + 1).coerceAtLeast(3)
        Log.d(TAG, "BufferManager initialized: bufferDuration=${bufferDuration.seconds}s, chunkDuration=${chunkDurationSeconds}s, maxFiles=$maxFiles")
    }

    /**
     * Initialize the encoder and start recording
     */
    suspend fun startRecording(width: Int, height: Int): Boolean {
        return mutex.withLock {
            if (isRecording.get()) {
                Log.w(TAG, "Already recording")
                return@withLock false
            }

            try {
                val actualWidth = if (videoQuality == VideoQuality.ADAPTIVE) width else videoQuality.width
                val actualHeight = if (videoQuality == VideoQuality.ADAPTIVE) height else videoQuality.height

                Log.d(TAG, "=== Starting encoder initialization ===")
                Log.d(TAG, "Step 1: Creating encoder with dimensions ${actualWidth}x${actualHeight}")
                
                // Step 1: Create and configure encoder
                encoder = createEncoder(actualWidth, actualHeight)
                if (encoder == null) {
                    Log.e(TAG, "ERROR: Encoder creation returned null")
                    cleanup()
                    return@withLock false
                }
                Log.d(TAG, "Step 1: Encoder created successfully")
                
                // Step 2: Create input surface (MUST be before start())
                Log.d(TAG, "Step 2: Creating input surface")
                inputSurface = encoder?.createInputSurface()
                if (inputSurface == null) {
                    Log.e(TAG, "ERROR: Input surface creation returned null")
                    encoder?.release()
                    encoder = null
                    cleanup()
                    return@withLock false
                }
                Log.d(TAG, "Step 2: Input surface created successfully")
                
                // Step 3: Start encoder (MUST be after createInputSurface)
                Log.d(TAG, "Step 3: Starting encoder")
                try {
                    encoder?.start()
                    Log.d(TAG, "Step 3: Encoder started successfully")
                } catch (e: Exception) {
                    Log.e(TAG, "ERROR: Encoder start() failed", e)
                    inputSurface?.release()
                    inputSurface = null
                    encoder?.release()
                    encoder = null
                    cleanup()
                    return@withLock false
                }
                
                // Verify encoder is in correct state
                try {
                    val format = encoder?.outputFormat
                    Log.d(TAG, "Step 4: Verifying encoder state - outputFormat available: ${format != null}")
                    if (format == null) {
                        Log.w(TAG, "Warning: Output format not yet available (expected for first frame)")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Warning: Could not get output format yet: ${e.message}")
                }
                
                // Clear old temp files
                cleanupOldFiles()
                tempFiles.clear()
                
                isRecording.set(true)
                Log.d(TAG, "=== Encoder initialization complete: ${actualWidth}x${actualHeight} @ ${frameRate.fps}fps ===")
                return@withLock true
            } catch (e: Exception) {
                Log.e(TAG, "EXCEPTION: Failed to start recording", e)
                e.printStackTrace()
                cleanup()
                return@withLock false
            }
        }
    }

    /**
     * Stop recording and cleanup
     */
    suspend fun stopRecording() {
        mutex.withLock {
            if (!isRecording.get()) {
                return@withLock
            }

            try {
                // Finish current chunk if recording
                if (currentMuxer != null && muxerStarted) {
                    finishCurrentChunk()
                }
                
                // Signal end of input stream
                try {
                    encoder?.signalEndOfInputStream()
                    kotlinx.coroutines.delay(200)
                } catch (e: Exception) {
                    Log.w(TAG, "Error signaling end of input stream", e)
                }
                
                inputSurface?.release()
                inputSurface = null
                
                encoder?.stop()
                encoder?.release()
                encoder = null
                
                currentMuxer?.stop()
                currentMuxer?.release()
                currentMuxer = null
                muxerStarted = false
                
                isRecording.set(false)
                Log.d(TAG, "Recording stopped. Total temp files: ${tempFiles.size}")
            } catch (e: Exception) {
                Log.e(TAG, "Error stopping recording", e)
                encoder?.release()
                encoder = null
                inputSurface?.release()
                inputSurface = null
                currentMuxer?.release()
                currentMuxer = null
                isRecording.set(false)
            }
        }
    }

    /**
     * Process a frame from the encoder
     */
    suspend fun processFrame(bufferInfo: MediaCodec.BufferInfo, buffer: ByteBuffer) {
        mutex.withLock {
            if (!isRecording.get() || encoder == null) {
                Log.w(TAG, "processFrame called but not recording or encoder is null")
                return@withLock
            }

            try {
                // Skip codec config frames
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    Log.d(TAG, "Skipping codec config frame")
                    return@withLock
                }
                
                // Ensure we have a chunk started
                if (currentMuxer == null || !muxerStarted) {
                    Log.d(TAG, "No active chunk, starting new chunk for frame")
                    startNewChunk()
                    if (currentMuxer == null || !muxerStarted) {
                        Log.e(TAG, "ERROR: Failed to start chunk, cannot process frame")
                        return@withLock
                    }
                    Log.d(TAG, "New chunk started successfully for frame processing")
                }

                // Write frame to current chunk
                val muxer = currentMuxer
                if (muxerStarted && muxer != null) {
                    try {
                        muxer.writeSampleData(videoTrackIndex, buffer, bufferInfo)
                        
                        // Check if chunk duration exceeded (encoder thread manages chunk rotation)
                        val now = System.currentTimeMillis()
                        val chunkDuration = (now - currentChunkStartTime) / 1000
                        
                        if (chunkDuration >= chunkDurationSeconds) {
                            Log.d(TAG, "Chunk duration exceeded (${chunkDuration}s), rotating chunk")
                            try {
                                finishCurrentChunk()
                                startNewChunk()
                            } catch (e: Exception) {
                                Log.e(TAG, "Error rotating chunk (non-fatal - will retry on next frame)", e)
                                // Continue recording - chunk rotation will retry on next frame
                            }
                        }
                    } catch (e: IllegalStateException) {
                        // Muxer may be in wrong state - try to recover
                        Log.e(TAG, "Muxer illegal state during write - will retry on next frame", e)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error writing frame to muxer (non-fatal - continuing)", e)
                    }
                }
            } catch (e: Exception) {
                // Catch all exceptions in frame processing to prevent encoder loop crash
                Log.e(TAG, "Error processing frame (non-fatal - continuing)", e)
            }
        }
    }

    /**
     * Save the last X seconds by merging last N files
     * 
     * CRITICAL: This method is STRICTLY READ-ONLY.
     * - Does NOT touch encoder
     * - Does NOT touch active muxer (currentMuxer)
     * - Does NOT stop or finish chunks
     * - Does NOT modify recording state
     * - ONLY reads from tempFiles list (closed/finalized files)
     * - ONLY merges existing temp files
     * 
     * The encoder thread is the ONLY code that manages muxer lifecycle.
     * Save Clip must never interfere with active recording.
     */
    suspend fun saveClip(outputFile: File, durationSeconds: Int): Boolean = mutex.withLock {
        Log.d(TAG, "=== BufferManager.saveClip() START ===")
        Log.d(TAG, "CRITICAL: STRICTLY READ-ONLY - no muxer/encoder interaction")
        Log.d(TAG, "Parameters: duration=$durationSeconds seconds, outputFile=${outputFile.absolutePath}")
        Log.d(TAG, "State: isRecording=${isRecording.get()}, encoder=${encoder != null}, tempFiles.size=${tempFiles.size}")
        
        // Verify recording is active (read-only check - no modifications)
        if (!isRecording.get()) {
            Log.e(TAG, "ERROR: Not recording. isRecording=false")
            return@withLock false
        }
        
        if (encoder == null) {
            Log.e(TAG, "ERROR: Encoder is null")
            return@withLock false
        }
        
        // CRITICAL: Do NOT finish current chunk
        // The active muxer (currentMuxer) is still being used by the encoder thread
        // Stopping it would crash the service
        // Save Clip ONLY works with fully finalized files in tempFiles list
        Log.d(TAG, "Save Clip only uses finalized files from tempFiles (active chunk excluded)")
        Log.d(TAG, "Active muxer state: currentMuxer=${currentMuxer != null}, muxerStarted=$muxerStarted")
        
        // Log all available temp files
        Log.d(TAG, "Available temp files (${tempFiles.size} total):")
        tempFiles.forEachIndexed { index, file ->
            val exists = file.exists()
            val size = if (exists) file.length() else 0L
            val age = (System.currentTimeMillis() - file.lastModified()) / 1000
            Log.d(TAG, "  [$index] ${file.name}, exists=$exists, size=$size bytes, age=${age}s")
        }
        
        if (tempFiles.isEmpty()) {
            Log.e(TAG, "ERROR: No temp files available. Cannot save clip.")
            Log.e(TAG, "Reason: Either no frames processed yet, or chunks not being created.")
            return@withLock false
        }
        
        // Calculate how many files we need (each file is ~5 seconds)
        val filesNeeded = ((durationSeconds / chunkDurationSeconds) + 1).coerceAtLeast(1)
        Log.d(TAG, "Files needed for ${durationSeconds}s: $filesNeeded (each file is ~$chunkDurationSeconds seconds)")
        
        // Get last N files (most recent) - these are the newest
        val filesToMerge = tempFiles.takeLast(filesNeeded.coerceAtMost(tempFiles.size))
        Log.d(TAG, "Files to merge: ${filesToMerge.size} files")
        
        filesToMerge.forEachIndexed { index, file ->
            val exists = file.exists()
            val size = if (exists) file.length() else 0L
            Log.d(TAG, "  File to merge [$index]: ${file.name}, exists=$exists, size=$size bytes, path=${file.absolutePath}")
        }
        
        // Filter out invalid files
        val validFiles = filesToMerge.filter { 
            val exists = it.exists()
            val size = it.length()
            val valid = exists && size > 0
            if (!valid) {
                Log.w(TAG, "  Invalid file: ${it.name}, exists=$exists, size=$size")
            }
            valid
        }
        
        Log.d(TAG, "Valid files after filtering: ${validFiles.size} out of ${filesToMerge.size}")
        
        if (validFiles.isEmpty()) {
            Log.e(TAG, "ERROR: No valid files to merge after filtering")
            Log.e(TAG, "All files are either missing or empty")
            return@withLock false
        }
        
        // Merge files
        Log.d(TAG, "Starting merge operation...")
        val success = mergeFiles(validFiles, outputFile)
        Log.d(TAG, "Merge operation returned: success=$success")
        
        if (outputFile.exists()) {
            val size = outputFile.length()
            Log.d(TAG, "Output file exists: size=$size bytes, path=${outputFile.absolutePath}")
            
            if (success && size > 0) {
                Log.d(TAG, "=== SUCCESS: Clip saved to ${outputFile.absolutePath}, Size: $size bytes ===")
                return@withLock true
            } else {
                Log.e(TAG, "ERROR: Output file exists but merge failed or file is empty. success=$success, size=$size")
                return@withLock false
            }
        } else {
            Log.e(TAG, "ERROR: Output file was not created. Path: ${outputFile.absolutePath}")
            return@withLock false
        }
    }

    /**
     * Get the encoder surface
     */
    fun getEncoderSurface() = inputSurface

    /**
     * Get the encoder
     */
    fun getEncoder() = encoder

    private fun createEncoder(width: Int, height: Int): MediaCodec {
        Log.d(TAG, "Creating encoder with MIME type: $MIME_TYPE")
        val format = MediaFormat.createVideoFormat(MIME_TYPE, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, videoQuality.bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, frameRate.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            }
        }
        Log.d(TAG, "Encoder format: bitrate=${videoQuality.bitrate}, fps=${frameRate.fps}, size=${width}x${height}")

        val encoder = MediaCodec.createEncoderByType(MIME_TYPE)
        Log.d(TAG, "Encoder instance created, configuring...")
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        Log.d(TAG, "Encoder configured successfully")
        return encoder
    }

    private suspend fun startNewChunk() {
        try {
            val currentEncoder = encoder
            if (currentEncoder == null) {
                Log.e(TAG, "ERROR: Encoder is null, cannot start new chunk")
                return
            }
            
            Log.d(TAG, "Starting new chunk - getting encoder output format...")
            // Get output format (may need to wait for first frame)
            var format: MediaFormat? = currentEncoder.outputFormat
            var retries = 0
            while (format == null && retries < 10) {
                Log.d(TAG, "Output format not available yet, waiting... (retry $retries/10)")
                kotlinx.coroutines.delay(100)
                format = currentEncoder.outputFormat
                retries++
            }
            
            val finalFormat = format
            if (finalFormat == null) {
                Log.e(TAG, "ERROR: Encoder output format is null after $retries retries, cannot start new chunk")
                Log.e(TAG, "This usually means encoder is not receiving frames from VirtualDisplay")
                muxerStarted = false
                return
            }
            
            Log.d(TAG, "Got encoder output format: ${finalFormat.getString(MediaFormat.KEY_MIME)}")
            
            // Create new temp file
            val tempFile = File(cacheDir, "buffer_${System.currentTimeMillis()}.mp4")
            Log.d(TAG, "Creating new temp file: ${tempFile.absolutePath}")
            
            val muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val trackIndex = muxer.addTrack(finalFormat)
            Log.d(TAG, "Added video track to muxer, trackIndex=$trackIndex")
            
            muxer.start()
            muxerStarted = true
            
            currentMuxer = muxer
            currentTempFile = tempFile
            currentChunkStartTime = System.currentTimeMillis()
            videoTrackIndex = trackIndex
            
            Log.d(TAG, "=== New chunk started successfully: ${tempFile.name} ===")
            if (tempFiles.isEmpty()) {
                Log.d(TAG, "This is the FIRST chunk - recording has begun")
            }
        } catch (e: Exception) {
            Log.e(TAG, "EXCEPTION: Failed to start new chunk", e)
            e.printStackTrace()
            muxerStarted = false
        }
    }

    /**
     * Finish current chunk by stopping muxer and adding file to buffer.
     * 
     * CRITICAL: This must ONLY be called from the encoder thread (processFrame).
     * Save Clip must NEVER call this - it would crash by stopping an active muxer.
     * 
     * Only stops muxer, NOT encoder. Encoder continues running.
     * Adds finalized file to tempFiles list for Save Clip to read.
     */
    private suspend fun finishCurrentChunk() {
        val muxer = currentMuxer
        val tempFile = currentTempFile
        
        if (muxer == null || tempFile == null) {
            Log.w(TAG, "finishCurrentChunk: muxer or tempFile is null")
            return
        }
        
        Log.d(TAG, "Finishing chunk: ${tempFile.name}")
        
        // CRITICAL: Only stop/release muxer (which writes temp files)
        // Encoder continues running, recording continues uninterrupted
        muxer.stop()
        muxer.release()
        currentMuxer = null
        muxerStarted = false
        
        kotlinx.coroutines.delay(100) // Wait for file to be written to disk
        
        if (tempFile.exists() && tempFile.length() > 0) {
            // Add to rolling buffer (oldest first)
            tempFiles.add(tempFile)
            Log.d(TAG, "Chunk finished and added to buffer: ${tempFile.name}, size=${tempFile.length()} bytes, total files=${tempFiles.size}")
            
            // Delete oldest files if buffer is full (rolling buffer)
            while (tempFiles.size > maxFiles) {
                val oldestFile = tempFiles.removeAt(0)
                if (oldestFile.exists()) {
                    val deleted = oldestFile.delete()
                    Log.d(TAG, "Deleted oldest file (rolling buffer): ${oldestFile.name}, success=$deleted")
                }
            }
        } else {
            Log.e(TAG, "ERROR: Chunk file is missing or empty: ${tempFile.name}, exists=${tempFile.exists()}, size=${if (tempFile.exists()) tempFile.length() else 0L}")
            tempFile.delete()
        }
        
        currentTempFile = null
        
        // Note: Encoder remains active and will start a new chunk on next frame
        Log.d(TAG, "Chunk finished. Encoder remains active, recording continues.")
    }

    /**
     * Merge multiple video files into one
     */
    private fun mergeFiles(files: List<File>, outputFile: File): Boolean {
        Log.d(TAG, "=== mergeFiles() START: ${files.size} files to merge ===")
        Log.d(TAG, "Output file: ${outputFile.absolutePath}")
        
        if (files.isEmpty()) {
            Log.e(TAG, "ERROR: No files to merge")
            return false
        }
        
        // If only one file, just copy it
        if (files.size == 1) {
            Log.d(TAG, "Only one file, copying directly")
            val sourceFile = files[0]
            Log.d(TAG, "Source: ${sourceFile.absolutePath}, exists=${sourceFile.exists()}, size=${if (sourceFile.exists()) sourceFile.length() else 0L}")
            
            sourceFile.copyTo(outputFile, overwrite = true)
            
            if (outputFile.exists() && outputFile.length() > 0) {
                Log.d(TAG, "SUCCESS: Single file copied, size=${outputFile.length()} bytes")
                return true
            } else {
                Log.e(TAG, "ERROR: Copy failed, output file exists=${outputFile.exists()}, size=${if (outputFile.exists()) outputFile.length() else 0L}")
                return false
            }
        }
        
        // Merge multiple files
        Log.d(TAG, "Merging ${files.size} files using MediaMuxer")
        var muxer: MediaMuxer? = null
        var videoTrackIndex = -1
        var muxerStarted = false
        var totalDurationUs = 0L
        val extractors = mutableListOf<MediaExtractor>()
        
        muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        Log.d(TAG, "MediaMuxer created for output: ${outputFile.absolutePath}")
        
        try {
            files.forEachIndexed { fileIndex, file ->
                Log.d(TAG, "Processing file [$fileIndex/${files.size}]: ${file.name}")
                if (!file.exists()) {
                    Log.e(TAG, "  ERROR: File does not exist: ${file.absolutePath}")
                    throw IllegalStateException("File does not exist: ${file.name}")
                }
                if (file.length() == 0L) {
                    Log.e(TAG, "  ERROR: File is empty: ${file.absolutePath}")
                    throw IllegalStateException("File is empty: ${file.name}")
                }
                
                val extractor = MediaExtractor()
                extractor.setDataSource(file.absolutePath)
                extractors.add(extractor)
                
                val trackCount = extractor.trackCount
                Log.d(TAG, "  File has $trackCount tracks, size=${file.length()} bytes")
                
                var videoTrackFound = false
                for (i in 0 until trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(android.media.MediaFormat.KEY_MIME)
                    Log.d(TAG, "  Track $i: mime=$mime")
                    
                    if (mime?.startsWith("video/") == true) {
                        if (videoTrackIndex == -1) {
                            videoTrackIndex = muxer.addTrack(format)
                            Log.d(TAG, "  Added video track, index=$videoTrackIndex")
                            muxer.start()
                            muxerStarted = true
                            Log.d(TAG, "  MediaMuxer started")
                        }
                        extractor.selectTrack(i)
                        videoTrackFound = true
                        
                        val buffer = ByteBuffer.allocate(1024 * 1024)
                        val bufferInfo = android.media.MediaCodec.BufferInfo()
                        var samplesWritten = 0
                        
                        while (true) {
                            val sampleSize = extractor.readSampleData(buffer, 0)
                            if (sampleSize < 0) break
                            
                            bufferInfo.offset = 0
                            bufferInfo.size = sampleSize
                            bufferInfo.presentationTimeUs = extractor.sampleTime + totalDurationUs
                            
                            // CRITICAL: Convert MediaExtractor flags to MediaCodec flags
                            // MediaExtractor uses SAMPLE_FLAG_*, MediaMuxer expects BUFFER_FLAG_*
                            // NEVER use extractor.sampleFlags directly
                            val sampleFlags = extractor.sampleFlags
                            bufferInfo.flags = 0 // Start with no flags (MediaCodec flags)
                            
                            // Map MediaExtractor.SAMPLE_FLAG_SYNC → MediaCodec.BUFFER_FLAG_KEY_FRAME
                            if ((sampleFlags and android.media.MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                                bufferInfo.flags = bufferInfo.flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                            }
                            // Note: MediaExtractor.SAMPLE_FLAG_PARTIAL is not used by MediaMuxer
                            // Note: MediaExtractor.SAMPLE_FLAG_ENCRYPTED is not used by MediaMuxer
                            
                            muxer.writeSampleData(videoTrackIndex, buffer, bufferInfo)
                            samplesWritten++
                            
                            if (!extractor.advance()) break
                        }
                        
                        Log.d(TAG, "  Written $samplesWritten samples from ${file.name}")
                        
                        if (extractor.sampleTime > 0) {
                            totalDurationUs = extractor.sampleTime
                        }
                        break
                    }
                }
                
                if (!videoTrackFound) {
                    Log.e(TAG, "  ERROR: No video track found in file: ${file.name}")
                    throw IllegalStateException("No video track in file: ${file.name}")
                }
            }
            
            extractors.forEach { it.release() }
            
            if (muxerStarted) {
                Log.d(TAG, "Stopping MediaMuxer...")
                muxer.stop()
                Log.d(TAG, "MediaMuxer stopped")
            }
            muxer.release()
            muxer = null
            Log.d(TAG, "MediaMuxer released")
            
            if (outputFile.exists()) {
                val size = outputFile.length()
                if (size > 0) {
                    Log.d(TAG, "SUCCESS: Merged ${files.size} files, output size=$size bytes")
                    return true
                } else {
                    Log.e(TAG, "ERROR: Output file exists but is empty (0 bytes)")
                    return false
                }
            } else {
                Log.e(TAG, "ERROR: Output file was not created")
                return false
            }
        } catch (e: Exception) {
            Log.e(TAG, "EXCEPTION during merge: ${e.javaClass.simpleName}: ${e.message}")
            e.printStackTrace()
            
            // Cleanup extractors
            extractors.forEach { 
                try { it.release() } catch (ex: Exception) {
                    Log.e(TAG, "Error releasing extractor", ex)
                }
            }
            
            // Cleanup muxer
            try {
                if (muxerStarted && muxer != null) {
                    muxer.stop()
                }
                muxer?.release()
            } catch (ex: Exception) {
                Log.e(TAG, "Error releasing muxer during cleanup", ex)
            }
            
            // Fallback: copy latest file
            Log.d(TAG, "Attempting fallback: copy latest file")
            if (files.isNotEmpty()) {
                val latestFile = files.last()
                latestFile.copyTo(outputFile, overwrite = true)
                if (outputFile.exists() && outputFile.length() > 0) {
                    Log.d(TAG, "SUCCESS: Fallback copy worked, size=${outputFile.length()} bytes")
                    return true
                } else {
                    Log.e(TAG, "ERROR: Fallback copy failed, output exists=${outputFile.exists()}, size=${if (outputFile.exists()) outputFile.length() else 0L}")
                }
            }
            return false
        }
    }

    private fun cleanupOldFiles() {
        try {
            cacheDir.listFiles()?.forEach { file ->
                if (file.name.startsWith("buffer_") && file.name.endsWith(".mp4")) {
                    try {
                        file.delete()
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to delete old file: ${file.name}", e)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error cleaning up old files", e)
        }
    }

    private fun cleanup() {
        try {
            inputSurface?.release()
            inputSurface = null
            
            encoder?.stop()
            encoder?.release()
            encoder = null
            
            currentMuxer?.stop()
            currentMuxer?.release()
            currentMuxer = null
            muxerStarted = false
            
            // Clean up temp files
            tempFiles.forEach { 
                try { it.delete() } catch (e: Exception) {}
            }
            tempFiles.clear()
            
            isRecording.set(false)
        } catch (e: Exception) {
            Log.e(TAG, "Error during cleanup", e)
            try {
                encoder?.release()
                inputSurface?.release()
                currentMuxer?.release()
            } catch (ex: Exception) {}
            encoder = null
            inputSurface = null
            currentMuxer = null
            isRecording.set(false)
        }
    }
}
