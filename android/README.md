# Volume Booster for Android

A native wrapper around `../volume-booster.html`. The fader drives an effect on the phone's output mix
(session 0), so every app gets louder. A foreground service keeps the boost alive in the background.

- Android 9+: `Maximizer` (Android's `DynamicsProcessing`): speaker tuning EQ, input gain, a three-band
  compressor and a limiter just under full scale. MAX through the speaker is +34 dB of drive; with headphones
  or Bluetooth it is held to +26 dB and gentler compression, and it switches as soon as they connect.
- Older phones, or ones that refuse it: Android's `LoudnessEnhancer` (version 1.0's engine).
- If a phone refuses effects on the output mix altogether, the app attaches to each app that broadcasts its
  audio session instead.

Build (JDK 17+ and the Android SDK with platform 35):

```sh
cd android
./gradlew assembleRelease
```

The APK lands in `app/build/outputs/apk/release/`. Set `VB_KEYSTORE` and `VB_KEYSTORE_PASSWORD` to sign
with your own key (alias `volumebooster`); without them the release build uses the debug key.

The page is copied in at build time with the Archivo font bundled, so the app works offline.

On-device check (phone over USB, or an emulator): `./gradlew connectedDebugAndroidTest`. It opens the app and
drives the same calls the fader makes: boost to 400%, MAX (media volume to full), the notification's Stop
button, and back to Normal. Debug builds also let Chrome's `chrome://inspect` look inside the page.

`LoudnessTest` (in the same run) measures the output with a `Visualizer`: a loud music master and a quiet
speech clip through 1.0's engine and the new one, and a level sweep. It fails if any level goes over full
scale or gets quieter than the level below it. Results are in logcat under `VolumeBoosterLoud`.

If the app ever closes on its own, the next launch shows the error with a Copy button instead of closing again.
