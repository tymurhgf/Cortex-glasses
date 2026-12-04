package com.cortex.glasses

import java.nio.ByteBuffer
import java.nio.ByteOrder

object WavUtils {
    const val OUT_RATE = 16000

    fun to16kMonoWav(input: ByteArray): ByteArray {
        val bb = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN)
        var rate = OUT_RATE
        var channels = 1
        var bits = 16
        var dataStart = -1
        var dataLen = 0

        if (input.size >= 12 && String(input, 0, 4, Charsets.US_ASCII) == "RIFF") {
            var pos = 12
            while (pos + 8 <= input.size) {
                val id = String(input, pos, 4, Charsets.US_ASCII)
                val size = bb.getInt(pos + 4)
                if (id == "fmt " && pos + 24 <= input.size) {
                    channels = bb.getShort(pos + 10).toInt().coerceAtLeast(1)
                    rate = bb.getInt(pos + 12)
                    bits = bb.getShort(pos + 22).toInt()
                } else if (id == "data") {
                    dataStart = pos + 8
                    val remaining = input.size - dataStart
                    dataLen = if (size in 1..remaining) size else remaining
                    break
                }
                if (size < 0 || size > input.size) break
                pos += 8 + size + (size and 1)
            }
        } else {
            dataStart = 0
            dataLen = input.size
        }
        if (rate <= 0) rate = OUT_RATE
        if (dataStart < 0) return buildWav(ShortArray(0))

        val bytesPerSample = (bits / 8).coerceAtLeast(1)
        val frames = dataLen / (bytesPerSample * channels)
        val mono = FloatArray(frames)
        for (f in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) {
                val off = dataStart + (f * channels + c) * bytesPerSample
                sum += when (bits) {
                    8 -> ((input[off].toInt() and 0xFF) - 128) / 128f
                    16 -> bb.getShort(off).toFloat() / 32768f
                    24 -> {
                        val v = (input[off].toInt() and 0xFF) or
                            ((input[off + 1].toInt() and 0xFF) shl 8) or
                            (input[off + 2].toInt() shl 16)
                        v.toFloat() / 8388608f
                    }
                    32 -> bb.getInt(off).toFloat() / 2147483648f
                    else -> 0f
                }
            }
            mono[f] = sum / channels
        }

        val outLen = if (rate == OUT_RATE) frames else ((frames.toLong() * OUT_RATE) / rate).toInt()
        val out = ShortArray(outLen)
        val step = rate.toDouble() / OUT_RATE
        for (i in 0 until outLen) {
            val src = i * step
            val i0 = src.toInt().coerceAtMost(frames - 1)
            val i1 = (i0 + 1).coerceAtMost(frames - 1)
            val frac = (src - i0).toFloat().coerceIn(0f, 1f)
            val v = (mono[i0] + (mono[i1] - mono[i0]) * frac) * 32767f
            out[i] = v.coerceIn(-32768f, 32767f).toInt().toShort()
        }
        return buildWav(out)
    }

    fun buildWav(samples: ShortArray): ByteArray {
        val dataBytes = samples.size * 2
        val bb = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray(Charsets.US_ASCII))
        bb.putInt(36 + dataBytes)
        bb.put("WAVE".toByteArray(Charsets.US_ASCII))
        bb.put("fmt ".toByteArray(Charsets.US_ASCII))
        bb.putInt(16)
        bb.putShort(1)                 // PCM
        bb.putShort(1)                 // моно
        bb.putInt(OUT_RATE)
        bb.putInt(OUT_RATE * 2)        // byte rate
        bb.putShort(2)                 // block align
        bb.putShort(16)                // bits per sample
        bb.put("data".toByteArray(Charsets.US_ASCII))
        bb.putInt(dataBytes)
        for (s in samples) bb.putShort(s)
        return bb.array()
    }
}
