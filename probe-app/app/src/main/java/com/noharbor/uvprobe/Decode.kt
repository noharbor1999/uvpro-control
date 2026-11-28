package com.noharbor.uvprobe

import java.nio.charset.Charset

/**
 * Decoders for read replies. Offsets are into the un-framed command (group16, op16, status, body),
 * exactly like HTCommander radio_models.dart (status at 4, body from 5). Every decoder reads only
 * bytes that exist, and reports the length it saw vs. the lengths known from benlink/HTCommander,
 * so a firmware that changed a block (e.g. 0.9.6) shows up as a flag instead of a crash.
 */
data class Decoded(val lines: List<String>, val flags: List<String> = emptyList())

data class DevInfo(val vendorId: Int, val productId: Int, val hwVer: Int, val softVer: Int,
                   val regionCount: Int, val channelCount: Int, val gmrs: Boolean, val supportVfo: Boolean,
                   val supportDmr: Boolean, val supportNoaa: Boolean, val freqRangeCount: Int) {
    /** Two conventions seen in HTCommander: Home Assistant uses major = high byte; firmware dialog uses low nibble. */
    fun firmwareText() = "softVer raw 0x%04X (%d) → %d.%d.%d [HA style] / %d.%d.%d [fw-dialog style], hwVer %d".format(
        softVer, softVer, (softVer shr 8) and 0xFF, (softVer shr 4) and 0xF, softVer and 0xF,
        (softVer shr 8) and 0xF, (softVer shr 4) and 0xF, softVer and 0xF, hwVer)
}

data class Channel(val id: Int, val txMod: Int, val txHz: Long, val rxMod: Int, val rxHz: Long,
                   val txSub: Int, val rxSub: Int, val scan: Boolean, val txMax: Boolean, val talkAround: Boolean,
                   val wide: Boolean, val preDeEmphBypass: Boolean, val sign: Boolean, val txMed: Boolean,
                   val txDisable: Boolean, val fixedFreq: Boolean, val fixedBw: Boolean, val fixedPower: Boolean,
                   val mute: Boolean, val name: String, val rawHex: String, val bodyLen: Int) {
    val configured get() = rxHz > 0
    val power get() = when { txMax -> "High"; txMed -> "Med"; else -> "Low" }
}

object Decode {
    private val MOD = listOf("FM", "AM", "DMR", "MOD3")
    private val GBK: Charset? = runCatching { Charset.forName("GBK") }.getOrNull()

    fun text(b: ByteArray, from: Int, len: Int): String {
        if (from >= b.size) return ""
        val end = minOf(b.size, from + len)
        var stop = from
        while (stop < end && b[stop].toInt() != 0) stop++
        val slice = b.copyOfRange(from, stop)
        return String(slice, GBK ?: Charsets.UTF_8).trim()
    }

    fun subAudio(v: Int): String = when {
        v == 0 -> "none"
        v < 6700 -> "DCS %d".format(v)            // benlink SubAudioMap: <6700 = DCS code
        else -> "CTCSS %.1f Hz".format(v / 100.0)
    }

    private fun sizeFlag(what: String, frameLen: Int, known: List<Int>): List<String> =
        if (frameLen in known) emptyList()
        else listOf("$what: frame length $frameLen not in known sizes $known (firmware may have changed this block; decoded fields may be off)")

    /** Bytes past what any known decoder reads: shown as hex so new firmware fields can be mapped later. */
    private fun extra(c: ByteArray, from: Int): List<String> =
        if (c.size > from) listOf("unknown new fields (frame bytes $from..${c.size - 1}, ${c.size - from} B): ${c.copyOfRange(from, c.size).hex()}") else emptyList()

    private fun bit(b: ByteArray, i: Int, mask: Int) = i < b.size && (b.u8(i) and mask) != 0
    private fun g(b: ByteArray, i: Int) = if (i < b.size) b.u8(i) else 0

    /** [c] is the GET_HT_STATUS command (group+op+status+body). */
    fun currentRegion(c: ByteArray?): Int? = if (c != null && c.size >= 9) ((c.u8(7) and 0x0F) shl 2) + (c.u8(8) shr 6) else null
    fun currentChannel(c: ByteArray?): Int? = if (c != null && c.size >= 9) (((c.u8(8) and 0x3C) shr 2) shl 4) + (c.u8(6) shr 4) else null

    /**
     * Decode an EVENT_NOTIFICATION. Type 15 is not named in benlink (EventType ends at 13) or HTCommander
     * (RadioNotification ends at 14 = freqModeStatusChanged). On fw 0.9.6 the tester's radio sent type 15 with a
     * 1-byte payload 00; meaning unknown. Always dump payload bytes with offsets.
     */
    fun eventNotification(c: ByteArray): Decoded {
        val t = if (c.size > 4) c.u8(4) else -1
        val payload = if (c.size > 5) c.copyOfRange(5, c.size) else ByteArray(0)
        val name = Proto.NOTIFICATION_NAMES[t] ?: "UNKNOWN TYPE"
        val offsets = if (payload.isEmpty()) "no payload bytes after the type"
            else payload.indices.joinToString { "byte $it=0x%02X".format(payload[it].toInt() and 0xFF) }
        val lines = mutableListOf("notification type $t $name, payload ${payload.size} B: ${payload.hex()}", "offsets: $offsets")
        val flags = mutableListOf<String>()
        when (t) {
            15 -> lines += "type 15 is not in benlink (EventType ends at 13 POSITION_CHANGE) or HTCommander (RadioNotification ends at 14 freqModeStatusChanged). Meaning unknown; raw dump only. Not subscribed to by this app (it arrived unsolicited on fw 0.9.6)."
            in Proto.NOTIFICATION_NAMES.keys -> {}
            else -> flags += "UNRECOGNIZED notification type $t"
        }
        return Decoded(lines, flags)
    }


    fun devInfo(c: ByteArray): Pair<DevInfo?, Decoded> {
        if (c.size < 15) return null to Decoded(listOf("too short for DevInfo (${c.size} B)"), listOf("DevInfo short: ${c.size} B, need ≥15"))
        val d = DevInfo(
            vendorId = c.u8(5), productId = c.u16(6), hwVer = c.u8(8), softVer = c.u16(9),
            regionCount = ((c.u8(11) and 0x03) shl 4) + ((c.u8(12) and 0xF0) shr 4),
            channelCount = c.u8(13), gmrs = bit(c, 12, 0x04), supportVfo = bit(c, 12, 0x02),
            supportDmr = bit(c, 12, 0x01), supportNoaa = bit(c, 12, 0x08), freqRangeCount = (c.u8(14) and 0xF0) shr 4)
        val lines = listOf(
            "FIRMWARE: ${d.firmwareText()}",
            "vendorId 0x%02X, productId 0x%04X".format(d.vendorId, d.productId),
            "channels ${d.channelCount}, regions (groups) ${d.regionCount}, freqRanges ${d.freqRangeCount}",
            "gmrs=${d.gmrs} vfo=${d.supportVfo} dmr=${d.supportDmr} noaa=${d.supportNoaa}" +
                " radio(FM)=${bit(c, 11, 0x80)} medPower=${bit(c, 11, 0x40)}" +
                (if (c.size > 15) " noiseReduction=${bit(c, 15, 0x80)} smartBeacon=${bit(c, 15, 0x40)}" else ""),
        )
        return d to Decoded(lines + extra(c, 16), sizeFlag("DevInfo", c.size, listOf(15, 16, 17)))
    }

    fun htStatus(c: ByteArray): Decoded {
        if (c.size < 7) return Decoded(listOf("too short"), listOf("HtStatus short: ${c.size} B"))
        val b5 = c.u8(5); val b6 = c.u8(6)
        val dual = listOf("off", "A", "B", "C")[(b5 and 0x0C) shr 2]
        val lines = mutableListOf(
            "powerOn=${b5 and 0x80 != 0} inTX=${b5 and 0x40 != 0} squelchOpen=${b5 and 0x20 != 0} inRX=${b5 and 0x10 != 0}",
            "dual/selected VFO=$dual scan=${b5 and 0x02 != 0} fmRadio=${b5 and 0x01 != 0}",
            "gpsLocked=${b6 and 0x08 != 0} hfp=${b6 and 0x04 != 0} aoc=${b6 and 0x02 != 0}",
        )
        if (c.size >= 9) {
            val b7 = c.u8(7); val b8 = c.u8(8)
            val ch = (((b8 and 0x3C) shr 2) shl 4) + (b6 shr 4)
            val region = ((b7 and 0x0F) shl 2) + (b8 shr 6)
            lines += "currentChannel=$ch (0-based) currentRegion=$region rssi=${b7 shr 4}/15"
        } else lines += "currentChannel(low 4 bits)=${b6 shr 4} (short status: no region/RSSI)"
        return Decoded(lines + extra(c, 9), sizeFlag("HtStatus", c.size, listOf(7, 9, 11)))
    }

    fun settings(c: ByteArray): Decoded {
        if (c.size < 9) return Decoded(listOf("too short"), listOf("Settings short: ${c.size} B"))
        val chA = ((g(c, 5) and 0xF0) shr 4) + (g(c, 14) and 0xF0)
        val chB = (g(c, 5) and 0x0F) + ((g(c, 14) and 0x0F) shl 4)
        val b6 = g(c, 6)
        val lines = mutableListOf(
            "channelA=$chA channelB=$chB (0-based; ≥252 = VFO/NOAA slots)" + if (c.size < 15) " [upper bits missing]" else "",
            "scan=${b6 and 0x80 != 0} dualWatch/selVFO=${(b6 and 0x30) shr 4} (0 off,1 A,2 B,3 C) squelch=${b6 and 0x0F}",
            "micGain=${(g(c, 7) and 0x0E) shr 1} txTimeLimit=${g(c, 8) and 0x1F} powerSaving=${bit(c, 9, 0x01)}",
        )
        if (c.size > 13) {
            val b13 = g(c, 13)
            lines += "byte13=0x%02X screenTimeout=%d imperial=%b; bits1-2: HTCommander 'vfoX'=%d, benlink kiss_upload_tx_msg=%b kiss_en=%b (sources disagree)".format(
                b13, b13 shr 3, b13 and 1 != 0, (b13 and 0x06) shr 1, b13 and 0x04 != 0, b13 and 0x02 != 0)
        }
        if (c.size > 16) lines += "wxMode=${g(c, 15) shr 6} noaaCh=${(g(c, 15) and 0x3C) shr 2} chDataLock=${bit(c, 16, 0x08)} disDigitalMute=${bit(c, 16, 0x20)}"
        if (c.size > 18) lines += "kissTxDelay/Tail (benlink bytes 17/18, unverified)=%d/%d".format(g(c, 17), g(c, 18))
        return Decoded(lines + extra(c, 27), sizeFlag("Settings", c.size, listOf(27, 31)))
    }

    fun battery(c: ByteArray): Decoded {
        if (c.size < 8) return Decoded(listOf("too short"), listOf("ReadStatus short: ${c.size} B"))
        val type = c.u16(5)
        val v = when (type) {
            1 -> "batteryLevel=${c.u8(7)}"
            // benlink: Scale(1/1000) (millivolts). HTCommander's /100 gave 75.73 V on fw 0.9.6.
            2 -> if (c.size >= 9) "batteryVoltage=%.3f V (raw %d mV)".format(c.u16(7) / 1000.0, c.u16(7)) else "voltage short"
            3 -> "rcBatteryLevel=${c.u8(7)}"
            4 -> "battery=${c.u8(7)} %"
            else -> "unknown power status type $type"
        }
        return Decoded(listOf(v))
    }

    fun channel(c: ByteArray): Pair<Channel?, Decoded> {
        if (c.size < 20) return null to Decoded(listOf("too short"), listOf("Channel short: ${c.size} B"))
        val b18 = g(c, 18); val b19 = g(c, 19)
        val ch = Channel(
            id = c.u8(5), txMod = c.u8(6) shr 6, txHz = c.u32(6) and 0x3FFFFFFF, rxMod = c.u8(10) shr 6,
            rxHz = c.u32(10) and 0x3FFFFFFF, txSub = c.u16(14), rxSub = c.u16(16),
            scan = b18 and 0x80 != 0, txMax = b18 and 0x40 != 0, talkAround = b18 and 0x20 != 0,
            wide = b18 and 0x10 != 0, preDeEmphBypass = b18 and 0x08 != 0, sign = b18 and 0x04 != 0,
            txMed = b18 and 0x02 != 0, txDisable = b18 and 0x01 != 0, fixedFreq = b19 and 0x80 != 0,
            fixedBw = b19 and 0x40 != 0, fixedPower = b19 and 0x20 != 0, mute = b19 and 0x10 != 0,
            name = text(c, 20, 10), rawHex = c.copyOfRange(5, c.size).hex(), bodyLen = c.size - 5)
        val lines = if (!ch.configured) listOf("ch ${ch.id}: (empty) name='${ch.name}'") else listOf(
            "ch %d '%s' RX %.5f %s / TX %.5f %s  %s %s".format(ch.id, ch.name, ch.rxHz / 1e6, MOD[ch.rxMod],
                ch.txHz / 1e6, MOD[ch.txMod], if (ch.wide) "wide" else "narrow", ch.power),
            "   tone TX ${subAudio(ch.txSub)} / RX ${subAudio(ch.rxSub)}; scan=${ch.scan} talkAround=${ch.talkAround} txDisable=${ch.txDisable} mute=${ch.mute}",
        )
        return ch to Decoded(lines + extra(c, 32), sizeFlag("Channel", c.size, listOf(30, 32)))
    }

    /** WRITE_RF_CH reply (the tester's 21:37 v0.2.3 run): 00 02 80 0E <status> <slot>. */
    fun writeChannelReply(c: ByteArray): Decoded {
        if (c.size < 6) return Decoded(listOf("channel write acknowledged (status ${if (c.size > 4) c.u8(4) else -1}, no slot id in the reply)"))
        val flags = if (c.size > 6) listOf("WRITE_RF_CH reply longer than expected: ${c.size} B") else emptyList()
        return Decoded(listOf("channel write acknowledged for slot ${c.u8(5)} (0-based; ${c.u8(5) + 1} on the radio), status ${c.u8(4)} ${Proto.statusName(c.u8(4))}"), flags)
    }

    fun regionName(c: ByteArray): Pair<Pair<Int, String>?, Decoded> {
        if (c.size < 6) return null to Decoded(listOf("too short"), listOf("RegionName short"))
        val idx = c.u8(5); val field = c.size - 6; val n = text(c, 6, field)
        val noNul = (6 until c.size).none { c[it].toInt() == 0 }
        val lines = mutableListOf("region $idx name='$n' (name field $field B in the reply${if (noNul) ", no terminator" else ""})")
        if (field <= 10) lines += "  note: the radio sent only $field name bytes; HTCommander treats region names as a fixed 10-byte field, so longer names are not stored on the radio (BTECH app may keep its own longer label; unverified)"
        return (idx to n) to Decoded(lines, if (field > 10) listOf("region name field is $field B (>10): parser now shows all of it") else emptyList())
    }

    fun bss(c: ByteArray): Decoded {
        if (c.size < 9) return Decoded(listOf("too short"), listOf("BSS short: ${c.size} B"))
        val b6 = g(c, 6)
        val lines = mutableListOf(
            "maxFwdTimes=${g(c, 5) shr 4} ttl=${g(c, 5) and 0x0F} shareLocation=${b6 and 0x10 != 0} pttReleaseSendLocation=${b6 and 0x80 != 0}",
            "packetFormat=${if (b6 and 0x04 != 0) "APRS" else "BSS"} aprsSsid=${g(c, 7) shr 4} smartBeacon=${bit(c, 7, 0x08)} shareInterval=${g(c, 8) * 10} s",
        )
        if (c.size >= 51) lines += "beaconMsg='${text(c, 25, 18)}' symbol='${text(c, 43, 2)}' aprsCall='${text(c, 45, 6)}'"
        return Decoded(lines + extra(c, 51), sizeFlag("BSS", c.size, listOf(51, 55)))
    }

    fun freqRange(c: ByteArray): Decoded {
        val out = mutableListOf<String>()
        var p = 5
        while (p + 3 < c.size) {
            val lowRaw = c.u16(p); val lo = lowRaw and 0x3FFF; val hi = c.u16(p + 2) and 0x3FFF
            if (lo == 0 || hi == 0) break
            if (lo != hi) {
                if (lo > hi) break
                out += "$lo–$hi MHz " + listOf("FM RX", "AM RX", "FM TX/RX", "flag3")[(lowRaw shr 14) and 3]
            }
            p += 4
        }
        return Decoded(if (out.isEmpty()) listOf("no ranges decoded") else out)
    }

    fun position(c: ByteArray): Decoded {
        if (c.size < 11) return Decoded(listOf("no position body (${c.size} B)"))
        fun s24(i: Int): Double { var v = (c.u8(i) shl 16) or (c.u8(i + 1) shl 8) or c.u8(i + 2); if (v and 0x800000 != 0) v -= 0x1000000; return v / 30000.0 }
        // Rounded to ~1 km in the log/report on purpose; the raw hex still has full precision.
        val lines = mutableListOf("lat≈%.2f lon≈%.2f (rounded in log)".format(s24(5), s24(8)))
        if (c.size >= 17) lines += "alt=${c.u16(11)} speed=${c.u16(13)} heading=${c.u16(15)}"
        if (c.size >= 23) lines += "time=${c.u32(17)} accuracy=${c.u16(21)}"
        return Decoded(lines, sizeFlag("Position", c.size, listOf(11, 21, 23)))
    }

    fun aprsPath(c: ByteArray) = Decoded(listOf("path='${text(c, 5, c.size - 5)}'"))
    fun volume(c: ByteArray) = Decoded(listOf(if (c.size > 5) "volume=${c.u8(5)}/15" else "no body"))
}
