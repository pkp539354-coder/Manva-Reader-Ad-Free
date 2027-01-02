const fs = require('fs');
const path = require('path');
const https = require('https');
const crypto = require('crypto');

const GIST_FILENAME = 'kuroshield_sync.json';
const LOCAL_LIB_GIST_FILENAME = 'kuroshield_local_library.json';
const PBKDF2_ITER = 100000;
const DEFAULT_INTERVAL_MIN = 10;

const GENERIC_FOLDERS = new Set([
  'manga', 'manhwa', 'manhua', 'comics', 'comic', 'webtoon', 'webtoons',
  'local', 'library', 'downloads', 'download', 'chapters', 'chapter',
  'raw', 'raws', 'cbz', 'cbr', 'zip', 'pdf', 'epub', 'books', 'reading',
  'action', 'romance', 'fantasy', 'isekai', 'drama', 'completed', 'ongoing'
]);
const GENERIC_FOLDER_RE = /^(?:season|s|vol|volume|part|pt|book|arc)\s*0*\d+$/i;
const GENERIC_CH_LABEL_RE = /^(?:chapter|chap|ch|episode|ep|c|vol|volume)?\s*0*\d+(?:\.\d+)?$/i;
const STOP_WORDS = new Set(['the', 'of', 'a', 'an', 'and', 'to', 'in', 'ch', 'chap', 'chapter', 'ep', 'episode', 'vol', 'volume', 'season', 's', 'part']);

function normLibKey(str) {
  return String(str || '')
    .toLowerCase()
    .replace(/\.(cbz|zip|cbr|cbt|tar|epub|pdf)$/i, '')
    .replace(/[\[({][^\])}]*[\])}]/g, ' ')
    .replace(/[_\-.\\/:]+/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function isGenericFolderName(str) {
  const n = normLibKey(str);
  if (!n) return true;
  return GENERIC_FOLDERS.has(n) || GENERIC_FOLDER_RE.test(n);
}

function isGenericChapterLabel(str) {
  const n = normLibKey(str);
  return !n || GENERIC_CH_LABEL_RE.test(n);
}

function seriesBaseName(str) {
  const n = normLibKey(str);
  if (!n) return '';
  const stripped = n.replace(/\s*(?:(?:chapter|chap|ch|episode|ep|volume|vol|season|s|part|pt|#)\s*\d+(?:\.\d+)?|\d+(?:\.\d+)?).*$/i, '').trim();
  return stripped.length >= 2 ? stripped : n;
}

function normalizeNum(raw) {
  const stripped = String(raw || '').replace(/^0+/, '') || '0';
  return stripped.includes('.') ? (stripped.replace(/0+$/, '').replace(/\.$/, '') || '0') : stripped;
}

function extractChapterNum(str) {
  const n = normLibKey(str);
  if (!n) return '';
  const explicitMatches = Array.from(n.matchAll(/\b(?:chapter|chap|ch|episode|ep|c)\s*0*(\d+(?:\.\d+)?)\b|#\s*0*(\d+(?:\.\d+)?)\b/gi));
  if (explicitMatches.length) {
    const last = explicitMatches[explicitMatches.length - 1];
    const raw = last[1] || last[2];
    if (raw) return normalizeNum(raw);
  }
  const anyMatches = Array.from(n.matchAll(/\b0*(\d+(?:\.\d+)?)\b/g));
  if (anyMatches.length) {
    const raw = anyMatches[anyMatches.length - 1][1];
    if (raw) return normalizeNum(raw);
  }
  return '';
}

function tokenSimilarity(a, b) {
  const ta = new Set(normLibKey(a).split(' ').filter(t => t.length >= 2 && !STOP_WORDS.has(t)));
  const tb = new Set(normLibKey(b).split(' ').filter(t => t.length >= 2 && !STOP_WORDS.has(t)));
  if (!ta.size || !tb.size) return 0;
  let inter = 0;
  for (const t of ta) if (tb.has(t)) inter++;
  const minSize = Math.min(ta.size, tb.size);
  const union = ta.size + tb.size - inter;
  const jaccard = inter / union;
  const contain = inter / minSize;
  return Math.max(jaccard, (minSize >= 2 && contain === 1) ? 0.9 : 0);
}

const DEFAULT_SYNC_CONFIG = {
  enabled: false,
  token: '',
  gistId: '',
  passphrase: '',
  liveMirrorTabs: true,
  syncLibrary: true,
  syncBookmarks: true,
  syncScroll: true,
  syncIntervalMinutes: DEFAULT_INTERVAL_MIN,
  deviceId: 'windows-' + crypto.randomUUID().slice(0, 8),
  lastSyncAt: 0,
  lastPushAt: 0,
  lastAppliedRemoteAt: 0
};

function wrapEnvelope(payload, passphrase) {
  if (!passphrase || !String(passphrase).trim()) {
    return JSON.stringify({ v: 1, enc: false, data: payload });
  }
  const salt = crypto.randomBytes(16);
  const iv = crypto.randomBytes(12);
  const key = crypto.pbkdf2Sync(String(passphrase), salt, PBKDF2_ITER, 32, 'sha256');
  const cipher = crypto.createCipheriv('aes-256-gcm', key, iv);
  const encrypted = Buffer.concat([cipher.update(JSON.stringify(payload), 'utf8'), cipher.final()]);
  const tag = cipher.getAuthTag(); // 16-byte tag appended to match Java AES/GCM/NoPadding
  const ct = Buffer.concat([encrypted, tag]);
  return JSON.stringify({
    v: 1,
    enc: true,
    alg: 'AES-256-GCM',
    iter: PBKDF2_ITER,
    salt: salt.toString('base64'),
    iv: iv.toString('base64'),
    ct: ct.toString('base64')
  });
}

function unwrapEnvelope(raw, passphrase) {
  const env = JSON.parse(raw);
  if (!env.enc) return env.data || env;
  if (!passphrase || !String(passphrase).trim()) {
    throw new Error('Sync data is encrypted — enter your matching passphrase');
  }
  const iter = Number(env.iter || PBKDF2_ITER);
  const salt = Buffer.from(env.salt, 'base64');
  const iv = Buffer.from(env.iv, 'base64');
  const ctAndTag = Buffer.from(env.ct, 'base64');
  if (ctAndTag.length < 16) throw new Error('Corrupt encrypted sync payload');
  const ct = ctAndTag.subarray(0, ctAndTag.length - 16);
  const tag = ctAndTag.subarray(ctAndTag.length - 16);
  const key = crypto.pbkdf2Sync(String(passphrase), salt, iter, 32, 'sha256');
  try {
    const decipher = crypto.createDecipheriv('aes-256-gcm', key, iv);
    decipher.setAuthTag(tag);
    const plain = Buffer.concat([decipher.update(ct), decipher.final()]).toString('utf8');
    return JSON.parse(plain);
  } catch {
    throw new Error('Wrong encryption passphrase');
  }
}

function friendlyHttpError(code, body = '') {
  if (code === 401) return 'Invalid or expired GitHub token (401)';
  if (code === 403) return /rate limit/i.test(body) ? 'GitHub API rate limit hit (403)' : "Token needs 'gist' permission (403)";
  if (code === 404) return 'Gist ID not found or token lacks access (404)';
  return `GitHub HTTP ${code}`;
}

function httpsJsonRequest(method, urlStr, token, bodyObj = null) {
  return new Promise((resolve, reject) => {
    const u = new URL(urlStr);
    const payload = bodyObj ? JSON.stringify(bodyObj) : null;
    const req = https.request(
      {
        method,
        hostname: u.hostname,
        port: u.port || 443,
        path: u.pathname + u.search,
        timeout: 15000,
        headers: {
          Accept: 'application/vnd.github+json',
          Authorization: `Bearer ${token}`,
          'X-GitHub-Api-Version': '2022-11-28',
          'User-Agent': 'KuroShield-Windows/1.8.2',
          ...(payload
            ? {
                'Content-Type': 'application/json; charset=utf-8',
                'Content-Length': Buffer.byteLength(payload)
              }
            : {})
        }
      },
      (res) => {
        let text = '';
        res.setEncoding('utf8');
        res.on('data', (chunk) => { text += chunk; });
        res.on('end', () => resolve({ code: res.statusCode || 0, text }));
      }
    );
    req.on('error', reject);
    req.on('timeout', () => { req.destroy(); reject(new Error('Network timeout')); });
    if (payload) req.write(payload);
    req.end();
  });
}

class GistSyncEngine {
  constructor(store, hooks = {}) {
    this.store = store;
    this.configFile = path.join(store.dir, 'sync_config.json');
    this.config = this._loadConfig();
    this.statusMessage = this.config.enabled ? 'Ready to sync' : 'Not configured';
    this.isSyncing = false;
    this.suppressPushUntilMs = 0;
    this.pushTimer = null;
    this.pollTimer = null;
    this.getTabsSnapshot = hooks.getTabsSnapshot || (() => ({ tabs: store.tabs, activeTabId: null }));
    this.onApplyRemoteTabs = hooks.onApplyRemoteTabs || (() => {});
    this.onDataChanged = hooks.onDataChanged || (() => {});
    this.onStatusChanged = hooks.onStatusChanged || (() => {});
  }

  _loadConfig() {
    try {
      if (!fs.existsSync(this.configFile)) return { ...DEFAULT_SYNC_CONFIG, deviceId: 'windows-' + crypto.randomUUID().slice(0, 8) };
      const parsed = JSON.parse(fs.readFileSync(this.configFile, 'utf8'));
      return { ...DEFAULT_SYNC_CONFIG, ...parsed };
    } catch {
      return { ...DEFAULT_SYNC_CONFIG, deviceId: 'windows-' + crypto.randomUUID().slice(0, 8) };
    }
  }

  _saveConfig() {
    try {
      fs.mkdirSync(this.store.dir, { recursive: true });
      const text = JSON.stringify(this.config, null, 2);
      const tmp = this.configFile + '.tmp';
      try {
        fs.writeFileSync(tmp, text, 'utf8');
        fs.renameSync(tmp, this.configFile);
      } catch {
        try { if (fs.existsSync(tmp)) fs.unlinkSync(tmp); } catch {}
        fs.writeFileSync(this.configFile, text, 'utf8');
      }
    } catch {}
  }

  getPublicState() {
    return {
      ...this.config,
      configured: this.isConfigured(),
      statusMessage: this.statusMessage,
      isSyncing: this.isSyncing
    };
  }

  isConfigured() {
    return !!(this.config.token && this.config.token.trim() && this.config.gistId && this.config.gistId.trim());
  }

  _emitStatus(msg) {
    this.statusMessage = msg;
    try { this.onStatusChanged(this.getPublicState()); } catch {}
  }

  updateConfig(patch = {}) {
    this.config = { ...this.config, ...patch };
    const mins = Math.max(1, Math.min(120, Number(this.config.syncIntervalMinutes || DEFAULT_INTERVAL_MIN)));
    this.config.syncIntervalMinutes = mins;
    this._saveConfig();
    if (this.config.enabled && this.isConfigured()) {
      this._emitStatus(`Connected • Syncs every ${mins} min`);
      this.startPolling();
    } else {
      this.stopPolling();
      this._emitStatus(this.isConfigured() ? 'Paused' : 'Not configured');
    }
    return this.getPublicState();
  }

  _runScheduledSync() {
    if (!this.config.enabled || !this.isConfigured() || this.isSyncing) return;
    if (this.hasPendingPush) {
      this.pushNow(true)
        .then((res) => { if (res && res.ok) this.hasPendingPush = false; })
        .catch(() => {});
    } else {
      this.pullNow(true).catch(() => {});
    }
  }

  startPolling() {
    this.stopPolling();
    if (!this.config.enabled || !this.isConfigured()) return;
    const intervalMs = Math.max(1, Math.min(120, Number(this.config.syncIntervalMinutes || DEFAULT_INTERVAL_MIN))) * 60000;
    const sinceLast = Date.now() - Number(this.config.lastSyncAt || 0);
    const initialDelay = (!this.config.lastSyncAt || sinceLast >= intervalMs) ? 5000 : Math.max(5000, intervalMs - sinceLast);
    this.initialTimer = setTimeout(() => {
      this._runScheduledSync();
      this.pollTimer = setInterval(() => this._runScheduledSync(), intervalMs);
    }, initialDelay);
  }

  stopPolling() {
    if (this.initialTimer) { clearTimeout(this.initialTimer); this.initialTimer = null; }
    if (this.pollTimer) { clearInterval(this.pollTimer); this.pollTimer = null; }
  }

  schedulePush() {
    if (!this.config.enabled || !this.isConfigured() || Date.now() < this.suppressPushUntilMs) return;
    this.hasPendingPush = true;
  }

  _buildPayload() {
    const { tabs, activeTabId } = this.getTabsSnapshot();
    const publicTabs = (tabs || []).filter(t => !t.isPrivate && (t.url.startsWith('http://') || t.url.startsWith('https://')));
    const activeTab = publicTabs.find(t => t.id === activeTabId);
    const activeTabUrl = activeTab ? activeTab.url : '';

    const scrolls = {};
    if (this.config.syncScroll) {
      Object.entries(this.store.scrollPositions || {})
        .filter(([k]) => k.startsWith('http://') || k.startsWith('https://'))
        .slice(-120)
        .forEach(([k, v]) => { scrolls[k] = v; });
    }

    const bookmarks = this.config.syncBookmarks
      ? (this.store.bookmarks || [])
          .filter(b => b.url && (b.url.startsWith('http://') || b.url.startsWith('https://')))
          .slice(0, 100)
          .map(b => ({ title: b.title || '', url: b.url }))
      : [];

    const library = this.config.syncLibrary
      ? (this.store.library || [])
          .filter(m => m.sourceUrl && (m.sourceUrl.startsWith('http://') || m.sourceUrl.startsWith('https://')))
          .slice(0, 200)
          .map(m => ({
            title: m.title || '',
            sourceUrl: m.sourceUrl,
            lastReadUrl: m.lastReadUrl || m.sourceUrl,
            lastChapterTitle: m.lastChapterTitle || '',
            lastPageIndex: m.lastPageIndex || 0,
            totalPages: m.totalPages || 0,
            coverUrl: m.coverUrl || '',
            status: String(m.status || 'READING').toUpperCase(),
            isFavorite: !!m.favorite,
            chaptersRead: m.chaptersRead || 1,
            lastReadTime: m.lastReadTime || 0
          }))
      : [];

    return {
      v: 1,
      deviceId: this.config.deviceId,
      deviceName: 'Windows PC',
      updatedAt: Date.now(),
      tabs: publicTabs.slice(0, 25).map(t => ({
        url: t.url,
        title: t.title || '',
        isManga: !!t.isManga,
        scrollY: this.store.getScrollPosition(t.url) || 0,
        active: t.id === activeTabId
      })),
      activeTabUrl,
      scrollPositions: scrolls,
      bookmarks,
      library
    };
  }

  _applyRemotePayload(remote) {
    let dataChanged = false;

    if (this.config.syncScroll && remote.scrollPositions) {
      for (const [url, y] of Object.entries(remote.scrollPositions)) {
        if ((url.startsWith('http://') || url.startsWith('https://')) && Number(y) > 60) {
          this.store.setScrollPosition(url, Number(y));
        }
      }
    }

    if (this.config.syncBookmarks && Array.isArray(remote.bookmarks)) {
      const existing = new Set(this.store.bookmarks.map(b => b.url));
      let added = false;
      for (const b of remote.bookmarks) {
        if (b && b.url && b.url.startsWith('http') && !existing.has(b.url)) {
          existing.add(b.url);
          this.store.bookmarks.push({
            title: b.title || this.store.domainOf(b.url),
            url: b.url,
            badge: 'SYNCED',
            subtitle: this.store.domainOf(b.url),
            color: '#14B8A6'
          });
          added = true;
        }
      }
      if (added) { this.store.saveBookmarks(); dataChanged = true; }
    }

    if (this.config.syncLibrary && Array.isArray(remote.library)) {
      let changed = false;
      for (const m of remote.library) {
        if (!m || !m.sourceUrl || !m.sourceUrl.startsWith('http')) continue;
        const last = m.lastReadUrl || m.sourceUrl;
        const remoteTime = Number(m.lastReadTime || 0);
        const existing = this.store.library.find(e => e.sourceUrl === m.sourceUrl || e.lastReadUrl === last || e.lastReadUrl === m.sourceUrl);
        if (existing) {
          if (remoteTime > (existing.lastReadTime || 0)) {
            existing.lastReadUrl = last;
            existing.lastChapterTitle = m.lastChapterTitle || existing.lastChapterTitle;
            existing.lastPageIndex = Number(m.lastPageIndex || 0);
            existing.totalPages = Number(m.totalPages || existing.totalPages || 0);
            existing.chaptersRead = Math.max(existing.chaptersRead || 1, Number(m.chaptersRead || 1));
            existing.favorite = !!(existing.favorite || m.isFavorite);
            existing.lastReadTime = remoteTime;
            changed = true;
          }
        } else {
          this.store.library.push({
            id: Date.now().toString(36) + Math.random().toString(36).slice(2, 6),
            title: m.title || this.store.domainOf(m.sourceUrl),
            sourceUrl: m.sourceUrl,
            lastReadUrl: last,
            lastChapterTitle: m.lastChapterTitle || '',
            lastPageIndex: Number(m.lastPageIndex || 0),
            totalPages: Number(m.totalPages || 0),
            coverUrl: m.coverUrl || '',
            status: m.status === 'COMPLETED' ? 'Completed' : m.status === 'PLAN_TO_READ' ? 'Plan to Read' : m.status === 'ON_HOLD' ? 'On Hold' : 'Reading',
            favorite: !!m.isFavorite,
            chaptersRead: Number(m.chaptersRead || 1),
            lastReadTime: remoteTime || Date.now()
          });
          changed = true;
        }
      }
      if (changed) { this.store.saveLibrary(); dataChanged = true; }
    }

    if (this.config.liveMirrorTabs && Array.isArray(remote.tabs)) {
      const valid = remote.tabs.filter(t => t && t.url && (t.url.startsWith('http://') || t.url.startsWith('https://')));
      this.onApplyRemoteTabs(valid, remote.activeTabUrl || '');
    }

    if (dataChanged) this.onDataChanged();
  }

  async createSecretGist(token, passphrase = '') {
    const cleanToken = String(token || '').trim();
    if (!cleanToken) return { ok: false, error: 'Enter a GitHub token first' };
    try {
      const payload = this._buildPayload();
      const envelope = wrapEnvelope(payload, passphrase);
      const { code, text } = await httpsJsonRequest('POST', 'https://api.github.com/gists', cleanToken, {
        description: 'KuroShield Encrypted Sync (Private)',
        public: false,
        files: { [GIST_FILENAME]: { content: envelope } }
      });
      if (code < 200 || code >= 300) return { ok: false, error: friendlyHttpError(code, text) };
      const parsed = JSON.parse(text);
      if (!parsed.id) return { ok: false, error: 'GitHub did not return a Gist ID' };
      this.config.token = cleanToken;
      this.config.passphrase = passphrase || '';
      this.config.gistId = parsed.id;
      this.config.enabled = true;
      this.config.lastPushAt = Date.now();
      this.config.lastSyncAt = this.config.lastPushAt;
      this._saveConfig();
      this.startPolling();
      this._emitStatus('Created & synced!');
      return { ok: true, gistId: parsed.id, state: this.getPublicState() };
    } catch (e) {
      return { ok: false, error: e.message };
    }
  }

  _buildLocalLibraryPayload() {
    const lib = this.store.localLibrary || { series: [], progress: {} };
    const progressMap = lib.progress || {};
    const seriesOut = (lib.series || []).slice(0, 300).map((s) => {
      const prog = progressMap[s.key] || null;
      const chapters = (s.chapters || []).slice(0, 500).map((ch) => ({
        normTitle: normLibKey(ch.title),
        title: ch.title || '',
        kind: ch.kind || 'archive',
        pageCount: Number(ch.pageCount || 0)
      }));
      const rawTitle = s.title || '';
      const chBase = prog?.lastChapterTitle ? seriesBaseName(prog.lastChapterTitle) : (s.chapters?.[0]?.title ? seriesBaseName(s.chapters[0].title) : '');
      const effectiveTitle = (isGenericFolderName(rawTitle) && chBase.length >= 3) ? chBase : rawTitle;
      return {
        normKey: normLibKey(effectiveTitle),
        seriesBase: seriesBaseName(effectiveTitle),
        title: rawTitle,
        chapterCount: (s.chapters || []).length,
        chapters,
        lastChapterNorm: prog?.lastChapterTitle ? normLibKey(prog.lastChapterTitle) : '',
        lastChapterTitle: prog?.lastChapterTitle || '',
        lastPageIndex: Number(prog?.lastPageIndex || 0),
        totalPages: Number(prog?.totalPages || 0),
        lastReadAt: Number(prog?.lastReadAt || 0)
      };
    });
    return {
      v: 1,
      deviceId: this.config.deviceId,
      deviceName: 'Windows PC',
      updatedAt: Date.now(),
      series: seriesOut
    };
  }

  _buildLocalSeriesCandidates(s, ch = null) {
    const out = new Set();
    if (s?.title) {
      const st = normLibKey(s.title);
      if (st && !isGenericFolderName(st)) {
        out.add(st);
        const sb = seriesBaseName(s.title);
        if (sb && !isGenericFolderName(sb)) out.add(sb);
      }
    }
    const sampleTitle = ch?.title || s?.chapters?.[0]?.title || '';
    if (sampleTitle) {
      const tb = seriesBaseName(sampleTitle);
      if (tb.length >= 3 && !isGenericFolderName(tb)) out.add(tb);
    }
    return out;
  }

  _seriesMatchesCandidates(localCandidates, remoteCandidates) {
    for (const rc of remoteCandidates) {
      if (!rc) continue;
      for (const lc of localCandidates) {
        if (!lc) continue;
        if (lc === rc) return true;
        if (tokenSimilarity(lc, rc) >= 0.72) return true;
      }
    }
    return false;
  }

  reconcileLocalRemoteSeries() {
    const lib = this.store.localLibrary;
    if (!lib || !Array.isArray(lib.remoteSeries) || !lib.remoteSeries.length) return;
    const allLocalCands = (lib.series || []).map(s => this._buildLocalSeriesCandidates(s));
    lib.remoteSeries = lib.remoteSeries.filter((rs) => {
      if (!rs) return false;
      const rc = new Set();
      if (rs.normKey && !isGenericFolderName(rs.normKey)) rc.add(rs.normKey);
      if (rs.title) {
        const rb = seriesBaseName(rs.title);
        if (rb && !isGenericFolderName(rb)) rc.add(rb);
      }
      if (rs.lastChapterTitle) {
        const cb = seriesBaseName(rs.lastChapterTitle);
        if (cb.length >= 3 && !isGenericFolderName(cb)) rc.add(cb);
      }
      return !allLocalCands.some(lc => this._seriesMatchesCandidates(lc, rc));
    });
  }

  _stripSeriesPrefix(title, seriesCandidates) {
    let t = normLibKey(title);
    const sorted = Array.from(seriesCandidates || []).sort((a, b) => b.length - a.length);
    for (const sc of sorted) {
      if (sc.length >= 3 && t.startsWith(sc + ' ')) {
        t = t.slice(sc.length + 1).trim();
        break;
      }
    }
    return t;
  }

  _findMatchingLocalChapter(chapters, lastNorm, lastTitle, seriesCandidates = new Set()) {
    if (!chapters || !chapters.length) return null;
    const needle = lastNorm || normLibKey(lastTitle);
    if (needle) {
      const exact = chapters.find(c => normLibKey(c.title) === needle);
      if (exact) return exact;
    }
    const remoteRem = this._stripSeriesPrefix(lastTitle || lastNorm, seriesCandidates);
    if (remoteRem) {
      const remMatch = chapters.find(c => this._stripSeriesPrefix(c.title, seriesCandidates) === remoteRem);
      if (remMatch) return remMatch;
    }
    const num = extractChapterNum(remoteRem || lastTitle || lastNorm);
    if (num) {
      const matches = chapters.filter(c => extractChapterNum(this._stripSeriesPrefix(c.title, seriesCandidates) || c.title) === num);
      if (matches.length === 1) return matches[0];
      if (matches.length > 1) {
        matches.sort((a, b) => tokenSimilarity(normLibKey(b.title), needle) - tokenSimilarity(normLibKey(a.title), needle));
        return matches[0];
      }
    }
    return null;
  }

  _applyRemoteLocalLibrary(remote) {
    if (!remote || !Array.isArray(remote.series)) {
      return { updatedLocal: 0, cloudOnly: 0 };
    }
    const lib = this.store.localLibrary;
    if (!lib.progress) lib.progress = {};
    const allLocalSeries = lib.series || [];
    const flatEntries = [];
    for (const s of allLocalSeries) {
      for (const ch of (s.chapters || [])) {
        flatEntries.push({ series: s, ch, cands: this._buildLocalSeriesCandidates(s, ch) });
      }
    }

    let updatedLocal = 0;
    const cloudOnlyMap = new Map();
    for (const existing of (lib.remoteSeries || [])) {
      if (existing && existing.normKey) {
        cloudOnlyMap.set(existing.normKey, existing);
      }
    }

    for (const rs of remote.series) {
      if (!rs || !rs.title) continue;
      const rnk = rs.normKey || normLibKey(rs.title);
      const rc = new Set();
      if (rnk && !isGenericFolderName(rnk)) rc.add(rnk);
      if (rs.seriesBase && !isGenericFolderName(rs.seriesBase)) rc.add(normLibKey(rs.seriesBase));
      const tb = seriesBaseName(rs.title);
      if (tb.length >= 2 && !isGenericFolderName(tb)) rc.add(tb);
      const cb = seriesBaseName(rs.lastChapterTitle || '');
      if (cb.length >= 3 && !isGenericFolderName(cb)) rc.add(cb);

      const canonicalKey = (isGenericFolderName(rnk) && cb.length >= 3) ? cb : (rnk || normLibKey(rs.title));
      const displayTitle = (isGenericFolderName(rs.title) && cb.length >= 3)
        ? (cb.charAt(0).toUpperCase() + cb.slice(1))
        : rs.title;
      const remoteReadAt = Number(rs.lastReadAt || 0);

      // Find all matching local entries across ANY nested folder structure!
      let matchedEntries = flatEntries.filter(e => this._seriesMatchesCandidates(e.cands, rc));
      let matchedEntry = null;
      if (matchedEntries.length) {
        const ch = this._findMatchingLocalChapter(matchedEntries.map(e => e.ch), rs.lastChapterNorm, rs.lastChapterTitle, rc);
        if (ch) matchedEntry = matchedEntries.find(e => e.ch === ch) || null;
      } else if (rs.lastChapterTitle) {
        const needle = rs.lastChapterNorm || normLibKey(rs.lastChapterTitle);
        if (needle.length >= 6 && !isGenericChapterLabel(needle)) {
          const exact = flatEntries.filter(e => normLibKey(e.ch.title) === needle);
          if (exact.length === 1) matchedEntry = exact[0];
        }
        if (!matchedEntry) {
          const targetNum = extractChapterNum(rs.lastChapterTitle);
          if (targetNum && needle.length >= 6) {
            const scored = flatEntries
              .filter(e => extractChapterNum(e.ch.title) === targetNum)
              .map(e => ({ e, score: tokenSimilarity(seriesBaseName(e.ch.title), seriesBaseName(rs.lastChapterTitle)) }))
              .filter(x => x.score >= 0.72)
              .sort((a, b) => b.score - a.score);
            if (scored.length) matchedEntry = scored[0].e;
          }
        }
      }

      if (matchedEntry) {
        cloudOnlyMap.delete(canonicalKey);
        cloudOnlyMap.delete(rnk);
        const sKey = matchedEntry.series.key;
        const curProg = lib.progress[sKey] || {};
        const curReadAt = Number(curProg.lastReadAt || 0);
        if (rs.lastChapterTitle && (remoteReadAt > curReadAt || (curReadAt === 0 && remoteReadAt > 0))) {
          lib.progress[sKey] = {
            ...curProg,
            lastChapterPath: matchedEntry.ch.path,
            lastChapterTitle: matchedEntry.ch.title,
            lastPageIndex: Math.max(0, Number(rs.lastPageIndex || 0)),
            totalPages: Math.max(0, Number(rs.totalPages || curProg.totalPages || 0)),
            lastReadAt: remoteReadAt
          };
          updatedLocal++;
        }
      } else if (matchedEntries.length) {
        cloudOnlyMap.delete(canonicalKey);
        cloudOnlyMap.delete(rnk);
        const sKey = matchedEntries[0].series.key;
        const curProg = lib.progress[sKey] || {};
        if (rs.lastChapterTitle && remoteReadAt > Number(curProg.lastReadAt || 0)) {
          lib.progress[sKey] = {
            ...curProg,
            syncedMissingChapterTitle: rs.lastChapterTitle,
            syncedMissingPageIndex: Math.max(0, Number(rs.lastPageIndex || 0)),
            syncedFromDevice: remote.deviceName || 'Other device'
          };
        }
      } else {
        const prev = cloudOnlyMap.get(canonicalKey);
        if (!prev || remoteReadAt >= Number(prev.lastReadAt || 0)) {
          cloudOnlyMap.set(canonicalKey, {
            normKey: canonicalKey,
            title: displayTitle,
            chapterCount: Number(rs.chapterCount || (rs.chapters || []).length || 0),
            chapters: Array.isArray(rs.chapters) ? rs.chapters.slice(0, 500) : [],
            lastChapterTitle: rs.lastChapterTitle || '',
            lastPageIndex: Math.max(0, Number(rs.lastPageIndex || 0)),
            totalPages: Math.max(0, Number(rs.totalPages || 0)),
            lastReadAt: remoteReadAt,
            fromDevice: remote.deviceName || 'Other device'
          });
        }
      }
    }

    lib.remoteSeries = Array.from(cloudOnlyMap.values()).sort((a, b) =>
      String(a.title || '').localeCompare(String(b.title || ''), undefined, { numeric: true, sensitivity: 'base' })
    );
    lib.lastLibSyncAt = Date.now();
    this.store.saveLocalLibrary(true);
    return { updatedLocal, cloudOnly: lib.remoteSeries.length };
  }

  async pushLocalLibrary(silent = false) {
    if (!this.isConfigured()) return { ok: false, error: 'Set GitHub Token and Gist ID in Sync (⇄) first' };
    if (this.isSyncing) return { ok: true, message: 'Already syncing' };
    this.isSyncing = true;
    if (!silent) this._emitStatus('Pushing Local Library to Gist...');
    try {
      const payload = this._buildLocalLibraryPayload();
      const envelope = wrapEnvelope(payload, this.config.passphrase);
      const { code, text } = await httpsJsonRequest(
        'PATCH',
        `https://api.github.com/gists/${this.config.gistId.trim()}`,
        this.config.token.trim(),
        { files: { [LOCAL_LIB_GIST_FILENAME]: { content: envelope } } }
      );
      if (code < 200 || code >= 300) {
        const err = friendlyHttpError(code, text);
        this._emitStatus(`Error: ${err}`);
        return { ok: false, error: err };
      }
      this.store.localLibrary.lastLibSyncAt = Date.now();
      this.store.saveLocalLibrary(true);
      const totalCh = payload.series.reduce((sum, s) => sum + s.chapterCount, 0);
      const msg = `Pushed Local Library (${payload.series.length} series • ${totalCh} chapters)`;
      this._emitStatus(msg);
      return { ok: true, message: msg, state: this.getPublicState() };
    } catch (e) {
      this._emitStatus(`Sync error: ${e.message}`);
      return { ok: false, error: e.message };
    } finally {
      this.isSyncing = false;
    }
  }

  async pullLocalLibrary(silent = false) {
    if (!this.isConfigured()) return { ok: false, error: 'Set GitHub Token and Gist ID in Sync (⇄) first' };
    if (this.isSyncing) return { ok: true, message: 'Already syncing' };
    this.isSyncing = true;
    if (!silent) this._emitStatus('Pulling Local Library from Gist...');
    try {
      const { code, text } = await httpsJsonRequest(
        'GET',
        `https://api.github.com/gists/${this.config.gistId.trim()}`,
        this.config.token.trim(),
        null
      );
      if (code < 200 || code >= 300) {
        const err = friendlyHttpError(code, text);
        this._emitStatus(`Error: ${err}`);
        return { ok: false, error: err };
      }
      const gistJson = JSON.parse(text);
      const fileObj = gistJson?.files?.[LOCAL_LIB_GIST_FILENAME];
      if (!fileObj) {
        return { ok: false, error: 'No Local Library pushed to this Gist yet. Push from your other device first!' };
      }
      let raw = fileObj.content || '';
      if ((fileObj.truncated || !raw) && fileObj.raw_url) {
        const r = await httpsJsonRequest('GET', fileObj.raw_url, this.config.token.trim(), null);
        if (r.code >= 200 && r.code < 300) raw = r.text;
      }
      if (!raw) return { ok: true, message: 'Remote Local Library is empty' };
      const remote = unwrapEnvelope(raw, this.config.passphrase);
      const stats = this._applyRemoteLocalLibrary(remote);
      this.onDataChanged();
      const msg = `Synced Local Library from ${remote.deviceName || 'other device'} (${stats.updatedLocal} resumed • ${stats.cloudOnly} missing local files)`;
      this._emitStatus(msg);
      return { ok: true, message: msg, stats, state: this.getPublicState() };
    } catch (e) {
      this._emitStatus(`Sync error: ${e.message}`);
      return { ok: false, error: e.message };
    } finally {
      this.isSyncing = false;
    }
  }

  async pushNow(silent = false) {
    if (!this.isConfigured()) return { ok: false, error: 'Set GitHub Token and Gist ID first' };
    if (this.isSyncing) return { ok: true, message: 'Already syncing' };
    this.isSyncing = true;
    if (!silent) this._emitStatus('Pushing to private Gist...');
    try {
      const payload = this._buildPayload();
      const envelope = wrapEnvelope(payload, this.config.passphrase);
      const files = { [GIST_FILENAME]: { content: envelope } };
      if (this.config.syncLibrary && (this.store.localLibrary?.series || []).length > 0) {
        const libPayload = this._buildLocalLibraryPayload();
        files[LOCAL_LIB_GIST_FILENAME] = { content: wrapEnvelope(libPayload, this.config.passphrase) };
      }
      const { code, text } = await httpsJsonRequest(
        'PATCH',
        `https://api.github.com/gists/${this.config.gistId.trim()}`,
        this.config.token.trim(),
        { files }
      );
      if (code < 200 || code >= 300) {
        const err = friendlyHttpError(code, text);
        this._emitStatus(`Error: ${err}`);
        return { ok: false, error: err };
      }
      this.config.lastPushAt = Date.now();
      this.config.lastSyncAt = this.config.lastPushAt;
      if (files[LOCAL_LIB_GIST_FILENAME]) {
        this.store.localLibrary.lastLibSyncAt = this.config.lastPushAt;
        this.store.saveLocalLibrary(true);
      }
      this._saveConfig();
      this._emitStatus(`Synced (${payload.tabs.length} tabs pushed)`);
      return { ok: true, message: `Pushed ${payload.tabs.length} tabs`, state: this.getPublicState() };
    } catch (e) {
      this._emitStatus(`Sync error: ${e.message}`);
      return { ok: false, error: e.message };
    } finally {
      this.isSyncing = false;
    }
  }

  async pullNow(silent = false, force = false) {
    if (!this.isConfigured()) return { ok: false, error: 'Set GitHub Token and Gist ID first' };
    if (this.isSyncing) return { ok: true, message: 'Already syncing' };
    this.isSyncing = true;
    if (!silent) this._emitStatus('Pulling from private Gist...');
    try {
      const { code, text } = await httpsJsonRequest(
        'GET',
        `https://api.github.com/gists/${this.config.gistId.trim()}`,
        this.config.token.trim(),
        null
      );
      if (code < 200 || code >= 300) {
        const err = friendlyHttpError(code, text);
        this._emitStatus(`Error: ${err}`);
        return { ok: false, error: err };
      }
      const gistJson = JSON.parse(text);
      const fileObj = gistJson?.files?.[GIST_FILENAME];
      if (!fileObj) return { ok: false, error: `Missing ${GIST_FILENAME} in Gist` };
      let raw = fileObj.content || '';
      if ((fileObj.truncated || !raw) && fileObj.raw_url) {
        const r = await httpsJsonRequest('GET', fileObj.raw_url, this.config.token.trim(), null);
        if (r.code >= 200 && r.code < 300) raw = r.text;
      }
      if (!raw) return { ok: true, message: 'Remote Gist is empty' };
      const remote = unwrapEnvelope(raw, this.config.passphrase);
      let libMerged = false;
      if (this.config.syncLibrary && gistJson?.files?.[LOCAL_LIB_GIST_FILENAME]) {
        try {
          const libObj = gistJson.files[LOCAL_LIB_GIST_FILENAME];
          let libRaw = libObj.content || '';
          if ((libObj.truncated || !libRaw) && libObj.raw_url) {
            const lr = await httpsJsonRequest('GET', libObj.raw_url, this.config.token.trim(), null);
            if (lr.code >= 200 && lr.code < 300) libRaw = lr.text;
          }
          if (libRaw) {
            const remoteLib = unwrapEnvelope(libRaw, this.config.passphrase);
            if (force || remoteLib.deviceId !== this.config.deviceId) {
              this._applyRemoteLocalLibrary(remoteLib);
              libMerged = true;
            }
          }
        } catch {}
      }
      if (!force && remote.deviceId === this.config.deviceId) {
        this.config.lastSyncAt = Date.now();
        this._saveConfig();
        if (libMerged) this.onDataChanged();
        return { ok: true, message: libMerged ? 'Synced Local Library' : 'Up to date' };
      }
      if (!force && Number(remote.updatedAt || 0) <= Number(this.config.lastAppliedRemoteAt || 0)) {
        if (libMerged) this.onDataChanged();
        return { ok: true, message: libMerged ? 'Synced Local Library' : 'Up to date' };
      }
      this.suppressPushUntilMs = Date.now() + 3000;
      this._applyRemotePayload(remote);
      this.config.lastAppliedRemoteAt = Number(remote.updatedAt || Date.now());
      this.config.lastSyncAt = Date.now();
      this._saveConfig();
      const count = Array.isArray(remote.tabs) ? remote.tabs.length : 0;
      this._emitStatus(`Synced from ${remote.deviceName || 'Phone'} (${count} tabs)`);
      return { ok: true, message: `Synced ${count} tabs from ${remote.deviceName || 'other device'}`, state: this.getPublicState() };
    } catch (e) {
      this._emitStatus(`Sync error: ${e.message}`);
      return { ok: false, error: e.message };
    } finally {
      this.isSyncing = false;
    }
  }
}

module.exports = { GistSyncEngine, wrapEnvelope, unwrapEnvelope, GIST_FILENAME, LOCAL_LIB_GIST_FILENAME, normLibKey };
