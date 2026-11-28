package com.noharbor.uvprobe

/**
 * Names for the bits of the settings block (READ_SETTINGS body, after the status byte) and the
 * BSS block, from benlink `protocol/command/settings.py` and `bss_settings.py` (bitfields are MSB first).
 * Cross-checked with HTCommander `radio_models.dart` (e.g. disDigitalMute = body byte 11 mask 0x20,
 * kiss_en = byte 8 mask 0x02, screenTimeout = byte 8 top 5 bits). Bytes past the benlink layout
 * (settings body bytes 22..25 on firmware 0.9.6, BSS bytes 50+) are "unmapped".
 * Nothing in either source names the radio-menu "Digital Mode: Enable" flag, which is why the
 * probe can LEARN it by diffing two captures (see [LearnedBit]).
 */
object SettingsMap {
    class F(val name: String, val segs: List<Pair<Int, Int>>) {
        fun value(b: ByteArray): Long {
            var v = 0L
            for ((i, m) in segs) {
                if (i >= b.size) return -1
                val sh = Integer.numberOfTrailingZeros(m)
                val width = Integer.bitCount(m)
                v = (v shl width) or (((b[i].toInt() and 0xFF) and m) shr sh).toLong()
            }
            return v
        }
        fun touches(i: Int, bits: Int) = segs.any { it.first == i && (it.second and bits) != 0 }
    }

    val SETTINGS: List<F> = listOf(
        F("channel_a_lower", listOf(0 to 0xF0)),
        F("channel_b_lower", listOf(0 to 0x0F)),
        F("scan", listOf(1 to 0x80)),
        F("aghfp_call_mode", listOf(1 to 0x40)),
        F("double_channel", listOf(1 to 0x30)),
        F("squelch_level", listOf(1 to 0x0F)),
        F("tail_elim", listOf(2 to 0x80)),
        F("auto_relay_en", listOf(2 to 0x40)),
        F("auto_power_on", listOf(2 to 0x20)),
        F("keep_aghfp_link", listOf(2 to 0x10)),
        F("mic_gain", listOf(2 to 0x0E)),
        F("tx_hold_time", listOf(2 to 0x01, 3 to 0xE0)),
        F("tx_time_limit", listOf(3 to 0x1F)),
        F("local_speaker", listOf(4 to 0xC0)),
        F("bt_mic_gain", listOf(4 to 0x38)),
        F("adaptive_response", listOf(4 to 0x04)),
        F("dis_tone", listOf(4 to 0x02)),
        F("power_saving_mode", listOf(4 to 0x01)),
        F("auto_power_off", listOf(5 to 0xE0)),
        F("auto_share_loc_ch", listOf(5 to 0x1F)),
        F("hm_speaker", listOf(6 to 0xC0)),
        F("positioning_system", listOf(6 to 0x3C)),
        F("time_offset", listOf(6 to 0x03, 7 to 0xF0)),
        F("use_freq_range_2", listOf(7 to 0x08)),
        F("ptt_lock", listOf(7 to 0x04)),
        F("leading_sync_bit_en", listOf(7 to 0x02)),
        F("pairing_at_power_on", listOf(7 to 0x01)),
        F("screen_timeout", listOf(8 to 0xF8)),
        F("kiss_upload_tx_msg", listOf(8 to 0x04)),
        F("kiss_en", listOf(8 to 0x02)),
        F("imperial_unit", listOf(8 to 0x01)),
        F("channel_a_upper", listOf(9 to 0xF0)),
        F("channel_b_upper", listOf(9 to 0x0F)),
        F("wx_mode", listOf(10 to 0xC0)),
        F("noaa_ch", listOf(10 to 0x3C)),
        F("vfol_tx_power_x", listOf(10 to 0x03)),
        F("vfo2_tx_power_x", listOf(11 to 0xC0)),
        F("dis_digital_mute", listOf(11 to 0x20)),
        F("signaling_ecc_en", listOf(11 to 0x10)),
        F("ch_data_lock", listOf(11 to 0x08)),
        F("auto_share_loc_ch_upper", listOf(11 to 0x07)),
        F("kiss_tx_delay", listOf(12 to 0xFF)),
        F("kiss_tx_tail", listOf(13 to 0xFF)),
        F("vox_en", listOf(14 to 0x80)),
        F("vox_level", listOf(14 to 0x70)),
        F("dis_bt_mic", listOf(14 to 0x08)),
        F("vox_delay", listOf(14 to 0x07)),
        F("ns_en", listOf(15 to 0x80)),
        F("alarm_volume", listOf(15 to 0x78)),
        F("use_custom_location", listOf(15 to 0x04)),
        F("gpwpl_upload_en", listOf(15 to 0x02)),
        F("vfo1_mod_freq_x", listOf(15 to 0x01)),
        F("custom_location_lat", listOf(16 to 0xFF, 17 to 0xFF, 18 to 0xFF)),
        F("custom_location_lon", listOf(19 to 0xFF, 20 to 0xFF, 21 to 0xFF)),
    )

    val BSS: List<F> = listOf(
        F("max_fwd_times", listOf(0 to 0xF0)),
        F("time_to_live", listOf(0 to 0x0F)),
        F("ptt_release_send_location", listOf(1 to 0x80)),
        F("ptt_release_send_id_info", listOf(1 to 0x40)),
        F("ptt_release_send_bss_user_id", listOf(1 to 0x20)),
        F("should_share_location", listOf(1 to 0x10)),
        F("send_pwr_voltage", listOf(1 to 0x08)),
        F("packet_format", listOf(1 to 0x04)),
        F("allow_position_check", listOf(1 to 0x02)),
        F("_unk_bss_0", listOf(1 to 0x01)),
        F("aprs_ssid", listOf(2 to 0xF0)),
        F("smart_beacon_en", listOf(2 to 0x08)),
        F("mic_e_en", listOf(2 to 0x04)),
        F("send_id_by_aprs", listOf(2 to 0x02)),
        F("_unk_bss_1", listOf(2 to 0x01)),
        F("location_share_interval", listOf(3 to 0xFF)),
        F("bss_user_id_lower", listOf(4 to 0xFF, 5 to 0xFF, 6 to 0xFF, 7 to 0xFF)),
        F("ptt_release_id_info", listOf(8 to 0xFF, 9 to 0xFF, 10 to 0xFF, 11 to 0xFF, 12 to 0xFF, 13 to 0xFF, 14 to 0xFF, 15 to 0xFF, 16 to 0xFF, 17 to 0xFF, 18 to 0xFF, 19 to 0xFF)),
        F("beacon_message", listOf(20 to 0xFF, 21 to 0xFF, 22 to 0xFF, 23 to 0xFF, 24 to 0xFF, 25 to 0xFF, 26 to 0xFF, 27 to 0xFF, 28 to 0xFF, 29 to 0xFF, 30 to 0xFF, 31 to 0xFF, 32 to 0xFF, 33 to 0xFF, 34 to 0xFF, 35 to 0xFF, 36 to 0xFF, 37 to 0xFF)),
        F("aprs_symbol", listOf(38 to 0xFF, 39 to 0xFF)),
        F("aprs_callsign", listOf(40 to 0xFF, 41 to 0xFF, 42 to 0xFF, 43 to 0xFF, 44 to 0xFF, 45 to 0xFF)),
        F("bss_user_id_upper", listOf(46 to 0xFF, 47 to 0xFF, 48 to 0xFF, 49 to 0xFF)),
        F("smart_beacon_min_interval", listOf(50 to 0xF0)),
        F("smart_beacon_max_interval", listOf(50 to 0x0F, 51 to 0x80)),
        F("_unk_bss_2", listOf(51 to 0x7F)),
    )

    /** Settings fields each control may change on purpose. */
    val INTENDED_CH_A = setOf("channel_a_lower", "channel_a_upper")
    val INTENDED_CH_B = setOf("channel_b_lower", "channel_b_upper")
    val INTENDED_SCAN = setOf("scan")
    val INTENDED_DUAL = setOf("double_channel")
    /** After SET_REGION the radio may rewrite channel A/B and scan to match the new group. Expected, not a warning. */
    val REGION_EXPECTED = setOf("channel_a_lower", "channel_a_upper", "channel_b_lower", "channel_b_upper", "scan")
    val DIGITAL_OFF_INTENDED = setOf("should_share_location")

    const val SETTINGS_MAPPED_BYTES = 22

    data class Change(val block: String, val name: String, val oldText: String, val newText: String, val unmapped: Boolean) {
        override fun toString() = if (unmapped) "$name $oldText→$newText" else "$name $oldText→$newText"
    }

    private fun hex8(v: Int) = "%02X".format(v and 0xFF)

    /** Field-level differences between two blocks. Fields with long values (text) show hex. */
    fun diff(block: String, fields: List<F>, mappedBytes: Int, old: ByteArray, new: ByteArray): List<Change> {
        val out = mutableListOf<Change>()
        val n = maxOf(old.size, new.size)
        if (old.size != new.size) out += Change(block, "block length", "${old.size} B", "${new.size} B", true)
        val covered = BooleanArray(n * 8)
        for (f in fields) {
            val a = f.value(old); val b = f.value(new)
            f.segs.forEach { (i, m) -> for (bit in 0..7) if (m and (1 shl bit) != 0 && i < n) covered[i * 8 + bit] = true }
            if (a != b) {
                val long = f.segs.sumOf { Integer.bitCount(it.second) } > 16
                out += Change(block, f.name, if (long) "(hex differs)" else "$a", if (long) "(see hex)" else "$b", false)
            }
        }
        for (i in 0 until minOf(old.size, new.size)) {
            val d = (old[i].toInt() xor new[i].toInt()) and 0xFF
            var unmappedBits = 0
            for (bit in 0..7) if (d and (1 shl bit) != 0 && !covered[i * 8 + bit]) unmappedBits = unmappedBits or (1 shl bit)
            if (unmappedBits != 0) {
                val label = if (i >= mappedBytes) "UNMAPPED $block byte $i (new in this firmware)" else "UNMAPPED $block byte $i bits 0x${hex8(unmappedBits)}"
                out += Change(block, label, hex8(old[i].toInt()), hex8(new[i].toInt()), true)
            }
        }
        return out
    }

    fun diffSettings(old: ByteArray, new: ByteArray) = diff("settings", SETTINGS, SETTINGS_MAPPED_BYTES, old, new)
    fun diffBss(old: ByteArray, new: ByteArray) = diff("BSS", BSS, 50, old, new)

    fun field(name: String) = SETTINGS.first { it.name == name }

    /** Names of fields that own the given bit, for a human-readable candidate list. */
    fun nameOf(block: String, byteIdx: Int, mask: Int): String {
        val fs = (if (block == "BSS") BSS else SETTINGS).filter { it.touches(byteIdx, mask) }
        return if (fs.isNotEmpty()) fs.joinToString(" / ") { it.name } else "UNMAPPED $block byte $byteIdx mask 0x${hex8(mask)}"
    }
}

/**
 * The radio-menu "General Settings > Digital Mode > Enable" flag is not named in benlink or HTCommander,
 * so the app learns where it lives: capture the settings+BSS with Digital Mode OFF, again with it ON,
 * and the single bit that differs is stored here (prefs). Reads are only ever done by the finder.
 */
data class LearnedBit(val block: String, val byteIdx: Int, val mask: Int, val onWhenSet: Boolean) {
    fun isOn(settings: ByteArray?, bss: ByteArray?): Boolean? {
        val b = (if (block == "BSS") bss else settings) ?: return null
        if (byteIdx >= b.size) return null
        val set = (b[byteIdx].toInt() and mask) != 0
        return set == onWhenSet
    }
    fun encode() = "$block|$byteIdx|$mask|$onWhenSet"
    fun describe() = "$block byte $byteIdx mask 0x%02X (${SettingsMap.nameOf(block, byteIdx, mask)}), ON when ${if (onWhenSet) "set" else "clear"}".format(mask)
    companion object {
        fun decode(s: String?): LearnedBit? {
            val p = s?.split("|") ?: return null
            if (p.size != 4) return null
            return LearnedBit(p[0], p[1].toIntOrNull() ?: return null, p[2].toIntOrNull() ?: return null, p[3].toBooleanStrictOrNull() ?: return null)
        }

        /** Single-bit candidates between an OFF capture and an ON capture (settings and BSS). */
        fun candidates(offS: ByteArray?, offB: ByteArray?, onS: ByteArray?, onB: ByteArray?): List<LearnedBit> {
            val out = mutableListOf<LearnedBit>()
            fun scan(block: String, a: ByteArray?, b: ByteArray?) {
                if (a == null || b == null || a.size != b.size) return
                for (i in a.indices) for (bit in 0..7) {
                    val m = 1 shl bit
                    val x = a[i].toInt() and m; val y = b[i].toInt() and m
                    if (x != y) out += LearnedBit(block, i, m, y != 0)   // ON capture has the bit set => ON when set
                }
            }
            scan("settings", offS, onS); scan("BSS", offB, onB)
            return out
        }
    }
}
