# Galaxy Z Fold 8: Phase 0 baseline

Date: 2026-12-07. Build: Apods 1.1.0, release, from `main` at `2e17378`.
Phone: SM-F971B, One UI 9 (`ro.build.version.oneui=90000`), Android 17 (SDK 37), build `F971BXXS4AZK5`.
AirPods: AirPods Pro 3, paired with the Fold.

## Screens

| Screen | Pixels | Density | Size in dp |
|---|---|---|---|
| Cover (folded) | 1248 × 1972 | 420 | ~475 × 751 |
| Inner (unfolded) | 2448 × 1848 | 420 | ~932 × 704 |

Folding and unfolding does not restart `MainActivity`: it handles the configuration change itself.

## What works (seen in the log)

- **Auto-connect on lid open, through Companion pairing alone (no Shizuku).** Lid open at 08:32:59.9 led to a direct Companion pairing connect. The Bluetooth link was up at +1.9 s and the AirPods control connection was ready at +7.9 s.
- **Battery reporting:** left, right and case, with primary bud role detection.
- **Ear detection:** pause on one bud out, resume after 1.7 s on it going back in.
- **Listening modes:** each switch was echoed by the AirPods within about 1 s (`0x0D` values 02, 03 and 04).
- **Equalizer:** attached to YouTube Music's audio session.
- **Disconnect:** clean when the AirPods go back in the case.
- **User feedback:** "that felt seamless".

## What to look at

1. **The first control connection is dropped.** It connected at 08:33:02.2, sent the handshake, got nothing back, and hit end of file at 08:33:04.9. The retry at 08:33:05.1 worked straight away. This costs about 3 s of the 7.9 s it takes to connect. The likely cause is opening the control connection before Samsung's Bluetooth stack has finished setting up audio. Phase 2: compare with the OPPO phones, and consider waiting for audio to connect, or a shorter first timeout.
2. **The AirPods settings arrive late.** The full settings dump (`0x09` burst) only arrived at 08:33:37, right after the first listening-mode write, not when the connection became ready at 08:33:07. Until then the screen may show stale settings. Phase 2: check whether OPPO gets the dump on connect, and whether a settings request is needed.
3. **The inner screen layout is stretched.** At 932 dp every element spans the full width:
   - the battery cards are about 290 dp wide each
   - the mode selector buttons are spread about 270 dp apart
   - the bottom nav is spread across the screen

   Only the top of the Pods screen fits in 704 dp of height. This is the case for Phase 3 (navigation rail, two panes, capped width).
4. **The wording is OPPO-specific:** the onboarding, Settings and Pods banner text names ColorOS 17 (Phase 1).

## Not set up or not tested on this phone

- Shizuku is not installed, so the Shizuku auto-connect path is untested.
- Apods notification access and its accessibility service are off. Head gestures and the stem-press camera shutter are untested.
- The Apods quick-settings tile has not been added. 7 widget entries are registered but were not checked on the cover screen.
- The 80% charge hold is reported as off (`0x3B=0x02`) and was not toggled in this run.
- The connection pop-up on lid open was not checked: nothing in the log shows whether it appeared.

## Permissions at baseline

Granted: Bluetooth connect and scan, notifications, pop-up (`SYSTEM_ALERT_WINDOW`).
Apods is exempt from battery optimisation and its background service is running.
The Companion pairing points at the same address as the bonded AirPods.
The default Java on this PC is too old for Gradle: build with `JAVA_HOME` set to Android Studio's `jbr`.
