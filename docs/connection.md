# Connecting: RFCOMM channels, the audio trap, and verification

## What the radio exposes

The UV-PRO is a Bluetooth **Classic** device (it also has BLE; we did not use it). Over Classic it offers at least two RFCOMM services:

| Service | What it carries | How to reach it |
|---|---|---|
| **Control / SPP** | GAIA control frames `FF 01 ...` and, if the radio's KISS TNC is on, KISS frames `C0 ... C0` on the **same** stream | SDP lookup of UUID `00001101-0000-1000-8000-00805F9B34FB` (Serial Port Profile) |
| **Audio ("BS AOC")** | Streaming **32 kHz mono SBC** audio, framed with `0x7E`; also carries transmit audio | UUID `39144315-32FA-40DB-85ED-FBFEBA2D86E6` (named in HTCommander) |

The RFCOMM **channel numbers are not stable or well-advertised**. HTCommander observed SPP on channels 1 and 4 and notes that the SDP record "can advertise a server channel the firmware then refuses". On our radio, SDP lookup by the SPP UUID worked (insecure socket) in one run and failed in another, and the fallback to fixed channel 2 landed on the audio service.

## The audio-channel trap (this cost us an evening)

If your fallback walks fixed RFCOMM channels (1, 2, 3 ...), **one of them is the audio service**. A socket that *opens successfully* is not proof it is the control link.

Symptoms (all VERIFIED on firmware 0.9.6):

* The first bytes arriving, **without you sending anything**, are `7E 00 9C 71 12 ...` repeating. `7E` is the frame delimiter, `9C` is the **SBC syncword**, `71` = 32 kHz / 16 blocks / mono. It is audio.
* Every GAIA command you send times out (we sent 99, got 0 replies).
* A KISS parser run over that stream "finds" bogus KISS frames at every `C0` byte inside the audio.

What we did and did not break: nothing keyed the radio, because no voice/PTT command was ever sent and audio TX frames are `7E`-framed, not GAIA. But **never write into an audio link**: it also carries transmit audio.

Detection rule that works (see `Sbc.looksLikeAudio` in `probe-app`):

* in the received bytes, the sequence `7E 00 9C`, **or** `9C 71 1x` (x = 0..F), appears at least once.

## Verification handshake (do this for every candidate socket)

1. Open the socket. **Do not send anything yet.**
2. **Listen 700 ms.** Audio services start streaming by themselves. If the audio signature appears: close, remember "this channel is audio" for this radio, move on.
3. Otherwise send one `GET_DEV_INFO` frame: `FF 01 00 01 00 02 00 04 03`. Wait up to 1.5 s for a reply to opcode 4.
4. No reply: send it **once more** (some firmware drops the first bytes right after connect; it is a read-only command) and wait until 4 s total.
5. A reply to `GET_DEV_INFO` = **control link verified**. Keep it.
6. Unknown framing (long junk that is neither GAIA nor audio) -> close, skip.
7. Silent for 4 s (not audio) -> close, remember it as a last-resort candidate, keep trying others. Use it only if nothing else answers, and warn the user.

Verified timing on a good run: socket opened in 2.3 s, `GET_DEV_INFO` reply 52 ms after it was sent, whole connect 3.0 s.

## Connect order (what v0.2.1 does)

Follows HTCommander's Android plugin, plus a verification step:

1. The **last channel that verified as control** for this radio (remembered in memory for the session).
2. **SDP insecure** `createInsecureRfcommSocketToServiceRecord(SPP_UUID)` (null authentication; HTCommander does this first).
3. **SDP secure** `createRfcommSocketToServiceRecord(SPP_UUID)`.
4. **Fixed channels 1, 4, 2, 3, 5 ... 12**, insecure (via reflection on `createInsecureRfcommSocket(int)`), skipping channels already seen carrying audio.
5. **Secure channel 1** as a last resort.

Each candidate goes through the handshake above. Also: call `cancelDiscovery()` before connecting, add a watchdog that closes a socket stuck in `connect()` (we use 10 s for SDP sockets, 6 s for fixed channels), and sleep ~300-400 ms after closing a failed candidate.

Tips:

* **Only one Bluetooth client at a time.** A second app connecting steals or blocks the link. Close the BTECH app, HTCommander and any KISS app first.
* **Android permission:** `BLUETOOTH_CONNECT` is enough to connect to an already-paired device. No location or scan permission is needed if you let the user pick from bonded devices.
* **Reset all per-connection state on every connect** (reply queue, stream buffers, "first bytes" notes, counters). v0.2.0 kept the previous connection's state and produced misleading reports ("first bytes 7E 00 9C 71" shown for a link that had received nothing).
* The radio sometimes stays "stuck" after an abrupt disconnect: SDP-secure then connects in 157 ms but the stream is **silent** (no bytes at all, no replies). Fix: close every client, power-cycle the radio, toggle phone Bluetooth, and if needed forget the radio in Android and re-pair via the radio's Pairing menu. (Cause is GUESS; the fix is what worked for us and for other UV-PRO users.)
