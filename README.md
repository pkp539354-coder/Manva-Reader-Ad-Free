# KuroShield

An Android & Windows **tabbed browser** with **Brave/uBlock ad, tracker, and popup blocking**, a **Kuro Reader-style Local Comic Reader**, **YACReader PC features**, and **optional encrypted Phone ↔ PC Sync** (off by default — 100% local unless you enable it).

## Download — Unified Release **v1.9.0** (Android + Windows PC)

All downloads live together on the **[v1.9.0 Release Page](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/tag/v1.9.0)**:

| Platform | File | Notes |
| --- | --- | --- |
| **Android (8.0+)** | **[KuroShield-v1.9.0.apk](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.9.0/KuroShield-v1.9.0.apk)** | Home **Continue ▶** button after Pull Gist + nested-folder matching |
| **Windows PC (Portable)** | **[KuroShield-Windows-Portable.exe](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.9.0/KuroShield-Windows-Portable.exe)** | Smarter folder-agnostic name matching for Gist sync |
| **Windows PC (Installer)** | **[KuroShield-Windows-1.9.0-Setup.exe](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.9.0/KuroShield-Windows-1.9.0-Setup.exe)** | Desktop & Start Menu shortcuts |

### What's New in v1.9.0 (Android + Windows PC)
- **Android — Home Page `Continue ▶` Button After Pull Gist:**
  - Right on the Android **Home screen**, a dedicated **Continue Local Reading** card automatically highlights the exact series, chapter, and page you last read — whether on your phone or just pulled from your **laptop / PC via Gist**!
  - Tap **`Continue ▶`** to jump straight into `MangaReaderActivity` at that exact page (or view copy-file + Rescan instructions if the chapter file isn't on the phone yet).
  - Refreshes automatically right after **`↓ Pull Gist`** finishes and whenever you return to Home from the Reader!
- **Folder-Agnostic Name Matching (Both Android & Windows PC):**
  - Works seamlessly even when your **phone and laptop have totally different nested folders** (e.g., `D:\Comics\Action\Solo Leveling\Season 1\Solo Leveling - Ch 012.cbz` vs `/Download/Manga/Solo_Leveling/Chapter 12.cbz` or standalone files!).
  - Ignores generic folder names (`Season 1`, `Vol 1`, `Chapters`, `Manga`, `Downloads`, etc.) and `[Scanlation]` / `(year)` tags, strips series prefixes, parses explicit chapter numbers accurately (even for titles containing numbers like `100 Girlfriends Ch 12`), and searches across all local comics by series + chapter name!
- Keeps everything from `v1.8.9`–`v1.8.0`: Local Library `↑ Push Gist / ↓ Pull Gist`, Windows Reader tabs (`kuro://reader`), double right-click reveal in PC fullscreen, Android Mapped Local Library Folders, lossless quality, async LRU cache, editable shortcuts (`F1`), Undo Zap, hidden PC scrollbars, `Ctrl + Mouse Wheel` zoom, 10-minute default encrypted sync, and **81,122 built-in uBlock/EasyList rules**.

### How to Set Up Sync (Once, ~1 Minute)
1. On GitHub, open **Settings → Developer settings → Personal access tokens** and create a token with **Gists: Read and write** (fine-grained) or tick **`gist`** (classic). Never paste tokens into chat or public repos!
2. On the **first device** (Android or Windows), open **Sync** → paste your token → *(optional)* add an **Encryption Passphrase** → click **`Create Secret Gist`** (or **Save & Connect** on Windows) → click **`Copy Gist ID`**.
3. On the **second device**, open **Sync** → paste the **same Token, Gist ID, and Passphrase** → enable **Auto-Sync** → click **Save**.
4. Done! Both devices sync automatically every **10 minutes** while open (or immediately with **Push Now** / **Pull Now**, or **`↑ Push Gist`** / **`↓ Pull Gist`** right inside Local Library).

### How to install on Android
1. Tap **KuroShield-v1.9.0.apk** above on your phone.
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
