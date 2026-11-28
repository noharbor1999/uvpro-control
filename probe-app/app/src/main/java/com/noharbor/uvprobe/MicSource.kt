package com.noharbor.uvprobe

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

/** Phone microphone at 16 kHz mono, upsampled 2x (linear) to the radio's 32 kHz. Needs RECORD_AUDIO. */
class MicSource : PcmSource {
    override val name = "phone microphone"
    private var rec: AudioRecord? = null
    private val tmp = ShortArray(384)
    private var prev = 0

    @SuppressLint("MissingPermission")
    override fun start() {
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 8192))
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); throw IllegalStateException("microphone could not start") }
        r.startRecording(); rec = r; prev = 0
    }

    override fun read(out: ShortArray): Boolean {
        val r = rec ?: return false
        var got = 0
        while (got < 384) { val n = r.read(tmp, got, 384 - got); if (n <= 0) return false; got += n }
        for (i in 0 until 384) {
            val cur = tmp[i].toInt()
            out[2 * i] = ((prev + cur) / 2).toShort(); out[2 * i + 1] = cur.toShort(); prev = cur
        }
        return true
    }

    override fun stop() { runCatching { rec?.stop() }; runCatching { rec?.release() }; rec = null }
}
