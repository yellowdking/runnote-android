package com.yellowdking.runnote.core.offline

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.roundToInt

/**
 * On-device audio PCM decoder & linear resampler producing mono 16000 Hz normalized floats [-1.0f, 1.0f].
 * Includes a pure-JVM RIFF WAV PCM/IEEE-Float fast-path plus Android MediaExtractor + MediaCodec decoding
 * for compressed containers (.m4a, .aac, .mp4, .ogg, .mp3, .flac, .3gp).
 */
object AudioPcmDecoder {
    const val TARGET_SAMPLE_RATE: Int = 16000

    private const val WAV_FORMAT_PCM: Int = 0x0001
    private const val WAV_FORMAT_IEEE_FLOAT: Int = 0x0003
    private const val WAV_FORMAT_EXTENSIBLE: Int = 0xFFFE
    private const val CODEC_TIMEOUT_US: Long = 10_000L
    private const val MAX_IDLE_DECODE_SPINS: Int = 600

    private class FloatAccumulator(initialCapacity: Int = 16_384) {
        private var buf = FloatArray(initialCapacity.coerceAtLeast(256))
        var size: Int = 0
            private set

        fun add(value: Float) {
            if (size >= buf.size) {
                buf = buf.copyOf(buf.size * 2)
            }
            buf[size++] = value.coerceIn(-1.0f, 1.0f)
        }

        fun addAll(values: FloatArray, offset: Int = 0, length: Int = values.size - offset) {
            if (length <= 0) return
            val needed = size + length
            if (needed > buf.size) {
                var nextCap = buf.size
                while (nextCap < needed) {
                    nextCap *= 2
                }
                buf = buf.copyOf(nextCap)
            }
            for (i in 0 until length) {
                buf[size + i] = values[offset + i].coerceIn(-1.0f, 1.0f)
            }
            size += length
        }

        fun toFloatArray(): FloatArray = buf.copyOf(size)
    }

    fun isRiffWav(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        return bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() &&
            bytes[11] == 'E'.code.toByte()
    }

    fun resampleMonoLinear(
        samples: FloatArray,
        srcRate: Int,
        dstRate: Int = TARGET_SAMPLE_RATE,
    ): FloatArray {
        require(srcRate > 0 && dstRate > 0) { "Invalid sample rate: $srcRate -> $dstRate" }
        if (samples.isEmpty()) return FloatArray(0)
        if (srcRate == dstRate) {
            return FloatArray(samples.size) { i -> samples[i].coerceIn(-1.0f, 1.0f) }
        }
        val outLen = ((samples.size.toDouble() * dstRate.toDouble()) / srcRate.toDouble())
            .roundToInt()
            .coerceAtLeast(1)
        if (samples.size == 1 || outLen == 1) {
            val v = samples[0].coerceIn(-1.0f, 1.0f)
            return FloatArray(outLen) { v }
        }
        val out = FloatArray(outLen)
        val step = srcRate.toDouble() / dstRate.toDouble()
        val lastIdx = samples.size - 1
        for (i in 0 until outLen) {
            val pos = i.toDouble() * step
            val i0 = pos.toInt().coerceIn(0, lastIdx)
            val i1 = (i0 + 1).coerceAtMost(lastIdx)
            val frac = (pos - i0.toDouble()).toFloat().coerceIn(0.0f, 1.0f)
            val interp = samples[i0] * (1.0f - frac) + samples[i1] * frac
            out[i] = interp.coerceIn(-1.0f, 1.0f)
        }
        return out
    }

    fun decodeWavPcm16(
        wavBytes: ByteArray,
        targetSampleRate: Int = TARGET_SAMPLE_RATE,
    ): FloatArray {
        if (wavBytes.isEmpty()) return FloatArray(0)
        require(isRiffWav(wavBytes)) { "Invalid RIFF/WAVE header" }
        require(wavBytes.size >= 44) { "Truncated WAV container" }

        val buf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        var audioFormat = 0
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var dataOffset = -1
        var dataLength = 0

        var cursor = 12
        while (cursor + 8 <= wavBytes.size) {
            val c0 = wavBytes[cursor].toInt().toChar()
            val c1 = wavBytes[cursor + 1].toInt().toChar()
            val c2 = wavBytes[cursor + 2].toInt().toChar()
            val c3 = wavBytes[cursor + 3].toInt().toChar()
            val chunkId = "$c0$c1$c2$c3"
            val chunkSize = buf.getInt(cursor + 4)
            val bodyStart = cursor + 8
            if (chunkSize < 0 || bodyStart > wavBytes.size) break
            val available = (wavBytes.size - bodyStart).coerceAtLeast(0)
            val safeChunkSize = chunkSize.coerceAtMost(available)

            if (chunkId == "fmt " && safeChunkSize >= 16) {
                val rawFormat = buf.getShort(bodyStart).toInt() and 0xFFFF
                channels = buf.getShort(bodyStart + 2).toInt() and 0xFFFF
                sampleRate = buf.getInt(bodyStart + 4)
                bitsPerSample = buf.getShort(bodyStart + 14).toInt() and 0xFFFF
                audioFormat = if (rawFormat == WAV_FORMAT_EXTENSIBLE && safeChunkSize >= 26) {
                    buf.getShort(bodyStart + 24).toInt() and 0xFFFF
                } else {
                    rawFormat
                }
            } else if (chunkId == "data") {
                dataOffset = bodyStart
                dataLength = safeChunkSize
                break
            }

            val advance = 8L + chunkSize.toLong() + (if (chunkSize % 2 != 0) 1L else 0L)
            if (advance <= 0L || cursor.toLong() + advance > wavBytes.size.toLong()) break
            cursor += advance.toInt()
        }

        require(channels >= 1 && sampleRate > 0 && dataOffset >= 0) { "Malformed WAV fmt/data chunks" }
        if (dataLength <= 0) return FloatArray(0)

        val mono = when {
            audioFormat == WAV_FORMAT_PCM && bitsPerSample == 16 -> {
                val bytesPerFrame = 2 * channels
                val frameCount = dataLength / bytesPerFrame
                FloatArray(frameCount) { f ->
                    val frameBase = dataOffset + f * bytesPerFrame
                    var sum = 0.0f
                    for (ch in 0 until channels) {
                        val s = buf.getShort(frameBase + ch * 2).toInt()
                        sum += (s / 32768.0f)
                    }
                    (sum / channels.toFloat()).coerceIn(-1.0f, 1.0f)
                }
            }
            audioFormat == WAV_FORMAT_PCM && bitsPerSample == 8 -> {
                val bytesPerFrame = channels
                val frameCount = dataLength / bytesPerFrame
                FloatArray(frameCount) { f ->
                    val frameBase = dataOffset + f * bytesPerFrame
                    var sum = 0.0f
                    for (ch in 0 until channels) {
                        val u = wavBytes[frameBase + ch].toInt() and 0xFF
                        sum += ((u - 128) / 128.0f)
                    }
                    (sum / channels.toFloat()).coerceIn(-1.0f, 1.0f)
                }
            }
            audioFormat == WAV_FORMAT_PCM && bitsPerSample == 24 -> {
                val bytesPerFrame = 3 * channels
                val frameCount = dataLength / bytesPerFrame
                FloatArray(frameCount) { f ->
                    val frameBase = dataOffset + f * bytesPerFrame
                    var sum = 0.0f
                    for (ch in 0 until channels) {
                        val p = frameBase + ch * 3
                        val b0 = wavBytes[p].toInt() and 0xFF
                        val b1 = wavBytes[p + 1].toInt() and 0xFF
                        val b2 = wavBytes[p + 2].toInt() // sign-extended MSB
                        val s24 = b0 or (b1 shl 8) or (b2 shl 16)
                        sum += (s24 / 8_388_608.0f)
                    }
                    (sum / channels.toFloat()).coerceIn(-1.0f, 1.0f)
                }
            }
            audioFormat == WAV_FORMAT_PCM && bitsPerSample == 32 -> {
                val bytesPerFrame = 4 * channels
                val frameCount = dataLength / bytesPerFrame
                FloatArray(frameCount) { f ->
                    val frameBase = dataOffset + f * bytesPerFrame
                    var sum = 0.0f
                    for (ch in 0 until channels) {
                        val s32 = buf.getInt(frameBase + ch * 4)
                        sum += (s32.toDouble() / 2_147_483_648.0).toFloat()
                    }
                    (sum / channels.toFloat()).coerceIn(-1.0f, 1.0f)
                }
            }
            audioFormat == WAV_FORMAT_IEEE_FLOAT && bitsPerSample == 32 -> {
                val bytesPerFrame = 4 * channels
                val frameCount = dataLength / bytesPerFrame
                FloatArray(frameCount) { f ->
                    val frameBase = dataOffset + f * bytesPerFrame
                    var sum = 0.0f
                    for (ch in 0 until channels) {
                        val v = buf.getFloat(frameBase + ch * 4)
                        if (v.isFinite()) sum += v
                    }
                    (sum / channels.toFloat()).coerceIn(-1.0f, 1.0f)
                }
            }
            else -> throw IllegalArgumentException("Unsupported WAV encoding: fmt=$audioFormat bits=$bitsPerSample")
        }

        return if (targetSampleRate > 0 && sampleRate != targetSampleRate) {
            resampleMonoLinear(mono, sampleRate, targetSampleRate)
        } else {
            mono
        }
    }

    fun encodeWavPcm16Mono(
        samples: FloatArray,
        sampleRate: Int = TARGET_SAMPLE_RATE,
    ): ByteArray {
        require(sampleRate > 0) { "Invalid sample rate: $sampleRate" }
        val dataBytes = samples.size * 2
        val out = ByteArray(44 + dataBytes)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        out[0] = 'R'.code.toByte()
        out[1] = 'I'.code.toByte()
        out[2] = 'F'.code.toByte()
        out[3] = 'F'.code.toByte()
        buf.putInt(4, 36 + dataBytes)
        out[8] = 'W'.code.toByte()
        out[9] = 'A'.code.toByte()
        out[10] = 'V'.code.toByte()
        out[11] = 'E'.code.toByte()
        out[12] = 'f'.code.toByte()
        out[13] = 'm'.code.toByte()
        out[14] = 't'.code.toByte()
        out[15] = ' '.code.toByte()
        buf.putInt(16, 16)
        buf.putShort(20, WAV_FORMAT_PCM.toShort())
        buf.putShort(22, 1.toShort())
        buf.putInt(24, sampleRate)
        buf.putInt(28, sampleRate * 2)
        buf.putShort(32, 2.toShort())
        buf.putShort(34, 16.toShort())
        out[36] = 'd'.code.toByte()
        out[37] = 'a'.code.toByte()
        out[38] = 't'.code.toByte()
        out[39] = 'a'.code.toByte()
        buf.putInt(40, dataBytes)
        for (i in samples.indices) {
            val clamped = samples[i].coerceIn(-1.0f, 1.0f)
            val s16 = (clamped * 32767.0f).roundToInt().coerceIn(-32768, 32767).toShort()
            buf.putShort(44 + i * 2, s16)
        }
        return out
    }

    fun decodeBytes(
        audioBytes: ByteArray,
        context: Context? = null,
        mimeHint: String = "",
        targetSampleRate: Int = TARGET_SAMPLE_RATE,
    ): FloatArray {
        if (audioBytes.isEmpty()) return FloatArray(0)
        if (isRiffWav(audioBytes)) {
            return decodeWavPcm16(audioBytes, targetSampleRate)
        }
        val cleanMime = mimeHint.trim().lowercase()
        val ext = when {
            "ogg" in cleanMime || "opus" in cleanMime -> ".ogg"
            "aac" in cleanMime -> ".aac"
            "mpeg" in cleanMime || "mp3" in cleanMime -> ".mp3"
            "flac" in cleanMime -> ".flac"
            "3gp" in cleanMime -> ".3gp"
            "wav" in cleanMime -> ".wav"
            else -> ".m4a"
        }
        val baseDir = context?.cacheDir ?: File(System.getProperty("java.io.tmpdir", "."))
        baseDir.mkdirs()
        val tmpFile = File(baseDir, "rn_dec_${UUID.randomUUID().toString().replace("-", "")}$ext")
        return try {
            FileOutputStream(tmpFile).use { it.write(audioBytes) }
            decodeFile(tmpFile, targetSampleRate)
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    fun decodeFile(
        file: File,
        targetSampleRate: Int = TARGET_SAMPLE_RATE,
    ): FloatArray {
        if (!file.isFile || file.length() <= 0L) return FloatArray(0)
        val header = ByteArray(12)
        val readHdr = runCatching {
            FileInputStream(file).use { it.read(header) }
        }.getOrDefault(0)
        if (readHdr == 12 && isRiffWav(header)) {
            return decodeWavPcm16(file.readBytes(), targetSampleRate)
        }

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(file.absolutePath)
            var trackIndex = -1
            var trackFormat: MediaFormat? = null
            var trackMime = ""
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val m = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (m.startsWith("audio/")) {
                    trackIndex = i
                    trackFormat = fmt
                    trackMime = m
                    break
                }
            }
            if (trackIndex < 0 || trackFormat == null || trackMime.isEmpty()) {
                throw IllegalArgumentException("未找到音频轨道")
            }

            extractor.selectTrack(trackIndex)
            var sampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                TARGET_SAMPLE_RATE
            }
            var channelCount = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else {
                1
            }
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            runCatching {
                trackFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            }

            val decoder = MediaCodec.createDecoderByType(trackMime)
            codec = decoder
            decoder.configure(trackFormat, null, null, 0)
            decoder.start()

            val accum = FloatAccumulator(initialCapacity = (sampleRate * 4).coerceIn(16_384, 262_144))
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idleSpins = 0

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                        val readBytes = if (inBuf != null) {
                            inBuf.clear()
                            extractor.readSampleData(inBuf, 0)
                        } else {
                            -1
                        }
                        if (readBytes < 0) {
                            decoder.queueInputBuffer(
                                inIdx,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                            decoder.queueInputBuffer(inIdx, 0, readBytes, ptsUs, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = decoder.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = decoder.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                        idleSpins = 0
                    }
                    outIdx >= 0 -> {
                        idleSpins = 0
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            appendPcmBufferToMono(
                                buffer = outBuf,
                                offset = info.offset,
                                size = info.size,
                                channels = channelCount,
                                pcmEncoding = pcmEncoding,
                                dest = accum,
                            )
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                    else -> {
                        if (inputDone) {
                            idleSpins++
                            if (idleSpins >= MAX_IDLE_DECODE_SPINS) {
                                outputDone = true
                            }
                        }
                    }
                }
            }

            val mono = accum.toFloatArray()
            if (targetSampleRate > 0 && sampleRate > 0 && sampleRate != targetSampleRate) {
                resampleMonoLinear(mono, sampleRate, targetSampleRate)
            } else {
                mono
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun appendPcmBufferToMono(
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
        channels: Int,
        pcmEncoding: Int,
        dest: FloatAccumulator,
    ) {
        val chCount = channels.coerceAtLeast(1)
        val slice = buffer.duplicate()
        val safeStart = offset.coerceIn(0, slice.capacity())
        val safeEnd = (offset + size).coerceIn(safeStart, slice.capacity())
        if (safeEnd <= safeStart) return
        slice.position(safeStart)
        slice.limit(safeEnd)
        slice.order(ByteOrder.LITTLE_ENDIAN)

        when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val fb = slice.asFloatBuffer()
                val frames = fb.remaining() / chCount
                for (f in 0 until frames) {
                    var sum = 0.0f
                    for (c in 0 until chCount) {
                        val v = fb.get()
                        if (v.isFinite()) sum += v
                    }
                    dest.add(sum / chCount.toFloat())
                }
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val frames = slice.remaining() / chCount
                for (f in 0 until frames) {
                    var sum = 0.0f
                    for (c in 0 until chCount) {
                        val u = slice.get().toInt() and 0xFF
                        sum += (u - 128) / 128.0f
                    }
                    dest.add(sum / chCount.toFloat())
                }
            }
            else -> {
                val sb = slice.asShortBuffer()
                val frames = sb.remaining() / chCount
                for (f in 0 until frames) {
                    var sum = 0.0f
                    for (c in 0 until chCount) {
                        sum += sb.get().toInt() / 32768.0f
                    }
                    dest.add(sum / chCount.toFloat())
                }
            }
        }
    }
}
