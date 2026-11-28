# uvpro-control: controlling a BTECH UV-PRO over Bluetooth

Everything we learned about talking to a **BTECH UV-PRO** handheld (firmware **0.9.6**, menu shows `09.6-2`) from a phone over
**Bluetooth Classic**: how to find the right RFCOMM channel, the frame format, the command set, the settings bit maps,
how to switch channels and groups, how to keep control commands and KISS packet data on one link, and every trap we fell into.
Plus a small Android app (**UV-PRO Probe**) that does it all, so you can see it work on your own radio.

> **Status:** protocol notes and the app (**UV-PRO Probe v0.2.4**) are **field-tested on two UV-PRO handhelds, firmware 0.9.6** (Nov 2026). Verified: Digital Mode off (BSS byte 1 bit `0x10`); **local push-to-talk over the radio's Bluetooth audio service** (heard on a second radio); **channel-memory write (`WRITE_RF_CH`) with read-back and rollback**. Group-aware restore is unit-tested only. Findings: [docs/ptt-and-channel-writes.md](docs/ptt-and-channel-writes.md).
> Other firmware, the UV-50PRO, GA-5WB, VR-N76 and friends use the same Benshi protocol family but are **untested here**.
> Nothing in this repo is affiliated with or endorsed by BTECH / Baofeng Tech / Benshi.

## What's in here

| Path | What |
|---|---|
| [`docs/`](docs/README.md) | The write-up: link discovery, framing, command table, settings/BSS bit maps, groups, notifications, KISS coexistence, timing, backup/restore, troubleshooting, legal |
| [`probe-app/`](probe-app/) | Full Android (Kotlin) source of UV-PRO Probe, with unit tests |
| [`samples/`](samples/) | Scrubbed session excerpts (callsign, MAC, names, GPS replaced): [v0.2.1 protocol tour](samples/session-excerpt-fw0.9.6.log), [v0.2.2 Digital Mode off](samples/digital-mode-off-v0.2.2-fw0.9.6.log) |
| Releases (GitHub) | Prebuilt debug APK + SHA-256 |

## Quick start (about 5 minutes)

1. Phone: Android 12+ (API 31+). Radio: UV-PRO, already **paired** with the phone in Android Bluetooth settings.
2. Close every other app that talks to the radio (BTECH app, HTCommander, your own KISS app). **Only one Bluetooth client can hold the control link at a time.**
3. Install the APK (see [docs/app-guide.md](docs/app-guide.md#install)), open **UV-PRO Probe**, tap **Pick radio**, then **Connect**.
4. The log should say `control link: GET_DEV_INFO reply` within a few seconds. Tap **Run safe read set** to read device info, status, settings, groups, channels, battery.
5. Optional: turn on **Enable controls** (off at every start) to set channel A/B, dual watch, scan and switch group. Every write is backed up first and read back.

Something wrong? Start with [docs/troubleshooting.md](docs/troubleshooting.md). The two classics: the app landing on the radio's **audio** channel
(`7E 00 9C 71 ...`), and a radio that was left in a half-open state (power-cycle it).

## The 60-second protocol summary

```
phone -> radio   FF 01 00 LEN  00 02 CMD  [payload]          GAIA frame over RFCOMM / SPP (UUID 00001101-...)
radio -> phone   FF 01 00 LEN  00 02 CMD|0x80 STATUS [body]  reply = same command with 0x80 set, then a status byte
radio -> phone   FF 01 00 LEN  00 02 09  TYPE [body]         unsolicited event notification (command 9, no reply bit)
```

* `LEN` = payload length, **not** counting the 4 command bytes (`00 02 CMD`: group `00 02` + 16-bit opcode, here `00 CMD`). Frame size = `LEN + 8`.
* Control frames and KISS (`C0 ... C0`) packet frames share the same byte stream. With the TNC on, every received packet arrives **twice**: as a KISS frame and as a `dataRxd` event.
* The radio also offers a second RFCOMM service that streams **audio** (`7E 00 9C 71 12 ...`). Never write commands to it, and always verify a channel before using it.
* **Digital Mode** (a radio-menu switch that other radio apps turn on when they connect) is **BSS block, body byte 1, mask `0x10`**. While it is on, the radio will not transmit KISS data (voice PTT still works). Details: [docs/settings-and-bss.md](docs/settings-and-bss.md#digital-mode).
* Switching **group** (`SET_REGION`, opcode 60) makes the radio load that group's settings, so channel A/B and scan **change as a side effect**. When restoring a backup, restore the group **first**.

## Safety and legal (please read)

* **This is amateur radio equipment.** In the US you need an amateur license to transmit on it, and you are the control operator for anything it sends. Nothing here is legal advice.
* **The probe app transmits only in one gated test.** Since v0.2.3 it has a **push-to-talk test**: off by default, armed with a switch plus a licence/ID confirmation, the operator holds an on-screen button with the phone next to the radio, audio goes over the radio's Bluetooth audio service on VFO side B, 30 s cap, released when the button is lifted, the app goes to the background or the link drops. It also has a **one-slot channel write test** (spare empty slot, TX disabled, read back, then restored). Everything else that could transmit or reprogram the radio stays hard-blocked in code (`DO_PROG_FUNC` incl. remote PTT buttons, `HT_SEND_DATA`, firmware, tones, other BSS writes), with unit tests. You are the control operator; see [docs/legal-safety.md](docs/legal-safety.md).
* The protocol is **reverse-engineered**. A wrong write can change tones, power or TX-disable on your radio. **Back up first** (the app does, and exports CHIRP CSV), test on one radio, and expect firmware updates to change layouts.
* Don't use any of this to obscure the meaning of an amateur transmission (47 CFR 97.113(a)(4)). Identify with your own callsign.
* UV-PRO / UV-50PRO are amateur-only radios. Do not use them on GMRS/FRS/MURS or public-safety frequencies.
* **Everything is at your own risk, provided as-is (see LICENSE).**

## Credits

This work stands on other people's reverse engineering. **Please star and support them.**

* **[benlink](https://github.com/khusmann/benlink)** (Kyle Husmann, Apache-2.0): Python library; its protocol definitions (command enum, settings/BSS/channel bitfields, GAIA over RFCOMM) were the map. benlink issue #11 documented KISS and GAIA coexisting on one RFCOMM link.
* **[HTCommander](https://github.com/Ylianst/HTCommander)** (Ylianst, Apache-2.0): Flutter/Android client and protocol reference (connect order, insecure-socket-first, one-command-at-a-time, `RadioSettings` layout, SPP channel probing, the "BS AOC" audio service). Also its published command reference and Home Assistant notes.
* **[flutter_benlink](https://github.com/SarahRoseLives/flutter_benlink)** and **[BenshiCommander](https://github.com/SarahRoseLives/BenshiCommander)** (SarahRoseLives): read as references. They carry no license file we could find, so **no code or text from them is used** here.
* BTECH's public firmware changelog and manual, k0tfu's BLE-KISS notes (one connection at a time).

Our code is original Kotlin; the protocol facts (opcodes, bit positions) are the same facts those projects document, re-verified on real hardware where marked. See [NOTICE](NOTICE) and [docs/sources-and-credits.md](docs/sources-and-credits.md).

## License

[GPL-3.0](LICENSE) (GNU General Public License v3.0 or later). See [NOTICE](NOTICE).

benlink and HTCommander, the sources of the protocol maps, remain [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0). This repo's Kotlin is an independent implementation (no source copied). Apache-2.0 is compatible with GPL-3.0.
