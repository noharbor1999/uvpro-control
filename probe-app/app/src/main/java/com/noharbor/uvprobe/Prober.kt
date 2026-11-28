package com.noharbor.uvprobe

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Sends read-only commands one at a time and logs every TX/RX frame (timestamped, raw hex,
 * decoded fields where known, FLAG lines for anything unexpected). No Android UI types here.
 */
class Prober(private val write: (ByteArray) -> Boolean, private val onLine: (String) -> Unit) {
    private val tsFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val lines = mutableListOf<String>()
    val flags = mutableListOf<String>()
    private val splitter = StreamSplitter()
    private val replies = LinkedBlockingQueue<ByteArray>()
    @Volatile private var pendingOp = -1
    @Volatile private var pendingMatch: ((ByteArray) -> Boolean)? = null
    /** Frames that arrived while a request was waiting but were not its reply (shown at timeout). */
    private val unmatched = mutableListOf<String>()
    @Volatile private var lastDoneOp = -1
    @Volatile private var lastDoneAt = 0L
    @Volatile private var lastTimedOutOp = -1
    @Volatile private var lastTimedOutAt = 0L
    /** Test hook: 1.0 = real timeouts. */
    @Volatile var timeoutScale = 1.0
    @Volatile var retryPauseMs = 250L
    var retriesUsed = 0; private set
    /** Set when the link is clearly not a working control link; nothing more is sent until reconnect. */
    @Volatile var linkBad: String? = null; private set
    var onLinkBad: ((String) -> Unit)? = null
    private var noReplyTimeouts = 0
    private var audioSeen = false

    private fun setLinkBad(msg: String) {
        if (linkBad != null) return
        linkBad = msg
        flag("LINK BAD: $msg")
        onLinkBad?.invoke(msg)
    }

    /** Per-connection reset (v0.2.1): counters, first-bytes note, framing buffer, bad-link state. Log and flags are kept. */
    fun resetConnection() {
        sent = 0; replied = 0; timeouts = 0; kissFrames = 0; controlFrames = 0; notifications = 0; unrecognized = 0
        retriesUsed = 0; noReplyTimeouts = 0; audioSeen = false; linkBad = null; firstBytesNote = null
        // v0.2.4: event subscriptions belong to one connection. v0.2.3 kept watching=true across reconnects, so the PTT test
        // never re-registered and the tester's 21:40 run saw no TX start/stop/VFO events at all.
        watching = false; eventsRegistered = emptySet()
        splitter.drain(); devInfo = null; devInfoHex = null; lastDoneOp = -1; lastTimedOutOp = -1
        replies.clear(); synchronized(unmatched) { unmatched.clear() }
        log("INFO", "new connection: counters reset")
        onCounts?.invoke()
    }

    /** v0.2.3 hooks: every KISS frame (nanoTime) and every HT-status event notification (nanoTime, raw cmd). */
    @Volatile var onKissFrame: ((Long) -> Unit)? = null
    @Volatile var onStatusEvent: ((Long, ByteArray) -> Unit)? = null
    @Volatile var showKissHex = false
    @Volatile var showExactGps = false

    // Results kept for the report / backup.
    var devInfo: DevInfo? = null; private set
    var devInfoHex: String? = null; private set
    var settingsHex: String? = null; private set
    val regions = sortedMapOf<Int, String>()
    val channels = sortedMapOf<Int, Channel>()
    var sent = 0; private set
    var replied = 0; private set
    var timeouts = 0; private set
    var kissFrames = 0; private set
    var controlFrames = 0; private set
    var notifications = 0; private set
    var lastSettingsBody: ByteArray? = null; private set
    var lastBssBody: ByteArray? = null; private set
    var lastStatusFrame: ByteArray? = null; private set
    /** Newest write-guard result (for the red banner / revert button). */
    @Volatile var lastGuard: GuardReport? = null; private set
    var onGuard: ((GuardReport) -> Unit)? = null
    /** Where the radio-menu Digital Mode flag lives, once learned by the finder (null = unknown). */
    @Volatile var learned: LearnedBit? = null
    @Volatile var watching = false; private set
    /** Called after every counted frame (for the live counters). */
    var onCounts: (() -> Unit)? = null
    var unrecognized = 0; private set
    var firstBytesNote: String? = null; private set

    fun log(kind: String, msg: String) {
        val l = "${tsFmt.format(Date())} $kind $msg"
        synchronized(lines) { lines += l }
        onLine(l)
    }
    private fun flag(msg: String) { synchronized(flags) { flags += msg }; log("FLAG", msg) }
    fun allLines(): List<String> = synchronized(lines) { lines.toList() }
    fun clear() { synchronized(lines) { lines.clear() }; synchronized(flags) { flags.clear() } }

    // ---------- RX ----------
    fun onBytes(buf: ByteArray, n: Int) {
        if (firstBytesNote == null && n > 0) {
            val kind = when {
                Sbc.looksLikeAudio(buf, n) -> "AUDIO stream (SBC), NOT the control link"
                buf.u8(0) == 0xC0 -> "KISS frame (KISS TNC is ON)"
                n > 1 && buf.u8(0) == 0xFF && buf.u8(1) == 0x01 -> "GAIA control frame"
                else -> "unknown"
            }
            firstBytesNote = "first bytes from radio: ${buf.copyOf(minOf(n, 4)).hex()} ($kind)"
            log("INFO", firstBytesNote!!)
        }
        if (!audioSeen && replied == 0 && Sbc.looksLikeAudio(buf, n)) {
            audioSeen = true
            setLinkBad("This is the radio's AUDIO stream (SBC, 7E 00 9C 71 ...), not the control link. Wrong channel or service: disconnect, power-cycle the radio, reconnect.")
        }
        for (item in splitter.feed(buf, n)) when (item) {
            is RxItem.Gaia -> onGaia(item)
            is RxItem.Kiss -> {
                kissFrames++
                onKissFrame?.invoke(System.nanoTime())
                noteUnmatched("KISS ${item.raw.size} B")
                log("RX-KISS", "${item.raw.size} B ${Kiss.describe(item.raw)}" + if (showKissHex) ": ${item.raw.hex()}" else "")
                onCounts?.invoke()
            }
            is RxItem.Junk -> { unrecognized++; noteUnmatched("junk ${item.raw.size} B"); flag("UNRECOGNIZED bytes (not GAIA, not KISS) ${item.raw.size} B: ${item.raw.take(64).toByteArray().hex()}") }
        }
    }

    private fun onGaia(g: RxItem.Gaia) {
        controlFrames++
        onCounts?.invoke()
        val c = g.cmd
        val op = g.op
        val hidePos = op == Proto.GET_POSITION && !showExactGps && c.size > 5
        val rawShown = if (hidePos) g.raw.copyOf(9).hex() + " … (${g.raw.size - 9} B position hidden)" else g.raw.hex()
        log("RX", "${Proto.name(op)}${if (g.isReply) " reply" else ""} group ${g.group}, ${g.raw.size} B: $rawShown")
        if (g.checksumFlag) flag("GAIA frame has checksum flag set (not seen in HTCommander captures)")
        if (g.group != Proto.GROUP_BASIC) { unrecognized++; flag("UNRECOGNIZED group ${g.group} op ${g.opRaw}"); return }
        if (!g.isReply) {
            when (op) {
                Proto.EVENT_NOTIFICATION -> {
                    notifications++
                    val t = if (c.size > 4) c.u8(4) else -1
                    noteUnmatched("event type $t ${Proto.NOTIFICATION_NAMES[t] ?: "?"}")
                    decodeInto(Decode.eventNotification(c))
                    if (t == 1 && c.size >= 7) { onStatusEvent?.invoke(System.nanoTime(), c); decodeInto(Decode.htStatus(c)) }
                    if (t == 6 && c.size >= 9) decodeInto(Decode.settings(c))
                }
                Proto.RX_DATA -> { noteUnmatched("RX_DATA"); log("NOTE", "RX_DATA (TNC fragment over control link), ${c.size - 4} B") }
                else -> { unrecognized++; noteUnmatched("unsolicited ${Proto.name(op)}"); flag("UNRECOGNIZED unsolicited ${Proto.name(op)} ($op) from radio") }
            }
            return
        }
        val now = System.currentTimeMillis()
        if (op != pendingOp) {
            when {
                op == lastDoneOp && now - lastDoneAt < 15_000 ->
                    log("NOTE", "extra reply for ${Proto.name(op)} after it already completed (ignored; the command finished on its first valid reply)")
                op == lastTimedOutOp && now - lastTimedOutAt < 60_000 ->
                    log("NOTE", "LATE reply for ${Proto.name(op)} that had already timed out (ignored, never used as a fresh read)")
                else -> {
                    unrecognized++
                    noteUnmatched("reply ${Proto.name(op)}")
                    flag("UNEXPECTED reply ${Proto.name(op)} ($op); waiting for ${if (pendingOp < 0) "nothing" else Proto.name(pendingOp)}")
                }
            }
            return
        }
        val okStatus = c.size > 4 && c.u8(4) == 0
        val matcher = pendingMatch
        if (c.size < 5) { noteUnmatched("reply ${Proto.name(op)} too short (${c.size} B)"); return }
        if (okStatus && matcher != null && !matcher(c)) {
            noteUnmatched("reply ${Proto.name(op)} for a different id (${c.copyOfRange(5, minOf(c.size, 8)).hex()}), not the one asked for")
            return
        }
        replies.offer(c)
    }

    private fun noteUnmatched(what: String) {
        if (pendingOp >= 0) synchronized(unmatched) { if (unmatched.size < 40) unmatched += what }
    }

    private fun decodeInto(d: Decoded) {
        d.lines.forEach { log("  =", it) }
        d.flags.forEach { flag(it) }
    }

    // ---------- TX ----------
    /**
     * Blocking; call from a worker thread. Returns the reply command (header+status+body) or null.
     * Done on the FIRST valid reply (matching op and, when [match] is given, matching id). A status of
     * IN_PROGRESS (7) is not final, so it keeps waiting for the real reply. Reads are retried up to
     * [retries] more times with longer waits (x1, x1.5, x2); writes are never blindly re-sent.
     * A timeout is logged only when no valid reply arrived at all, with the frames that did arrive.
     */
    fun request(op: Int, payload: ByteArray = ByteArray(0), label: String = Proto.name(op), timeoutMs: Long = 4000,
                controls: Boolean = false, expectReply: Boolean = true, retries: Int = -1,
                match: ((ByteArray) -> Boolean)? = null): ByteArray? {
        val frame = try { Proto.gaia(Proto.build(op, payload, controls = controls), controls) } catch (e: Proto.BlockedCommand) {
            flag("BLOCKED by safety guard: ${e.message}"); return null
        }
        linkBad?.let { log("SKIP", "$label not sent: link marked bad ($it)"); return null }
        if (controls && devInfo == null) { flag("BLOCKED: $label needs a successful Device info read first (writes stay disabled until then)"); return null }
        val maxRetry = if (retries >= 0) retries else if (expectReply && op in Proto.ALLOWED) 2 else 0
        for (attempt in 0..maxRetry) {
            if (attempt > 0 && linkBad != null) { log("SKIP", "$label: retries stopped, link marked bad"); return null }
            val waitMs = (timeoutMs * (1.0 + 0.5 * attempt) * timeoutScale).toLong().coerceAtLeast(20)
            replies.clear()
            synchronized(unmatched) { unmatched.clear() }
            pendingMatch = match
            pendingOp = op
            log("TX", "$label${if (attempt > 0) " (retry $attempt of $maxRetry, waiting ${waitMs} ms)" else ""}: ${frame.hex()}")
            sent++
            if (!write(frame)) { log("ERR", "not connected; nothing sent"); pendingOp = -1; pendingMatch = null; return null }
            var inProgress = 0
            var r: ByteArray? = null
            val deadline = System.currentTimeMillis() + waitMs
            while (true) {
                val left = deadline - System.currentTimeMillis()
                val x = if (left > 0) replies.poll(left, TimeUnit.MILLISECONDS) else replies.poll()
                if (x == null) break
                if (x.size > 4 && x.u8(4) == 7) { inProgress++; log("  =", "$label: status IN_PROGRESS, still waiting for the final reply"); continue }
                r = x; break
            }
            pendingOp = -1; pendingMatch = null
            if (r != null) {
                lastDoneOp = op; lastDoneAt = System.currentTimeMillis()
                replied++; noReplyTimeouts = 0
                if (attempt > 0) retriesUsed++
                val status = if (r.size > 4) r.u8(4) else -1
                if (status != 0) {
                    log("  =", "status $status ${Proto.statusName(status)}")
                    if (status !in 0..7) flag("UNRECOGNIZED status byte $status for $label")
                    return r
                }
                decodeReply(op, r)
                return r
            }
            // ---- nothing valid arrived in this attempt ----
            val others = synchronized(unmatched) { unmatched.toList() }
            val partial = splitter.pending()
            val kind = when {
                inProgress > 0 -> "PARTIAL-THEN-TIMEOUT (only IN_PROGRESS status arrived, never the final reply)"
                partial > 0 -> "PARTIAL-THEN-TIMEOUT ($partial B of an incomplete frame buffered, never completed)"
                else -> "no valid reply"
            }
            val last = attempt == maxRetry
            if (!expectReply) { log("INFO", "$label: no reply (none expected)"); return null }
            log(if (last) "TIMEOUT" else "RETRY", "$label: $kind in ${waitMs} ms (attempt ${attempt + 1}/${maxRetry + 1}); " +
                (if (others.isEmpty()) "no other frames arrived during the wait" else "${others.size} unmatched frame(s) during the wait: ${others.joinToString("; ")}") +
                (if (partial > 0) "; splitter holds ${partial} partial B: ${splitter.peek(24).hex()}" else ""))
            if (last) {
                timeouts++
                if (replied == 0) {
                    noReplyTimeouts++
                    if (audioSeen) setLinkBad("This is the radio's AUDIO stream, not the control link. Disconnect, power-cycle the radio, reconnect.")
                    else if (noReplyTimeouts >= 2 || (noReplyTimeouts >= 1 && (unrecognized > 0 || kissFrames > 0 && controlFrames == 0)))
                        setLinkBad("The radio gave no control reply to the first $noReplyTimeouts command(s)" + (if (unrecognized > 0 || kissFrames > 0) " and unknown framing arrived" else "") +
                            ". Wrong channel, another app holding the radio, or the radio is wedged/in a data mode. Sending stopped: close other radio apps, power-cycle the radio, then reconnect.")
                }
                lastTimedOutOp = op; lastTimedOutAt = System.currentTimeMillis()
                if (partial > 0) { val d = splitter.drain(); log("INFO", "dropped ${d.size} B of stale partial frame so the next frame parses cleanly") }
                return null
            }
            Thread.sleep((retryPauseMs * timeoutScale).toLong().coerceAtLeast(1))
        }
        return null
    }

    private fun decodeReply(op: Int, r: ByteArray) {
        when (op) {
            Proto.GET_DEV_INFO -> { val (d, dec) = Decode.devInfo(r); if (d != null) { devInfo = d; devInfoHex = r.copyOfRange(5, r.size).hex() }; decodeInto(dec) }
            Proto.GET_HT_STATUS -> { lastStatusFrame = r; decodeInto(Decode.htStatus(r)) }
            Proto.READ_SETTINGS -> { lastSettingsBody = r.copyOfRange(5, r.size); settingsHex = lastSettingsBody!!.hex(); decodeInto(Decode.settings(r)) }
            Proto.WRITE_SETTINGS -> log("  =", "write acknowledged (status 0)")
            Proto.WRITE_RF_CH -> decodeInto(Decode.writeChannelReply(r))
            Proto.REGISTER_NOTIFICATION, Proto.CANCEL_NOTIFICATION, Proto.SET_REGION -> log("  =", "ok")
            Proto.READ_STATUS -> decodeInto(Decode.battery(r))
            Proto.READ_RF_CH -> { val (ch, dec) = Decode.channel(r); if (ch != null) channels[ch.id] = ch; decodeInto(dec) }
            Proto.READ_REGION_NAME -> { val (p, dec) = Decode.regionName(r); if (p != null) regions[p.first] = p.second; decodeInto(dec) }
            Proto.READ_BSS_SETTINGS -> { lastBssBody = r.copyOfRange(5, r.size); decodeInto(Decode.bss(r)) }
            Proto.READ_FREQ_RANGE -> decodeInto(Decode.freqRange(r))
            Proto.GET_POSITION -> decodeInto(Decode.position(r))
            Proto.GET_APRS_PATH -> decodeInto(Decode.aprsPath(r))
            Proto.GET_VOLUME -> decodeInto(Decode.volume(r))
            else -> flag("no decoder for ${Proto.name(op)}")
        }
    }

    // ---------- canned reads ----------
    fun devInfoRead() = request(Proto.GET_DEV_INFO, byteArrayOf(3), "GET_DEV_INFO [3]")
    fun status() = request(Proto.GET_HT_STATUS)
    fun settings() = request(Proto.READ_SETTINGS)
    fun battery(type: Int) = request(Proto.READ_STATUS, byteArrayOf(0, type.toByte()),
        "READ_STATUS type $type (${listOf("?", "level", "voltage", "rcLevel", "percent").getOrElse(type) { "?" }})",
        match = { it.size >= 7 && it.u16(5) == type })
    fun volume() = request(Proto.GET_VOLUME)
    fun freqRange() = request(Proto.READ_FREQ_RANGE)
    fun aprsPath() = request(Proto.GET_APRS_PATH)
    fun position() = request(Proto.GET_POSITION, timeoutMs = 5000, retries = 1)
    fun bss(withArg: Boolean) = if (withArg) request(Proto.READ_BSS_SETTINGS, byteArrayOf(2), "READ_BSS_SETTINGS [2] (benlink form)")
        else request(Proto.READ_BSS_SETTINGS, ByteArray(0), "READ_BSS_SETTINGS [] (HTCommander form)")
    fun channel(id: Int, retries: Int = 1): ByteArray? {
        var r: ByteArray? = null
        r = request(Proto.READ_RF_CH, byteArrayOf(id.toByte()), "READ_RF_CH $id", 3000, retries = retries + 1,
            match = { it.size >= 6 && it.u8(5) == id })
        return r
    }
    fun regionNames(): Int {
        val n = devInfo?.regionCount?.takeIf { it in 1..63 } ?: run { log("INFO", "region count unknown (run Device info first); trying 6"); 6 }
        for (i in 0 until n) request(Proto.READ_REGION_NAME, byteArrayOf(i.toByte()), "READ_REGION_NAME $i", 3000, match = { it.size >= 6 && it.u8(5) == i })
        return n
    }
    fun allChannels(stop: () -> Boolean): Int {
        val n = devInfo?.channelCount?.takeIf { it in 1..255 } ?: run { flag("channel count unknown (Device info not read or 0); reading 0..31 only"); 32 }
        log("INFO", "reading $n channels one at a time")
        var ok = 0
        for (i in 0 until n) { if (stop()) { log("INFO", "stopped at channel $i"); break }; if (channel(i) != null) ok++ }
        log("INFO", "channel read done: $ok/$n replied, ${channels.values.count { it.configured }} programmed")
        return ok
    }
    fun safeSet() {
        devInfoRead(); status(); settings(); battery(4); battery(2); volume(); freqRange()
        regionNames(); bss(true); aprsPath(); position()
    }

    // ---------- live watch (listen only, never transmits) ----------
    /** Event types registered on THIS connection (cleared by [resetConnection]). */
    @Volatile var eventsRegistered: Set<Int> = emptySet(); private set

    /** Subscribe to [types] (allowed event types only) once per connection, with a short wait because the radio often does not reply. */
    fun registerEvents(types: List<Int>) {
        for (t in types) {
            if (t in eventsRegistered) continue
            request(Proto.REGISTER_NOTIFICATION, byteArrayOf(t.toByte()), "REGISTER_NOTIFICATION [$t]", 500, expectReply = false, retries = 0)
            eventsRegistered = eventsRegistered + t
        }
    }

    fun watch(on: Boolean) {
        val types = byteArrayOf(1, 5, 6, 14) // htStatus, htCh, htSettings, freqModeStatus
        if (on) {
            watching = true
            log("WATCH", "live watch ON: subscribing to events ${types.toList()} and logging every KISS + control frame")
            for (t in types) request(Proto.REGISTER_NOTIFICATION, byteArrayOf(t), "REGISTER_NOTIFICATION [$t]", 1200, expectReply = false, retries = 0)
            eventsRegistered = eventsRegistered + types.map { it.toInt() }
        } else {
            for (t in types) request(Proto.CANCEL_NOTIFICATION, byteArrayOf(t), "CANCEL_NOTIFICATION [$t]", 1200, expectReply = false)
            watching = false; eventsRegistered = emptySet()
            log("WATCH", "live watch OFF (KISS $kissFrames, control $controlFrames, notifications $notifications)")
        }
    }

    // ---------- controls (writes; only with Enable controls ON) ----------
    /** One settings read, no stability check. Null if it failed or the length is not one we know how to edit. */
    fun freshSettings(): ByteArray? {
        lastSettingsBody = null
        val r = settings() ?: return null
        if (r.size < 5 || r.u8(4) != 0) return null
        val b = lastSettingsBody ?: return null
        if (b.size !in Proto.SETTINGS_BODY_LENGTHS) { flag("settings body ${b.size} B not in ${Proto.SETTINGS_BODY_LENGTHS}: controls refused"); return null }
        return b
    }

    /**
     * v0.2.1: the block we edit must be current. Two reads in a row have to be byte-identical (a late or
     * stale reply, or a radio that is still changing, fails this and nothing is written).
     */
    fun stableSettings(): ByteArray? {
        val a = freshSettings() ?: return null
        Thread.sleep((300 * timeoutScale).toLong().coerceAtLeast(1))
        val b = freshSettings() ?: return null
        if (a.contentEquals(b)) return b
        log("WARNING", "settings differed between two back-to-back reads (${Controls.diffText(a, b)}); reading once more")
        Thread.sleep((500 * timeoutScale).toLong().coerceAtLeast(1))
        val c = freshSettings() ?: return null
        return if (b.contentEquals(c)) c else { flag("settings keep changing between reads; write refused"); null }
    }

    fun readBss(): ByteArray? {
        lastBssBody = null
        val r = request(Proto.READ_BSS_SETTINGS, byteArrayOf(2), "READ_BSS_SETTINGS [2] (guard snapshot)") ?: return null
        return if (r.size > 4 && r.u8(4) == 0) lastBssBody else null
    }

    /** Everything the write guard compares: settings block, BSS block (never written by this app) and the learned digital-mode state. */
    class Snap(val settings: ByteArray?, val bss: ByteArray?, val digitalOn: Boolean?)

    fun snapshot(): Snap {
        val st = freshSettings()
        val bss = readBss()
        return Snap(st, bss, learned?.isOn(st, bss))
    }

    /** Read settings + BSS as the "Digital Mode finder" capture (stable settings read). */
    fun capture(): Snap? {
        val st = stableSettings() ?: return null
        val bss = readBss()
        return Snap(st, bss, learned?.isOn(st, bss))
    }

    data class GuardReport(val label: String, val before: Snap, val afterSettings: ByteArray?, val afterBss: ByteArray?,
                           val changes: List<SettingsMap.Change>, val warnings: List<String>, val note: String?) {
        val ok get() = warnings.isEmpty()
        val canRevert get() = before.settings != null && afterSettings != null && !before.settings.contentEquals(afterSettings)
    }

    /**
     * Compare the radio before and after a write, byte by byte, with decoded names. Anything that changed and is
     * not in [intended] is logged as a WARNING (red in the UI). Reads again after a short settle time to catch
     * changes the radio applies late. [note] is added to the report.
     */
    fun guardCheck(label: String, before: Snap, intended: Set<String>, note: String? = null,
                   expectedInformational: Set<String> = emptySet()): GuardReport {
        Thread.sleep((900 * timeoutScale).toLong().coerceAtLeast(1))
        val afterS = freshSettings()
        val afterB = readBss()
        val warnings = mutableListOf<String>()
        val changes = mutableListOf<SettingsMap.Change>()
        if (before.settings != null && afterS != null) {
            changes += SettingsMap.diffSettings(before.settings, afterS)
            changes.filter { it.name in expectedInformational }.forEach {
                log("INFO", "$label: expected after group switch: ${it.name} ${it.oldText} → ${it.newText}")
            }
            changes.filter { it.name !in intended && it.name !in expectedInformational }.forEach { warnings += "settings ${it.name} changed ${it.oldText} → ${it.newText}" }
        } else warnings += "could not compare settings (${if (before.settings == null) "no pre-write snapshot" else "post-write read failed"})"
        if (before.bss != null && afterB != null) {
            val bc = SettingsMap.diffBss(before.bss, afterB)
            changes += bc
            bc.filter { it.name in intended || it.name in expectedInformational }.forEach {
                log("INFO", "$label: expected BSS change: ${it.name} ${it.oldText} → ${it.newText}")
            }
            bc.filter { it.name !in intended && it.name !in expectedInformational }.forEach { warnings += "BSS (beacon/digital block) ${it.name} changed ${it.oldText} → ${it.newText}" }
        } else if (before.bss == null || afterB == null) log("NOTE", "guard: BSS block not compared (${if (before.bss == null) "pre-write" else "post-write"} read failed)")
        val dBefore = before.digitalOn; val dAfter = learned?.isOn(afterS, afterB)
        if (dBefore != null && dAfter != null && dBefore != dAfter)
            warnings += "DIGITAL MODE changed ${if (dBefore) "ON" else "OFF"} → ${if (dAfter) "ON" else "OFF"} (learned bit ${learned?.describe()})"
        val rep = GuardReport(label, before, afterS, afterB, changes, warnings, note)
        warnings.forEach { log("WARNING", "$label: UNINTENDED CHANGE: $it") }
        if (warnings.isEmpty()) log("GUARD", "$label: only the intended field changed (${changes.joinToString { it.toString() }.ifEmpty { "nothing" }}); BSS ${if (afterB != null && before.bss != null) "unchanged" else "not compared"}")
        lastGuard = rep
        onGuard?.invoke(rep)
        return rep
    }

    /**
     * Read-modify-write one field. [backup] must save a backup and return true before anything is written.
     * [intended] = names of the settings fields this edit may change; anything else that changes is a WARNING.
     * Returns PASS/FAIL text.
     */
    fun editSettings(label: String, intended: Set<String>, backup: (ByteArray) -> Boolean, edit: (ByteArray) -> ByteArray): String {
        val old = stableSettings() ?: return "FAIL $label: could not get a stable settings read (nothing written)"
        val new = edit(old)
        Controls.checkAllowedDiff(old, new)?.let { flag("REFUSED $label: $it"); return "FAIL $label: refused ($it), nothing written" }
        if (old.contentEquals(new)) return "PASS $label: already set, nothing written"
        if (!backup(old)) return "FAIL $label: backup failed, nothing written"
        val snap = Snap(old, readBss(), learned?.isOn(old, lastBssBody))
        log("CTRL", "$label: ${Controls.summary(old)} → ${Controls.summary(new)} (${Controls.diffText(old, new)})")
        val res = writeAndVerify(label, new, old)
        val g = guardCheck(label, snap, intended)
        return res + if (g.ok) " | guard OK" else " | WARNING: ${g.warnings.size} unintended change(s): ${g.warnings.joinToString("; ")}"
    }

    /** Current group/region from the last HT status, or a fresh status read. */
    fun currentRegion(refresh: Boolean = false): Int? {
        if (refresh || lastStatusFrame == null) status()
        return Decode.currentRegion(lastStatusFrame)
    }

    fun restoreSettings(saved: ByteArray, backup: (ByteArray) -> Boolean, label: String = "restore", savedRegion: Int? = null): String {
        val cur = stableSettings() ?: return "FAIL $label: could not get a stable settings read (nothing written)"
        if (cur.size != saved.size) return "FAIL $label: saved block is ${saved.size} B, radio now ${cur.size} B (nothing written)"
        if (saved.size !in Proto.SETTINGS_BODY_LENGTHS) return "FAIL $label: block length ${saved.size} not one we write (nothing written)"
        val nowRegion = currentRegion(refresh = true)
        val settingsAlready = cur.contentEquals(saved)
        val regionAlready = savedRegion == null || nowRegion == savedRegion
        if (settingsAlready && regionAlready) return "PASS $label: radio already matches the saved settings" + (savedRegion?.let { " and group $it" } ?: "")
        if (!backup(cur)) return "FAIL $label: backup of current state failed, nothing written"
        val snap = Snap(cur, readBss(), learned?.isOn(cur, lastBssBody))
        val parts = mutableListOf<String>()
        // v0.2.1 bug: restore wrote settings only, so the group stayed at 1. SET_REGION first, then channels/scan/dual.
        if (savedRegion != null) {
            if (nowRegion == savedRegion) {
                log("CTRL", "$label: group already $savedRegion; SET_REGION skipped")
                parts += "group already $savedRegion"
            } else {
                log("CTRL", "$label: SET_REGION $savedRegion first (radio is currently group ${nowRegion ?: "?"})")
                request(Proto.SET_REGION, byteArrayOf(savedRegion.toByte()), "SET_REGION $savedRegion ($label)", 1500, controls = true, expectReply = false, retries = 0)
                Thread.sleep((800 * timeoutScale).toLong().coerceAtLeast(1))
                val got = currentRegion(refresh = true)
                if (got != savedRegion) return "FAIL $label: SET_REGION did not take (radio reports group ${got ?: "?"}, wanted $savedRegion); settings were not written"
                parts += "SET_REGION $savedRegion OK"
            }
        } else {
            log("INFO", "$label: backup has no saved group (older file); only the settings block will be restored. Check the radio's group after.")
            parts += "no saved group in backup"
        }
        val res = if (settingsAlready) {
            log("CTRL", "$label: settings already match; only the group was restored")
            "PASS $label: settings already matched"
        } else {
            // After SET_REGION the radio may have rewritten channel A/B / scan, so re-read before the settings write.
            val afterRegion = stableSettings() ?: return "FAIL $label: could not re-read settings after SET_REGION (settings not written)"
            log("CTRL", "$label: ${Controls.summary(afterRegion)} → ${Controls.summary(saved)} (${Controls.diffText(afterRegion, saved)})")
            writeAndVerify(label, saved, afterRegion)
        }
        parts += res
        val intended = SettingsMap.diffSettings(snap.settings ?: cur, saved).map { it.name }.toSet()
        val g = guardCheck(label, snap, intended, note = "restore: SET_REGION first, then settings",
            expectedInformational = SettingsMap.REGION_EXPECTED)
        val regionBack = currentRegion(refresh = true)
        val regionNote = when {
            savedRegion == null -> "group not in backup (now ${regionBack ?: "?"})"
            regionBack == savedRegion -> "group $savedRegion verified"
            else -> "FAIL group: radio reports ${regionBack ?: "?"}, wanted $savedRegion"
        }
        parts += regionNote
        val regionFail = savedRegion != null && regionBack != savedRegion
        return (if (regionFail) "FAIL" else if (res.startsWith("PASS")) "PASS" else res.substringBefore(":")) +
            " $label: ${parts.joinToString(" | ")}" +
            if (g.ok) " | guard OK" else " | WARNING: ${g.warnings.joinToString("; ")}"
    }

    /**
     * Logs the full write: the radio's current block (hex, length), the bytes sent (hex, length), a length check
     * against a fresh read taken immediately before sending, the radio's reply and its decoded status code,
     * and the read-back. [expectedCurrent] is the block the edit was based on; if the radio no longer matches it
     * (it changed in between, or the earlier read was stale) nothing is sent.
     */
    private fun writeAndVerify(label: String, body: ByteArray, expectedCurrent: ByteArray): String {
        val pre = freshSettings() ?: return "FAIL $label: pre-write read failed (nothing written)"
        log("WRITE", "$label: radio now ${pre.size} B: ${pre.hex()}")
        log("WRITE", "$label: will send ${body.size} B: ${body.hex()}")
        if (pre.size != body.size) {
            log("WARNING", "$label: WRITE LENGTH MISMATCH, radio block is ${pre.size} B but the write is ${body.size} B; nothing sent")
            return "FAIL $label: write length ${body.size} B != fresh read ${pre.size} B (nothing written)"
        }
        log("WRITE", "$label: length check OK (${body.size} B = fresh read ${pre.size} B)")
        if (!pre.contentEquals(expectedCurrent)) {
            log("WARNING", "$label: radio changed since the edit was built (${Controls.diffText(expectedCurrent, pre)} ${SettingsMap.diffSettings(expectedCurrent, pre).joinToString { it.toString() }}); nothing sent")
            return "FAIL $label: radio settings changed during the edit; nothing written, try again"
        }
        val r = request(Proto.WRITE_SETTINGS, body, "WRITE_SETTINGS ($label)", 1500, controls = true, expectReply = false, retries = 0)
        if (r == null) log("WRITE", "$label: no reply frame to the write within 1.5 s (this firmware may not reply; judged by read-back)")
        else {
            val st = if (r.size > 4) r.u8(4) else -1
            log("WRITE", "$label: reply ${r.size} B: ${r.hex()}; status $st ${Proto.statusName(st)}")
            if (st != 0) return "FAIL $label: radio refused the write (status $st ${Proto.statusName(st)}; sent ${body.size} B, radio block ${pre.size} B)"
        }
        Thread.sleep((400 * timeoutScale).toLong().coerceAtLeast(1))
        val back = stableSettings() ?: return "FAIL $label: read-back failed (state unknown; use Restore)"
        log("WRITE", "$label: read-back ${back.size} B: ${back.hex()}")
        return if (back.contentEquals(body)) "PASS $label: read-back matches (${Controls.summary(back)})"
        else "FAIL $label: read-back differs (${Controls.diffText(body, back)}; ${SettingsMap.diffSettings(body, back).joinToString { it.toString() }})"
    }

    fun setRegion(region: Int, backup: (ByteArray) -> Boolean): String {
        val n = devInfo?.regionCount ?: return "FAIL set group: read Device info first"
        if (region !in 0 until n) return "FAIL set group: $region not in 0..${n - 1}"
        val cur = stableSettings() ?: return "FAIL set group: could not get a stable settings read (nothing written)"
        if (!backup(cur)) return "FAIL set group: backup failed, nothing written"
        val snap = Snap(cur, readBss(), learned?.isOn(cur, lastBssBody))
        request(Proto.SET_REGION, byteArrayOf(region.toByte()), "SET_REGION $region", 1500, controls = true, expectReply = false, retries = 0)
        Thread.sleep((800 * timeoutScale).toLong().coerceAtLeast(1))
        val st = status()
        val res = if (st == null) "FAIL set group: status read-back failed"
        else if (st.size < 9) "FAIL set group: status too short to show the region"
        else {
            val now = ((st.u8(7) and 0x0F) shl 2) + (st.u8(8) shr 6)
            if (now == region) "PASS set group: radio reports group $now" else "FAIL set group: radio reports group $now, wanted $region"
        }
        // A group switch should not rewrite settings or beacon bytes; channel A/B may follow the new group, so those are called out but still shown.
        val g = guardCheck("set group $region", snap, emptySet(), note = "channel A/B and scan may change with a group switch", expectedInformational = SettingsMap.REGION_EXPECTED)
        return res + if (g.ok) " | guard OK" else " | WARNING: ${g.warnings.joinToString("; ")}"
    }

    /**
     * Read BSS, and if Digital Mode is on (body byte 1 bit 0x10 / should_share_location), write the
     * same block back with only that bit cleared. Nothing else is changed. Read back and report
     * PASS / already-off / FAIL plus a full BSS hex diff.
     */
    fun digitalModeOff(label: String = "digital mode off"): String {
        val old = readBss() ?: return "FAIL $label: could not read BSS (nothing written)"
        log("WRITE", "$label: BSS now ${old.size} B: ${old.hex()}")
        if (!Proto.digitalModeOn(old)) {
            log("CTRL", "$label: already off (BSS byte 1 bit 0x10 / should_share_location is clear); nothing written")
            return "PASS $label: already off"
        }
        val new = try { Proto.prepareBssDigitalOff(old) } catch (e: Proto.BlockedCommand) {
            return "FAIL $label: refused (${e.message}); nothing written"
        }
        log("WRITE", "$label: will send ${new.size} B: ${new.hex()}")
        log("WRITE", "$label: planned diff ${Controls.diffText(old, new)} (only should_share_location / Digital Mode may change)")
        if (old.size != new.size) { Proto.clearAllowedBssWrite(); return "FAIL $label: length mismatch ${old.size} vs ${new.size} (nothing written)" }
        val r = try { request(Proto.WRITE_BSS_SETTINGS, new, "WRITE_BSS_SETTINGS ($label)", 1500, controls = true, expectReply = false, retries = 0) }
            finally { Proto.clearAllowedBssWrite() }
        if (r == null) log("WRITE", "$label: no reply frame to the write within 1.5 s (judged by read-back)")
        else {
            val st = if (r.size > 4) r.u8(4) else -1
            log("WRITE", "$label: reply ${r.size} B: ${r.hex()}; status $st ${Proto.statusName(st)}")
            if (st != 0) return "FAIL $label: radio refused the write (status $st ${Proto.statusName(st)})"
        }
        Thread.sleep((400 * timeoutScale).toLong().coerceAtLeast(1))
        val back = readBss() ?: return "FAIL $label: read-back failed (state unknown)"
        log("WRITE", "$label: read-back ${back.size} B: ${back.hex()}")
        val diff = SettingsMap.diffBss(old, back)
        log("WRITE", "$label: BSS before/after: ${if (diff.isEmpty()) "identical" else diff.joinToString { it.toString() }}")
        val extras = diff.filter { it.name != "should_share_location" }
        return when {
            !Proto.digitalModeOn(back) && extras.isEmpty() ->
                "PASS $label: Digital Mode is now OFF (should_share_location cleared); ${Controls.diffText(old, back)}"
            !Proto.digitalModeOn(back) ->
                "FAIL $label: Digital Mode is OFF but other BSS bytes also changed (${extras.joinToString { it.toString() }})"
            else ->
                "FAIL $label: Digital Mode still ON after write (${Controls.diffText(new, back)}; ${diff.joinToString { it.toString() }})"
        }
    }

    // ---------- v0.2.3: PTT test helpers (side B) ----------
    /**
     * Select VFO side [side] (1 = A, 2 = B): one fresh settings read, refuse if anything but the double_channel bits differs
     * from [baseline] (the armed state), write the block with only those bits changed. No backup, no guard (speed; the
     * armed baseline is the guard). Returns the reply status (0 = ok), or a negative number: -1 no fresh read, -2 baseline
     * mismatch, -3 no reply frame. [t] receives nanoTime at send and at reply.
     */
    fun selectVfo(side: Int, baseline: ByteArray, label: String, t: LongArray? = null): Int {
        val cur = freshSettings() ?: run { log("PTT", "$label: could not read settings (nothing written)"); return -1 }
        Controls.onlyVfoDiffers(baseline, cur)?.let { log("WARNING", "$label: REFUSED, $it (nothing written)"); return -2 }
        val new = Controls.selectVfo(cur, side)
        Controls.checkAllowedDiff(cur, new)?.let { log("WARNING", "$label: REFUSED, $it"); return -2 }
        if (cur.contentEquals(new)) { log("PTT", "$label: already on side ${if (side == 1) "A" else "B"}"); return 0 }
        t?.set(0, System.nanoTime())
        val r = request(Proto.WRITE_SETTINGS, new, "WRITE_SETTINGS ($label)", 1500, controls = true, expectReply = false, retries = 0)
        t?.set(1, System.nanoTime())
        if (r == null) { log("PTT", "$label: no reply frame within 1.5 s"); return -3 }
        return if (r.size > 4) r.u8(4) else -3
    }

    // ---------- v0.2.3: gated channel-memory write test ----------
    private fun chBody(id: Int): ByteArray? {
        val r = channel(id, retries = 2) ?: return null
        if (r.size < 5 || r.u8(4) != 0) return null
        return r.copyOfRange(5, r.size)
    }

    /**
     * Writes ONE test preset into a spare, empty slot, reads it back, then puts the slot back exactly as it was.
     * Never touches A/B or any non-empty channel; the test record copies a programmed channel (frequency already on the
     * radio) with the name PROBETEST and TX DISABLED. [backup] must save a full backup first. Returns PASS/FAIL text.
     */
    fun channelWriteTest(backup: (ByteArray) -> Boolean): String {
        val n = devInfo?.channelCount?.takeIf { it in 1..250 } ?: return "FAIL channel write test: read Device info first"
        val cur = stableSettings() ?: return "FAIL channel write test: could not get a stable settings read (nothing written)"
        val inUse = setOf(Controls.channelA(cur), Controls.channelB(cur))
        if (channels.size < n) { log("INFO", "channel write test: reading all $n channels first"); allChannels { false } }
        // pick the spare slot: highest empty, not in use. Re-read it fresh before trusting it.
        val candidates = channels.values.filter { it.id in 0 until n && !it.configured && it.name.isBlank() && it.id !in inUse }.map { it.id }.sortedDescending()
        if (candidates.isEmpty()) return "FAIL channel write test: no spare empty channel slot found (nothing written). Clear one channel in the radio's menu, or run Read all channels first."
        var slot = -1; var orig: ByteArray? = null
        for (c in candidates.take(3)) {
            val b = chBody(c) ?: continue
            val (ch, _) = Decode.channel(ByteArray(5) + b)
            if (ch != null && !ch.configured && ch.name.isBlank()) { slot = c; orig = b; break }
        }
        val original = orig ?: return "FAIL channel write test: could not confirm an empty slot by a fresh read (nothing written)"
        if (original.size != Proto.CHANNEL_BODY_LEN) {
            log("WARNING", "channel write test: this radio's channel record is ${original.size} B, the documented write format is ${Proto.CHANNEL_BODY_LEN} B: ${original.hex()}")
            return "FAIL channel write test: record is ${original.size} B, not ${Proto.CHANNEL_BODY_LEN} B; refusing to write (nothing written). Send this log to the developer."
        }
        val src = channels.values.filter { it.configured && it.id != slot && it.id in inUse }.minByOrNull { it.id }
            ?: channels.values.firstOrNull { it.configured && it.id != slot }
            ?: return "FAIL channel write test: no programmed channel to copy a test preset from (nothing written)"
        val srcBody = chBody(src.id) ?: return "FAIL channel write test: could not read the source channel ${src.id}"
        if (srcBody.size != Proto.CHANNEL_BODY_LEN) return "FAIL channel write test: source record is ${srcBody.size} B (nothing written)"
        val test = srcBody.copyOf().also {
            it[0] = slot.toByte()
            for (i in 0 until 10) it[Proto.CHANNEL_NAME_AT + i] = if (i < 9) "PROBETEST"[i].code.toByte() else 0
            it[Proto.CHANNEL_FLAGS_AT] = (it[Proto.CHANNEL_FLAGS_AT].toInt() or Proto.CHANNEL_TX_DISABLE).toByte()
        }
        val region = currentRegion(refresh = true)
        if (!backup(cur)) return "FAIL channel write test: backup failed, nothing written"
        log("CHWRITE", "slot $slot (empty, 0-based; shown as ${slot + 1} on the radio), group ${region ?: "?"}, original record ${original.hex()}")
        log("CHWRITE", "test preset = copy of channel ${src.id} '${src.name}' RX ${src.rxHz} TX ${src.txHz}, name PROBETEST, TX DISABLED: ${test.hex()}")
        val neighbours = listOf(slot - 1, slot + 1).filter { it in 0 until n }.mapNotNull { id -> chBody(id)?.let { id to it.hex() } }.toMap()
        fun write(what: String, rec: ByteArray): String? {
            val sent = try { Proto.prepareChannelWrite(slot, rec, setOf(slot), n, inUse) } catch (e: Proto.BlockedCommand) { Proto.clearAllowedChannelWrite(); return "refused (${e.message})" }
            val t0 = System.currentTimeMillis()
            val r = try { request(Proto.WRITE_RF_CH, sent, "WRITE_RF_CH slot $slot ($what)", 2000, controls = true, expectReply = false, retries = 0) } finally { Proto.clearAllowedChannelWrite() }
            val st = r?.let { if (it.size > 4) it.u8(4) else -1 }
            log("CHWRITE", "$what: ${sent.size} B sent; ${if (r == null) "no reply frame in 2 s (judged by read-back)" else "reply ${r.hex()} status $st ${Proto.statusName(st!!)}"}; ${System.currentTimeMillis() - t0} ms")
            if (st != null && st != 0) return "radio refused ($st ${Proto.statusName(st)})"
            return null
        }
        write("test preset", test)?.let { return "FAIL channel write test: $it; slot $slot not changed as far as known" }
        Thread.sleep((500 * timeoutScale).toLong().coerceAtLeast(1))
        val back = chBody(slot)
        val wrote = back != null && back.contentEquals(test)
        log("CHWRITE", "read-back ${back?.hex() ?: "FAILED"}; ${if (wrote) "identical to what was sent" else "DIFFERS from what was sent: ${back?.let { diffBytes(test, it) } ?: "no read"}"}")
        // restore in all cases
        var restored = false; var restoreNote = ""
        for (attempt in 1..2) {
            val e = write("restore original (attempt $attempt)", original)
            if (e != null) { restoreNote = e; continue }
            Thread.sleep((500 * timeoutScale).toLong().coerceAtLeast(1))
            val rb = chBody(slot)
            restored = rb != null && rb.contentEquals(original)
            log("CHWRITE", "restore read-back ${rb?.hex() ?: "FAILED"}; ${if (restored) "identical to the original empty record" else "DIFFERS from the original: ${rb?.let { diffBytes(original, it) } ?: "no read"}"}")
            if (restored) break
        }
        val after = freshSettings()
        val settingsSame = after != null && after.contentEquals(cur)
        val nbSame = neighbours.all { (id, hex) -> chBody(id)?.hex() == hex }
        log("CHWRITE", "after: settings ${if (settingsSame) "unchanged" else "CHANGED ${after?.let { Controls.diffText(cur, it) }}"}, neighbour slots ${neighbours.keys} ${if (nbSame) "unchanged" else "CHANGED"}")
        if (!restored) log("WARNING", "CHANNEL WRITE TEST: slot $slot (radio shows ${slot + 1}) may still hold PROBETEST. Delete it in the radio menu, or restore from the backup (Restore). $restoreNote")
        val verdict = if (wrote && restored && settingsSame && nbSame) "PASS" else "FAIL"
        return "$verdict channel write test: slot $slot write read-back ${if (wrote) "matches" else "DIFFERS"}, restore ${if (restored) "verified" else "NOT verified"}, settings ${if (settingsSame) "unchanged" else "changed"}, neighbours ${if (nbSame) "unchanged" else "changed"}"
    }

    private fun diffBytes(a: ByteArray, b: ByteArray): String =
        if (a.size != b.size) "length ${a.size} vs ${b.size}" else a.indices.filter { a[it] != b[it] }.joinToString { "byte %d: %02X→%02X".format(it, a[it].toInt() and 0xFF, b[it].toInt() and 0xFF) }.ifEmpty { "identical" }
}
