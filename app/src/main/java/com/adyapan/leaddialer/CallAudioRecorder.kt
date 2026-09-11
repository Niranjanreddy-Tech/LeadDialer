package com.adyapan.leaddialer

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import java.io.File

/**
 * CallAudioRecorder — Safe audio recorder for call summarization.
 * Records audio during OFFHOOK call state to app internal cache.
 */
object CallAudioRecorder {

    private const val TAG = "CallAudioRecorder"
    private var mediaRecorder: MediaRecorder? = null
    private var currentOutputFile: File? = null
    private var isRecording = false

    private fun getRecordingsDirectory(context: Context): File {
        // Priority 1: Android/media/com.adyapan.leaddialer/call_recordings (Visible in File Manager like WhatsApp & Telegram)
        try {
            @Suppress("DEPRECATION")
            val mediaDirs = context.externalMediaDirs
            if (mediaDirs.isNotEmpty() && mediaDirs[0] != null) {
                val mediaDir = File(mediaDirs[0], "call_recordings")
                if (mediaDir.exists() || mediaDir.mkdirs()) {
                    return mediaDir
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not create external media directory: ${e.message}")
        }

        // Priority 2: Fallback to internal cache if external media is unavailable
        return File(context.cacheDir, "call_recordings").apply { if (!exists()) mkdirs() }
    }

    fun startRecording(context: Context, phone: String): File? {
        if (isRecording) {
            Log.w(TAG, "Already recording. Stopping previous session.")
            stopRecording()
        }

        return try {
            val recordDir = getRecordingsDirectory(context)
            val cleanPhone = phone.filter { it.isDigit() }.takeLast(10)
            val fileName = "call_${cleanPhone}_${System.currentTimeMillis()}.m4a"
            val outputFile = File(recordDir, fileName)
            currentOutputFile = outputFile

            // Set audio manager to MODE_IN_CALL for in-ear receiver audio stream capturing
            try {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                am?.mode = android.media.AudioManager.MODE_IN_CALL
            } catch (ae: Exception) {
                Log.w(TAG, "Failed to set AudioManager mode: ${ae.message}")
            }

            @Suppress("DEPRECATION")
            val sources = listOf(
                MediaRecorder.AudioSource.VOICE_CALL,          // Source 4: Direct Telephony In-Ear Line
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, // Source 7: Telephony audio stream
                MediaRecorder.AudioSource.VOICE_DOWNLINK,      // Source 3: Incoming caller audio
                MediaRecorder.AudioSource.VOICE_UPLINK,        // Source 2: Outgoing agent audio
                MediaRecorder.AudioSource.VOICE_RECOGNITION,   // Source 6: Raw audio stream
                MediaRecorder.AudioSource.MIC                  // Source 1: Standard Microphone
            )

            var started = false
            for (src in sources) {
                try {
                    val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        MediaRecorder(context)
                    } else {
                        @Suppress("DEPRECATION")
                        MediaRecorder()
                    }
                    recorder.setAudioSource(src)
                    recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    recorder.setAudioSamplingRate(44100)
                    recorder.setAudioEncodingBitRate(96000)
                    recorder.setOutputFile(outputFile.absolutePath)
                    recorder.prepare()
                    recorder.start()

                    mediaRecorder = recorder
                    isRecording = true
                    started = true
                    Log.d(TAG, "Recording started successfully with source $src: ${outputFile.absolutePath}")
                    break
                } catch (se: Exception) {
                    Log.w(TAG, "Audio source $src failed: ${se.message}")
                }
            }

            if (started) outputFile else null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start audio recording: ${e.message}")
            cleanup()
            null
        }
    }

    fun stopRecording(): File? {
        if (!isRecording) return currentOutputFile

        val file = currentOutputFile
        try {
            mediaRecorder?.stop()
            mediaRecorder?.release()
            Log.d(TAG, "Recording stopped successfully: ${file?.absolutePath}")
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping MediaRecorder: ${e.message}")
        } finally {
            mediaRecorder = null
            isRecording = false
        }
        return file
    }

    fun cleanup(context: Context? = null) {
        try {
            mediaRecorder?.release()
        } catch (e: Exception) {}
        try {
            context?.let {
                val am = it.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                am?.mode = android.media.AudioManager.MODE_NORMAL
            }
        } catch (e: Exception) {}
        mediaRecorder = null
        isRecording = false
    }

    fun getLatestRecording(context: Context, phone: String): File? {
        val cleanPhone = phone.filter { it.isDigit() }.takeLast(10)
        val dirsToCheck = listOf(
            getRecordingsDirectory(context),
            File(context.cacheDir, "call_recordings")
        )

        for (dir in dirsToCheck) {
            if (!dir.exists()) continue
            val match = dir.listFiles()
                ?.filter { it.name.contains(cleanPhone) && it.extension == "m4a" }
                ?.maxByOrNull { it.lastModified() }
            if (match != null) return match
        }
        return null
    }
}
