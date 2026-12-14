# Plinth Client Integration Guidelines (LAN Alarm API & Discovery)

Use this specification when building an external companion app (mobile, desktop, CLI, or web client) that creates, edits, toggles, and deletes alarms on a **Plinth** desk clock over your local network.

---

## 1. Architecture Overview

- **Plinth stays the source of truth.** Plinth hosts an embedded HTTP/1.1 JSON REST server (`AlarmWebServer`) and embedded web dashboard inside `AlarmWebServerService` whenever Plinth is running and **Enable LAN Alarm Web UI** is enabled in Settings.
- All alarm scheduling (`AlarmManager.setAlarmClock()`), ringtones, snoozing, and triggering happen strictly on the Plinth device.
- Whenever a remote client mutates an alarm via the HTTP API, Plinth persists the change, updates the OS alarm schedule immediately, and broadcasts `com.plinth.clock.action.ALARMS_CHANGED` internally so the clock screen and alarm list update live.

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
- **CORS:** Server includes `Access-Control-Allow-Origin: *`, `Access-Control-Allow-Methods: GET, POST, PUT, PATCH, DELETE, OPTIONS`, and `Access-Control-Allow-Headers: Content-Type, Authorization, X-Plinth-Pin`, so browser-based tools work directly.
- **Size Limits:** Request headers max `16 KB`; request body max `64 KB`.
- **Timeout:** Socket read timeout on server is `10,000 ms`. Use sensible client connect/read timeouts (e.g., `3–5s` connect, `5–10s` read).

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
  "vibrate": true,
  "snoozeMinutes": 9,
  "volumeRamp": true,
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
| `ringtoneUri` | `String?` | `null`, `""`, or `content://...` | Read-only via API (`null` = default alarm sound, `""` = silent) |
| `vibrate` | `Boolean` | `true` \| `false` | Default `true` on create |
| `snoozeMinutes` | `Int` | `1..60` | Defaults to device `defaultSnoozeMinutes` if omitted |
| `volumeRamp` | `Boolean` | `true` \| `false` | Defaults to device `defaultVolumeRamp` if omitted (30s gentle fade-in) |
| `nextTriggerMillis` | `Long?` | Epoch ms or `null` | Computed by Plinth; `null` when `enabled == false` |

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
  "apiVersion": 1,
  "serverPort": 8420,
  "deviceTimeMillis": 1765560123456,
  "timezone": "Asia/Kolkata",
  "use24Hour": false,
  "defaultSnoozeMinutes": 9,
  "defaultVolumeRamp": true,
  "authRequired": false,
  "nextAlarm": {
    "id": 3,
    "triggerMillis": 1765610400000,
    "isSnooze": false,
    "label": "Wake up"
  }
}
```
(`nextAlarm` is `null` if no alarms or snoozes are currently armed.)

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
  "enabled": true,
  "vibrate": true,
  "snoozeMinutes": 9,
  "volumeRamp": true
}
```
Required: `hour`, `minute`. All other fields are optional. Remote-created alarms default `ringtoneUri` to `null` (Plinth's default system alarm ringtone).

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

## 7. Error Format & Codes

Every error response uses JSON:
```json
{
  "error": "validation_error",
  "message": "'hour' must be 0..23"
}
```

| HTTP Status | `error` Code | Cause |
|---|---|---|
| `400` | `validation_error` | Invalid JSON or out-of-range field (`hour`, `minute`, `snoozeMinutes`, `daysMask`, day name) |
| `400` | `invalid_id` | Non-numeric or `<= 0` alarm `{id}` in path |
| `401` | `pin_required` | Missing or invalid `X-Plinth-Pin` / `Authorization: Bearer` header |
| `404` | `alarm_not_found` | Alarm ID does not exist |
| `404` | `not_found` | Unknown path |
| `405` | `method_not_allowed` | Unsupported HTTP verb for the endpoint |

---

## 8. Client Implementation Best Practices

1. **Always refetch after mutations (or refresh `/api/v1/alarms` + `/api/v1/status` together):** Alarms can also be created, edited, snoozed, or dismissed directly on the Plinth bedside screen, so refresh when the client app returns to foreground and allow pull-to-refresh (or lightweight 10–30s foreground polling of `/api/v1/status` + `/api/v1/alarms`).
2. **Respect `use24Hour` & `timezone` from `/api/v1/status`:** Display alarm times cleanly alongside the countdown computed from `nextTriggerMillis` vs. `deviceTimeMillis` (adjusting for minor client clock skew if desired).
3. **Preserve `ringtoneUri` transparently:** Because ringtone URIs are Android `content://` references local to the Plinth device, the API does not accept raw `ringtoneUri` writes; show a read-only indicator if `ringtoneUri` is `""` (Silent) or a custom URI, or `"Default alarm sound"` when `null`.
4. **Handle reachability gracefully:** If the Plinth device is asleep/off-network or its IP changed via DHCP, fall back to re-resolving `_plinth-alarm._tcp.` via `NsdManager` before showing a connection error and manual `host:port` prompt.
