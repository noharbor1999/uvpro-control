package com.noharbor.uvprobe

import org.junit.Assert.*
import org.junit.Test

class Probe022Test {
    private fun bss(on: Boolean, size: Int = 50, other: Byte = 0x04): ByteArray =
        ByteArray(size) { if (it == 1) ((if (on) 0x10 else 0) or (other.toInt() and 0xEF)).toByte() else (it * 3).toByte() }

    private fun passes(op: Int, payload: ByteArray, controls: Boolean) =
        try { Proto.gaia(Proto.build(op, payload, controls = controls), controls); true } catch (_: Proto.BlockedCommand) { false }

    @Test fun onlyPreparedDigitalOffBssWritePasses() {
        Proto.clearAllowedBssWrite()
        val on = bss(true)
        assertFalse("arbitrary BSS write, controls off", passes(Proto.WRITE_BSS_SETTINGS, on, false))
        assertFalse("arbitrary BSS write, controls on, not prepared", passes(Proto.WRITE_BSS_SETTINGS, on, true))
        val off = Proto.prepareBssDigitalOff(on)
        assertEquals(on.size, off.size)
        assertTrue(Proto.digitalModeOn(on))
        assertFalse(Proto.digitalModeOn(off))
        assertEquals((on[1].toInt() and 0xEF), (off[1].toInt() and 0xFF))
        // only bit 0x10 of byte 1 changed
        for (i in on.indices) if (i != 1) assertEquals(on[i], off[i])
        assertTrue("prepared digital-off write", passes(Proto.WRITE_BSS_SETTINGS, off, true))
        // a different body, even after prepare, is refused (prepare registered 'off')
        Proto.prepareBssDigitalOff(on)
        val tweaked = off.copyOf().also { it[8] = (it[8].toInt() xor 1).toByte() }
        assertFalse("any other BSS byte changed", passes(Proto.WRITE_BSS_SETTINGS, tweaked, true))
        Proto.clearAllowedBssWrite()
        assertFalse("cleared allowlist", passes(Proto.WRITE_BSS_SETTINGS, off, true))
    }

    @Test fun otherBssLengthsAndFieldsStayBlocked() {
        Proto.clearAllowedBssWrite()
        assertFalse(passes(Proto.WRITE_BSS_SETTINGS, ByteArray(49), true))
        assertFalse(passes(Proto.WRITE_BSS_SETTINGS, ByteArray(25), true))
        try { Proto.prepareBssDigitalOff(ByteArray(49)); fail() } catch (_: Proto.BlockedCommand) { }
        // already-off still prepares a no-op-looking copy with the bit clear; we refuse sending it in Prober, but prepare is allowed
        val already = bss(false)
        val prepared = Proto.prepareBssDigitalOff(already)
        assertTrue(already.contentEquals(prepared))
        Proto.clearAllowedBssWrite()
    }

    @Test fun otherWritesStillHardBlocked() {
        for (op in listOf(14, 31, 35, 23, 66, 71)) {
            assertTrue(op in Proto.BLOCKED)
            assertFalse(passes(op, ByteArray(50), true))
        }
    }

    @Test fun eventType15IsDumpedNotFlaggedAsNamed() {
        // EVENT_NOTIFICATION cmd: group 00 02, op 00 09, type 0F, payload 00  (frame from a firmware 0.9.6 session at 20:14:58)
        val c = byteArrayOf(0, 2, 0, 9, 0x0F, 0x00)
        val d = Decode.eventNotification(c)
        assertTrue(d.lines.any { it.contains("type 15") && it.contains("not in benlink") })
        assertTrue(d.lines.any { it.contains("byte 0=0x00") })
        assertTrue(d.flags.isEmpty()) // identified as unknownType15, not an unrecognized flag
        val unknown = Decode.eventNotification(byteArrayOf(0, 2, 0, 9, 99))
        assertTrue(unknown.flags.any { it.contains("UNRECOGNIZED notification type 99") })
    }

    @Test fun regionExpectedDoesNotIncludeSquelchOrKiss() {
        assertTrue("scan" in SettingsMap.REGION_EXPECTED)
        assertTrue("channel_a_lower" in SettingsMap.REGION_EXPECTED)
        assertTrue("channel_b_upper" in SettingsMap.REGION_EXPECTED)
        assertFalse("squelch_level" in SettingsMap.REGION_EXPECTED)
        assertFalse("kiss_en" in SettingsMap.REGION_EXPECTED)
        assertFalse("should_share_location" in SettingsMap.REGION_EXPECTED)
    }

    @Test fun digitalModeBitMatchesFinder() {
        val off = bss(false); val on = bss(true)
        val c = LearnedBit.candidates(null, off, null, on)
        assertEquals(1, c.size)
        assertEquals(LearnedBit("BSS", 1, 0x10, true), c[0])
        assertEquals("should_share_location", SettingsMap.nameOf("BSS", 1, 0x10))
    }

    @Test fun currentRegionFromStatus() {
        // GET_HT_STATUS reply body from a firmware 0.9.6 log (cmd without GAIA): 00 02 80 14 00 80 51 00 04 01 15 → region 0
        val r0 = byteArrayOf(0, 2, 0x80.toByte(), 0x14, 0, 0x80.toByte(), 0x51, 0x00, 0x04, 0x01, 0x15)
        assertEquals(0, Decode.currentRegion(r0))
        // after SET_REGION 1: 00 02 80 14 00 82 51 00 44 01 15 → region 1
        val r1 = byteArrayOf(0, 2, 0x80.toByte(), 0x14, 0, 0x82.toByte(), 0x51, 0x00, 0x44, 0x01, 0x15)
        assertEquals(1, Decode.currentRegion(r1))
    }
}
