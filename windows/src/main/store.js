const fs = require('fs');
const path = require('path');

const HOME_URL = 'kuro://home';
const READER_URL = 'kuro://reader';

const DEFAULT_BOOKMARKS = [
  { title: 'WEBTOON', url: 'https://www.webtoons.com/en/', badge: 'OFFICIAL', subtitle: 'Official free manhwa', color: '#00D564' },
  { title: 'Toonsutra', url: 'https://www.toonsutra.com/manhwa', badge: 'MULTI-LANG', subtitle: 'EN / HI / TA / BN+', color: '#FF6B00' },
  { title: 'Tapas', url: 'https://tapas.io/', badge: 'FREE EP.', subtitle: 'Official webcomics', color: '#F59E0B' },
  { title: 'MangaDex', url: 'https://mangadex.org/', badge: 'NO ADS', subtitle: 'Ad-free community', color: '#FF6740' },
  { title: 'Comix', url: 'https://comix.to/', badge: 'FREE', subtitle: 'Clean manhwa reader', color: '#14B8A6' },
  { title: 'ComicK', url: 'https://comick.io/', badge: 'FREE', subtitle: 'Huge manhwa catalog', color: '#3B82F6' },
  { title: 'MANGA Plus', url: 'https://mangaplus.shueisha.co.jp/', badge: 'OFFICIAL', subtitle: 'Shueisha official', color: '#DC0914' },
  { title: 'Manta', url: 'https://www.manta.net/', badge: 'OFFICIAL', subtitle: 'Romance & fantasy', color: '#8B5CF6' },
  { title: 'EverythingMoe', url: 'https://everythingmoe.com/section/manga', badge: 'DIRECTORY', subtitle: 'Updated site list', color: '#EC4899' },
  { title: 'MyAnimeList', url: 'https://myanimelist.net/manga.php', badge: 'TRACK', subtitle: 'Manga rankings', color: '#2E51A2' },
  { title: 'AniList', url: 'https://anilist.co/search/manga', badge: 'TRACK', subtitle: 'Discovery & lists', color: '#02A9FF' },
  { title: 'Brave Search', url: 'https://search.brave.com', badge: 'SEARCH', subtitle: 'Private search', color: '#FB542B' }
];

const DEFAULT_SHORTCUTS = {
  loupeToggle: 'M',
  loupeShape: 'Shift+M',
  loupeSmaller: '[',
  loupeLarger: ']',
  adjustments: 'I',
  autoScroll: 'S',
  toggleInvert: 'D',
  fullscreen: 'F',
  fullscreenAlt: 'F11',
  reader: 'Alt+R',
  nextChapter: 'N',
  prevChapter: 'P',
  scrollDown: 'J',
  scrollUp: 'K',
  zoomIn: 'Ctrl+=',
  zoomOut: 'Ctrl+-',
  zoomReset: 'Ctrl+0',
  newTab: 'Ctrl+T',
  closeTab: 'Ctrl+W',
  focusUrl: 'Ctrl+L',
  find: 'Ctrl+F',
  openLocal: 'Ctrl+O',
  help: 'F1'
};

const DEFAULT_SETTINGS = {
  searchEngine: 'brave', // brave | duckduckgo | google | bing
  globalShieldsEnabled: true,
  blockLevel: 'aggressive', // standard | aggressive
  blockPopups: true,
  blockThirdPartyCookies: true,
  upgradeHttps: true,
  cosmeticFiltering: true,
  antiAdblockDefuse: true,
  webtoonSeamlessFit: true,
  eagerPreloadImages: true,
  autoScrollSpeed: 1.5, // 1.0x ≈ 120 px/s
  restoreTabsOnStart: true,
  // YACReader-style features (applied live over ANY website AND inside Reader Mode!)
  // Middle mouse button is left normal (not hijacked for zoom)
  loupeEnabled: false,
  loupeMode: 'toggle', // hold | toggle (for toolbar / shortcut use)
  loupeShape: 'circle', // circle | rect
  loupeSize: 280, // px (160..520)
  loupeZoom: 2.5, // 1.5..5.0
  // Editable keyboard shortcuts (saved locally, customizable anytime)
  shortcuts: { ...DEFAULT_SHORTCUTS },
  // YACReader Image Adjustments
  imgBrightness: 100, // 50..180 %
  imgContrast: 100, // 50..180 %
  imgSaturation: 100, // 0..200 %
  imgSepia: 0, // 0..100 %
  imgWarmth: 0, // 0..45 %
  imgDimmer: 0, // 0..70 %
  imgInvert: false,
  imgSharpen: false,
  // Reader defaults
  readerMode: 'webtoon', // webtoon | rtl | ltr | spread
  readerBg: '#000000',
  readerFit: 'fitWidth', // fitWidth | original | fitHeight | wide
  readerGap: 0, // px gap between webtoon panels (0 = seamless)
  // Lifetime counters
  totalAdsBlocked: 0,
  totalTrackersBlocked: 0,
  totalPopupsBlocked: 0,
  totalHttpsUpgrades: 0,
  lastFilterUpdate: 0
};

class LocalStore {
  constructor(dataDir) {
    this.dir = path.join(dataDir, 'kuro_local_data');
    fs.mkdirSync(this.dir, { recursive: true });
    const rawSettings = this._read('settings.json', {});
    this.settings = {
      ...DEFAULT_SETTINGS,
      ...rawSettings,
      shortcuts: { ...DEFAULT_SHORTCUTS, ...(rawSettings.shortcuts || {}) }
    };
    this.bookmarks = this._read('bookmarks.json', DEFAULT_BOOKMARKS);
    this.history = this._read('history.json', []);
    this.library = this._read('library.json', []);
    this.tabs = this._read('tabs.json', []);
    this.closedTabs = this._read('closed_tabs.json', []);
    this.siteShields = this._read('site_shields.json', {});
    this.scrollPositions = this._read('scroll_positions.json', {});
    this.customBlocked = this._read('custom_blocked.json', []);
    this.customAllowed = this._read('custom_allowed.json', []);
    const rawLocalLib = this._read('local_library.json', { roots: [], series: [], progress: {}, remoteSeries: [], lastLibSyncAt: 0, scannedAt: 0 });
    this.localLibrary = {
      roots: Array.isArray(rawLocalLib.roots) ? rawLocalLib.roots : [],
      series: Array.isArray(rawLocalLib.series) ? rawLocalLib.series : [],
      progress: rawLocalLib.progress && typeof rawLocalLib.progress === 'object' ? rawLocalLib.progress : {},
      remoteSeries: Array.isArray(rawLocalLib.remoteSeries) ? rawLocalLib.remoteSeries : [],
      lastLibSyncAt: Number(rawLocalLib.lastLibSyncAt || 0),
      scannedAt: rawLocalLib.scannedAt || 0
    };
    this.localCoversDir = path.join(this.dir, 'local_covers');
  }

  _file(name) {
    return path.join(this.dir, name);
  }

  _read(name, fallback) {
    try {
      const f = this._file(name);
      if (!fs.existsSync(f)) return Array.isArray(fallback) ? [...fallback] : { ...fallback };
      const parsed = JSON.parse(fs.readFileSync(f, 'utf8'));
      return parsed ?? fallback;
    } catch {
      return Array.isArray(fallback) ? [...fallback] : { ...fallback };
    }
  }

  _write(name, data) {
    try {
      const f = this._file(name);
      const text = JSON.stringify(data, null, 2);
      const tmp = f + '.tmp';
      try {
        fs.writeFileSync(tmp, text, 'utf8');
        fs.renameSync(tmp, f);
      } catch {
        // Windows Defender / indexer can briefly lock target; fall back to direct write
        try { if (fs.existsSync(tmp)) fs.unlinkSync(tmp); } catch {}
        fs.writeFileSync(f, text, 'utf8');
      }
    } catch {}
  }

  _writeDebounced(name, fn) {
    if (!this._timers) this._timers = {};
    clearTimeout(this._timers[name]);
    this._timers[name] = setTimeout(() => {
      try { this._write(name, fn()); } catch {}
    }, 350);
  }

  flushAll() {
    if (this._timers) {
      Object.values(this._timers).forEach(t => clearTimeout(t));
      this._timers = {};
    }
    this._write('settings.json', this.settings);
    this._write('tabs.json', this.tabs.filter(t => !t.isPrivate && t.url !== READER_URL));
    this._write('history.json', this.history.slice(0, 800));
    this._write('scroll_positions.json', this.scrollPositions);
    this._write('local_library.json', this.localLibrary);
  }

  domainOf(url) {
    if (!url || url.startsWith('kuro:') || url.startsWith('about:') || url.startsWith('file:')) return '';
    try {
      const h = new URL(url).hostname.toLowerCase();
      return h.startsWith('www.') ? h.slice(4) : h;
    } catch {
      return '';
    }
  }

  saveSettings() { this._writeDebounced('settings.json', () => this.settings); }
  saveBookmarks() { this._write('bookmarks.json', this.bookmarks); }
  saveHistory() { this._writeDebounced('history.json', () => this.history.slice(0, 800)); }
  saveLibrary() { this._write('library.json', this.library); }
  saveLocalLibrary(immediate = true) {
    if (immediate) this._write('local_library.json', this.localLibrary);
    else this._writeDebounced('local_library.json', () => this.localLibrary);
  }
  saveTabs() { this._writeDebounced('tabs.json', () => this.tabs.filter(t => !t.isPrivate && t.url !== READER_URL)); }
  saveClosedTabs() { this._write('closed_tabs.json', this.closedTabs.slice(0, 25)); }
  saveSiteShields() { this._write('site_shields.json', this.siteShields); }
  saveScrollPositions() { this._writeDebounced('scroll_positions.json', () => this.scrollPositions); }
  saveCustomDomains() {
    this._write('custom_blocked.json', this.customBlocked);
    this._write('custom_allowed.json', this.customAllowed);
  }

  getShieldsFor(url) {
    const domain = this.domainOf(url);
    const base = {
      domain,
      shieldsEnabled: this.settings.globalShieldsEnabled,
      blockLevel: this.settings.blockLevel,
      blockPopups: this.settings.blockPopups,
      blockThirdPartyCookies: this.settings.blockThirdPartyCookies,
      upgradeHttps: this.settings.upgradeHttps,
      cosmeticFiltering: this.settings.cosmeticFiltering,
      antiAdblockDefuse: this.settings.antiAdblockDefuse,
      customHideSelectors: []
    };
    if (!domain) return base;
    return { ...base, ...(this.siteShields[domain] || {}), domain };
  }

  updateSiteShield(domain, patch) {
    if (!domain) return null;
    const cur = this.getShieldsFor('https://' + domain);
    const next = { ...cur, ...patch, domain };
    this.siteShields[domain] = next;
    this.saveSiteShields();
    return next;
  }

  addZappedSelector(url, selector) {
    const domain = this.domainOf(url);
    if (!domain || !selector) return;
    const cur = this.getShieldsFor(url);
    if (!cur.customHideSelectors.includes(selector)) {
      cur.customHideSelectors.push(selector);
      this.siteShields[domain] = cur;
      this.saveSiteShields();
    }
  }

  undoZappedSelector(url) {
    const domain = this.domainOf(url);
    if (!domain) return { selector: null, remaining: [] };
    const cur = this.getShieldsFor(url);
    if (!cur.customHideSelectors.length) return { selector: null, remaining: [] };
    const selector = cur.customHideSelectors.pop();
    this.siteShields[domain] = cur;
    this.saveSiteShields();
    return { selector, remaining: [...cur.customHideSelectors] };
  }

  removeZappedSelector(url, selector) {
    const domain = this.domainOf(url);
    if (!domain || !selector) return [];
    const cur = this.getShieldsFor(url);
    const next = cur.customHideSelectors.filter(s => s !== selector);
    if (next.length !== cur.customHideSelectors.length) {
      cur.customHideSelectors = next;
      this.siteShields[domain] = cur;
      this.saveSiteShields();
    }
    return [...cur.customHideSelectors];
  }

  clearZappedSelectors(url) {
    const domain = this.domainOf(url);
    if (!domain) return 0;
    const cur = this.getShieldsFor(url);
    const count = cur.customHideSelectors.length;
    if (count > 0) {
      cur.customHideSelectors = [];
      this.siteShields[domain] = cur;
      this.saveSiteShields();
    }
    return count;
  }

  setScrollPosition(url, y) {
    if (!url || url.startsWith('kuro:') || url.startsWith('about:')) return;
    if (y <= 60) delete this.scrollPositions[url];
    else this.scrollPositions[url] = Math.round(y);
    const keys = Object.keys(this.scrollPositions);
    if (keys.length > 600) {
      keys.slice(0, 150).forEach(k => delete this.scrollPositions[k]);
    }
    this.saveScrollPositions();
  }

  getScrollPosition(url) {
    return this.scrollPositions[url] || 0;
  }

  addHistory(url, title, isManga = false) {
    if (!url || url.startsWith('kuro:') || url.startsWith('about:') || url.startsWith('javascript:')) return;
    const now = Date.now();
    this.history = this.history.filter(h => !(h.url === url && (now - h.timestamp) < 45_000));
    this.history.unshift({ url, title: title || url, timestamp: now, isManga });
    if (this.history.length > 800) this.history.length = 800;
    this.saveHistory();
  }

  upsertLibrary(item) {
    const dom = this.domainOf(item.sourceUrl || item.lastReadUrl);
    const idx = this.library.findIndex(m =>
      m.lastReadUrl === item.lastReadUrl ||
      m.sourceUrl === item.sourceUrl ||
      (dom && this.domainOf(m.sourceUrl) === dom && m.title && item.title &&
        (m.title.toLowerCase().includes(item.title.toLowerCase()) ||
          item.title.toLowerCase().includes(m.title.toLowerCase())))
    );
    if (idx >= 0) {
      const ex = this.library[idx];
      if (item.lastReadUrl && ex.lastReadUrl !== item.lastReadUrl) ex.chaptersRead = (ex.chaptersRead || 1) + 1;
      this.library[idx] = {
        ...ex,
        ...item,
        coverUrl: item.coverUrl || ex.coverUrl || '',
        lastReadTime: Date.now()
      };
    } else {
      this.library.unshift({
        id: Date.now().toString(36) + Math.random().toString(36).slice(2, 6),
        title: item.title || dom || 'Untitled Manga',
        sourceUrl: item.sourceUrl || item.lastReadUrl,
        lastReadUrl: item.lastReadUrl || item.sourceUrl,
        lastChapterTitle: item.lastChapterTitle || '',
        lastPageIndex: item.lastPageIndex || 0,
        totalPages: item.totalPages || 0,
        coverUrl: item.coverUrl || '',
        status: item.status || 'Reading',
        favorite: !!item.favorite,
        chaptersRead: 1,
        lastReadTime: Date.now()
      });
    }
    this.saveLibrary();
    return this.library;
  }
}

module.exports = { LocalStore, HOME_URL, READER_URL, DEFAULT_BOOKMARKS, DEFAULT_SETTINGS };
