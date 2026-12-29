# Plinth Client Integration Guidelines (LAN Alarm, Timer & Media Control API) (v2.0.2)

Use this specification when building an external companion app (mobile, desktop, CLI, or web client) that manages alarms and mirrors/controls media playback on a **Plinth** desk clock over your local network.

---

## 1. Architecture Overview

- **Plinth stays the source of truth for alarms.** Plinth hosts an embedded HTTP/1.1 JSON REST server (`AlarmWebServer`) and embedded web dashboard inside `AlarmWebServerService` whenever Plinth is running and **Enable LAN Alarm Web UI** is enabled in Settings.
- All alarm scheduling (`AlarmManager.setAlarmClock()`), ringtones, snoozing, and triggering happen strictly on the Plinth device.
- Whenever a remote client mutates an alarm via the HTTP API, Plinth persists the change, updates the OS alarm schedule immediately, and broadcasts `com.plinth.clock.action.ALARMS_CHANGED` internally so the clock screen and alarm list update live.
- **Event-driven media mirroring (no playback-time polling):** The client pushes media metadata (`title`, `artist`, `album`, `artworkBase64` / `artworkUrl`, `durationMillis`, `positionMillis`, `playbackSpeed`, `isPlaying`) only on state/track/seek changes. Plinth advances elapsed time locally using `SystemClock.elapsedRealtime()` until paused/stopped, and exposes user button presses (`play`, `pause`, `previous`, `next`, `seek`) to the client via a blocking long-poll endpoint (`GET /api/v1/media/commands?waitMs=25000`).

---

## 2. Host, Port & LAN Discovery (No Hardcoded Ports)

Do **not** hardcode an IP address or port in your client.

### A. Port Behavior on the Plinth Server
- Default preferred port: **`8420`** (user-configurable in Settings: `0` for automatic, or `1024..65535`).
- Automatic free-port fallback: If the preferred port is already in use (`BindException`) or configured to `0`, Plinth binds `ServerSocket(0)` and picks an available OS-assigned port.
- Plinth also displays its active `http://<lan-ip>:<port>` URL in:
  - The **Alarms** screen toolbar subtitle (`Remote Web UI: http://...`)
  - **Settings → Local Network Web UI & API → Server address** (tap to copy)

### B. Automatic mDNS / DNS-SD Discovery (Recommended)
Plinth advertises its live bound port on the local subnet via Android `NsdManager`:
- **Service type:** `_plinth-alarm._tcp.`
- **Default service name:** `Plinth` (may have a suffix such as `Plinth (2)` if another device on the LAN uses the same name — match on `serviceType` or case-insensitive prefix `"Plinth"`, never exact string equality)
- **Resolved fields:** Host IPv4 address (`Inet4Address`) + live TCP `port`.

**Android Client Discovery Flow (`NsdManager`):**
1. Call `nsdManager.discoverServices("_plinth-alarm._tcp.", NsdManager.PROTOCOL_DNS_SD, discoveryListener)`.
2. On `onServiceFound(serviceInfo)`, resolve the service to obtain `serviceInfo.host.hostAddress` and `serviceInfo.port`.
3. Construct base URL: `http://<hostAddress>:<port>`.
4. Always provide a manual `host:port` entry / override (and cache the last working endpoint) in case router AP isolation or multicast filtering blocks mDNS on a given Wi-Fi network.

---

## 3. Authentication & Security Model

- Plinth binds to local network interfaces over **plain HTTP** (no TLS / self-signed cert complexity on LAN).
- Users may optionally set a **PIN** in Plinth Settings (**Optional API & Web PIN**).
- When no PIN is configured on Plinth, all LAN endpoints accept requests without auth headers.
- When a PIN is configured:
  - Every `/api/v1/*` route (except CORS `OPTIONS` preflight) requires **one** of these request headers:
    - `X-Plinth-Pin: <pin>` *(preferred)*
    - `Authorization: Bearer <pin>`
  - Missing or wrong PIN returns **HTTP `401 Unauthorized`**:
    ```json
    {
      "error": "pin_required",
      "message": "Valid X-Plinth-Pin header required"
    }
    ```
  - Note: `/api/v1/status` is **also** protected when a PIN is enabled, so treat `401` (`error == "pin_required"`) as the signal to prompt the user for the PIN and retry.

### Android Client Cleartext HTTP Requirement
Because Plinth serves `http://192.168.x.x:<port>` over the LAN (Android 9+ blocks cleartext HTTP by default), an Android client app **must** explicitly allow cleartext HTTP for LAN traffic, for example via `android:usesCleartextTraffic="true"` (or a `network_security_config.xml` scoped to LAN/cleartext) and `INTERNET` / `ACCESS_WIFI_STATE` permissions.

---

## 4. Transport Rules & Limits

- **Protocol:** HTTP/1.1 (`Connection: close` per request; do not assume HTTP/2 or keep-alive connection pooling across idle gaps).
- **Encoding:** UTF-8 JSON (`Content-Type: application/json; charset=utf-8`).
- **CORS:** Server includes `Access-Control-Allow-Origin: *`, `Access-Control-Allow-Methods: GET, POST, PUT, PATCH, DELETE, OPTIONS`, `Access-Control-Allow-Headers: Content-Type, Authorization, X-Plinth-Pin, X-Filename`, and `Access-Control-Expose-Headers: Content-Disposition`, so browser-based tools work directly.
- **Size Limits:** Request headers max `16 KB`; standard JSON request body max `512 KB` (allowing Base64 album cover uploads up to `384 KB` raw bytes); `POST`/`PUT /api/v1/config` `.plconf` import limit `4 MB`; `POST /api/v1/sounds` audio upload limit `16 MB` body (`15 MB` audio file).
- **Timeout:** Request header/body read timeout on the server is `10,000 ms`. Standard requests use short client timeouts (e.g., `3–5s` connect, `5–10s` read). For long-poll command listening (`GET /api/v1/media/commands?waitMs=25000`), set client read timeout above `waitMs` (e.g., `35,000 ms`).

---

## 5. Data Models & Conventions

### Alarm Object (`AlarmObject`)
Returned by `GET /api/v1/alarms`, `GET /api/v1/alarms/{id}`, `POST /api/v1/alarms`, `PUT/PATCH /api/v1/alarms/{id}`, and `POST /api/v1/alarms/{id}/toggle`:

```json
{
  "id": 3,
  "hour": 7,
  "minute": 30,
  "enabled": true,
  "daysMask": 31,
  "days": ["MON", "TUE", "WED", "THU", "FRI"],
  "daysSummary": "Weekdays",
  "label": "Wake up",
  "ringtoneUri": null,
  "ringtoneTitle": "Default alarm sound",
  "vibrate": true,
  "snoozeMinutes": 9,
  "volumeRamp": true,
  "skippedDates": ["2026-12-25", "2026-12-26"],
  "skippedSummary": "Dec 25–Dec 26",
  "nextTriggerMillis": 1765610400000
}
```

### Field Reference & Constraints
| Field | Type | Range / Values | Notes |
|---|---|---|---|
| `id` | `Int` | `> 0` (server-assigned) | Read-only |
| `hour` | `Int` | `0..23` | 24-hour clock |
| `minute` | `Int` | `0..59` | |
| `enabled` | `Boolean` | `true` \| `false` | Default `true` on create |
| `daysMask` | `Int` | `0..127` | Bitmask (`0` = one-shot non-repeating) |
| `days` | `Array<String>` | `"MON".."SUN"` | Human-readable mirror of `daysMask` |
| `daysSummary` | `String` | e.g. `"Once"`, `"Weekdays"`, `"Every day"` | Server-formatted display label |
| `label` | `String` | `0..80` chars | Trimmed by server; `""` renders as `"Alarm"` |
| `ringtoneUri` | `String?` | `null`, `""`, `content://...`, `file://...`, or `/...` | Writable (`null` = default alarm sound, `""` = silent) |
| `ringtoneTitle` | `String` | Human-readable sound name | Server-resolved title (`GET`/`POST`/`PUT`/`PATCH`/`toggle`) |
| `vibrate` | `Boolean` | `true` \| `false` | Default `true` on create |
| `snoozeMinutes` | `Int` | `1..60` | Defaults to device `defaultSnoozeMinutes` if omitted |
| `volumeRamp` | `Boolean` | `true` \| `false` | Defaults to device `defaultVolumeRamp` if omitted (30s gentle fade-in) |
| `skippedDates` | `Array<String>` | ISO local dates `"YYYY-MM-DD"` (max `365`) | Optional override dates on which the alarm is delayed/skipped; `[]` or `null` clears. Past dates are automatically pruned. |
| `skippedSummary` | `String` | e.g. `""`, `"Dec 25–Dec 26"` | Read-only server-formatted summary of active skipped dates |
| `nextTriggerMillis` | `Long?` | Epoch ms or `null` | Computed by Plinth (skipping `skippedDates`); `null` when `enabled == false` |

### `daysMask` Bit Values (Monday-first)
| Day | Code | Bit Shift | Decimal Value |
|---|---|---|---|
| Monday | `"MON"` | `1 << 0` | `1` |
| Tuesday | `"TUE"` | `1 << 1` | `2` |
| Wednesday | `"WED"` | `1 << 2` | `4` |
| Thursday | `"THU"` | `1 << 3` | `8` |
| Friday | `"FRI"` | `1 << 4` | `16` |
| Saturday | `"SAT"` | `1 << 5` | `32` |
| Sunday | `"SUN"` | `1 << 6` | `64` |

Common presets: `0` (Once), `31` (Weekdays), `96` (Weekends), `127` (Every day).  
On write (`POST`, `PUT`, `PATCH`), if both `"days"` and `"daysMask"` are present (and `"days"` is non-null), `"days"` takes precedence. Case-insensitive strings like `"mon"` are accepted.

---

## 6. REST API Endpoints

### 1. `GET /` (or `GET /index.html`)
Returns the embedded browser dashboard (`text/html; charset=utf-8`).

### 2. `GET /api/v1/status`
Returns server metadata, clock display preferences, and the next scheduled alarm (including active snoozes).

**Response (`200 OK`):**
```json
{
  "app": "Plinth",
  "appVersion": "0.2.0",
  "apiVersion": 1,
  "serverPort": 8420,
  "deviceTimeMillis": 1765560123456,
  "timezone": "Asia/Kolkata",
  "use24Hour": false,
  "accentColor": "teal",
  "defaultSnoozeMinutes": 9,
  "defaultVolumeRamp": true,
  "authRequired": false,
  "allFilesGranted": true,
  "soundsFolder": "/storage/emulated/0/Plinth/Alarms",
  "nextAlarm": {
    "id": 3,
    "triggerMillis": 1765610400000,
    "isSnooze": false,
    "label": "Wake up"
  },
  "media": {
    "active": true,
    "isPlaying": true,
    "title": "Midnight City",
    "artist": "M83"
  }
}
```
(`nextAlarm` is `null` if no alarms or snoozes are currently armed; `media.active` is `false` when no client media session is active.)

### 3. `GET /api/v1/alarms`
Lists all saved alarms.

**Response (`200 OK`):**
```json
{
  "alarms": [ ... ]
}
```

### 4. `POST /api/v1/alarms`
Creates and schedules a new alarm.

**Request Body:**
```json
{
  "hour": 7,
  "minute": 0,
  "days": ["MON", "TUE", "WED", "THU", "FRI"],
  "label": "Work",
  "ringtoneUri": null,
  "enabled": true,
  "vibrate": true,
  "snoozeMinutes": 9,
  "volumeRamp": true
}
```
Required: `hour`, `minute`. All other fields are optional. Omitted `ringtoneUri` defaults to `null` (Plinth's default system alarm ringtone); pass `""` for silent or a `uri` returned by `GET /api/v1/sounds` / `POST /api/v1/sounds`.

**Response (`201 Created`):** Full `AlarmObject`.

### 5. `GET /api/v1/alarms/{id}`
Fetches a single alarm by ID.  
**Response (`200 OK`):** Full `AlarmObject`, or `404` (`alarm_not_found`).

### 6. `PATCH /api/v1/alarms/{id}` and `PUT /api/v1/alarms/{id}`
Partially or fully updates an existing alarm and reschedules it on the clock. Any omitted field keeps its existing value (including `ringtoneUri`).

**Request Body example:**
```json
{
  "hour": 6,
  "minute": 45,
  "daysMask": 31,
  "enabled": true
}
```
**Response (`200 OK`):** Updated `AlarmObject`.

### 7. `POST /api/v1/alarms/{id}/toggle`
Convenience endpoint to flip or explicitly set `enabled`.
- Empty body (or JSON without `"enabled"`): flips `!existing.enabled`.
- Body `{"enabled": true}` or `{"enabled": false}`: sets `enabled` explicitly.

**Response (`200 OK`):** Updated `AlarmObject`.

### 8. `DELETE /api/v1/alarms/{id}`
Cancels any scheduled system alarm for `{id}` and deletes the record.

**Response (`200 OK`):**
```json
{
  "deletedId": 3
}
```

---

## 7. Media Control & Now Playing Sync API

Plinth exposes a dedicated LAN media bridge so a phone/desktop client can report media playback once on state transitions and receive user button presses (`play`, `pause`, `previous`, `next`, `seek`) without polling playback position over HTTP.

### How Plinth UI & Time Progression Behave
- **No network polling for playback time:** When the client sends `positionMillis`, `durationMillis`, `playbackSpeed`, and `isPlaying: true`, Plinth anchors `positionMillis` to its local `SystemClock.elapsedRealtime()` and calculates advancing elapsed time locally until paused or stopped.
- **Automatic Clock Split Mode:** As soon as active media playback is reported (`active: true`), Plinth's main clock page narrows the clock from `62%` to **`50%`** width and replaces the idle right pane with a compact Material 1 controller (**Play/Pause**, **Previous**, **Next**, track title/artist, elapsed time, expand button, and dismiss button).
- **Full Media Controls Page (Page 2):** Swiping right past Calendar (or tapping Expand on the clock media bar) opens the full two-column Material 1 Media page with album cover, artist/album details, interactive seek bar, tabular timestamps, and transport controls.
- **Pause / Clear behavior:** Pausing freezes playback position cleanly while keeping Play accessible; if left paused for 3 minutes (or dismissed on the clock pane), the main clock reverts to `62/38` Date/Alarm/Today mode while the full Media page retains the paused session until stopped (`DELETE /api/v1/media` or `state: "stopped"`).

### Media State Object (`MediaStateObject`)
Returned by `GET /api/v1/media`, `POST/PUT/PATCH /api/v1/media`, and `DELETE /api/v1/media`:

```json
{
  "active": true,
  "isPlaying": true,
  "state": "playing",
  "title": "Midnight City",
  "artist": "M83",
  "album": "Hurry Up, We're Dreaming",
  "sourceApp": "Spotify",
  "durationMillis": 243000,
  "positionMillis": 42815,
  "reportedPositionMillis": 30000,
  "playbackSpeed": 1.0,
  "hasArtwork": true,
  "artworkUrl": null,
  "artworkRevision": 4,
  "updatedAtMillis": 1765720000000
}
```
(`GET /api/v1/media?includeArtwork=1` also appends `"artworkBase64"` when raw bytes are present.)

### 1. `POST /api/v1/media` (or `PUT /api/v1/media`) — Report Track / Playback Snapshot
Call whenever playback starts, track metadata changes, playback pauses/resumes, or playback stops.

**Request Body:**
```json
{
  "title": "Midnight City",
  "artist": "M83",
  "album": "Hurry Up, We're Dreaming",
  "sourceApp": "Spotify",
  "isPlaying": true,
  "state": "playing",
  "durationMillis": 243000,
  "positionMillis": 30000,
  "playbackSpeed": 1.0,
  "artworkBase64": "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQ..."
}
```
- **Required on `POST`/`PUT` (unless stopping):** `title`.
- **State aliases:** Supply either `"isPlaying": true|false`, `"state": "playing"|"paused"|"stopped"`, or `"active": false`.
- **Artwork rules:**
  - Compress album art on the client before sending (recommended `256x256`–`384x384` JPEG at quality `75–85%`, typically `12–40 KB`; server enforces `384 KB` decoded binary max / `512 KB` total HTTP body max).
  - `"artworkBase64"` accepts raw Base64 or a `data:image/...;base64,...` URI. Passing `null` or `""` clears artwork.
  - Fallback `"artworkUrl"` accepts an `http://` or `https://` URL if raw bytes are unavailable.
  - **Bandwidth optimization:** If you `POST` the same `title` + `artist` again (for example, on pause/resume or seek) and **omit** both `"artworkBase64"` and `"artworkUrl"`, Plinth preserves the already-cached cover image instead of clearing it.
- **Response (`200 OK`):** Full `MediaStateObject`.

### 2. `PATCH /api/v1/media` — Lightweight Playback State / Seek Sync
Update any subset of `isPlaying`, `state`, `positionMillis`, `durationMillis`, `playbackSpeed`, or metadata without re-sending Base64 album art:

```json
{
  "isPlaying": false,
  "positionMillis": 84120
}
```
**Response (`200 OK`):** Updated `MediaStateObject`.

### 3. `DELETE /api/v1/media` — Stop & Clear Active Media
Clears the current track and artwork immediately, returning Plinth's clock from `50/50` split mode back to normal `62/38` mode.

**Response (`200 OK`):** Cleared `MediaStateObject` (`"active": false`, `"state": "stopped"`).

### 4. `GET /api/v1/media` — Inspect Current Media State
Returns `MediaStateObject` with live `positionMillis` computed from Plinth's local clock. Pass `?includeArtwork=1` if you also need `"artworkBase64"` back.

### 5. `GET /api/v1/media/commands?afterSeq=0&waitMs=25000` — Long-Poll Transport Commands
Receives transport commands triggered when the user taps buttons on Plinth (`play`, `pause`, `previous`, `next`, or SeekBar `seek`).

- **Query parameters:**
  - `afterSeq` (`Long`, default `0`): Return only commands with `seq > afterSeq`.
  - `waitMs` (`Long`, default `0`, max `30000`): How long Plinth keeps the HTTP response open waiting silently if no new command is queued yet. Recommended: **`25000`** with a client HTTP read timeout of **`35000 ms`**.
- The instant the user taps a transport button on Plinth, the waiting request wakes up and returns immediately (`< 5 ms` LAN latency). On timeout with no button taps, Plinth returns an empty `"commands": []` array cleanly.

**Response (`200 OK`):**
```json
{
  "latestSeq": 4,
  "commands": [
    {
      "seq": 4,
      "action": "pause",
      "positionMillis": null,
      "createdAtMillis": 1765720015120
    }
  ]
}
```

**Possible `action` values:**
| Action | `positionMillis` | Client Action |
|---|---|---|
| `"play"` | `null` | `transportControls.play()` |
| `"pause"` | `null` | `transportControls.pause()` |
| `"toggle"` | `null` | Toggle play/pause |
| `"previous"` | `null` | `transportControls.skipToPrevious()` |
| `"next"` | `null` | `transportControls.skipToNext()` |
| `"seek"` | `Long` (`>= 0`) | `transportControls.seekTo(positionMillis)` |

### 6. `POST /api/v1/media/command` — Trigger Media Command via API
Enqueues a command identically to tapping a Plinth button (useful for scripts, testing, or web remote control):

```json
{
  "action": "seek",
  "positionMillis": 90000
}
```
**Response (`200 OK`):** `{"command": { ... }, "media": { ... }}`.

---

## 8. Device Settings, Alarm Sounds & Calendar Sync API

All device preferences, Google Calendar OAuth/sync operations, and custom/internal alarm sounds can be read and controlled remotely. Changes broadcast `SETTINGS_CHANGED` / `ALARMS_CHANGED` / `CALENDAR_UPDATED` internally so Plinth updates live on screen.

### A. Device Settings (`/api/v1/settings*`)

#### 1. `GET /api/v1/settings`
Returns every device preference category and runtime status:

```json
{
  "clock": {
    "use24Hour": false,
    "showSeconds": false,
    "accentColor": "teal",
    "clockFont": "default",
    "applyFontToDate": false,
    "burnInShift": true,
    "autoBrightness": false,
    "deskBrightness": 50,
    "mediaPrioritizePage": true,
    "roundedCorners": true,
    "cornerRadiusDp": 6
  },
  "calendar": {
    "lookahead": "14",
    "syncBirthdays": true,
    "syncTasks": true,
    "includeUndatedTasks": true,
    "weekStartMonday": true,
    "syncIntervalMinutes": 60,
    "hiddenCalendarIds": [],
    "idleTimeoutEnabled": true,
    "idleTimeoutSeconds": 15
  },
  "ambient": {
    "enabled": false,
    "startMinutes": 1380,
    "endMinutes": 390,
    "startTime": "23:00",
    "endTime": "06:30",
    "daysMask": 127,
    "days": ["MON","TUE","WED","THU","FRI","SAT","SUN"],
    "wakeSeconds": 7,
    "wakeBrightness": 15,
    "nonRootBehavior": "black_screen"
  },
  "lightBlackout": {
    "enabled": false,
    "turnOffLux": 5,
    "turnOnLux": 15,
    "debounceSeconds": 3,
    "sensorAvailable": true
  },
  "root": {
    "enabled": false,
    "sysfsPathOverride": "",
    "detectedSysfsPath": "/sys/class/leds/lcd-backlight/brightness",
    "maxBrightness": 255
  },
  "alarms": {
    "defaultSnoozeMinutes": 9,
    "autoDismissMinutes": 10,
    "defaultVolumeRamp": true
  },
  "webServer": {
    "enabled": true,
    "preferredPort": 8420,
    "activePort": 8420,
    "pinSet": false
  },
  "storage": {
    "allFilesGranted": true,
    "soundsFolder": "/storage/emulated/0/Plinth/Alarms"
  }
}
```

#### 2. `PATCH /api/v1/settings` (or `PUT /api/v1/settings`)
Updates any subset of categories/fields.
- **Validation constraints:**
  - `clock.accentColor`: `"teal" | "amber" | "blue_grey" | "red"`
  - `clock.clockFont`: `"default" | "google_sans_flex" | "montserrat" | "barlow_condensed" | "roboto_mono" | "rubik" | "roboto_slab" | "space_grotesk" | "inter"`
  - `clock.fontAxes`: object mapping variable font keys to `{axisTag: number}` overrides (Android 8.0+ renders live; saved & synced on Android 7):
    - `"google_sans_flex"`: `wght` (`1..1000`), `wdth` (`25..151`), `opsz` (`1..144`), `ROND` (`0..100`), `slnt` (`-10..0`)
    - `"default"` (Roboto): `wght` (`100..900`), `wdth` (`75..100`), `ital` (`0 | 1`)
    - `"inter"`: `wght` (`100..900`), `opsz` (`14..32`), `ital` (`0 | 1`)
    - `"montserrat"`: `wght` (`100..900`), `ital` (`0 | 1`)
  - `clock.supportedFontAxes` (read-only in `GET /api/v1/settings`): axis descriptors (`tag`, `label`, `min`, `max`, `default`, `step`, `isToggle`) per variable font.
  - `clock.applyFontToDate`: `boolean`
  - `clock.autoBrightness`: `boolean` (uses `BRIGHTNESS_OVERRIDE_NONE` in normal mode while keeping room-light auto-blackout independent)
  - `clock.deskBrightness`: `1..100`
  - `clock.mediaPrioritizePage`: `boolean` (moves Media right beside Clock when active)
  - `clock.roundedCorners`: `boolean` (native slight rounding toggle)
  - `clock.cornerRadiusDp`: `2..12` (default `6`; sharp fallback `2` when disabled)
  - `calendar.lookahead`: `"7" | "14" | "30" | "60" | "month_end"`
  - `calendar.syncIntervalMinutes`: `0 | 30 | 60 | 180` (`0` = manual)
  - `calendar.idleTimeoutEnabled`: `boolean` (default `true`; auto-returns Calendar page to Clock on idle)
  - `calendar.idleTimeoutSeconds`: `5..120` (default `15`)
  - `ambient.startMinutes` / `endMinutes`: `0..1439` (or `ambient.startTime` / `endTime`: `"HH:MM"`)
  - `ambient.days` (`["MON", ...]`) or `ambient.daysMask` (`0..127`)
  - `ambient.wakeSeconds`: `3..30`
  - `ambient.wakeBrightness`: `1..50`
  - `ambient.nonRootBehavior`: `"black_screen" | "display_sleep"`
  - `lightBlackout.enabled`: `boolean`
  - `lightBlackout.turnOffLux`: `0..2000`
  - `lightBlackout.turnOnLux`: `0..5000` (must be `>= turnOffLux`)
  - `lightBlackout.debounceSeconds`: `1..30`
  - `alarms.defaultSnoozeMinutes`: `5 | 9 | 10 | 15 | 20 | 30`
  - `alarms.autoDismissMinutes`: `0 | 1 | 2 | 5 | 10 | 15 | 30` (`0` = never auto-dismiss)
  - `webServer.preferredPort`: `0` (auto) or `1024..65535`
  - `webServer.pin`: pass string to set new PIN, `""` to clear, or **omit** to keep unchanged.
- Enabling `root.enabled: true` probes `su` synchronously and returns `400 root_unavailable` if root is unavailable.
- Changing `webServer.preferredPort` or `webServer.enabled` schedules a restart `250 ms` after sending the HTTP `200 OK` response.

#### 3. `POST /api/v1/settings/root/probe` & `POST /api/v1/settings/root/test`
- `probe` probes `su` and sysfs paths (`/sys/class/leds/lcd-backlight/brightness`, `/sys/class/backlight/*/brightness`, `/sys/class/leds/*backlight*/brightness`, or `sysfsPathOverride`).
- `test` turns hardware backlight off (`0`) for 3 seconds and guarantees restoration (`200 OK` with `{"success":true,"detail":...}`).

#### 4. `GET /api/v1/ambient/light`
Reads the current room light level from `Sensor.TYPE_LIGHT` (uses a cached reading if `<= 2500 ms` old, otherwise performs a short one-shot sensor sample up to `1200 ms`):
```json
{
  "sensorAvailable": true,
  "sensorName": "TCS3720 Light",
  "maxRange": 65535.0,
  "lux": 12.4,
  "description": "Dim bedroom",
  "timestampMillis": 1734592000000,
  "ageMillis": 120,
  "lightBlackoutEnabled": true,
  "turnOffLux": 5,
  "turnOnLux": 15,
  "debounceSeconds": 3,
  "isDark": false
}
```

---

### B. Alarm Sounds & Internal Storage Upload (`/api/v1/sounds`)

#### 1. `GET /api/v1/sounds`
Returns storage permission status, Plinth's upload folder path (`Plinth/Alarms` on internal storage when `MANAGE_EXTERNAL_STORAGE` / storage access is granted), default/silent items, uploaded files, internal storage audio files, and system alarm tones:

```json
{
  "allFilesGranted": true,
  "soundsFolder": "/storage/emulated/0/Plinth/Alarms",
  "systemDefaults": [
    { "uri": null, "title": "Default alarm sound", "category": "default", "sizeBytes": 0, "relativePath": "" },
    { "uri": "", "title": "Silent", "category": "silent", "sizeBytes": 0, "relativePath": "" }
  ],
  "systemTones": [ ... ],
  "uploadedFiles": [ ... ],
  "storageFiles": [ ... ]
}
```
Pass any returned `"uri"` into `POST /api/v1/alarms` or `PATCH /api/v1/alarms/{id}` (`ringtoneUri`).

#### 2. `POST /api/v1/sounds`
Uploads an audio file (`mp3`, `ogg`, `wav`, `m4a`, `aac`, `flac`, `opus`, `mid`, `midi`, `amr`, `3gp`; max `15 MB` file / `16 MB` body) into `Plinth/Alarms`:
- **Option 1 — Raw binary upload:** Send raw file bytes as HTTP body with `?filename=my_alarm.mp3` or header `X-Filename: my_alarm.mp3` (`Content-Type: audio/mpeg` or `application/octet-stream`).
- **Option 2 — JSON Base64 upload:** `{"filename": "my_alarm.mp3", "dataBase64": "..."}` (`Content-Type: application/json`).
- **Response (`201 Created`):** Sound entry with saved `"uri"` (`file:///...`), `"title"`, `"sizeBytes"`, and `"relativePath"`.

#### 3. `DELETE /api/v1/sounds?uri=...` (or `?filename=...`)
Deletes a custom uploaded file strictly inside Plinth's `Alarms` folder.

---

### C. Google Calendar Sync & Remote OAuth (`/api/v1/calendar/*`)

1. `GET /api/v1/calendar/status` — returns `oauthConfigured`, `oauthClientIdPreview`, `signedIn`, `accountEmail`, `lastSyncMillis`, `lastSyncStatus`, `itemCount`, `calendars` (`{id, summary, colorHex, isPrimary, visible}`), and `hiddenCalendarIds`.
2. `POST /api/v1/calendar/oauth` — configures Desktop App OAuth credentials via `{"clientId":"...","clientSecret":"..."}` OR `{"credentialsJson":"<raw client_secret.json>"}`.
3. `POST /api/v1/calendar/auth/start` — starts a remote PKCE session and returns `{"sessionId":"...","authUrl":"https://accounts.google.com/o/oauth2/v2/auth?...","redirectUri":"http://127.0.0.1:49152/callback"}`. Open `authUrl` in the client browser and copy the redirected `http://127.0.0.1:49152/callback?code=...` URL.
4. `POST /api/v1/calendar/auth/complete` — finishes OAuth sign-in with `{"sessionId":"...","redirectInput":"<url or code>","autoSync":true}`.
5. `POST /api/v1/calendar/auth/disconnect` — revokes local tokens, clears cached events, and cancels background sync jobs.
6. `POST /api/v1/calendar/sync` — runs immediate Google Calendar + Contacts Birthdays + Tasks sync and returns `{"result": {...}, "status": {...}}`.
7. `PUT /api/v1/calendar/visible` — updates displayed calendars (`{"visibleCalendarIds":[...],"syncNow":true}` or `{"hiddenCalendarIds":[...]}`).

### D. Portable Config Backup & Restore (`.plconf`) (`/api/v1/config`)

Export and restore a complete JSON `.plconf` bundle containing every device setting (including the actual `webServer.pin`), all saved alarms, and Google Calendar OAuth credentials + session tokens (`refreshToken`, `accessToken`, `accessTokenExpiresAtMillis`, `accountEmail`, and cached calendar list metadata).

> **Security note:** `.plconf` files are unencrypted plaintext JSON when exported with `webServer.pin` or `calendarSession`. Protect `/api/v1/config` with a Plinth PIN and store backups privately.

#### 1. `GET /api/v1/config`
Extracts the current device configuration as pretty-printed JSON.

- **Optional query parameters:**
  - `includeSettings`: `1` (default) | `0`
  - `includeAlarms`: `1` (default) | `0`
  - `includeCalendarSession`: `1` (default) | `0`
  - `download`: `0` (default) | `1` — sets `Content-Disposition: attachment; filename="plinth-config-YYYYMMDD-HHMM.plconf"`

**Response (`200 OK`):**
```json
{
  "format": "plinth-config",
  "formatVersion": 1,
  "app": "Plinth",
  "appVersion": "1.2.0",
  "exportedAtMillis": 1766227200000,
  "settings": {
    "clock": { ... },
    "calendar": { ... },
    "ambient": { ... },
    "lightBlackout": { ... },
    "root": { "enabled": false, "sysfsPathOverride": "" },
    "alarms": { ... },
    "webServer": { "enabled": true, "preferredPort": 8420, "pin": "" }
  },
  "alarms": [
    {
      "id": 1,
      "hour": 7,
      "minute": 30,
      "enabled": true,
      "daysMask": 31,
      "days": ["MON", "TUE", "WED", "THU", "FRI"],
      "label": "Wake up",
      "ringtoneUri": null,
      "vibrate": true,
      "snoozeMinutes": 9,
      "volumeRamp": true
    }
  ],
  "calendarSession": {
    "oauthClientId": "...",
    "oauthClientSecret": "...",
    "refreshToken": "...",
    "accessToken": "...",
    "accessTokenExpiresAtMillis": 1766230800000,
    "accountEmail": "user@example.com",
    "calendars": [
      { "id": "primary", "summary": "Personal", "colorHex": "#80CBC4", "isPrimary": true }
    ]
  }
}
```
Device/runtime-only fields (`storage`, `webServer.activePort`, `webServer.pinSet`, `lightBlackout.sensorAvailable`, `root.detectedSysfsPath`, `root.maxBrightness`) are intentionally omitted for cross-device portability.

#### 2. `POST /api/v1/config` (or `PUT /api/v1/config`)
Imports a `.plconf` JSON payload (max body `4 MB`). Any subset of `settings`, `alarms`, and `calendarSession` may be present.

- **Optional query parameters:**
  - `mode`: `replace` (default — replaces all existing alarms) | `merge` (keeps existing alarms and appends imported alarms with fresh IDs). Can also be supplied via top-level JSON `"importMode"`.
  - `syncCalendar`: `1` (default) | `0` — triggers an asynchronous Google Calendar sync if a valid session was restored.
- **Portability safeguard:** If `settings.root.enabled` is `true` on an unrooted target device, Plinth leaves root backlight disabled instead of failing the import and records a note in `warnings`.
- **Re-encryption on restore:** Imported Google OAuth secrets and tokens are re-encrypted under the target device's own Android Keystore AES-GCM key.
- Changing `webServer.preferredPort` or `webServer.enabled` schedules a restart `250 ms` after sending `200 OK`.

**Response (`200 OK`):**
```json
{
  "settingsRestored": true,
  "alarmsImported": 2,
  "alarmMode": "replace",
  "calendarOAuthRestored": true,
  "calendarSessionRestored": true,
  "calendarsRestored": 2,
  "accountEmail": "user@example.com",
  "warnings": []
}
```

---

## 9. Countdown Timer, Pomodoro & Remote Page Switching API

All timer/Pomodoro features and automatic remote screen switching are exposed under `/api/v1/timer*` and `/api/v1/ui/page`. Timers run independently of `AlarmManager` / `AlarmService`; when an alarm fires, any playing timer chime stops immediately and the timer only pauses if `pauseOnAlarm` is `true`.

| Method & Path | Purpose |
|---|---|
| `GET /api/v1/timer` | Current timer/Pomodoro runtime snapshot (`mode`, `status`, `isRinging`, `remainingMillis`, `activeTree`, `savedPomodoroTree`, `settings`, `sessionCount`, `currentPage`) |
| `POST /api/v1/timer/standard/start` | Start standard countdown (`{"hours":0,"minutes":15,"seconds":0,"label":"Tea","autoSwitchPage":true}` or `durationSeconds`) |
| `POST /api/v1/timer/pomodoro/plan` | Preview auto-divided Pomodoro segments for `{"totalMinutes":120}` (exact sum; e.g. `30 -> 25-(5)`, `120 -> 25-(5)-25-(5)-25-(10)-25`, `130 -> 25-(5)-25-(5)-30-(10)-30`) |
| `POST /api/v1/timer/pomodoro/start` | Start Pomodoro from `{"segments":[...]}` or `{"totalMinutes":120}` (or saved tree if omitted), with optional `label` and `autoSwitchPage` |
| `PUT /api/v1/timer/pomodoro/tree` | Save custom editable session tree (`{"segments":[{"id":"...","phase":"focus|break","durationMinutes":25,"label":"..."}]}`) |
| `POST /api/v1/timer/pause` | Pause active countdown |
| `POST /api/v1/timer/resume` | Resume paused countdown |
| `POST /api/v1/timer/skip` | Skip current session/break (logged as `"skipped"`) |
| `POST /api/v1/timer/reset` | Stop/reset active countdown or dismiss a ringing completed timer/Pomodoro (logged as `"cancelled"` if elapsed >= 1s while running/paused). Completion rings loop until dismissed or until the configured alarm auto-dismiss duration expires (`0` = never). |
| `GET /api/v1/timer/settings` | Read timer & Pomodoro sounds, volumes, and behavior settings |
| `PATCH /api/v1/timer/settings` | Update `timerSoundUri`, `pomodoroTransitionSoundUri`, `pomodoroCompleteSoundUri` (`""` silent, `builtin:timer_chime`, `builtin:pomodoro_transition`, `builtin:pomodoro_complete`, `content://`, `file://`, or `/...`), `timerVolumePercent` (`5..100`), `pomodoroVolumePercent` (`5..100`, default `35`), `autoSwitchOnRemoteStart`, `pauseOnAlarm`, `autoStartPomodoroBreaks` |
| `GET /api/v1/timer/sessions` | Retrieve saved JSON session history entries from the single unified `plinth-timer-sessions.json` (`schemaVersion: 2`, including `elapsedWallSeconds`, `skipped`, `skippedAtSeconds`, `remainingSecondsAtEnd`, `pauseCount`, `totalPausedSeconds`, and `pauses: [{pausedAtMillis, resumedAtMillis, durationSeconds}]`; no statistics UI) |
| `GET /api/v1/timer/sessions/export` | Download the unified `plinth-timer-sessions.json` as an attachment |
| `DELETE /api/v1/timer/sessions` | Clear saved session history |
| `GET /api/v1/ui/page` | Return active Plinth display page (`"timer"`, `"clock"`, `"calendar"`, or `"media"`) |
| `POST /api/v1/ui/page` | Switch Plinth display remotely (`{"page":"timer","wake":true}`) |

---

## 10. Error Format & Codes

Every error response uses JSON:
```json
{
  "error": "validation_error",
  "message": "'hour' must be 0..23"
}
```

| HTTP Status | `error` Code | Cause |
|---|---|---|
| `400` | `validation_error` | Invalid JSON or invalid alarm/settings/media/command fields |
| `400` | `invalid_id` | Non-numeric or `<= 0` alarm `{id}` in path |
| `400` | `root_unavailable` / `root_test_failed` | `su` unavailable or sysfs backlight test failed |
| `400` | `upload_error` / `delete_error` | Unsupported/empty audio upload or file deletion error |
| `400` | `oauth_unconfigured` / `auth_failed` / `auth_session_expired` / `sync_failed` | Google OAuth or sync failure |
| `401` | `pin_required` | Missing or invalid `X-Plinth-Pin` / `Authorization: Bearer` header |
| `404` | `alarm_not_found` | Alarm ID does not exist |
| `404` | `not_found` | Unknown path |
| `405` | `method_not_allowed` | Unsupported HTTP verb for the endpoint |
| `413` | `payload_too_large` | Body exceeds `512 KB` (JSON), `4 MB` (`/api/v1/config`), or `16 MB` (`/api/v1/sounds`) |

---

## 11. Client Implementation Best Practices

### Alarms & Settings
1. **Always refetch after mutations (or refresh `/api/v1/alarms`, `/api/v1/settings`, and `/api/v1/status` together):** Alarms and settings can also be modified directly on the Plinth bedside screen, so refresh when returning to foreground.
2. **Respect `use24Hour` & `timezone` from `/api/v1/status`:** Display alarm times cleanly alongside the countdown computed from `nextTriggerMillis` vs. `deviceTimeMillis`.
3. **Select or upload alarm sounds via `/api/v1/sounds`:** Fetch `GET /api/v1/sounds` when opening the alarm editor so the user can pick system tones, internal storage files, or upload custom audio via `POST /api/v1/sounds` and write the selected `"uri"` into `ringtoneUri`.
4. **Handle reachability gracefully:** If the Plinth device is asleep/off-network or its IP changed via DHCP, fall back to re-resolving `_plinth-alarm._tcp.` via `NsdManager` before showing a connection error and manual `host:port` prompt.

### Android Companion Client for Media Sync
1. **Use `MediaSessionManager` + `NotificationListenerService`:**
   - Observe active sessions via `mediaSessionManager.addOnActiveSessionsChangedListener(...)` (never pick your own fake session; select the active playing session or top controller).
   - Register `MediaController.Callback` (`onMetadataChanged`, `onPlaybackStateChanged`, `onSessionDestroyed`) so reports are **100% event-driven**.
2. **Avoid spamming `POST /api/v1/media` with artwork:**
   - Track a hash/key of `(title, artist, album, artworkBitmapGenId)` on the client. Send `artworkBase64` (downscaled `<= 320px` JPEG) only when the track or cover changes; send `PATCH /api/v1/media` with `isPlaying`, `positionMillis`, and `playbackSpeed` on play/pause/seek/buffering completion!
   - When computing `positionMillis` from Android `PlaybackState`, adjust for `SystemClock.elapsedRealtime() - playbackState.lastPositionUpdateTime` right before sending `POST`/`PATCH` if the `PlaybackState` timestamp is slightly older than `now`:
     ```kotlin
     val exactPos = if (pbState.state == PlaybackState.STATE_PLAYING) {
         pbState.position + ((SystemClock.elapsedRealtime() - pbState.lastPositionUpdateTime) * pbState.playbackSpeed).toLong()
     } else {
         pbState.position
     }.coerceAtLeast(0L)
     ```
   - Send `DELETE /api/v1/media` (or `POST` with `{"state":"stopped"}`) when `onSessionDestroyed()` fires or the last media controller disappears.
3. **Run one quiet long-poll loop while connected:**
   - Start with `afterSeq = 0` (or read `GET /api/v1/media/commands` once with `waitMs=0` on connect to grab `latestSeq` and ignore stale commands from earlier sessions!).
   - Loop `GET /api/v1/media/commands?afterSeq=$seq&waitMs=25000`:
     - On `commands.isNotEmpty()`: execute each command (`transportControls.play()`, `.pause()`, `.skipToPrevious()`, `.skipToNext()`, `.seekTo(pos)`) and update `seq = resp.latestSeq`.
     - Notice `MediaController.Callback` will immediately fire back to report the real new `PlaybackState` / metadata to Plinth cleanly!
     - On HTTP/socket error, apply exponential backoff (`1s -> 2s -> 5s -> 15s`) and re-resolve mDNS if needed.
