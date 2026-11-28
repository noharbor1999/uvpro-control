package com.noharbor.uvprobe

/**
 * Settings-block edits for v0.2.0 controls. Body = READ_SETTINGS reply after the status byte
 * (frame offset 5 = body index 0). Layout from HTCommander RadioSettings.toByteArray():
 *   body[0] = (chA & 0x0F) << 4 | (chB & 0x0F)
 *   body[1] = scan 0x80 | aghfp 0x40 | doubleChannel (0x30, 0 off / 1 A / 2 B) | squelch 0x0F
 *   body[9] = (chA & 0xF0) | (chB >> 4)
 * Only those bits may ever change. [checkAllowedDiff] enforces it before every write.
 */
object Controls {
    /** body index -> bits we are allowed to change. */
    val ALLOWED_BITS: Map<Int, Int> = mapOf(0 to 0xFF, 1 to 0xB0, 9 to 0xFF)

    fun channelA(b: ByteArray) = ((b[0].toInt() and 0xF0) shr 4) + (b[9].toInt() and 0xF0)
    fun channelB(b: ByteArray) = (b[0].toInt() and 0x0F) + ((b[9].toInt() and 0x0F) shl 4)
    fun dual(b: ByteArray) = (b[1].toInt() and 0x30) shr 4
    fun scan(b: ByteArray) = (b[1].toInt() and 0x80) != 0

    private fun withChannels(b: ByteArray, a: Int, bb: Int): ByteArray = b.copyOf().also {
        it[0] = (((a and 0x0F) shl 4) or (bb and 0x0F)).toByte()
        it[9] = ((a and 0xF0) or ((bb shr 4) and 0x0F)).toByte()
    }
    fun setChannelA(b: ByteArray, ch: Int) = withChannels(b, ch, channelB(b))
    fun setChannelB(b: ByteArray, ch: Int) = withChannels(b, channelA(b), ch)
    /** on = dual watch with VFO A selected (1) unless already on; off = 0. */
    fun setDual(b: ByteArray, on: Boolean) = b.copyOf().also {
        val cur = dual(b)
        val v = if (!on) 0 else if (cur != 0) cur else 1
        it[1] = ((it[1].toInt() and 0xCF) or (v shl 4)).toByte()
    }
    fun setScan(b: ByteArray, on: Boolean) = b.copyOf().also {
        it[1] = ((it[1].toInt() and 0x7F) or (if (on) 0x80 else 0)).toByte()
    }

    /** v0.2.3 PTT test: select VFO side [side] (1 = A, 2 = B) by changing only the double_channel bits (byte 1, mask 0x30). */
    fun selectVfo(b: ByteArray, side: Int): ByteArray {
        require(side == 1 || side == 2)
        return b.copyOf().also { it[1] = ((it[1].toInt() and 0xCF) or (side shl 4)).toByte() }
    }

    /** null when [cur] equals [base] except for the double_channel bits; otherwise what else differs. */
    fun onlyVfoDiffers(base: ByteArray, cur: ByteArray): String? {
        if (base.size != cur.size) return "length ${base.size} vs ${cur.size}"
        for (i in base.indices) {
            val diff = (base[i].toInt() xor cur[i].toInt()) and 0xFF
            val allowed = if (i == 1) 0x30 else 0
            if (diff and allowed.inv() != 0) return "byte $i bits 0x%02X differ from the armed baseline".format(diff and allowed.inv())
        }
        return null
    }

    /** null = OK; otherwise the reason the write is refused. */
    fun checkAllowedDiff(old: ByteArray, new: ByteArray): String? {
        if (old.size != new.size) return "length changed ${old.size} -> ${new.size}"
        if (old.size !in Proto.SETTINGS_BODY_LENGTHS) return "settings length ${old.size} not in known ${Proto.SETTINGS_BODY_LENGTHS}"
        for (i in old.indices) {
            val diff = (old[i].toInt() xor new[i].toInt()) and 0xFF
            val allowed = ALLOWED_BITS[i] ?: 0
            if (diff and allowed.inv() != 0) return "byte $i bits 0x%02X are not allowed to change".format(diff and allowed.inv())
        }
        return null
    }

    /** Human-readable list of differing bytes. */
    fun diffText(a: ByteArray, b: ByteArray): String {
        if (a.size != b.size) return "length ${a.size} vs ${b.size}"
        val d = a.indices.filter { a[it] != b[it] }
        return if (d.isEmpty()) "identical" else d.joinToString { "byte %d: %02X→%02X".format(it, a[it].toInt() and 0xFF, b[it].toInt() and 0xFF) }
    }

    fun summary(b: ByteArray) = "chA=${channelA(b)} chB=${channelB(b)} dual=${listOf("off", "A", "B", "C")[dual(b)]} scan=${scan(b)}"
}
