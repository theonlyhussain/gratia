<div align="center">

<img src="fastlane/metadata/android/en-US/images/icon.png" width="96" alt="Gratia app icon" />

# Gratia

**Your Music, Without the Noise.**

An open-source Android music player unifying online streaming, local audio playback, multi-source synced lyrics, offline downloads, and optional Android 12+ Liquid Glass visuals.

[![Version](https://img.shields.io/badge/Version-2.4.0-orange.svg)](https://github.com/theonlyhussain/gratia/releases)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-brightgreen.svg)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-blue.svg?logo=kotlin)](https://kotlinlang.org)
[![Compose](https://img.shields.io/badge/Jetpack%20Compose-BOM%202024.12.01-4285F4.svg?logo=android)](https://developer.android.com/jetpack/compose)
[![Media3](https://img.shields.io/badge/Media3-1.5.1-success.svg)](https://developer.android.com/media/media3)
[![License](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

</div>

---

## Overview

Gratia brings online music discovery and your on-device music collection into a single, responsive Android app with zero ads and no mandatory Gratia account. Version `2.4.0` introduces an overhauled Library and Artist experience, a continuous gesture-driven player transition, a 10-provider word-first synced lyrics fallback pipeline, reliable offline downloading, optional hardware-accelerated Liquid Glass surfaces on Android 12+, and 120 FPS tab switching and scrolling optimizations.

---

## Features

- **Online & Local Music Unification**: Browse and stream tracks via native Kotlin Innertube (YouTube Music) alongside MP3, FLAC, AAC, WAV, OGG, and M4A files indexed on your device via `MediaStore`.
- **10-Provider Synced Lyrics Engine**: Searches up to ten lyric sources in order (`lrc.red`, `BiniLyrics`, `BetterLyrics`, `BetterLyrics Portato`, `LyricsPlus`, `Unison`, `YouTube captions`, `YouTube Music`, `KuGou`, and `LRCLIB`) plus embedded file tags. Supports word-by-word, syllable-timed, line-synced (`LRC` / `TTML` / enhanced LRC), and plain-text lyrics depending on track availability, along with inactive-line focus blur, translation/romanization rendering where supplied, timing offset adjustments, and a built-in manual lyrics editor. See [docs/LYRICS_PROVIDER_API_REFERENCE.md](docs/LYRICS_PROVIDER_API_REFERENCE.md) for provider details.
- **Continuous Player Motion & Gestures**: Physics-driven mini-player to expanded-player artwork docking and vertical/horizontal swipe handling, with dynamic album-art color backgrounds, horizontal queue previewing, swipe-to-remove queue rows, and a reduced-motion accessibility preference.
- **Media3 Audio Engine**: Built on AndroidX Media3 `1.5.1` with dual-player crossfade transitions, built-in equalizer, sleep timer, AutoPlay radio continuation, playback audio caching, and native Android media output routing across Bluetooth, wired, and speaker devices.
- **Reliable Offline Downloads**: Persistent WorkManager background downloads with real byte-progress tracking, notifications, cancellation, metadata and artwork tagging, and seamless offline playback detection.
- **High-Resolution Artwork & Library Management**: Canonicalized Coil `2.7.0` caching, multi-source artwork resolution, persistent custom playlist cover artwork (`PickVisualMedia` photo picker on supported Android devices), artist/album grouping, sorting, search (including lyrics search), and listening history stats.
- **Optional Liquid Glass UI (Android 12+)**: Hardware-accelerated refractive backdrop blur and lens effects powered by the in-tree Backdrop engine on Android 12 (`API 31`) and newer, alongside crisp Light, Dark, and AMOLED themes when disabled.
- **Instant Navigation & 120 FPS Polish**: Retained primary navigation tabs (`Home`, `Browse`, `Library`, `Search`), isolated playback/download state collectors, highest-supported display refresh rate selection on Android 11+, and background filtering/grouping for large libraries.
- **Ad-Free & Local-First Privacy**: Contains no ads, no third-party analytics SDKs, and no telemetry servers. Library metadata, playlists, listening history, and downloaded tracks stay stored locally in Room and DataStore; network calls are limited to online catalogs, cover art, metadata, lyrics providers, and GitHub update checks.

---

## Screenshots

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.jpg" width="18%" alt="Player and Home showcase" />
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.jpg" width="18%" alt="Expanded Player UI showcase" />
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.jpg" width="18%" alt="Synced Lyrics showcase" />
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.jpg" width="18%" alt="Translated Lyrics showcase" />
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6.jpg" width="18%" alt="Queue and History showcase" />
</p>
<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/7.jpg" width="18%" alt="Browse showcase" />
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/8.jpg" width="18%" alt="Library showcase" />
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/9.jpg" width="18%" alt="Search showcase" />
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.jpg" width="18%" alt="Privacy commitment" />
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/10.jpg" width="18%" alt="Open-source highlights" />
</p>

---

## Technology Stack

| Component | Technology |
|---|---|
| **Language** | Kotlin `2.0.21` (JVM `17`) |
| **UI & Widgets** | Jetpack Compose (BOM `2024.12.01`, Material 3) & Jetpack Glance `1.1.1` |
| **Backdrop & Glass** | In-tree `com.kyant.backdrop` (Apache-2.0) & Haze `1.3.1` |
| **Playback** | AndroidX Media3 `1.5.1` (`ExoPlayer`, `MediaSession`, UI) & MediaRouter `1.7.0` |
| **Persistence** | Room `2.6.1` (KSP) & DataStore Preferences `1.1.1` |
| **Networking & Streams** | Ktor `3.0.3`, OkHttp `4.12.0`, `kotlinx-serialization-json` `1.7.3`, NewPipeExtractor `v0.26.3`, Rhino `1.8.1`, Jsoup `1.22.2` |
| **Images & Colors** | Coil Compose `2.7.0` & AndroidX Palette `1.0.0` |
| **Background Tasks** | AndroidX WorkManager `2.9.1` |
| **Testing** | JUnit `4.13.2`, Robolectric `4.14.1`, Compose UI Test JUnit4 |

---

## Project Structure

```text
app/src/main/java/
├── com/gratia/music/
│   ├── artwork/    # Multi-provider artwork resolution, URL canonicalization, Coil caching
│   ├── audio/      # Equalizer and audio session utilities
│   ├── data/       # Room database, DAOs, local MediaStore scanner, repositories, SettingsDataStore
│   ├── download/   # WorkManager download pipeline, metadata tagger, offline store
│   ├── lyrics/     # 10-provider timed lyrics engine, LRC/TTML/JSON parsers, matching & validation
│   ├── player/     # Media3 PlaybackService, PlayerManager, crossfade transitions, AutoPlay, audio cache
│   ├── provider/   # Native Kotlin YouTube Music (Innertube), JioSaavn, unified source layer
│   ├── storage/    # Scoped storage & local audio path utilities
│   ├── ui/         # Compose screens (Home, Browse, Library, Search, Artist, You), Player, Glass UI, Glance widgets
│   ├── updater/    # GitHub Releases update checker
│   └── utils/      # Artist splitting, text normalization & formatting utilities
└── com/kyant/backdrop/ # Adapted Compose backdrop blur & refractive glass rendering engine (Apache-2.0)
```

Documentation:
- [docs/LYRICS_PROVIDER_API_REFERENCE.md](docs/LYRICS_PROVIDER_API_REFERENCE.md) — API endpoints, matching rules, and parser behavior for the 10-provider lyrics pipeline.
- [docs/YTMUSIC_MIGRATION.md](docs/YTMUSIC_MIGRATION.md) — Architecture note covering the move from the legacy Python backend to native on-device Kotlin Innertube.

---

## Installation & Building

### Download APK

Prebuilt releases are published on the GitHub Releases page:

- [**Download Latest Release**](https://github.com/theonlyhussain/gratia/releases/latest)

### Build from Source

Requirements: Android SDK (`compileSdk 35`, `minSdk 26`), JDK 17+.

```bash
git clone https://github.com/theonlyhussain/gratia.git
cd gratia
./gradlew :app:assembleDebug
```

- Debug APK output: `app/build/outputs/apk/debug/Gratia.apk`
- Signed release APK (`./gradlew :app:assembleRelease` when `keystore.properties` is configured): `app/build/outputs/apk/release/Gratia.apk`
- Run unit tests: `./gradlew :app:testDebugUnitTest`

---

## Contributing

Contributions and bug reports are welcome! Please review [CONTRIBUTING.md](CONTRIBUTING.md) and our [Code of Conduct](CODE_OF_CONDUCT.md) before opening a pull request or issue.

---

## License & Attributions

Gratia is licensed under the **GNU General Public License v3.0** — see [LICENSE](LICENSE) for complete terms.

### Open-Source Attributions

- **SimpMusic** ([maxrave-dev/SimpMusic](https://github.com/maxrave-dev/SimpMusic)) — Copyright (C) Nguyen Duc Tuan, licensed under GPL-3.0 (Library and Artist page UI architectures adapted for Gratia).
- **BitChord** ([kushagrasinghx/BitChord](https://github.com/kushagrasinghx/BitChord)) — licensed under GPL-3.0 (Player dock motion, NowPlaying transition choreography, artwork URL canonicalization, and lyrics provider patterns adapted for Gratia).
- **Metrolist** — licensed under GPL-3.0 (Artwork URL sizing and Coil caching patterns referenced alongside BitChord).
- **AndroidLiquidGlass / Backdrop** ([Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)) — Copyright 2025 Kyant, licensed under Apache License 2.0 (`com.kyant.backdrop` adapted by Gratia Music for Kotlin 2.0 / Compose 1.7 compatibility).
- **Liquid-Glass-Android** ([QWEA0/Liquid-Glass-Android](https://github.com/QWEA0/Liquid-Glass-Android)) — Copyright (c) 2025-2026 pandadog, licensed under the MIT License (AGSL lens scaling and accessibility/shader fallback concepts).
- **NewPipeExtractor** ([TeamNewPipe/NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor)) — licensed under GPL-3.0.
