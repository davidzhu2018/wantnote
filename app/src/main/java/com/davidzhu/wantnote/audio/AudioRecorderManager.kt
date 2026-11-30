package com.davidzhu.wantnote.audio

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

enum class RecordingState {
    IDLE,
    RECORDING,
    PAUSED,
}

/**
 * 0.24.0：录音引擎（支持开始、暂停、继续、停止与取消）。
 *
 * 录制为 16kHz 单声道 AAC (ADTS) `.aac` 文件：
 * - Android MediaPlayer 原生直接播放；
 * - MediaRecorder.pause()/resume() 自 API 24 起原生支持；
 * - 阿里云 NLS 一句话识别可直接接收 `format=aac` 音频流，无需转码。
 */
class AudioRecorderManager(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    var state: RecordingState = RecordingState.IDLE
        private set

    fun start(targetFile: File) {
        releaseRecorder()
        targetFile.parentFile?.mkdirs()
        val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context.applicationContext)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        try {
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioSamplingRate(16000)
            mr.setAudioChannels(1)
            mr.setAudioEncodingBitRate(64000)
            mr.setOutputFile(targetFile.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr
            outputFile = targetFile
            state = RecordingState.RECORDING
        } catch (e: Exception) {
            runCatching { mr.release() }
            runCatching { targetFile.delete() }
            recorder = null
            outputFile = null
            state = RecordingState.IDLE
            throw e
        }
    }

    fun pause() {
        if (state != RecordingState.RECORDING) return
        recorder?.pause()
        state = RecordingState.PAUSED
    }

    fun resume() {
        if (state != RecordingState.PAUSED) return
        recorder?.resume()
        state = RecordingState.RECORDING
    }

    /** 停止录音并返回录好的文件；若录音失败或文件为空则返回 null。 */
    fun stop(): File? {
        val file = outputFile
        try {
            if (state == RecordingState.RECORDING || state == RecordingState.PAUSED) {
                recorder?.stop()
            }
        } catch (_: Exception) {
            runCatching { file?.delete() }
            releaseRecorder()
            return null
        } finally {
            releaseRecorder()
        }
        return file?.takeIf { it.exists() && it.length() > 0L }
    }

    /** 取消录音并清理临时音频文件。 */
    fun cancel() {
        val file = outputFile
        runCatching {
            if (state == RecordingState.RECORDING || state == RecordingState.PAUSED) {
                recorder?.stop()
            }
        }
        releaseRecorder()
        runCatching { file?.delete() }
    }

    private fun releaseRecorder() {
        runCatching { recorder?.reset() }
        runCatching { recorder?.release() }
        recorder = null
        outputFile = null
        state = RecordingState.IDLE
    }
}
