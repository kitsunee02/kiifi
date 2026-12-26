<p align="center"><img src="fastlane/metadata/android/en-US/images/icon.png" width="150"></p>
<h1 align="center">kiifi</h1>
<p align="center">A local music player for Android.</p>

## Features

- Sleep timer (player screen, ⋮ menu)
- Playback speed from 0.5× to 2× (player screen, ⋮ menu)
- Listening stats (home screen, ⋮ menu), stored only on your device
- Shake to skip (Settings → Audio, off by default)
- Local sync: copy missing songs both ways between two phones on the same Wi-Fi or hotspot (home screen, ⋮ menu). Nothing is deleted. The transfer is not encrypted, so use a network you trust
- Everything from Auxio: playlists, ReplayGain, gapless playback, widgets, Android Auto

## Building

Pushing to GitHub builds a debug APK: open the **Actions** tab, pick the latest run and download `kiifi-debug`.

To build locally you need Linux or macOS, JDK 21, the Android SDK with NDK 28.2.13676358, `cmake` and `ninja-build`:

```bash
git submodule update --init --recursive
./gradlew app:packageDebug
```

## Credits and license

kiifi is a modified version of [Auxio](https://github.com/OxygenCobalt/Auxio) by Alexander Capehart and contributors, changed in December 2026.
It is licensed under the [GNU GPL v3](LICENSE). If you share the app, you must also share its source code under the same license.
