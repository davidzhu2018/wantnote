package com.davidzhu.wantnote.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean

enum class RecordingState {
    IDLE,
    RECORDING,
    PAUSED,
}

/**
 * 0.24.1：录音引擎（基于 AudioRecord 直接录制 16kHz / 16-bit / 单声道标准 WAV）。
 *
 * 相比 MediaRecorder AAC_ADTS：
 * - 天然支持无损暂停与继续，不会出现暂停/恢复导致 ADTS 头损坏；
 * - Android MediaPlayer 原生直接播放；
 * - 阿里云 NLS 一句话识别可直接接收其 16kHz 16-bit 单声道 PCM 数据，彻底避免 HTTP 400。
 */
class AudioRecorderManager(@Suppress("UNUSED_PARAMETER") private val context: Context) {
    private var audioRecord: AudioRecord? = null
    private var outputFile: File? = null
    private var workerThread: Thread? = null
    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    @Volatile
    private var pcmByteCount: Long = 0L

    var state: RecordingState = RecordingState.IDLE
        private set

    @SuppressLint("MissingPermission")
    fun start(targetFile: File) {
        cancel()
        targetFile.parentFile?.mkdirs()
        val sampleRate = AudioPcmDecoder.TARGET_SAMPLE_RATE
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val audioFormat = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
            .coerceAtLeast(sampleRate / 5 * 2)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            channelConfig,
            audioFormat,
            minBuf * 2,
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            throw IllegalStateException("无法初始化麦克风录音器，请检查麦克风权限")
        }

        outputFile = targetFile
        pcmByteCount = 0L
        running.set(true)
        paused.set(false)
        audioRecord = rec
        state = RecordingState.RECORDING

        val bufSize = minBuf
        val thread = Thread({
            var fos: FileOutputStream? = null
            try {
                fos = FileOutputStream(targetFile)
                // 先写入 44 字节 WAV 占位头，停止时回填真实长度
                fos.write(AudioPcmDecoder.buildWavHeader(0L, sampleRate, 1))
                rec.startRecording()
                val buffer = ByteArray(bufSize)
                while (running.get()) {
                    val read = rec.read(buffer, 0, buffer.size)
                    if (read > 0 && !paused.get()) {
                        fos.write(buffer, 0, read)
                        pcmByteCount += read
                    }
                }
                fos.flush()
            } catch (_: Exception) {
                // 异常时由 stop() 检查文件长度处理
            } finally {
                runCatching { fos?.close() }
                runCatching { rec.stop() }
                runCatching { rec.release() }
            }
        }, "WantNote-AudioRecorder")
        workerThread = thread
        thread.start()
    }

    fun pause() {
        if (state != RecordingState.RECORDING) return
        paused.set(true)
        state = RecordingState.PAUSED
    }

    fun resume() {
        if (state != RecordingState.PAUSED) return
        paused.set(false)
        state = RecordingState.RECORDING
    }

    /** 停止录音并回填 WAV 头长度；若录音为空则返回 null。 */
    fun stop(): File? {
        val file = outputFile
        running.set(false)
        paused.set(false)
        runCatching { workerThread?.join(2000) }
        workerThread = null
        audioRecord = null
        outputFile = null
        state = RecordingState.IDLE

        if (file == null || !file.exists() || pcmByteCount <= 0L) {
            runCatching { file?.delete() }
            return null
        }
        runCatching {
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0)
                raf.write(AudioPcmDecoder.buildWavHeader(pcmByteCount, AudioPcmDecoder.TARGET_SAMPLE_RATE, 1))
            }
        }
        return file.takeIf { it.exists() && it.length() > 44L }
    }

    /** 取消录音并清理临时音频文件。 */
    fun cancel() {
        val file = outputFile
        running.set(false)
        paused.set(false)
        runCatching { workerThread?.join(1500) }
        workerThread = null
        audioRecord = null
        outputFile = null
        pcmByteCount = 0L
        state = RecordingState.IDLE
        runCatching { file?.delete() }
    }
}
