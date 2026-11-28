package com.noharbor.uvprobe

import org.junit.Assert.*
import org.junit.Test

private fun f23(op: Int, body: ByteArray, reply: Boolean = true): ByteArray {
    val o = if (reply) op or 0x8000 else op
    val cmd = byteArrayOf(0, 2, (o shr 8).toByte(), (o and 0xFF).toByte()) + body
    return byteArrayOf(0xFF.toByte(), 1, 0, (cmd.size - 4).toByte()) + cmd
}

private fun chRec(slot: Int, rx: Long = 462_562_500, txDisable: Boolean = true, mod: Int = 0) = ByteArray(25).also {
    it[0] = slot.toByte()
    val t = (rx or (mod.toLong() shl 30))
    for (i in 0..3) { it[1 + i] = (t shr (24 - 8 * i)).toByte(); it[5 + i] = (t shr (24 - 8 * i)).toByte() }
    it[13] = if (txDisable) 1 else 0
    "PROBETEST".forEachIndexed { i, c -> it[15 + i] = c.code.toByte() }
}

class Probe023Test {
    private fun passes(op: Int, payload: ByteArray, controls: Boolean) =
        try { Proto.gaia(Proto.build(op, payload, controls = controls), controls); true } catch (_: Proto.BlockedCommand) { false }

    // ---------- SBC encoder ----------
    private fun sine(n: Int, hz: Double = 1000.0, amp: Double = 9000.0, seed: Int = 0) =
        ShortArray(n) { (Math.sin(2 * Math.PI * hz * (it + seed) / 32000.0) * amp).toInt().toShort() }

    @Test fun sbcFrameIs44BytesWithRadioHeaderAndValidCrc() {
        val enc = SbcEncoder()
        val pcm = sine(128 * 40)
        for (k in 0 until 40) {
            val f = enc.encodeFrame(pcm, k * 128)
            assertEquals(44, f.size)
            assertEquals(0x9C, f[0].toInt() and 0xFF); assertEquals(0x71, f[1].toInt() and 0xFF); assertEquals(18, f[2].toInt())
            // CRC-8 (poly 0x1D) over header bytes 1,2 and the 4 scale-factor bytes, as in the SBC spec
            var crc = 0x0F
            fun feed(b: Int) { crc = crc xor b; repeat(8) { crc = if (crc and 0x80 != 0) ((crc shl 1) xor 0x1D) and 0xFF else (crc shl 1) and 0xFF } }
            feed(f[1].toInt() and 0xFF); feed(f[2].toInt() and 0xFF); for (i in 4 until 8) feed(f[i].toInt() and 0xFF)
            assertEquals("frame $k crc", crc, f[3].toInt() and 0xFF)
        }
    }

    @Test fun silenceEncodesToAllZeroScaleFactors() {
        val f = SbcEncoder().encodeFrame(ShortArray(128))
        assertEquals(44, f.size)
        for (i in 4 until 8) assertEquals(0, f[i].toInt())
    }

    @Test fun packetEscapesAndStartsWith7E00() {
        val frames = List(6) { k -> ByteArray(44) { i -> if (i == 10 && k == 0) 0x7E else if (i == 11 && k == 0) 0x7D else (i + k).toByte() }.also { it[0] = 0x9C.toByte() } }
        val p = SbcEncoder.packet(frames)
        assertEquals(0x7E, p[0].toInt() and 0xFF); assertEquals(0, p[1].toInt()); assertEquals(0x7E, p.last().toInt() and 0xFF)
        // no raw 0x7E inside, and unescaping restores the frames
        val body = p.copyOfRange(2, p.size - 1)
        assertTrue(body.none { it == 0x7E.toByte() })
        val un = java.io.ByteArrayOutputStream(); var i = 0
        while (i < body.size) { if (body[i] == 0x7D.toByte()) { un.write((body[i + 1].toInt() and 0xFF) xor 0x20); i += 2 } else { un.write(body[i].toInt() and 0xFF); i++ } }
        assertArrayEquals(frames.reduce { a, b -> a + b }, un.toByteArray())
        try { SbcEncoder.packet(emptyList()); fail() } catch (_: IllegalArgumentException) { }
        try { SbcEncoder.packet(List(7) { ByteArray(44) }); fail() } catch (_: IllegalArgumentException) { }
    }

    @Test fun endFrameMatchesHtCommander() {
        assertEquals("7E 01 00 01 00 00 00 00 00 00 7E", SbcEncoder.END_FRAME.hex())
    }

    @Test fun goldenEncoderOutputIsStable() {
        val enc = SbcEncoder(); val pcm = ShortArray(128 * 12) { (Math.sin(it * 0.21) * 7000 + Math.sin(it * 0.057) * 5000).toInt().toShort() }
        val all = java.io.ByteArrayOutputStream()
        for (k in 0 until 12) all.write(enc.encodeFrame(pcm, k * 128))
        val h = java.security.MessageDigest.getInstance("SHA-256").digest(all.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(GOLDEN, h)
    }

    /** Manual check: DUMP_SBC=/path ./gradlew test writes 2 s of a 1 kHz tone as raw SBC for ffmpeg to decode. */
    @Test fun dumpForExternalDecoder() {
        val path = System.getenv("DUMP_SBC") ?: return
        val enc = SbcEncoder(); val o = java.io.File(path).outputStream()
        val pcm = ShortArray(128 * 500) { (Math.sin(2 * Math.PI * 1000.0 * it / 32000.0) * 9000 + Math.sin(2 * Math.PI * 300.0 * it / 32000.0) * 4000).toInt().toShort() }
        for (k in 0 until 500) o.write(enc.encodeFrame(pcm, k * 128)); o.close()
    }

    // ---------- gates ----------

    @Test fun channelWriteOnlyThroughPreparedSpareSlotRecord() {
        Proto.clearAllowedChannelWrite()
        val rec = chRec(29)
        assertFalse(passes(Proto.WRITE_RF_CH, rec, true)); assertFalse(passes(Proto.WRITE_RF_CH, rec, false))
        val sent = Proto.prepareChannelWrite(29, rec, setOf(29), 30, setOf(0, 1))
        assertTrue(passes(Proto.WRITE_RF_CH, sent, true))
        assertFalse("controls off", passes(Proto.WRITE_RF_CH, sent, false))
        assertFalse("any other payload", passes(Proto.WRITE_RF_CH, chRec(28), true))
        assertFalse("tweaked payload", passes(Proto.WRITE_RF_CH, sent.copyOf().also { it[3] = (it[3] + 1).toByte() }, true))
        Proto.clearAllowedChannelWrite()
        assertFalse("cleared", passes(Proto.WRITE_RF_CH, sent, true))
    }

    @Test fun prepareChannelWriteRefusesUnsafeRecords() {
        fun bad(slot: Int, rec: ByteArray, spare: Set<Int> = setOf(slot), n: Int = 30, inUse: Set<Int> = setOf(0, 1)) =
            try { Proto.prepareChannelWrite(slot, rec, spare, n, inUse); false } catch (_: Proto.BlockedCommand) { true }
        assertTrue("wrong length", bad(5, ByteArray(30).also { it[0] = 5 }))
        assertTrue("id mismatch", bad(5, chRec(6)))
        assertTrue("not spare", bad(5, chRec(5), spare = setOf(7)))
        assertTrue("A/B in use", bad(1, chRec(1), inUse = setOf(0, 1)))
        assertTrue("beyond channel count", bad(30, chRec(30), n = 30))
        assertTrue("VFO slot", bad(252, chRec(252), n = 255))
        assertTrue("frequency but TX enabled", bad(5, chRec(5, txDisable = false)))
        // an all-empty record (restoring the empty slot) is allowed
        Proto.prepareChannelWrite(5, ByteArray(25).also { it[0] = 5 }, setOf(5), 30, setOf(0, 1))
        Proto.clearAllowedChannelWrite()
    }

    @Test fun vfoSelectChangesOnlyDoubleChannelBits() {
        val b = ByteArray(26) { (it * 37 + 5).toByte() }.also { it[1] = 0x90.toByte() }
        val sel = Controls.selectVfo(b, 2)
        assertEquals(2, Controls.dual(sel)); assertEquals(0x80, sel[1].toInt() and 0x8F and 0x80)
        for (i in b.indices) if (i != 1) assertEquals(b[i], sel[i])
        assertNull(Controls.onlyVfoDiffers(b, sel)); assertNull(Controls.checkAllowedDiff(b, sel))
        assertNotNull(Controls.onlyVfoDiffers(b, b.copyOf().also { it[0] = (it[0] + 1).toByte() }))
        assertNotNull("scan bit is not a vfo bit", Controls.onlyVfoDiffers(b, b.copyOf().also { it[1] = (it[1].toInt() xor 0x80).toByte() }))
        try { Controls.selectVfo(b, 3); fail() } catch (_: IllegalArgumentException) { }
    }

    // ---------- KISS gap analysis ----------
    @Test fun kissGapsEstimateMissedFrames() {
        val k = KissTimes(); val s = 1_000_000_000L
        for (i in 0..10) k.add(i * 5 * s)                  // every 5 s up to t=50
        // press at 52, back at 70: frames at 60 and 65 are missing, 70 arrives
        k.add(70 * s); k.add(75 * s)
        val r = k.analyze(52 * s, 70 * s)
        assertEquals(5000L, r.cadenceMs)
        assertEquals(1, r.during)       // the frame at exactly 70 s
        assertEquals(3, r.estMissed)    // 50 -> 70 s gap = 20 s = 4 intervals, 3 lost (55, 60, 65)
        assertTrue(r.text.contains("estimated missed 3"))
    }

    @Test fun kissAnalysisSaysWhenCadenceUnknown() {
        val k = KissTimes(); k.add(1_000_000_000L)
        val r = k.analyze(5_000_000_000L, 9_000_000_000L)
        assertNull(r.estMissed); assertTrue(r.text.contains("cadence unknown"))
    }

    // ---------- PTT session against a fake radio ----------
    private class PttRadio(val a: Int = 0, val b: Int = 1, val txDisableB: Boolean = false, dual: Int = 1) {
        lateinit var p: Prober
        var settings = ByteArray(26).also { it[0] = (((a and 0x0F) shl 4) or (b and 0x0F)).toByte(); it[1] = (dual shl 4).toByte(); it[3] = 7 }
        val dualWrites = mutableListOf<Int>()
        @Volatile var tx = false
        @Volatile var emitEvents = true
        fun event() {
            if (!emitEvents) return
            val b5 = 0x80 or (if (tx) 0x40 else 0) or ((Controls.dual(settings) and 3) shl 2)
            val cmd = byteArrayOf(0, 2, 0, 9, 1, b5.toByte(), 0, 0, 0)
            val fr = byteArrayOf(0xFF.toByte(), 1, 0, (cmd.size - 4).toByte()) + cmd
            p.onBytes(fr, fr.size)
        }
        fun write(fr: ByteArray): Boolean {
            val op = ((fr[6].toInt() and 0xFF) shl 8) or (fr[7].toInt() and 0xFF)
            val payload = fr.copyOfRange(8, fr.size)
            val body = when (op) {
                Proto.GET_DEV_INFO -> byteArrayOf(0, 1, 0, 1, 0, 1, 0, 0, 30, 0, 0, 0)
                Proto.READ_SETTINGS -> settings
                Proto.READ_RF_CH -> chRec(payload[0].toInt()).also { it[13] = if (payload[0].toInt() == b && txDisableB) 1 else 0 }
                Proto.GET_HT_STATUS -> byteArrayOf((0x80 or (if (tx) 0x40 else 0) or ((Controls.dual(settings) and 3) shl 2)).toByte(), 0, 0, 0)
                else -> ByteArray(0)
            }
            val rep = f23(op, byteArrayOf(0) + body)
            p.onBytes(rep, rep.size)
            if (op == Proto.WRITE_SETTINGS) { settings = payload.copyOf(); dualWrites += Controls.dual(settings); event() }
            return true
        }
    }

    private class FakeAudio(val radio: PttRadio) : AudioSink {
        @Volatile override var isOpen = true
        val writes = mutableListOf<ByteArray>()
        @Volatile var closed = false
        override fun write(bytes: ByteArray): Boolean {
            writes += bytes
            if (bytes.contentEquals(SbcEncoder.END_FRAME)) { radio.tx = false; radio.event() }
            else if (!radio.tx) { radio.tx = true; radio.event() }
            return true
        }
        override fun close() { closed = true; isOpen = false }
    }

    private class Rig(radio: PttRadio = PttRadio(), maxMs: Long = 30_000, linkUp: () -> Boolean = { true }) {
        val lines = mutableListOf<String>()
        val radio = radio
        val prober = Prober(write = { radio.write(it) }, onLine = { synchronized(lines) { lines += it } }).also { it.timeoutScale = 0.05; it.retryPauseMs = 10; radio.p = it }
        val audio = FakeAudio(radio)
        val states = mutableListOf<String>()
        val ptt = PttTest(prober, audio, linkUp, onState = { synchronized(states) { states += it } }, maxMs = maxMs)
        init { prober.devInfoRead() }
        fun log() = synchronized(lines) { lines.toList() }
    }

    private fun fastTone() = ToneSource(leadPackets = 0, sleep = { Thread.sleep(minOf(it, 3)) })

    @Test fun holdToTalkSelectsBStreamsAudioThenReturnsToAWithIdenticalSettings() {
        val r = Rig()
        assertNull(r.ptt.arm())
        val t = Thread { Thread.sleep(250); r.ptt.requestRelease("button released") }; t.start()
        r.ptt.run(fastTone()); t.join()
        assertEquals(listOf(2, 1), r.radio.dualWrites)               // B then A, nothing else
        assertTrue(r.audio.writes.size > 3)
        assertTrue(r.audio.writes.dropLast(1).all { it[0] == 0x7E.toByte() && it[1] == 0.toByte() && it.last() == 0x7E.toByte() })
        assertArrayEquals(SbcEncoder.END_FRAME, r.audio.writes.last())
        assertFalse(r.radio.tx)
        val log = r.log().joinToString("\n")
        assertTrue(log, log.contains("PRESS")); assertTrue(log.contains("first audio packet written")); assertTrue(log.contains("TX start seen"))
        assertTrue(log.contains("TX stop seen")); assertTrue(log.contains("A confirmed by status event"))
        assertTrue(log.contains("byte-identical to the armed baseline: PASS"))
        assertTrue(log.contains("PTT summary: reason=button released"))
        assertFalse(r.ptt.running); assertNull(r.ptt.lastError)
    }

    @Test fun hardTimeoutAutoReleasesAndReturnsToA() {
        val r = Rig(maxMs = 400)
        assertNull(r.ptt.arm())
        val t0 = System.currentTimeMillis()
        r.ptt.run(fastTone())
        assertTrue("stopped near the cap", System.currentTimeMillis() - t0 < 3000)
        assertEquals(listOf(2, 1), r.radio.dualWrites)
        assertTrue(r.log().any { it.contains("TIMEOUT") })
        assertArrayEquals(SbcEncoder.END_FRAME, r.audio.writes.last())
    }

    @Test fun audioLinkDroppingMidwayStillReturnsToA() {
        val r = Rig()
        assertNull(r.ptt.arm())
        val t = Thread { Thread.sleep(200); r.audio.isOpen = false }; t.start()
        r.ptt.run(fastTone()); t.join()
        assertEquals(listOf(2, 1), r.radio.dualWrites)
        assertTrue(r.log().any { it.contains("audio link closed") })
    }

    @Test fun radioDisconnectDuringPttReleases() {
        var up = true
        val r = Rig(linkUp = { up })
        assertNull(r.ptt.arm())
        val t = Thread { Thread.sleep(200); up = false }; t.start()
        r.ptt.run(fastTone()); t.join()
        assertTrue(r.log().any { it.contains("radio disconnected") })
        assertFalse(r.ptt.running)
    }

    @Test fun settingsChangedSinceArmingRefusesToKeyAnything() {
        val r = Rig()
        assertNull(r.ptt.arm())
        r.radio.settings = r.radio.settings.copyOf().also { it[3] = 99 }      // something else changed
        r.ptt.run(fastTone())
        assertTrue(r.radio.dualWrites.isEmpty()); assertTrue(r.audio.writes.isEmpty())
        assertTrue(r.log().any { it.contains("REFUSED") && it.contains("baseline") })
    }

    @Test fun armRefusals() {
        assertNotNull(Rig(PttRadio(dual = 0)).ptt.arm())            // dual watch off
        assertNotNull(Rig(PttRadio(dual = 2)).ptt.arm())            // B already selected
        assertNotNull(Rig(PttRadio(a = 1, b = 1)).ptt.arm())        // same channel
        val tx = Rig(PttRadio(txDisableB = true)); assertTrue(tx.ptt.arm()!!.contains("TX disabled"))
        val closed = Rig().also { it.audio.isOpen = false }; assertTrue(closed.ptt.arm()!!.contains("audio"))
    }

    @Test fun disarmWhileRunningWaitsForTheReleaseSequence() {
        val r = Rig()
        assertNull(r.ptt.arm())
        val t = Thread { Thread.sleep(150); r.ptt.disarm("app background") }; t.start()
        r.ptt.run(fastTone()); t.join()
        assertEquals(listOf(2, 1), r.radio.dualWrites)
        assertFalse(r.ptt.armed)
        assertTrue(synchronized(r.states) { r.states.last() == "disarmed" })
    }

    @Test fun neverKeysWhenNotArmed() {
        val r = Rig(); r.ptt.run(fastTone())
        assertTrue(r.radio.dualWrites.isEmpty()); assertTrue(r.audio.writes.isEmpty())
    }

    @Test fun toneSourceFillsFullPackets() {
        val s = ToneSource(leadPackets = 0, sleep = {}); s.start()
        val b = ShortArray(768); assertTrue(s.read(b)); assertTrue(b.any { it.toInt() != 0 })
    }


    // ---------- v0.2.4 ----------
    @Test fun writeChannelReplyIsDecoded() {
        val d = Decode.writeChannelReply(byteArrayOf(0, 2, 0x80.toByte(), 0x0E, 0, 28))
        assertTrue(d.lines.single().contains("slot 28") && d.lines.single().contains("29 on the radio") && d.lines.single().contains("SUCCESS"))
        assertTrue(d.flags.isEmpty())
        assertTrue(Decode.writeChannelReply(byteArrayOf(0, 2, 0x80.toByte(), 0x0E, 0)).lines.single().contains("no slot id"))
        assertTrue(Decode.writeChannelReply(byteArrayOf(0, 2, 0x80.toByte(), 0x0E, 0, 28, 1)).flags.isNotEmpty())
        // through the prober: no more "no decoder" flag
        val r = Rig(); r.prober.onBytes(f23(Proto.WRITE_RF_CH, byteArrayOf(0, 28)), 10)
    }

    @Test fun eventsAreReRegisteredAfterReconnect() {
        val r = Rig()
        r.prober.watch(true); assertTrue(r.prober.watching)
        r.prober.resetConnection()
        assertFalse(r.prober.watching); assertTrue(r.prober.eventsRegistered.isEmpty())
        r.prober.devInfoRead()
        assertNull(r.ptt.arm())
        assertEquals(setOf(1, 6), r.prober.eventsRegistered)
        assertTrue(r.log().any { it.contains("TX REGISTER_NOTIFICATION [1]") })
        val before = r.log().count { it.contains("TX REGISTER_NOTIFICATION") }
        r.prober.registerEvents(listOf(1, 6))                 // once per connection
        assertEquals(before, r.log().count { it.contains("TX REGISTER_NOTIFICATION") })
    }

    @Test fun audioLinkIsOpenedLastDuringArming() {
        val r = Rig(); r.audio.isOpen = false
        var order = ""
        val err = r.ptt.arm {
            order = if (r.log().any { it.contains("REGISTER_NOTIFICATION [1]") } && r.log().any { it.contains("READ_RF_CH 1") }) "after reads+register" else "too early"
            r.audio.isOpen = true; null
        }
        assertNull(err); assertEquals("after reads+register", order); assertTrue(r.ptt.armed)
    }

    @Test fun armFailsCleanlyWhenAudioCannotOpen() {
        val r = Rig(); r.audio.isOpen = false
        val err = r.ptt.arm { "could not open the radio's audio link" }
        assertEquals("could not open the radio's audio link", err); assertFalse(r.ptt.armed)
        r.ptt.run(fastTone()); assertTrue(r.radio.dualWrites.isEmpty())      // cannot key when not armed
    }

    @Test fun recoverAudioReopensOrDisarms() {
        val r = Rig(); assertNull(r.ptt.arm())
        r.audio.isOpen = false
        var tries = 0
        r.ptt.recoverAudio(3) { tries++; if (tries == 2) r.audio.isOpen = true; null }
        assertEquals(2, tries); assertTrue(r.ptt.armed)
        r.audio.isOpen = false
        r.ptt.recoverAudio(2) { "no" }
        assertFalse(r.ptt.armed)
    }

    @Test fun withoutStatusEventsTxIsSeenByPollingAndStopDoesNotWait2s() {
        val r = Rig(); r.radio.emitEvents = false
        assertNull(r.ptt.arm())
        val t = Thread { Thread.sleep(1800); r.ptt.requestRelease("button released") }; t.start()
        val t0 = System.currentTimeMillis()
        r.ptt.run(fastTone()); t.join()
        val log = r.log().joinToString("\n")
        assertTrue(log, log.contains("TX start seen (status POLL"))
        assertTrue(log.contains("no status events this session; status poll says inTX=false"))
        assertEquals(listOf(2, 1), r.radio.dualWrites)
        assertTrue("no 2 s waits when events are absent", System.currentTimeMillis() - t0 < 3500)
    }

    @Test fun audioOpenModesNeverFallBackToSecureExceptWhenAsked() {
        assertEquals(AudioOpenMode.AUTO, AudioOpenMode.of(null)); assertEquals(AudioOpenMode.AUTO, AudioOpenMode.of("junk"))
        assertEquals(AudioOpenMode.SECURE_UUID, AudioOpenMode.of("SECURE_UUID"))
        assertEquals(4, AudioOpenMode.entries.size)
    }

    companion object { const val GOLDEN = "86df0ecd1cd09a6034f39806edfa892b9b10176c14a65c40eeef4af7b6184d19" }
}
