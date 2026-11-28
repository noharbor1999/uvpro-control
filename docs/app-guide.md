# UV-PRO Probe: install, build, use

UV-PRO Probe is a small Android app (package `com.noharbor.uvprobe`) that connects to a paired UV-PRO, verifies it found the control link, and lets you **read** everything and make a few **guarded** changes. It is a research tool, not a polished radio app. It transmits **only** in the gated push-to-talk test (v0.2.3+, off by default; see below and [legal-safety.md](legal-safety.md)).

Requirements: Android 12+ (API 31+), a UV-PRO on firmware 0.9.6 (other firmware: read-only features are likely fine, **writes are untested**), the radio **already paired** in Android's Bluetooth settings. Permissions: *Nearby devices* (`BLUETOOTH_CONNECT`), and *Microphone* (`RECORD_AUDIO`) only when you arm the PTT test with the microphone. No location, no internet.

## Install

**From a release (APK):**

1. Download `UVProProbe-vX.Y.Z-debug.apk` and `SHA256SUMS.txt` from the GitHub **Releases** page. Check the hash (`sha256sum -c SHA256SUMS.txt`).
2. On the phone: allow "install unknown apps" for your browser/file manager, open the APK, install. Or from a computer with USB debugging: `adb install -r UVProProbe-vX.Y.Z-debug.apk`.
3. It is a **debug-signed** build (not from the Play Store). Android may warn; that is expected.

**Build it yourself:** see [`probe-app/README.md`](../probe-app/README.md).

## First run

1. Close the BTECH app, HTCommander and any KISS/chat app (one Bluetooth client at a time).
2. Tap **Pick radio** and choose your UV-PRO (the list shows bonded devices; the address is masked).
3. Set the switch **"Radio's KISS TNC is ON"** to match the radio's menu (General Settings -> KISS TNC). This only labels the report; it changes nothing on the radio.
4. Tap **Connect**. The log shows `opened ...; verifying`, then `verify ...: control link: GET_DEV_INFO reply`. If it says **AUDIO stream** for a channel it skips it automatically.
5. If a red banner appears (audio stream, or no replies), tap Connect again after power-cycling the radio ([troubleshooting.md](troubleshooting.md)).

## The buttons

| Section / control | What it does |
|---|---|
| **Pick radio / Connect (Disconnect)** | Choose the bonded device; connect with the verified fallback order ([connection.md](connection.md)) |
| **Radio's KISS TNC is ON** + **How?** | Labels the test mode in the report; "How?" explains toggling the TNC on the radio |
| **Link banner (red)** | Audio stream seen, or no control replies. The app **stops sending** until you reconnect |
| **Refresh state** | Reads settings + BSS and shows key settings and the **Digital mode** chip (ON / OFF / ? until the bit is learned) |
| **Auto digital-mode-off on connect** | Default **ON**. After a successful connect, reads BSS and, if Digital Mode is on, writes only byte 1 bit `0x10` clear, then verifies. If already off, logs `already off` and writes nothing. Turn the switch off if you want to leave Digital Mode alone |
| **Digital mode off** | Asks for confirmation, then the same write as auto-off: read BSS, clear bit `0x10` only, write, read back. Does **not** require *Enable controls*. Confirmed on firmware 0.9.6: radio menu unchecked, KISS TX works again |
| **Restore from backup...** | Lists saved auto-backups. v0.2.2 backups include `currentRegion`; restore is coded to `SET_REGION` first, then write settings, and verify the group. **Unit-tested only, not yet hardware-tested.** Needs *Enable controls* |
| **Revert to pre-write snapshot** (appears after a warning) | Writes the settings snapshot taken just before the last write |
| **Capture Digital OFF / Capture Digital ON / Forget learned bit** | The **Digital Mode finder**: capture with the radio menu's Digital Mode OFF, switch it ON in the menu, capture again; the single differing bit is learned and watched. (this is how we found BSS byte 1 mask `0x10`; v0.2.1 learns it from the finder, and you can use the finder to check other firmware) |
| **Run safe read set** | Device info, status, settings, battery, volume, frequency ranges, groups, BSS, APRS path, GPS position |
| **Device info / Status / Settings / Groups / Freq ranges / APRS path** | Each of those reads on its own, decoded in the log, with the raw hex |
| **Battery % / Voltage / Volume** | `READ_STATUS` types 4 and 2, `GET_VOLUME` |
| **GPS position / Beacon [2] / Beacon []** | `GET_POSITION` (rounded in the log unless "Show exact GPS hex" is ticked); `READ_BSS_SETTINGS` in the benlink form (`[2]`) and the HTCommander form (`[]`) |
| **Read ch # / Read all / Stop** | Read one channel (0-based) or all channels one at a time (~1.5 s for 30) |
| **Live watch (listen only)** | Registers for events 1, 5, 6, 14 and logs every KISS frame and control frame with timestamps; shows counters. Close other chat apps; send a packet from another radio to see traffic |
| **Enable controls (writes settings)** | Off at every start; asks for confirmation. Turns on the five controls below plus restore. See safety below |
| **Set ch A / Set ch B** | Type the channel (0-based) in the number box, tap, confirm. Read-modify-write of the settings block (only the A/B nibbles) |
| **Set group** | `SET_REGION` with the number from the box; then reads status to confirm, then diffs. A/B and scan may change legitimately |
| **Dual watch on / off, Scan on / off** | Toggle those bits in the settings block |
| **Read settings** | Re-read the settings block |
| **Copy report / Share report / Save backup** | Report text (log + counters + firmware); **Save backup** writes JSON + CHIRP CSV. **Scrub reports before posting** ([troubleshooting.md](troubleshooting.md#collecting-a-useful-bug-report)) |
| **Show KISS frame hex / Show exact GPS hex** | Off by default so reports don't carry message text or precise position |

Files are written under the app's own folder (`Android/data/com.noharbor.uvprobe/files/{auto-backups,backups,reports}`). Use the Share buttons or `adb pull` to get them off the phone.

## What the safety layers do

* **Allow-list**: only 11 read opcodes plus notification (un)register for types 1, 5, 6, 14 (13 is refused because it turns GPS on). With *Enable controls* on, `WRITE_SETTINGS` (exactly 22 or 26 body bytes) and `SET_REGION` (1 byte). Independently of that switch, the **Digital mode off** path may send a `WRITE_BSS_SETTINGS` whose payload was pre-registered as "the current BSS block with only bit `0x10` cleared".
* **Hard block-list**: channel-memory writes, `HT_SEND_DATA`, `DO_PROG_FUNC` (PTT/alarm), volume set, frequency set, any BSS write other than the Digital Mode bit, tones, unlock, firmware group 10, ... Frames are re-checked at the last moment (`Proto.gaia`). Unit tests assert that, over all opcodes 0..32767, only the allow-listed ones can ever be built.
* **Diff guard**: a settings write may only change channel A/B, scan and dual watch (`Controls.checkAllowedDiff`); a squelch change, for example, is refused.
* **Backups**: a settings snapshot before every write; a full backup (settings, group names, all channels, CHIRP CSV) before the first write of each connection.
* **Read-back**: every write is read back (stable) and compared; the result is `PASS` or `FAIL`, with a warning banner and one-tap revert for anything unintended.

## Versions

| Version | Notes |
|---|---|
| 0.2.2 | **Current tested release** (Digital Mode off and auto-off on connect hardware-tested; group-aware restore unit-tested only). See [status.md](status.md) |
| 0.2.1 | Link verification (audio trap), connect order like HTCommander, per-connection reset, reply matching with retries, write guard, Digital Mode finder, restore picker (settings only, did not restore the group) |
| 0.2.0 | Live watch, first controls. **Landed on the audio channel via fixed-channel fallback** (fixed in 0.2.1) |
| 0.1.x | Read-only probe |

## PTT test (side B) and channel write test (v0.2.3 / v0.2.4)

| Control | What it does |
|---|---|
| **Data channel (A) / Voice channel (B)** | Slot numbers used by the test; A must differ from B, B must be programmed with TX allowed |
| **Arm PTT test (TRANSMITS on side B)** | Asks for confirmation, then: stable settings read as the baseline, dual watch on with A selected, events registered, audio link opened last (insecure socket, retried; never the secure socket) |
| **Hold to talk (side B)** | While held: select B, stream the microphone (or the 1 kHz tone) as SBC; on release: end-of-audio frame, wait for TX stop, select A, verify settings are byte-identical. 30 s cap |
| **Send a 1 kHz tone instead of the microphone** | Test tone for checking the link without speaking |
| **Test audio link (no PTT)** | Opens the audio link, watches 6 s, closes; nothing is transmitted |
| **Channel write test** | Writes ONE preset (name `PROBETEST`, TX disabled) into a spare empty slot, reads it back, then restores the slot exactly |

