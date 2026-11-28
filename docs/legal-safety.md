# Legal and safety notes

**This is not legal advice.** Rules differ by country. The notes below are written from a US amateur-radio (FCC Part 97) point of view because that is where the author operates.

## Licensing

* The UV-PRO / UV-50PRO are **amateur-band radios**. Transmitting on them in the US requires an **amateur license**, and you are responsible for everything the station transmits (you are the control operator).
* They are **not** certified for GMRS/FRS/MURS or public-safety use. Do not use them there. Keep any channel outside your licensed TX bands **receive-only** (`tx_disable` in the channel record, see [settings-and-bss.md](settings-and-bss.md#channel-record-read_rf_ch-reply-25-bytes-after-status)).
* Identify with **your own** callsign as the rules require (47 CFR 97.119). Put placeholders (N0CALL) in anything you publish.

## Push-to-talk: local and gated only

The protocol can press the radio's buttons remotely (`DO_PROG_FUNC`, including `MAIN_PTT`, `SUB_PTT` and `ALARM`) and can carry transmit audio over the Bluetooth audio service.

* `DO_PROG_FUNC` (remote button presses) stays **hard-blocked** in the probe, with unit tests.
* Since v0.2.3 the probe has a **push-to-talk test** that streams the phone microphone (or a 1 kHz test tone) over the audio service. The radio keys itself when audio arrives. It is meant for a **local** operator: the phone is next to the radio and you hold the on-screen button the whole time. It is off by default and needs an arm switch plus a confirmation. It transmits only on VFO side B, has a 30 s hard cap, and releases on button-up, app-to-background, disconnect or link loss. Every press is logged with timings.
* Keying a transmitter from another device can still raise Part 97 **control-operator, remote-control and telecommand** questions (47 CFR 97.109, 97.213). You are the control operator; identify with your own callsign, and check the rules that apply to you.
* Failure modes: a stuck stream could keep the radio on the air. The test ends every transmission with the end-of-audio frame, waits for the radio's TX-stop event, and returns to side A.
* Channel-memory writes (`WRITE_RF_CH`) are limited to one pre-registered record in an empty slot, with a backup, read-back and rollback.

## Content of transmissions

Do not use any protocol discussed here to hide the meaning of an amateur transmission (47 CFR 97.113(a)(4)). Authentication tags are fine as long as the content stays readable. Keep your frames in the clear.

## Safety of your radio and data

* **Back up before you write.** `WRITE_SETTINGS` replaces a whole block; a wrong bit-pack silently changes tones, power or TX-disable. The app backs up, diffs, and offers a revert. Do the same in your own code.
* **Firmware drift.** The protocol is reverse-engineered. BTECH can change layouts in any update (firmware 0.9.6 already added bytes to four reply types). Gate writes on known firmware and **length-check every block**.
* **Test on one radio you can afford to re-program**, and keep CHIRP or the official app handy to restore it.
* **Privacy.** Settings/BSS blocks and logs can contain your callsign, beacon text, GPS position and channel names. Scrub before sharing.
* **Bluetooth is not a security boundary.** A paired phone can reconfigure the radio; pair only what you own.
* **Don't register the position notification (type 13)** unless you want the radio's GPS on.
* **Don't run two apps against the radio**; the link allows one client.

## Trademarks and warranty

BTECH, Baofeng, Benshi and UV-PRO are trademarks of their respective owners; this project is unaffiliated. Provided **as-is, without warranty** (GPL-3.0 sections 15 and 16). You are responsible for what you do with your radio.
