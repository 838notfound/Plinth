# Plinth

Plinth is a lightweight horizontal desk and bedside alarm clock built specifically for **Android 7.0/7.1 Nougat (API 24-25)** devices. It uses Kotlin, classic Android XML Views, and ViewBinding styled strictly to **Android 7 Material Design 1** without Jetpack Compose, Material 3, or Google Mobile Services (GMS).

---

## Core Architecture & Design

- **Authentic Nougat Material Design 1 UI:** Pure black `#000000` desk canvas alongside standard dark surfaces (`#212121`, `#303030`, `#424242`), `2dp` corner radii, `1dp` hairline dividers, `Roboto` typography with tabular numerals (`tnum`), `24dp` vector drawables, and curated accent options (`Teal 200`, `Amber 300`, `Blue Grey 300`, `Red 300`).
- **SDK & Compatibility Targets:**
  - `minSdk = 24` / `targetSdk = 25` / `compileSdk = 34`
  - Built with Gradle `8.9`, Android Gradle Plugin `8.5.2`, Kotlin `1.9.25`, Java `17`
  - Dependencies restricted to standard AndroidX libraries (`appcompat`, `core-ktx`, `preference-ktx`, `constraintlayout`, `recyclerview`, `viewpager2`) and `material:1.4.0` (classic `FloatingActionButton` only)
- **Selective Orientation Rules:**
  - **Calendar (Page 1)** and **Alarms** rotate automatically based on device orientation (`sensor`).
  - **Desk Clock (Page 0)**, **Media Controls (Page 2)**, **Settings**, and **Alarm Ringing** remain locked to `sensorLandscape`.

---

## Features

### 1. Horizontal Desk Clock (Page 0)
- **Idle Layout (62% / 38% split):** Large tabular time readout on the left (`12h`/`24h`, optional seconds); day of week, date, next scheduled alarm, and today's upcoming calendar summary on the right.
- **Selectable Clock Typography:** Supports **Roboto (Default)** alongside bundled static **Barlow Condensed**, **Roboto Mono**, **Rubik**, **Roboto Slab**, **Space Grotesk**, and **Inter** fonts strictly scoped to the clock readout, with an optional toggle to apply the font to day of week and date while keeping all other UI elements in system Roboto.
- **Active Media Layout (50% / 50% split):** Automatically shrinks the clock zone to half width when active LAN media playback is reported and switches the right pane to a compact transport controller (**Previous**, **Play/Pause**, **Next**, track title/artist, elapsed time, **Expand** to Page 2, and **Dismiss**).
- **Minimal Controls Overlay:** Single tap on the clock toggles auto-hiding top/bottom bars displaying battery/charging state, **Alarms**, **Settings**, display brightness slider with quick-dim toggle, and manual blackout trigger.
- **Burn-In Protection:** Optional 60-second pixel drift across clock, calendar, and media pages.

### 2. Google Calendar, Birthdays & Tasks Without GMS (Page 1)
- Syncs directly over HTTPS using OAuth 2.0 PKCE (`GoogleAuthManager`) without Google Play Services:
  - **Google Calendar API v3** (calendars and events, read-only)
  - **Google People API v1** (contact birthdays, read-only with deduplication)
  - **Google Tasks API v1** (active tasks with optional undated tasks, read-only)
- **Two-zone layout:** Monthly `6x7` marker grid alongside a lookahead agenda (`7`, `14`, `30`, or `60` days, or rest of month) with calendar visibility toggles, Monday/Sunday week-start preference, and `JobScheduler` periodic background sync (`CalendarSyncJobService`).
- Supports Desktop App OAuth JSON import, loopback capture (`127.0.0.1`), and cross-device redirect URL fallback for older Android 7 browsers.

### 3. LAN Media Control System (Page 2)
- Dedicated full-screen Material 1 media view displaying album artwork (`artworkBase64` decoded off-thread up to `384 KB` or `http(s)` `artworkUrl`), track/artist/album metadata, interactive `SeekBar`, tabular timestamps, and transport controls.
- **Zero Playback-Time Polling:** Computes live playback progress locally from `SystemClock.elapsedRealtime()` using reported position, duration, and speed until paused or stopped.
- Sends user button actions (`play`, `pause`, `toggle`, `previous`, `next`, `seek`) to connected clients via event-driven HTTP long-polling.

### 4. Doze-Safe Alarm System & Custom Storage Sounds
- Schedules exact alarms with `AlarmManager.setAlarmClock()`, integrating with the system alarm indicator and bypassing Android 7 Doze restrictions.
- Persists alarms locally (`AlarmRepository`) with weekday repeat bitmasks, custom labels, vibration, configurable snooze duration, customizable auto-dismiss timeout (default `10` minutes, with a silent missed-alarm notification), and optional 30-second volume ramp on `AudioManager.STREAM_ALARM`.
- Supports system alarm ringtones, silent mode, internal storage audio browsing, and direct audio file uploads saved into `Plinth/Alarms` (backed by `READ`/`WRITE_EXTERNAL_STORAGE` on Android 7-10 and `MANAGE_EXTERNAL_STORAGE` All Files Access on Android 11+).
- Automatically reschedules armed alarms and active snoozes after reboot, package replacement, time changes, or timezone changes (`BootReceiver`).

### 5. Ambient Schedule, Auto Light Blackout, Proximity Wake & Root Backlight Control
- Configurable time windows (handling overnight wrap-around such as `23:00` to `06:30`) and active weekdays.
- **Auto Blackout by Room Light (`Sensor.TYPE_LIGHT`):** Optional sensor-driven blackout that shuts the display off when ambient light stays below a configurable lux threshold (`0-2000 lx`) and restores it when room light rises above the turn-on threshold (with hysteresis and `1-30s` hold delay to prevent shadow flicker). Includes a live room light sensor readout and tuning sliders in Settings, the clock overlay toggle, and the LAN Web UI / REST API (`GET /api/v1/ambient/light`).
- **Non-Root Modes:** Pure `#000000` touch-blocking overlay with minimum window brightness (`0.01f`) to preserve proximity wake, or display sleep allowing system screen timeout.
- **Rooted LCD Backlight Off (Opt-In):** Reuses a single persistent `su` shell session (`BacklightController`) to avoid repeated superuser toast popups, probes standard Android 7 sysfs backlight nodes (`/sys/class/leds/lcd-backlight/brightness`, `/sys/class/backlight/*/brightness`, `/sys/class/leds/*backlight*/brightness`) with manual path override, and exposes a **Test Backlight Off (3s)** safety check. Restores brightness on pause, destroy, alarm ring, volume keys, and overlay double-tap.
- **Proximity Sensor Wake:** Debounced `Sensor.TYPE_PROXIMITY` wave detection temporarily restores display brightness for `3-30` seconds (default `7` seconds) at `1%-50%` brightness before returning to blackout.

### 6. Embedded LAN Web UI & REST API
- Runs automatically inside `AlarmWebServerService` while Plinth is open (toggleable in Settings).
- Binds preferred port `8420` by default (configurable `1024-65535` or `0` for automatic) with fallback to an OS-assigned free port (`ServerSocket(0)`), and advertises `_plinth-alarm._tcp.` via Android `NsdManager`.
- Serves an embedded Material Dark 1 Web UI at `/` with dedicated **Alarms**, **Calendar Sync**, and **Settings** tabs:
  - Create/edit/toggle/delete alarms, select device ringtones or internal storage audio, and upload custom sound files directly into `Plinth/Alarms`
  - Configure Google Cloud Desktop OAuth credentials, run browser PKCE sign-in, choose visible calendars, and trigger calendar syncs
  - View and update every Plinth preference (Clock, Calendar, Ambient, Root sysfs probe/3s test, Alarm defaults, Storage folder, and LAN server port/PIN)
- Exposes JSON REST endpoints under `/api/v1/status`, `/api/v1/alarms`, `/api/v1/sounds`, `/api/v1/settings`, `/api/v1/calendar/*`, and `/api/v1/media` with optional `X-Plinth-Pin` / `Authorization: Bearer` authentication.
- Full protocol documentation for companion apps is maintained in [PLINTH_CLIENT_GUIDELINES.md](PLINTH_CLIENT_GUIDELINES.md).

---

## Project Layout

```text
Plinth/
├── app/
│   ├── build.gradle.kts                  # Application config (API 24..34, app version)
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/web/index.html     # Embedded Material Dark Web UI for LAN alarm control
│       │   ├── java/com/plinth/clock/
│       │   │   ├── alarm/                # Alarm repository, scheduler, boot receiver, ringing service
│       │   │   ├── ambient/              # Schedule evaluator, persistent root backlight & proximity wake
│       │   │   ├── calendar/             # Non-GMS OAuth2 PKCE + Calendar/People/Tasks sync & cache
│       │   │   ├── media/                # Local playback coordinator, time calculator & JSON codec
│       │   │   ├── prefs/                # Accent options & SharedPreferences accessors
│       │   │   ├── server/               # HTTP/1.1 ServerSocket server, alarm codec & NSD service
│       │   │   └── ui/                   # ClockActivity, Calendar/Media controllers, Alarms & Settings
│       │   └── res/                      # Nougat XML layouts, portrait calendar layout, 24dp vectors
│       └── test/java/com/plinth/clock/   # JVM unit tests (alarms, ambient, calendar, OAuth, server, media)
├── gradle/wrapper/                       # Gradle 8.9 wrapper
├── build.gradle.kts
├── settings.gradle.kts
├── PLINTH_CLIENT_GUIDELINES.md           # Companion client API & discovery specification
└── README.md
```

---

## Building, Testing & Installing (CLI)

### Prerequisites
- JDK 17
- Android SDK Command-Line Tools with `platforms;android-34`, `build-tools;34.0.0`, and `platform-tools` (`adb`)
- `ANDROID_HOME` (or `ANDROID_SDK_ROOT`) exported, or `sdk.dir=...` configured in `local.properties`

### Common Commands

```bash
# Run JVM unit tests
./gradlew testDebugUnitTest --no-daemon

# Run Android Lint checks
./gradlew lintDebug --no-daemon

# Assemble debug APK
./gradlew assembleDebug --no-daemon

# Run tests, lint, build, and install over ADB
./gradlew testDebugUnitTest lintDebug assembleDebug --no-daemon && \
  adb install -r app/build/outputs/apk/debug/app-debug.apk
```

---

## Google Calendar Sync Setup (No GMS)

1. In Google Cloud Console, create a project and enable **Google Calendar API**, **Google People API**, and **Google Tasks API**.
2. Configure an OAuth consent screen and create an OAuth Client ID of type **Desktop app** (download the client JSON or copy Client ID and Client Secret).
3. Open **Settings -> Google Calendar & Sync (No GMS) -> Google Cloud OAuth client** in Plinth and import the JSON file or paste credentials manually.
4. Select **Connect Google account**. If the device browser cannot complete sign-in locally, copy the generated auth URL to another device, sign in, and paste back the final `http://127.0.0.1:49152/callback?code=...` redirect URL.
