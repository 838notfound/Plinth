# Plinth

**Give an old Android phone or tablet a second life as a calm, distraction-free bedside alarm clock, calendar display, and desk companion.**

Plinth turns an Android 7.0+ device into a dedicated always-on clock with a crisp pure-black canvas, reliable alarms, Google Calendar sync (no Google Play Services required!), room-light auto-dimming, media controls, and a built-in web dashboard you can open from your phone or computer.

![Plinth Desk Clock](docs/screenshots/desk-clock.png)

> **At a glance:** Runs on **Android 7.0 Nougat and newer** · **No Google Play Services needed** · **Pure-black dark theme** inspired by classic Android 7 Material Design · **Control everything from your Wi-Fi browser** · **Optional root backlight-off** for LCD screens.

---

## Table of Contents

- [Why Plinth?](#why-plinth)
- [Screenshots](#screenshots)
- [What Plinth Can Do](#what-plinth-can-do)
- [Getting Started](#getting-started)
- [Everyday Controls & Gestures](#everyday-controls--gestures)
- [User Guides](#user-guides)
  - [Setting Up Alarms & Custom Sounds](#1-setting-up-alarms--custom-sounds)
  - [Using the Web Dashboard (Control Center)](#2-using-the-web-dashboard-control-center)
  - [Nighttime Blackout, Light Sensor & Wave-to-Wake](#3-nighttime-blackout-light-sensor--wave-to-wake)
  - [Connecting Google Calendar, Birthdays & Tasks](#4-connecting-google-calendar-birthdays--tasks)
  - [Now Playing & Media Controls](#5-now-playing--media-controls)
  - [Personalizing the Look](#6-personalizing-the-look)
  - [Backing Up & Restoring Your Setup (`.plconf`)](#7-backing-up--restoring-your-setup-plconf)
- [Troubleshooting & FAQ](#troubleshooting--faq)
- [For Developers & Builders](#for-developers--builders)

---

## Why Plinth?

Many spare Android phones and tablets end up in a drawer because newer apps slow them down or require updated Google Play Services. Plinth is built to be **lightweight, battery-friendly, and genuinely pleasant to look at on a nightstand or desk**:

- **Zero clutter, pure black background:** Huge, easy-to-read digits with tabular spacing so numbers never jitter as the clock ticks.
- **No Play Services needed:** Works cleanly on de-Googled devices, custom ROMs, and older Android 7 tablets — including syncing your Google Calendar, birthdays, and tasks.
- **Built to stay reliable:** Uses exact system alarms so it rings on time even after deep sleep, restarts, or timezone changes.
- **Manage it from the couch:** Hate typing on a small bedside tablet? Open Plinth's built-in web page on your phone or laptop over home Wi-Fi to edit alarms, upload ringtones, connect your calendar, or tweak settings.

---

## Screenshots

<!-- Upload your screenshots to docs/screenshots/ using the filenames below and they will appear automatically. -->

| Desk Clock (Idle) | Desk Clock (With Media) | Quick Controls Overlay |
| :---: | :---: | :---: |
| ![Desk Clock](docs/screenshots/desk-clock.png) | ![Desk Clock With Media](docs/screenshots/desk-clock-media.png) | ![Clock Controls Overlay](docs/screenshots/clock-controls.png) |

| Calendar (Landscape) | Calendar (Portrait) | Full Media Controls |
| :---: | :---: | :---: |
| ![Calendar Landscape](docs/screenshots/calendar-landscape.png) | ![Calendar Portrait](docs/screenshots/calendar-portrait.png) | ![Full Media Controls](docs/screenshots/media-controls.png) |

| Alarms List | Alarm Ringing Screen | Settings |
| :---: | :---: | :---: |
| ![Alarms List](docs/screenshots/alarms.png) | ![Alarm Ringing](docs/screenshots/alarm-ringing.png) | ![Settings](docs/screenshots/settings.png) |

| Web Dashboard — Alarms | Web Dashboard — Calendar | Web Dashboard — Settings |
| :---: | :---: | :---: |
| ![Web Dashboard Alarms](docs/screenshots/web-ui-alarms.png) | ![Web Dashboard Calendar](docs/screenshots/web-ui-calendar.png) | ![Web Dashboard Settings](docs/screenshots/web-ui-settings.png) |

---

## What Plinth Can Do

Plinth has **four main screens** you can swipe left and right between:

0. **Countdown Timer & Pomodoro** *(left of the clock, stays in landscape)*
   - Standard countdown timer with **hours, minutes, and seconds** input plus quick presets.
   - **Pomodoro auto-divider & session tree:** enter a total study duration (such as `30m`, `90m`, or `2h`) to automatically generate a focus/break schedule (e.g., `25-(5)`, `25-(5)-25-(10)-25`, `25-(5)-25-(5)-25-(10)-25`), customize every session and break length in the tree, skip the active segment at any time, and hear one gentle peaceful chime on seamless transitions.
   - Displays a small current-time clock while a timer runs, loops the completion sound after a standard timer or the final Pomodoro block until dismissed (matching your alarm auto-dismiss duration), saves every session (with pause intervals/durations and skip timestamps) into one unified `Plinth/Exports/plinth-timer-sessions.json` file, yields cleanly to alarms, and is fully controllable (including automatic screen switching) from the LAN Web UI and REST API.

1. **Desk Clock** *(stays in landscape)*
   - Giant time display (`12-hour` or `24-hour`, with optional seconds) alongside the day, date, your next scheduled alarm, and today's upcoming event.
   - Automatically shifts to a **50/50 split layout** with compact playback buttons when music or media is playing through a connected companion app.
   - Includes optional subtle pixel shifting every 60 seconds to help protect OLED/AMOLED screens from burn-in.

2. **Calendar, Birthdays & Tasks** *(rotates automatically between landscape and portrait)*
   - Shows a clean **monthly calendar grid** next to an upcoming agenda list (next 7, 14, 30, or 60 days, or the rest of the current month).
   - Pulls in **Google Calendar events**, **Google Contacts birthdays**, and **Google Tasks** (read-only) — no Google Play Services required.
   - Lets you choose which calendars appear, start the week on Monday or Sunday, decide whether to include tasks without a due date, and automatically return to the Clock after idling (default `15s`, configurable `5–120s` or off).

3. **Full Media Controls** *(stays in landscape; moves beside Clock during playback by default)*
   - Displays album art, song title, artist, album, a draggable seek bar, timestamps, and Play/Pause, Previous, and Next controls.
   - Works with companion apps on your local Wi-Fi network without draining the network with constant polling.

Plus, behind the scenes:
- **Rock-solid bedside alarms** with custom labels, repeat schedules, gentle 30-second fade-in, vibration, snooze, auto-dismiss (with a missed-alarm notification), and custom audio files.
- **Smart nighttime blackout** using a schedule, your device's **ambient light sensor**, or a one-tap blackout button — plus **wave-to-wake** using the proximity sensor.
- **Built-in Web Control Center** right inside the app so you can adjust almost everything from a browser on your Wi-Fi network.

---

## Getting Started

1. **Install Plinth** on your Android device (Android 7.0 Nougat or newer). You can grab an APK from the project releases or build it yourself using the [developer instructions](#for-developers--builders).
2. **Place it on a stand and plug it in** (recommended for an always-on bedside or desk clock).
3. **Open Plinth** — it launches straight into the full-screen landscape Desk Clock.
4. **Tap once anywhere on the clock** to reveal the top and bottom control bars, then open **Settings** to pick your clock format, accent color, font, and brightness.
5. **Optional:** When prompted about storage access, tap **Grant access** if you want to pick music or upload custom alarm sounds into `Plinth/Alarms`. You can always grant or skip this later in **Settings**.

> **Tip:** The **Desk Clock**, **Media Controls**, **Settings**, and **Alarm Ringing** screens stay locked in landscape so they sit nicely on a stand. The **Calendar** and **Alarms** screens automatically rotate if you prefer holding the device upright.

---

## Everyday Controls & Gestures

| What you want to do | Gesture / Action |
| :--- | :--- |
| Show battery, brightness, Alarms & Settings | **Tap once** on the clock screen (auto-hides after 4 seconds) |
| Switch between Clock, Calendar & Media | **Swipe left or right** |
| Lower brightness instantly | Open overlay → tap **Quick Dim** (drops to 8%) |
| Turn automatic room-light blackout on/off | Open overlay → tap the **Auto Light** icon |
| Black out the screen right now | Open overlay → tap **Blackout** |
| Peek at the time during blackout | **Wave your hand** over the top/proximity sensor |
| See how to exit blackout | **Tap once** on the blacked-out screen |
| Exit blackout | **Double-tap** the screen or press **Volume Up / Down** |
| Return to the Clock from Calendar or Media | Press the **Back** button (or swipe back) |

---

## User Guides

### 1. Setting Up Alarms & Custom Sounds

![Alarms Screen](docs/screenshots/alarms.png)

1. Tap the clock screen once and tap **Alarms**.
2. Tap the **+** button to create a new alarm (or tap an existing alarm to edit it).
3. Set your **Time**, optional **Label**, and **Repeat** days — or pick a quick preset like *Weekdays*, *Weekends*, *Every day*, or *Once*.
4. Customize how it wakes you up:
   - **Ringtone:** Choose the *Default alarm sound*, *Silent*, a built-in *System alarm sound*, browse audio already on your device's internal storage, or **Add audio file to Plinth folder** to save a copy into `Plinth/Alarms`.
   - **Vibrate:** Toggle vibration on or off.
   - **Gentle fade-in (30s):** Slowly ramps up the alarm volume over 30 seconds instead of startling you awake.
   - **Snooze duration:** Pick `5`, `9` (default), `10`, `15`, `20`, or `30` minutes.
   - **Skip / delay specific dates:** Pause an alarm for the next 1/2/3 scheduled alarms, the next 7 days, or any freely selected dates on the calendar without turning off its regular schedule. Also available from the alarm card icon and the Web Dashboard.
5. Tap **Save**.

**Extra reliability features you don't have to think about:**
- **Auto-dismiss:** In **Settings → Alarms → Auto-dismiss alarm after**, choose when an unanswered alarm should stop ringing (`1`–`30` minutes, default `10`, or *Never*). If it stops on its own, Plinth leaves a silent **Missed alarm** notification.
- **No accidental silencing:** While an alarm is ringing, the hardware **Back** button is disabled so you can only choose **Snooze** or **Dismiss**.
- **Survives sleep & restarts:** Alarms bypass Android's Doze battery restrictions and automatically reschedule themselves after a reboot, app update, clock change, or timezone change.

---

### 2. Using the Web Dashboard (Control Center)

Plinth includes its own web page (**Plinth · Control Center**) hosted directly by the app whenever it is running — no cloud account or internet needed, just the same Wi-Fi network.

![Web Control Center](docs/screenshots/web-ui-alarms.png)

#### Opening the dashboard
1. On Plinth, tap the clock → **Settings → Local Network Web UI & API** (or just open **Alarms** and look under the title).
2. Look for the **Server address** — it will look something like `http://192.168.1.42:8420`.
3. Open that address in any web browser on your phone, tablet, or computer connected to the same Wi-Fi.

#### What you can do in the three tabs
- **Alarms:** Add, edit, toggle, or delete alarms, pick ringtones, and **upload custom audio files** (`.mp3`, `.wav`, `.ogg`, `.m4a`, `.flac`, `.aac`, `.opus`, and more — up to `15 MB`) straight from your phone or computer into `Plinth/Alarms`.
- **Calendar Sync:** Paste or upload your Google Cloud OAuth credentials, sign in using your computer's browser, choose which calendars to show, and trigger a manual sync.
- **Settings:** Adjust clock style, calendar options, ambient schedule, room-light thresholds, root backlight test, alarm defaults, server port, and optional PIN protection.

#### Adding a PIN for privacy
If you share your Wi-Fi network with roommates or guests, go to **Settings → Local Network Web UI & API → Optional API & Web PIN** and set a PIN. Anyone opening the web page (or using a companion app) will need to enter it first. Leaving it blank keeps access open on your local Wi-Fi.

> **Note:** The default port is `8420`. If another app is already using it, Plinth automatically picks a free port and updates the displayed **Server address**. You can also set a custom port (`1024–65535`) or choose `0` for automatic.

---

### 3. Nighttime Blackout, Light Sensor & Wave-to-Wake

You have **three easy ways** to darken the screen at night:

1. **Manual Blackout:** Tap the clock → **Blackout** whenever you're ready for sleep.
2. **Scheduled Blackout:** In **Settings → Ambient Schedule & Proximity Wake**, turn on **Enable ambient schedule**, then pick a **Start time**, **End time** (overnight ranges like `23:00` → `06:30` work naturally), and **Active days**.
3. **Auto Blackout by Room Light:** If your device has a light sensor, turn on **Auto blackout by room light** in Settings — or toggle it quickly right from the clock overlay!
   - Tap **Current room light level** in Settings to see a live lux readout of your room right now.
   - Use **Use current** to easily dial in your thresholds:
     - **Turn off below:** Screen blacks out when the room stays darker than this value (`0–2000 lx`).
     - **Turn on above:** Screen turns back on once the room gets brighter than this value (`0–5000 lx`). Keeping a gap between the two prevents flickering.
     - **Hold delay:** Wait `1–30` seconds before switching so passing shadows or quick flashes don't wake the display.

#### Peeking at the time (Wave-to-Wake)
While the screen is blacked out, simply **wave your hand over the device's proximity sensor** (usually near the top bezel/camera). Plinth will gently light up the clock for **3 to 30 seconds** (default `7` seconds) at a dim **1%–50% brightness** (default `15%`), then fade back to black.

#### Choosing how blackout behaves
- **Black screen (Default — best for wave-to-wake):** Covers the display in pure black at minimum brightness while keeping the proximity sensor active. On OLED/AMOLED screens, pure black pixels turn completely off.
- **Display sleep:** Allows Android's normal screen timeout to turn the screen off completely (note: wave-to-wake won't work while the screen hardware is asleep).
- **Optional Root Hardware Control (for LCD screens):** If your device is **rooted** and has an LCD panel (where even a pure-black screen still glows softly in a dark room), open **Settings → Root Hardware Control (LCD Backlight)** and enable **Enable root backlight off**. Plinth will turn the actual hardware backlight off to `0` during blackout and safely restore it on wake, alarm ring, volume press, or app close.
  - Always tap **Test Backlight Off (3s)** right after enabling it to confirm your device turns the screen off and reliably brings it back on after 3 seconds.

---

### 4. Connecting Google Calendar, Birthdays & Tasks

![Calendar Page](docs/screenshots/calendar-landscape.png)

Because Plinth works **without Google Play Services**, it connects directly to Google using your own free Google Cloud OAuth credentials. It only asks for **read-only** access, and setting it up takes about 5 minutes:

> **Shortcut:** Doing this on a computer? You can paste or import the JSON file and finish sign-in right inside the **Calendar Sync** tab of Plinth's [Web Dashboard](#2-using-the-web-dashboard-control-center)!

1. Open the [Google Cloud Console](https://console.cloud.google.com/) on a computer and **create a new project** (name it anything, like `Plinth`).
2. Go to **APIs & Services → Library** and enable the APIs you want to sync:
   - **Google Calendar API** *(required for events)*
   - **Google People API** *(optional — for contact birthdays)*
   - **Google Tasks API** *(optional — for your task list)*
3. Go to **APIs & Services → OAuth consent screen**, configure it as **External**, and add your own Google email address under **Test users** (you do not need to publish the app publicly).
4. Go to **APIs & Services → Credentials → Create Credentials → OAuth client ID**.
   - Choose **Desktop app** as the application type.
   - Download the JSON file (or copy the **Client ID** and **Client Secret**).
5. In Plinth, go to **Settings → Google Calendar & Sync (No GMS) → Google Cloud OAuth client** and either **Import JSON** or paste the ID and secret manually.
6. Tap **Connect Google account**.
   - **If your device's browser works normally:** Just sign in and approve — Plinth catches the login automatically.
   - **If your older Android 7 browser can't finish Google sign-in:** Tap **Copy Auth URL**, open that link on your phone or laptop, sign in, and copy the final address from the browser's address bar (it starts with `http://127.0.0.1:49152/callback?code=...`, even though the page itself will say it can't connect — that's completely normal!). Paste that URL back into Plinth and tap **Sign in with pasted URL**.
7. Once connected, choose **Calendars to display**, pick your **Event list time range** (`7`, `14`, `30`, `60` days, or *Rest of current month*), and set your **Background sync frequency** (*Every 30 minutes*, *Every hour*, *Every 3 hours*, or *Manual sync only*).

**Using the Calendar screen:**
- Tap any date on the monthly grid to see just that day's events, birthdays, and tasks.
- Tap **All** to go back to the full upcoming agenda, or **Today** to jump back to the current month.
- Tap any event or task to read its full details.
- Tap the **Sync** button anytime to refresh right away.

---

### 5. Now Playing & Media Controls

![Full Media Controls](docs/screenshots/media-controls.png)

Plinth can act as a bedside music display and remote for a companion app on your phone or computer over the same Wi-Fi network:

- As soon as media starts playing, the **Desk Clock** smoothly narrows to a **50/50 split** showing the track title, artist, elapsed time, **Previous / Play-Pause / Next**, an **Expand** button, and a **Dismiss** button to hide the bar.
- Dismissing the miniplayer keeps it hidden across song changes and pauses until playback stops completely, while the **Today** quick glance beside the clock switches to show **Now Playing** (song title and artist) whenever media is actively playing.
- Swipe right past the Calendar (or tap **Expand**) to open the **full-screen Media Controls** view with album cover art, album name, and a draggable seek bar.
- Pausing freezes the timer cleanly while keeping the Play button ready; if left paused for 15 seconds (or dismissed), the Desk Clock gently returns to its normal full layout.

> Plinth doesn't connect directly to Spotify/YouTube by itself — it receives playback info from any compatible LAN client app. If you want to build or connect your own client, check out [PLINTH_CLIENT_GUIDELINES.md](PLINTH_CLIENT_GUIDELINES.md).

---

### 6. Personalizing the Look

Open **Settings → Clock** to tailor Plinth to your nightstand:

- **24-hour format** & **Show seconds**
- **Accent color:**
  - `Teal 200` *(Default)*
  - `Amber 300` *(warm and easy on the eyes)*
  - `Blue Grey 300` *(subtle and minimal)*
  - `Red 300 (Night Vision)` *(great for dark bedrooms)*
- **Clock font:** Choose between **Roboto (Default · Variable)**, **Google Sans Flex (Variable)**, **Montserrat (Variable)**, **Barlow Condensed**, **Roboto Mono**, **Rubik**, **Roboto Slab**, **Space Grotesk**, or **Inter (Variable)** — plus an optional toggle to apply your chosen font to the day and date as well.
- **Variable font axes (Android 8.0+, Web UI & API):** Tune each variable font directly on its supported OpenType axes with a live clock preview:
  - **Google Sans Flex:** Weight (`wght`), Width (`wdth`), Optical size (`opsz`), Roundness (`ROND`), Slant (`slnt`)
  - **Roboto:** Weight (`wght`), Width (`wdth`), Italic (`ital`)
  - **Inter:** Weight (`wght`), Optical size (`opsz`), Italic (`ital`)
  - **Montserrat:** Weight (`wght`), Italic (`ital`)
- **Burn-in pixel shift:** Subtly nudges the layout a few pixels every 60 seconds (recommended for OLED/AMOLED displays).
- **Use system auto-brightness:** Follow Android's native auto-brightness in normal clock mode without interfering with room-light auto-blackout (blackout still turns the display down/off in darkness and returns smoothly to auto-brightness when light returns).
- **Desk display brightness:** Fine-tune your preferred resting brightness from `1%` to `100%` (automatically disabled while system auto-brightness is on; dragging the slider in the clock overlay switches back to manual brightness).
- **Prioritize Media page when playing:** Temporarily moves the **Media Controls** page right beside the Clock during active playback and pushes Calendar further out until playback stops or clears.
- **Slightly rounded corners:** Native toggle (on by default at `6dp`) with customizable rounding (`2–12dp`) to softly round sharp cards, buttons, day toggles, and calendar highlights — set back to `2dp` or toggle off for crisp classic corners.

---

### 7. Backing Up & Restoring Your Setup (`.plconf`)

Reinstalling Plinth or moving to a new bedside device? You can export everything into a single portable **`.plconf`** JSON file — including **all settings**, **your saved alarms**, your **Web Dashboard PIN**, and your **Google Calendar OAuth credentials & signed-in session** so you don't have to paste client secrets or log in again.

#### Exporting & importing on the device
1. Tap the clock → **Settings → Backup & Restore (.plconf)**.
2. Tap **Export config (.plconf)**, choose whether to include saved alarms and your Google Calendar credentials & session (all settings are always included), and pick where to save the file.
3. On a fresh install or another device, tap **Import config (.plconf)**, select the file, review the summary, and choose **Replace alarms** or **Keep & merge**.

#### Exporting & importing from the Web Dashboard or API
- Open the **Settings** tab of the [Web Dashboard](#2-using-the-web-dashboard-control-center) and use the **Backup & Restore (.plconf)** card to download or upload a `.plconf` file directly from your computer or phone.
- Companion apps and scripts can also pull or restore configs directly over Wi-Fi via `GET /api/v1/config` and `POST /api/v1/config` (see [PLINTH_CLIENT_GUIDELINES.md](PLINTH_CLIENT_GUIDELINES.md)).

> **Keep `.plconf` backups private:** When exported with your Google Calendar session or Web PIN, the file is saved as **plain, unencrypted JSON** so it can be restored across devices. Treat it like a password file and avoid sharing it publicly.

> **Tip:** Moving from a rooted LCD device to an unrooted one? Plinth safely keeps root backlight off disabled on the new device and lets you know instead of failing the import.

---

## Troubleshooting & FAQ

<details>
<summary><strong>I can't open the Web Dashboard from my phone or computer.</strong></summary>

- Make sure **Enable LAN Alarm Web UI** is turned on in **Settings → Local Network Web UI & API**.
- Confirm Plinth is currently open on the screen of the bedside device.
- Check that both devices are on the **same Wi-Fi network** (guest Wi-Fi networks often block devices from talking to each other — this is called "AP isolation").
- Double-check the exact **Server address** shown in Settings or on the Alarms screen in case the IP address or port changed.
</details>

<details>
<summary><strong>Google sign-in shows a broken page on my laptop at <code>127.0.0.1:49152/callback</code>.</strong></summary>

That is completely expected! Because your laptop isn't the device running Plinth, the page won't load — just **copy the entire URL from the address bar** (including everything after `?code=...`), paste it back into Plinth (or the Web Dashboard), and tap **Sign in with pasted URL**.
</details>

<details>
<summary><strong>The screen still glows softly in the dark during blackout.</strong></summary>

OLED/AMOLED screens turn pure black pixels completely off, while LCD screens still shine a backlight behind black pixels. If your device is **rooted**, try **Settings → Root Hardware Control (LCD Backlight)** and test it with **Test Backlight Off (3s)**. On unrooted LCD devices, you can switch **Non-root blackout behavior** to **Display sleep** so Android turns the panel off using the system screen timeout (note that wave-to-wake will not work while the screen is asleep).
</details>

<details>
<summary><strong>Auto blackout by room light turns on/off too easily when I walk by.</strong></summary>

Open **Settings → Ambient Schedule & Proximity Wake → Current room light level** and:
- Increase **Hold delay** (e.g., to `5–10` seconds) so brief shadows or passing headlights are ignored.
- Widen the gap between **Turn off below** and **Turn on above** so minor lighting changes don't make it flicker back and forth.
</details>

<details>
<summary><strong>Why can't I browse or upload custom alarm sounds?</strong></summary>

Make sure storage access is granted under **Settings → Alarms → Alarm sounds folder & storage access**. On Android 11 and newer, this opens the **All Files Access** screen so Plinth can read internal audio files and save uploads into `Plinth/Alarms`. Uploaded files must be a supported audio format (`mp3`, `wav`, `ogg`, `m4a`, `aac`, `flac`, `opus`, `mid`, `midi`, `amr`, `3gp`) and `15 MB` or smaller.
</details>

<details>
<summary><strong>Does Plinth need an internet connection?</strong></summary>

Not for the clock, alarms, blackout features, or local Web Dashboard! You only need your home Wi-Fi for the Web Dashboard and media bridge, and internet access if you choose to sync Google Calendar, Birthdays, or Tasks.
</details>

<details>
<summary><strong>Does Plinth have an API for scripts, Home Assistant, or companion apps?</strong></summary>

Plinth exposes a straightforward JSON REST API under `/api/v1/*` with optional PIN authentication (`X-Plinth-Pin` or `Authorization: Bearer`) and automatic mDNS discovery (`_plinth-alarm._tcp.`). See [PLINTH_CLIENT_GUIDELINES.md](PLINTH_CLIENT_GUIDELINES.md) for every endpoint and example.
</details>

---

## For Developers & Builders

<details>
<summary><strong>Expand technical details, project layout & build instructions</strong></summary>

### Stack & Targets
- **Language & UI:** Kotlin, classic Android XML Views, ViewBinding — strictly styled to **Android 7 Material Design 1** (no Jetpack Compose, no Material 3, no GMS)
- **SDK Targets:** `minSdk = 24`, `targetSdk = 25`, `compileSdk = 34` (current version `2.0.0`)
- **Tooling:** Gradle `8.9`, AGP `8.5.2`, Kotlin `1.9.25`, Java `17`
- **Dependencies:** Standard AndroidX libraries (`appcompat`, `core-ktx`, `preference-ktx`, `constraintlayout`, `recyclerview`, `viewpager2`) and `material:1.4.0` (used solely for the classic `FloatingActionButton`)
- **Companion API Spec:** [PLINTH_CLIENT_GUIDELINES.md](PLINTH_CLIENT_GUIDELINES.md)

### Project Layout
```text
Plinth/
├── app/
│   ├── build.gradle.kts                  # App config (API 24..34, versioning)
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/web/index.html     # Embedded Web Control Center
│       │   ├── java/com/plinth/clock/
│       │   │   ├── alarm/                # Alarm repository, scheduler, boot receiver, ringing service
│       │   │   ├── ambient/              # Schedule, light monitor, root backlight & proximity wake
│       │   │   ├── calendar/             # Non-GMS OAuth2 PKCE + Calendar/People/Tasks sync & cache
│       │   │   ├── config/               # .plconf JSON config export/import codec & manager
│       │   │   ├── media/                # Local playback store, time calculator & JSON codec
│       │   │   ├── prefs/                # Accent/font options & SharedPreferences helpers
│       │   │   ├── server/               # Embedded HTTP/1.1 server, codecs & NSD mDNS service
│       │   │   └── ui/                   # ClockActivity, Calendar/Media pages, Alarms & Settings
│       │   └── res/                      # Nougat XML layouts, fonts, vector drawables
│       └── test/java/com/plinth/clock/   # JVM unit tests
├── docs/screenshots/                     # README screenshot assets (add your images here)
├── PLINTH_CLIENT_GUIDELINES.md           # Companion client API & discovery specification
└── README.md
```

### Build, Test & Install (CLI)
Prerequisites: **JDK 17** and Android SDK Command-Line Tools with `platforms;android-34`, `build-tools;34.0.0`, and `platform-tools` (`adb`). Export `ANDROID_HOME` (or `ANDROID_SDK_ROOT`), or set `sdk.dir=...` in `local.properties`.

```bash
# Run JVM unit tests
./gradlew testDebugUnitTest --no-daemon

# Run Android Lint checks
./gradlew lintDebug --no-daemon

# Assemble debug APK
./gradlew assembleDebug --no-daemon

# Test, lint, build, and install over ADB
./gradlew testDebugUnitTest lintDebug assembleDebug --no-daemon && \
  adb install -r app/build/outputs/apk/debug/app-debug.apk
```

</details>
