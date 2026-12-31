const fs = require('fs');
const path = require('path');
const https = require('https');

const TRACKER_KEYWORDS = [
  'analytics', 'tracker', 'tracking', 'telemetry', 'pixel', 'hotjar', 'clarity',
  'mixpanel', 'amplitude', 'segment', 'quantserve', 'scorecardresearch', 'bluekai',
  'demdex', 'omtrdc', 'statcounter', 'histats', 'matomo', 'fullstory', 'mouseflow',
  'crazyegg', 'luckyorange', 'doubleverify', 'moatads', 'branch.io', 'adjust.com',
  'appsflyer', 'kochava', 'singular.net', 'fbevents', 'gtag', 'yandex'
];

const POPUP_KEYWORDS = [
  'popads', 'popcash', 'propeller', 'adsterra', 'exoclick', 'juicyads',
  'clickadu', 'hilltopads', 'monetag', 'galaksion', 'oclasrv', 'onclasrv',
  'popunder', 'clickunder', 'directlink', 'smartlink', 'trafficjunky',
  'trafficstars', 'plugrush', 'ad-maven', 'admaven', 'highperformanceformat',
  'profitabledisplaynetwork', 'profitablegatecpm', 'topcreativeformat',
  'effectivegatecpm', 'highcpmgate', 'highrevenuegate', 'realsrv', 'magsrv',
  'pemsrv', 'tsyndicate', 'alwingulla', 'dolohen', 'deloton', 'nap5k'
];

class AdBlockEngine {
  constructor(assetsDir, store) {
    this.assetsDir = assetsDir;
    this.store = store;
    this.blockedHosts = new Set();
    this.allowPatterns = [];
    this.blockPatterns = [];
    this.cosmeticRules = [];
    this.updatedFile = path.join(store.dir, 'updated_hosts.txt');
    this.loadSync();
  }

  get ruleCount() {
    return this.blockedHosts.size + this.blockPatterns.length + this.cosmeticRules.length;
  }

  loadSync() {
    this._loadHostsFile(path.join(this.assetsDir, 'adblock_hosts.txt'));
    this._loadHostsFile(this.updatedFile);
    this._loadPatternsFile(path.join(this.assetsDir, 'adblock_patterns.txt'));
    this._loadCosmeticFile(path.join(this.assetsDir, 'adblock_cosmetic.txt'));
  }

  _loadCosmeticFile(filePath) {
    try {
      if (!fs.existsSync(filePath)) return;
      this.cosmeticRules = fs.readFileSync(filePath, 'utf8')
        .split(/\r?\n/)
        .map(s => s.trim())
        .filter(s => s.length > 0 && !s.startsWith('//'));
    } catch {}
  }

  _loadHostsFile(filePath) {
    try {
      if (!fs.existsSync(filePath)) return;
      const lines = fs.readFileSync(filePath, 'utf8').split(/\r?\n/);
      for (const raw of lines) {
        const h = raw.trim().toLowerCase();
        if (h && !h.startsWith('#') && h.includes('.')) this.blockedHosts.add(h);
      }
    } catch {}
  }

  _loadPatternsFile(filePath) {
    try {
      if (!fs.existsSync(filePath)) return;
      const lines = fs.readFileSync(filePath, 'utf8').split(/\r?\n/);
      this.allowPatterns = [];
      this.blockPatterns = [];
      for (const raw of lines) {
        const p = raw.trim().toLowerCase();
        if (!p || p.startsWith('#')) continue;
        if (p.startsWith('@@')) this.allowPatterns.push(p.slice(2));
        else this.blockPatterns.push(p);
      }
    } catch {}
  }

  _matchesDomainSet(host, setOrArr) {
    if (!host) return false;
    const isSet = setOrArr instanceof Set;
    const has = (v) => (isSet ? setOrArr.has(v) : setOrArr.includes(v));
    let candidate = host;
    while (true) {
      if (has(candidate)) return true;
      const dot = candidate.indexOf('.');
      if (dot === -1 || dot === candidate.lastIndexOf('.')) break;
      candidate = candidate.slice(dot + 1);
    }
    return false;
  }

  shouldBlock(requestUrl, pageUrl) {
    if (!requestUrl) return { blocked: false };
    const lower = requestUrl.toLowerCase();
    if (lower.startsWith('data:') || lower.startsWith('blob:') || lower.startsWith('file:') || lower.startsWith('kuro:') || lower.startsWith('about:') || lower.startsWith('devtools:')) {
      return { blocked: false };
    }
    const site = this.store.getShieldsFor(pageUrl);
    if (!this.store.settings.globalShieldsEnabled || !site.shieldsEnabled) {
      return { blocked: false };
    }
    let reqHost = '';
    try {
      reqHost = new URL(requestUrl).hostname.toLowerCase();
      if (reqHost.startsWith('www.')) reqHost = reqHost.slice(4);
    } catch {
      return { blocked: false };
    }
    const pageHost = this.store.domainOf(pageUrl);

    if (this._matchesDomainSet(reqHost, this.store.customAllowed)) return { blocked: false };
    for (const a of this.allowPatterns) {
      if (lower.includes(a)) return { blocked: false };
    }
    if (this._matchesDomainSet(reqHost, this.store.customBlocked)) {
      return { blocked: true, reason: 'ad' };
    }

    const isSameSite = pageHost && (reqHost === pageHost || reqHost.endsWith('.' + pageHost));
    if (this._matchesDomainSet(reqHost, this.blockedHosts)) {
      if (!isSameSite || site.blockLevel === 'aggressive' || reqHost !== pageHost) {
        const isTracker = TRACKER_KEYWORDS.some(k => reqHost.includes(k) || lower.includes(k));
        return { blocked: true, reason: isTracker ? 'tracker' : 'ad' };
      }
    }

    if (!isSameSite || site.blockLevel === 'aggressive') {
      for (const p of this.blockPatterns) {
        if (lower.includes(p)) {
          const reason = POPUP_KEYWORDS.some(k => lower.includes(k))
            ? 'popup'
            : TRACKER_KEYWORDS.some(k => lower.includes(k))
              ? 'tracker'
              : 'ad';
          return { blocked: true, reason };
        }
      }
    }
    return { blocked: false };
  }

  isPopupBlocked(targetUrl, pageUrl) {
    const site = this.store.getShieldsFor(pageUrl);
    if (!this.store.settings.globalShieldsEnabled || !site.shieldsEnabled || !site.blockPopups) return false;
    const lower = (targetUrl || '').toLowerCase();
    const host = this.store.domainOf(targetUrl);
    if (this._matchesDomainSet(host, this.store.customAllowed)) return false;
    if (this._matchesDomainSet(host, this.blockedHosts)) return true;
    if (this._matchesDomainSet(host, this.store.customBlocked)) return true;
    return POPUP_KEYWORDS.some(k => lower.includes(k));
  }

  _fetchText(url) {
    return new Promise((resolve, reject) => {
      const req = https.get(url, { headers: { 'User-Agent': 'KuroShield-Desktop/1.8.2' }, timeout: 15000 }, (res) => {
        if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
          res.resume();
          return this._fetchText(res.headers.location).then(resolve, reject);
        }
        if (res.statusCode < 200 || res.statusCode >= 300) {
          res.resume();
          return reject(new Error(`HTTP ${res.statusCode}`));
        }
        let data = '';
        res.setEncoding('utf8');
        res.on('data', chunk => { data += chunk; });
        res.on('end', () => resolve(data));
      });
      req.on('error', reject);
      req.on('timeout', () => { req.destroy(); reject(new Error('timeout')); });
    });
  }

  async updateFilterLists() {
    const sources = [
      'https://pgl.yoyo.org/adservers/serverlist.php?hostformat=plain&showintro=0&mimetype=plaintext',
      'https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts'
    ];
    const collected = new Set();
    for (const url of sources) {
      try {
        const text = await this._fetchText(url);
        for (const raw of text.split(/\r?\n/)) {
          const line = raw.trim().toLowerCase();
          if (!line || line.startsWith('#')) continue;
          let host = '';
          if (line.startsWith('0.0.0.0 ')) host = line.slice(8).split(/\s|#/)[0];
          else if (line.startsWith('127.0.0.1 ')) host = line.slice(10).split(/\s|#/)[0];
          else if (!line.includes(' ')) host = line;
          if (host && host.includes('.') && host !== 'localhost' && !host.startsWith('0.0.0.0')) {
            collected.add(host);
          }
        }
      } catch {}
    }
    if (!collected.size) throw new Error('Could not reach filter list servers');
    const capped = Array.from(collected).slice(0, 50000);
    fs.writeFileSync(this.updatedFile, capped.join('\n'), 'utf8');
    capped.forEach(h => this.blockedHosts.add(h));
    this.store.settings.lastFilterUpdate = Date.now();
    this.store.saveSettings();
    return this.ruleCount;
  }

  formatSavedData(totalBlocked) {
    const kb = totalBlocked * 42;
    if (kb < 1024) return `${kb} KB`;
    if (kb < 1024 * 1024) return `${(kb / 1024).toFixed(1)} MB`;
    return `${(kb / (1024 * 1024)).toFixed(2)} GB`;
  }
}

module.exports = { AdBlockEngine };
