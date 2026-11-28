package com.noharbor.uvprobe

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Bluetooth Classic SPP link, adapted from Radio Chat's KissBluetoothTransport / ConnectMethod
 * (same UUID and fallback order: SDP secure, SDP insecure, fixed RFCOMM channels). HTCommander's
 * Android build opens its GAIA control channel on this same SPP UUID.
 */
class Link(private val log: (String) -> Unit, private val onBytes: (ByteArray, Int) -> Unit, private val onDrop: () -> Unit) {
    sealed class Method(val label: String) {
        data object SdpSecure : Method("secure SPP UUID")
        data object SdpInsecure : Method("insecure SPP UUID")
        data class Ch(val ch: Int, val secure: Boolean) : Method("${if (secure) "secure" else "insecure"} RFCOMM channel $ch")
        override fun toString() = label
    }

    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var stopped = false
    var method: Method? = null; private set
    val connected get() = out != null

    /**
     * v0.2.1 order follows HTCommander's Android plugin: last good channel for this radio, then the control (SPP 0x1101)
     * service resolved by UUID via SDP (insecure first, then secure), then fixed RFCOMM channels 1..12, then secure 1.
     * Channels already seen carrying the AUDIO stream are skipped. Every candidate is verified (see [verify]) before it is kept.
     */
    fun plan(addr: String = ""): List<Method> {
        val good = lastGood[addr]
        return listOfNotNull(good?.let { Method.Ch(it, false) }) + listOf(Method.SdpInsecure, Method.SdpSecure) +
            (listOf(1, 4, 2, 3, 5, 6, 7, 8, 9, 10, 11, 12)).filter { it != good }.map { Method.Ch(it, false) } + listOf(Method.Ch(1, true))
    }

    sealed class Verdict(val text: String) {
        class Gaia(val ms: Long) : Verdict("control link: GET_DEV_INFO reply in $ms ms")
        class Audio(detail: String) : Verdict("this is the radio's AUDIO stream, not the control link ($detail)")
        class Unknown(detail: String) : Verdict("unknown framing, not GAIA ($detail)")
        data object Silent : Verdict("no reply to 2x GET_DEV_INFO in 4 s (not audio)")
    }

    /** Raw bytes seen while verifying (for the log). */
    @Volatile var verifyNote: String? = null

    /**
     * Without sending anything first, listen 700 ms: audio streams start by themselves. Only when the stream is not audio
     * is a single GET_DEV_INFO sent (never write into an audio link: it also carries transmit audio).
     */
    private fun verify(s: BluetoothSocket, hello: ByteArray): Verdict {
        val input = s.inputStream; val out = s.outputStream
        val sp = StreamSplitter(); val seen = java.io.ByteArrayOutputStream()
        val buf = ByteArray(2048)
        fun pump(untilMs: Long, t0: Long): Verdict? {
            while (System.currentTimeMillis() < untilMs) {
                val av = input.available()
                if (av > 0) {
                    val n = input.read(buf, 0, minOf(av, buf.size)); if (n <= 0) break
                    seen.write(buf, 0, n)
                    if (Sbc.looksLikeAudio(buf, n) || Sbc.looksLikeAudio(seen.toByteArray().takeLast(4096).toByteArray())) return Verdict.Audio("first bytes ${seen.toByteArray().copyOf(minOf(8, seen.size())).hex()}")
                    for (it in sp.feed(buf, n)) {
                        if (it is RxItem.Gaia && it.isReply && it.op == Proto.GET_DEV_INFO) return Verdict.Gaia(System.currentTimeMillis() - t0)
                        if (it is RxItem.Junk && it.raw.size >= 48) return Verdict.Unknown("${it.raw.size} B: ${it.raw.take(12).toByteArray().hex()}")
                    }
                } else Thread.sleep(25)
            }
            return null
        }
        pump(System.currentTimeMillis() + 700, 0)?.let { return it }
        out.write(hello); out.flush()
        val t0 = System.currentTimeMillis()
        pump(t0 + 1500, t0)?.let { return it }
        out.write(hello); out.flush()   // some firmware drops the first bytes right after connect; GET_DEV_INFO is read-only
        pump(t0 + 4000, t0)?.let { return it }
        return Verdict.Silent
    }

    /** Blocking. Call from a worker thread. */
    @SuppressLint("MissingPermission")
    fun connect(dev: BluetoothDevice, hello: ByteArray): Boolean {
        stopped = false
        runCatching { dev.javaClass; android.bluetooth.BluetoothAdapter.getDefaultAdapter()?.cancelDiscovery() }
        var silentFallback: Method? = null
        val addr = dev.address ?: ""
        for (m in plan(addr)) {
            if (m is Method.Ch && m.ch in audioChannels.getOrPut(addr) { mutableSetOf() }) { log("skip $m (seen carrying the audio stream)"); continue }
            if (stopped) return false
            val t0 = System.currentTimeMillis()
            try {
                val s = createSocket(dev, m)
                val watchdog = Thread { try { Thread.sleep(if (m is Method.Ch) 6000 else 10000); if (out == null) runCatching { s.close() } } catch (_: InterruptedException) {} }
                watchdog.start()
                s.connect()
                watchdog.interrupt()
                log("opened $m in ${System.currentTimeMillis() - t0} ms; verifying it is the control link")
                val v = try { verify(s, hello) } catch (e: IOException) { Verdict.Unknown("read error ${e.message}") }
                log("verify $m: ${v.text}")
                if (v is Verdict.Audio || v is Verdict.Unknown) {
                    if (v is Verdict.Audio && m is Method.Ch) audioChannels.getOrPut(addr) { mutableSetOf() }.add(m.ch)
                    runCatching { s.close() }; runCatching { Thread.sleep(400) }
                    continue
                }
                if (v is Verdict.Silent) {
                    if (silentFallback == null) silentFallback = m
                    runCatching { s.close() }; runCatching { Thread.sleep(400) }
                    continue
                }
                if (m is Method.Ch) lastGood[addr] = m.ch
                socket = s; out = s.outputStream; method = m
                log("connected via $m in ${System.currentTimeMillis() - t0} ms${if (v is Verdict.Gaia) " (handshake OK)" else " (UNVERIFIED: no reply to GET_DEV_INFO)"}")
                val input = s.inputStream
                Thread({ readLoop(input) }, "probe-rx").apply { isDaemon = true }.start()
                return true
            } catch (e: Exception) {
                val root = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
                log("connect via $m failed in ${System.currentTimeMillis() - t0} ms: ${root.javaClass.simpleName}: ${root.message}")
                runCatching { Thread.sleep(300) }
            }
        }
        silentFallback?.let { m ->
            // Nothing verified: keep the first candidate that connected so the user can still see what the radio does (banner will explain).
            try {
                val s = createSocket(dev, m); s.connect()
                socket = s; out = s.outputStream; method = m
                log("connected via $m (UNVERIFIED: no candidate answered GET_DEV_INFO; the radio may be wedged or held by another app)")
                val input = s.inputStream
                Thread({ readLoop(input) }, "probe-rx").apply { isDaemon = true }.start()
                return true
            } catch (e: Exception) { log("fallback connect via $m failed: ${e.message}") }
        }
        return false
    }

    @SuppressLint("MissingPermission")
    private fun createSocket(dev: BluetoothDevice, m: Method): BluetoothSocket = when (m) {
        Method.SdpSecure -> dev.createRfcommSocketToServiceRecord(SPP_UUID)
        Method.SdpInsecure -> dev.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
        is Method.Ch -> dev.javaClass.getMethod(if (m.secure) "createRfcommSocket" else "createInsecureRfcommSocket",
            Int::class.javaPrimitiveType).invoke(dev, m.ch) as BluetoothSocket
    }

    private fun readLoop(input: InputStream) {
        val buf = ByteArray(2048)
        try {
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) onBytes(buf, n)
            }
        } catch (_: IOException) { }
        val wasUp = out != null
        close()
        if (!stopped && wasUp) { log("link dropped (radio closed it or out of range)"); onDrop() }
    }

    /** Only ever called with frames produced by Proto.gaia(), which enforces the allowlist / blocklist. */
    @Synchronized fun write(frame: ByteArray): Boolean {
        val o = out ?: return false
        return try { o.write(frame); o.flush(); true } catch (e: IOException) { log("write failed: ${e.message}"); close(); false }
    }

    fun disconnect() { stopped = true; close() }
    private fun close() { runCatching { socket?.close() }; socket = null; out = null }

    companion object {
        /** RFCOMM channels that carried the audio stream, and the last channel that verified as control, per radio (this session). */
        private val audioChannels = HashMap<String, MutableSet<Int>>()
        private val lastGood = HashMap<String, Int>()
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        fun maskMac(mac: String?) = mac?.split(':')?.takeIf { it.size == 6 }?.let { "XX:XX:XX:XX:${it[4]}:${it[5]}" } ?: "?"
    }
}
