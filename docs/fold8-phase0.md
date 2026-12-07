# Galaxy Z Fold 8: Phase 0 baseline

Date: 2026-12-07. Build: Apods 1.1.0, release, from `main` at `cf725a3` (the merge of #8).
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

## Phase 2 results (2026-12-07)

- **Dead first channel: fixed.** When media audio connects and the AirPods control channel has had no answer for 600 ms, Apods reopens it (`ConnectionStateMachine.restartSessionIfHandshakeUnanswered`). On the Fold the first answer now arrives 2.1–2.2 s after lid open (it was 5.6 s); two lid-open runs, 08:50 and 08:53.
- **Settings dump: still open** (solved later, see below). It doesn't arrive even when the first channel works (08:50: none in 30 s), so the dead channel isn't the cause. Resending `SOURCE_FEATURE_CAPABILITIES` (`0x4D`) after the first answer was tried at 08:53: the AirPods dropped the whole link (AACP, HFP and A2DP) 0.5 s later, so it was reverted. Next: compare with an OPPO phone under the same conditions, and check what the Diagnostics packet log shows for the first 30 s.
- **Samsung Camera:** the generic matcher already picks its "Take picture" button (`center_button_container`); a regression test now covers it. The camera picker starts on the phone's default camera app, and Samsung Camera is a preset. Not tested on the phone: the Camera Remote accessibility service is off.

## Phase 3 result

The inner screen keeps the single-column phone layout on purpose. A navigation rail with a two-pane Pods screen was tried and turned down. The existing layout fits the unfolded screen without clipping in both orientations.

## Follow-up results (2026-12-07, after #9 merged)

- **Settings dump: not a Fold problem.** A full packet trace showed the cause was a second phone. The OPPO X10 also runs Apods and was trying to connect to the AirPods at the same lid-open. The AirPods only send their settings to the phone they treat as active. That phone is announced in a packet carrying its own Bluetooth address followed by `01 01`, and the other phone is held back or dropped.
  - With the X10's Bluetooth off, three lid-opens on the Fold (09:17, 09:18 and 09:19) each got the full settings within 4 s of the first answer. That held whether or not the channel was reopened.
  - With the X10's Bluetooth on (09:21), the X10 took the AirPods 3 s after the Fold had connected, and the Fold was dropped.
  - The link dropping after the `0x4D` resend at 08:53 was most likely the same two-phone contest. The resend stays out anyway.
  - Two phones running Apods near the same AirPods will still compete at lid-open. This was left as it is on purpose.
  - For lid-open tests, turn Bluetooth off on any other phone running Apods first.
- **Camera shutter: works.** The Camera Remote service was turned on over adb, and the stem trigger was set to Single Press.
  - One stem squeeze took a photo in Samsung Camera.
  - The app's test shutter took a photo both times it was tried.
  - Samsung Camera only writes the file once you leave the camera, so the photo can look missing at first.
  - `uiautomator dump` pauses other accessibility services while it runs, so Camera Remote reads as off during a dump. Use screenshots to check its status.
- **Setup wording.** One UI 9 calls the Accessibility list "Installed apps", not "Downloaded apps". This is fixed in #10.
