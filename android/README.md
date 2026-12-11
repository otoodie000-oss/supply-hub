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
