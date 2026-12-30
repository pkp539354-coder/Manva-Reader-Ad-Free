# Manva Reader Ad-Free (KuroShield)

An Android **tabbed browser** with **Brave-style Shields ad, tracker, and popup blocking** and a built-in native **Manga / Manhwa / Webtoon Reader**. Everything runs **100% locally on your phone** — no account, no cloud, and no laptop sync.

## Download APK

**[Download KuroShield.apk (v1.1.0, Android 8.0+)](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/raw/main/releases/KuroShield.apk)**

*(You can also find it inside [`releases/KuroShield.apk`](releases/KuroShield.apk) or on the [Releases](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/tag/v1.1.0) page.)*

### What's New in v1.1.0
- **True Immersive Fullscreen + Auto-Hide Bars:** hides both Android status/navigation bars and slides browser bars away automatically when scrolling down (fixed Android 15 edge-to-edge overlap!)
- **3-Finger Tap Smooth Auto-Scroller:** tap anywhere with 3 fingers simultaneously (in the browser or Reader Mode) to toggle silky-smooth slow auto-scrolling (`0.4x`–`8.0x`, haptic pulse, auto-fading pill)
- **Live Website Reading Enhancements:** **Seamless Webtoon Fit** (collapses giant white ad gaps between panels), **Night Invert Colors**, **Volume-Key Smooth Scrolling**, **Jump to Top/Bottom**, razor-thin **bottom reading progress bar**, and floating **Prev / Next Chapter** buttons in fullscreen

### How to install on your Android phone
1. Tap the **Download KuroShield.apk** link above on your phone.
2. Open the downloaded APK file (it will cleanly update over v1.0.0 without losing your saved data!).
3. If prompted, allow **Install from unknown sources** for your browser/Files app.
4. Open **KuroShield**!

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
