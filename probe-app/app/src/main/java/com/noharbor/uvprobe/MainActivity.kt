package com.noharbor.uvprobe

import android.Manifest
import android.annotation.SuppressLint
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.TextViewCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.chip.Chip
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import androidx.core.content.FileProvider
import java.io.File
import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var stopRequested = false
    private lateinit var statusText: TextView
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var kissSwitch: MaterialSwitch
    private lateinit var chEdit: EditText
    private var device: BluetoothDevice? = null
    private var connectedAtLocal: String? = null
    private val prefs by lazy { getSharedPreferences("probe", MODE_PRIVATE) }

    private lateinit var link: Link
    private lateinit var prober: Prober
    // v0.2.3 PTT test (side B)
    private val audioLink by lazy { AudioLink { prober.log("AUDIO", it) } }
    private lateinit var ptt: PttTest
    private lateinit var pttArmSwitch: MaterialSwitch
    private lateinit var pttToneSwitch: MaterialSwitch
    private lateinit var pttButton: MaterialButton
    private lateinit var pttStatus: TextView
    private lateinit var dataEdit: TextInputEditText
    private lateinit var voiceEdit: TextInputEditText
    private lateinit var audioModeBtn: MaterialButton
    private lateinit var audioDelayBtn: MaterialButton
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var pttHoldStart = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prober = Prober(write = { link.write(it) }, onLine = { l -> runOnUiThread { appendLog(l) } })
        link = Link(log = { prober.log("LINK", it) }, onBytes = { b, n -> prober.onBytes(b, n) },
            onDrop = { ptt.disarm("link dropped"); runOnUiThread { setStatus() } })
        ptt = PttTest(prober, audioLink, linkUp = { link.connected }, onState = { st -> runOnUiThread { pttState(st) } })
        // v0.2.4: the radio closed an idle audio link while armed -> reopen it (3 tries) or disarm.
        audioLink.onRemoteClose = { if (ptt.armed && !ptt.running) worker.execute { ptt.recoverAudio(3) { openAudioNow(device) } } }
        prober.learned = LearnedBit.decode(prefs.getString("digitalBit", null))
            ?: LearnedBit("BSS", 1, 0x10, true).also {
                prefs.edit().putString("digitalBit", it.encode()).apply()
                // Proven by the tester's 20:15 v0.2.1 finder: Digital Mode = BSS byte 1 mask 0x10 (should_share_location).
            }
        prober.onLinkBad = { msg -> runOnUiThread { linkBanner.text = "⚠ $msg"; linkBanner.visibility = View.VISIBLE } }
        prober.onGuard = { rep -> runOnUiThread { showGuard(rep) } }
        buildUi()
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1)
        restoreDevice()
        setStatus()
        prober.log("INFO", "UV-PRO Probe ${BuildConfig.VERSION_NAME}: reads + live watch; settings controls only when Enable controls is ON. The only BSS write allowed is Digital Mode off (byte 1 bit 0x10). Firmware writes, HT_SEND_DATA and DO_PROG_FUNC stay hard-blocked. v0.2.3: gated PTT test (side B) and gated spare-slot channel write test.")
    }

    override fun onDestroy() { ptt.disarm("app closed"); link.disconnect(); worker.shutdownNow(); super.onDestroy() }

    /** v0.2.3: leaving the app releases PTT (end frame, back to A) and disarms the test. */
    override fun onPause() { if (ptt.armed) { prober.log("PTT", "app in background: release and disarm"); ptt.requestRelease("app background"); ptt.disarm("app background") }; super.onPause() }
    override fun onStop() { if (ptt.armed) ptt.disarm("app stopped"); super.onStop() }

    // ---------------- UI (v0.1.1: Material 3, edge-to-edge safe) ----------------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun attrColor(attr: Int): Int {
        val tv = TypedValue(); theme.resolveAttribute(attr, tv, true); return tv.data
    }
    private val gap get() = dp(8)

    private fun title(text: String, style: Int) = TextView(this).apply {
        this.text = text; TextViewCompat.setTextAppearance(this, style)
    }

    private fun card(): Pair<MaterialCardView, LinearLayout> {
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        val c = MaterialCardView(this).apply {
            radius = dp(16).toFloat(); cardElevation = 0f; strokeWidth = dp(1)
            setStrokeColor(ColorStateList.valueOf(attrColor(com.google.android.material.R.attr.colorOutlineVariant)))
            setCardBackgroundColor(attrColor(com.google.android.material.R.attr.colorSurfaceContainerLow))
            addView(inner)
        }
        return c to inner
    }

    private fun lp(top: Int = gap) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = top }

    private fun button(label: String, primary: Boolean = false, action: () -> Unit): MaterialButton {
        val b = if (primary) MaterialButton(this) else MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        return b.apply {
            text = label; isAllCaps = false; maxLines = 2; textSize = 13f
            insetTop = 0; insetBottom = 0; minHeight = dp(52); cornerRadius = dp(12)
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { action() }
        }
    }

    /** Even grid: every cell gets the same width and the same height; empty cells keep the columns aligned. */
    private fun grid(parent: LinearLayout, cols: Int, cells: List<View>) {
        cells.chunked(cols).forEachIndexed { r, rowCells ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            for (i in 0 until cols) {
                val v = rowCells.getOrNull(i) ?: Space(this)
                row.addView(v, LinearLayout.LayoutParams(0, dp(52), 1f).apply {
                    if (i > 0) marginStart = gap
                })
            }
            parent.addView(row, lp(if (r == 0) dp(10) else gap))
        }
    }

    private fun section(parent: LinearLayout, name: String, cols: Int, cells: List<View>, extra: ((LinearLayout) -> Unit)? = null) {
        val (c, inner) = card()
        inner.addView(title(name, com.google.android.material.R.style.TextAppearance_Material3_TitleSmall))
        extra?.invoke(inner)
        grid(inner, cols, cells)
        parent.addView(c, lp(gap + dp(2)))
    }

    private lateinit var radioName: TextView
    private lateinit var statusChip: Chip
    private lateinit var connectBtn: MaterialButton
    private lateinit var logCount: TextView
    private lateinit var countsText: TextView
    private lateinit var watchSwitch: MaterialSwitch
    private lateinit var controlsSwitch: MaterialSwitch
    private lateinit var resultText: TextView
    private lateinit var numEdit: TextInputEditText
    private val controlButtons = mutableListOf<MaterialButton>()
    private lateinit var stateText: TextView
    private lateinit var digitalChip: Chip
    private lateinit var autoOffSwitch: MaterialSwitch
    private lateinit var guardBanner: TextView
    private lateinit var linkBanner: TextView
    private lateinit var revertBtn: MaterialButton
    private var capOff: Prober.Snap? = null
    private var capOn: Prober.Snap? = null
    @Volatile private var fullBackupDone = false
    private var quietSwitch = false
    /** Programmatic switch change that does not run the listener (so the confirm dialog cannot be skipped). */
    private fun setQuietly(sw: MaterialSwitch, on: Boolean) { quietSwitch = true; sw.isChecked = on; quietSwitch = false }

    private fun buildUi() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night; isAppearanceLightNavigationBars = !night
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pad = dp(12)

        // --- Connection card (always visible at the top) ---
        val (conn, ci) = card()
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        names.addView(title("UV-PRO Probe · transmits only in the gated PTT test", com.google.android.material.R.style.TextAppearance_Material3_LabelMedium))
        radioName = title("No radio picked", com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
        names.addView(radioName)
        statusText = title("", com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
        names.addView(statusText)
        head.addView(names, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        statusChip = Chip(this).apply { isClickable = false; isCheckable = false }
        head.addView(statusChip)
        ci.addView(head)
        connectBtn = button("Connect", primary = true) { if (link.connected) disconnect() else connect() }
        grid(ci, 2, listOf(button("Pick radio") { pickRadio() }, connectBtn))
        val kissRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        kissSwitch = MaterialSwitch(this).apply {
            text = "Radio's KISS TNC is ON"; isChecked = prefs.getBoolean("kissOn", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("kissOn", on).apply(); prober.log("MODE", if (on) "KISS ON test (control frames on the same link as KISS)" else "KISS OFF test (control only)") }
        }
        kissRow.addView(kissSwitch, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        kissRow.addView(MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = "How?"; isAllCaps = false; setOnClickListener { kissHelp() } })
        ci.addView(kissRow, lp())
        root.addView(conn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(pad, pad, pad, 0) })
        linkBanner = title("", com.google.android.material.R.style.TextAppearance_Material3_BodyMedium).apply {
            setTextColor(Color.WHITE); setBackgroundColor(0xFFC62828.toInt()); setPadding(dp(12), dp(10), dp(12), dp(10)); visibility = View.GONE
        }
        root.addView(linkBanner, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(pad, gap, pad, 0) })

        // --- Scrollable section cards ---
        val sections = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, 0, pad, gap) }
        fun bg(label: String, primary: Boolean = false, block: () -> Unit) = button(label, primary) { runBg(label, block) }
        // --- Radio state (v0.2.1): digital mode + key settings, write-guard banner ---
        stateText = title("Not read yet. Connect, then tap Refresh state.", com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        digitalChip = Chip(this).apply { isClickable = false; isCheckable = false; text = "Digital mode: ?" }
        guardBanner = title("", com.google.android.material.R.style.TextAppearance_Material3_BodyMedium).apply {
            setTextColor(Color.WHITE); setBackgroundColor(0xFFC62828.toInt()); setPadding(dp(10), dp(8), dp(10), dp(8)); visibility = View.GONE
        }
        revertBtn = button("Revert to pre-write snapshot") { confirmRevert() }.apply {
            setTextColor(0xFFC62828.toInt()); visibility = View.GONE
        }
        autoOffSwitch = MaterialSwitch(this).apply {
            text = "Auto digital-mode-off on connect"
            isChecked = prefs.getBoolean("autoDigitalOff", true)
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean("autoDigitalOff", on).apply()
                prober.log("MODE", "auto digital-mode-off on connect: ${if (on) "ON" else "OFF"}")
            }
        }
        section(sections, "Radio state & digital mode", 2, listOf(
            bg("Refresh state", primary = true) { refreshState() },
            button("Digital mode off") { confirmDigitalOff() }),
            extra = {
                it.addView(digitalChip, lp(dp(6)))
                it.addView(stateText, lp(dp(4)))
                it.addView(autoOffSwitch, lp(dp(4)))
                it.addView(guardBanner, lp())
                it.addView(revertBtn, lp(dp(4)))
                it.addView(title("Digital Mode lives at BSS byte 1 bit 0x10 (benlink should_share_location), proven on this radio in the 20:15 run. Digital mode off writes only that bit clear. Auto-off on connect does the same after a successful link (default ON). Restore from backup is under Controls.",
                    com.google.android.material.R.style.TextAppearance_Material3_BodySmall), lp(dp(6)))
            })
        section(sections, "Digital mode finder (read-only)", 3, listOf(
            bg("Capture\nDigital OFF") { capture(false) },
            bg("Capture\nDigital ON") { capture(true) },
            button("Forget\nlearned bit") { prefs.edit().remove("digitalBit").apply(); prober.learned = null; capOff = null; capOn = null; refreshStateUi(); toast("Forgotten") }))
        section(sections, "Quick test", 1, listOf(bg("▶  Run safe read set", primary = true) { prober.safeSet() }))
        section(sections, "Radio info", 3, listOf(
            bg("Device info") { prober.devInfoRead() }, bg("Status") { prober.status() }, bg("Settings") { prober.settings() },
            bg("Groups") { prober.regionNames() }, bg("Freq ranges") { prober.freqRange() }, bg("APRS path") { prober.aprsPath() }))
        section(sections, "Power & audio", 3, listOf(
            bg("Battery %") { prober.battery(4) }, bg("Voltage") { prober.battery(2) }, bg("Volume") { prober.volume() }))
        section(sections, "Location & beacon", 3, listOf(
            bg("GPS position") { prober.position() }, bg("Beacon [2]") { prober.bss(true) }, bg("Beacon []") { prober.bss(false) }))
        chEdit = TextInputEditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText("0") }
        val chField = TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedDenseStyle).apply {
            hint = "Channel # (0-based)"; addView(chEdit)
        }
        section(sections, "Channels", 3, listOf(
            bg("Read ch #") { prober.channel(chEdit.text.toString().toIntOrNull() ?: 0) },
            bg("Read all") { stopRequested = false; prober.allChannels { stopRequested } },
            button("Stop") { stopRequested = true }), extra = { it.addView(chField, lp()) })
        val opts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        opts.addView(MaterialCheckBox(this).apply { text = "Show KISS frame hex"; setOnCheckedChangeListener { _, c -> prober.showKissHex = c } })
        opts.addView(MaterialCheckBox(this).apply { text = "Show exact GPS hex"; setOnCheckedChangeListener { _, c -> prober.showExactGps = c } })
        // --- Live watch ---
        countsText = title("KISS 0 · control 0 · events 0", com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        watchSwitch = MaterialSwitch(this).apply {
            text = "Live watch (listen only)"
            setOnCheckedChangeListener { v, on ->
                if (quietSwitch) return@setOnCheckedChangeListener
                if (!link.connected) { toast("Connect first"); setQuietly(watchSwitch, false); return@setOnCheckedChangeListener }
                worker.execute { prober.watch(on) }
            }
        }
        val (wc, wi) = card()
        wi.addView(title("Live watch", com.google.android.material.R.style.TextAppearance_Material3_TitleSmall))
        wi.addView(title("Stays connected and logs every KISS frame and radio event with timestamps. Close Radio Chat; send chat from another radio to make traffic. Never transmits.",
            com.google.android.material.R.style.TextAppearance_Material3_BodySmall), lp(dp(4)))
        wi.addView(watchSwitch, lp())
        wi.addView(countsText, lp(dp(4)))
        sections.addView(wc, lp(gap + dp(2)))
        prober.onCounts = { runOnUiThread { countsText.text = "KISS ${prober.kissFrames} · control ${prober.controlFrames} · events ${prober.notifications}" } }

        // --- Controls (writes) ---
        controlsSwitch = MaterialSwitch(this).apply {
            text = "Enable controls (writes settings)"; isChecked = false
            setOnCheckedChangeListener { v, on ->
                if (quietSwitch) return@setOnCheckedChangeListener
                if (!on) { setControlsEnabled(false); return@setOnCheckedChangeListener }
                MaterialAlertDialogBuilder(this@MainActivity).setTitle("Enable controls?")
                    .setMessage("Controls change the radio's channel A/B, group, dual watch and scan by rewriting its settings block.\n\n" +
                        "Before the first change, the app reads all channels and saves a full backup on the phone. Every change is read back and checked.\n\n" +
                        "Firmware and beacon settings stay blocked. Controls never transmit; the PTT test and the spare-slot channel write test have their own confirmations.")
                    .setPositiveButton("Enable") { _, _ -> setControlsEnabled(true) }
                    .setNegativeButton("Cancel") { _, _ -> setControlsEnabled(false, quiet = true) }
                    .setOnCancelListener { setControlsEnabled(false, quiet = true) }.show()
            }
        }
        numEdit = TextInputEditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText("0") }
        val numField = TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedDenseStyle).apply {
            hint = "Channel or group # (0-based)"; addView(numEdit)
        }
        resultText = title("", com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        fun ctl(label: String, what: (Int) -> String, run: (Int) -> String) = button(label) {
            val n = numEdit.text.toString().toIntOrNull() ?: -1
            confirmControl(what(n)) { run(n) }
        }.also { controlButtons += it }
        val chMax = { prober.devInfo?.channelCount ?: 0 }
        section(sections, "Controls (writes)", 3, listOf(
            ctl("Set ch A", { "Set channel A to $it" }) { n -> if (n !in 0 until chMax()) "FAIL: channel must be 0..${chMax() - 1} (read Device info first)" else prober.editSettings("channel A=$n", SettingsMap.INTENDED_CH_A, ::preWriteBackup) { Controls.setChannelA(it, n) } },
            ctl("Set ch B", { "Set channel B to $it" }) { n -> if (n !in 0 until chMax()) "FAIL: channel must be 0..${chMax() - 1} (read Device info first)" else prober.editSettings("channel B=$n", SettingsMap.INTENDED_CH_B, ::preWriteBackup) { Controls.setChannelB(it, n) } },
            ctl("Set group", { "Switch active group (region) to $it" }) { n -> prober.setRegion(n, ::preWriteBackup) },
            ctl("Dual watch on", { "Turn dual watch ON" }) { prober.editSettings("dual watch on", SettingsMap.INTENDED_DUAL, ::preWriteBackup) { Controls.setDual(it, true) } },
            ctl("Dual watch off", { "Turn dual watch OFF" }) { prober.editSettings("dual watch off", SettingsMap.INTENDED_DUAL, ::preWriteBackup) { Controls.setDual(it, false) } },
            button("Restore from backup…") { chooseBackup() }.also { controlButtons += it },
            ctl("Scan on", { "Turn scan ON" }) { prober.editSettings("scan on", SettingsMap.INTENDED_SCAN, ::preWriteBackup) { Controls.setScan(it, true) } },
            ctl("Scan off", { "Turn scan OFF" }) { prober.editSettings("scan off", SettingsMap.INTENDED_SCAN, ::preWriteBackup) { Controls.setScan(it, false) } },
            button("Read settings") { runBg("Read settings") { prober.settings() } },
        ), extra = { it.addView(controlsSwitch, lp(dp(4))); it.addView(numField, lp()); it.addView(resultText, lp()) })
        setControlsEnabled(false, quiet = true)


        // --- v0.2.3: PTT test (side B) + channel write test ---
        pttStatus = title("Disarmed. 1) Connect and read Device info. 2) Set data A / voice B. 3) Arm. 4) Hold the button.", com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        dataEdit = TextInputEditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(prefs.getString("pttData", "0")) }
        voiceEdit = TextInputEditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(prefs.getString("pttVoice", "1")) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedDenseStyle).apply { hint = "Data ch → A (0-based)"; addView(dataEdit) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedDenseStyle).apply { hint = "Voice ch → B (0-based)"; addView(voiceEdit) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = gap })
        pttToneSwitch = MaterialSwitch(this).apply { text = "Send a 1 kHz tone instead of the microphone"; isChecked = false }
        pttArmSwitch = MaterialSwitch(this).apply {
            val self = this
            text = "Arm PTT test (TRANSMITS on side B)"; isChecked = false
            setOnCheckedChangeListener { _, on ->
                if (quietSwitch) return@setOnCheckedChangeListener
                if (!on) { worker.execute { ptt.disarm("switched off") }; return@setOnCheckedChangeListener }
                if (!link.connected) { toast("Connect first"); setQuietly(this, false); return@setOnCheckedChangeListener }
                MaterialAlertDialogBuilder(this@MainActivity).setTitle("Arm the PTT test?")
                    .setMessage("While you HOLD the button this phone keys the radio's transmitter on side B (the voice channel) and sends your microphone (or a tone) over the radio's audio link. It stops when you let go, after 30 s, on disconnect, or when the app goes to the background.\n\n" +
                        "You are the control operator and must be present: use a frequency you are licensed for, identify as required, keep power low, and do not key a frequency that is in use.\n\n" +
                        "Side A (the data channel) is never keyed. Channel memories and firmware are not touched.")
                    .setPositiveButton("Arm") { _, _ ->
                        if (!pttToneSwitch.isChecked && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                            // ask now, while disarmed (the permission dialog pauses the app, which would disarm)
                            setQuietly(self, false); requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2); toast("Allow the microphone, then switch Arm on again")
                        } else armPtt()
                    }
                    .setNegativeButton("Cancel") { _, _ -> setQuietly(this, false) }
                    .setOnCancelListener { setQuietly(this, false) }.show()
            }
        }
        pttButton = button("Hold to talk (side B)", primary = true) {}.apply {
            isEnabled = false
            setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> { startPtt(); v.isPressed = true; true }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { ptt.requestRelease("button released"); v.isPressed = false; true }
                    else -> false
                }
            }
        }
        audioModeBtn = button("") { chooseAudioMode() }.also { it.textSize = 11f }
        audioDelayBtn = button("") { chooseAudioDelay() }.also { it.textSize = 11f }
        refreshAudioButtons()
        val audioRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        audioRow.addView(audioModeBtn, LinearLayout.LayoutParams(0, dp(52), 2f))
        audioRow.addView(audioDelayBtn, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = gap })
        val audioTestBtn = button("Test audio link (no PTT): open, watch 6 s, close") { testAudioLink() }
        val setupBtn = ctlSetup()
        val chWriteBtn = button("Write test channel…") {
            confirmControl("Write ONE test preset (name PROBETEST, TX disabled, a copy of a programmed channel) into a spare EMPTY channel slot, read it back, then put the slot back exactly as it was. Channel memory write") {
                prober.channelWriteTest(::preWriteBackup)
            }
        }.also { controlButtons += it }
        setControlsEnabled(false, quiet = true)
        section(sections, "PTT test (side B) · channel write test", 1, listOf(pttButton), extra = {
            it.addView(pttStatus, lp(dp(4))); it.addView(row, lp()); it.addView(setupBtn, LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply { topMargin = gap })
            it.addView(audioRow, lp()); it.addView(audioTestBtn, LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply { topMargin = gap })
            it.addView(pttToneSwitch, lp()); it.addView(pttArmSwitch, lp(dp(4)))
            it.addView(chWriteBtn, LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply { topMargin = gap })
        })

        section(sections, "Report & backup", 3, listOf(
            button("Copy report") { copyReport() }, button("Share report") { shareReport() }, button("Save backup") { saveBackup() }),
            extra = { it.addView(opts, lp(dp(4))) })
        root.addView(ScrollView(this).apply { addView(sections); isFillViewport = true }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        // --- Log panel with its own scroll ---
        val (logCard, li) = card()
        li.setPadding(dp(12), dp(8), dp(12), dp(8))
        val logHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        logHead.addView(title("Log", com.google.android.material.R.style.TextAppearance_Material3_TitleSmall))
        logCount = title("", com.google.android.material.R.style.TextAppearance_Material3_BodySmall).apply { setPadding(gap, 0, 0, 0) }
        logHead.addView(logCount, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        logHead.addView(MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = "Clear"; isAllCaps = false; setOnClickListener { prober.clear(); logText.text = ""; logCount.text = "" } })
        li.addView(logHead)
        logText = TextView(this).apply {
            typeface = Typeface.MONOSPACE; textSize = 10f; setTextIsSelectable(true)
            setTextColor(attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
        logScroll = ScrollView(this).apply { addView(logText) }
        li.addView(logScroll, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(logCard, LinearLayout.LayoutParams(MATCH_PARENT, 0, 0.6f).apply { setMargins(pad, gap, pad, pad) })

        // Edge-to-edge (Android 15+ with targetSdk 35+): pad for status bar, nav bar, cutout and keyboard.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom); WindowInsetsCompat.CONSUMED
        }
        setContentView(root)
    }


    /** "Set data A / voice B + dual watch" (needs Enable controls). One settings write; B must be a programmed channel with TX allowed. */
    private fun ctlSetup(): MaterialButton = button("Set data A / voice B + dual watch") {
        val a = dataEdit.text.toString().toIntOrNull() ?: -1; val b = voiceEdit.text.toString().toIntOrNull() ?: -1
        prefs.edit().putString("pttData", a.toString()).putString("pttVoice", b.toString()).apply()
        val max = prober.devInfo?.channelCount ?: 0
        when {
            max == 0 -> toast("Read Device info first")
            a !in 0 until max || b !in 0 until max -> toast("Channels must be 0..${max - 1}")
            a == b -> toast("Data and voice channel must differ")
            else -> confirmControl("Set channel A (data) to $a, channel B (voice) to $b, dual watch ON with A selected") {
                val raw = prober.channel(b)
                val ch = if (raw != null && raw.size > 5) Decode.channel(raw).first else null
                when {
                    ch == null -> "FAIL: could not read channel $b"
                    !ch.configured -> "FAIL: channel $b is empty"
                    ch.txDisable -> "FAIL: channel $b has TX disabled"
                    else -> prober.editSettings("data A=$a voice B=$b dual", SettingsMap.INTENDED_CH_A + SettingsMap.INTENDED_CH_B + SettingsMap.INTENDED_DUAL, ::preWriteBackup) {
                        Controls.selectVfo(Controls.setChannelB(Controls.setChannelA(it, a), b), 1)
                    }
                }
            }
        }
    }.also { controlButtons += it }

    private fun audioMode() = AudioOpenMode.of(prefs.getString("audioMode", null))
    private fun audioDelayMs() = prefs.getInt("audioDelayMs", 0)
    private fun refreshAudioButtons() { audioModeBtn.text = "Audio open: ${audioMode().label}"; audioDelayBtn.text = "Wait ${audioDelayMs() / 1000} s before audio" }

    private fun chooseAudioMode() {
        val modes = AudioOpenMode.entries
        MaterialAlertDialogBuilder(this).setTitle("How to open the audio link")
            .setItems(modes.map { it.label }.toTypedArray()) { _, i -> prefs.edit().putString("audioMode", modes[i].name).apply(); refreshAudioButtons(); prober.log("MODE", "audio open mode: ${modes[i].name}") }.show()
    }

    private fun chooseAudioDelay() {
        val opts = listOf(0, 1000, 3000, 5000)
        MaterialAlertDialogBuilder(this).setTitle("Wait before opening audio")
            .setItems(opts.map { "${it / 1000} s" }.toTypedArray()) { _, i -> prefs.edit().putInt("audioDelayMs", opts[i]).apply(); refreshAudioButtons(); prober.log("MODE", "audio delay: ${opts[i]} ms") }.show()
    }

    /** Worker thread. Optional delay, open per the picked mode, then read the status once so aoc/hfp bits are logged. Null = open. */
    private fun openAudioNow(dev: BluetoothDevice?): String? {
        if (dev == null) return "no radio picked"
        if (audioLink.isOpen) return null
        val d = audioDelayMs()
        if (d > 0) { prober.log("AUDIO", "waiting $d ms before opening the audio link (setting)"); Thread.sleep(d.toLong()) }
        val ok = audioLink.open(dev, audioMode())
        if (ok) { Thread.sleep(300); prober.status() }
        return if (ok) null else "could not open the radio's audio link (see log; try another 'Audio open' mode)"
    }

    /** Opens the audio link without arming or keying, logs aoc/hfp, rx bytes and whether it stays up, then closes it. */
    private fun testAudioLink() {
        if (!link.connected) { toast("Connect first"); return }
        if (ptt.armed) { toast("Disarm the PTT test first"); return }
        val dev = device
        worker.execute {
            prober.log("AUDIO", "audio link test: mode ${audioMode().name}, delay ${audioDelayMs()} ms")
            val err = openAudioNow(dev)
            if (err != null) { prober.log("AUDIO", "test FAILED: $err"); return@execute }
            for (i in 1..6) {
                Thread.sleep(1000)
                if (!audioLink.isOpen) { prober.log("AUDIO", "test: link closed after about $i s (see the CLOSED BY THE RADIO line)"); break }
                if (i == 2 || i == 5) prober.status()
            }
            prober.log("AUDIO", "test result: ${audioLink.describe()}")
            audioLink.close()
            prober.status()   // logs aoc=false after our close
        }
    }

    private fun armPtt() {
        pttStatus.text = "Arming…"
        val dev = device
        worker.execute {
            val err = if (dev == null) "no radio picked" else ptt.arm { openAudioNow(dev) }
            if (err != null) {
                prober.log("PTT", "NOT ARMED: $err"); audioLink.close()
                runOnUiThread { setQuietly(pttArmSwitch, false); pttStatus.text = "Not armed: $err"; pttButton.isEnabled = false }
            }
        }
    }

    private fun startPtt() {
        if (!ptt.armed) { toast("Arm first"); return }
        if (ptt.running) return
        val tone = pttToneSwitch.isChecked
        if (!tone && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2); toast("Allow the microphone, then hold again"); return
        }
        pttHoldStart = System.currentTimeMillis()
        ui.post(object : Runnable { override fun run() {
            if (ptt.running || System.currentTimeMillis() - pttHoldStart < 1500) {
                val s = (System.currentTimeMillis() - pttHoldStart) / 1000.0
                if (pttButton.isPressed) pttButton.text = "ON AIR %.1f s / %d s".format(s, PttTest.MAX_MS / 1000)
                ui.postDelayed(this, 200)
            } else pttButton.text = "Hold to talk (side B)"
        } })
        worker.execute { ptt.run(if (tone) ToneSource() else MicSource()) }
    }

    private fun pttState(st: String) {
        pttStatus.text = when {
            st == "armed" -> "ARMED: data A, voice B. Hold the button to transmit on B."
            st == "keying" -> "Keying side B…"
            st == "on air" -> "ON AIR (side B)"
            st == "returning" -> "Releasing, returning to A…"
            st == "disarmed" -> "Disarmed."
            else -> st
        }
        pttButton.isEnabled = ptt.armed
        if (st == "disarmed") { audioLink.close(); setQuietly(pttArmSwitch, false); pttButton.text = "Hold to talk (side B)" }
        if (st == "armed" && !pttArmSwitch.isChecked) setQuietly(pttArmSwitch, true)
        if (st.startsWith("ERROR")) pttStatus.setTextColor(0xFFE53935.toInt()) else pttStatus.setTextColor(attrColor(com.google.android.material.R.attr.colorOnSurface))
    }

    private fun appendLog(l: String) {
        if (l.contains(" WARNING ") || l.contains(" FLAG LINK BAD")) {
            val sp = SpannableString(l + "\n"); sp.setSpan(ForegroundColorSpan(0xFFE53935.toInt()), 0, sp.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); logText.append(sp)
        } else logText.append(l + "\n")
        if (logText.length() > 200_000) logText.text = logText.text.subSequence(logText.length() - 150_000, logText.length())
        logCount.text = "${prober.allLines().size} lines"
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    @SuppressLint("MissingPermission")
    private fun setStatus() {
        radioName.text = device?.let { "${runCatching { it.name }.getOrNull() ?: "(no name)"}  ${Link.maskMac(it.address)}" } ?: "No radio picked"
        val up = link.connected
        statusText.text = if (up) "Link: ${link.method}" else if (device == null) "Tap Pick radio first" else "Not connected"
        statusChip.text = if (up) "Connected" else "Disconnected"
        statusChip.chipBackgroundColor = ColorStateList.valueOf(if (up) 0xFF2E7D32.toInt() else attrColor(com.google.android.material.R.attr.colorSurfaceContainerHighest))
        statusChip.setTextColor(if (up) 0xFFFFFFFF.toInt() else attrColor(com.google.android.material.R.attr.colorOnSurface))
        connectBtn.text = if (up) "Disconnect" else "Connect"
    }

    private fun setControlsEnabled(on: Boolean, quiet: Boolean = false) {
        controlButtons.forEach { it.isEnabled = on }
        setQuietly(controlsSwitch, on)
        if (!quiet) prober.log("MODE", if (on) "controls ENABLED (settings writes allowed)" else "controls disabled")
    }

    private fun confirmControl(what: String, run: () -> String) {
        if (!controlsSwitch.isChecked) { toast("Turn on Enable controls first"); return }
        if (!link.connected) { toast("Connect first"); return }
        MaterialAlertDialogBuilder(this).setTitle("Confirm change")
            .setMessage("$what?\n\nA backup is saved first${if (fullBackupDone) "" else " (first change this session reads all channels; ~1 min)"}. The result is read back and checked.")
            .setPositiveButton("Do it") { _, _ ->
                resultText.text = "Working…"
                worker.execute {
                    val r = try { run() } catch (e: Exception) { "FAIL: ${e.javaClass.simpleName}: ${e.message}" }
                    prober.log("RESULT", r)
                    runOnUiThread { resultText.text = r; toast(r.substringBefore(":")) }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    /** Runs on the worker thread. Full backup (settings + all channels JSON + CHIRP CSV) before the first write per connection; settings snapshot before every write. */
    private fun preWriteBackup(cur: ByteArray): Boolean = try {
        val s = stamp(); val dir = outDir("auto-backups")
        File(dir, "settings-$s.hex").writeText(cur.hex())
        if (!fullBackupDone) {
            prober.log("BACKUP", "full backup before first write: device info, groups, all channels")
            if (prober.devInfo == null) prober.devInfoRead()
            prober.regionNames()
            prober.allChannels { false }
            if (prober.channels.isEmpty()) { prober.log("ERR", "no channels read: write refused"); false }
            else {
                val region = prober.currentRegion(refresh = true)
                val bss = prober.lastBssBody ?: prober.readBss()
                File(dir, "uvpro-backup-$s.json").writeText(Backup.json(prober.devInfoHex, prober.devInfo?.firmwareText(), cur.hex(), prober.regions, prober.channels.values.toList(), now(), region, bss?.hex()))
                File(dir, "uvpro-channels-chirp-$s.csv").writeText(Backup.chirpCsv(prober.channels.values.toList()))
                prefs.edit().putString("lastFullSettings", cur.hex()).putString("lastFullStamp", s)
                    .putInt("lastFullSoftVer", prober.devInfo?.softVer ?: -1)
                    .putInt("lastFullRegion", region ?: -1).apply()
                fullBackupDone = true
                prober.log("BACKUP", "saved ${dir.absolutePath}/uvpro-backup-$s.json + CSV + settings-$s.hex (group ${region ?: "unknown"})")
                true
            }
        } else { prober.log("BACKUP", "settings snapshot saved: settings-$s.hex"); true }
    } catch (e: Exception) { prober.log("ERR", "backup failed: ${e.message}"); false }

    // ---------------- v0.2.1: state, finder, guard UI, restore ----------------
    private fun onOff(v: Boolean?) = when (v) { true -> "ON"; false -> "OFF"; null -> "unknown" }

    /** Reads status, settings and BSS (worker thread) and updates the state card. */
    private fun refreshState() {
        if (!link.connected) { runOnUiThread { toast("Connect first") }; return }
        try {
            if (prober.devInfo == null) prober.devInfoRead()
            prober.status(); val st = prober.freshSettings(); val bss = prober.readBss()
            lastState = Triple(st, bss, prober.lastStatusFrame)
        } catch (e: Exception) { prober.log("ERR", "refresh: ${e.message}") }
        runOnUiThread { refreshStateUi() }
    }
    private var lastState: Triple<ByteArray?, ByteArray?, ByteArray?> = Triple(null, null, null)

    private fun refreshStateUi() {
        val (st, bss, ht) = lastState
        val learned = prober.learned
        val d = learned?.isOn(st, bss)
        digitalChip.text = "Digital mode: " + (if (learned == null) "unknown (learn it below)" else onOff(d))
        digitalChip.chipBackgroundColor = ColorStateList.valueOf(when (d) { true -> 0xFFC62828.toInt(); false -> 0xFF2E7D32.toInt(); null -> attrColor(com.google.android.material.R.attr.colorSurfaceContainerHighest) })
        digitalChip.setTextColor(if (d == null) attrColor(com.google.android.material.R.attr.colorOnSurface) else Color.WHITE)
        stateText.text = buildString {
            if (st == null) { append("Settings not read yet. Connect, then Refresh state."); return@buildString }
            fun f(n: String) = SettingsMap.field(n).value(st)
            append("Channel A ${Controls.channelA(st)} · B ${Controls.channelB(st)} · scan ${if (Controls.scan(st)) "on" else "off"} · dual watch ${listOf("off", "A", "B", "C")[Controls.dual(st)]}\n")
            append("KISS TNC (benlink kiss_en): ${f("kiss_en") == 1L} · disable-digital-mute: ${f("dis_digital_mute") == 1L} · squelch ${f("squelch_level")}\n")
            if (ht != null && ht.size >= 9) append("Group ${((ht.u8(7) and 0x0F) shl 2) + (ht.u8(8) shr 6)} · radio channel ${(((ht.u8(8) and 0x3C) shr 2) shl 4) + (ht.u8(6) shr 4)}\n")
            append("Settings block ${st.size} B")
            if (st.size > SettingsMap.SETTINGS_MAPPED_BYTES) append(" (bytes 22+ are new firmware fields: ${st.copyOfRange(22, st.size).hex()})")
            append(if (bss != null) " · BSS ${bss.size} B" else " · BSS not read")
            append("\nDigital mode bit: ${learned?.describe() ?: "not learned yet"}")
        }
    }

    private fun capture(on: Boolean) {
        val snap = prober.capture()
        runOnUiThread {
            if (snap == null) { toast("Capture failed; see log"); return@runOnUiThread }
            if (on) capOn = snap else capOff = snap
            toast("Captured: Digital Mode ${if (on) "ON" else "OFF"}")
            val o = capOff; val n = capOn
            if (o != null && n != null) evaluateFinder(o, n)
        }
    }

    private fun evaluateFinder(off: Prober.Snap, on: Prober.Snap) {
        val c = LearnedBit.candidates(off.settings, off.bss, on.settings, on.bss)
        prober.log("FINDER", "OFF vs ON capture: ${c.size} differing bit(s): ${c.joinToString { it.describe() }.ifEmpty { "none" }}")
        when {
            c.isEmpty() -> MaterialAlertDialogBuilder(this).setTitle("No difference found")
                .setMessage("Settings and BSS were identical in the two captures, so Digital Mode is probably not stored in those blocks (or one capture was taken at the wrong time). Nothing was saved. Share the report so we can look at other blocks.")
                .setPositiveButton("OK", null).show()
            else -> {
                val labels = c.map { it.describe() }.toTypedArray()
                MaterialAlertDialogBuilder(this).setTitle(if (c.size == 1) "Digital Mode bit found" else "Pick the Digital Mode bit (${c.size} differ)")
                    .setItems(labels) { _, i ->
                        prober.learned = c[i]; prefs.edit().putString("digitalBit", c[i].encode()).apply()
                        prober.log("FINDER", "learned Digital Mode bit: ${c[i].describe()}")
                        lastState = Triple(on.settings, on.bss, lastState.third); refreshStateUi()
                    }.setNegativeButton("Cancel", null).show()
            }
        }
    }

    private fun showGuard(rep: Prober.GuardReport) {
        if (rep.ok) { guardBanner.visibility = View.GONE; revertBtn.visibility = if (rep.canRevert) View.VISIBLE else View.GONE; return }
        guardBanner.text = "⚠ WARNING after \"${rep.label}\": unintended change(s):\n• " + rep.warnings.joinToString("\n• ") +
            (rep.note?.let { "\n($it)" } ?: "") + (if (rep.warnings.any { it.startsWith("BSS") }) "\nBSS (beacon/digital block) changes cannot be reverted by this app: fix them in the radio menu." else "")
        guardBanner.visibility = View.VISIBLE
        revertBtn.visibility = if (rep.canRevert) View.VISIBLE else View.GONE
    }

    private fun confirmRevert() {
        val rep = prober.lastGuard ?: return
        val snap = rep.before.settings ?: return
        confirmControl("Revert the settings block to the snapshot taken before \"${rep.label}\"") {
            val r = prober.restoreSettings(snap, { cur -> runCatching { File(outDir("auto-backups"), "settings-${stamp()}-pre-revert.hex").writeText(cur.hex()); true }.getOrDefault(false) }, "revert")
            prober.log("RESULT", r); r
        }
    }

    /** Lists the saved auto-backups (newest first); pick one, confirm, then it is written back and read back. */
    private fun chooseBackup() {
        val files = (outDir("auto-backups").listFiles { f -> f.name.startsWith("uvpro-backup-") && f.name.endsWith(".json") } ?: emptyArray())
            .sortedByDescending { it.name }
        if (files.isEmpty()) { toast("No saved auto-backup yet (one is made before the first write)"); return }
        val labels = files.map { f ->
            val j = runCatching { JSONObject(f.readText()) }.getOrNull()
            "${f.name.removePrefix("uvpro-backup-").removeSuffix(".json")}  ·  ${j?.optString("firmware", "?")?.substringBefore(" →")}"
        }.toTypedArray()
        MaterialAlertDialogBuilder(this).setTitle("Restore settings from which backup?").setItems(labels) { _, i ->
            confirmControl("Restore group (SET_REGION) first, then channels/scan/dual, from backup ${files[i].name}?") { restoreFrom(files[i]) }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun restoreFrom(f: File): String {
        val j = runCatching { JSONObject(f.readText()) }.getOrNull() ?: return "FAIL restore: cannot read ${f.name}"
        val hex = j.optString("settingsRaw", "")
        val saved = runCatching { hex.split(" ").filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray() }.getOrNull()
        if (saved == null || saved.isEmpty()) return "FAIL restore: no settings block in ${f.name}"
        if (prober.devInfo == null) prober.devInfoRead()
        val fw = prober.devInfo?.firmwareText() ?: return "FAIL restore: read Device info first"
        val bfw = j.optString("firmware", "")
        if (bfw.isNotEmpty() && bfw != fw) return "FAIL restore: backup firmware ($bfw) differs from the radio ($fw)"
        val savedRegion = if (j.has("currentRegion") && !j.isNull("currentRegion")) j.optInt("currentRegion", -1).takeIf { it >= 0 } else null
        if (savedRegion != null) prober.log("INFO", "backup saved group $savedRegion; restore will SET_REGION first, then settings")
        else prober.log("INFO", "backup has no currentRegion (older file); group will not be restored automatically")
        val r = prober.restoreSettings(saved, { cur -> runCatching { File(outDir("auto-backups"), "settings-${stamp()}-pre-restore.hex").writeText(cur.hex()); true }.getOrDefault(false) }, "restore from ${f.name}", savedRegion)
        prober.log("RESULT", r)
        refreshState()
        return r
    }


    private fun confirmDigitalOff() {
        if (!link.connected) { toast("Connect first"); return }
        MaterialAlertDialogBuilder(this).setTitle("Turn Digital Mode off?")
            .setMessage("Reads the radio's BSS (beacon/digital) block and, if Digital Mode is on, writes it back with only byte 1 bit 0x10 cleared (benlink should_share_location). Every other BSS field, and all channel-memory / PTT / TX / firmware writes, stay blocked.\n\nAfter it finishes, check the radio menu: General Settings > Digital Mode > Enable should be unchecked, and Radio Chat should be able to transmit.")
            .setPositiveButton("Do it") { _, _ ->
                resultText.text = "Working…"
                worker.execute {
                    val r = try { prober.digitalModeOff() } catch (e: Exception) { "FAIL: ${e.javaClass.simpleName}: ${e.message}" }
                    prober.log("RESULT", r)
                    refreshState()
                    runOnUiThread { resultText.text = r; toast(r.substringBefore(":")) }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun runBg(label: String, block: () -> Unit) {
        if (!link.connected) { toast("Connect first"); return }
        worker.execute { try { block() } catch (e: Exception) { prober.log("ERR", "$label: ${e.javaClass.simpleName}: ${e.message}") } }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun kissHelp() {
        MaterialAlertDialogBuilder(this).setTitle("KISS TNC on the UV-PRO").setMessage(
            "Test 1 (KISS ON): leave KISS TNC on, switch above ON, Connect, Run safe read set.\n\n" +
            "Test 2 (KISS OFF): on the radio go Menu → General Settings → KISS TNC and turn it OFF. " +
            "Close Radio Chat first. Back here, Disconnect, Connect again, set the switch above OFF, Run safe read set.\n\n" +
            "When done, turn KISS TNC back ON in the same menu, or Radio Chat won't work.\n\n" +
            "Only one app can hold the radio's Bluetooth link at a time: close Radio Chat, HTCommander and the BTECH app before connecting here."
        ).setPositiveButton("OK", null).show()
    }

    // ---------------- Bluetooth ----------------
    private fun btOk(): Boolean {
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1); toast("Allow Nearby devices, then try again"); return false
        }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun restoreDevice() {
        val mac = prefs.getString("mac", null) ?: return
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        device = runCatching { getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(mac) }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    private fun pickRadio() {
        if (!btOk()) return
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: run { toast("No Bluetooth"); return }
        val bonded = adapter.bondedDevices.toList().sortedBy { !(it.name ?: "").uppercase().contains("UV") }
        if (bonded.isEmpty()) { toast("Pair the radio in Android Bluetooth settings first"); return }
        val labels = bonded.map { "${it.name ?: "(no name)"}  ${Link.maskMac(it.address)}" }.toTypedArray()
        MaterialAlertDialogBuilder(this).setTitle("Paired devices").setItems(labels) { _, i ->
            device = bonded[i]; prefs.edit().putString("mac", bonded[i].address).apply(); setStatus()
        }.show()
    }

    @SuppressLint("MissingPermission")
    private fun connect() {
        if (!btOk()) return
        val d = device ?: run { pickRadio(); return }
        if (link.connected) { toast("Already connected"); return }
        prober.log("INFO", "connecting to ${runCatching { d.name }.getOrNull()} ${Link.maskMac(d.address)}; mode: " +
            if (kissSwitch.isChecked) "KISS ON (shared link)" else "KISS OFF (control only)")
        worker.execute {
            prober.resetConnection()
            runOnUiThread { linkBanner.visibility = View.GONE; guardBanner.visibility = View.GONE; revertBtn.visibility = View.GONE }
            val hello = Proto.gaia(Proto.build(Proto.GET_DEV_INFO, byteArrayOf(3)))
            val ok = link.connect(d, hello)
            if (ok) { connectedAtLocal = now(); fullBackupDone = false }
            runOnUiThread { setStatus(); if (!ok) toast("Connect failed; see log") }
            if (ok) {
                refreshState()
                if (prefs.getBoolean("autoDigitalOff", true)) {
                    prober.log("AUTO-OFF", "auto digital-mode-off on connect is ON; checking BSS byte 1 bit 0x10")
                    val r = try { prober.digitalModeOff("auto digital-mode-off on connect") } catch (e: Exception) { "FAIL auto digital-mode-off: ${e.message}" }
                    prober.log("RESULT", r)
                    refreshState()
                    runOnUiThread { resultText.text = r; toast(r.substringBefore(":")) }
                } else prober.log("AUTO-OFF", "auto digital-mode-off on connect is OFF; left Digital Mode as the radio has it")
            }
        }
    }

    private fun disconnect() { ptt.disarm("disconnect"); stopRequested = true; link.disconnect(); connectedAtLocal = null; setQuietly(watchSwitch, false); setControlsEnabled(false, quiet = true); prober.log("LINK", "disconnected by user (controls switched off)"); setStatus() }

    // ---------------- Report / backup ----------------
    private fun now() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss zzz", Locale.US).format(Date())
    private fun stamp() = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    @SuppressLint("MissingPermission")
    private fun report(): String = buildString {
        appendLine("UV-PRO Probe report (v${BuildConfig.VERSION_NAME}; controls ${if (controlsSwitch.isChecked) "ENABLED" else "off"})")
        appendLine("app: ${BuildConfig.VERSION_NAME} (${if (BuildConfig.DEBUG) "debug" else "release"})")
        appendLine("phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("created: ${now()}")
        appendLine("radio: ${device?.let { runCatching { it.name }.getOrNull() } ?: "?"} ${Link.maskMac(device?.address)}")
        appendLine("mode: ${if (kissSwitch.isChecked) "KISS TNC ON (shared link)" else "KISS TNC OFF (control only)"}")
        appendLine("link: ${if (link.connected) "connected via ${link.method}" else "not connected"}; connected at ${connectedAtLocal ?: "-"}")
        appendLine("firmware (GET_DEV_INFO): ${prober.devInfo?.firmwareText() ?: "not read"}")
        prober.firstBytesNote?.let { appendLine(it) }
        appendLine("counts: sent ${prober.sent}, replies ${prober.replied}, timeouts ${prober.timeouts}, KISS frames ${prober.kissFrames}, control frames ${prober.controlFrames}, events ${prober.notifications}, unrecognized ${prober.unrecognized}")
        appendLine("regions read: ${prober.regions.size}, channels read: ${prober.channels.size} (${prober.channels.values.count { it.configured }} programmed)")
        val f = synchronized(prober.flags) { prober.flags.toList() }
        appendLine("FLAGS (${f.size}):"); f.forEach { appendLine("  - $it") }
        appendLine("---- log ----")
        prober.allLines().forEach { appendLine(it) }
    }

    private fun copyReport() {
        val r = report()
        val text = if (r.length > 400_000) r.take(400_000) + "\n[truncated; use Share report for the full file]" else r
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("UV-PRO Probe report", text))
        toast("Report copied (${text.length} chars)")
    }

    private fun outDir(sub: String) = File(getExternalFilesDir(null), sub).apply { mkdirs() }
    private fun uri(f: File): Uri = FileProvider.getUriForFile(this, "com.noharbor.uvprobe.files", f)

    private fun shareReport() {
        val r = report()
        val f = File(outDir("reports"), "uvpro-probe-report-${stamp()}.txt").apply { writeText(r) }
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "UV-PRO Probe report ${stamp()}")
            putExtra(Intent.EXTRA_TEXT, if (r.length > 90_000) r.take(90_000) + "\n[truncated in message body; full report attached]" else r)
            putExtra(Intent.EXTRA_STREAM, uri(f)); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(i, "Share report"))
    }

    private fun saveBackup() {
        if (prober.channels.isEmpty()) { toast("Read channels first (Read ALL channels)"); return }
        val s = stamp()
        val dir = outDir("backups")
        val j = File(dir, "uvpro-backup-$s.json").apply {
            writeText(Backup.json(prober.devInfoHex, prober.devInfo?.firmwareText(), prober.settingsHex, prober.regions, prober.channels.values.toList(), now(), prober.currentRegion(), prober.lastBssBody?.hex()))
        }
        val c = File(dir, "uvpro-channels-chirp-$s.csv").apply { writeText(Backup.chirpCsv(prober.channels.values.toList())) }
        prober.log("INFO", "backup saved on phone: ${j.absolutePath} and ${c.name}")
        val i = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri(j), uri(c)))
            putExtra(Intent.EXTRA_SUBJECT, "UV-PRO backup $s"); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(i, "Save/share backup (e.g. Drive)"))
    }
}
