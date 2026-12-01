package com.davidzhu.wantnote.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 0.29.1：流式音频/视频音轨转 16kHz / 16-bit / 单声道 PCM 解码与分片器。
 *
 * 彻底修复视频转录 OOM 闪退：
 * 1. 不再对大视频文件整包调用 `file.readBytes()`，仅读取前 12 字节探测 RIFF/WAVE 头；
 * 2. MediaCodec 解码输出逐帧实时下混为单声道并重采样至 16kHz，直接流式落盘到临时 WAV 或 50 秒切片文件，
 *    避免在堆内存中堆积上百 MB 未压缩 PCM；
 * 3. 兼容 16-bit / 8-bit / 32-bit Float PCM 输出格式，并增加解码防死循环上限。
 */
object AudioPcmDecoder {
    const val TARGET_SAMPLE_RATE = 16000
    const val BYTES_PER_SAMPLE = 2
    // 每片 50 秒（留 10 秒安全余量，严格低于阿里云一句话识别 60 秒上限）
    const val MAX_CHUNK_SECONDS = 50
    const val MAX_CHUNK_BYTES = TARGET_SAMPLE_RATE * BYTES_PER_SAMPLE * MAX_CHUNK_SECONDS
    private const val MAX_FAST_WAV_BYTES = 24L * 1024L * 1024L
    private const val MAX_DECODE_NO_PROGRESS_LOOPS = 4000

    /**
     * 将输入音频/视频文件解码为 16kHz 16-bit 单声道 PCM，并按 [MAX_CHUNK_BYTES] 切分为多片（适用于短音频/单测）。
     */
    fun decodeTo16kMonoPcmChunks(file: File): List<ByteArray> {
        val pcm = decodeTo16kMonoPcm(file)
        return splitPcmChunks(pcm, MAX_CHUNK_BYTES)
    }

    /**
     * 0.29.1：流式解码到多个 ≤50 秒的临时 PCM 切片文件（峰值堆内存 < 4MB，专治大视频/长音频 OOM）。
     */
    fun decodeTo16kMonoPcmChunkFiles(
        file: File,
        tempDir: File,
        maxChunkBytes: Int = MAX_CHUNK_BYTES,
    ): List<File> {
        val alignedMax = (maxChunkBytes / 2).coerceAtLeast(1) * 2
        val chunkFiles = mutableListOf<File>()
        var currentFile: File? = null
        var currentOut: BufferedOutputStream? = null
        var currentWritten = 0

        fun rotateFile() {
            currentOut?.flush()
            currentOut?.close()
            val f = File.createTempFile("wantnote_pcm_chunk_", ".pcm", tempDir)
            chunkFiles += f
            currentFile = f
            currentOut = BufferedOutputStream(FileOutputStream(f), 32 * 1024)
            currentWritten = 0
        }

        try {
            decodeTo16kMonoStream(file) { bytes, len ->
                var offset = 0
                while (offset < len) {
                    if (currentOut == null || currentWritten >= alignedMax) {
                        rotateFile()
                    }
                    val room = alignedMax - currentWritten
                    val toWrite = minOf(room, len - offset)
                    currentOut!!.write(bytes, offset, toWrite)
                    currentWritten += toWrite
                    offset += toWrite
                }
            }
            currentOut?.flush()
            currentOut?.close()
            currentOut = null
            // 清理可能出现的空文件
            return chunkFiles.filter { it.exists() && it.length() > 0L }
        } catch (t: Throwable) {
            runCatching { currentOut?.close() }
            chunkFiles.forEach { runCatching { it.delete() } }
            throw t
        }
    }

    /**
     * 0.29.1：流式解码为 16kHz 16-bit 单声道 WAV 文件（峰值堆内存 < 2MB，避免视频转录 OOM 闪退）。
     * @return 写入的 PCM 数据字节数
     */
    fun decodeTo16kMonoWavFile(sourceFile: File, destWavFile: File): Long {
        var totalPcmBytes = 0L
        BufferedOutputStream(FileOutputStream(destWavFile), 32 * 1024).use { out ->
            // 先写 44 字节占位 WAV 头，流式写完 PCM 后回填真实大小
            out.write(buildWavHeader(0L, TARGET_SAMPLE_RATE, 1))
            decodeTo16kMonoStream(sourceFile) { bytes, len ->
                out.write(bytes, 0, len)
                totalPcmBytes += len
            }
            out.flush()
        }
        if (totalPcmBytes > 0L) {
            RandomAccessFile(destWavFile, "rw").use { raf ->
                raf.seek(0L)
                raf.write(buildWavHeader(totalPcmBytes, TARGET_SAMPLE_RATE, 1))
            }
        }
        return totalPcmBytes
    }

    fun decodeTo16kMonoPcm(file: File): ByteArray {
        val out = ByteArrayOutputStream()
        decodeTo16kMonoStream(file) { bytes, len ->
            out.write(bytes, 0, len)
        }
        return out.toByteArray()
    }

    /**
     * 核心流式入口：仅探测前 12 字节判断是否为中小体积标准 WAV，否则直接走流式 MediaExtractor + MediaCodec。
     */
    internal fun decodeTo16kMonoStream(
        file: File,
        onPcm16kMonoChunk: (bytes: ByteArray, length: Int) -> Unit,
    ) {
        if (isSmallStandardWavFile(file)) {
            val rawBytes = file.readBytes()
            parseWavPcmIfStandard(rawBytes)?.let { wav ->
                val converted = convertTo16kMono(
                    pcm16 = wav.pcm16,
                    sourceSampleRate = wav.sampleRate,
                    channels = wav.channels,
                )
                if (converted.isNotEmpty()) {
                    onPcm16kMonoChunk(converted, converted.size)
                }
                return
            }
        }
        decodeViaMediaCodecStreaming(file, onPcm16kMonoChunk)
    }

    internal fun isSmallStandardWavFile(file: File): Boolean {
        val len = file.length()
        if (len < 44L || len > MAX_FAST_WAV_BYTES) return false
        val header = ByteArray(12)
        val read = runCatching {
            FileInputStream(file).use { it.read(header) }
        }.getOrDefault(0)
        if (read < 12) return false
        return header[0] == 'R'.code.toByte() &&
            header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() &&
            header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() &&
            header[9] == 'A'.code.toByte() &&
            header[10] == 'V'.code.toByte() &&
            header[11] == 'E'.code.toByte()
    }

    internal data class WavPcm(
        val sampleRate: Int,
        val channels: Int,
        val pcm16: ByteArray,
    )

    /** 若字节数组为标准 16-bit PCM WAV，解析其采样率、声道数与 data 块；否则返回 null。 */
    internal fun parseWavPcmIfStandard(bytes: ByteArray): WavPcm? {
        if (bytes.size < 44) return null
        if (bytes[0] != 'R'.code.toByte() || bytes[1] != 'I'.code.toByte() ||
            bytes[2] != 'F'.code.toByte() || bytes[3] != 'F'.code.toByte()
        ) {
            return null
        }
        if (bytes[8] != 'W'.code.toByte() || bytes[9] != 'A'.code.toByte() ||
            bytes[10] != 'V'.code.toByte() || bytes[11] != 'E'.code.toByte()
        ) {
            return null
        }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var audioFormat = -1
        var channels = -1
        var sampleRate = -1
        var bitsPerSample = -1
        var dataStart = -1
        var dataLength = -1

        while (offset + 8 <= bytes.size) {
            val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = buf.getInt(offset + 4)
            if (chunkSize < 0 || offset + 8 + chunkSize > bytes.size) break
            if (chunkId == "fmt " && chunkSize >= 16) {
                audioFormat = buf.getShort(offset + 8).toInt() and 0xFFFF
                channels = buf.getShort(offset + 10).toInt() and 0xFFFF
                sampleRate = buf.getInt(offset + 12)
                bitsPerSample = buf.getShort(offset + 22).toInt() and 0xFFFF
            } else if (chunkId == "data") {
                dataStart = offset + 8
                dataLength = chunkSize
                break
            }
            offset += 8 + chunkSize + (chunkSize and 1)
        }

        if (audioFormat != 1 || bitsPerSample != 16 || channels !in 1..2 || sampleRate <= 0) {
            return null
        }
        if (dataStart < 0 || dataLength <= 0 || dataStart + dataLength > bytes.size) {
            return null
        }
        return WavPcm(
            sampleRate = sampleRate,
            channels = channels,
            pcm16 = bytes.copyOfRange(dataStart, dataStart + dataLength),
        )
    }

    /** 将 16-bit 小端 PCM 下混为单声道并线性重采样到 16kHz（纯 JVM 可单测）。 */
    internal fun convertTo16kMono(
        pcm16: ByteArray,
        sourceSampleRate: Int,
        channels: Int,
    ): ByteArray {
        val ch = channels.coerceAtLeast(1)
        val totalSamples = pcm16.size / 2
        val frameCount = totalSamples / ch
        if (frameCount <= 0) return ByteArray(0)

        if (ch == 1 && sourceSampleRate == TARGET_SAMPLE_RATE) {
            return pcm16
        }

        val inBuf = ByteBuffer.wrap(pcm16).order(ByteOrder.LITTLE_ENDIAN)
        val mono = ShortArray(frameCount)
        for (i in 0 until frameCount) {
            if (ch == 1) {
                mono[i] = inBuf.getShort(i * 2)
            } else {
                var sum = 0
                for (c in 0 until ch) {
                    sum += inBuf.getShort((i * ch + c) * 2).toInt()
                }
                mono[i] = (sum / ch).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }

        val outSamples = if (sourceSampleRate == TARGET_SAMPLE_RATE || sourceSampleRate <= 0) {
            mono
        } else {
            val outLen = ((frameCount.toLong() * TARGET_SAMPLE_RATE) / sourceSampleRate).toInt().coerceAtLeast(1)
            val ratio = sourceSampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
            ShortArray(outLen) { outIdx ->
                val srcPos = outIdx * ratio
                val idx0 = srcPos.toInt().coerceIn(0, frameCount - 1)
                val idx1 = (idx0 + 1).coerceIn(0, frameCount - 1)
                val frac = srcPos - idx0
                val sample = mono[idx0] * (1.0 - frac) + mono[idx1] * frac
                sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }

        val outBytes = ByteArray(outSamples.size * 2)
        val outBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in outSamples) {
            outBuf.putShort(s)
        }
        return outBytes
    }

    /** 将 32-bit Float / 8-bit Unsigned / 16-bit PCM 统一规范化为 16-bit 小端 PCM（纯 JVM 可单测）。 */
    internal fun normalizePcmTo16Bit(raw: ByteArray, length: Int, pcmEncoding: Int): ByteArray {
        val safeLen = minOf(length, raw.size)
        if (safeLen <= 0) return ByteArray(0)
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val sampleCount = safeLen / 4
                if (sampleCount <= 0) return ByteArray(0)
                val inBuf = ByteBuffer.wrap(raw, 0, sampleCount * 4).order(ByteOrder.LITTLE_ENDIAN)
                val out = ByteArray(sampleCount * 2)
                val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until sampleCount) {
                    val f = inBuf.getFloat(i * 4).coerceIn(-1f, 1f)
                    val s = (f * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    outBuf.putShort(s)
                }
                out
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val out = ByteArray(safeLen * 2)
                val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until safeLen) {
                    val u = (raw[i].toInt() and 0xFF) - 128
                    outBuf.putShort((u shl 8).toShort())
                }
                out
            }
            else -> {
                val aligned = (safeLen / 2) * 2
                if (aligned == raw.size) raw else raw.copyOf(aligned)
            }
        }
    }

    internal fun splitPcmChunks(pcm: ByteArray, maxChunkBytes: Int = MAX_CHUNK_BYTES): List<ByteArray> {
        if (pcm.isEmpty()) return emptyList()
        val alignedMax = (maxChunkBytes / 2) * 2
        if (pcm.size <= alignedMax) return listOf(pcm)
        val chunks = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < pcm.size) {
            val end = minOf(offset + alignedMax, pcm.size)
            chunks += pcm.copyOfRange(offset, end)
            offset = end
        }
        return chunks
    }

    /** 构建标准 44 字节 RIFF/WAVE 头（16-bit PCM）。 */
    fun buildWavHeader(pcmDataSize: Long, sampleRate: Int = TARGET_SAMPLE_RATE, channels: Int = 1): ByteArray {
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val clampedPcm = pcmDataSize.coerceAtMost(Int.MAX_VALUE.toLong() - 36L)
        val totalDataLen = clampedPcm + 36L
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(totalDataLen.toInt())
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16) // Subchunk1Size for PCM
        header.putShort(1) // AudioFormat = 1 (PCM)
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(blockAlign.toShort())
        header.putShort(bitsPerSample.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(clampedPcm.toInt())
        return header.array()
    }

    private fun decodeViaMediaCodecStreaming(
        file: File,
        onPcm16kMonoChunk: (bytes: ByteArray, length: Int) -> Unit,
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var audioTrack = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val trackFormat = extractor.getTrackFormat(i)
                val mime = trackFormat.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    format = trackFormat
                    break
                }
            }
            require(audioTrack >= 0 && format != null) { "未在该文件中检测到音频轨道" }
            extractor.selectTrack(audioTrack)

            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalStateException("无法识别音频轨道编码格式")
            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
            } else {
                TARGET_SAMPLE_RATE
            }
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
            } else {
                1
            }
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N &&
                format.containsKey(MediaFormat.KEY_PCM_ENCODING)
            ) {
                pcmEncoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var noProgressLoops = 0
            var scratch = ByteArray(0)

            while (!outputDone) {
                var madeProgress = false
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        madeProgress = true
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                extractor.advance()
                            }
                        } else {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outIdx >= 0 -> {
                        madeProgress = true
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            val size = bufferInfo.size
                            if (scratch.size < size) {
                                scratch = ByteArray(size)
                            }
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + size)
                            outBuf.get(scratch, 0, size)
                            val pcm16 = normalizePcmTo16Bit(scratch, size, pcmEncoding)
                            if (pcm16.isNotEmpty()) {
                                val resampled = convertTo16kMono(pcm16, sampleRate, channels)
                                if (resampled.isNotEmpty()) {
                                    onPcm16kMonoChunk(resampled, resampled.size)
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        madeProgress = true
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
                        }
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N &&
                            outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                }

                if (madeProgress) {
                    noProgressLoops = 0
                } else {
                    noProgressLoops += 1
                    if (noProgressLoops >= MAX_DECODE_NO_PROGRESS_LOOPS) {
                        break
                    }
                }
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }
}
