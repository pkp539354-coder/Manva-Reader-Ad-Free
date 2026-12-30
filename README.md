# Manva Reader Ad-Free (KuroShield)

An Android **tabbed browser** with **Brave-style Shields ad, tracker, and popup blocking** and a built-in native **Manga / Manhwa / Webtoon Reader**. Everything runs **100% locally on your phone** — no account, no cloud, and no laptop sync.

## Download — Unified Release **v1.6.0** (Android + Windows PC)

All downloads live together on the **[v1.6.0 Release Page](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/tag/v1.6.0)**:

| Platform | File | Notes |
| --- | --- | --- |
| **Android (8.0+)** | **[KuroShield-v1.6.0.apk](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.6.0/KuroShield-v1.6.0.apk)** | Updates cleanly over v1.0–v1.5 |
| **Windows PC (Portable)** | **[KuroShield-Windows-Portable.exe](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.6.0/KuroShield-Windows-Portable.exe)** | No install — just double-click |
| **Windows PC (Installer)** | **[KuroShield-Windows-1.5.0-Setup.exe](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.6.0/KuroShield-Windows-1.5.0-Setup.exe)** | Desktop & Start Menu shortcuts |

### What's New in v1.6.0 (Android)
- **Kuro Reader-Style Local Comic Reader (Android):**
  - Read downloaded manhwa/manga/comics right inside KuroShield's reader — supports **`.cbz` / `.zip`**, **`.cbr` / `.rar` (RAR4)**, **`.cbt` / `.tar`**, **`.epub`**, **`.pdf`** (zero-copy native `PdfRenderer`), **Image Folders** (natural-sorted!), and **multiple loose images**.
  - Dedicated **Local** button on Home, **`Local`** tab inside the unified Manga Library, and **Menu → Local Comic Reader**, complete with cover thumbnails, format badges, exact page progress memory, search, and **Open With** file-manager support.
  - Note: RAR5-compressed `.cbr` files are not supported by pure-Java `junrar` — repack as `.cbz`/`.zip` if needed.
- **Unified Library → Official WEBTOON App Handoff (Android):**
  - Track WEBTOON (`webtoons.com`) series right inside your KuroShield Manga Library (with a green **`WEBTOON APP`** badge).
  - Tapping a WEBTOON entry opens it directly in the official **WEBTOON** Android app (`com.naver.linewebtoon`) via deep-link Intent — with clean fallback to the in-app browser or Google Play if not installed.
  - Long-press any item or toggle **Settings → Open WEBTOON Library Items in App** to switch between WEBTOON app and KuroShield browser anytime. Also adds **Menu → Open in WEBTOON App** while browsing `webtoons.com`.
- Keeps all **v1.5.0** Windows crash fixes, simple YACReader-style icon on both platforms, and **81,122 built-in uBlock/EasyList rules**.

### How to install on Android
1. Tap **KuroShield-v1.6.0.apk** above on your phone.
2. Open the downloaded file (allow **Install from unknown sources** if prompted).
3. Open **KuroShield**!

### Windows PC (YACReader Edition) Highlights
- **Middle Mouse Button Magnifying Glass (Loupe)** — hold/toggle, scroll wheel zooms `1.5×`–`5.0×`, `Shift+M` switches Circle/Rectangle, `[`/`]` resizes, works over both high-res `<img>` and `<canvas>` readers!
- **Live Image Adjustments (`I`)** — Brightness, Contrast, Saturation, Sepia, Warmth, Extra-Dark Dimmer, Sharpen, Night Invert (`D`), and presets (*Normal / Crisp Ink / Paper Sepia / Night Dark*)
- **Double-Page Spread, Webtoon, RTL & LTR Reader (`Alt+R`)** + **Local CBZ / ZIP / Folder (`Ctrl+O`)**
- **Brave-Style Shields** (81,122 bundled uBlock/EasyList rules, Element Zapper, ad-gap collapser, live list updates), **Zero-UI Fullscreen (`F` / `F11`)**, **Smooth Auto-Scroll (`S`)**, and **100% local-only storage**!

## Features

- **Inbuilt Tabbed Browser**
  - Live WebView tab caching for instant switching with zero reload
  - Thumbnail grid Tab Switcher with **All / Manga / Private** tab groups, Private/Incognito tabs, **Close All**, and **Undo Close**
  - Smart omnibox (URL + Brave Search / DuckDuckGo / Google / Bing), History & Bookmark autocomplete, Find in Page, Desktop Site, Share, and Download Manager
- **Brave-Style Shields Ad Blocker**
  - **80,000 bundled ad, tracker, crypto-miner, anti-adblock, and manga-popunder domains** + `122` URL patterns + `1,000` EasyList cosmetic CSS rules (**81,122 total**) & CDN allowlist rules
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
