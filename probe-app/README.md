# UV-PRO Probe (Android source)

Kotlin / Android app, package `com.noharbor.uvprobe`, version in `app/build.gradle.kts` (currently **0.2.2**). See [`../docs/app-guide.md`](../docs/app-guide.md) for use and [`../docs/`](../docs/README.md) for the protocol.

## Layout

```
app/src/main/java/com/noharbor/uvprobe/
  Proto.kt       opcode names, allow-list / block-list, GAIA framing, stream splitter (GAIA + KISS), audio detector,
                 and the single-bit WRITE_BSS_SETTINGS path that clears Digital Mode
  Link.kt        RFCOMM connect order and link verification
  Prober.kt      one-command-at-a-time request/reply engine, reads, watch, write guard, group switch,
                 Digital Mode off, group-aware restore
  Decode.kt      reply decoders (device info, status, settings, channel, BSS, notification type 15, ...)
                 that flag unexpected sizes
  SettingsMap.kt named bit maps for the settings and BSS blocks, diff, Digital Mode "learned bit"
  Controls.kt    allowed edits to the settings block (channel A/B, scan, dual watch) and the diff check
  Kiss.kt        KISS frame description for the live log
  Backup.kt      JSON + CHIRP CSV export (includes currentRegion)
  MainActivity.kt  UI (programmatic Material 3)
app/src/test/    JVM unit tests (36): allow-list over opcodes 0..32767, stream splitter, decoders, bit maps,
                 Digital Mode write guard, SET_REGION-first restore
```

## Build

Needs: JDK 17+ (we build with 21), the Android SDK (platform 36), internet for Gradle/AGP downloads. The Gradle wrapper is included (Gradle 9.9.2, Android Gradle Plugin 9.5.2, Kotlin built into AGP).

```bash
cd probe-app
echo "sdk.dir=/path/to/your/Android/sdk" > local.properties      # gitignored
export JAVA_HOME=/path/to/jdk-21                                  # optional if java is on PATH
./gradlew assembleDebug testDebugUnitTest
```

Output goes to **`gradle-out/`** instead of the usual `build/` (set in the root `build.gradle.kts`; delete that line if you prefer `build/`). The APK is `app/gradle-out/outputs/apk/debug/app-debug.apk`; install it with `adb install -r`.

The APK is debug-signed. If you publish your own build, sign it with your own key.

## Tests

`./gradlew testDebugUnitTest` runs the JVM tests. They prove, among other things, that across opcodes 0..32767 only the allow-listed ones pass through `Proto.build` / `Proto.gaia`, with and without controls enabled; that a settings write may only change channel A/B, scan and dual watch; and that the only BSS write accepted is the payload that clears Digital Mode (body byte 1, mask `0x10`). Restore is unit-tested to send `SET_REGION` first; that path is not yet hardware-tested.

## Safety

Read `../docs/legal-safety.md` before you change the allow-list. Do not add transmit, PTT or channel-memory writes without thinking through Part 97 control-operator rules and without backups. The only BSS write this app may send is the Digital Mode bit; every other BSS field stays blocked.
