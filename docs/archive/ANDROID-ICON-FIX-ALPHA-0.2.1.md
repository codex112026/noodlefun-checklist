# Android Launcher Icon Fix — Alpha 0.2.1

- Added density-specific `ic_launcher.png` and `ic_launcher_round.png` resources for mdpi through xxxhdpi.
- Added Android adaptive icon XML resources for API 26+.
- Updated `AndroidManifest.xml` to explicitly reference `@mipmap/ic_launcher` and `@mipmap/ic_launcher_round`.
- Updated Android version to `0.2.1-alpha` (versionCode 3).
- Updated GitHub Actions artifact name to `homedrop-android-alpha021-debug`.

The source package is prepared for CI compilation. A successful APK build and on-device launcher verification are still required; this package is not itself a compiled APK.
