package com.noharbor.uvprobe

import org.junit.Assert.*
import org.junit.Test

private fun frame(op: Int, body: ByteArray): ByteArray {
    val cmd = byteArrayOf(0, 2, ((op or 0x8000) shr 8).toByte(), (op and 0xFF).toByte()) + body
    return byteArrayOf(0xFF.toByte(), 1, 0, (cmd.size - 4).toByte()) + cmd
}

class Probe021Test {

    @Test fun settingsMapMatchesHtCommander() {
        // HTCommander radio_models.dart (body index = frame byte - 5): disDigitalMute byte 11 mask 0x20, kiss_en byte 8 mask 0x02,
        // scan byte 1 0x80, double_channel byte 1 0x30, channel A upper nibble in byte 9 high.
        fun one(n: String, i: Int, m: Int) { val f = SettingsMap.field(n); assertEquals(n, listOf(i to m), f.segs) }
        one("dis_digital_mute", 11, 0x20); one("kiss_en", 8, 0x02); one("scan", 1, 0x80); one("double_channel", 1, 0x30)
        one("channel_a_upper", 9, 0xF0); one("channel_b_upper", 9, 0x0F); one("imperial_unit", 8, 0x01)
        assertEquals(176, SettingsMap.SETTINGS.sumOf { f -> f.segs.sumOf { Integer.bitCount(it.second) } })
    }

    @Test fun diffNamesChangesAndFlagsUnmapped() {
        val a = ByteArray(26); val b = a.copyOf()
        b[11] = 0x20; b[24] = 0x04; b[1] = 0x80.toByte()
        val d = SettingsMap.diffSettings(a, b)
        assertTrue(d.any { it.name == "dis_digital_mute" })
        assertTrue(d.any { it.name == "scan" })
        assertTrue(d.any { it.name.startsWith("UNMAPPED settings byte 24") && it.unmapped })
    }

    @Test fun learnedBitFromTwoCaptures() {
        val off = ByteArray(26); val on = off.copyOf().also { it[23] = 0x08 }
        val c = LearnedBit.candidates(off, null, on, null)
        assertEquals(1, c.size)
        assertEquals(LearnedBit("settings", 23, 0x08, true), c[0])
        assertEquals(true, c[0].isOn(on, null)); assertEquals(false, c[0].isOn(off, null))
        assertEquals(c[0], LearnedBit.decode(c[0].encode()))
    }

    @Test fun splitterHandlesPartialReadsAndInterleaving() {
        val sp = StreamSplitter()
        val g = frame(Proto.READ_SETTINGS, ByteArray(27) { it.toByte() })
        val kiss = byteArrayOf(0xC0.toByte(), 0, 1, 2, 3, 0xC0.toByte())
        val stream = kiss + g + kiss + g
        val got = mutableListOf<RxItem>()
        for (b in stream) got += sp.feed(byteArrayOf(b))     // one byte at a time = worst-case partial reads
        assertEquals(2, got.count { it is RxItem.Gaia }); assertEquals(2, got.count { it is RxItem.Kiss })
        assertEquals(0, got.count { it is RxItem.Junk })
        assertEquals(0, sp.pending())
    }

    @Test fun gaiaAfterStrayFendIsNotSwallowedByKiss() {
        val sp = StreamSplitter()
        val g = frame(Proto.GET_DEV_INFO, ByteArray(12))
        val items = sp.feed(byteArrayOf(0xC0.toByte(), 0xC0.toByte()) + g)
        assertEquals(1, items.count { it is RxItem.Gaia })
    }

    @Test fun audioStreamIsRecognised() {
        val a = byteArrayOf(0x7E, 0, 0x9C.toByte(), 0x71, 0x12, 0x87.toByte(), 0xED.toByte())
        assertTrue(Sbc.looksLikeAudio(a)); assertFalse(Sbc.looksLikeAudio(frame(Proto.GET_DEV_INFO, ByteArray(12))))
    }

    private class FakeRadio {
        lateinit var p: Prober
        @Volatile var mode = "answer"      // answer | late | silent | extra | partial
        var sentFrames = 0
        fun write(f: ByteArray): Boolean {
            sentFrames++
            val op = ((f[6].toInt() and 0xFF) shl 8) or (f[7].toInt() and 0xFF)
            val body = when (op) { Proto.READ_SETTINGS -> ByteArray(27) { 1 }; Proto.GET_HT_STATUS -> ByteArray(7); else -> ByteArray(12) }
            val reply = frame(op, byteArrayOf(0) + body)
            val ev = frame(Proto.EVENT_NOTIFICATION, byteArrayOf(1, 0x80.toByte(), 0, 0, 0)).also { it[6] = 0; it[7] = Proto.EVENT_NOTIFICATION.toByte() }
            when (mode) {
                "answer" -> Thread { Thread.sleep(20); p.onBytes(ev, ev.size); val x = byteArrayOf(0xC0.toByte(), 0, 5, 0xC0.toByte()); p.onBytes(x, x.size); p.onBytes(reply, 5); Thread.sleep(10); p.onBytes(reply.copyOfRange(5, reply.size), reply.size - 5) }.start()
                "extra" -> Thread { Thread.sleep(20); p.onBytes(reply, reply.size); Thread.sleep(30); p.onBytes(reply, reply.size) }.start()
                "partial" -> Thread { Thread.sleep(20); p.onBytes(reply, 6) }.start()
            }
            return true
        }
    }

    private fun prober(f: FakeRadio, lines: MutableList<String>): Prober {
        val p = Prober(write = { f.write(it) }, onLine = { synchronized(lines) { lines += it } })
        p.timeoutScale = 0.05; p.retryPauseMs = 10
        f.p = p
        return p
    }

    @Test fun replyCompletesOnFirstValidReplyWithInterleavedEventsAndKiss() {
        val f = FakeRadio(); val lines = mutableListOf<String>(); val p = prober(f, lines)
        assertNotNull(p.settings())
        assertEquals(0, p.timeouts); assertEquals(1, f.sentFrames)
        assertTrue(lines.none { it.contains("TIMEOUT") || it.contains("RETRY") })
    }

    @Test fun duplicateReplyIsLoggedNotTimedOut() {
        val f = FakeRadio().also { it.mode = "extra" }; val lines = mutableListOf<String>(); val p = prober(f, lines)
        assertNotNull(p.settings()); Thread.sleep(150)
        assertEquals(0, p.timeouts)
        assertTrue(synchronized(lines) { lines.any { it.contains("extra reply") } })
    }

    @Test fun silentRadioRetriesTwiceThenLogsTimeoutWithDetails() {
        val f = FakeRadio().also { it.mode = "silent" }; val lines = mutableListOf<String>(); val p = prober(f, lines)
        assertNull(p.status())
        assertEquals(3, f.sentFrames)                       // 1 try + 2 automatic retries
        assertEquals(1, p.timeouts)
        assertEquals(2, synchronized(lines) { lines.count { it.contains(" RETRY ") } })
        assertTrue(synchronized(lines) { lines.any { it.contains(" TIMEOUT ") && it.contains("no other frames arrived") } })
    }

    @Test fun partialThenTimeoutIsLabelledAndStaleBytesDropped() {
        val f = FakeRadio().also { it.mode = "partial" }; val lines = mutableListOf<String>(); val p = prober(f, lines)
        assertNull(p.status())
        assertTrue(synchronized(lines) { lines.any { it.contains("PARTIAL-THEN-TIMEOUT") } })
    }

    @Test fun twoSilentCommandsStopSendingWithBanner() {
        val f = FakeRadio().also { it.mode = "silent" }; val lines = mutableListOf<String>(); val p = prober(f, lines)
        var banner: String? = null; p.onLinkBad = { banner = it }
        p.devInfoRead(); p.status()
        assertNotNull(banner); assertNotNull(p.linkBad)
        val n = f.sentFrames
        assertNull(p.settings()); assertEquals(n, f.sentFrames)   // nothing more is sent
        p.resetConnection(); assertNull(p.linkBad); assertEquals(0, p.sent)
    }

    @Test fun audioStreamStopsEverything() {
        val f = FakeRadio().also { it.mode = "silent" }; val lines = mutableListOf<String>(); val p = prober(f, lines)
        var banner: String? = null; p.onLinkBad = { banner = it }
        val a = byteArrayOf(0x7E, 0, 0x9C.toByte(), 0x71, 0x12, 1, 2, 3, 4, 5)
        p.onBytes(a, a.size)
        assertTrue(banner!!.contains("AUDIO"))
        assertNull(p.devInfoRead()); assertEquals(0, f.sentFrames)
    }

    @Test fun writesRefusedUntilDeviceInfoRead() {
        val f = FakeRadio(); val lines = mutableListOf<String>(); val p = prober(f, lines)
        val r = p.request(Proto.WRITE_SETTINGS, ByteArray(26), "w", controls = true, expectReply = false)
        assertNull(r); assertEquals(0, f.sentFrames)
        assertTrue(p.flags.any { it.contains("Device info") })
    }
}
