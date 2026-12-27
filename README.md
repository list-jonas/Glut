<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/banner-dark.webp">
    <img src="docs/images/banner-light.webp" alt="Glut, a thermal camera app for the P2 Pro on Android" width="100%">
  </picture>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0 or later">
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin with Jetpack Compose">
  <img src="https://img.shields.io/github/v/tag/list-jonas/Glut?label=version&color=E0325A" alt="Current version">
  <a href="LICENSE"><img src="https://img.shields.io/badge/licence-MIT-FF9A3C" alt="MIT licence"></a>
</p>

Glut shows the live picture of the **Thermal Master / InfiRay P2 Pro** USB thermal camera on Android. Plug the camera in and the picture appears by itself. There are no accounts and no ads, and the app has no internet permission.

No camera at hand? The built-in demo runs every view and measuring tool on a simulated scene. All screenshots below show it.

## Screenshots

| Live picture | Edges | Slider |
|:---:|:---:|:---:|
| <img src="docs/images/live.webp" width="250" alt="Live thermal picture of a house with hottest, coldest and centre temperature"> | <img src="docs/images/edges.webp" width="250" alt="Thermal picture with sharp outlines from the phone camera"> | <img src="docs/images/slider.webp" width="250" alt="Thermal picture and phone camera picture divided by a movable line"> |
| **Measuring** | **Palettes** | **Photo editor** |
| <img src="docs/images/measure.webp" width="250" alt="Measuring area around a person, with a histogram below"> | <img src="docs/images/palette.webp" width="250" alt="Choice of colour palettes with live previews"> | <img src="docs/images/editor.webp" width="250" alt="Saved photo with its measured values"> |

## Features

**Picture**
- Colour palettes with live previews, isotherms, adjustable or locked colour range
- Combined views with the phone camera: edges, blend, hotspot, picture in picture, side by side and slider
- Thermal and phone picture can be aligned and rotated separately

**Measuring**
- Hottest, coldest and centre spot, plus spots, lines, rectangles, ellipses and polygons
- Temperature differences, histogram, temperature over time and line profile
- Emissivity, distance and environment profiles, high and low temperature alarms

**Calibration**
- Auto shutter that calibrates more often while the sensor warms up
- Learned drift compensation between two calibrations
- Surface compensation for differences the camera itself adds to an even surface
- One-point and two-point temperature correction

**Photos and video**
- Photos keep all temperatures in a `.glut` file, so palette, range and tools can be changed later
- Export as JPEG, PNG, PDF report or CSV
- Video recording, timer and interval photos

The app is available in English and German.

## Build

You need JDK 17 or later, the Android SDK (platform 36) and NDK 28.2.13676358.

```sh
git clone https://github.com/list-jonas/Glut.git
cd Glut/android
./gradlew :app:testReleaseUnitTest :app:assembleDebug
```

The APK is then in `android/app/build/outputs/apk/debug/`.

<details>
<summary>Signed release build and tests on a device</summary>

`./gradlew :app:assembleRelease` signs the APK if `android/keystore.properties` exists with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Without that file the APK is unsigned.

`./gradlew :app:connectedDebugAndroidTest` checks the rendered picture on a device or emulator.
</details>

## How it works

| Folder | Content |
|---|---|
| [`android/app/src/main/cpp`](android/app/src/main/cpp) | USB driver for the camera |
| [`core`](android/app/src/main/java/dev/listjonas/glut/core) | Temperature calculation, filters, drift model, file format |
| [`gl`](android/app/src/main/java/dev/listjonas/glut/gl) | OpenGL ES renderer |
| [`ui`](android/app/src/main/java/dev/listjonas/glut/ui) | Jetpack Compose screens |
| [`tools/demo-scene`](tools/demo-scene) | Renderer for the demo scene |

[docs/SPEC.md](docs/SPEC.md) describes the camera protocol and the behaviour in detail. It was written before the app and also covers an iOS app and a network bridge, which do not exist.

## Accuracy

Glut is not a certified measuring instrument. Do not use it for medical or safety decisions.

## Licence

[MIT](LICENSE). Notices for third-party work are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

Glut is an independent project and is not connected to Thermal Master or InfiRay. Their names are only used to say which camera the app works with.
