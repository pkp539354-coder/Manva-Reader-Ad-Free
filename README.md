# KuroShield

An Android & Windows **tabbed browser** with **Brave/uBlock ad, tracker, and popup blocking**, a **Kuro Reader-style Local Comic Reader**, **YACReader PC features**, and **optional encrypted Phone ↔ PC Sync** (off by default — 100% local unless you enable it).

## Download — Unified Release **v1.8.8** (Android + Windows PC)

All downloads live together on the **[v1.8.8 Release Page](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/tag/v1.8.8)**:

| Platform | File | Notes |
| --- | --- | --- |
| **Android (8.0+)** | **[KuroShield-v1.8.8.apk](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.8.8/KuroShield-v1.8.8.apk)** | Mapped Library Folder + Series Chapter Picker + Prev/Next *(unchanged from v1.8.7)* |
| **Windows PC (Portable)** | **[KuroShield-Windows-Portable.exe](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.8.8/KuroShield-Windows-Portable.exe)** | Local Reader opens as a real browser tab alongside web tabs |
| **Windows PC (Installer)** | **[KuroShield-Windows-1.8.8-Setup.exe](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.8.8/KuroShield-Windows-1.8.8-Setup.exe)** | Desktop & Start Menu shortcuts |

### What's New in v1.8.8 (Windows PC + Android Unified Release)
- **Windows PC — Local Reader Opens as a Real Browser Tab (`kuro://reader`):**
  - Opening any local chapter (from your **Mapped Library**, **Open Single CBZ**, **Open One Folder**, or an **extracted web chapter**) now opens it in its own tab (`📖 Manga Title`) right alongside your website and Home tabs!
  - Switch freely between Reader tabs and websites without losing your **chapter, page, scroll position, zoom, or HUD state** (press **`F11`** in fullscreen to reveal the tab strip; press **`Esc`** or **double right-click** to reveal the Reader controls & **`Next Ch. ›`** button).
  - Clicking **Prev / Next Chapter** or picking another chapter from **`☰ Chapters`** inside a Reader tab reuses that tab cleanly; closing the tab (`✕` or `Ctrl+W`) saves your reading progress.
  - Local Reader tabs stay **private/local-only** (never pushed to Gist Sync and never wiped by remote tab sync).
- **Android APK:** Same battle-tested `v1.8.7` build (re-attached as `KuroShield-v1.8.8.apk` and `KuroShield.apk` so Android + Windows stay together in one release).
- Keeps everything from `v1.8.7`–`v1.8.0`: double right-click in PC fullscreen to show Next Chapter, Android Mapped Local Library Folder + Chapter Picker + Prev/Next, true zero-UI fullscreen, lossless original-byte manga quality, async parallel `.cbz`/`.zip` extraction + 3-chapter LRU cache + next-chapter pre-extraction, virtualized 60fps scrolling, Fit/BG/Gap/Auto-Scroll controls, normal middle-mouse button, editable shortcuts (`F1`), Undo / Manage / Reset Zapped Elements, hidden scrollbars on all PC sites, `Ctrl + Mouse Wheel` zoom, 10-minute default encrypted sync, WEBTOON App handoff, and **81,122 built-in uBlock/EasyList rules**.

### How to Set Up Sync (Once, ~1 Minute)
1. On GitHub, open **Settings → Developer settings → Personal access tokens** and create a token with **Gists: Read and write** (fine-grained) or tick **`gist`** (classic). Never paste tokens into chat or public repos!
2. On the **first device** (Android or Windows), open **Sync** → paste your token → *(optional)* add an **Encryption Passphrase** → click **`Create Secret Gist`** (or **Save & Connect** on Windows) → click **`Copy Gist ID`**.
3. On the **second device**, open **Sync** → paste the **same Token, Gist ID, and Passphrase** → enable **Auto-Sync** → click **Save**.
4. Done! Both devices sync automatically every **10 minutes** while open (or immediately with **Push Now** / **Pull Now**).

### How to install on Android
1. Tap **KuroShield-v1.8.8.apk** above on your phone.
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
