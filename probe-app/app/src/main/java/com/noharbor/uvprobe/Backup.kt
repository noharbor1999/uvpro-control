package com.noharbor.uvprobe

import org.json.JSONArray
import org.json.JSONObject

/** Read-only backup of what the probe read. Restore is NOT implemented (no writes in this app). */
object Backup {
    fun json(devInfoHex: String?, firmware: String?, settingsHex: String?, regions: Map<Int, String>,
             channels: List<Channel>, createdLocal: String, currentRegion: Int? = null, bssHex: String? = null): String {
        val o = JSONObject()
        o.put("app", "UV-PRO Probe ${BuildConfig.VERSION_NAME}")
        o.put("created", createdLocal)
        o.put("note", "Backup from GET_DEV_INFO / READ_SETTINGS / READ_REGION_NAME / READ_RF_CH / GET_HT_STATUS (currentRegion) / READ_BSS_SETTINGS. raw = reply body hex (after status byte). Restore writes SET_REGION first, then settings.")
        o.put("firmware", firmware ?: JSONObject.NULL)
        o.put("devInfoRaw", devInfoHex ?: JSONObject.NULL)
        o.put("settingsRaw", settingsHex ?: JSONObject.NULL)
        o.put("bssRaw", bssHex ?: JSONObject.NULL)
        if (currentRegion != null) o.put("currentRegion", currentRegion) else o.put("currentRegion", JSONObject.NULL)
        o.put("regions", JSONArray().apply { regions.toSortedMap().forEach { (k, v) -> put(JSONObject().put("index", k).put("name", v)) } })
        o.put("channels", JSONArray().apply {
            channels.sortedBy { it.id }.forEach { c ->
                put(JSONObject()
                    .put("id", c.id).put("name", c.name).put("rxHz", c.rxHz).put("txHz", c.txHz)
                    .put("rxMod", c.rxMod).put("txMod", c.txMod).put("rxSub", c.rxSub).put("txSub", c.txSub)
                    .put("rxTone", Decode.subAudio(c.rxSub)).put("txTone", Decode.subAudio(c.txSub))
                    .put("wide", c.wide).put("power", c.power).put("scan", c.scan).put("talkAround", c.talkAround)
                    .put("txDisable", c.txDisable).put("mute", c.mute).put("fixedFreq", c.fixedFreq)
                    .put("fixedBandwidth", c.fixedBw).put("fixedTxPower", c.fixedPower)
                    .put("preDeEmphBypass", c.preDeEmphBypass).put("sign", c.sign)
                    .put("bodyLen", c.bodyLen).put("raw", c.rawHex))
            }
        })
        return o.toString(2)
    }

    const val CHIRP_HEADER = "Location,Name,Frequency,Duplex,Offset,Tone,rToneFreq,cToneFreq,DtcsCode,DtcsPolarity,RxDtcsCode,CrossMode,Mode,TStep,Skip,Power,Comment,URCALL,RPT1CALL,RPT2CALL,DVCODE"

    /** CHIRP-style CSV (generic layout). Check it in CHIRP before importing anywhere. */
    fun chirpCsv(channels: List<Channel>): String {
        val sb = StringBuilder(CHIRP_HEADER).append("\r\n")
        channels.filter { it.configured }.sortedBy { it.id }.forEach { c -> sb.append(chirpRow(c)).append("\r\n") }
        return sb.toString()
    }

    fun chirpRow(c: Channel): String {
        val rx = c.rxHz; val tx = c.txHz
        val (duplex, offset) = when {
            c.txDisable || tx == 0L -> "off" to 0L
            tx == rx -> "" to 0L
            kotlin.math.abs(tx - rx) > 70_000_000L -> "split" to tx   // cross-band: CHIRP wants TX freq in Offset
            tx > rx -> "+" to (tx - rx)
            else -> "-" to (rx - tx)
        }
        fun isDcs(v: Int) = v in 1..6699
        fun ctcss(v: Int) = if (v >= 6700) String.format(java.util.Locale.US, "%.1f", v / 100.0) else "88.5"
        fun dcs(v: Int) = if (isDcs(v)) "%03d".format(v) else "023"
        val t = c.txSub; val r = c.rxSub
        var tone = ""; var cross = "Tone->Tone"
        when {
            t == 0 && r == 0 -> {}
            t >= 6700 && r == 0 -> tone = "Tone"
            t >= 6700 && r == t -> tone = "TSQL"
            isDcs(t) && r == t -> tone = "DTCS"
            else -> { tone = "Cross"; cross = "${kind(t)}->${kind(r)}" }
        }
        val mode = when { c.rxMod == 1 -> "AM"; c.wide -> "FM"; else -> "NFM" }
        val name = c.name.replace(",", " ").replace("\"", "")
        val comment = buildString {
            if (c.txDisable) append("RX only; ")
            if (c.talkAround) append("talkaround; ")
            if (c.mute) append("mute; ")
        }.trim()
        return listOf(c.id, name, mhz(rx), duplex, mhz(offset), tone, ctcss(t), ctcss(r), dcs(t), "NN", dcs(r), cross,
            mode, "5.00", if (c.scan) "" else "S", c.power, comment, "", "", "", "").joinToString(",")
    }

    private fun kind(v: Int) = when { v == 0 -> ""; v < 6700 -> "DTCS"; else -> "Tone" }
    private fun mhz(hz: Long) = String.format(java.util.Locale.US, "%.6f", hz / 1e6)
}
