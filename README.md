# Manva Reader Ad-Free (KuroShield)

An Android **tabbed browser** with **Brave-style Shields ad, tracker, and popup blocking** and a built-in native **Manga / Manhwa / Webtoon Reader**. Everything runs **100% locally on your phone** — no account, no cloud, and no laptop sync.

## Download — Unified Release **v1.3.0** (Android + Windows PC)

All downloads live together on the **[v1.3.0 Release Page](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/tag/v1.3.0)**:

| Platform | File | Notes |
| --- | --- | --- |
| **Android (8.0+)** | **[KuroShield-v1.3.0.apk](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.3.0/KuroShield-v1.3.0.apk)** | Updates cleanly over v1.0/v1.1/v1.2 |
| **Windows PC (Portable)** | **[KuroShield-Windows-Portable.exe](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.3.0/KuroShield-Windows-Portable.exe)** | No install — just double-click |
| **Windows PC (Installer)** | **[KuroShield-Windows-1.3.0-Setup.exe](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.3.0/KuroShield-Windows-1.3.0-Setup.exe)** | Desktop & Start Menu shortcuts |

### What's New in v1.3.0
- **New Anime / Manhwa Protagonist App Icon** across both **Android** (all launcher mipmaps + adaptive icon + Home hero) and **Windows** (taskbar, Desktop shortcut, `.exe`, and frameless titlebar)!
- **Unified Release:** Android APK and both Windows `.exe` builds are now published together in the same release.
- Includes all **v1.2.0** Android upgrades (Zero-Button Fullscreen with invisible corner tap, calibrated 3-finger smooth auto-scroll, ad-gap collapser, verified free Manhwa hubs) and all **YACReader Windows** features (Middle-Mouse Magnifying Glass, live Image Adjustments, Double-Page Spread, local CBZ/ZIP/Folder reader).

### How to install on Android
1. Tap **KuroShield-v1.3.0.apk** above on your phone.
2. Open the downloaded file (allow **Install from unknown sources** if prompted).
3. Open **KuroShield**!

### Windows PC (YACReader Edition) Highlights
- **Middle Mouse Button Magnifying Glass (Loupe)** — hold/toggle, scroll wheel zooms `1.5×`–`5.0×`, `Shift+M` switches Circle/Rectangle, `[`/`]` resizes, works over both high-res `<img>` and `<canvas>` readers!
- **Live Image Adjustments (`I`)** — Brightness, Contrast, Saturation, Sepia, Warmth, Extra-Dark Dimmer, Sharpen, Night Invert (`D`), and presets (*Normal / Crisp Ink / Paper Sepia / Night Dark*)
- **Double-Page Spread, Webtoon, RTL & LTR Reader (`Alt+R`)** + **Local CBZ / ZIP / Folder (`Ctrl+O`)**
- **Brave-Style Shields** (3,806 bundled rules, Element Zapper, ad-gap collapser, live list updates), **Zero-UI Fullscreen (`F` / `F11`)**, **Smooth Auto-Scroll (`S`)**, and **100% local-only storage**!

## Features

- **Inbuilt Tabbed Browser**
  - Live WebView tab caching for instant switching with zero reload
  - Thumbnail grid Tab Switcher with **All / Manga / Private** tab groups, Private/Incognito tabs, **Close All**, and **Undo Close**
  - Smart omnibox (URL + Brave Search / DuckDuckGo / Google / Bing), History & Bookmark autocomplete, Find in Page, Desktop Site, Share, and Download Manager
- **Brave-Style Shields Ad Blocker**
  - **3,719 bundled ad, tracker, crypto-miner, anti-adblock, and manga-popunder domains** + URL pattern & CDN allowlist rules
  - Live blocked-count badge in the toolbar + **Shields panel** (per-site on/off, Standard/Aggressive mode, popup & redirect blocking, HTTPS upgrade, cross-site cookie blocking, 3rd-party script blocking, cosmetic ad hiding, anti-adblock defuser)
  - Interactive **Element Zapper** (tap any banner/overlay to hide it permanently on that domain)
  - **Update Lists** button to pull fresh filter rules (Peter Lowe + StevenBlack) directly onto your phone
- **Native Manga Reader Mode**
  - Auto-detects manga chapters & extracts ordered images (including lazy-loaded `data-src`, `data-original`, `data-lazy-src`, `srcset`) while forwarding `Referer`, `Cookie`, and `User-Agent` headers
  - **Webtoon (vertical continuous)**, **Manga (Right-to-Left)**, and **Comic (Left-to-Right)** reading modes
  - Pinch-to-zoom, double-tap zoom, tap zones, **volume-key navigation**, **auto-scroll** (reader & browser), keep screen on, immersive fullscreen, and background themes (OLED Black, Charcoal, Paper Sepia, Pure White)
  - **Extra-dark screen dimmer** & **blue-light warmth filter** (works in both browser and reader)
  - Seamless **Prev / Next Chapter** loading inside Reader Mode
  - **Offline Chapter Downloads**, searchable **Manga Library** (`Reading`, `Plan to Read`, `Completed`, `Favorites`), and **History / Bookmarks**
- **100% On-Device Local Storage (No Sync)**
  - Every tab, library item, bookmark, history entry, Shield rule, and **exact scroll/page position** stays privately inside your phone's internal app storage (`files/kuro_data/` and `files/offline_chapters/`).

## Build from Source

Requires Android SDK (`compileSdk 35`, `minSdk 26`), JDK 17+, and Gradle 8.8+.

```bash
gradle assembleDebug --no-daemon
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`
