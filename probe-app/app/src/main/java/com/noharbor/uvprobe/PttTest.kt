package com.noharbor.uvprobe

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** PCM source for the PTT test: 768 samples (24 ms at 32 kHz) per read = exactly one radio audio packet of 6 SBC frames. */
interface PcmSource {
    val name: String
    fun start()
    /** Blocks until [out] (768 samples at 32 kHz) is full. False = source failed. */
    fun read(out: ShortArray): Boolean
    fun stop()
}

/** 1 kHz test tone, paced in real time with a small send-ahead lead. */
class ToneSource(private val leadPackets: Int = 5, private val sleep: (Long) -> Unit = { Thread.sleep(it) },
                 private val now: () -> Long = { System.nanoTime() }) : PcmSource {
    override val name = "1 kHz tone"
    private var n = 0L; private var t0 = 0L; private var phase = 0.0
    override fun start() { n = 0; t0 = now(); phase = 0.0 }
    override fun read(out: ShortArray): Boolean {
        val dueMs = (n - leadPackets) * PACKET_MS
        val waitMs = dueMs - (now() - t0) / 1_000_000
        if (waitMs > 0) sleep(waitMs)
        for (i in out.indices) { out[i] = (Math.sin(phase) * 9000).toInt().toShort(); phase += 2 * Math.PI * 1000.0 / 32000.0 }
        n++
        return true
    }
    override fun stop() {}
    companion object { const val PACKET_MS = 24L; const val PACKET_SAMPLES = 768 }
}

/** KISS arrival times, for the "received or missed during PTT" analysis. */
class KissTimes {
    private val t = ArrayList<Long>()
    @Synchronized fun add(ns: Long) { t += ns; if (t.size > 5000) t.subList(0, 1000).clear() }
    @Synchronized fun between(fromNs: Long, toNs: Long): List<Long> = t.filter { it in fromNs..toNs }

    data class Report(val before: Int, val cadenceMs: Long?, val during: Int, val estMissed: Int?, val gapsMs: List<Long>, val text: String)

    /**
     * [pressNs]..[backNs] is the window the radio was away from the data channel (press to confirmed back on A).
     * Cadence = median gap between KISS frames in the 60 s before the press (needs 3 frames). Missed = for every gap
     * that overlaps the window and is longer than 1.5x cadence, round(gap/cadence) - 1. It is an estimate: a sender
     * that is not periodic cannot be measured this way.
     */
    fun analyze(pressNs: Long, backNs: Long): Report {
        val before = between(pressNs - 60_000_000_000L, pressNs)
        val during = between(pressNs, backNs)
        val gapsB = before.zipWithNext { a, b -> (b - a) / 1_000_000 }
        val cadence = if (before.size >= 3) gapsB.sorted()[gapsB.size / 2] else null
        val all = between(pressNs - 60_000_000_000L, backNs + 30_000_000_000L)
        val gaps = mutableListOf<Long>(); var missed = 0
        if (cadence != null && cadence > 0) {
            for ((a, b) in all.zipWithNext()) {
                if (b < pressNs || a > backNs + cadence * 1_000_000 * 2) continue
                val g = (b - a) / 1_000_000
                if (g > cadence * 3 / 2) { gaps += g; missed += (Math.round(g.toDouble() / cadence) - 1).toInt().coerceAtLeast(0) }
            }
        }
        val text = "KISS during PTT window: ${during.size} frame(s) received; before the press (60 s): ${before.size}" +
            if (cadence == null) "; cadence unknown (fewer than 3 KISS frames before the press), cannot estimate missed frames. Have the other radio send a frame every few seconds and run again."
            else "; sender cadence ~${cadence} ms; gaps over 1.5x cadence near the window: ${gaps.ifEmpty { listOf() }} ms; estimated missed ${if (missed == 0) "none" else missed}"
        return Report(before.size, cadence, during.size, if (cadence != null) missed else null, gaps, text)
    }
}

/**
 * v0.2.3 gated "PTT test (side B)". Data stays on VFO A, voice goes to VFO B, dual watch on. Holding the button:
 * select B (write only the double_channel bits), stream phone audio over the audio RFCOMM link, and on release or any
 * failure send the end-of-transmission frame, wait for TX to stop, select A again, and verify the settings block is
 * byte-identical to the armed baseline. Hard 30 s cap. Runs on the app's single worker thread, so no other radio command
 * can interleave. There is no PTT GAIA command: the radio keys itself when audio arrives on the audio link.
 */
class PttTest(
    private val prober: Prober,
    private val audio: AudioSink,
    private val linkUp: () -> Boolean,
    private val onState: (String) -> Unit = {},
    private val nowNs: () -> Long = { System.nanoTime() },
    private val sleepMs: (Long) -> Unit = { Thread.sleep(it) },
    private val maxMs: Long = MAX_MS,
) {
    val kiss = KissTimes()
    @Volatile var baseline: ByteArray? = null; private set
    @Volatile private var releaseReason: String? = null
    @Volatile var running = false; private set
    @Volatile var armed = false; private set
    @Volatile private var disarmWhenDone = false
    @Volatile var lastError: String? = null; private set
    private val events = LinkedBlockingQueue<Pair<Long, ByteArray>>()
    @Volatile private var lastTx = false
    @Volatile private var lastDual = -1

    private fun log(m: String) = prober.log("PTT", m)

    /** Worker thread. Returns null when armed, else why not. Reads only (plus notification subscribe); writes nothing. */
    fun arm(openAudio: () -> String? = { null }): String? {
        if (!linkUp()) return "not connected"
        if (prober.devInfo == null) return "read Device info first"
        val cur = prober.stableSettings() ?: return "could not read a stable settings block"
        val a = Controls.channelA(cur); val b = Controls.channelB(cur); val dual = Controls.dual(cur)
        if (a == b) return "channel A and B are the same ($a). Run 'Set data A / voice B' first"
        if (dual != 1) return "dual watch must be ON with side A selected (now: ${listOf("off", "A", "B", "C")[dual]}). Run 'Set data A / voice B' first"
        val raw = prober.channel(b)?.takeIf { it.size > 5 && it.u8(4) == 0 } ?: return "could not read channel B ($b)"
        val (ch, _) = Decode.channel(raw)
        if (ch == null || !ch.configured) return "channel B ($b) is empty"
        if (ch.txDisable) return "channel B ($b '${ch.name}') has TX disabled"
        if (ch.txHz <= 0) return "channel B ($b) has no TX frequency"
        baseline = cur
        events.clear(); lastTx = false; lastDual = 1
        prober.onStatusEvent = { t, c -> noteStatus(t, c) }
        prober.onKissFrame = { kiss.add(it) }
        // Events are per connection (v0.2.3 skipped this after a reconnect and saw no TX/VFO events). 1 = htStatus, 6 = htSettings.
        prober.registerEvents(listOf(1, 6))
        log("events registered on this connection: ${prober.eventsRegistered.sorted()}")
        // Audio link last, so it is not sitting idle while the reads above run.
        openAudio()?.let { baseline = null; prober.onStatusEvent = null; prober.onKissFrame = null; return it }
        if (!audio.isOpen) { baseline = null; prober.onStatusEvent = null; prober.onKissFrame = null; return "audio link is not open" }
        releaseReason = null; armed = true; lastError = null
        log("ARMED: data A=$a, voice B=$b '${ch.name}' RX ${ch.rxHz} TX ${ch.txHz} Hz (${ch.power}, ${if (ch.wide) "wide" else "narrow"}); baseline settings ${cur.hex()}")
        onState("armed")
        return null
    }

    /** The radio closed an idle audio link while armed: reopen it (up to [tries]) or disarm. Worker thread. */
    fun recoverAudio(tries: Int, open: () -> String?) {
        if (!armed || running) return
        for (i in 1..tries) {
            log("audio link lost while armed; reopening (try $i/$tries)")
            val e = open()
            if (e == null && audio.isOpen) { log("audio link reopened"); return }
            sleepMs(700)
        }
        disarm("audio link lost and could not be reopened")
    }

    fun disarm(reason: String) {
        if (running) { disarmWhenDone = true; requestRelease(reason); return }
        finishDisarm(reason)
    }

    private fun finishDisarm(reason: String) {
        if (armed) log("DISARMED ($reason)")
        armed = false; baseline = null
        prober.onStatusEvent = null; prober.onKissFrame = null
        onState("disarmed")
    }

    /** Any thread. */
    fun requestRelease(reason: String) { if (releaseReason == null) releaseReason = reason }

    @Volatile private var eventCount = 0
    private fun noteStatus(t: Long, c: ByteArray) {
        if (c.size < 6) return
        eventCount++
        val b5 = c.u8(5)
        lastTx = b5 and 0x40 != 0; lastDual = (b5 and 0x0C) shr 2
        events.offer(t to c.copyOf())
    }

    private fun waitEvent(timeoutMs: Long, pred: (Boolean, Int) -> Boolean): Long? {
        val end = nowNs() + timeoutMs * 1_000_000
        while (true) {
            val left = (end - nowNs()) / 1_000_000
            if (left <= 0) return null
            val e = events.poll(left, TimeUnit.MILLISECONDS) ?: return null
            val b5 = e.second.u8(5)
            if (pred(b5 and 0x40 != 0, (b5 and 0x0C) shr 2)) return e.first
        }
    }

    /** One hold-to-talk session. Worker thread, blocks until the radio is back on A (or has failed to). */
    fun run(source: PcmSource) {
        val base = baseline
        if (!armed || base == null) { log("not armed; ignored"); return }
        if (running) return
        running = true
        val press = nowNs()
        fun ms(t: Long) = (t - press) / 1_000_000
        val tl = ArrayList<String>()
        fun mark(what: String, t: Long = nowNs()) { tl += "+${ms(t)} ms $what"; log("t=+${ms(t)} ms $what") }
        var onB = false; var audioStarted = false; var backConfirmed = false; var backNs = press
        var sourceStarted = false
        var txStart: Long? = null; var txStop: Long? = null
        var reason = "released"
        val eventsAtPress = eventCount; var lastPoll = 0L
        try {
            mark("PRESS (data A, voice B, source ${source.name})", press)
            onState("keying")
            val t = LongArray(2)
            val st = prober.selectVfo(2, base, "PTT select B", t)
            if (t[0] != 0L) mark("select-B write sent", t[0])
            if (t[1] != 0L) mark("select-B write reply (status $st)", t[1])
            if (st < 0 || st > 0) { reason = "select B failed ($st)"; lastError = reason; throw Abort(reason) }
            onB = true
            // confirm B: status event, else one settings read
            val evT = waitEvent(350) { _, d -> d == 2 }
            if (evT != null) mark("B confirmed by status event (double_channel=B)", evT)
            else {
                val s = prober.freshSettings()
                if (s != null && Controls.dual(s) == 2) mark("B confirmed by settings read (no status event within 350 ms)")
                else { reason = "side B not confirmed"; lastError = reason; throw Abort(reason) }
            }
            if (releaseReason != null) throw Abort(releaseReason!!)
            if (!audio.isOpen) throw Abort("audio link closed")
            source.start(); sourceStarted = true
            // Watchdog: if a blocked audio write or read ever stops the loop from seeing the 30 s cap, closing the audio link unblocks it.
            val wd = Thread {
                try { Thread.sleep(maxMs + 2000); if (running) { log("WATCHDOG: still transmitting after ${(maxMs + 2000) / 1000} s, closing the audio link"); audio.close() } } catch (_: InterruptedException) {}
            }.apply { isDaemon = true; start() }
            watchdog = wd
            val enc = SbcEncoder(); val pcm = ShortArray(ToneSource.PACKET_SAMPLES)
            var packets = 0; var bytes = 0L
            onState("on air")
            while (true) {
                releaseReason?.let { reason = it; break }
                if (ms(nowNs()) >= maxMs) { reason = "TIMEOUT ${maxMs / 1000.0} s"; releaseReason = reason; break }
                if (!linkUp()) { reason = "radio disconnected"; break }
                if (!audio.isOpen) { reason = "audio link closed"; break }
                if (!source.read(pcm)) { reason = "audio source failed"; lastError = reason; break }
                val frames = (0 until 6).map { enc.encodeFrame(pcm, it * SbcEncoder.SAMPLES_PER_FRAME) }
                val pk = SbcEncoder.packet(frames)
                if (!audio.write(pk)) { reason = "audio write failed"; lastError = reason; break }
                if (!audioStarted) { audioStarted = true; mark("first audio packet written (${pk.size} B)") }
                packets++; bytes += pk.size
                if (txStart == null && lastTx) { txStart = nowNs(); mark("TX start seen (status event inTX)", txStart) }
                // No events arrived since the press (registration failed or the radio does not send them): poll instead.
                if (txStart == null && eventCount == eventsAtPress && ms(nowNs()) > 1200 && nowNs() - lastPoll > 1_000_000_000L) {
                    lastPoll = nowNs()
                    prober.status()
                    if (prober.lastStatusFrame?.let { it.size > 5 && (it.u8(5) and 0x40) != 0 } == true) { txStart = nowNs(); mark("TX start seen (status POLL; no status events arrived)", txStart) }
                }
            }
            if (txStart == null) {
                // events can lag the loop by one iteration; drain what arrived
                events.toList().firstOrNull { (it.second.u8(5) and 0x40) != 0 }?.let { txStart = it.first; mark("TX start seen (status event inTX)", it.first) }
            }
            mark("RELEASE ($reason); $packets packets, $bytes B sent, audio rx bytes ${(audio as? AudioLink)?.rxBytes ?: 0}")
        } catch (e: Abort) {
            reason = e.message ?: reason
            mark("ABORT before/while keying: $reason")
        } catch (e: Exception) {
            reason = "${e.javaClass.simpleName}: ${e.message}"; lastError = reason
            mark("ERROR: $reason")
        } finally {
            onState("returning")
            watchdog?.interrupt(); watchdog = null
            try { if (sourceStarted) source.stop() } catch (_: Exception) {}
            if (audioStarted) {
                events.clear()
                val sent = audio.write(SbcEncoder.END_FRAME)
                mark("end-of-transmission frame ${if (sent) "sent" else "NOT sent (audio link down)"}")
                val noEvents = eventCount == eventsAtPress
                val stopT = if (noEvents) null else waitEvent(2000) { tx, _ -> !tx }
                if (stopT != null) { txStop = stopT; mark("TX stop seen (status event, inTX clear)", stopT) }
                else {
                    if (noEvents) sleepMs(400)
                    prober.status()
                    val inTx = prober.lastStatusFrame?.let { it.size > 5 && (it.u8(5) and 0x40) != 0 }
                    mark("${if (noEvents) "no status events this session" else "no TX-stop event within 2 s"}; status poll says inTX=$inTx")
                    if (inTx == false) txStop = nowNs()
                }
            }
            // return to A, up to 3 tries
            if (onB) {
                for (attempt in 1..3) {
                    val t = LongArray(2)
                    val stA = prober.selectVfo(1, base, "PTT return to A (try $attempt)", t)
                    if (t[0] != 0L) mark("select-A write sent (try $attempt)", t[0])
                    if (t[1] != 0L) mark("select-A write reply (status $stA)", t[1])
                    if (stA == 0) {
                        val e = waitEvent(350) { _, d -> d == 1 }
                        if (e != null) { backConfirmed = true; backNs = e; mark("A confirmed by status event", e) }
                        else {
                            val s = prober.freshSettings()
                            if (s != null && Controls.dual(s) == 1) { backConfirmed = true; backNs = nowNs(); mark("A confirmed by settings read") }
                        }
                    }
                    if (backConfirmed) break
                    if (stA == -2) break   // baseline changed under us: do not keep writing
                    sleepMs(250)
                }
                if (!backConfirmed) {
                    lastError = "RADIO MAY STILL BE ON SIDE B"
                    log("WARNING: could not confirm the radio is back on side A. CHECK THE RADIO. Use Restore from backup or the radio's own VFO key.")
                    onState("ERROR: radio may still be on side B")
                }
            } else { backConfirmed = true; backNs = nowNs() }
            // verify nothing else changed
            val fin = prober.freshSettings()
            val same = fin != null && fin.contentEquals(base)
            log(if (same) "final settings are byte-identical to the armed baseline: PASS" else "final settings differ from baseline: ${fin?.let { Controls.diffText(base, it) } ?: "read failed"}")
            val rep = kiss.analyze(press, backNs)
            log(rep.text)
            val timing = buildString {
                append("PTT summary: reason=$reason; ")
                append("press->B confirmed ${tl.firstOrNull { it.contains("B confirmed") }?.substringBefore(' ') ?: "n/a"}; ")
                append("TX start ${txStart?.let { "+${ms(it)} ms" } ?: "never seen"}; TX stop ${txStop?.let { "+${ms(it)} ms" } ?: "never seen"}; ")
                append("back on A ${if (backConfirmed) "+${ms(backNs)} ms" else "NOT CONFIRMED"}; away from data channel ${if (backConfirmed) "${(backNs - press) / 1_000_000} ms" else "unknown"}")
            }
            log(timing)
            onState(if (backConfirmed) "armed" else "ERROR: radio may still be on side B")
            running = false
            releaseReason = null
            if (disarmWhenDone) { disarmWhenDone = false; finishDisarm("after release") }
        }
    }

    @Volatile private var watchdog: Thread? = null

    private class Abort(msg: String) : Exception(msg)

    companion object { const val MAX_MS = 30_000L }
}
