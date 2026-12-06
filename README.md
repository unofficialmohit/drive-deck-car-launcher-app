# DriveDeck

A fast, landscape **car launcher** (home screen) for Android head units, built for cheap 1–1.5 GB units that lag on their stock software.

- Big speedometer driven by GPS
- Offline maps
- Local music player with USB / SD card support
- Bluetooth music from your phone
- Volume that rises as you drive faster
- Speed limit warning (red flash, "Speed limit reached", soft chime)
- Trip statistics: daily distance, driving time, average and top speed
- 10 themes, including Light, Day/Night and a time-of-day sky theme
- Favourite apps on Home

No Google Play Services and no account. Nothing is tracked or uploaded.

> **Most important:** the Bluetooth and speed-volume features depend on your head unit's firmware. Read [Will it work on my head unit?](#will-it-work-on-my-head-unit) before you report a bug.

---

## Contents

1. [Requirements](#requirements)
2. [Which APK do I download?](#which-apk-do-i-download)
3. [Install and first setup](#install-and-first-setup)
4. [Will it work on my head unit?](#will-it-work-on-my-head-unit)
5. [Features and how to use them](#features-and-how-to-use-them)
6. [Settings reference](#settings-reference)
7. [Making a slow head unit faster](#making-a-slow-head-unit-faster)
8. [Troubleshooting](#troubleshooting)
9. [Privacy and permissions](#privacy-and-permissions)
10. [Building from source](#building-from-source)

---

## Requirements

| | Minimum | Tested on |
|---|---|---|
| Android | 5.0 (API 21) | Android 8.1 head unit, Android 14 phone |
| RAM | 1 GB | 1 GB (Topway / Spreadtrum sp7731e) |
| Screen | Landscape, 1024×600 or larger | 1280×720 at 160 dpi |
| GPS | Built in or USB GPS | Built in |

DriveDeck is landscape only. It runs on a phone, but it is designed for a head unit.

## Which APK do I download?

Every release ships one APK per processor type. Pick the one that matches your unit:

| File | For |
|---|---|
| `DriveDeck-<version>-armeabi-v7a-release.apk` | **Most head units.** 32-bit ARM: Spreadtrum, Allwinner, Rockchip PX30/PX5 on Android 8–10, MediaTek MT8163 and similar |
| `DriveDeck-<version>-arm64-v8a-release.apk` | Newer 64-bit units (Android 10+, UIS7862/UIS8581, Snapdragon) and modern phones |
| `DriveDeck-<version>-x86-release.apk` / `x86_64` | Intel-based units and emulators (rare) |
| `DriveDeck-<version>-universal-release.apk` | **Not sure?** Runs everywhere and is slightly bigger |

To check your processor type, install any "CPU-Z"-style app, or run `adb shell getprop ro.product.cpu.abi`.

Updates install over the old version and keep your settings and maps, as long as you use APKs from this project's releases (all signed with the same key).

## Install and first setup

1. Copy the APK to a USB stick, or download it on the unit, and open it. Allow "Install unknown apps" if asked.
2. Open **DriveDeck** and grant:
   - **Location**: needed for the speedometer and map.
   - **Music / storage**: needed for the local music list.
   - **Notifications** (Android 13+).
3. **Make it your Home app.** Press the unit's Home button and choose **DriveDeck → Always**. If you aren't asked, go to Android **Settings → Apps → Default apps → Home app**.
4. *(For Bluetooth music on most units)* Allow **Notification access**. DriveDeck opens the screen for you; switch DriveDeck on. This is how it reads the song from your phone on standard Android units.
5. *(Optional)* Download an offline map: **Settings → Maps → Manage offline maps**.
6. *(Optional)* Turn on **Settings → Audio → Speed-based volume**. It is off by default.

---

## Will it work on my head unit?

The core features work on any Android 5+ device:

- speedometer
- map
- local music
- favourites
- clock

Bluetooth music and speed-based volume have to talk to the head unit's own Bluetooth and audio system. That system is different on every brand.

### Bluetooth music

**What "Bluetooth music" means here:** your phone plays music to the head unit over Bluetooth, and the sound comes out of the car speakers. That is done by the head unit's own Bluetooth app. DriveDeck adds the following on its Music screen and in the bottom bar:

- the **song title and artist**
- **play/pause, next and previous** buttons

Apps can't take over the Bluetooth audio itself, so pairing the phone and the actual sound are handled by your unit's Bluetooth app, as before.

| Head unit type | How to recognise it | Song name | Play/pause/next/prev |
|---|---|---|---|
| **Topway-based units** (many "MAXXLINK", TS7/TS10/TS18-style Spreadtrum units) | `com.tw.bt` and `com.tw.service` are installed | ✅ Tested | ✅ Tested |
| **Standard Android Bluetooth** (AOSP A2DP sink; many Rockchip/Allwinner units, Android Automotive) | Bluetooth music shows in the Android notification shade | ✅ Expected, via Notification access | ✅ Expected |
| **FYT** (`com.syu.*`), **Microntek / MTCD** (`com.microntek.*`), **Joying**, other vendor stacks | Vendor Bluetooth app, no media notification | ⚠️ Often missing | ⚠️ May work through media keys |
| **Phones / tablets** | Phones can't *receive* Bluetooth music | ❌ Not applicable | ❌ |

Rows marked "Expected" haven't been tested on real hardware, only on the Topway unit and in code. If your unit works, or doesn't, please open an issue with your unit's brand and the output of:

```
adb shell pm list packages | grep -i -E "bt|blue|tw\.|syu|microntek"
```

**Limits you should expect, even on supported units:**
- **No progress bar or elapsed time for Bluetooth.** Most head-unit Bluetooth stacks, including Topway's, don't send the song length or position, so DriveDeck hides the bar. That's better than showing a timer that keeps counting after you pause on the phone.
- **No album art for Bluetooth** on most units.
- **Song name after a restart:** DriveDeck remembers the last song for each phone, so the name appears immediately and updates when the next song starts.
- **Play/pause status:** DriveDeck works it out by checking whether the car is actually playing audio, because many units report a stale "paused" state.
- **Hold-to-seek** (see below) is **not possible for Bluetooth**. A tap still skips.
- To remove all Bluetooth controls (for example, if you never use it), turn off **Settings → Audio → Bluetooth music**.

### Speed-based volume

DriveDeck raises the volume one step each time you pass a speed threshold, and lowers it again when you slow down. It chooses the method automatically:

| Head unit type | What DriveDeck changes | Status |
|---|---|---|
| **Topway-based units** (`com.tw.service` installed) | The unit's **own volume**, the number shown in the unit's volume pop-up (0–40). Each boost step = **+3** on that scale, and the normal volume pop-up appears. | ✅ Tested |
| **Standard Android units** (Android's media volume really controls the speakers) | Android's media volume, one step per boost step, without a pop-up | ✅ Expected (standard Android) |
| **Units that lock Android's volume** but aren't Topway | A digital loudness boost (+2 dB per step) on DriveDeck's own player and, if the unit exposes it, the Bluetooth audio | ⚠️ Works, but quiet; can be hard to hear |

**How it behaves:**
- **When the volume rises:** with Medium sensitivity, one step every 20 km/h (20, 40, 60 …), up to the Maximum boost you set (default +3).
- **Speeding up:** steps go up at most once every 2 seconds.
- **Slowing down:** steps come down at most once every 4 seconds, so the volume doesn't jump at every traffic light.
- **GPS problems:** if GPS is lost (a tunnel), the current boost is held.
- **Undo:** DriveDeck only takes back the steps it added, so you end up at your own volume. If the app crashes or the car is switched off while boosted, the extra steps are removed on the next start.
- **The +1 / +2 / +3 badge** next to the Next button in the bottom bar shows the boost currently applied. It's hidden when the boost is 0.
- **Changing the volume yourself while boosted:** when you slow down, DriveDeck still removes the steps it added, so you end up that many steps below the level you set.

### USB stick and SD card music

DriveDeck lists music from the phone's media library, and also scans removable storage directly, because many head units mount USB/SD outside Android's library:

- `/storage/usbdisk*`, `/storage/extsd*`, `/storage/udisk`, `/storage/sdcard1`, `/mnt/extsd`, and other mounted removable volumes (up to 8 folders deep, 8,000 files)
- Formats: mp3, m4a, aac, flac, wav, ogg/oga, opus, amr, 3gp, mka. Clips under 64 KB are skipped.
- The list refreshes by itself when you plug a stick in or remove it. Songs show **"USB"** or **"SD card"** as the source.

---

## Features and how to use them

### Home
- **Big clock and date** in the centre.
- **Tiles:** Map, Music, Bluetooth (shows the phone name or the current song). Tile icons and the bottom-bar buttons follow the speed colour when **Speed colours** is on.
- **Favourite apps:** up to 6. Choose them in **Settings → Display → Favourite apps on Home**.
- **Speed panel** on the left, on every screen. It shows:
  - current speed
  - a colour that changes with speed
  - GPS status and accuracy
  - compass heading
  - **today's distance and driving time** (icon + value)
  - animated lane lines
- **Background pattern** (optional): faint icons and emoji outlines behind the screens, optionally drifting slowly. See **Settings → Display**.

### Speedometer
- **Tap the speed gauge** (the big number) to open a **full-screen speedometer** with a clock. Its sides show today's **Total distance**, **Driving time**, **Avg speed** and **Top speed**.
- **Driving time** starts when the car first moves, then counts like a clock (stops at lights included). After more than 5 minutes standing still (parked) it pauses until you move again.
- **Speed limit warning** (Settings → Display): above your limit a red light flashes behind the gauge and **"Speed limit reached"** appears. The speed colours are not changed. With **Beep** on, a soft two-note chime plays when you cross the limit and every 5 seconds while you stay over it. It clears 2 km/h below the limit.
- **"--"** means no GPS fix yet. A **dimmed** number means GPS was lost recently (for example in a tunnel) and the last speed is being held for up to 10 seconds.
- **It reads lower than my car's speedometer?** That's normal. Car speedometers are built to read 5–10% high, and GPS shows your true speed. Use **Settings → Display → Speedometer match** (see the [Settings reference](#settings-reference)).

### Map
- Offline maps (OpenStreetMap data via Mapsforge). Works without internet once a region is downloaded.
- **Locate** button: centres on your position and zooms in. Also: zoom buttons, and a **full-screen** button. Full screen keeps a small clock visible.
- Download and delete regions in **Settings → Maps → Manage offline maps**.

### Music
- **Local / Bluetooth** switch at the top. **Local** plays files on the unit, USB or SD card. **Bluetooth** shows what your phone is playing.
- **List button** (top left, Local mode only): opens the song list **on top of the speed panel**, so the player keeps its full width. Tap a song to play it. Tap anywhere outside the list, or the list button again, to close it.
- **Bluetooth mode** has no side panel. If something is wrong, one line appears under the controls: *No Bluetooth device connected*, or a tappable *Allow Bluetooth access* / *Allow notification access*.
- Shuffle, repeat, a seek bar, and it **resumes where you left off**.
- **Tap ⏮ / ⏭** to change song. On local music, **hold ⏭ / ⏮** to skip **forward / back 5 seconds**, then another 5 seconds about every half second while you keep holding. This works on the big buttons and the small ones in the bottom bar.
- **Bottom bar:** mini player (song, ⏮ ⏯ ⏭) on every screen.
- **Steering-wheel buttons:** DriveDeck responds to standard media keys. Whether your steering wheel sends them depends on the unit.

### Trips
Open **Settings → Trips**. Distance is measured from GPS (true speed, not the speedometer-matched value), only while moving and with a good fix.
- **Month:** pick a year, then a month, then a day. Only dates with driving are shown.
- **Year** and **All time** views.
- Each view shows distance, driving time, average speed (distance ÷ time spent moving) and top speed, plus a bar chart; tap a bar for its value.
- Data stays on the unit (`trips.tsv` in the app's storage) and is saved at least once a minute while driving.

### Time is always visible
- Status card on Home and the music screens
- Full-screen map
- Full-screen speedometer

---

## Settings reference

Settings opens on a set of **tiles**: Theme, Display, Audio, Maps, Trips and About. Tap a tile to open that section; tap the back row at the top (or the Settings tab in the dock) to return to the tiles.

**Theme**

| Setting | What it does |
|---|---|
| Theme | Default (black), Day/Night, Light, Time based, Ocean, Rose, Crimson, Forest, Sunflower, Violet |
| Pure black | True black surfaces for OLED screens. Shown for Default, Day/Night and Time based. |
| Day starts / Day ends | The daytime window for Day/Night (light by day, dark at night) and Time based (sky colours: peach dawn, yellow-orange afternoon, light blue evening, deep blue dusk, then night) |

With **Speed colours** on, the accent follows your speed in every theme; with it off, each theme uses its own accent.

**Display**

| Setting | What it does |
|---|---|
| Favourite apps on Home | Pick up to 6 apps for the Home screen |
| Speed colours | The accent colour follows your speed: Jade → Glacier → Ember → Signal (gauge, road, tiles, dock and buttons). Off uses the theme's accent and hides the colour bar and thresholds. |
| Jade to Glacier / Glacier to Ember / Ember to Signal | The speeds where the colour changes (defaults 30 / 60 / 90 km/h). Shown only when Speed colours is on. |
| **Speedometer match** | Adds 0–15% to the GPS speed so it matches your car's speedometer. **How to set it:** drive at a steady speed, for example 80 on the car's speedometer. Note what DriveDeck shows, say 74. Then 80 ÷ 74 = 1.08, so set **+8%**. Most cars need +5% to +8%. This also affects speed colours, speed-based volume and the speed limit warning (trip statistics always use true GPS speed). |
| Background pattern | Faint icons and emoji outlines behind the screens (on by default) |
| Pattern density | Light / Medium / Busy. Shown when Background pattern is on. |
| Animate pattern | The pattern drifts slowly. Shown when Background pattern is on. Uses some CPU (about 15 frames per second); turn it off on slow units. |
| Speed limit warning | Off by default. When on, also shows **Limit** (30–160 km/h, default 80) and **Beep** (soft chime). |
| Speed unit | km/h or mph |
| Clock | 12 h or 24 h |
| Road animation | Moving lane lines under the speed. Turn it off on very slow units. |

**Audio**

| Setting | What it does |
|---|---|
| Bluetooth music | Off hides every Bluetooth control and stops listening to phones |
| Speed-based volume | Turns the automatic volume boost on or off (off by default) |
| Sensitivity | Low = a step every 30 km/h, Medium = every 20 km/h, High = every 15 km/h |
| Maximum boost | 1–6 steps (default 3). On Topway units each step = +3 on the unit's volume scale, so +3 steps = up to +9. |

**Maps**: storage used, *Download on Wi-Fi only*, Manage offline maps.

**Trips**: opens the trip statistics screen (see [Trips](#trips)).

**About**: version and free memory.

---

## Making a slow head unit faster

Cheap 1 GB units often come with extra apps and leftover factory settings that use memory and storage. These steps made a real difference on our test unit (Topway, Android 8.1, 1 GB):

1. **Turn off factory debug logging (Spreadtrum units).** Ours was recording system, network and Bluetooth logs non-stop: three background processes and **623 MB** of logs, with the storage constantly busy.
   - Open the dialer and enter `*#*#83781#*#*`, or run `adb shell am start -n com.sprd.engineermode/.debuglog.ylogui.YlogActivity`.
   - On the **YLog** screen, tap the blue round button so it turns **grey** (logging stopped). The setting is saved and stays off after a reboot.
   - Delete the `ylog` folder on internal storage (the bin icon on the same screen, or any file manager).
2. **Disable the stock launcher once DriveDeck is Home.** On our unit (`com.dofun.variety`) it used about 90 MB and tracked GPS in parallel with DriveDeck.
3. **Disable apps you don't use.** For example: the Google app / Assistant (about 70 MB), the vendor app store, the factory test tools, and the firmware updater. Only disable the firmware updater if you don't want firmware updates.
4. **Animations to 0.5×:** Developer options → Window / Transition / Animator scale.
5. **Restart the unit** afterwards so the freed memory is actually available.

With adb (no root needed; every step can be undone with `pm enable <package>`):

```bash
adb shell pm disable-user --user 0 com.dofun.variety                       # stock launcher (name varies by brand)
adb shell pm disable-user --user 0 com.google.android.googlequicksearchbox  # Google app
adb shell settings put global window_animation_scale 0.5
adb shell settings put global transition_animation_scale 0.5
adb shell settings put global animator_duration_scale 0.5
```

> **Leave Google Play Services alone** unless you never use Google Maps, YouTube or the Play Store, because they stop working without it. **Never disable** your unit's own `com.tw.*` / `com.syu.*` / `com.microntek.*` apps: they run the radio, Bluetooth, the steering-wheel buttons and the reversing camera.

**Settings → About → Free memory** in DriveDeck shows how much RAM is free.

---

## Troubleshooting

| Problem | Fix |
|---|---|
| Speed shows "--" | Wait for a GPS fix outdoors (up to a minute after a cold start). Check that Location permission is granted and Location is on. |
| Speed is lower than the car's speedometer | Normal, see [Speedometer match](#settings-reference). |
| Bluetooth song name doesn't show | Allow Notification access for DriveDeck. On Topway units, make sure the phone is connected in the unit's Bluetooth app. Change the song once, and see the [compatibility table](#bluetooth-music). |
| Bluetooth has no sound after installing or updating DriveDeck | Open the unit's own Bluetooth app once, or press play on the phone. Some units briefly take audio focus away from Bluetooth after a launcher update. |
| I don't hear the speed volume | Turn on **Speed-based volume**, and check the **+1** badge appears in the bottom bar as you speed up. On "locked volume" units the boost is digital and subtle; see [Speed-based volume](#speed-based-volume). |
| Volume ended up lower than I set | You changed the volume while a boost was applied. DriveDeck removes the steps it added when you slow down; just set your volume again. |
| USB songs missing | Wait a few seconds after plugging in. Check the files are in a supported format and that storage permission is granted. |
| Home button opens the old launcher | Choose DriveDeck as the Home app again (see [Install](#install-and-first-setup)), or disable the stock launcher. |
| Holding ⏭ doesn't seek | Hold-to-seek works for local music only, not Bluetooth. |

---

## Privacy and permissions

DriveDeck has no analytics, no ads and no account. Location stays on the device. The internet is used **only** to download offline maps you choose.

| Permission | Why |
|---|---|
| Location (fine/coarse), foreground service (location) | Speedometer, heading, map position |
| Read media audio / external storage | Local, USB and SD music |
| Foreground service (media playback), wake lock | Keeps music and the speedometer running while you drive |
| Bluetooth, Bluetooth connect/admin | Phone name, song info and controls for Bluetooth music |
| Notification listener *(you grant it)* | Reads the "now playing" info of Bluetooth music on standard units |
| Modify audio settings | Speed-based volume |
| Internet, network state | Offline map downloads (Wi-Fi only option) |
| Post notifications | The required "DriveDeck is running" notification on Android 13+ |

---

## Building from source

Requirements: JDK 17 and the Android SDK.

```bash
./gradlew assembleDebug        # debug APKs → app/build/outputs/apk/debug/
./gradlew test                 # unit tests
./gradlew assembleRelease      # signed per-ABI + universal APKs (needs keystore.properties)
```

- **Release signing:** copy `keystore.properties.example` to `keystore.properties` and fill it in. Without it, release builds are unsigned.
- **APK names:** each APK gets its own version code: `version × 10 + ABI` (1 = armeabi-v7a, 2 = arm64-v8a, 3 = x86, 4 = x86_64).
- **Debug builds** install alongside the release as `com.drivedeck.launcher.debug`. To test speed-based volume without driving:

```bash
adb shell am broadcast -a com.drivedeck.debug.SPEED -p com.drivedeck.launcher.debug --ez enable true --ef kmh 60
adb logcat -s DriveDeckVol
```

**Tech:** Kotlin, classic Android Views (no Compose, for low memory use), Mapsforge, one foreground service, and no native libraries.

## License

GPL-3.0 — see [LICENSE](LICENSE). The Barlow Semi Condensed font is under the SIL Open Font License ([licenses/](licenses/)). Map data © OpenStreetMap contributors.
