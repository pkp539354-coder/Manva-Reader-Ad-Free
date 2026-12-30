# Manva Reader Ad-Free (KuroShield)

An Android **tabbed browser** with **Brave-style Shields ad, tracker, and popup blocking** and a built-in native **Manga / Manhwa / Webtoon Reader**. Everything runs **100% locally on your phone** — no account, no cloud, and no laptop sync.

## Download APK

**[Download KuroShield-v1.2.0.apk (Latest, Android 8.0+)](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.2.0/KuroShield-v1.2.0.apk)**

*(Also available on the [Releases](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/tag/v1.2.0) page and inside [`releases/KuroShield.apk`](releases/KuroShield.apk).)*

### What's New in v1.2.0
- **Zero-Button Pure Fullscreen:** hides **100%** of floating buttons, pills, and auto-scroll bars in fullscreen — tap the invisible **bottom-right or top-right corner** to reveal all controls anytime! Scrolling back up no longer pops bars over your panels.
- **Recalibrated Smooth Auto-Scroll:** faster, properly calibrated speed curve (`1.0x` ≈ 120 px/s, default `1.5x`, range `0.4x`–`10.0x`), `postOnAnimation` silky frame pacing, and quick speed presets (`0.8x` / `2.5x`)!
- **Verified Free Manhwa & Webtoon Hubs on Home Page:** **WEBTOON**, **Toonsutra** (EN/HI/TA/BN+), **Tapas**, **MangaDex**, **Comix**, **ComicK**, **MANGA Plus**, **Manta**, and **EverythingMoe** directory (auto-added for existing users too!)
- **Aggressive Ad-Gap Collapser + Eager Panel Preloader:** continuous `MutationObserver` removes empty blocked-ad wrappers & tall white gaps, locks horizontal wobble, eagerly loads lazy-loaded panels, plus a one-tap **Fix Blank Gaps (Deep Clean)** button in the Menu!
- **SPA Chapter Tracking & Session Timer:** `doUpdateVisitedHistory` tracks chapter changes on Next.js sites cleanly, plus a live reading session timer in Settings.

### How to install on your Android phone
1. Tap the **Download KuroShield-v1.2.0.apk** link above on your phone.
2. Open the downloaded APK file (updates cleanly over v1.0.0 / v1.1.0 without losing your saved data!).
3. If prompted, allow **Install from unknown sources** for your browser/Files app.
4. Open **KuroShield**!

## Windows PC Download (YACReader Edition)

- **Portable EXE (no install, just double-click):** [KuroShield-Windows-Portable.exe](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/windows-v1.0.0/KuroShield-Windows-Portable.exe)
- **Windows Setup Installer:** [KuroShield-Windows-1.0.0-Setup.exe](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/windows-v1.0.0/KuroShield-Windows-1.0.0-Setup.exe)
- **Release Page:** [windows-v1.0.0](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/tag/windows-v1.0.0)

Built with **YACReader features layered right over ANY live website** (plus local `.cbz` / `.zip` / image folder reading):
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
