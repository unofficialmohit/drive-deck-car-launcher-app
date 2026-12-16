# Cast Screen plugin: notices

The Cast Screen plugin as a whole is licensed under the **GNU General Public License v3.0**
(see `LICENSE`), because its AirPlay receiver links the GPL-3.0 UxPlay engine.

## AirPlay engine (GPL-3.0)

- **UxPlay** (https://github.com/FDH2/UxPlay), pinned to `df67c212a433cf6dda3676dd40c097900d24e645`,
  including playfair, libplist and static FFmpeg ALAC/AAC decoding. GPL-3.0.
- **android-airplay-server** v0.0.36 by jqssun (https://github.com/jqssun/android-airplay-server):
  the JNI bridge and mirror renderer (`io.github.jqssun.airplay.*`) and the prebuilt
  `libairplay_native.so`. GPL-3.0.
- Packaged dynamic libraries: `libcrypto.so` (OpenSSL / BoringSSL-compatible build),
  `liboboe.so` (Google Oboe, Apache-2.0), `libc++_shared.so` (LLVM libc++, Apache-2.0 with
  LLVM exception). Each keeps its own licence.
- The prebuilt native libraries come from MiracastReceiver's `app/src/uxplay` (with its
  integration patches 0001–0009, 0011–0012). Their corresponding source: android-airplay-server
  v0.0.36 plus those patches and the files in MiracastReceiver's `uxplay/native-source`.

## Adapted from MIT-licensed projects

- **MiracastReceiver** — Copyright (c) 2026 weekdayjast, MIT License. The AirPlay glue
  (`UxPlayReceiver`, mDNS supplement, frame gate), the DLNA renderer and the Miracast sink
  pipeline in this plugin are adapted from it.
- **castku** — Copyright (c) 2026 yoelkh, MIT License. The Miracast (Wi-Fi Display) session
  handling and the shell helper in this plugin are adapted from it.

- **Shizuku-API** (dev.rikka.shizuku:api / provider) — Copyright (c) RikkaApps, MIT License.
  Used for the "Allow with Shizuku" Miracast setup option.
- **Conscrypt** (org.conscrypt:conscrypt-android) — Copyright The Android Open Source
  Project, Apache License 2.0 (https://www.apache.org/licenses/LICENSE-2.0). Used for
  Wireless debugging pairing on Android 11.
- **Media3 ExoPlayer** (androidx.media3) — Copyright The Android Open Source Project,
  Apache License 2.0. The built-in player for video links.

MIT License text (applies to the MIT-licensed code above):

> Permission is hereby granted, free of charge, to any person obtaining a copy of this
> software and associated documentation files (the "Software"), to deal in the Software
> without restriction, including without limitation the rights to use, copy, modify, merge,
> publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons
> to whom the Software is furnished to do so, subject to the following conditions:
>
> The above copyright notice and this permission notice shall be included in all copies or
> substantial portions of the Software.
>
> THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED,
> INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR
> PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE
> FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR
> OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER
> DEALINGS IN THE SOFTWARE.

"AirPlay" is a trademark of Apple Inc. and "Miracast" a trademark of the Wi-Fi Alliance;
this plugin is not affiliated with or endorsed by either, and uses generic icons.
