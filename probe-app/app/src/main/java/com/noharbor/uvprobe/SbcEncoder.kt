package com.noharbor.uvprobe

/**
 * v0.2.3 PTT test: SBC encoder for the radio's audio link, a Kotlin port of HTCommander's fixed-point encoder
 * (src/native/radio_audio_codec.cpp, Apache-2.0, Ylian Saint-Hilaire) for the one format the radio uses:
 * 32 kHz, mono, 16 blocks, 8 subbands, loudness allocation, bitpool 18 -> 44-byte frames (9C 71 12 <crc> ...).
 * 128 PCM samples in, one frame out. The tables below are copied from radio_audio_codec_tables.h.
 */
class SbcEncoder {
    private var index = 0
    private val x = Array(2) { Array(8) { IntArray(5) } }
    private val y = LongArray(4)

    /** Encodes samples [off, off+128). */
    fun encodeFrame(pcm: ShortArray, off: Int = 0): ByteArray {
        val samples = IntArray(128)
        val tmp = IntArray(8)
        for (block in 0 until 16) {
            analyze8(pcm, off + block * 8, tmp)
            for (i in 0 until 8) samples[block * 8 + i] = tmp[i]
        }
        val scf = IntArray(8)
        for (sb in 0 until 8) {
            var maximum = 0
            for (block in 0 until 16) { val v = samples[block * 8 + sb]; maximum = maximum or (if (v < 0) v.inv() else v) }
            var factor = 0; var v = maximum
            while (v > 1) { factor++; v = v shr 1 }
            scf[sb] = factor
        }
        val bits = allocate(scf)
        val out = ByteArray(FRAME_SIZE)
        out[0] = 0x9C.toByte(); out[1] = 0x71; out[2] = BITPOOL.toByte()
        val w = Writer(out)
        for (sb in 0 until 8) w.put(scf[sb].toLong(), 4)
        for (block in 0 until 16) for (sb in 0 until 8) {
            val n = bits[sb]
            if (n == 0) continue
            val range = (1L shl n) - 1
            val q = (((samples[block * 8 + sb].toLong() * range) shr (scf[sb] + 1)) + range) shr 1
            w.put(q, n)
        }
        w.finish()
        out[3] = crc(out).toByte()
        return out
    }

    private class Writer(val p: ByteArray) {
        var position = 4; var buffer = 0L; var count = 0
        fun put(value: Long, n: Int) {
            buffer = ((buffer shl n) or (value and ((1L shl n) - 1))) and 0xFFFFFFFFL
            count += n
            while (count >= 8) { count -= 8; p[position++] = (buffer shr count).toByte() }
        }
        fun finish() { if (count != 0) p[position] = (buffer shl (8 - count)).toByte() }
    }

    private fun analyze8(pcm: ShortArray, base: Int, output: IntArray) {
        val idx = index / 2; val odd = index and 1
        val inIdx = if (idx != 0) 5 - idx else 0
        val temp = LongArray(8); val yy = LongArray(8)
        for (i in 0 until 8) {
            x[odd][i][inIdx] = pcm[base + ORDER[i]].toInt()
            for (j in 0 until 5) temp[i] += x[odd][i][j].toLong() * WIN8[i * 10 + idx + j]
        }
        yy[0] = temp[0] + y[0]; yy[1] = temp[2] + temp[3]; yy[2] = temp[4] + temp[5]; yy[3] = temp[6] + temp[7]
        yy[4] = y[1]; yy[5] = y[2]; yy[6] = y[3]; yy[7] = temp[1]
        y.fill(0)
        for (j in 0 until 5) {
            y[0] += x[odd][0][j].toLong() * WIN8B[idx + j]
            for (i in 1 until 4)
                y[i] += x[odd][2 * i][j].toLong() * WIN8B[(2 * i) * 10 + idx + j] - x[odd][2 * i + 1][j].toLong() * WIN8B[(2 * i + 1) * 10 + idx + j]
        }
        val y16 = IntArray(8) { sat(rounded(yy[it], 15)) }
        for (i in 0 until 8) {
            var sum = 0
            for (j in 0 until 8) sum += y16[j] * COS8[i * 8 + j]
            output[i] = sat(rounded(sum.toLong(), 13))
        }
        index = if (index < 9) index + 1 else 0
    }

    companion object {
        const val FRAME_SIZE = 44
        const val SAMPLES_PER_FRAME = 128
        const val BITPOOL = 18
        const val FRAMES_PER_PACKET = 6
        private val ORDER = intArrayOf(7, 3, 6, 0, 5, 1, 4, 2)

        private fun sat(v: Long): Int = v.coerceIn(-32768, 32767).toInt()
        private fun rounded(v: Long, n: Int): Long = (v + (1L shl (n - 1))) shr n

        private fun crc(p: ByteArray): Int {
            var c = CRC8[CRC8[0x0F xor (p[1].toInt() and 0xFF)] xor (p[2].toInt() and 0xFF)]
            for (i in 4 until 8) c = CRC8[c xor (p[i].toInt() and 0xFF)]
            return c
        }

        /** Loudness allocation, frequency 32 kHz, 8 subbands, mono. */
        private fun allocate(scf: IntArray): IntArray {
            val offsets = LOUD8_32K
            val needs = IntArray(8); var maxNeed = 0
            for (sb in 0 until 8) {
                var n = scf[sb]
                n = if (n != 0) n - offsets[sb] else -5
                if (n > 0) n /= 2
                needs[sb] = n; if (n > maxNeed) maxNeed = n
            }
            var count = 0; var slice = maxNeed + 1; var bc = 0
            while (bc < BITPOOL) {
                val bs = slice--
                count = bc
                for (sb in 0 until 8) { val n = needs[sb]; bc += (if (n >= bs && n < bs + 15) 1 else 0) + (if (n == bs) 1 else 0) }
            }
            val bits = IntArray(8) { val n = needs[it] - slice; if (n < 2) 0 else minOf(n, 16) }
            var sb = 0
            while (sb < 8 && count < BITPOOL) {
                val b = bits[sb]
                val n = if (b in 1..15) 1 else if (needs[sb] == slice + 1 && BITPOOL > count + 1) 2 else 0
                bits[sb] += n; count += n; sb++
            }
            sb = 0
            while (sb < 8 && count < BITPOOL) { if (bits[sb] < 16) { bits[sb]++; count++ }; sb++ }
            return bits
        }

        /** One radio audio packet: 7E 00, up to 6 frames with 7D/7E escaped (7D, b^20), 7E. */
        fun packet(frames: List<ByteArray>): ByteArray {
            require(frames.size in 1..FRAMES_PER_PACKET)
            val o = java.io.ByteArrayOutputStream()
            o.write(0x7E); o.write(0x00)
            for (f in frames) for (b in f) {
                val v = b.toInt() and 0xFF
                if (v == 0x7D || v == 0x7E) { o.write(0x7D); o.write(v xor 0x20) } else o.write(v)
            }
            o.write(0x7E)
            return o.toByteArray()
        }

        /** Tells the radio to stop transmitting (HTCommander _endAudioFrame). */
        val END_FRAME = byteArrayOf(0x7E, 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x7E)

    private val WIN8 = intArrayOf(
        0, 185, 2228, -2228, -185, 0, 185, 2228, -2228, -185,
        27, 480, 4039, -480, 30, 27, 480, 4039, -480, 30,
        5, 263, 2719, -1743, -115, 5, 263, 2719, -1743, -115,
        58, 502, 4764, 290, 69, 58, 502, 4764, 290, 69,
        11, 343, 3197, -1280, -54, 11, 343, 3197, -1280, -54,
        48, 532, 4612, 96, 65, 48, 532, 4612, 96, 65,
        18, 418, 3644, -856, -6, 18, 418, 3644, -856, -6,
        37, 521, 4367, -161, 53, 37, 521, 4367, -161, 53,
    )
    private val WIN8B = intArrayOf(
        66, 424, 4815, 424, 66, 66, 424, 4815, 424, 66,
        30, -480, 4039, 480, 27, 30, -480, 4039, 480, 27,
        69, 290, 4764, 502, 58, 69, 290, 4764, 502, 58,
        -115, -1743, 2719, 263, 5, -115, -1743, 2719, 263, 5,
        65, 96, 4612, 532, 48, 65, 96, 4612, 532, 48,
        -54, -1280, 3197, 343, 11, -54, -1280, 3197, 343, 11,
        53, -161, 4367, 521, 37, 53, -161, 4367, 521, 37,
        -6, -856, 3644, 418, 18, -6, -856, 3644, 418, 18,
    )
    private val COS8 = intArrayOf(
        5793, 6811, 7568, 8035, 4551, 3135, 1598, 8192,
        -5793, -1598, 3135, 6811, -8035, -7568, -4551, 8192,
        -5793, -8035, -3135, 4551, 1598, 7568, 6811, 8192,
        5793, -4551, -7568, 1598, 6811, -3135, -8035, 8192,
        5793, 4551, -7568, -1598, -6811, -3135, 8035, 8192,
        -5793, 8035, -3135, -4551, -1598, 7568, -6811, 8192,
        -5793, 1598, 3135, -6811, 8035, -7568, 4551, 8192,
        5793, -6811, 7568, -8035, -4551, 3135, -1598, 8192,
    )
    private val CRC8 = intArrayOf(
        0, 29, 58, 39, 116, 105, 78, 83, 232, 245, 210, 207, 156, 129, 166, 187,
        205, 208, 247, 234, 185, 164, 131, 158, 37, 56, 31, 2, 81, 76, 107, 118,
        135, 154, 189, 160, 243, 238, 201, 212, 111, 114, 85, 72, 27, 6, 33, 60,
        74, 87, 112, 109, 62, 35, 4, 25, 162, 191, 152, 133, 214, 203, 236, 241,
        19, 14, 41, 52, 103, 122, 93, 64, 251, 230, 193, 220, 143, 146, 181, 168,
        222, 195, 228, 249, 170, 183, 144, 141, 54, 43, 12, 17, 66, 95, 120, 101,
        148, 137, 174, 179, 224, 253, 218, 199, 124, 97, 70, 91, 8, 21, 50, 47,
        89, 68, 99, 126, 45, 48, 23, 10, 177, 172, 139, 150, 197, 216, 255, 226,
        38, 59, 28, 1, 82, 79, 104, 117, 206, 211, 244, 233, 186, 167, 128, 157,
        235, 246, 209, 204, 159, 130, 165, 184, 3, 30, 57, 36, 119, 106, 77, 80,
        161, 188, 155, 134, 213, 200, 239, 242, 73, 84, 115, 110, 61, 32, 7, 26,
        108, 113, 86, 75, 24, 5, 34, 63, 132, 153, 190, 163, 240, 237, 202, 215,
        53, 40, 15, 18, 65, 92, 123, 102, 221, 192, 231, 250, 169, 180, 147, 142,
        248, 229, 194, 223, 140, 145, 182, 171, 16, 13, 42, 55, 100, 121, 94, 67,
        178, 175, 136, 149, 198, 219, 252, 225, 90, 71, 96, 125, 46, 51, 20, 9,
        127, 98, 69, 88, 11, 22, 49, 44, 151, 138, 173, 176, 227, 254, 217, 196,
    )
    private val LOUD8_32K = intArrayOf(-3, 0, 0, 0, 0, 0, 1, 2)
    }
}
