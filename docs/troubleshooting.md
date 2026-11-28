# Troubleshooting

| Symptom | Likely cause | Fix |
|---|---|---|
| Connects, but every command times out, and the first bytes seen are `7E 00 9C 71 12 ...` | You are on the radio's **audio** RFCOMM service (e.g. a fixed-channel fallback hit channel 2) | Verify each candidate before using it ([connection.md](connection.md)). Close it, never write to it, try the next candidate. Prefer SDP lookup of the SPP UUID |
| Connect succeeds in ~150 ms, then **no bytes at all**, no replies | The radio's Bluetooth stack is in a stale/half-open state (often after an abrupt disconnect) | Close every Bluetooth client (BTECH app, HTCommander, KISS apps), **power-cycle the radio**, toggle phone Bluetooth. If still stuck: forget the radio in Android and re-pair via the radio's Pairing menu |
| Socket `connect()` fails or drops right away | Another app holds the link (only one client at a time), or the SDP record advertises a channel the radio refuses | Close other apps; let the fallback order try insecure SDP -> secure SDP -> fixed channels |
| Replies arrive but the app shows wrong battery voltage (e.g. 75 V) | HTCommander's `/100` scale | Battery voltage is **millivolts** (`/1000`) on this radio |
| A write is refused with "length not in known sizes", or the settings body is 26 bytes | Firmware 0.9.x returns a **26-byte** body (benlink: 22) | Accept 22 and 26, write back the exact length you read |
| `REGISTER_NOTIFICATION` replies status 5 (INVALID_PARAMETER) | Types 5 and 6 are not registrable on 0.9.6 | Ignore it; type-6 and type-1 events still arrive. Register 1 (and 14) only. **Never register 13** (turns GPS on) |
| Each received packet appears twice | KISS frame **and** `dataRxd` event (type 2) | Use one source ([protocol.md](protocol.md#5-kiss-and-control-on-the-same-link)) |
| Radio **receives** KISS but won't **transmit** KISS data; voice PTT works | **Digital Mode** is on (other radio apps turn it on at connect) | Turn it off in the radio menu, or tap **Digital mode off** in the probe (clears BSS body byte 1 mask `0x10`; [settings-and-bss.md](settings-and-bss.md#digital-mode)). Leave **Auto digital-mode-off on connect** on so the next connect does it for you. Disconnect other radio apps |
| KISS TNC off after testing | You switched it off for a KISS-off test | Radio menu: General Settings -> KISS TNC -> ON |
| After a restore the **group is wrong** | The group isn't in the settings block | Restore group first ([groups-and-backup.md](groups-and-backup.md)) |
| Channel A/B/scan changed by themselves after switching group | Normal: the radio loads the new group's settings | Re-read after ~0.8 s; don't treat as a failed write |
| A KISS parser shows "bogus KISS frames" | Parsing an audio stream, or swallowing a GAIA frame that follows a stray `C0` | Verify the link; resync on `FF 01` after FENDs |
| Unknown notification type 15 | New on 0.9.6, seen when the group is changed on the radio itself | Ignore / log it |
| Group name looks cut off (e.g. "Simplex gro") | Names are a fixed **10 bytes** on the radio | Not a bug; longer labels are not stored in the radio |
| Commands "randomly" time out when you send fast | Too many commands in flight | **One command at a time**; wait for the reply (and for IN_PROGRESS to finish) |
| A write seems to do nothing | Some firmware gives no clear reply; the event/read-back is the truth | Read back (stable) and compare |
| Probe shows a red WARNING after a group switch (A/B/scan changed) | Expected side effect | See groups-and-backup.md; anything *else* changed is the real warning |

## Collecting a useful bug report

Use **Share report** in the app (log + counters + firmware). **Before posting**, scrub: callsign, Bluetooth MAC (the app masks the first four bytes; the last two still appear, remove them too), channel and group names, frequencies you don't want public, GPS lines, beacon text, phone model. Include: radio model, firmware (from `GET_DEV_INFO`), phone model + Android version, which apps were open, and the verification lines (`LINK verify ...`).
