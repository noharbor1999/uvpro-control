# Settings block, BSS block, Digital Mode, channel record

All offsets are **body indexes**: byte 0 is the first byte **after** the status byte in a reply (or the first payload byte of a write).
(The probe app's log prints "frame bytes N" counted from the command header; body index = N - 5.)
Bit positions are written as **masks** (`0x80` = the top bit). Layouts follow benlink (`settings.py`, `bss_settings.py`, `rf_ch.py`) and HTCommander (`radio_models.dart`) and were checked against firmware 0.9.6 replies.

## READ_SETTINGS / WRITE_SETTINGS: the 26-byte settings body

benlink documents 22 bytes. **Firmware 0.9.6 returns 26**: bytes 22-25 are new and unmapped (all zero on our radios). A write must send **the same length you read**: always read-modify-write the whole block, change only the bits you mean to, and refuse to write if the read length is not one you know (22 or 26).

| Byte | Mask | Field | Notes |
|---|---|---|---|
| 0 | `F0` | channel_a_lower | low nibble of channel A (0-based) |
| 0 | `0F` | channel_b_lower | low nibble of channel B |
| 1 | `80` | **scan** | |
| 1 | `40` | aghfp_call_mode | |
| 1 | `30` | **double_channel** (dual watch) | 0 off, 1 = A, 2 = B (HTCommander: 3 = C) |
| 1 | `0F` | squelch_level | 0-15 (ours: 2) |
| 2 | `80` | tail_elim | |
| 2 | `40` | auto_relay_en | |
| 2 | `20` | auto_power_on | |
| 2 | `10` | keep_aghfp_link | |
| 2 | `0E` | mic_gain | 0-7 |
| 2 `01` + 3 `E0` | | tx_hold_time | |
| 3 | `1F` | tx_time_limit | seconds (30 here) |
| 4 | `C0` | local_speaker | |
| 4 | `38` | bt_mic_gain | |
| 4 | `04` | adaptive_response | |
| 4 | `02` | dis_tone | |
| 4 | `01` | power_saving_mode | |
| 5 | `E0` | auto_power_off | |
| 5 | `1F` | auto_share_loc_ch | |
| 6 | `C0` | hm_speaker | |
| 6 | `3C` | positioning_system | |
| 6 `03` + 7 `F0` | | time_offset | |
| 7 | `08` | use_freq_range_2 | |
| 7 | `04` | ptt_lock | |
| 7 | `02` | leading_sync_bit_en | |
| 7 | `01` | pairing_at_power_on | |
| 8 | `F8` | screen_timeout | 20 here |
| 8 | `04` | kiss_upload_tx_msg | benlink name; HTCommander labels bits 1-2 of this byte `vfoX`: **the two sources disagree** |
| 8 | `02` | **kiss_en** | KISS TNC on (set on our radios while testing) |
| 8 | `01` | imperial_unit | |
| 9 | `F0` | channel_a_upper | high nibble of channel A |
| 9 | `0F` | channel_b_upper | high nibble of channel B |
| 10 | `C0` | wx_mode | |
| 10 | `3C` | noaa_ch | |
| 10 | `03` | vfo1_tx_power_x | |
| 11 | `C0` | vfo2_tx_power_x | |
| 11 | `20` | **dis_digital_mute** | **not** the "Digital Mode" menu switch (see below) |
| 11 | `10` | signaling_ecc_en | |
| 11 | `08` | ch_data_lock | |
| 11 | `07` | auto_share_loc_ch_upper | |
| 12 | `FF` | kiss_tx_delay | (benlink) unverified |
| 13 | `FF` | kiss_tx_tail | (benlink) unverified |
| 14 | `80` | vox_en | |
| 14 | `70` | vox_level | |
| 14 | `08` | dis_bt_mic | |
| 14 | `07` | vox_delay | |
| 15 | `80` | ns_en | |
| 15 | `78` | alarm_volume | |
| 15 | `04` | use_custom_location | |
| 15 | `02` | gpwpl_upload_en | |
| 15 | `01` | vfo1_mod_freq_x (start) | |
| 16-18 | | custom_location_lat | 24-bit signed |
| 19-21 | | custom_location_lon | 24-bit signed |
| 22-25 | | **unmapped (new on fw 0.9.x)** | zero on our radios |

### Channel A/B are split across two bytes

A channel number is 8 bits, but the settings block stores it as **two nibbles in two places**:

```
channel A = (body[0] >> 4) | (body[9] & 0xF0)
channel B = (body[0] & 0x0F) | ((body[9] & 0x0F) << 4)
```

Example (VERIFIED): `body[0]=0x55, body[9]=0x11` -> A = 5 | 0x10 = **21**, B = **21**. Setting channel A to 1 changed `0x02 -> 0x12` in byte 0 and left byte 9 at `0x00`. Channels >= 252 are VFO / NOAA slots.

### Example: WRITE_SETTINGS (set channel A = 1, VERIFIED)

```
radio now : 02 82 2E 1E 1A 1E 3C E0 A3 00 80 20 00 00 08 28 00 00 00 00 00 00 00 00 00 00   (26 B)
we send   : 12 82 2E 1E 1A 1E 3C E0 A3 00 80 20 00 00 08 28 00 00 00 00 00 00 00 00 00 00
TX FF 01 00 1A 00 02 00 0B 12 82 2E ...            (LEN = 0x1A = 26, opcode 0x0B)
RX FF 01 00 1B 00 02 00 09 06 12 82 2E ...         event type 6 (new settings) arrives FIRST (~70 ms)
RX FF 01 00 01 00 02 80 0B 00                      then the reply, status SUCCESS (~130 ms)
```

Then read back (twice, stable) and compare. We also diff **settings + BSS before/after** with field names, so an unintended change (for example a stale read overwriting a change made at the radio) shows up immediately.

## Digital Mode

Radio menu: *General Settings -> Digital Mode -> Enable*. Effect (author's observation + BTECH manual): while **on** (and Share Location off) the radio **receives** packet data but **does not transmit KISS data**; voice still transmits. **Other radio apps, including the official HT app, switch it ON automatically when they connect.**

**It is not in the settings block.** Neither benlink nor HTCommander names it. We found it by **diffing two captures**:

1. Capture settings + BSS with Digital Mode **OFF** (menu).
2. Switch it **ON** in the radio menu, capture again.
3. Diff: exactly **one bit** differs across both blocks:

> **BSS block, body byte 1, mask `0x10`. Digital Mode is ON when the bit is set.**
> benlink names that bit `should_share_location`.

```
Digital Mode OFF:  READ_BSS_SETTINGS body = 00 04 20 B4 ...
Digital Mode ON :  READ_BSS_SETTINGS body = 00 14 20 B4 ...      (settings block identical)
```

Caveats:

* **VERIFIED:** the bit flips with the menu switch (OFF -> ON -> OFF repeated, single bit difference).
* **VERIFIED (v0.2.2, firmware 0.9.6):** writing the BSS block with only that bit cleared (opcode 34 `WRITE_BSS_SETTINGS`, body `00 14 ...` → `00 04 ...`, 50 bytes) returns status SUCCESS, a read-back matches, and the radio menu shows Digital Mode unchecked. After the write, KISS TX works again. The same read-modify-write rules as for settings apply (change only that bit, same length, verify by read-back). The probe allows only that single-bit payload; every other BSS field stays blocked. See the [sample log](../samples/digital-mode-off-v0.2.2-fw0.9.6.log).
* Auto-off on connect uses the same path: if the bit is already clear it writes nothing (`already off`).
* The menu item and the "share location" name for the same bit may simply be BTECH reusing the bit; we only know they flip together, and that clearing the bit turns the menu item off.
* `dis_digital_mute` (settings byte 11, `0x20`) is a **different** thing; it was set (`true`) on our radios regardless of Digital Mode.

## READ_BSS_SETTINGS (beacon / APRS block)

Request payload `02` (benlink form) returns a **50-byte** body on fw 0.9.6; no payload (HTCommander form) returns **46 bytes**. The bit map we took from benlink also lists smart-beacon interval bits at bytes 50-51, which 0.9.6 does not send in either form; the 46-byte core layout is the same in both.

| Byte | Mask | Field |
|---|---|---|
| 0 | `F0` / `0F` | max_fwd_times / time_to_live |
| 1 | `80` | ptt_release_send_location |
| 1 | `40` | ptt_release_send_id_info |
| 1 | `20` | ptt_release_send_bss_user_id |
| 1 | **`10`** | **should_share_location = Digital Mode (see above)** |
| 1 | `08` | send_pwr_voltage |
| 1 | `04` | packet_format (set = APRS) |
| 1 | `02` | allow_position_check |
| 1 | `01` | unknown |
| 2 | `F0` | aprs_ssid |
| 2 | `08` | smart_beacon_en |
| 2 | `04` | mic_e_en |
| 2 | `02` | send_id_by_aprs |
| 3 | `FF` | location_share_interval (x 10 s; `B4` = 180 -> 1800 s) |
| 4-7 | | bss_user_id_lower |
| 8-19 | | ptt_release_id_info (12 chars) |
| 20-37 | | beacon_message (18 chars) |
| 38-39 | | aprs_symbol (table + code, e.g. `/k`) |
| 40-45 | | aprs_callsign (6 chars) |
| 46-49 | | bss_user_id_upper |

**Privacy note for logs:** this block contains your **callsign** and beacon text. Redact it before posting logs (the sample log in this repo replaces it with `N0CALL`).

## Channel record (READ_RF_CH reply, 25 bytes after status)

```
0      channel number (0-based)
1-4    TX: top 2 bits = modulation (0 FM, 1 AM, 2 DMR, 3 ?), low 30 bits = frequency in Hz
5-8    RX: same encoding
9-10   TX sub-audio (u16): 0 = none; 1..6699 = DCS code; >= 6700 = CTCSS in 0.01 Hz (7190 = 71.9 Hz)
11-12  RX sub-audio (same)
13     flags: 80 scan, 40 tx_at_max_power, 20 talk_around, 10 bandwidth wide, 08 pre-de-emphasis bypass,
              04 sign, 02 tx_at_med_power, 01 **tx_disable**
14     flags: 80 fixed_freq, 40 fixed_bandwidth, 20 fixed_tx_power, 10 mute
15-24  name, 10 bytes, zero padded, GBK-capable text
```
(Power: neither `40` nor `02` set = low, `02` = medium, `40` = high.)

Example (synthetic channel, structure real): `00 | 08 BB B7 C0 | 08 BB B7 C0 | 00 00 | 00 00 | 90 00 | 53 49 4D 50 4C 45 58 31 00 00` = channel 0, 146.520 MHz FM both ways, no tones, scan on, wide, low power, name `SIMPLEX1`.

`tx_disable` (`01` in flags byte 13) is how a channel is made **receive-only**; keep it set for anything outside your licensed TX bands.

## GET_HT_STATUS (6 bytes after status on fw 0.9.6)

| Byte | Mask | Meaning |
|---|---|---|
| 0 | `80` / `40` / `20` / `10` | powered on / **in TX** / squelch open / **in RX** |
| 0 | `0C` | dual-watch selection (off, A, B, C) |
| 0 | `02` / `01` | scan / FM radio on |
| 1 | `F0` | low 4 bits of the **current channel** |
| 1 | `08` / `04` / `02` | GPS locked / HFP connected / AOC (audio) connected |
| 2 | `F0` | RSSI 0-15 |
| 2 | `0F` | high 4 bits of the **current group** |
| 3 | `C0` | low 2 bits of the **current group** |
| 3 | `3C` | high 4 bits of the current channel |
| 4-5 | | **new on 0.9.6**, unmapped (`01 15` on ours) |

`current channel = ((byte3 & 0x3C) >> 2) << 4 | (byte1 >> 4)`; `current group = ((byte2 & 0x0F) << 2) | (byte3 >> 6)`.
Example: `80 51 00 04 01 15` -> powered on, channel `1<<4 | 5` = **21**, group **0**. After `SET_REGION 1` byte 3 became `44` -> group 1.

## Group names (READ_REGION_NAME)

The name field is a fixed **10 bytes**, zero padded, no terminator when all 10 are used (names longer than 10 characters are not stored on the radio; the BTECH app may keep its own label, unverified). A group that has never been named returns **zero name bytes** (reply is just `index`). HTCommander's `READ_REGION_NAME` writes pad to 10 too.
