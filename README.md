<p align="center"><img src="docs/images/icon.png" width="128" alt="Apods icon"></p>

<h1 align="center">Apods</h1>

<p align="center">A native Android companion app for AirPods Pro 3. No root needed.</p>

<p align="center"><b>Latest release: <a href="https://github.com/miztaadam/apods/releases/tag/v1.2.0">Apods 1.2.0</a></b> · <a href="https://github.com/miztaadam/apods/releases/download/v1.2.0/Apods-1.2.0.apk">Download the APK</a></p>

Apods talks to your AirPods over the same Bluetooth protocol an iPhone uses, so you get the controls Android normally hides: noise control modes, ear detection, battery for each bud and the case, stem controls, and more. It's built for reliability on phones that are aggressive about killing background apps, especially OPPO and OnePlus phones running ColorOS and Samsung phones running One UI.

> [!NOTE]
> Apods is an independent project. It is not affiliated with, endorsed by, or connected to Apple Inc. AirPods is a trademark of Apple Inc.

## Screenshots

<p align="center">
  <img src="docs/images/screenshots/pods.png" width="240" alt="Pods screen: battery for each bud and the case, listening modes and sensor switches">
  <img src="docs/images/screenshots/audio.png" width="240" alt="Audio screen: 3-band EQ and headphone accommodation">
  <img src="docs/images/screenshots/settings.png" width="240" alt="Settings screen: theme picker, light or dark mode and stem controls">
</p>

The Pods screen in Midnight, Ember, Glacier, Orchid and Wallpaper:

<p align="center">
  <img src="docs/images/screenshots/theme-midnight.png" width="150" alt="Midnight theme">
  <img src="docs/images/screenshots/theme-ember.png" width="150" alt="Ember theme">
  <img src="docs/images/screenshots/theme-glacier.png" width="150" alt="Glacier theme, light">
  <img src="docs/images/screenshots/theme-orchid.png" width="150" alt="Orchid theme">
  <img src="docs/images/screenshots/theme-wallpaper.png" width="150" alt="Wallpaper theme, light">
</p>

Screenshots use demo data.

## Features

**Everyday**
- Battery for the left bud, right bud and case, including the case's last known level after you close it
- Noise control: Noise Cancellation, Transparency, Adaptive and Off. A mode only shows as changed once the AirPods confirm it.
- Automatic ear detection that pauses and resumes media
- Conversational Awareness, Personalized Volume and Adaptive Noise Control switches
- Auto-connect when you open the case or put a bud in
- A pop-up when you open the case, a status notification (which you can hide), and a Quick Settings tile

**Controls and sound**
- Stem settings: press speed, press-and-hold duration, which modes press-and-hold cycles through, swipe to change volume, call controls
- 3-band EQ and bass boost, applied on the phone to music apps
- Android Spatializer toggle
- Loudness cap, sleep detection that pauses playback, case sounds
- An 80% charge hold that stays the way you set it, with "Held at N%" shown while the case holds a bud
- Rename your AirPods

**Look**
- Six themes: Obsidian, Midnight (pure black, good for OLED), Ember, Glacier, Orchid and Wallpaper (Material You colours). There's also a System / Light / Dark switch.
- Home screen widgets for battery and controls that follow the theme and the phone's light or dark mode, with larger layouts when you make them taller

**Extras**
- **Find My:** a signal-strength radar, the last place your AirPods were connected, and a loud ping for either bud
- **Head gestures:** nod or shake your head to answer or decline calls and to act on notifications
- **Handoff:** move your AirPods between two of your Android phones on the same network automatically
- **Heart rate:** live heart rate from the AirPods Pro 3 sensors, with optional Health Connect sync
- **Camera remote:** press the stem to take a photo in your camera app, including OPPO's camera and Samsung Camera
- **Live Translation:** translates conversations through the AirPods. It needs your own Gemini API key.
- **Diagnostics:** device info, firmware versions and a live packet log

Some extras are newer and less tested than others, see [Status](#status).

## What doesn't work without root

Android doesn't let a normal app do these, so Apods can't either:
- Hearing aid mode, hearing test results and Custom Transparency
- Switching automatically between Android and Apple devices (Apods' Handoff works between Android phones only)
- Precision Finding and Apple's Find My network
- Head-tracked Spatial Audio across the whole system

## Requirements

- AirPods Pro 3. Other AirPods models aren't supported yet. Some features may work on them, but nothing has been tested.
- Android 15 or newer.
- Tested on:
  - OPPO Find X9 Ultra and Find X10 Pro Max with ColorOS 17 (Android 17)
  - Samsung Galaxy Z Fold 8 with One UI 9 (Android 17)

## Install

1. Pair your AirPods with your phone in Bluetooth settings first.
2. Download the latest `Apods-x.y.z.apk` from [Releases](https://github.com/miztaadam/apods/releases/latest) and install it.
3. Open Apods. The setup sheet walks you through permissions and Companion Device pairing.
4. **On ColorOS**, set Apods' battery usage to **Unrestricted**. Otherwise ColorOS may stop it in the background. **On One UI**, set it to **Unrestricted**, then add Apods to **Never auto sleeping apps**.
5. **Optional extras:** Head gestures on notifications and the camera remote need Android's **Allow restricted settings** for sideloaded apps. To turn it on, go to Settings → Apps → Apods → ⋮.

[Shizuku](https://shizuku.rikka.app/) is optional. With it, Apods can connect your AirPods' audio without asking you to tap. Without it, you get a one-tap connect prompt instead.

## Status

| Area | Status |
| --- | --- |
| Battery, noise control, ear detection, auto-connect | Used daily |
| Stem controls, EQ, Find My, head gestures, Handoff, camera remote | Tested on device |
| Heart rate, Live Translation, stop sound | Experimental |

If two phones running Apods are near the same AirPods when you open the case, both try to connect and only one gets them. Turn Bluetooth off on the phone you're not using.

Apods uses some hidden Android Bluetooth APIs, so an Android, ColorOS or One UI update could break a feature. Please open an issue if one stops working, and say which phone and Android version you have.

## Building from source

You need JDK 17 or newer (Android Studio's bundled JDK works) and the Android SDK with API level 37.

```sh
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/`. Release builds are signed only when a `keystore.properties` file is present. That file is not in the repository.

The code is split into modules:

| Module | What it does |
| --- | --- |
| `protocol` | Encodes and decodes the AirPods protocol and BLE advertisements |
| `engine` | Connection, state and the background service |
| `hiddenapi` | Small native library for the hidden Bluetooth APIs |
| `extras/*` | Find My, head gestures, Handoff, heart rate and audio extras |
| `app` | The Jetpack Compose user interface |

## Acknowledgements

Thanks to the [LibrePods](https://github.com/librepods-org/librepods) community for their public documentation of the AirPods protocol, which helped with understanding the packet formats. Apods' code was written independently.

## License

[MIT](LICENSE)
