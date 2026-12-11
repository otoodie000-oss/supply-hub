# Volume Booster for Android

A native wrapper around `../volume-booster.html`. The fader drives an effect on the phone's output mix
(session 0), so every app gets louder. A foreground service keeps the boost alive in the background.

- Phone speaker, Android 9+, speaker tuning on: `Maximizer` (Android's `DynamicsProcessing`). It cuts deep
  bass the speaker can't play, then adds up to +20 dB of input gain into a three-band compressor and a limiter
  just under full scale. Measured on music, MAX is about 8 dB louder in the speaker's band than version 1.0,
  with a similar amount of clipping. More drive only added clipping, so it stops at +20 dB.
- Headphones, Bluetooth, speaker tuning off, Android 8, or phones that refuse `DynamicsProcessing`: Android's
  `LoudnessEnhancer` (version 1.0's engine). The app switches engines as soon as the output changes.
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

`LoudnessTest` (in the same run) checks that the engine follows the output and the tuning switch, then
measures the output with a `Visualizer`: a loud music master and a quiet speech clip through 1.0's engine and
the new one, and a level sweep. It fails if the new engine clips noticeably more than 1.0 at MAX, isn't louder
than 1.0 at MAX on music, or any level is quieter than the level below it. Results are in logcat under
`VolumeBoosterLoud`. The test needs `RECORD_AUDIO`, which only debug builds request.

If the app ever closes on its own, the next launch shows the error with a Copy button instead of closing again.
