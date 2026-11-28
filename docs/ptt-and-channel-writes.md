# Findings: audio-link PTT and channel-memory writes
Hardware: BTECH UV-PRO, firmware 0.9.6, Android phone, Bluetooth Classic.

## 1. Push-to-talk works over the radio's audio RFCOMM service (no PTT command exists)
- Service UUID `39144315-32FA-40DB-85ED-FBFEBA2D86E6` (separate RFCOMM channel from the SPP control/KISS link).
- **Open it INSECURE** (`createInsecureRfcommSocketToServiceRecord`), retry ~700 ms apart (first attempts can fail in <100 ms right after the control link connects), fall back to insecure RFCOMM channel 2. **Never the secure socket**: the radio closes a secure audio socket after ~1 s and then drops the whole control link.
- With the insecure socket the link opened on the first attempt every time and stayed up for the whole 6.5 s watch window. The radio sends no bytes on an idle audio link.
- TX audio: SBC, 32 kHz mono, 16 blocks, 8 subbands, loudness allocation, bitpool 18 → 44-byte frames (`9C 71 12 crc`). Packet = `7E 00` + up to 6 frames with HDLC-style escaping (0x7D/0x7E → `7D`, byte^0x20) + `7E`. End of transmission: `7E 01 00 01 00 00 00 00 00 00 7E`.
- The radio keys itself when audio arrives on the link. Measured: TX-start status event +428 ms after the button press (including the VFO select write and its confirmation). TX stops after the end frame.
- Dual-watch pattern that keeps a data channel clean: data (KISS) on VFO A, voice on VFO B. Press = write the settings block with only the double_channel bits (byte 1, mask 0x30) changed to B; release = end frame, wait for TX stop, select A, verify the settings block is byte-identical to the pre-press baseline. Verified PASS on hardware; transmission confirmed by a second radio.
- Observation: on the radio's own screen the active-side highlight did not visibly move to B and the red TX LED seemed not to light on a short first press, although the transmission was received. Do not use the front panel as the pass criterion.
- Event notifications (REGISTER_NOTIFICATION types 1 = HT status, 6 = settings) are per connection: re-register after every reconnect. The radio often sends no reply to the register request itself.

## 2. Channel memory write (WRITE_RF_CH, opcode 14) works
- Payload = the 25-byte record exactly as READ_RF_CH returns it: id, TX freq (BE, Hz, modulation in the top 2 bits), RX freq, TX tone, RX tone, flags (scan 0x80, txMax 0x40, talkAround 0x20, wide 0x10, preDeEmph 0x08, sign 0x04, txMed 0x02, txDisable 0x01), flags2, name (10 B).
- Reply: `00 02 80 0E <status> <slot>`. Read-back is byte-identical to what was written; restoring the original empty record (`<id> 00×12 54 00…`, flags 0x54) is byte-identical too. Settings block and neighbouring slots unchanged. Proven twice on one slot.

## 3. Safety pattern used (recommended for anyone building on this)
- Full backup (device info, groups, every channel, settings, BSS) before the first write of a connection.
- Allow WRITE_RF_CH only for pre-registered exact records (slot id == record id, slot < channel count, never VFO/NOAA slots ≥ 250, TX frequencies inside 136–174 / 400–520 MHz); write one slot at a time, read back, roll back already-written slots on the first mismatch.
- Keep firmware/programming opcodes and HT_SEND_DATA / DO_PROG_FUNC blocked.

## 4. Not yet proven
- Multi-preset programming from a QR: PROVEN (Radio Chat v2.7.0 programmed a second radio, Nov 27; no log). Still open: whether slot ids are per group/region.
- Group (region) restore together with channel restore.
- KISS frames missed while the radio sits on VFO B (needs a periodic sender during PTT).
- Mic audio quality/levels on air; whether the open audio link mutes the radio speaker on receive.

## 5. The radio sets flag bit 0x04 itself (Nov 28)
- A simplex record written with flags `0x10` (wide only) read back as `0x14`. Everything else in the record was identical.
- Every record the radio has stored carries 0x04 (empty slots `0x54`, programmed channels `0x1C` / `0x94` / `0xD4`). benlink and HTCommander call the bit `sign` but don't say what it does.
- Recommendation: write 0x04 on new records. When verifying, treat a read-back that differs only by the radio *setting* 0x04 as success and log it. Any other difference is a real mismatch.
- Rollback (rewriting the slot's original record) was verified on hardware after that mismatch.
- The CTCSS list must include 151.4 Hz (in use on real repeater channels). Some 50-tone tables omit it.

See [status.md](status.md#channel-record-fields-24-bytes-after-the-slot-id) for which channel-record fields are verified.
