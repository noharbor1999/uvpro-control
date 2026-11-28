package com.noharbor.uvprobe

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

/** What PttTest needs from the audio link (a fake in the unit tests). */
interface AudioSink { val isOpen: Boolean; fun write(bytes: ByteArray): Boolean; fun close() }

/** How the audio RFCOMM socket is opened (v0.2.4). The user can pick one when the default does not hold. */
enum class AudioOpenMode(val label: String) {
    /** Insecure SDP socket, retried (HTCommander retries 3x, 700 ms apart), then insecure fixed channel 2. Never secure. */
    AUTO("Auto: insecure UUID x4, then insecure channel 2"),
    INSECURE_UUID("Insecure UUID only (x6)"),
    INSECURE_CH2("Insecure channel 2 only (x4)"),
    /** v0.2.3 behaviour. the tester's 21:37-21:39 runs: the radio closed this socket after about 1 s, then dropped the control link. */
    SECURE_UUID("Secure UUID only (old, drops)");
    companion object { fun of(s: String?) = entries.firstOrNull { it.name == s } ?: AUTO }
}

/**
 * The radio's second RFCOMM service, the "BS AOC" audio link (UUID 39144315-..., same as HTCommander). It carries 32 kHz SBC
 * voice both ways. NEVER send GAIA frames here; the only things this class writes are SbcEncoder packets and the
 * end-of-transmission frame. Received audio is counted and discarded (first bytes are logged for diagnosis).
 */
class AudioLink(private val log: (String) -> Unit) : AudioSink {
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var closingLocally = false
    @Volatile var rxBytes = 0L; private set
    @Volatile var openedAt = 0L; private set
    @Volatile var openedVia: String? = null; private set
    /** Called (on a background thread) when the RADIO closed the link, not when we did. */
    @Volatile var onRemoteClose: (() -> Unit)? = null
    override val isOpen get() = out != null

    private class Attempt(val label: String, val make: () -> BluetoothSocket)

    @SuppressLint("MissingPermission")
    private fun plan(dev: BluetoothDevice, mode: AudioOpenMode): List<Pair<Attempt, Long>> {
        fun uuidInsecure() = Attempt("insecure audio UUID") { dev.createInsecureRfcommSocketToServiceRecord(AUDIO_UUID) }
        fun uuidSecure() = Attempt("secure audio UUID") { dev.createRfcommSocketToServiceRecord(AUDIO_UUID) }
        fun ch2() = Attempt("insecure RFCOMM channel 2") {
            dev.javaClass.getMethod("createInsecureRfcommSocket", Int::class.javaPrimitiveType).invoke(dev, 2) as BluetoothSocket }
        val pause = 700L
        return when (mode) {
            AudioOpenMode.AUTO -> List(4) { uuidInsecure() to pause } + List(2) { ch2() to pause }
            AudioOpenMode.INSECURE_UUID -> List(6) { uuidInsecure() to pause }
            AudioOpenMode.INSECURE_CH2 -> List(4) { ch2() to pause }
            AudioOpenMode.SECURE_UUID -> List(2) { uuidSecure() to pause }
        }
    }

    /** Blocking; worker thread. */
    @SuppressLint("MissingPermission")
    fun open(dev: BluetoothDevice, mode: AudioOpenMode = AudioOpenMode.AUTO): Boolean {
        close()
        runCatching { android.bluetooth.BluetoothAdapter.getDefaultAdapter()?.cancelDiscovery() }
        val bond = runCatching { when (dev.bondState) { BluetoothDevice.BOND_BONDED -> "bonded"; BluetoothDevice.BOND_BONDING -> "bonding"; else -> "not bonded" } }.getOrDefault("?")
        log("opening audio link, mode ${mode.name} (${mode.label}); radio is $bond")
        val steps = plan(dev, mode)
        for ((i, p) in steps.withIndex()) {
            val (a, pause) = p
            val t0 = System.currentTimeMillis()
            var s: BluetoothSocket? = null
            try {
                s = a.make()
                val sock = s
                val wd = Thread { try { Thread.sleep(10000); if (out == null) runCatching { sock.close() } } catch (_: InterruptedException) {} }
                wd.start()
                s.connect()
                wd.interrupt()
                closingLocally = false
                socket = s; out = s.outputStream; rxBytes = 0; openedAt = System.currentTimeMillis(); openedVia = a.label
                log("audio link OPEN via ${a.label} (attempt ${i + 1}/${steps.size}) in ${System.currentTimeMillis() - t0} ms")
                val input = s.inputStream
                Thread({ drain(input, s) }, "probe-audio-rx").apply { isDaemon = true }.start()
                Thread({ monitor(s) }, "probe-audio-mon").apply { isDaemon = true }.start()
                return true
            } catch (e: Exception) {
                val root = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
                log("audio attempt ${i + 1}/${steps.size} via ${a.label} failed in ${System.currentTimeMillis() - t0} ms: ${root.javaClass.simpleName}: ${root.message}")
                runCatching { s?.close() }
                if (i < steps.size - 1) runCatching { Thread.sleep(pause) }
            }
        }
        log("audio link could not be opened in mode ${mode.name}")
        return false
    }

    private fun drain(input: java.io.InputStream, mine: BluetoothSocket) {
        val buf = ByteArray(2048); var first = true
        try {
            while (true) {
                val n = input.read(buf); if (n < 0) break
                if (first && n > 0) { first = false; log("audio rx first ${minOf(n, 16)} B at +${System.currentTimeMillis() - openedAt} ms: ${buf.copyOf(minOf(n, 16)).hex()}") }
                rxBytes += n
            }
        } catch (_: IOException) { }
        if (socket === mine && out != null && !closingLocally) {
            log("audio link CLOSED BY THE RADIO ${System.currentTimeMillis() - openedAt} ms after opening via $openedVia (rx $rxBytes B total)")
            close()
            onRemoteClose?.invoke()
        }
    }

    /** Logs that the link is still up 1, 3 and 10 s after opening, so a radio-side timeout shows as a gap. */
    private fun monitor(mine: BluetoothSocket) {
        var last = 0L
        for (t in longArrayOf(1000, 3000, 10000)) {
            try { Thread.sleep(t - last) } catch (_: InterruptedException) { return }
            last = t
            if (socket !== mine || out == null) return
            log("audio link still open at +${t / 1000} s (rx $rxBytes B)")
        }
    }

    fun describe() = if (isOpen) "open via $openedVia for ${(System.currentTimeMillis() - openedAt) / 1000.0} s, rx $rxBytes B" else "closed"

    /** Only SbcEncoder.packet() output and SbcEncoder.END_FRAME are ever passed in. */
    @Synchronized override fun write(bytes: ByteArray): Boolean {
        val o = out ?: return false
        require(bytes.size >= 11 && bytes[0] == 0x7E.toByte() && bytes[bytes.size - 1] == 0x7E.toByte()) { "not an audio packet" }
        return try { o.write(bytes); o.flush(); true } catch (e: IOException) { log("audio write failed: ${e.message}"); close(); false }
    }

    override fun close() { closingLocally = true; out = null; runCatching { socket?.close() }; socket = null }

    companion object {
        val AUDIO_UUID: UUID = UUID.fromString("39144315-32FA-40DB-85ED-FBFEBA2D86E6")
    }
}
