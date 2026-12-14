<div align="center">

# Rewind · 拾光机

**Give your past time back to your future self**

**English** · [简体中文](README.md)

![Release](https://img.shields.io/badge/release-1.1.0-2ea043?style=flat-square&logo=github&logoColor=white)
![Platform](https://img.shields.io/badge/Android-8.0%2B%20%28API%2026%29-3ddc84?style=flat-square&logo=android&logoColor=white)
![ABI](https://img.shields.io/badge/ABI-arm64--v8a-555?style=flat-square&logo=android&logoColor=white)
![Offline by default](https://img.shields.io/badge/offline%20by%20default-e8a33d?style=flat-square&logo=shield&logoColor=white)
![License](https://img.shields.io/badge/license-AGPL--3.0-1f6feb?style=flat-square&logo=gnu&logoColor=white)

<img src="docs/screenshots/timeline.png" alt="Timeline" height="360">
&nbsp;&nbsp;
<img src="docs/screenshots/notifications.png" alt="Notifications" height="360">
&nbsp;&nbsp;
<img src="docs/screenshots/snippets.png" alt="Snippets" height="360">

</div>

---

## What is this

Rewind is a time machine that fits in your pocket. Using the Android Accessibility Service, it quietly keeps what you type, what you copy, and the notifications you receive — all stored on this device. Later you can pull any of it back by time, by app, or by keyword: copy it again, reuse it, or turn it into a quotable snippet.

Offline by default, no account, no upload, no analytics or ad SDK. Only when you explicitly enable SyncClipboard does it contact your own server. Install and it works; uninstall and it's gone.

## Features

<table>
<tr>
<td width="50%" valign="top">

### ⏱ Timeline

- Records every change of your typing frame by frame — **an accidentally deleted document can be recovered keystroke by keystroke**
- Filter by app / time range / tag, plus full-text search
- Tap any record for **frame-by-frame replay**; drag the slider to watch it grow
- Star favourites, convert to snippets, bulk delete
- Long-press for multi-select, swipe left for the action menu

</td>
<td width="50%" valign="top">

### 🔔 Notifications

- Archives notification titles and bodies, so OTP codes, payments and work messages no longer expire
- Categories: social / work / finance / system / verification codes; filter by app and time
- One-tap **restore to the notification shade**, or jump back to the source app
- Per-app notification blocking

</td>
</tr>
<tr>
<td width="50%" valign="top">

### 📋 Clipboard

- Automatically saves copied text, newest first
- Add / edit / copy / star / group / delete entries
- List and grid views with group filters; long-press to multi-select
- Optional SyncClipboard sync for text, images, files and groups — against your own server only

</td>
<td width="50%" valign="top">

### 📚 Snippets

- Save frequently used text, organise by group, drag to reorder
- Multi-select, bulk move / delete, one-tap clear
- Connected to Timeline: turn any input record into a snippet

</td>
</tr>
<tr>
<td width="50%" valign="top">

### 🗂 App management

- See record volume and distribution per app
- **Capture allowlist**: only record the apps you choose
- Ignore list and notification blocklist, one switch each

</td>
<td width="50%" valign="top">

### 📊 Insights

- Activity heatmap built from real records; tap a cell for that day's detail
- Total characters, app distribution, active days
- Every statistic is computed on device

</td>
</tr>
<tr>
<td colspan="2" valign="top">

### ⚙️ Settings & About

- Theme, colour palette, layout density, body text size, reduced motion
- App-lock PIN (6–8 digits) with biometric fallback
- **Encrypted backup & restore**: PBKDF2 (120,000 iterations) + AES-256-GCM
- Retention policy, permission shortcuts, detailed log export
- Persistent notification, Shizuku authorisation, update check

</td>
</tr>
</table>

## Screenshots

|               Timeline               |              Notifications              |               Snippets                |
| :--------------------------------: | :-------------------------------------: | :-----------------------------------: |
| ![](docs/screenshots/timeline.png) | ![](docs/screenshots/notifications.png) | ![](docs/screenshots/snippets.png) |

## Install

Download the installer from [Releases](https://github.com/Snowix/Rewind/releases) and install it directly.

| Item | Requirement |
| --- | --- |
| OS | Android 8.0 (API 26) or newer |
| ABI | arm64-v8a |
| Permissions | First launch guides you through Accessibility Service and Notification Access; everything else is optional |

Recommended first-run steps: enable Accessibility → allow notification access → lock the app in Recents and add it to the battery optimisation allowlist, so background capture isn't killed by the system or by cleaner apps.

## Privacy

- **Everything stays on device**: an SQLite database inside the app's private directory. No server, no account, no tracking.
- **You hold the backup**: exports and automatic backups are encrypted with a key derived from your app-lock PIN — where the file goes is entirely your decision.
- **The PIN cannot be recovered**: the key is derived only from your PIN, so a lost PIN means an undecryptable backup.
- **Stop any time**: turning off Accessibility or notification access stops capture immediately; "Clear all records" wipes data from the device; uninstalling removes everything.

## Build

Plain Android SDK toolchain — no Gradle, no AndroidX, no network dependencies.

```bash
cd android
bash build.sh            # debug build → dist/Rewind-dev-arm64-v8a.apk
bash build.sh release    # release build → dist/Rewind-1.1.0_github_release-arm64-v8a.apk
```

Requires Android SDK (build-tools 36, platform android-35), NDK 27+, and Python 3.
The script generates icons and web assets, runs aapt2 compile/link, javac, d8, builds `libtmdiff.so`, assembles the APK, then signs (v1/v2/v3) and verifies it.

> The repository contains no signing key. Export `REWIND_KS_PASS=<your keystore password>` before a release build; upgrading an installed copy requires the same keystore used for the published build — generate your own, keep it safe, and point `build.sh` at it.

### Layout

```
web/                     web layer source (opens directly in a browser)
android/
  AndroidManifest.xml    components and permissions
  build.sh               build script
  java/app/rewind/tm/    native implementation (27 classes)
  jni/tm_diff.cpp        frame-by-frame diff engine
  res/                   theme, icons, accessibility config
  tools/                 icon generation, asset prep, APK assembly
  libs/                  third-party dependency (Shizuku API, Apache-2.0)
  assets/www/            populated from web/ at build time
docs/screenshots/        README previews
```

## License

This project is licensed under the GNU Affero General Public License v3.0 (AGPLv3).

## Credits

- **Type Machine** — where the idea of Rewind came from.
- **QuickClipboard** — interaction design reference for the Clipboard page; none of its code is used.
