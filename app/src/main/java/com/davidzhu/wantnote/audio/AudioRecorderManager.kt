package com.davidzhu.wantnote.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

enum class RecordingState {
    IDLE,
    RECORDING,
    PAUSED,
}

/**
 * 0.24.2：录音引擎（基于 AudioRecord 直接录制 16kHz / 16-bit / 单声道标准 WAV，
 * 并实时输出 24 段音频频谱能量流供录音界面渲染动态频谱动画）。
 */
class AudioRecorderManager(@Suppress("UNUSED_PARAMETER") private val context: Context) {
    private var audioRecord: AudioRecord? = null
    private var outputFile: File? = null
    private var workerThread: Thread? = null
    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    @Volatile
    private var pcmByteCount: Long = 0L

    private val _spectrumLevels = MutableStateFlow(List(SPECTRUM_BAR_COUNT) { IDLE_LEVEL })
    val spectrumLevels: StateFlow<List<Float>> = _spectrumLevels.asStateFlow()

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
            var lastEmitMs = 0L
            try {
                fos = FileOutputStream(targetFile)
                fos.write(AudioPcmDecoder.buildWavHeader(0L, sampleRate, 1))
                rec.startRecording()
                val buffer = ByteArray(bufSize)
                while (running.get()) {
                    val read = rec.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        if (!paused.get()) {
                            fos.write(buffer, 0, read)
                            pcmByteCount += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmitMs >= 55L) {
                                lastEmitMs = now
                                _spectrumLevels.value = computeSpectrumBars(buffer, read, SPECTRUM_BAR_COUNT)
                            }
                        } else {
                            _spectrumLevels.value = List(SPECTRUM_BAR_COUNT) { IDLE_LEVEL }
                        }
                    }
                }
                fos.flush()
            } catch (_: Exception) {
                // 异常时由 stop() 检查文件长度处理
            } finally {
                _spectrumLevels.value = List(SPECTRUM_BAR_COUNT) { IDLE_LEVEL }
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
        _spectrumLevels.value = List(SPECTRUM_BAR_COUNT) { IDLE_LEVEL }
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
        _spectrumLevels.value = List(SPECTRUM_BAR_COUNT) { IDLE_LEVEL }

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
        _spectrumLevels.value = List(SPECTRUM_BAR_COUNT) { IDLE_LEVEL }
        runCatching { file?.delete() }
    }

    companion object {
        const val SPECTRUM_BAR_COUNT = 24
        const val IDLE_LEVEL = 0.12f

        /** 从 16-bit 小端 PCM 缓冲区切段计算实时频谱柱高度（0.12f..1.0f，纯 JVM 可单测）。 */
        internal fun computeSpectrumBars(pcm: ByteArray, length: Int, barCount: Int = SPECTRUM_BAR_COUNT): List<Float> {
            val sampleCount = (length.coerceAtMost(pcm.size)) / 2
            if (sampleCount <= 0 || barCount <= 0) return List(barCount.coerceAtLeast(1)) { IDLE_LEVEL }
            val step = (sampleCount / barCount).coerceAtLeast(1)
            return List(barCount) { idx ->
                val startSample = (idx * step).coerceAtMost(sampleCount - 1)
                val endSample = ((idx + 1) * step).coerceAtMost(sampleCount)
                var sumSq = 0.0
                var count = 0
                for (s in startSample until endSample) {
                    val lo = pcm[s * 2].toInt() and 0xFF
                    val hi = pcm[s * 2 + 1].toInt()
                    val sample = ((hi shl 8) or lo).toShort().toInt()
                    val norm = abs(sample) / 32768.0
                    sumSq += norm * norm
                    count += 1
                }
                val rms = if (count > 0) sqrt(sumSq / count) else 0.0
                // sqrt 压缩动态范围，使正常人声清晰跃动
                val boosted = sqrt((rms * 4.5).coerceIn(0.0, 1.0)).toFloat()
                boosted.coerceIn(IDLE_LEVEL, 1.0f)
            }
        }
    }
}
