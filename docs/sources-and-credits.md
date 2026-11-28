# Sources and credits

## Upstream projects (thank you)

| Project | License | What we used it for |
|---|---|---|
| [benlink](https://github.com/khusmann/benlink) (khusmann) | Apache-2.0 | The protocol map: `BasicCommand` enum (0..77), `settings.py` / `bss_settings.py` / `rf_ch.py` / `status.py` / `dev_info.py` bitfields, GAIA over RFCOMM. Issue #11 documented KISS and GAIA frames sharing one RFCOMM stream; issue #8 `GET_POSITION`. Docs: https://benlink.kylehusmann.com/benlink.html |
| [HTCommander](https://github.com/Ylianst/HTCommander) (Ylianst) | Apache-2.0 | The Android connect order (last good channel, insecure SDP first, fixed channels, probing), one-command-at-a-time discipline, `RadioSettings` byte layout, the "BS AOC" audio RFCOMM service, command reference: https://ylianst.github.io/HTCommanderSite/blogs/radio-command-protocol.html ; radios: https://ylianst.github.io/HTCommanderSite/radios.html |
| [flutter_benlink](https://github.com/SarahRoseLives/flutter_benlink), [BenshiCommander](https://github.com/SarahRoseLives/BenshiCommander) (SarahRoseLives) | no license file found | Read as references only (BenshiCommander not studied in depth). **No code or text taken.** |
| BTECH UV-PRO firmware changelog and software page | n/a | Public changelog lists firmware up to **0.9.3** (0.9.2 added a KISS-profile TX/RX frequency and power); our radios report **0.9.6** with no public notes; "back up before writing" advice. https://baofengtech.com/uv-pro-firmware-changelog/ |
| k0tfu, BLE KISS notes | n/a | One Bluetooth connection at a time; the BTECH app can't connect while KISS is on |
| FCC | n/a | 47 CFR Part 97 (97.113(a)(4), 97.119, 97.301) https://www.ecfr.gov/current/title-47/chapter-I/subchapter-D/part-97 |

## How the license applies

This repository is licensed under **GPL-3.0** (or later). See [LICENSE](../LICENSE) and [NOTICE](../NOTICE).

benlink and HTCommander are **Apache-2.0**. This repo's Kotlin is an **independent implementation**: we read their published definitions and verified them on hardware, we did not copy source files. The protocol facts (opcode numbers, bit positions) are factual descriptions of the radio's behavior. We keep their attribution in [NOTICE](../NOTICE). Apache-2.0 is compatible with GPL-3.0; those projects remain under Apache-2.0. The prebuilt APK also bundles Apache-2.0 libraries (AndroidX, Material Components, Kotlin stdlib); those notices are preserved in NOTICE.

## What is new here (not from the upstream projects)

All of these come from our own sessions on firmware 0.9.6 ([sample log](../samples/session-excerpt-fw0.9.6.log)):

* The **audio-channel trap** and a verification handshake that avoids it.
* Firmware **0.9.6 layout changes**: settings body 22 -> 26 B, device-info body 10/11 -> 12, status body 2/4 -> 6, BSS body 50 B (benlink-form request; 46 B for the HTCommander-form), battery voltage in mV, group names a fixed 10 bytes.
* **Digital Mode** = BSS body byte 1 mask `0x10`, found by diffing; other apps turn it on at connect; it blocks KISS TX while voice works. **Clearing that bit with `WRITE_BSS_SETTINGS` turns Digital Mode off and restores KISS TX** (verified on firmware 0.9.6).
* `REGISTER_NOTIFICATION` types 5 and 6 -> INVALID_PARAMETER yet type-6 events still arrive; **type 15** event; `dataRxd` duplicates the KISS frame.
* **SET_REGION side effects** and the **restore-group-first** rule.
* Timing numbers (reply latencies, settle times).
