package com.noharbor.uvprobe

/** Describes a KISS frame for the live log: port/cmd, AX.25 SRC>DST or Radio Chat custom header. Payload not shown. */
object Kiss {
    fun unescape(raw: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        val body = raw.filter { (it.toInt() and 0xFF) != 0xC0 }.toByteArray()
        while (i < body.size) {
            val b = body[i].toInt() and 0xFF
            if (b == 0xDB && i + 1 < body.size) {
                when (body[i + 1].toInt() and 0xFF) { 0xDC -> out.write(0xC0); 0xDD -> out.write(0xDB); else -> out.write(b) }
                i += 2
            } else { out.write(b); i++ }
        }
        return out.toByteArray()
    }

    private fun addr(b: ByteArray, at: Int): String {
        val call = (0 until 6).map { ((b[at + it].toInt() and 0xFF) shr 1).toChar() }.joinToString("").trim()
        val ssid = ((b[at + 6].toInt() and 0xFF) shr 1) and 0x0F
        return if (ssid == 0) call else "$call-$ssid"
    }

    fun describe(raw: ByteArray): String {
        val d = unescape(raw)
        if (d.isEmpty()) return "KISS (empty)"
        val port = (d[0].toInt() and 0xF0) shr 4; val cmd = d[0].toInt() and 0x0F
        val data = d.copyOfRange(1, d.size)
        val head = "KISS port $port cmd $cmd"
        if (cmd != 0) return head
        if (data.size >= 20 && data[0] == 0x1E.toByte() && data[1] == 0x52.toByte() && data[2] == 0x43.toByte() && data[3] == 0x48.toByte()) {
            val src = String(data, 5, 6, Charsets.US_ASCII).trim(); val dst = String(data, 12, 6, Charsets.US_ASCII).trim()
            return "$head Radio Chat custom header $src>$dst, ${data.size} B"
        }
        if (data.size >= 16) {
            val ok = (0 until 12).all { i -> (data[i].toInt() and 1) == 0 }
            if (ok) return "$head AX.25 ${addr(data, 7)}>${addr(data, 0)}, ${data.size} B"
        }
        return "$head ${data.size} B (not AX.25)"
    }
}
