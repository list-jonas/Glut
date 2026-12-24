# Glut

Independent Android viewer for the Thermal Master / InfiRay P2 Pro USB thermal camera.
No accounts, no ads, no internet use. Not an official product.

- Live picture with palettes, isotherm, alarms and measuring tools
- Combined views with the phone camera: outlines, blend, hotspot, picture in picture, side by side, slider
- Photos keep all thermal data (`.glut`) and stay editable; video, PDF and CSV export
- Shutter control that calibrates more often while the sensor warms up, learned drift compensation in between
- Surface compensation, temperature correction, camera pause
- English and German, Android 8.0 or later

The behaviour is described in [docs/SPEC.md](docs/SPEC.md). The iOS app and the network bridge mentioned there do not exist.

## Build

Needs JDK 17 or later, the Android SDK (platform 36) and NDK 28.2.

    cd android
    ./gradlew :app:testReleaseUnitTest :app:assembleRelease

Release builds are signed if `android/keystore.properties` exists (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`); otherwise the APK is unsigned.
`./gradlew :app:connectedDebugAndroidTest` checks the picture on a device or emulator.
