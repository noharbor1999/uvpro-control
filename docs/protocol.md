# Protocol: GAIA framing, commands, notifications, timing

Everything here was observed on **UV-PRO firmware 0.9.6** unless labelled DOCUMENTED. Layouts come from benlink / HTCommander and were re-checked against real replies. Where firmware 0.9.6 differs from what those projects documented for older firmware, it is called out.

## 1. Framing (Bluetooth Classic / RFCOMM)

```
byte:   0   1   2      3     4  5    6  7     8...
        FF  01  flags  LEN   00 02   00 CMD   payload
        |   |   |      |     '------'-------- command = group16 (00 02 = "basic") + opcode16
        |   |   |      '-- payload length, NOT counting the 4 command bytes
        |   |   '-- flags: bit 0 = a 1-byte checksum follows the payload (never seen set; HTCommander does not send one)
        '---'-- start-of-frame marker
total frame size = LEN + 8   (+1 if the checksum flag is set)
```

* **Reply**: same group, opcode with **0x8000** set (so the byte before the status is `80`, e.g. `00 02 80 04` is the reply to `00 02 00 04`). The first payload byte of a reply is a **status byte**; the reply body follows it.
* **Notification** (unsolicited event): opcode **9** (`EVENT_NOTIFICATION`) with **no** reply bit. The first payload byte is the **event type**, then the event body (no status byte).
* Big-endian everywhere. Frequencies are in Hz in the channel record (see settings-and-bss.md).
* There is no checksum on the control link in practice. Delimit by `LEN`.

Example (verified): `GET_DEV_INFO`

```
TX  FF 01 00 01 00 02 00 04 03                       LEN=1: the payload "03" (benlink and HTCommander both send 03)
RX  FF 01 00 0D 00 02 80 04 00 06 01 04 01 00 96 D0 68 1E 54 00 00
                        '-- 80 04 = reply to opcode 4;  00 = status SUCCESS;  then 12 body bytes
```

Body of that reply on 0.9.6 (index after the status byte): `0` vendorId `06`; `1-2` productId `0104`; `3` hwVer `01`; `4-5` softVer `0x0096` = **0.9.6**; `6` flags `D0` (bit `80` has FM radio, bit `40` has medium power, low 2 bits + top nibble of `7` = group count); `7` `68` -> **6 groups**, bit `08` NOAA, bit `04` GMRS, `02` VFO, `01` DMR (all off here); `8` **30 channels**; `9` high nibble = 5 frequency ranges; `10` flags (noise reduction `80`, smart beacon `40`); `11` new in 0.9.x, unmapped (`00`).

### Status codes (first byte of every reply)

| # | Name | Meaning (as seen) |
|---|---|---|
| 0 | SUCCESS | |
| 1 | NOT_SUPPORTED | |
| 2 | NOT_AUTHENTICATED | |
| 3 | INSUFFICIENT_RESOURCES | |
| 4 | AUTHENTICATING | |
| 5 | INVALID_PARAMETER | **VERIFIED**: `REGISTER_NOTIFICATION` for types 5 and 6 returns this (see notifications) |
| 6 | INCORRECT_STATE | |
| 7 | IN_PROGRESS | **Not final.** Keep waiting for the real reply |

## 2. Command table

Opcode numbers follow benlink's `BasicCommand` enum (0..77). "Our test" = what we actually did on 0.9.6. "Blocked" = hard-blocked in the probe app and not tested by us.

### Used and verified on firmware 0.9.6

| Op | Name | Request payload | Reply body (after status) | Our test |
|---|---|---|---|---|
| 4 | GET_DEV_INFO | `03` | 12 B, see above | VERIFIED |
| 5 | READ_STATUS | `00 04` = battery percent, `00 02` = battery voltage (u16 type) | `00 04 36` = type 4, 54 %. `00 02 1D 55` = type 2, **0x1D55 = 7509 mV** (millivolts, not HTCommander's /100) | VERIFIED |
| 6 | REGISTER_NOTIFICATION | 1 byte = event type | Types 1 and 14: no reply, but an immediate event with current state. Types 5 and 6: reply `INVALID_PARAMETER` | VERIFIED |
| 10 | READ_SETTINGS | none | **26-byte settings body** (benlink documents 22; 0.9.6 adds 4 bytes) | VERIFIED |
| 11 | WRITE_SETTINGS | the **whole** 26-byte body | status only (`00`). The radio sends a type-6 event first | VERIFIED (channel A/B, scan, dual watch) |
| 13 | READ_RF_CH | 1 byte = channel number (0-based) | 25-byte channel record | VERIFIED (30/30) |
| 20 | GET_HT_STATUS | none | 6-byte status (benlink 2-4 B + 2 new bytes on 0.9.6) | VERIFIED |
| 22 | GET_VOLUME | none | `04 0F`: volume 4 (0..15), second byte `0F` | VERIFIED |
| 33 | READ_BSS_SETTINGS | none -> 46 B body; `02` -> **50 B** body. Both work on 0.9.6 | BSS block | VERIFIED |
| 34 | WRITE_BSS_SETTINGS | the **whole** 50-byte (or 46-byte) body, with only byte 1 bit `0x10` cleared | status only (`00`) | VERIFIED (Digital Mode off: `14`→`04`; see [settings-and-bss.md](settings-and-bss.md#digital-mode)) |
| 39 | READ_FREQ_RANGE | none | 4-byte entries: low (u16, 14 bits MHz + 2 type bits), high | VERIFIED |
| 60 | SET_REGION | 1 byte = group index (0-based) | status `00`, **~0.7 s after the command**; events first | VERIFIED |
| 72 | GET_APRS_PATH | none | ASCII `WIDE1-1,WIDE2-1` (zero-padded) | VERIFIED |
| 73 | READ_REGION_NAME | 1 byte = group index | `index` + **10-byte name** (zero padded; an unused group returns **no** name bytes) | VERIFIED |
| 76 | GET_POSITION | none | GPS fix: lat/lon as signed 24-bit / 30000, alt, speed, heading, time, accuracy (fw >= 0.8.5) | VERIFIED (replied while the radio's status said GPS not locked, so treat the fix as possibly stale) |

### Documented elsewhere, **not tested by us** (blocked in the probe app)

| Op | Name | Notes |
|---|---|---|
| 14 | WRITE_RF_CH | Writes a whole channel record (slot id + 24 B). VERIFIED with read-back and rollback (see ptt-and-channel-writes.md). The probe allows only its one-slot test record: a wrong bit silently changes tone/power/tx_disable |
| 31 | HT_SEND_DATA | Sends packet data over the control link (HTCommander does APRS/Winlink this way). Transmits |
| 35 | FREQ_MODE_SET_PAR | Tune a frequency without touching memory. Retunes the radio |
| 23 | SET_VOLUME | |
| 25-28 | RADIO_* | FM broadcast radio |
| 58, 59 | WRITE_REGION_CH, WRITE_REGION_NAME | |
| 66 | DO_PROG_FUNC | "Press a button" remotely, **including MAIN_PTT/SUB_PTT and ALARM**. Deliberately never used |
| 70 | SET_TIME | HTCommander sends it at connect |
| 71 | SET_APRS_PATH | |
| 12 | STORE_SETTINGS | |
| 65 | UNLOCK | |
| 9, 57 | EVENT_NOTIFICATION, RX_DATA | Events arrive as opcode 9; 57 is a command-side counterpart |
| group 10 | firmware commands | Never |
| 43 | SET_IS_DIGITAL_SIGNAL | Name suggests Digital Mode but it is **not** the radio-menu switch we found; purpose unknown, untested |

Full list of names/numbers: `Proto.NAMES` in [`probe-app/.../Proto.kt`](../probe-app/app/src/main/java/com/noharbor/uvprobe/Proto.kt).

## 3. Matching replies, timing, queueing

The radio is a small embedded device. Treat the link as **half duplex, one command in flight**:

* **One command at a time.** Send, wait for the reply, then send the next. Bulk reads overrun some radios (HTCommander does the same). Our reply queue holds exactly one pending request.
* **A reply completes the request** when it carries the expected opcode (and, for commands that echo an id, the same id: channel number, group index, battery type). Replies that arrive late for an earlier timed-out request must be **logged and ignored**. In v0.2.0 we matched by opcode only and a late `READ_SETTINGS` reply was once used as if it were fresh. Don't.
* **Typical latencies (VERIFIED)**: reads 10-60 ms, occasionally 300 ms; `WRITE_SETTINGS` reply 100-140 ms after the send; `SET_REGION` reply ~**0.7 s**; the whole 30-channel read about 1.5 s.
* **Timeouts**: use a few seconds for reads (we use 2.5-4 s), retry a read up to 2 more times with waits x1, x1.5, x2, pause ~250 ms between attempts. **Never blindly re-send a write**; re-read to see whether it applied.
* **IN_PROGRESS (7)** is not final. Keep waiting.
* Some commands have **no reply** at all (`REGISTER_NOTIFICATION` for types 1 and 14). Don't treat "no reply" as failure for those; confirm with the event.
* **Settle times we use after writes**: ~400-900 ms before reading back; ~800 ms after `SET_REGION` before reading status. Take a **stable read** (two identical reads, 300 ms apart) before computing a write.
* **Notifications are not ordered after replies.** For writes the radio sends the event (type 6, the new settings block) **before** the reply. Don't conclude "reply didn't come" when an event arrives first.
* Notifications registered via `REGISTER_NOTIFICATION` reset when the radio power-cycles.

## 4. Notifications (events)

Event frame: `FF 01 00 LEN 00 02 00 09 TYPE body`.

| Type | Name (benlink/HTCommander) | Body | Notes (VERIFIED unless noted) |
|---|---|---|---|
| 1 | htStatusChanged | same 6 bytes as `GET_HT_STATUS` (no status byte) | Sent immediately on registering, and whenever TX/RX, squelch, group, scan changes |
| 2 | dataRxd | first byte `80` (looks like a fragment header with the final-fragment flag; GUESS) + the received packet (the same bytes the KISS frame carries) | Delivered **without registering**. See KISS coexistence |
| 5 | htChChanged | | `REGISTER_NOTIFICATION [5]` -> **INVALID_PARAMETER** |
| 6 | htSettingsChanged | the full 26-byte settings body | `REGISTER_NOTIFICATION [6]` -> **INVALID_PARAMETER**, **but type-6 events were delivered anyway** (always-on, or enabled another way; we did not test without registering) |
| 14 | freqModeStatusChanged | 14 zero bytes | Immediate on registering |
| 13 | positionChange | | **Do not register**: it turns the radio's GPS on |
| **15** | **unknown** | 1 byte, `00` | **New on 0.9.6, not in benlink/HTCommander.** Seen exactly once, when the group was switched **on the radio itself** from group 1 back to group 0; the type-6 and type-1 events with the new group (0) followed 2.4 s later. **GUESS:** "group changed", body = new group index. It was *not* sent when we changed group by `SET_REGION` |

Other known types (DOCUMENTED, not seen): 3 newInquiryData, 4 restoreFactorySettings, 7 ringingStopped, 8 radioStatusChanged, 9 userAction, 10 systemEvent, 11 bssSettingsChanged, 12 dataTxd.

## 5. KISS and control on the same link

With the radio's **KISS TNC ON** (radio menu), the same RFCOMM stream carries both formats. **VERIFIED:** 183 commands, 181 replies, **0 timeouts** with KISS on; KISS frames and GAIA frames interleave cleanly. (Matches benlink issue #11.)

* Parse the stream for **both** frame types: `FF 01 ...` (length-delimited) and `C0 ... C0` (KISS, with `DB DC`/`DB DD` escapes).
* Each packet the radio **receives** shows up **twice**: as a KISS frame, and as an `EVENT_NOTIFICATION` type 2 (`dataRxd`) whose body is a fragment byte `80` + the packet. If your app consumes both you will see duplicates. Pick one source (KISS keeps working without the control protocol).
* **A GAIA frame that directly follows a stray `C0` must not be swallowed** into a KISS frame. A lone trailing FEND (`C0`) is normal after a KISS frame; resync on `FF 01`.
* KISS frame structure (when you want to send): standard KISS, port 0, command 0 = data. Whether the radio transmits it depends on **Digital Mode** (see below).
* The BTECH phone app cannot connect while KISS is on (k0tfu): that is the one-connection limit, not the protocol.

### Digital Mode blocks KISS TX

The radio-menu switch *General Settings -> Digital Mode -> Enable* matters for KISS: with it **on** and Share Location off, the radio **receives** data (KISS RX and `dataRxd` still work) but **won't transmit KISS data**; **voice PTT still works**. Other radio apps (the official HT app and others) **turn it on automatically when they connect**, which is how a working KISS setup suddenly stops transmitting. Where the flag lives: [settings-and-bss.md](settings-and-bss.md#digital-mode).
