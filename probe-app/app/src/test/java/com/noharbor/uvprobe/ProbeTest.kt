package com.noharbor.uvprobe

import org.junit.Assert.*
import org.junit.Test

class ProbeTest {
    private fun bytes(h: String) = h.split(" ").filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

    private fun passes(op: Int, payload: ByteArray, controls: Boolean) =
        try { Proto.gaia(Proto.build(op, payload, controls = controls), controls); true } catch (_: Proto.BlockedCommand) { false }

    @Test fun setsNeverOverlapBlocklist() {
        val ok = Proto.ALLOWED + Proto.WATCH + Proto.CONTROL + Proto.BSS_OFF + Proto.CHANNEL_WRITE
        assertTrue((ok intersect Proto.BLOCKED).isEmpty())
        assertTrue((Proto.ALLOWED intersect Proto.CONTROL).isEmpty())
        assertTrue((Proto.BSS_OFF intersect Proto.CONTROL).isEmpty())
        assertTrue((Proto.BSS_OFF intersect Proto.BLOCKED).isEmpty())
    }

    /** Without controls only reads + notification subscribe pass; with controls only those + WRITE_SETTINGS / SET_REGION. */
    @Test fun onlyAllowlistedOpcodesPass() {
        for (controls in listOf(false, true)) {
            val allowed = Proto.ALLOWED + Proto.WATCH + if (controls) Proto.CONTROL else emptySet()
            for (op in 0..0x7FFF) {
                val payload = when (op) {
                    Proto.REGISTER_NOTIFICATION, Proto.CANCEL_NOTIFICATION -> byteArrayOf(1)
                    Proto.SET_REGION -> byteArrayOf(0)
                    Proto.WRITE_SETTINGS -> ByteArray(26)
                    else -> ByteArray(0)
                }
                assertEquals("op $op controls=$controls", op in allowed, passes(op, payload, controls))
            }
        }
    }

    @Test fun dangerousOpcodesAlwaysRefused() {
        // WRITE_RF_CH (channel memory), HT_SEND_DATA (TX), SET_VOLUME, FREQ_MODE_SET_PAR, PLAY_TONE, DO_PROG_FUNC (PTT), BSS write, unlock-ish
        for (op in listOf(31, 35, 23, 58, 59, 65, 66, 2, 16, 17)) {
            assertTrue("$op", op in Proto.BLOCKED)
            for (c in listOf(false, true)) assertFalse("$op", passes(op, ByteArray(26), c))
        }
        try { Proto.build(Proto.WRITE_SETTINGS, ByteArray(26), group = 10, controls = true); fail() } catch (_: Proto.BlockedCommand) { }
    }

    @Test fun controlPayloadRules() {
        assertFalse(passes(Proto.WRITE_SETTINGS, ByteArray(26), false))        // switch off
        assertTrue(passes(Proto.WRITE_SETTINGS, ByteArray(22), true))
        assertFalse(passes(Proto.WRITE_SETTINGS, ByteArray(25), true))        // unexpected length
        assertFalse(passes(Proto.WRITE_SETTINGS, ByteArray(0), true))
        assertFalse(passes(Proto.SET_REGION, byteArrayOf(0, 1), true))
        assertFalse(passes(Proto.SET_REGION, byteArrayOf(0), false))
        assertFalse(passes(Proto.REGISTER_NOTIFICATION, byteArrayOf(13), false)) // position notifications turn GPS on
        assertFalse(passes(Proto.REGISTER_NOTIFICATION, ByteArray(0), false))
        assertTrue(passes(Proto.REGISTER_NOTIFICATION, byteArrayOf(1, 5, 6, 14), false))
    }

    @Test fun settingsEditorsTouchOnlyTheirBits() {
        val b = ByteArray(26) { (it * 37 + 5).toByte() }
        val a = Controls.setChannelA(b, 200)
        assertEquals(200, Controls.channelA(a)); assertEquals(Controls.channelB(b), Controls.channelB(a))
        assertNull(Controls.checkAllowedDiff(b, a))
        val bb = Controls.setChannelB(b, 17)
        assertEquals(17, Controls.channelB(bb)); assertEquals(Controls.channelA(b), Controls.channelA(bb))
        val sq = b[1].toInt() and 0x0F
        val d = Controls.setDual(Controls.setScan(b, true), false)
        assertTrue(Controls.scan(d)); assertEquals(0, Controls.dual(d)); assertEquals(sq, d[1].toInt() and 0x0F)
        assertEquals(1, Controls.dual(Controls.setDual(ByteArray(26), true)))
        assertNull(Controls.checkAllowedDiff(b, d))
        // squelch change, other byte change, length change are refused
        val squelch = b.copyOf().also { it[1] = (it[1].toInt() xor 0x01).toByte() }
        assertNotNull(Controls.checkAllowedDiff(b, squelch))
        val other = b.copyOf().also { it[13] = (it[13].toInt() xor 0x02).toByte() }
        assertNotNull(Controls.checkAllowedDiff(b, other))
        assertNotNull(Controls.checkAllowedDiff(b, b.copyOf(22)))
        assertNotNull(Controls.checkAllowedDiff(ByteArray(25), ByteArray(25)))
    }

    @Test fun voltageIsMillivolts() {
        val d = Decode.battery(bytes("00 02 80 05 00 00 02 1D 95"))
        assertTrue(d.lines.joinToString(), d.lines.any { it.contains("7.573 V") })
    }

    @Test fun firmware096SizesKnownAndExtrasDumped() {
        val s = Decode.settings(bytes("00 02 80 0A 00") + ByteArray(22) + bytes("AA BB CC DD"))
        assertTrue(s.flags.isEmpty())
        assertTrue(s.lines.any { it.contains("unknown new fields") && it.contains("AA BB CC DD") })
        assertTrue(Decode.htStatus(bytes("00 02 80 14 00") + ByteArray(6)).flags.isEmpty())
        assertTrue(Decode.bss(bytes("00 02 80 21 00") + ByteArray(50)).flags.isEmpty())
    }

    @Test fun kissDescribe() {
        fun call(c: String, ssid: Int, last: Boolean) = (c.padEnd(6).map { (it.code shl 1).toByte() } + ((0x60 or (ssid shl 1)) or if (last) 1 else 0).toByte()).toByteArray()
        val ax = byteArrayOf(0) + call("APRS", 0, false) + call("N0CALL", 7, true) + bytes("03 F0 3E 68 69")
        assertTrue(Kiss.describe(bytes("C0") + ax + bytes("C0")).contains("N0CALL-7>APRS"))
        assertArrayEquals(bytes("C0 DB"), Kiss.unescape(bytes("C0 DB DC DB DD C0")))
    }

    @Test fun firmwareGroupRefused() {
        try { Proto.build(Proto.GET_DEV_INFO, group = 10); fail() } catch (_: Proto.BlockedCommand) { }
    }

    @Test fun gaiaFrameGuardRejectsHandBuiltWrite() {
        val writeSettings = bytes("00 02 00 0B") + ByteArray(26)
        try { Proto.gaia(writeSettings); fail() } catch (_: Proto.BlockedCommand) { }
    }

    @Test fun devInfoFrame() {
        assertEquals("FF 01 00 01 00 02 00 04 03", Proto.gaia(Proto.build(Proto.GET_DEV_INFO, byteArrayOf(3))).hex())
    }

    @Test fun splitterHandlesInterleavedKissAndGaia() {
        val s = StreamSplitter()
        val gaia = bytes("FF 01 00 01 00 02 80 16 00 0A".replace("00 0A", "00 0A")) // GET_VOLUME reply? len says 1 body byte
        // Build a proper reply: header 00 02 80 16, status 00, body 0A -> payloadLen 2
        val vol = bytes("FF 01 00 02 00 02 80 16 00 0A")
        val kiss = bytes("C0 00 41 42 43 C0")
        val items = s.feed(kiss + vol.copyOf(5)) + s.feed(vol.copyOfRange(5, vol.size))
        assertEquals(2, items.size)
        assertTrue(items[0] is RxItem.Kiss)
        val g = items[1] as RxItem.Gaia
        assertTrue(g.isReply); assertEquals(Proto.GET_VOLUME, g.op)
        assertEquals(0, s.pending())
        assertNotNull(gaia)
    }

    @Test fun freqRangeExampleFromHtCommander() {
        val c = bytes("00 02 80 27 00 40 6C 40 88 80 88 00 AE 01 2C 02 26 81 90 02 08 40 00 00 00")
        val d = Decode.freqRange(c)
        assertEquals(listOf("108–136 MHz AM RX", "136–174 MHz FM TX/RX", "300–550 MHz FM RX", "400–520 MHz FM TX/RX"), d.lines)
    }

    @Test fun channelDecodeAndChirpRow() {
        // ch 3, TX 146.520 FM, RX 146.520 FM, CTCSS 100.0 both, wide + high, name "SIMPLEX"
        val tx = 146_520_000L
        val body = ByteArray(25)
        body[0] = 3
        fun put32(at: Int, v: Long) { for (k in 0..3) body[at + k] = (v shr (24 - 8 * k)).toByte() }
        put32(1, tx); put32(5, tx)
        body[9] = (10000 shr 8).toByte(); body[10] = (10000 and 0xFF).toByte()
        body[11] = (10000 shr 8).toByte(); body[12] = (10000 and 0xFF).toByte()
        body[13] = (0x40 or 0x10).toByte()
        "SIMPLEX".toByteArray().copyInto(body, 15)
        val c = bytes("00 02 80 0D 00") + body
        val (ch, dec) = Decode.channel(c)
        assertNotNull(ch); ch!!
        assertEquals(146_520_000L, ch.rxHz); assertEquals("SIMPLEX", ch.name); assertTrue(ch.wide); assertEquals("High", ch.power)
        assertTrue(dec.flags.isEmpty())
        assertEquals("3,SIMPLEX,146.520000,,0.000000,TSQL,100.0,100.0,023,NN,023,Tone->Tone,FM,5.00,S,High,,,,,", Backup.chirpRow(ch))
    }

    @Test fun unknownSettingsSizeIsFlaggedNotCrashed() {
        val c = bytes("00 02 80 0A 00") + ByteArray(30)
        val d = Decode.settings(c)
        assertTrue(d.flags.single().contains("not in known sizes"))
        val short = Decode.settings(bytes("00 02 80 0A 00 11 22 33 44"))
        assertTrue(short.lines.isNotEmpty())
    }

    @Test fun firmwareTextShowsRaw() {
        val c = bytes("00 02 80 04 00 01 00 01 01 09 62 80 60 B4 40")
        val (d, _) = Decode.devInfo(c)
        assertTrue(d!!.firmwareText().contains("0x0962"))
        assertEquals(6, d.regionCount)
        assertEquals(180, d.channelCount)
    }
}
