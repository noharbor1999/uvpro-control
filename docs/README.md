# Documentation index

Tested on: **BTECH UV-PRO, firmware 0.9.6** (`GET_DEV_INFO` softVer raw `0x0096`, radio menu `09.6-2`, hwVer 1, 30 channels, 6 groups), phone Android 12+ (tested on Android 17).

Evidence labels used everywhere:

* **VERIFIED**: seen on our radios in a logged session ([sample log](../samples/session-excerpt-fw0.9.6.log)).
* **DOCUMENTED**: described by benlink / HTCommander / BTECH, not re-tested by us.
* **GUESS**: our interpretation; may be wrong.

| Doc | Read it for |
|---|---|
| [connection.md](connection.md) | Finding the control RFCOMM channel, the **audio-channel trap**, connect order, how to verify a link |
| [protocol.md](protocol.md) | GAIA framing, status codes, **command table**, reply matching, timing and queueing, KISS + control coexistence, notifications |
| [settings-and-bss.md](settings-and-bss.md) | Bit maps of the settings block and BSS block, **Digital Mode**, channel record layout, other reply layouts |
| [groups-and-backup.md](groups-and-backup.md) | Switching groups (`SET_REGION`) and its side effects, **backup/restore pitfalls** |
| [troubleshooting.md](troubleshooting.md) | Symptom -> cause -> fix |
| [app-guide.md](app-guide.md) | Install, build, and what every button does |
| [legal-safety.md](legal-safety.md) | Part 97, licensing, PTT test gating, what stays blocked |
| [ptt-and-channel-writes.md](ptt-and-channel-writes.md) | **Push-to-talk over the audio service** and **channel-memory writes** (VERIFIED on hardware), flags-byte bit `0x04`, safety pattern |
| [status.md](status.md) | What is verified, what is open, version history |
| [sources-and-credits.md](sources-and-credits.md) | Upstream projects and licenses |
