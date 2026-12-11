# Volume Booster for Android

A native wrapper around `../volume-booster.html`. The fader drives Android's `LoudnessEnhancer` on the
phone's output mix (session 0), so every app gets louder. A foreground service keeps the boost alive in the
background. If a phone refuses effects on the output mix, the app attaches to each app that broadcasts
its audio session instead.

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

If the app ever closes on its own, the next launch shows the error with a Copy button instead of closing again.
