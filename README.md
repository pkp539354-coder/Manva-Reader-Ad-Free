# Manva Reader Ad-Free (KuroShield)

An Android & Windows **tabbed browser** with **Brave/uBlock ad, tracker, and popup blocking**, a **Kuro Reader-style Local Comic Reader**, **YACReader PC features**, and **optional encrypted Phone ↔ PC Sync** (off by default — 100% local unless you enable it).

## Download — Unified Release **v1.7.0** (Android + Windows PC)

All downloads live together on the **[v1.7.0 Release Page](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/tag/v1.7.0)**:

| Platform | File | Notes |
| --- | --- | --- |
| **Android (8.0+)** | **[KuroShield-v1.7.0.apk](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.7.0/KuroShield-v1.7.0.apk)** | Updates cleanly over v1.0–v1.6 |
| **Windows PC (Portable)** | **[KuroShield-Windows-Portable.exe](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.7.0/KuroShield-Windows-Portable.exe)** | No install — just double-click |
| **Windows PC (Installer)** | **[KuroShield-Windows-1.7.0-Setup.exe](https://github.com/pkp539354-coder/Manva-Reader-Ad-Free/releases/download/v1.7.0/KuroShield-Windows-1.7.0-Setup.exe)** | Desktop & Start Menu shortcuts |

### What's New in v1.7.0 (Android + Windows)
- **Encrypted Phone ↔ PC Live Tab Sync (No Home Wi-Fi Needed!):**
  - Syncs **open public tabs**, **active page**, **manga library progress**, **bookmarks**, and **scroll positions** between Android and Windows PC using **one secret (private) GitHub Gist** (~5–20 KB).
  - Works over **4G/5G mobile data, hotspot, and Wi-Fi** — zero servers to host and zero CGNAT/router problems!
  - Optional **AES-256-GCM + PBKDF2 (100k iterations)** end-to-end encryption — even GitHub only ever sees scrambled ciphertext.
  - Private/Incognito tabs, site cookies/logins, and local comic files (`CBZ`/`CBR`/`PDF`) are **never** uploaded.
  - Built-in loop prevention (never ping-pongs or reloads unchanged matching tabs) + one-tap **Create Secret Gist**, **Copy Gist ID**, **Push Now**, **Pull Now**, and inline **How It Works** guide on both platforms.
- **How to Set Up Sync (Once, ~1 Minute):**
  1. On GitHub, open **Settings → Developer settings → Personal access tokens** and create a token with **ONLY the `gist` permission**.
  2. Open **KuroShield Android** → **Menu → Cloud Sync (Phone ↔ PC)** → paste the token → add an optional **Encryption Passphrase** → tap **Create Gist** → tap **Copy ID**.
  3. Open **KuroShield Windows** → click the **`⇄` Sync** button → paste the **same Token, Gist ID, and Passphrase** → click **Save & Connect**.
  4. Done! Open or switch tabs on either device and the other mirrors them within ~4–5 seconds while open.
- Keeps **Kuro Reader-style Local Comic Reader** (Android), **official WEBTOON App handoff** (Android), **v1.5.0 Windows crash fixes**, simple YACReader-style icon, and **81,122 built-in uBlock/EasyList rules**.

### How to install on Android
1. Tap **KuroShield-v1.7.0.apk** above on your phone.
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
