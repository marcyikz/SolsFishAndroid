# FishBot (SolsFishAndroid)

Android fishing automation app for Sol's RNG, featuring real-time screen capture analysis, automated reel control, interactive overlays, biome OCR detection, path recording, and Discord webhook notifications.

## Download

Grab the latest phone APK (`arm64-v8a` / `armeabi-v7a`) from [**GitHub Releases**](https://github.com/marcyikz/SolsFishAndroid/releases).

## Setup (Phone)

1. Download and install the latest `FishBot-v*-phone.apk` from [Releases](https://github.com/marcyikz/SolsFishAndroid/releases) (Android 7.0 / API 24+).
2. Open **FishBot** and grant:
   - **Accessibility Service** (for touch/reel input)
   - **Display over other apps** (for calibration and control overlays)
   - **Screen Capture / MediaProjection** (for fishing bar and biome detection)
3. Use the in-app overlays to calibrate the fishing bar, optional biome region, and auto-walk path, then start the bot.

## Building from Source

Requires JDK 17+ (JDK 21 recommended) and Android SDK (API 34).

```bash
# Run unit & simulation tests
./gradlew testDebugUnitTest --no-daemon

# Build phone-only APK (arm64-v8a + armeabi-v7a)
./gradlew assembleDebug -PphoneOnly=true --no-daemon

# Build universal APK (includes x86/x86_64 for emulators)
./gradlew assembleDebug --no-daemon
```
