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

## Download

Tap a link to download the APK, then open it to install. Most car head units need the **32-bit** one. See [Which APK do I download?](#which-apk-do-i-download) if you're not sure.

<!-- DOWNLOADS:START (made by .github/scripts/update_downloads.py: don't edit by hand) -->

### DriveDeck (the launcher)

| Version | Most head units (32-bit) | Newer units and phones (64-bit) | Not sure? (works on all) |
|:---:|:---:|:---:|:---:|
| 1.2.0 | [**⬇&nbsp;Download**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/drivedeck-v1.2.0/DriveDeck-1.2.0-armeabi-v7a-release.apk) (767&nbsp;KB) | [**⬇&nbsp;Download**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/drivedeck-v1.2.0/DriveDeck-1.2.0-arm64-v8a-release.apk) (767&nbsp;KB) | [**⬇&nbsp;Download**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/drivedeck-v1.2.0/DriveDeck-1.2.0-universal-release.apk) (767&nbsp;KB) |

Intel-based units (rare): [x86](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/drivedeck-v1.2.0/DriveDeck-1.2.0-x86-release.apk) · [x86_64](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/drivedeck-v1.2.0/DriveDeck-1.2.0-x86_64-release.apk)

### Plugins (optional)

Install DriveDeck first, then any plugin you like: it appears in DriveDeck's **Plugins** tab.

| Plugin | What it does | Version | Download |
|---|---|:---:|---|
| **Background** | Faint drifting icons behind DriveDeck: music, nature, sky and more | 1.0.0 | [**⬇&nbsp;All units**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/plugin-pattern-v1.0.0/DriveDeck-Plugin-Background-1.0.0-release.apk) (78&nbsp;KB) |
| **Cast Screen** | Show your phone on this screen: AirPlay for iPhone, Cast Screen (Miracast) for Android and Windows, and DLNA video links | 1.0.0 | [**⬇&nbsp;32-bit**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/plugin-castscreen-v1.0.0/DriveDeck-Plugin-CastScreen-1.0.0-armeabi-v7a-release.apk) (4.1&nbsp;MB)<br>[**⬇&nbsp;64-bit**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/plugin-castscreen-v1.0.0/DriveDeck-Plugin-CastScreen-1.0.0-arm64-v8a-release.apk) (5.3&nbsp;MB) |
| **Compass** | Heading and direction | 1.0.0 | [**⬇&nbsp;All units**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/plugin-compass-v1.0.0/DriveDeck-Plugin-Compass-1.0.0-release.apk) (15&nbsp;KB) |
| **Device Control** | Share this unit's screen to your phone, or your phone's screen to this unit, over Wi-Fi | 1.0.0 | [**⬇&nbsp;All units**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/plugin-devicecontrol-v1.0.0/DriveDeck-Plugin-DeviceControl-1.0.0-release.apk) (38&nbsp;KB) |
| **Lyrics** | Synced lyrics for your songs, offline or from the web | 1.0.0 | [**⬇&nbsp;All units**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/plugin-lyrics-v1.0.0/DriveDeck-Plugin-Lyrics-1.0.0-release.apk) (53&nbsp;KB) |
| **Online songs** | Search and play Hindi, Punjabi and English songs online (JioSaavn, YouTube Music, Audius). Downloads, lyrics and a play queue. | 1.0.0 | [**⬇&nbsp;All units**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/plugin-online-v1.0.0/DriveDeck-Plugin-Online-1.0.0-release.apk) (72&nbsp;KB) |
| **Stopwatch** | Lap timer for your drive | 1.0.0 | [**⬇&nbsp;All units**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/plugin-stopwatch-v1.0.0/DriveDeck-Plugin-Stopwatch-1.0.0-release.apk) (16&nbsp;KB) |
| **Video player** | Videos and video songs from the unit, USB and SD card, full screen with VLC: subtitles, audio tracks, speed and volume boost. | 1.1.0 | [**⬇&nbsp;32-bit**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/plugin-video-v1.1.0/DriveDeck-Plugin-Video-1.1.0-armeabi-v7a-release.apk) (20.7&nbsp;MB)<br>[**⬇&nbsp;64-bit**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/plugin-video-v1.1.0/DriveDeck-Plugin-Video-1.1.0-arm64-v8a-release.apk) (24.4&nbsp;MB) |
| **Visualizer** | Music that moves: 15 styles | 1.0.0 | [**⬇&nbsp;All units**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/plugin-visualizer-v1.0.0/DriveDeck-Plugin-Visualizer-1.0.0-release.apk) (34&nbsp;KB) |
| **YouTube** | Search YouTube and play videos with related videos queued. Downloads go to Movies/YouTube. | 1.1.0 | [**⬇&nbsp;All units**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/plugin-youtube-v1.1.0/DriveDeck-Plugin-YouTube-1.1.0-release.apk) (1.9&nbsp;MB) |

### For your phone

| App | What it does | Version | Download |
|---|---|:---:|:---:|
| **DriveDeck Device Control** | Install it on your phone to use the Device Control plugin | 1.0.0 | [**⬇&nbsp;Download**](https://github.com/unofficialmohit/drive-deck-car-launcher-app/releases/download/device-control-v1.0.0/DriveDeck-DeviceControl-1.0.0-release.apk) (41&nbsp;KB) |

<!-- DOWNLOADS:END -->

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

The [Download](#download) tables link to the newest version of everything. Older versions are on the releases page: DriveDeck and each plugin have their own GitHub release, tagged with their own version: `drivedeck-v1.0.1`, `plugin-compass-v1.0.0`, `plugin-stopwatch-v1.0.0`, and so on. Most plugin APKs (`DriveDeck-Plugin-<Name>-<version>-release.apk`) work on every processor type; Video player and Cast Screen come in a 32-bit and a 64-bit version, like DriveDeck.

Every DriveDeck release ships one APK per processor type. Pick the one that matches your unit:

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
- **Opening the Bluetooth tab** (from Home or the Music screen) plays whatever the phone is playing right now, a song, Instagram or a video, without tapping play. DriveDeck never starts a song on a paused phone. The one exception is music DriveDeck itself paused when you switched to local music.
- **Disconnecting the phone** clears the song and shows "not connected" straight away; the Bluetooth stack's leftover media session doesn't count as a connection.
- **Hold-to-seek** (see below) is **not possible for Bluetooth**. A tap still skips.
- To remove all Bluetooth controls (for example, if you never use it), turn off **Settings → Audio → Bluetooth music**.

### Speed-based volume

DriveDeck raises the volume one step each time you pass a speed threshold, and lowers it again when you slow down. It chooses the method automatically:

| Head unit type | What DriveDeck changes | Status |
|---|---|---|
| **Topway-based units** (`com.tw.service` installed) | The unit's **own volume**, the number shown in the unit's volume pop-up (0–40). Each boost step = **+3** on that scale, raised **one at a time** (not +3 at once). | ✅ Tested |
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
- **Background pattern** (optional): faint icons behind the screens, optionally drifting. Comes from the **Background** plugin (see Plugins).

### Speedometer
- **Tap the speed gauge** (the big number) to open a **full-screen speedometer** with a clock. Its sides show today's **Total distance**, **Driving time**, **Avg speed** and **Top speed**.
- **Driving time** starts when the car first moves, then counts like a clock (stops at lights included). After more than 5 minutes standing still (parked) it pauses until you move again.
- **Speed limit warning** (Settings → Display): above your limit a red light flashes behind the gauge and **"Speed limit reached"** appears. The speed colours are not changed. With **Beep** on, a soft two-note chime plays when you cross the limit and every 5 seconds while you stay over it. If the volume is turned right down, it's raised just for the chime (to 15 of 40 on Topway units, 40% elsewhere) and set back afterwards, so the warning is always audible. It clears 2 km/h below the limit.
- **"--"** means no GPS fix yet. A **dimmed** number means GPS was lost recently (for example in a tunnel) and the last speed is being held for up to 10 seconds.
- **It reads lower than my car's speedometer?** That's normal. Car speedometers are built to read 5–10% high, and GPS shows your true speed. Use **Settings → Display → Speedometer match** (see the [Settings reference](#settings-reference)).

### Map
- Offline maps (OpenStreetMap data via Mapsforge). Works without internet once a region is downloaded.
- **Locate** button: centres on your position and zooms in. Also: zoom buttons, and a **full-screen** button. Full screen keeps a small clock visible.
- Download and delete regions in **Settings → Maps → Manage offline maps**.

### Music
- **Online / Local / Bluetooth** switch at the top. **Online** (first, only when the Online songs plugin is installed) plays online songs. **Local** plays files on the unit, USB or SD card. **Bluetooth** shows what your phone is playing.
- **List button** (top left): on Local it opens the song list **on top of the speed panel**, so the player keeps its full width; on Online it opens the online queue. Tap a song to play it. Tap anywhere outside the list, or the list button again, to close it.
- **Online tab:** plays the Online songs queue right here, with the same controls. The first time (no online song yet) it shows only a **Play a song or playlist** button, which opens the plugin; the player controls and the list, lyrics and visualizer buttons appear once an online song is chosen. Once something is playing, the **find** button (top right) opens the plugin to pick something else. Switching to **Local** pauses the online queue where it was and goes back to your last local song; tapping **Online** again continues the online queue (it keeps playing if music was playing).
- **Bluetooth mode** has no side panel. If something is wrong, one line appears under the controls: *No Bluetooth device connected*, or a tappable *Allow Bluetooth access* / *Allow notification access*.
- Shuffle, repeat, a seek bar, and it **resumes where you left off**.
- **Tap ⏮ / ⏭** to change song. On local music, **hold ⏭ / ⏮** to skip **forward / back 5 seconds**, then another 5 seconds about every half second while you keep holding. This works on the big buttons and the small ones in the bottom bar.
- **Bottom bar:** mini player (song, ⏮ ⏯ ⏭) on every screen. Tap the song name to open the Music screen on what's playing: the Bluetooth tab for phone audio, the local tab for your own music.
- **Steering-wheel buttons:** DriveDeck responds to standard media keys. Whether your steering wheel sends them depends on the unit.

### Trips
Open **Settings → Trips**. Distance is measured from GPS (true speed, not the speedometer-matched value), only while moving and with a good fix.
- **Month:** pick a year, then a month, then a day. Only dates with driving are shown.
- **Year** and **All time** views.
- Each view shows distance, driving time, average speed (distance ÷ time spent moving) and top speed, plus a bar chart; tap a bar for its value.
- Data stays on the unit (`trips.tsv` in the app's storage) and is saved at least once a minute while driving.

### Plugins
Plugins are separate, small APKs that open **inside** DriveDeck (the speedometer and dock stay on screen).
- Install a plugin APK and the dock's **Map** tab becomes **Plugins** (the Map is still on the Home tile). Remove the last plugin and the Map tab comes back.
- The Plugins tab lists every installed plugin as a tile with a one-colour icon (in DriveDeck's style, following the accent colour like the Home tiles), its name and description. Tap one to open it; the back row or Back returns to the list.
- Included plugins: **Compass** (a compass card that turns with your GPS heading, with heading in degrees, direction and speed), **Stopwatch** (lap timer), **Visualizer**, **Lyrics**, **Background**, **Online songs**, **Video player** and **YouTube**.
- **Visualizer:** 15 styles (Cave and Deep Space, two endless fly-through scenes, plus Bars, Mirror, Wave, Radial, LED, Mountain, Dots, Blob, Ribbons, Waterfall, Halo, Trace, Kaleido) that react to whatever the unit plays: Bluetooth music, DriveDeck's own player, other apps. In **Plugins → Visualizer**, pick a style to preview it live, change its colour (Accent, Theme, Rainbow, Sunset, Ocean, Neon), sensitivity, smoothness, density and thickness, and tap **Set as music player default**. With the plugin installed, the music player gets a visualizer button (top right, left of the lyrics button when the Lyrics plugin is installed); it replaces the player with your default style until you tap it (or press Back). It also opens by itself when the music screen hasn't been touched for a while during playback: tap the **gear** in the plugin for **Auto start** (on/off) and **Start after** (10 s to 5 min, default 10 s). The first time, Android asks to allow DriveDeck to "record audio": that is how Android labels access to the audio being played; the microphone is never used.
- **Lyrics:** a lyrics button on the local music player (Bluetooth has none). Tapping it shows the song's own lyrics first: a download you saved earlier, lyrics embedded in the file (ID3 SYLT/USLT, FLAC, M4A) or a `song.lrc` next to it. Synced lyrics follow the song with the current line (or word) highlighted; tap a line to jump there. In **Plugins → Lyrics**: **Enable lyrics** shows or hides the button, **Check online for lyrics** (off by default) lets it search public lyrics sites when a song has none, and you pick the providers (LRCLIB, NetEase, Kugou, lyrics.ovh, Lyrica; at least one stays on). Online results come in tabs: **All** (merged, best match first) and one tab per enabled provider, each with title, artist, album, length and Synced/Plain. You can edit the title and artist and search again. The lyrics you pick are saved on the unit and play offline from then on. **Search online** (top right) finds a replacement at any time, **Delete** removes a downloaded one, and **Delete all** in the plugin clears every download.
- **Online songs:** search and play Hindi, Punjabi and English (and other) songs from the internet through DriveDeck's own player, so they show in now playing, the mini player and the notification, steering-wheel keys work and the visualizer reacts. Open it from **Plugins → Online songs**. Type a song, artist or album and choose **Songs**, **Albums** or **Artists**. Results come in tabs: **All** (a section per provider) and one per provider. Providers: **JioSaavn** (up to 320 kbps, lyrics, downloads; song radio), **YouTube Music** (biggest catalogue; YouTube asks some networks to sign in, so playback may fail there) and **Audius** (independent artists; downloads when the artist allows). The start page shows trending songs in the languages you pick.
  - Tap a song to play it: the songs after it in the list are queued, and when the queue runs out similar songs are added (**Keep playing similar songs**). **+** adds a song to the end of the queue; a long press plays it next. The **queue** button lists the queue: tap to jump, ✕ to remove, **Clear up next**.
  - The **download** button (JioSaavn and downloadable Audius songs) saves the song, its cover and its lyrics to the shared **Music/DriveDeck Online** folder, so they also play from DriveDeck's Local library and any other music app, without the plugin. Downloads play without internet and are listed under the **downloads** button (delete one, or all in settings). Songs downloaded by earlier versions (inside DriveDeck's own folder) are moved there automatically. The first download asks for storage access on Android 6 to 10.
  - With the Lyrics plugin installed, the lyrics button (in the plugin's player bar and on the music screen) shows the provider's lyrics (JioSaavn), then the Lyrics plugin's own online search.
  - **Settings** (gear): providers on/off (at least one stays on), **Streaming quality** (48 to 320 kbps), **Download quality**, **Keep playing similar songs**, start-page languages, and delete all downloads.
  - It uses the providers' public web APIs, as open-source players such as BlackHole, ViMusic and InnerTune do. They can change without notice; if one stops working, turn it off.
- **Video player:** plays the videos on the unit, a USB stick and an SD card with VLC's codecs (almost any file: MKV, MP4, AVI, MOV, WebM, TS, FLV, WMV…). The start page is a grid of videos with a thumbnail, length and how far you got; search, sort (**Name**, **Newest**, **Folder**, **Largest**), filter by **Internal**, **USB** and **SD**, and **refresh** after plugging in a stick. Tap a video to play it **full screen** (over the dock and speedometer; Back or the back arrow returns to the list).
  - Controls (tap the video to show or hide them): play/pause, previous/next video, −10 s/+10 s, a seek bar, **lock** (ignores touches until you unlock), **subtitles** (pick a track, load a `.srt`/`.ass`/`.ssa`/`.vtt`/`.sub` from the video's folder, move them earlier or later in 0.5 s steps), **audio track**, **speed** (0.5× to 2×), **size** (Best fit, Fit screen, Fill, 16:9, 4:3, Original) and **volume** (0 to 100 %, up to 200 % with Volume boost; mute), plus repeat (off, one, all). Gestures: double-tap left/right to skip 10 s, drag sideways to seek, drag up/down on the right half for volume.
  - It remembers where you stopped and resumes there, and moves on to the next video in the list (both can be turned off).
  - While a video plays, DriveDeck's own music pauses and the phone's Bluetooth audio is silenced on the unit (the phone isn't told to pause); it comes back when you close the video. For safety the picture is covered above a speed you choose (**Hide the picture above**: Never, 5, 10 (default) or 20 km/h); the sound keeps playing.
  - **Settings** (gear) control VLC: **Hardware decoding** (Automatic, Decoding only, Off), **Audio output** (AudioTrack or OpenSL ES), **Video view** (SurfaceView or TextureView), **Deblocking filter** (Best quality, Balanced, Fast for slow units), drop late frames, keep the voice's pitch at other speeds, **Read-ahead buffer** (300 ms to 5 s), subtitle **size**, **colour**, **encoding**, bold, dark background and loading matching subtitles automatically, the starting **picture size**, **Volume boost**, resume, play the next video, hide clips under a minute, and which storages to list. Changes apply to the next video you open.
  - The plugin carries VLC, so it is large (about 20 MB); DriveDeck itself stays small. It is built for 32-bit (`armeabi-v7a`) and 64-bit (`arm64-v8a`) units: install the one that matches your DriveDeck APK.
  - It also lends its VLC player to the YouTube plugin, and lists videos the YouTube plugin downloaded (**Movies/YouTube**).
- **YouTube:** search YouTube and play videos full screen. Open it from **Plugins → YouTube**.
  - The start page shows **Suggested for you**: a grid of videos related to the ones you watched lately, mixed with results for your recent searches (popular music until you have a history). It updates every 30 minutes or after you watch or search something (**Refresh** updates it now), and is kept on the unit, so it still shows offline. Your recent searches sit above it, your downloads below.
  - Type in the search bar: suggestions and your recent searches appear as you type. Results are a grid with thumbnail, length, channel, views and date; scroll down for more.
  - Tap a video to play it. Related videos are queued after it automatically, and the next one starts when a video ends. **⋮** or a long press: **Play**, **Play next**, **Add to queue**, **Download**, or **Download as** a chosen quality (or audio only). The **queue** button lists the queue: tap to jump, ✕ to remove, **Clear up next**. When you close the player, a bar at the bottom resumes where you were.
  - The **download** button on every video saves it to the shared **Movies/YouTube** folder (audio only: **Music/YouTube**). Saved videos play offline, in the Video player plugin, the Music library and any other app; they're listed under the **downloads** button (play, delete) and on the start page. Downloads join YouTube's separate picture and sound into one MP4 (H.264 + AAC) on the unit.
  - **Player:** the built-in player is ExoPlayer (play/pause, previous/next, −10 s/+10 s, seek bar, **quality** switch while playing, **captions**). When the **Video player** plugin is installed, videos play in its VLC player instead (**Automatic**), with all its controls; you can force either in settings. The picture is covered while driving above the speed you choose; the sound keeps playing.
  - **Settings** (gear): **Source**: **NewPipe** (default; reads YouTube directly like the NewPipe app, no account), **YouTube Data API** (official search with your own API key; videos still play through NewPipe), **Piped** or **Invidious** (a server of your choice does the YouTube work; pick from the list or type an address), with **Fall back to NewPipe**. **Player**, **Playback quality** (360p to Best, default 720p), **Download quality** (Audio only, 360p to Best), **Prefer H.264** (smooth on head units), **Queue related videos**, **Autoplay**, **Captions**, **While driving** and **Save history** (searches and watched videos, used for recent searches and suggestions; **Clear history** wipes both).
  - **Update sources** (in settings) gets the newest NewPipe engine and refreshes the Piped / Invidious server lists. When YouTube changes something and NewPipe releases a fix, a GitHub Action in this project builds an engine pack (`yt-engine-<version>` release); the button downloads it, checks it, tests a search and switches to it, with no APK rebuild or reinstall. **Use built-in engine** goes back to the one inside the plugin.
  - Without internet, the player says so and continues where it stopped once the connection is back; downloads pause and resume the same way.
  - YouTube can change without notice; NewPipe-based apps (NewPipe, LibreTube, Tubular) work the same way.
- **Background:** faint icons behind every DriveDeck screen (without it the background is the plain theme colour). In **Plugins → Background**: **Show pattern**, icon sets (**Driving**, **Music**, **Nature**, **Sky & weather**, **Fun**; 84 outline icons, at least one set), **Shuffle layout**, **Density** (Light / Medium / Busy), **Icon size** (Small / Medium / Large), **Random icon sizes**, **Visibility** (Faint / Normal / Strong), **Animate pattern** (slow drift, about 15 frames a second; turn it off on slow units) and **Animate with speed**. Changes show at once.
- A plugin only shows up if it's signed with the **same key as DriveDeck**. Download DriveDeck and plugins from this project's releases (or build them yourself with the same `keystore.properties`).
- Plugins run inside DriveDeck with DriveDeck's permissions, so only install plugins from this project.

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
| Plugin order | Order of the tiles in the Plugins tab: tap the row to open the list, move each installed plugin up or down with the arrows, tap **Done** to close it (shown when two or more plugins are installed) |
| Speed colours | The accent colour follows your speed: Jade → Glacier → Ember → Signal (gauge, road, tiles, dock and buttons). Off uses the theme's accent and hides the colour bar and thresholds. |
| Jade to Glacier / Glacier to Ember / Ember to Signal | The speeds where the colour changes (defaults 30 / 60 / 90 km/h). Shown only when Speed colours is on. |
| **Speedometer match** | Adds 0–15% to the GPS speed so it matches your car's speedometer. **How to set it:** drive at a steady speed, for example 80 on the car's speedometer. Note what DriveDeck shows, say 74. Then 80 ÷ 74 = 1.08, so set **+8%**. Most cars need +5% to +8%. This also affects speed colours, speed-based volume and the speed limit warning (trip statistics always use true GPS speed). |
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

**About**: version, free memory, **Plugins** and **Check for updates**. **Plugins** lists every plugin published on this project's GitHub releases, installed or not. Each row has one button: **Download** (not on the unit yet), **Install** (downloaded, not installed yet), **Update** (a newer version is out; downloads it and opens the installer) or **Installed** (greyed out; you have the latest). Plugins with native code, like the Video player, come in the version for your unit's processor. Tapping a plugin's name does nothing. **Check for updates**: Tap it to look for newer DriveDeck and plugin APKs on this project's GitHub releases. Each one is listed with its version and size, including plugins you don't have yet. Tap **Download**; when it finishes the button becomes **Install**, which opens Android's installer. The first time, Android asks you to allow DriveDeck to install apps. Downloaded APKs are deleted from the cache once that version is installed. Updates only install over your current apps if they're signed with the same key; set the KEYSTORE_BASE64 secrets so CI signs releases with your key (see [Writing a plugin](#writing-a-plugin)).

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

DriveDeck has no analytics, no ads and no account. Location stays on the device. The internet is used **only** for downloads you choose: offline maps, updates and plugins when you tap Check for updates or Plugins, lyrics searches when you turn on online lyrics in the Lyrics plugin (only the song title and artist are sent), the Online songs plugin, which sends your searches to the providers you turn on and streams from them, and the YouTube plugin, which sends your searches to YouTube (or the Piped / Invidious server you choose) and checks this project's GitHub releases when you tap **Update sources**.

| Permission | Why |
|---|---|
| Location (fine/coarse), foreground service (location) | Speedometer, heading, map position |
| Read media audio / external storage | Local, USB and SD music |
| Read media video *(asked when you open the Video player plugin)* | Lists the videos on the unit, USB and SD card |
| Write external storage *(Android 6 to 10; asked at the first plugin download)* | Saves Online songs and YouTube downloads to the shared Music and Movies folders, so other apps can play them |
| Foreground service (media playback), wake lock | Keeps music and the speedometer running while you drive |
| Bluetooth, Bluetooth connect/admin | Phone name, song info and controls for Bluetooth music |
| Notification listener *(you grant it)* | Reads the "now playing" info of Bluetooth music on standard units |
| Modify audio settings | Speed-based volume |
| Record audio *(asked only when you open a visualizer plugin)* | Android's required permission for reading the audio being played; the microphone is never used and nothing is recorded or saved |
| Internet, network state | Offline map downloads (Wi-Fi only option); checking GitHub for updates when you ask; online lyrics search (Lyrics plugin, off by default); searching and streaming in the Online songs and YouTube plugins |
| Install apps *(you allow it the first time you install an update)* | Installs the DriveDeck and plugin updates you download from Settings → About |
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

### Writing a plugin

Plugins live in `plugin-<name>/` modules (see `plugin-compass` for a small example) and use the contract in `plugin-api/`:

1. Create an application module with `compileOnly(project(":plugin-api"))` and the same signing setup as `plugin-compass/build.gradle.kts`.
2. Implement `DriveDeckPlugin`: `createView(context, host)` returns your screen; `host` (`PluginHost`) gives speed, heading, units and DriveDeck's live colours, with a listener for updates. Use only Android framework views; build everything with the `context` you're given.
3. In the manifest, declare an exported service with the action `com.drivedeck.launcher.PLUGIN` and meta-data `com.drivedeck.plugin.ENTRY` (your plugin class), `com.drivedeck.plugin.API` (`1`) and `com.drivedeck.plugin.DESCRIPTION`. The app's label is shown on the tile. Optional: meta-data `com.drivedeck.plugin.ICON` (`android:resource="@drawable/..."`) with a white line icon on transparent, 24 dp, which DriveDeck tints like its own icons; without it the tile shows a puzzle piece.
4. Optional (API 2): add meta-data `com.drivedeck.plugin.MUSIC_VIEW` with a second `DriveDeckPlugin` class to get a button in DriveDeck's music player that shows that view over the player (see `plugin-visualizer`). API 4 adds `com.drivedeck.plugin.BACKGROUND`: a transparent view drawn behind every screen (see `plugin-pattern`). API 3 adds `com.drivedeck.plugin.LYRICS`: a full-screen view opened by the lyrics button on the local player, with `PluginHost.currentTrack()`, `positionMs()`, `seekTo()` and `closeScreen()` (see `plugin-lyrics`). API 5 lets a plugin play songs in DriveDeck's player: `PluginHost.playOnline(queue, start, source)` with `OnlineTrack`s and an `OnlineSource` (resolves links, adds more songs when the queue ends, supplies lyrics), plus queue, transport and `PlaybackListener` calls; meta-data `com.drivedeck.plugin.MEDIA` = `true` gives DriveDeck's music screen its Online tab (see `plugin-online`). API 6 adds `PluginHost.showFullScreen(view, onBack)` / `closeFullScreen()` to cover the whole screen, dock included, and `setPluginAudio(active)` to pause DriveDeck's music and silence Bluetooth audio while the plugin plays its own sound (see `plugin-video`, which bundles libVLC; a plugin's native libraries load from its own APK). API 7 lets plugins share a video player: a plugin names a `VideoProvider` in meta-data `com.drivedeck.plugin.VIDEO_PLAYER`, and others call `PluginHost.hasVideoPlayer()` / `videoPlayer(events)` to get a `VideoController` (play a `VideoItem` with separate audio, User-Agent, start position and subtitles; `VideoEvents` for end, next, previous and close), shown with `showFullScreen(controller.view) { controller.back() }` (see `plugin-video` and `plugin-youtube`). API 7 also adds `scanMediaFile(path)`, which adds a file a plugin saved to shared storage to Android's media library, and meta-data `com.drivedeck.plugin.ICON`. Settings saved with `context.getSharedPreferences(...)` are stored by DriveDeck.
5. Keep your plugin class in `proguard-rules.pro`, add the module to `settings.gradle.kts`, and give it a `printVersionName` task.

The YouTube plugin's NewPipe engine lives in `yt-engine/` behind a fixed `Engine` interface (JSON in and out). The plugin bundles it, and `./gradlew :yt-engine:enginePack -PnewpipeVersion=<tag>` builds it as a stand-alone dex pack (`yt-engine/build/enginepack/`). The **YouTube engine pack** workflow (`.github/workflows/yt-engine.yml`) runs daily, and builds and publishes a pack for each new NewPipeExtractor release; run it by hand to build a specific version. If NewPipeExtractor changes its API, that workflow fails: adapt `NewPipeEngine.java` and never change `Engine`.

CI builds every `plugin-*` module automatically and publishes it to its own `plugin-<name>-v<version>` release. Bump `pluginVersionName` to cut a new release. For plugins to load from CI builds, add the repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` so everything is signed with your release key.

**Tech:** Kotlin, classic Android Views (no Compose, for low memory use), Mapsforge, one foreground service, and no native libraries (only the Video player plugin bundles libVLC).

## License

GPL-3.0 — see [LICENSE](LICENSE). The Barlow Semi Condensed font is under the SIL Open Font License ([licenses/](licenses/)). Map data © OpenStreetMap contributors.
