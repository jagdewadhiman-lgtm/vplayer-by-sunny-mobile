# Vplayer by sunny mobile

Universal Android **video and audio player** built with **Kotlin** and **LibVLC (`3.6.5`)**, supporting virtually every media format, **multi-audio tracks**, **Picture-in-Picture (PiP)**, **subtitles**, **gestures**, **equalizer**, and **Android 5.0 (API 21) through Android 16 (API 36)**.

---

## Features

- **All Video Formats**: MP4, MKV, AVI, MOV, WMV, FLV, F4V, WebM, 3GP, 3G2, TS, M2TS, MTS, VOB, MPG, MPEG, OGV, RMVB, RM, ASF, M4V, DivX, Xvid, HEVC/H.265, H.264, VP8, VP9, AV1, MPEG-2/4.
- **All Audio Formats**: MP3, FLAC, WAV, AAC, M4A, OGG, OGA, OPUS, WMA, APE, ALAC, AMR, AIFF, AC3, EAC3 (Dolby Digital+), DTS, TrueHD, WV, MKA, MID, MIDI.
- **Streaming Protocols**: HTTP, HTTPS, HLS (`.m3u8`), DASH (`.mpd`), RTSP, RTMP, MMS.
- **Multi-Audio Video Support**:
  - Automatically detects and displays a **Multi-Audio badge** when a file has multiple audio tracks (e.g., dual-language MKV movies: Hindi, English, Tamil, etc.).
  - Instant audio track switcher + **Audio Delay** sync (`-5000 ms` to `+5000 ms`).
- **Subtitles**:
  - Switch embedded subtitle tracks or disable them.
  - Load external subtitle files (`.srt`, `.ass`, `.ssa`, `.vtt`, `.sub`) via system picker.
  - **Subtitle Delay** fine-tuning (`-5000 ms` to `+5000 ms`).
- **Picture-in-Picture (PiP) Mode**:
  - One-tap PiP button + automatic PiP when pressing Home during playback (`Android 8.0+ / API 26+`, using `setAutoEnterEnabled` on `Android 12+`).
  - Live PiP window controls: **Rewind**, **Play/Pause**, and **Forward**.
  - Aspect ratio dynamically matches the playing video.
  - On **Android 5.0–7.1** (before OS PiP existed), gracefully falls back to **Background Audio Mode** with lock-screen & notification controls.
- **Pro Player Controls**:
  - Left-side vertical swipe: **Brightness**.
  - Right-side vertical swipe: **Volume**.
  - Horizontal swipe: **Fine Seek Preview**.
  - Double-tap left/right: **Seek backward/forward** (configurable 5s / 10s / 15s / 30s).
  - **Audio / Volume Boost up to 200%**: Dedicated `Boost` chip, continuous `0%–200%` slider dialog with quick presets (`100%`–`200%`), right-side swipe boost past `100%`, persistent default boost setting, and background audio boost via LibVLC's native `setVolume(0..200)`.
  - **Hardware / HW+ / Software decoder** selector with automatic Software fallback when a codec fails in hardware.
  - Playback speed (`0.25x` – `3.0x`), aspect ratio cycler (`FIT`, `CROP`, `FILL`, `16:9`, `4:3`, `100%`), **Screen Lock**, **Rotation Toggle**, **Repeat Mode** (Off / Current / All), **Built-in Audio Equalizer** presets, **Sleep Timer**, and **Resume Playback** memory.
- **Library & Permissions**:
  - Tabs: **Videos**, **Folders**, **Audio**, and **Settings / About**.
  - Live search, sorting (Date, Name, Size, Duration), **Open Any File** (`*/*` Storage Access Framework picker — works with zero storage permissions), and **Open Network Stream**.
  - Cross-version permissions for Android 5.0–9 (`READ_EXTERNAL_STORAGE`), Android 10–12 (`requestLegacyExternalStorage`), Android 13 (`READ_MEDIA_VIDEO`, `READ_MEDIA_AUDIO`, `POST_NOTIFICATIONS`), and Android 14+ (`READ_MEDIA_VISUAL_USER_SELECTED`).
  - Queries `MediaStore.Video`, `MediaStore.Audio`, **and** `MediaStore.Files` so rare containers (`.mkv`, `.flv`, `.rmvb`, `.vob`, `.ape`, `.wma`, `.ac3`, `.dts`) appear in the library.

---

## Android Version Compatibility

- **Configured range**: `minSdk = 21` (**Android 5.0 Lollipop**) to `targetSdk = 35` / `compileSdk = 35` (**Android 15**, compatible with **Android 16+**).
- AndroidX dependencies are intentionally pinned to the last stable versions supporting API 21 (`core-ktx:1.15.0`, `appcompat:1.7.0`, `material:1.12.0`).
- **Note on Android 4.4 and older (API < 21)**: AndroidX and modern Google Play toolchains dropped API < 21 support. To support Android 4.2–4.4 (API 17–20), you would need to drop AndroidX/Material Components and downgrade to legacy Support Library `v7`.

---

## Build & Run Instructions

1. Open `/home/antigravity/Vplayer` in **Android Studio** (with internet access so Gradle downloads `libvlc-all:3.6.5` and AndroidX libraries).
2. Let **Gradle Sync** finish (uses JDK 17+ and Gradle 8.9 / AGP 8.7.3).
3. Run on a device/emulator or generate an APK via:
   - **Android Studio**: `Build → Build Bundle(s) / APK(s) → Build APK(s)`
   - **CLI** (with internet access and `ANDROID_HOME` configured):
     ```bash
     gradle assembleDebug
     ```
   The output APK will be created at:
   `app/build/outputs/apk/debug/app-debug.apk`

> **ABI tip**: `app/build.gradle.kts` includes `armeabi-v7a`, `arm64-v8a`, `x86`, and `x86_64` for full device compatibility. For a smaller APK on modern phones, you can keep only `arm64-v8a` and `armeabi-v7a`, or enable `splits { abi { ... } }`.

---

## Project Structure

```text
Vplayer/
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── gradle/wrapper/gradle-wrapper.properties
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/sunnymobile/vplayer/
        │   ├── VplayerApp.kt
        │   ├── data/
        │   │   ├── MediaScanner.kt
        │   │   └── PlaybackPreferences.kt
        │   ├── model/
        │   │   └── MediaItem.kt
        │   ├── service/
        │   │   └── AudioPlaybackService.kt
        │   ├── ui/
        │   │   ├── MainActivity.kt
        │   │   ├── PlayerActivity.kt
        │   │   └── adapter/
        │   │       ├── FolderAdapter.kt
        │   │       └── MediaAdapter.kt
        │   └── util/
        │       └── FormatUtils.kt
        └── res/
            ├── color/bottom_nav_tint.xml
            ├── drawable/ (vector icons + dark cinema shapes)
            ├── layout/ (activity_main, activity_player, list items, dialogs)
            ├── menu/bottom_nav_menu.xml
            ├── mipmap-anydpi-v26/ + mipmap-{mdpi..xxxhdpi}/
            └── values/ (strings, colors, themes)
```

---

## Third-Party License Notice

Playback is powered by [LibVLC](https://www.videolan.org/vlc/libvlc.html) (`org.videolan.android:libvlc-all`), licensed under the **LGPL-2.1-or-later**.
