package com.noharbor.uvprobe

/**
 * Benshi "HT" control protocol, safe subset: reads, notifications, and (controls switch only) WRITE_SETTINGS / SET_REGION.
 * Sources: benlink (khusmann) protocol/command/message.py, HTCommander radio.dart /
 * gaia_protocol.dart, HTCommander "Every Command a Benshi Radio Understands" reference.
 * Command = [group16 BE, cmd16 BE, payload...]; group 2 = basic. Reply = cmd | 0x8000,
 * then a status byte, then the body. Over Bluetooth Classic it is wrapped in a GAIA frame
 * FF 01 <flags> <payloadLen> <command>.
 */
object Proto {
    const val GROUP_BASIC = 2
    const val REPLY_BIT = 0x8000

    /** Opcode names (benlink BasicCommand enum, 0..77). */
    val NAMES: Map<Int, String> = listOf(
        "UNKNOWN", "GET_DEV_ID", "SET_REG_TIMES", "GET_REG_TIMES", "GET_DEV_INFO", "READ_STATUS",
        "REGISTER_NOTIFICATION", "CANCEL_NOTIFICATION", "GET_NOTIFICATION", "EVENT_NOTIFICATION",
        "READ_SETTINGS", "WRITE_SETTINGS", "STORE_SETTINGS", "READ_RF_CH", "WRITE_RF_CH", "GET_IN_SCAN",
        "SET_IN_SCAN", "SET_REMOTE_DEVICE_ADDR", "GET_TRUSTED_DEVICE", "DEL_TRUSTED_DEVICE", "GET_HT_STATUS",
        "SET_HT_ON_OFF", "GET_VOLUME", "SET_VOLUME", "RADIO_GET_STATUS", "RADIO_SET_MODE", "RADIO_SEEK_UP",
        "RADIO_SEEK_DOWN", "RADIO_SET_FREQ", "READ_ADVANCED_SETTINGS", "WRITE_ADVANCED_SETTINGS", "HT_SEND_DATA",
        "SET_POSITION", "READ_BSS_SETTINGS", "WRITE_BSS_SETTINGS", "FREQ_MODE_SET_PAR", "FREQ_MODE_GET_STATUS",
        "READ_RDA1846S_AGC", "WRITE_RDA1846S_AGC", "READ_FREQ_RANGE", "WRITE_DE_EMPH_COEFFS", "STOP_RINGING",
        "SET_TX_TIME_LIMIT", "SET_IS_DIGITAL_SIGNAL", "SET_HL", "SET_DID", "SET_IBA", "GET_IBA",
        "SET_TRUSTED_DEVICE_NAME", "SET_VOC", "GET_VOC", "SET_PHONE_STATUS", "READ_RF_STATUS", "PLAY_TONE",
        "GET_DID", "GET_PF", "SET_PF", "RX_DATA", "WRITE_REGION_CH", "WRITE_REGION_NAME", "SET_REGION",
        "SET_PP_ID", "GET_PP_ID", "READ_ADVANCED_SETTINGS2", "WRITE_ADVANCED_SETTINGS2", "UNLOCK",
        "DO_PROG_FUNC", "SET_MSG", "GET_MSG", "BLE_CONN_PARAM", "SET_TIME", "SET_APRS_PATH", "GET_APRS_PATH",
        "READ_REGION_NAME", "SET_DEV_ID", "GET_PF_ACTIONS", "GET_POSITION", "SET_SATELLITE_INFO",
    ).withIndex().associate { it.index to it.value }

    fun name(op: Int) = NAMES[op] ?: "OP_$op"

    const val GET_DEV_INFO = 4
    const val READ_STATUS = 5
    const val EVENT_NOTIFICATION = 9
    const val READ_SETTINGS = 10
    const val READ_RF_CH = 13
    const val GET_HT_STATUS = 20
    const val GET_VOLUME = 22
    const val READ_BSS_SETTINGS = 33
    const val READ_FREQ_RANGE = 39
    const val RX_DATA = 57
    const val GET_APRS_PATH = 72
    const val READ_REGION_NAME = 73
    const val GET_POSITION = 76

    /** The ONLY opcodes this app will ever put on the wire. All are reads. */
    val ALLOWED: Set<Int> = setOf(
        GET_DEV_INFO, READ_STATUS, READ_SETTINGS, READ_RF_CH, GET_HT_STATUS, GET_VOLUME,
        READ_BSS_SETTINGS, READ_FREQ_RANGE, GET_APRS_PATH, READ_REGION_NAME, GET_POSITION,
    )

    /**
     * Hard blocklist: every write / set / store / PTT / TX / button-press / unlock / firmware-ish
     * opcode. Checked in addition to [ALLOWED]; a test asserts the two sets never overlap.
     */
    val BLOCKED: Set<Int> = setOf(
        2,  // SET_REG_TIMES
        12, // STORE_SETTINGS
        // 14 WRITE_RF_CH: allowed only via prepareChannelWrite (v0.2.3 gated test, one spare slot, exact payload)
        16, // SET_IN_SCAN
        17, // SET_REMOTE_DEVICE_ADDR
        19, // DEL_TRUSTED_DEVICE
        21, // SET_HT_ON_OFF
        23, // SET_VOLUME
        25, 26, 27, 28, // FM radio mode / seek / set freq
        30, // WRITE_ADVANCED_SETTINGS
        31, // HT_SEND_DATA (transmits)
        32, // SET_POSITION
        // 34 WRITE_BSS_SETTINGS: allowed only via prepareBssDigitalOff (single bit)
        35, // FREQ_MODE_SET_PAR (retunes)
        38, // WRITE_RDA1846S_AGC
        40, // WRITE_DE_EMPH_COEFFS
        41, // STOP_RINGING
        42, 43, 44, 45, 46, // SET_TX_TIME_LIMIT, SET_IS_DIGITAL_SIGNAL, SET_HL, SET_DID, SET_IBA
        48, 49, // SET_TRUSTED_DEVICE_NAME, SET_VOC
        51, // SET_PHONE_STATUS
        53, // PLAY_TONE
        56, // SET_PF
        58, 59, // WRITE_REGION_CH, WRITE_REGION_NAME
        61, // SET_PP_ID
        64, // WRITE_ADVANCED_SETTINGS2
        65, // UNLOCK
        66, // DO_PROG_FUNC (can press PTT, alarm, etc.)
        67, // SET_MSG
        69, // BLE_CONN_PARAM
        70, // SET_TIME
        71, // SET_APRS_PATH
        74, // SET_DEV_ID
        77, // SET_SATELLITE_INFO
    )

    const val WRITE_RF_CH = 14
    const val REGISTER_NOTIFICATION = 6
    const val CANCEL_NOTIFICATION = 7
    const val WRITE_SETTINGS = 11
    const val WRITE_BSS_SETTINGS = 34
    const val SET_REGION = 60

    /** Live watch: subscribe/unsubscribe to radio events. Never transmits. */
    val WATCH: Set<Int> = setOf(REGISTER_NOTIFICATION, CANCEL_NOTIFICATION)
    /** Event types live watch may subscribe to. 13 (positionChange) is left out: it turns the radio's GPS on. */
    val WATCH_TYPES: Set<Int> = setOf(1, 5, 6, 14)
    /** v0.2.0 controls. Only usable when the user turned "Enable controls" on. */
    val CONTROL: Set<Int> = setOf(WRITE_SETTINGS, SET_REGION)
    /**
     * The only BSS write this app may ever send: clear Digital Mode (BSS body byte 1 bit 0x10,
     * benlink should_share_location). Proven by the tester's 20:15 v0.2.1 finder (OFF vs ON, that single bit).
     * Every other BSS field stays blocked. Payload must be pre-registered with [prepareBssDigitalOff].
     */
    val BSS_OFF: Set<Int> = setOf(WRITE_BSS_SETTINGS)
    /** v0.2.3: the single gated channel-memory write (see [prepareChannelWrite]). */
    val CHANNEL_WRITE: Set<Int> = setOf(WRITE_RF_CH)
    /** HTCommander RadioChannelInfo.toByteArray(): 25 bytes, id at 0, name at 15..24. */
    const val CHANNEL_BODY_LEN = 25
    const val CHANNEL_NAME_AT = 15
    const val CHANNEL_FLAGS_AT = 13   // reply byte 18: bit 0x01 = txDisable
    const val CHANNEL_TX_DISABLE = 0x01
    /** Settings body lengths seen so far (benlink 22 B; fw 0.9.6 26 B). A write needs one of these. */
    val SETTINGS_BODY_LENGTHS = setOf(22, 26)
    /** BSS body lengths: benlink 46 / 50 / 52. the tester's 0.9.6 radio sent 50 B. */
    val BSS_BODY_LENGTHS = setOf(46, 50, 52)
    /** Digital Mode / should_share_location: BSS body byte 1, mask 0x10. ON when set. */
    const val DIGITAL_MODE_BYTE = 1
    const val DIGITAL_MODE_MASK = 0x10

    @Volatile private var allowedBssDigitalOff: ByteArray? = null

    fun digitalModeOn(bss: ByteArray?) =
        bss != null && bss.size > DIGITAL_MODE_BYTE && (bss[DIGITAL_MODE_BYTE].toInt() and DIGITAL_MODE_MASK) != 0

    /**
     * Copy [current], clear only Digital Mode (byte 1 bit 0x10), and register that exact payload as the
     * one WRITE_BSS_SETTINGS frame [checkOp] will accept. Throws if the length is unknown or other bits would change.
     */
    fun prepareBssDigitalOff(current: ByteArray): ByteArray {
        if (current.size !in BSS_BODY_LENGTHS) throw BlockedCommand("BSS length ${current.size} not in known $BSS_BODY_LENGTHS")
        if (current.size <= DIGITAL_MODE_BYTE) throw BlockedCommand("BSS too short to hold the Digital Mode bit")
        val new = current.copyOf()
        new[DIGITAL_MODE_BYTE] = (new[DIGITAL_MODE_BYTE].toInt() and DIGITAL_MODE_MASK.inv() and 0xFF).toByte()
        for (i in current.indices) {
            val diff = (current[i].toInt() xor new[i].toInt()) and 0xFF
            val allowed = if (i == DIGITAL_MODE_BYTE) DIGITAL_MODE_MASK else 0
            if (diff and allowed.inv() != 0) throw BlockedCommand("BSS byte $i bits 0x%02X are not the Digital Mode bit".format(diff and allowed.inv()))
        }
        allowedBssDigitalOff = new
        return new
    }

    fun clearAllowedBssWrite() { allowedBssDigitalOff = null }

    @Volatile private var allowedChannelWrite: ByteArray? = null

    /**
     * v0.2.3 gated channel-memory write test. Registers the ONE payload [checkOp] will accept for WRITE_RF_CH.
     * Refuses unless: 25-byte record, id byte == [slot], [slot] is below [channelCount], not a VFO/NOAA slot (>= 250),
     * not one of [inUseSlots] (channel A/B now), and slot is in [spareSlots] (read empty just before).
     * A record that has a frequency must have txDisable set, so the test channel can never transmit; an all-empty record
     * (used to put the original empty slot back) has rx and tx frequency 0.
     */
    fun prepareChannelWrite(slot: Int, payload: ByteArray, spareSlots: Set<Int>, channelCount: Int, inUseSlots: Set<Int>): ByteArray {
        if (payload.size != CHANNEL_BODY_LEN) throw BlockedCommand("channel record is ${payload.size} B, only $CHANNEL_BODY_LEN B is written")
        if (payload.u8(0) != slot) throw BlockedCommand("record id ${payload.u8(0)} != slot $slot")
        if (slot !in 0 until channelCount || slot >= 250) throw BlockedCommand("slot $slot is outside 0..${minOf(channelCount, 250) - 1}")
        if (slot in inUseSlots) throw BlockedCommand("slot $slot is channel A or B right now")
        if (slot !in spareSlots) throw BlockedCommand("slot $slot was not confirmed empty")
        val tx = payload.u32(1) and 0x3FFFFFFF; val rx = payload.u32(5) and 0x3FFFFFFF
        if ((tx != 0L || rx != 0L) && (payload.u8(CHANNEL_FLAGS_AT) and CHANNEL_TX_DISABLE) == 0)
            throw BlockedCommand("a test channel with a frequency must have TX disabled")
        allowedChannelWrite = payload.copyOf()
        return payload.copyOf()
    }

    fun clearAllowedChannelWrite() { allowedChannelWrite = null }

    class BlockedCommand(msg: String) : SecurityException(msg)

    private fun checkOp(group: Int, op: Int, payload: ByteArray, controls: Boolean) {
        if (group != GROUP_BASIC) throw BlockedCommand("group $group is not allowed")
        if (op and REPLY_BIT != 0) throw BlockedCommand("reply bit set")
        if (op in BLOCKED) throw BlockedCommand("${name(op)} ($op) is on the hard blocklist")
        when (op) {
            in ALLOWED -> {}
            in WATCH -> if (payload.isEmpty() || payload.any { (it.toInt() and 0xFF) !in WATCH_TYPES })
                throw BlockedCommand("${name(op)} payload must list only event types $WATCH_TYPES")
            in CONTROL -> {
                if (!controls) throw BlockedCommand("${name(op)} needs 'Enable controls' ON")
                if (op == SET_REGION && payload.size != 1) throw BlockedCommand("SET_REGION payload must be 1 byte")
                if (op == WRITE_SETTINGS && payload.size !in SETTINGS_BODY_LENGTHS) throw BlockedCommand("WRITE_SETTINGS length ${payload.size} not in $SETTINGS_BODY_LENGTHS")
            }
            in CHANNEL_WRITE -> {
                if (!controls) throw BlockedCommand("WRITE_RF_CH needs the channel-write test path (controls flag)")
                val allowed = allowedChannelWrite
                if (allowed == null || !payload.contentEquals(allowed))
                    throw BlockedCommand("WRITE_RF_CH is only allowed for the one prepared spare-slot test record; this payload was refused")
            }
            in BSS_OFF -> {
                // Allowed with controls=true even when the UI switch is off (auto-off on connect / the Digital mode off button).
                if (!controls) throw BlockedCommand("WRITE_BSS_SETTINGS needs the Digital-mode-off path (controls flag)")
                if (payload.size !in BSS_BODY_LENGTHS) throw BlockedCommand("WRITE_BSS_SETTINGS length ${payload.size} not in $BSS_BODY_LENGTHS")
                val allowed = allowedBssDigitalOff
                // Do not consume here: Proto.build then Proto.gaia both call checkOp. Cleared after a successful send, or by the next prepare.
                if (allowed == null || !payload.contentEquals(allowed))
                    throw BlockedCommand("WRITE_BSS_SETTINGS is only allowed to clear Digital Mode (BSS byte 1 bit 0x10); this payload was refused")
            }
            else -> throw BlockedCommand("${name(op)} ($op) is not on the allowlist")
        }
    }

    /** Builds a command. Reads always; watch subscribe with safe event types; WRITE_SETTINGS / SET_REGION only with [controls]. */
    fun build(op: Int, payload: ByteArray = ByteArray(0), group: Int = GROUP_BASIC, controls: Boolean = false): ByteArray {
        checkOp(group, op, payload, controls)
        return byteArrayOf((group shr 8).toByte(), group.toByte(), (op shr 8).toByte(), op.toByte()) + payload
    }

    /** GAIA frame for Bluetooth Classic: FF 01 00 LEN cmd (no checksum, like HTCommander). Re-checks the opcode. */
    fun gaia(cmd: ByteArray, controls: Boolean = false): ByteArray {
        require(cmd.size >= 4 && cmd.size - 4 <= 255)
        val op = ((cmd[2].toInt() and 0xFF) shl 8) or (cmd[3].toInt() and 0xFF)
        val group = ((cmd[0].toInt() and 0xFF) shl 8) or (cmd[1].toInt() and 0xFF)
        try { checkOp(group, op, cmd.copyOfRange(4, cmd.size), controls) } catch (e: BlockedCommand) { throw BlockedCommand("frame guard: ${e.message}") }
        return byteArrayOf(0xFF.toByte(), 0x01, 0x00, (cmd.size - 4).toByte()) + cmd
    }

    val STATUS_NAMES = listOf("SUCCESS", "NOT_SUPPORTED", "NOT_AUTHENTICATED", "INSUFFICIENT_RESOURCES",
        "AUTHENTICATING", "INVALID_PARAMETER", "INCORRECT_STATE", "IN_PROGRESS")
    fun statusName(s: Int) = STATUS_NAMES.getOrNull(s) ?: "STATUS_$s"

    val NOTIFICATION_NAMES = mapOf(1 to "htStatusChanged", 2 to "dataRxd", 3 to "newInquiryData",
        4 to "restoreFactorySettings", 5 to "htChChanged", 6 to "htSettingsChanged", 7 to "ringingStopped",
        8 to "radioStatusChanged", 9 to "userAction", 10 to "systemEvent", 11 to "bssSettingsChanged",
        12 to "dataTxd", 13 to "positionChange", 14 to "freqModeStatusChanged",
        // Type 15 is not in benlink (EventType ends at 13) or HTCommander (RadioNotification ends at 14).
        // Seen on fw 0.9.6 as a 1-byte payload 00; meaning unknown. Logged with a raw dump, not subscribed to.
        15 to "unknownType15")
}

/** One parsed chunk of the incoming byte stream. */
sealed class RxItem {
    /** [cmd] = group16 + op16 + body (GAIA header stripped). */
    data class Gaia(val raw: ByteArray, val cmd: ByteArray, val checksumFlag: Boolean) : RxItem() {
        val group get() = ((cmd[0].toInt() and 0xFF) shl 8) or (cmd[1].toInt() and 0xFF)
        val opRaw get() = ((cmd[2].toInt() and 0xFF) shl 8) or (cmd[3].toInt() and 0xFF)
        val isReply get() = opRaw and Proto.REPLY_BIT != 0
        val op get() = opRaw and 0x7FFF
    }
    data class Kiss(val raw: ByteArray) : RxItem()
    data class Junk(val raw: ByteArray) : RxItem()
}

/**
 * Splits the SPP byte stream. With KISS TNC on, benlink issue #11 reports GAIA frames (FF 01 ...)
 * and KISS frames (C0 ... C0) interleaved on the same RFCOMM link, so both are handled.
 */
class StreamSplitter {
    private var buf = ByteArray(0)

    fun feed(data: ByteArray, n: Int = data.size): List<RxItem> {
        buf += data.copyOf(n)
        val out = mutableListOf<RxItem>()
        val junk = java.io.ByteArrayOutputStream()
        fun flushJunk() { if (junk.size() > 0) { out += RxItem.Junk(junk.toByteArray()); junk.reset() } }
        var i = 0
        loop@ while (i < buf.size) {
            val b = buf[i].toInt() and 0xFF
            when {
                b == 0xFF -> {
                    if (buf.size - i < 2) break@loop
                    if ((buf[i + 1].toInt() and 0xFF) != 0x01) { junk.write(b); i++; continue@loop }
                    if (buf.size - i < 8) break@loop
                    val payloadLen = buf[i + 3].toInt() and 0xFF
                    val ck = (buf[i + 2].toInt() and 1) == 1
                    val total = payloadLen + 8 + (if (ck) 1 else 0)
                    if (buf.size - i < total) break@loop
                    flushJunk()
                    val raw = buf.copyOfRange(i, i + total)
                    out += RxItem.Gaia(raw, buf.copyOfRange(i + 4, i + 8 + payloadLen), ck)
                    i += total
                }
                b == 0xC0 -> {
                    var j = i
                    while (j < buf.size && (buf[j].toInt() and 0xFF) == 0xC0) j++
                    if (j >= buf.size) { if (j - i > 1) i = j - 1; break@loop } // only FENDs so far
                    // v0.2.1: a GAIA frame right after FEND(s) is never swallowed into a KISS frame (a stray or
                    // trailing FEND must not delay or merge a control reply). KISS command byte 0xFF is not used.
                    if ((buf[j].toInt() and 0xFF) == 0xFF && (j + 1 >= buf.size || (buf[j + 1].toInt() and 0xFF) == 0x01)) {
                        if (j + 1 >= buf.size) { i = j; break@loop }
                        i = j; continue@loop
                    }
                    var end = j
                    while (end < buf.size && (buf[end].toInt() and 0xFF) != 0xC0) end++
                    if (end >= buf.size) {
                        if (buf.size - i > 4096) { junk.write(b); i++; continue@loop } // runaway, resync
                        break@loop
                    }
                    flushJunk()
                    out += RxItem.Kiss(buf.copyOfRange(i, end + 1))
                    i = end + 1
                }
                else -> { junk.write(b); i++ }
            }
        }
        flushJunk()
        buf = buf.copyOfRange(i, buf.size)
        return out
    }

    /** Bytes of an incomplete frame held back (a lone trailing FEND does not count). */
    fun pending() = if (buf.all { (it.toInt() and 0xFF) == 0xC0 }) 0 else buf.size
    fun peek(n: Int) = buf.copyOf(minOf(n, buf.size))
    /** Drops and returns the held-back bytes (used after a final timeout so a stuck half-frame cannot block later frames). */
    fun drain(): ByteArray { val d = buf; buf = ByteArray(0); return d }
}

/**
 * The UV-PRO exposes two RFCOMM services: the control/SPP link (GAIA frames FF 01 ..) and the vendor "BS AOC"
 * audio link (HTCommander: UUID 39144315-32FA-40DB-85ED-FBFEBA2D86E6) that streams 32 kHz mono SBC audio framed
 * with 0x7E ('7E 00 9C 71 12 ...': 9C = SBC syncword, 71 = 32 kHz/16 blocks/mono). the tester's v0.2.0 run (19:17 EST)
 * landed on the audio link through a fixed-channel fallback (channel 2) and every command timed out.
 */
object Sbc {
    fun looksLikeAudio(b: ByteArray, n: Int = b.size): Boolean {
        var hits = 0
        for (i in 0 until n - 2) {
            val x = b[i].toInt() and 0xFF
            if (x == 0x9C && (b[i + 1].toInt() and 0xFF) == 0x71 && (b[i + 2].toInt() and 0xFF) in 0x10..0x1F) hits++
            if (x == 0x7E && (b[i + 1].toInt() and 0xFF) == 0x00 && (b[i + 2].toInt() and 0xFF) == 0x9C) hits++
        }
        return hits >= 1
    }
}

fun ByteArray.hex(): String = joinToString(" ") { "%02X".format(it) }
fun ByteArray.u8(i: Int) = this[i].toInt() and 0xFF
fun ByteArray.u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
fun ByteArray.u32(i: Int) = (u8(i).toLong() shl 24) or (u8(i + 1).toLong() shl 16) or (u8(i + 2).toLong() shl 8) or u8(i + 3).toLong()
