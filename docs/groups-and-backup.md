# Groups (regions), their side effects, and backup/restore pitfalls

The radio calls them **groups** in the menu and the protocol calls them **regions**. A UV-PRO on fw 0.9.6 reports 6 groups and 30 channels (`GET_DEV_INFO`).

## Switching group: SET_REGION (opcode 60)

```
TX  FF 01 00 01 00 02 00 3C 01          switch to group 1 (0-based)
RX  FF 01 00 1B 00 02 00 09 06 02 82 ...   event type 6: the NEW settings block (arrives first, ~0.64 s)
RX  FF 01 00 07 00 02 00 09 01 82 51 00 44 01 15   event type 1: status, group now 1
RX  FF 01 00 01 00 02 80 3C 00          reply, status SUCCESS (~0.72 s after the command)
```

* Payload is a single byte, the group index (0-based). Validate it against the group count from `GET_DEV_INFO` first.
* The reply takes **~0.7 s**, longer than anything else we sent. Give it a 1.5 s timeout and **do not retry** it; check the result with `GET_HT_STATUS` (current group is in the status bytes, see [settings-and-bss.md](settings-and-bss.md#get_ht_status-6-bytes-after-status-on-fw-096)).
* **VERIFIED** in the log: the radio acted on the command and reported group 1; the same command back to group 0 works too.

### Side effects (this surprised us)

Switching group makes the radio **load that group's saved state**. In our test (group 0 -> 1) the settings block changed on its own:

| Field | Before (group 0) | After (group 1) |
|---|---|---|
| channel A | 21 | 0 |
| channel B | 21 | 2 |
| scan | off | **on** |

Everything else we diff (squelch, mic gain, BSS block, KISS bits, ...) stayed the same. So:

* **Channel A, channel B and scan belong to the group.** Don't treat a changed A/B/scan after `SET_REGION` as an error; do flag anything else.
* **The channel numbers in READ_SETTINGS are relative to the active group.** (GUESS, consistent with HTCommander listing 6 banks x 30 = 180 channels: `READ_RF_CH n` most likely reads slot *n of the active group*. We only read group 0's 30 channels, so we have **not verified** how to read another group's channels. Switch group first and re-read.)
* Switching group on the radio's own controls sends a type-1 event and, on 0.9.6, an unknown **type 15** event ([protocol.md](protocol.md#4-notifications-events)).
* Allow ~0.8 s after `SET_REGION` before reading settings or status; the settings event can arrive before that.

## Backup and restore pitfalls

### 1. The group is **not** part of the settings block

`WRITE_SETTINGS` cannot change the group, and a backup of the settings block does not contain it. The group lives in the **status** (`GET_HT_STATUS`) and is changed only by `SET_REGION`.

**What went wrong for us (VERIFIED):** the probe's "restore from backup" wrote the saved settings block (channel A/B = 21/21) back and its read-back said **PASS**, but the radio stayed in **group 1** (left there by a group test). The settings block only describes the *active* group, so the restore wrote group 0's channel A/B/scan into whatever group was active (whether the radio also kept that as group 1's stored values is **unverified**). The checker compared settings only, so nothing complained; the owner noticed the wrong group on the radio's screen and switched it back by hand.

**Rules:**

1. Save the **current group** (from `GET_HT_STATUS`) in every backup, next to the settings block, BSS block, device info, group names and channels.
2. To restore: **`SET_REGION(saved group)` first**, wait ~0.8-1 s, **verify with `GET_HT_STATUS`**, then take a stable read of the settings block, then write A/B/scan/dual watch from the backup, then read back.
3. Verify **both** group and settings after a restore.
4. If the group on the radio is different from the one in the backup, restore the group first, **then** compare. Never write group 0's settings block while group 1 is active.

v0.2.2 implements this: full backups save `currentRegion`, restore sends `SET_REGION` first, waits, verifies the group with `GET_HT_STATUS`, then writes the settings block, then verifies both. **That restore path is unit-tested only; it has not been run on hardware yet.** The Digital Mode write *was* hardware-tested in the same build (see [status.md](status.md)).

### 2. Always read-modify-write, with a stable read

Take **two identical reads** (300 ms apart) before computing a write. An early version matched replies by opcode only and used a stale reply from a timed-out read as "current", which can overwrite a change made at the radio. Send back the **same length** you read (26 bytes on 0.9.6), changing only the bits you intend; refuse to write if the length isn't known.

### 3. Snapshot + diff around every write

Before: save the settings block (hex) and read the BSS block. After: read back, diff **settings and BSS with field names**, and flag anything unintended in red, with a one-tap "revert to the pre-write snapshot". Allow-list the bits a control may change (we allow only A/B nibbles, scan, dual watch) and have a test that proves other bits are refused.

### 4. A backup is more than the settings block

What the probe saves (JSON, plus a CHIRP-style CSV and the raw settings hex): device info, firmware string, settings block (hex), group names, all channel records (decoded + raw hex). CHIRP CSV lets you keep CHIRP in sync; **check it in CHIRP before importing it into any radio**.

### 5. Backups and logs contain personal data

Settings and BSS blocks can hold your **callsign, beacon text, a custom GPS location**; channel names often say where you are. Treat backups and reports as private; scrub them before posting (see the sample log header for what we replaced).

### 6. Don't blame your write for a Digital Mode flip

We chased a "write bug" for an hour: Digital Mode kept turning on. The cause was **another radio app connecting** (the official HT app turns Digital Mode on). Our app never writes that bit (in v0.2.1). Check which apps connected before debugging your own writes.
