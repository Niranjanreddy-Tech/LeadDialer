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

    fun startRecording(context: Context, phone: String): File? {
        if (isRecording) {
            Log.w(TAG, "Already recording. Stopping previous session.")
            stopRecording()
        }

        return try {
            val cacheDir = File(context.cacheDir, "call_recordings").apply { if (!exists()) mkdirs() }
            val cleanPhone = phone.filter { it.isDigit() }.takeLast(10)
            val fileName = "call_${cleanPhone}_${System.currentTimeMillis()}.m4a"
            val outputFile = File(cacheDir, fileName)
            currentOutputFile = outputFile

            val sources = listOf(
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION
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

    fun cleanup() {
        try {
            mediaRecorder?.release()
        } catch (e: Exception) {}
        mediaRecorder = null
        isRecording = false
    }

    fun getLatestRecording(context: Context, phone: String): File? {
        val cleanPhone = phone.filter { it.isDigit() }.takeLast(10)
        val cacheDir = File(context.cacheDir, "call_recordings")
        if (!cacheDir.exists()) return null

        return cacheDir.listFiles()
            ?.filter { it.name.contains(cleanPhone) && it.extension == "m4a" }
            ?.maxByOrNull { it.lastModified() }
    }
}
