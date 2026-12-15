# ReBand

**ReBand** is a free, open-source, 100% local Android companion app for the **Microsoft Band** (Band 1 / Cargo) and **Microsoft Band 2** (Envoy) — built with Kotlin, Jetpack Compose, and Material 3 with zero Microsoft cloud dependencies.

---

## Features

### Core Companion & Health
- **Direct Bluetooth RFCOMM / Cargo Protocol** — Connects directly to Band 1 and Band 2 over Android Bluetooth without needing the discontinued Microsoft Health cloud.
- **Sleep Tracking & Staging** — Full **Simple** and **Detailed** sleep views with interactive hypnograms, 7-day baselines, sleep score breakdown, local sensor-log auto-sleep detection, and autonomous on-wrist Auto-Sleep support for custom Band 2 firmware.
- **Fitness, Workouts & Trends** — Imports Band workout logs (Run, Bike, Hike, Exercise) with GPS maps (`osmdroid`), splits, elevation, estimated VO₂ max, and long-term **Trends & Insights** (`Week / Month / Year`).
- **Guided Workouts** — Create, edit, and sync multi-circuit Guided Workouts directly to the Band's native Guided Workout tile (Version 2 binary encoder).
- **Run & Bike On-Wrist Display Metrics** — Customize all 7 Run and 7 Bike on-wrist display slots plus Bike split alert distance (`Facility 0xD0`).
- **Golf Courses (Band 2)** — Search global golf courses via keyless **OpenStreetMap** (API v0.6 / Overpass) with automatic Front/Center/Back-of-green GPS projection and **OpenGolfAPI** scorecard enrichment, compile the Band 2 native binary course file (`Facility 0xA1`), and sync directly to the Golf tile.
- **Actionable Health Sensors** — 15-second auto-stop sampling for **Skin Temp** (7-day personal baseline), **Stress (GSR)** (0–100 score + 1-min Calm Breathing), **UV Sun-Safety Advisor** (Fitzpatrick Skin Type I–VI + SPF + Band reapply timer), and **Barometer & Relative Altimeter** (Band 2).
- **Android Health Connect Sync** — One-way export of steps, resting & bucketed heart rate, sleep sessions + stages, workouts, and weight into Android Health Connect (AOSP).

### Live Tiles, Notifications & Personalization
- **Appearance & Tile Management** — Custom Band color themes, static & animated GIF/WebP/HEIC/AVIF Me Tile wallpapers, split clock/metric Me Tile layout (custom firmware), and full tile strip management with authentic Band icons.
- **Live Built-in & Custom Tiles** — Weather (Open-Meteo), Calendar, Quick Replies, Music Controls, Starbucks Card, separate **Loyalty Cards** tile (up to 8 barcodes with camera scanning via ZXing), Finance / Stocks (bring-your-own API key), and Web Tiles.
- **Universal Notification Replies & AI Voice Assistant** — Reply to SMS, WhatsApp, Discord, Telegram, Signal, etc. via Quick Replies or Voice Dictation (`RemoteInput`), plus Cortana tile voice queries powered by **Google Gemini**, **OpenAI Whisper/ChatGPT**, or a custom endpoint.
- **Alarms & Reminders** — Native offline on-Band **Bedtime** and **Daylight Exposure** (Band 2) reminders (`Facility 0xD0`) plus custom phone-scheduled wrist alarms.
- **GPS Ephemeris (A-GPS)** — Push fresh GPS broadcast orbits (UCSD Garner RINEX for custom Band 2 firmware, or user-provided URL / local `.ee` / `.bin` file).
- **Full Local Backup & Restore** — Export Room data, logger files, Me Tile settings, web tiles and portable preferences to a private, unencrypted ZIP. Keep backups secure. AI, finance, GPS provider and device sync settings stay on the phone. Restore validates the archive and applies it on the next app process start.

---

## Requirements

- **Android:** Android 8.0 (API 26) or higher (tested through Android 15 / API 36)
- **Devices:** Microsoft Band 2 (Envoy) — full feature set; Microsoft Band 1 (Cargo) — supported with Band 2-only hardware features automatically hidden.
- **Build Tools:** JDK 17+, Android SDK (Compile SDK 36), Gradle Wrapper (`./gradlew`).

---

## Building from Source

```bash
# Run JVM unit tests
./gradlew :app:testDebugUnitTest

# Build debug APK
./gradlew :app:assembleDebug

# Build R8-minified release APK
./gradlew :app:assembleRelease
```

### Moving from BandHub

Android treats ReBand and the former BandHub package as separate apps. To export an existing BandHub installation, build with `./gradlew -PlegacyBandHub=true :app:assembleDebug` using the same signing key as the old installation. This optional build updates the old package and migrates its Room database. Preserve an original backup first. Never uninstall BandHub to resolve a signature mismatch.

Export a ZIP from the updated BandHub, disconnect it from the Band, and build ReBand normally without the property. Restore the ZIP in ReBand and restart it. Verify history and settings before removing BandHub. Regrant Bluetooth and notification permissions and configure provider credentials separately.

### Signed Release Builds
To sign `assembleRelease` with your own release keystore, create a git-ignored `keystore.properties` file in the repository root (or set `REBAND_KEYSTORE_PATH`, `REBAND_KEYSTORE_PASSWORD`, `REBAND_KEY_ALIAS`, and `REBAND_KEY_PASSWORD` environment variables):

```properties
storeFile=/path/to/reband-release.jks
storePassword=your-store-password
keyAlias=reband
keyPassword=your-key-password
```

Without a configured release key, `assembleRelease` produces an unsigned APK for build verification. Use `assembleDebug` for local installation.

---

## Privacy

ReBand stores all health, sleep, workout, and device data **locally on your Android device**. There is no ReBand account, telemetry, or analytics server. Network requests are only made when you explicitly enable or trigger an optional integration (Weather via Open-Meteo, Golf search via OpenStreetMap / OpenGolfAPI, GPS Ephemeris, Finance API, or AI Voice Assistant).

---

## Third-Party Attributions

Full license texts and attributions are available inside the app under **Menu → About → Open Source Licenses**, including:
- **OpenStreetMap** (`ODbL 1.0`) & **OpenGolfAPI** (`ODbL 1.0`)
- **Open-Meteo** (`CC BY 4.0`) & **UCSD SOPAC / Garner Archive** (Public Data)
- **AndroidX / Jetpack Compose / Room / Health Connect**, **Vico Charts**, **osmdroid**, **ZXing Android Embedded**, **Haze** (`Apache 2.0`)
- **Microsoft Fluent System Icons** (`MIT`) & **Microsoft Selawik Typography** (`SIL OFL 1.1`)
- **MicrosoftBandDev** (`msband-lib-9th`, `archive`) — community protocol reference

---

## License

ReBand is released under the [MIT License](LICENSE).

*Microsoft Band is a trademark of Microsoft Corporation. ReBand is an independent, community-maintained open-source project and is not affiliated with or endorsed by Microsoft.*
