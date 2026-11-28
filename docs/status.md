# Status: what is verified, what is open

Last updated: Nov 27, 2026 (evening). Tested hardware: **two BTECH UV-PRO handhelds, firmware 0.9.6 (`09.6-2`), hwVer 1**, one phone (Android 17, API 37). Probe versions v0.1.0 -> **v0.2.2**.

## Verified on hardware (firmware 0.9.6)

* SDP-insecure connect (3.0 s) with a listen-first verification; the audio service is detectable by `7E 00 9C 71`.
* GAIA framing, replies (`|0x80`, status byte), events (opcode 9).
* Reads: `GET_DEV_INFO`, `GET_HT_STATUS`, `READ_SETTINGS` (26 B), `READ_BSS_SETTINGS` (46/50 B), `READ_RF_CH` (30/30), `READ_REGION_NAME` (6), `READ_FREQ_RANGE`, `GET_APRS_PATH`, `GET_POSITION`, `READ_STATUS` (percent, voltage mV), `GET_VOLUME`.
* Writes: `WRITE_SETTINGS` for channel A, channel B, dual watch on/off, scan on/off; each read back and diffed (all PASS). `SET_REGION` group 0 -> 1 -> 0.
* KISS + control on one link: 183 commands / 181 replies / 0 timeouts with KISS on. `dataRxd` duplicates each received KISS frame.
* Notifications 1, 2, 6, 14 observed; types 5 and 6 reject registration (INVALID_PARAMETER) while type 6 events still arrive; type 15 observed once.
* Digital Mode = BSS body byte 1 mask `0x10` (single-bit diff, repeated OFF/ON/OFF).
* Other apps (the official HT app) turn Digital Mode ON when they connect; with it on, KISS TX is blocked and voice PTT still works. (Owner's observation; the probe did not cause it.)
* **`WRITE_BSS_SETTINGS` clearing only byte 1 bit `0x10` (`14` → `04`)** returns status SUCCESS, read-back matches, and the radio menu shows Digital Mode unchecked. After that, KISS TX works again (owner confirmed). Sample: [`../samples/digital-mode-off-v0.2.2-fw0.9.6.log`](../samples/digital-mode-off-v0.2.2-fw0.9.6.log).
* Auto digital-mode-off on connect, when the bit is already clear, logs `already off` and writes nothing.

## Open / not verified

| Item | State |
|---|---|
| **Group-aware backup/restore** (save `currentRegion`, `SET_REGION` first on restore, then settings; verify group in the read-back) | **Unit-tested only** (not yet run on hardware) |
| Meaning of notification **type 15** | GUESS "group changed on the radio", body = new group |
| Reading **another group's channels** (is `READ_RF_CH n` relative to the active group?) | Not tested (GUESS: yes) |
| Whether a restore with the wrong group overwrote the other group's stored A/B/scan | Not tested |
| Notifications 2 and 6 **without** registering at all | Not tested (we always registered 1, 5, 6, 14) |
| Unmapped bytes: settings 22-25, status 4-5, device info 11, BSS 46-49 | Zero (or constant) on our radios; meaning unknown |
| `kiss_tx_delay` / `kiss_tx_tail` (settings 12, 13), `vfoX` vs `kiss_*` at settings byte 8 bits 1-2 | benlink and HTCommander disagree; our radios show 0/0 and `A3` |
| Other firmware, UV-50PRO, GA-5WB, VR-N76, VR-N7500 | Untested here; same protocol family per benlink/HTCommander |
| BLE transport | Not used |
| `WRITE_RF_CH`, `WRITE_REGION_CH`, `WRITE_REGION_NAME`, `FREQ_MODE_SET_PAR`, `SET_TIME`, FM radio commands | Not tested (blocked in the app) |
| Why the radio's control link occasionally goes silent after an abrupt disconnect | GUESS: stale Bluetooth state; power-cycling fixes it |

## Version history

| Ver | Date (ET) | Highlights |
|---|---|---|
| 0.1.0 / 0.1.1 | Nov 27 | Read-only probe; Material 3 UI. First real run: 93/93 control replies, 0 timeouts with KISS on |
| 0.2.0 | Nov 27 | Live watch, first controls (A/B, scan, dual watch, group) with backup + read-back. **Fell onto the audio channel** after SDP failed |
| 0.2.1 | Nov 27 | Link verification, HTCommander-style connect order, per-connection reset, first-valid-reply matching, write guard + diff + revert, Digital Mode finder, restore picker. Tested |
| 0.2.2 | Nov 27 | Digital mode off (read, clear bit 0x10, write, verify): **hardware PASS**, radio menu unchecked, KISS TX works again. Auto-off on connect: already-off path PASS. Group-aware restore (SET_REGION first): **unit-tested only**, not yet hardware-tested. Type 15 events decoded with a raw payload dump. A harmless log FLAG (`no decoder for WRITE_BSS_SETTINGS`) appears on the write reply; the status byte is still read correctly. |

## How to help

Run the **Digital mode finder** and **Share report** on your firmware and radio (UV-PRO, UV-50PRO, ...), scrub it ([troubleshooting.md](troubleshooting.md#collecting-a-useful-bug-report)), and open an issue with the firmware string from `GET_DEV_INFO`, frame sizes, and whether the Digital Mode bit is the same.
