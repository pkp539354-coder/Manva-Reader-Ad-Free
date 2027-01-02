const { app, BrowserWindow, WebContentsView, ipcMain, session, dialog, shell } = require('electron');
const path = require('path');
const fs = require('fs');
const crypto = require('crypto');
const { LocalStore, HOME_URL, READER_URL } = require('./store');
const isInternalUrl = (u) => !u || u === HOME_URL || u === READER_URL || String(u).startsWith('kuro://');
const { AdBlockEngine } = require('./adblock');
const { GistSyncEngine } = require('./syncEngine');
const { openLocalArchive, openLocalFolder, openLocalChapter, preExtractArchive } = require('./comicArchive');
const { scanLocalLibrary } = require('./localLibrary');

// Safe GPU / sandbox flags for Windows 10/11 portable & unsigned builds
app.commandLine.appendSwitch('disable-gpu-sandbox');
app.commandLine.appendSwitch('disable-background-timer-throttling');

let crashLogPath = '';
let startMarkerPath = '';
function logCrash(label, err) {
  try {
    if (!crashLogPath) crashLogPath = path.join(app.getPath('userData'), 'crash.log');
    fs.mkdirSync(path.dirname(crashLogPath), { recursive: true });
    const msg = `[${new Date().toISOString()}] ${label}: ${err?.stack || err}\n`;
    fs.appendFileSync(crashLogPath, msg, 'utf8');
  } catch {}
}

function clearStartMarker() {
  try {
    if (startMarkerPath && fs.existsSync(startMarkerPath)) fs.unlinkSync(startMarkerPath);
  } catch {}
}

process.on('uncaughtException', (err) => {
  logCrash('uncaughtException', err);
});
process.on('unhandledRejection', (err) => {
  logCrash('unhandledRejection', err);
});

const CHROME_HEIGHT = 86;
const SEARCH_URLS = {
  brave: 'https://search.brave.com/search?q=',
  duckduckgo: 'https://duckduckgo.com/?q=',
  google: 'https://www.google.com/search?q=',
  bing: 'https://www.bing.com/search?q='
};

let mainWin = null;
let store = null;
let adBlock = null;
let syncEngine = null;
const views = new Map(); // tabId -> WebContentsView
const wcIdToTabId = new Map(); // webContents.id -> tabId (O(1) lookup for webRequest!)
const tabStats = new Map(); // tabId -> { ads, trackers, popups, upgraded }
const tabMeta = new Map(); // tabId -> { canBack, canForward, loading }
let activeTabId = null;
let isFullscreen = false;
let overlayActive = false;
let privateSessionConfigured = false;
let lastCornerRevealAt = 0;
let emitTimer = null;
let uiReady = false;
let lastCaptureMs = 0;

function safeWC(view) {
  try {
    if (!view || !view.webContents || view.webContents.isDestroyed()) return null;
    return view.webContents;
  } catch {
    return null;
  }
}

function sendUI(channel, payload) {
  try {
    if (mainWin && !mainWin.isDestroyed() && mainWin.webContents && !mainWin.webContents.isDestroyed()) {
      mainWin.webContents.send(channel, payload);
    }
  } catch (e) {
    logCrash('sendUI', e);
  }
}

function getSearchUrl(input) {
  const raw = String(input || '').trim();
  if (!raw) return HOME_URL;
  if (raw.startsWith('http://') || raw.startsWith('https://') || raw.startsWith('file://') || raw.startsWith('kuro://')) {
    return raw;
  }
  if (/^[a-z0-9-]+(\.[a-z0-9-]+)+([/:?#].*)?$/i.test(raw) && !raw.includes(' ')) {
    return 'https://' + raw;
  }
  const base = SEARCH_URLS[store.settings.searchEngine] || SEARCH_URLS.brave;
  return base + encodeURIComponent(raw);
}

function getTab(id) {
  return store.tabs.find(t => t.id === id) || null;
}

function getActiveTab() {
  return getTab(activeTabId) || store.tabs[0] || null;
}

function getActiveView() {
  return activeTabId ? (views.get(activeTabId) || null) : null;
}

function statsFor(id) {
  if (!tabStats.has(id)) tabStats.set(id, { ads: 0, trackers: 0, popups: 0, upgraded: 0 });
  return tabStats.get(id);
}

function buildState() {
  const tabs = store.tabs.map(t => ({
    ...t,
    stats: statsFor(t.id),
    meta: tabMeta.get(t.id) || { canBack: false, canForward: false, loading: false }
  }));
  return {
    tabs,
    activeTabId,
    isFullscreen,
    settings: store.settings,
    bookmarks: store.bookmarks,
    library: store.library,
    localLibrary: store.localLibrary,
    history: store.history.slice(0, 150),
    closedTabsCount: store.closedTabs.length,
    ruleCount: adBlock.ruleCount,
    savedData: adBlock.formatSavedData(
      store.settings.totalAdsBlocked + store.settings.totalTrackersBlocked + store.settings.totalPopupsBlocked
    ),
    dataDir: store.dir,
    syncState: syncEngine ? syncEngine.getPublicState() : null
  };
}

function applyRemoteTabs(remoteTabs, activeUrl) {
  try {
    if (!mainWin || mainWin.isDestroyed() || !Array.isArray(remoteTabs) || !remoteTabs.length) return;
    const privateTabs = store.tabs.filter(t => t.isPrivate || t.url === READER_URL);
    const existingPublic = store.tabs.filter(t => !t.isPrivate && !isInternalUrl(t.url));
    const pool = [...existingPublic];
    const keptIds = new Set();
    const nextPublic = [];
    let targetActiveId = null;

    for (const rt of remoteTabs) {
      if (!rt || !rt.url) continue;
      const idx = pool.findIndex(t => t.url === rt.url);
      let tab;
      if (idx >= 0) {
        tab = pool.splice(idx, 1)[0];
        if (rt.title) tab.title = rt.title;
        if (rt.isManga) tab.isManga = true;
      } else {
        tab = createTab(rt.url, false, false);
        if (tab && rt.title) tab.title = rt.title;
        if (tab && rt.isManga) tab.isManga = true;
        // createTab pushed onto store.tabs; pull it out cleanly for ordered rebuild
        store.tabs = store.tabs.filter(t => t.id !== tab.id);
      }
      if (tab) {
        keptIds.add(tab.id);
        nextPublic.push(tab);
        if (rt.active || (activeUrl && rt.url === activeUrl)) targetActiveId = tab.id;
      }
    }

    // Safely remove public tabs closed on the other device
    for (const old of existingPublic) {
      if (!keptIds.has(old.id)) {
        const v = views.get(old.id);
        views.delete(old.id);
        tabStats.delete(old.id);
        tabMeta.delete(old.id);
        if (v) {
          const wc = safeWC(v);
          if (wc) wcIdToTabId.delete(wc.id);
          try { if (!mainWin.isDestroyed()) mainWin.contentView.removeChildView(v); } catch {}
          setImmediate(() => { try { if (wc && !wc.isDestroyed()) wc.close(); } catch {} });
        }
      }
    }

    store.tabs = [...nextPublic, ...privateTabs];
    store.saveTabs();

    const currentlyPrivate = privateTabs.some(t => t.id === activeTabId);
    if (!currentlyPrivate) {
      activeTabId = targetActiveId || (nextPublic[0] ? nextPublic[0].id : activeTabId);
    }
    layoutActiveView();
    scheduleEmitState(true);
    sendUI('toast', `Synced ${remoteTabs.length} tabs from Phone`);
  } catch (e) {
    logCrash('applyRemoteTabs', e);
  }
}

// Debounced emitState prevents the 500x/sec webRequest IPC storm that caused crashes on Windows!
function scheduleEmitState(immediate = false) {
  if (!uiReady || !mainWin || mainWin.isDestroyed()) return;
  if (immediate) {
    clearTimeout(emitTimer);
    emitTimer = null;
    sendUI('state:updated', buildState());
    return;
  }
  if (emitTimer) return;
  emitTimer = setTimeout(() => {
    emitTimer = null;
    if (uiReady && mainWin && !mainWin.isDestroyed()) {
      sendUI('state:updated', buildState());
    }
  }, 180);
}

function layoutActiveView() {
  try {
    if (!mainWin || mainWin.isDestroyed()) return;
    const tab = getActiveTab();
    const bounds = mainWin.getContentBounds();
    const top = isFullscreen ? 0 : CHROME_HEIGHT;

    for (const [id, v] of views.entries()) {
      if (!safeWC(v)) continue;
      const shouldShow = !overlayActive && tab && id === tab.id && !isInternalUrl(tab.url);
      if (shouldShow) {
        v.setVisible(true);
        v.setBounds({
          x: 0,
          y: top,
          width: Math.max(100, bounds.width),
          height: Math.max(100, bounds.height - top)
        });
      } else {
        v.setVisible(false);
      }
    }
  } catch (e) {
    logCrash('layoutActiveView', e);
  }
}

function pushConfigToView(view, tabUrl, includeCosmeticBundle = false) {
  const wc = safeWC(view);
  if (!wc) return;
  try {
    const site = store.getShieldsFor(tabUrl);
    if (includeCosmeticBundle) {
      wc.send('page:initCosmetic', adBlock.cosmeticRules || []);
    }
    wc.send('page:applyConfig', {
      ...store.settings,
      cosmeticFiltering: store.settings.globalShieldsEnabled && site.shieldsEnabled && site.cosmeticFiltering,
      antiAdblockDefuse: store.settings.globalShieldsEnabled && site.shieldsEnabled && site.antiAdblockDefuse,
      blockPopups: store.settings.globalShieldsEnabled && site.shieldsEnabled && site.blockPopups,
      customHideSelectors: site.customHideSelectors || []
    });
  } catch (e) {
    logCrash('pushConfigToView', e);
  }
}

function pushConfigToAllViews() {
  for (const t of store.tabs) {
    const v = views.get(t.id);
    if (v) pushConfigToView(v, t.url, false);
  }
}

function configureShieldsOnSession(sess, isPrivate = false) {
  try {
    sess.webRequest.onBeforeRequest((details, callback) => {
      try {
        if (!details || details.resourceType === 'mainFrame' || !details.url) {
          return callback({ cancel: false });
        }
        const res = adBlock.shouldBlock(details.url, details.referrer || '');
        if (res.blocked) {
          const tid = wcIdToTabId.get(details.webContentsId);
          if (tid) {
            const st = statsFor(tid);
            if (res.reason === 'tracker') { st.trackers++; store.settings.totalTrackersBlocked++; }
            else if (res.reason === 'popup') { st.popups++; store.settings.totalPopupsBlocked++; }
            else { st.ads++; store.settings.totalAdsBlocked++; }
            store.saveSettings();
            scheduleEmitState(false);
          }
          return callback({ cancel: true });
        }
      } catch (e) {
        logCrash('onBeforeRequest', e);
      }
      return callback({ cancel: false });
    });

    if (isPrivate) {
      sess.setPermissionRequestHandler((_wc, _perm, cb) => cb(false));
    }
  } catch (e) {
    logCrash('configureShieldsOnSession', e);
  }
}

function createTab(url = HOME_URL, isPrivate = false, switchTo = true) {
  if (!mainWin || mainWin.isDestroyed()) return null;
  const id = crypto.randomUUID();
  const safeUrl = String(url || HOME_URL);
  const tab = {
    id,
    url: safeUrl,
    title: safeUrl === HOME_URL ? (isPrivate ? 'Private Tab' : 'New Tab') : safeUrl,
    isPrivate: !!isPrivate,
    isManga: false
  };
  store.tabs.push(tab);
  tabMeta.set(id, { canBack: false, canForward: false, loading: false });

  if (isPrivate && !privateSessionConfigured) {
    privateSessionConfigured = true;
    configureShieldsOnSession(session.fromPartition('kuro-private'), true);
  }

  let view;
  try {
    view = new WebContentsView({
      webPreferences: {
        preload: path.join(__dirname, '..', 'preload', 'page-preload.js'),
        contextIsolation: false,
        nodeIntegration: false,
        sandbox: false,
        spellcheck: false,
        partition: isPrivate ? 'kuro-private' : undefined
      }
    });
    view.setBackgroundColor('#0e0e13');
    mainWin.contentView.addChildView(view);
  } catch (e) {
    logCrash('createTab.view', e);
    return tab;
  }

  const wc = view.webContents;
  views.set(id, view);
  wcIdToTabId.set(wc.id, id);

  wc.on('render-process-gone', (_e, details) => {
    logCrash('render-process-gone', JSON.stringify(details));
    if (details.reason !== 'clean-exit') {
      sendUI('toast', 'Tab recovered from crash — reloading');
      try { if (!wc.isDestroyed() && tab.url !== HOME_URL) wc.loadURL(tab.url).catch(() => {}); } catch {}
    }
  });

  wc.setWindowOpenHandler(({ url: targetUrl }) => {
    try {
      if (adBlock.isPopupBlocked(targetUrl, tab.url)) {
        const st = statsFor(id);
        st.popups++;
        store.settings.totalPopupsBlocked++;
        store.saveSettings();
        scheduleEmitState(false);
        return { action: 'deny' };
      }
      if (targetUrl && (targetUrl.startsWith('http://') || targetUrl.startsWith('https://'))) {
        createTab(targetUrl, tab.isPrivate, true);
      }
    } catch (e) {
      logCrash('setWindowOpenHandler', e);
    }
    return { action: 'deny' };
  });

  wc.on('will-navigate', (e, targetUrl) => {
    try {
      const site = store.getShieldsFor(targetUrl);
      if (targetUrl.startsWith('http://') && store.settings.globalShieldsEnabled && site.shieldsEnabled && site.upgradeHttps) {
        const h = new URL(targetUrl).hostname;
        if (h !== 'localhost' && !h.startsWith('127.') && !h.startsWith('192.168.')) {
          e.preventDefault();
          statsFor(id).upgraded++;
          store.settings.totalHttpsUpgrades++;
          wc.loadURL(targetUrl.replace(/^http:\/\//i, 'https://')).catch(() => {});
        }
      }
    } catch {}
  });

  const HIDE_SCROLLBARS_CSS = `
    html, body, * {
      scrollbar-width: none !important;
      -ms-overflow-style: none !important;
    }
    html::-webkit-scrollbar,
    body::-webkit-scrollbar,
    *::-webkit-scrollbar,
    ::-webkit-scrollbar {
      display: none !important;
      width: 0px !important;
      height: 0px !important;
      background: transparent !important;
    }
  `;
  const applyHiddenScrollbars = () => {
    try {
      if (!wc.isDestroyed()) {
        wc.insertCSS(HIDE_SCROLLBARS_CSS, { cssOrigin: 'user' }).catch(() => {});
      }
    } catch {}
  };
  wc.on('dom-ready', applyHiddenScrollbars);

  wc.on('did-start-loading', () => {
    const m = tabMeta.get(id) || {};
    m.loading = true;
    tabMeta.set(id, m);
    scheduleEmitState(false);
  });

  wc.on('did-stop-loading', () => {
    if (wc.isDestroyed()) return;
    const m = tabMeta.get(id) || {};
    m.loading = false;
    m.canBack = wc.navigationHistory ? wc.navigationHistory.canGoBack() : wc.canGoBack();
    m.canForward = wc.navigationHistory ? wc.navigationHistory.canGoForward() : wc.canGoForward();
    tabMeta.set(id, m);
    applyHiddenScrollbars();
    pushConfigToView(view, tab.url, true);
    scheduleEmitState(false);
  });

  wc.on('did-fail-load', (_e, code, desc, validatedUrl, isMainFrame) => {
    if (isMainFrame && code !== -3) { // -3 is ERR_ABORTED (normal on redirect/stop)
      logCrash('did-fail-load', `${code} ${desc} ${validatedUrl}`);
    }
  });

  wc.on('page-title-updated', (_e, title) => {
    if (tab.url !== HOME_URL && title) {
      tab.title = title;
      if (!tab.isPrivate) store.saveTabs();
      scheduleEmitState(false);
    }
  });

  const onNav = (_e, navUrl) => {
    if (!navUrl || navUrl.startsWith('about:blank') || wc.isDestroyed()) return;
    if (navUrl !== tab.url) {
      tabStats.set(id, { ads: 0, trackers: 0, popups: 0, upgraded: 0 });
    }
    tab.url = navUrl;
    const m = tabMeta.get(id) || {};
    m.canBack = wc.navigationHistory ? wc.navigationHistory.canGoBack() : wc.canGoBack();
    m.canForward = wc.navigationHistory ? wc.navigationHistory.canGoForward() : wc.canGoForward();
    tabMeta.set(id, m);
    if (!tab.isPrivate) {
      store.addHistory(navUrl, tab.title || navUrl, tab.isManga);
      store.saveTabs();
      syncEngine?.schedulePush();
    }
    applyHiddenScrollbars();
    pushConfigToView(view, navUrl, false);
    scheduleEmitState(false);
  };
  wc.on('did-navigate', onNav);
  wc.on('did-navigate-in-page', onNav);

  wc.on('found-in-page', (_e, result) => sendUI('find:result', result));

  if (!isInternalUrl(tab.url) && (tab.url.startsWith('http://') || tab.url.startsWith('https://') || tab.url.startsWith('file://'))) {
    wc.loadURL(tab.url).catch(() => {});
  }
  if (!isPrivate && tab.url !== READER_URL) store.saveTabs();
  if (switchTo) {
    activeTabId = id;
    layoutActiveView();
  }
  scheduleEmitState(true);
  return tab;
}

function openReaderInTab(chapter, reuseActiveReader = false) {
  const shortTitle = chapter.mangaTitle
    ? `📖 ${chapter.mangaTitle}`
    : '📖 Reader';
  let tab = (reuseActiveReader && getActiveTab()?.url === READER_URL) ? getActiveTab() : null;
  if (!tab) {
    tab = createTab(READER_URL, false, false);
  }
  tab.title = shortTitle;
  tab.isManga = true;
  activeTabId = tab.id;
  overlayActive = false;
  sendUI('reader:open', { ...chapter, tabId: tab.id });
  layoutActiveView();
  scheduleEmitState(true);
  return tab;
}

function selectTab(id) {
  const tab = getTab(id);
  if (!tab) return;
  activeTabId = id;
  const v = views.get(id);
  const wc = safeWC(v);
  if (wc && !isInternalUrl(tab.url) && wc.getURL() === '') {
    wc.loadURL(tab.url).catch(() => {});
  }
  layoutActiveView();
  scheduleEmitState(true);
  if (!tab.isPrivate && tab.url !== READER_URL) syncEngine?.schedulePush();
}

function closeTab(id) {
  const idx = store.tabs.findIndex(t => t.id === id);
  if (idx === -1) return;
  const [removed] = store.tabs.splice(idx, 1);
  if (!removed.isPrivate && removed.url !== READER_URL) {
    store.closedTabs.unshift({ url: removed.url, title: removed.title });
    store.saveClosedTabs();
  }
  const v = views.get(id);
  views.delete(id);
  tabStats.delete(id);
  tabMeta.delete(id);
  if (v) {
    const wc = safeWC(v);
    if (wc) wcIdToTabId.delete(wc.id);
    try {
      if (mainWin && !mainWin.isDestroyed()) mainWin.contentView.removeChildView(v);
    } catch {}
    setImmediate(() => {
      try { if (wc && !wc.isDestroyed()) wc.close(); } catch {}
    });
  }
  store.saveTabs();

  if (store.tabs.length === 0) {
    createTab(HOME_URL, false, true);
    return;
  }
  if (activeTabId === id) {
    activeTabId = store.tabs[Math.min(idx, store.tabs.length - 1)].id;
  }
  layoutActiveView();
  scheduleEmitState(true);
  if (!removed.isPrivate && removed.url !== READER_URL) syncEngine?.schedulePush();
}

function setFullscreenState(force) {
  if (!mainWin || mainWin.isDestroyed()) return;
  isFullscreen = typeof force === 'boolean' ? force : !isFullscreen;
  try { mainWin.setFullScreen(isFullscreen); } catch {}
  layoutActiveView();
  sendUI('fullscreen:changed', isFullscreen);
  if (isFullscreen) {
    sendUI('toast', 'Fullscreen locked • Press F11 or Esc to exit');
  }
  scheduleEmitState(true);
}

function setupIpc() {
  ipcMain.handle('app:getState', () => {
    uiReady = true;
    return buildState();
  });
  ipcMain.handle('tab:create', (_e, { url, isPrivate }) => createTab(url || HOME_URL, !!isPrivate, true));
  ipcMain.handle('tab:select', (_e, id) => { selectTab(id); });
  ipcMain.handle('tab:close', (_e, id) => { closeTab(id); });
  ipcMain.handle('tab:undoClose', () => {
    const item = store.closedTabs.shift();
    if (item) { store.saveClosedTabs(); createTab(item.url || HOME_URL, false, true); }
  });
  ipcMain.handle('tab:navigate', (_e, input) => {
    const tab = getActiveTab();
    if (!tab) return;
    const url = getSearchUrl(input);
    tab.url = url;
    if (url === HOME_URL) tab.title = tab.isPrivate ? 'Private Tab' : 'New Tab';
    else {
      const wc = safeWC(views.get(tab.id));
      if (wc) wc.loadURL(url).catch(() => {});
    }
    if (!tab.isPrivate) store.saveTabs();
    layoutActiveView();
    scheduleEmitState(true);
  });
  ipcMain.handle('tab:back', () => {
    const wc = safeWC(getActiveView());
    if (!wc) return;
    const canBack = wc.navigationHistory ? wc.navigationHistory.canGoBack() : wc.canGoBack();
    if (canBack) wc.goBack();
    else {
      const tab = getActiveTab();
      if (tab && tab.url !== HOME_URL) { tab.url = HOME_URL; tab.title = 'New Tab'; layoutActiveView(); scheduleEmitState(true); }
    }
  });
  ipcMain.handle('tab:forward', () => {
    const wc = safeWC(getActiveView());
    if (!wc) return;
    const canFwd = wc.navigationHistory ? wc.navigationHistory.canGoForward() : wc.canGoForward();
    if (canFwd) wc.goForward();
  });
  ipcMain.handle('tab:reload', () => { safeWC(getActiveView())?.reload(); });
  ipcMain.handle('tab:stop', () => { safeWC(getActiveView())?.stop(); });
  ipcMain.handle('tab:find', (_e, { text, opts }) => {
    const wc = safeWC(getActiveView());
    if (wc && text) wc.findInPage(text, opts || {});
  });
  ipcMain.handle('tab:stopFind', () => { safeWC(getActiveView())?.stopFindInPage('clearSelection'); });

  ipcMain.handle('shields:get', (_e, url) => store.getShieldsFor(url || getActiveTab()?.url || ''));
  ipcMain.handle('shields:update', (_e, { domain, patch }) => {
    const res = store.updateSiteShield(domain, patch);
    pushConfigToAllViews();
    scheduleEmitState(true);
    return res;
  });
  ipcMain.handle('shields:zapper', () => { safeWC(getActiveView())?.send('page:enableZapper'); });
  ipcMain.handle('shields:undoZap', (_e, url) => {
    const targetUrl = url || getActiveTab()?.url || '';
    const res = store.undoZappedSelector(targetUrl);
    if (res.selector) {
      pushConfigToAllViews();
      safeWC(getActiveView())?.send('page:unhideSelector', res.selector);
      sendUI('toast', `Restored element: ${res.selector.slice(0, 48)}`);
      scheduleEmitState(true);
    }
    return res;
  });
  ipcMain.handle('shields:removeZap', (_e, { url, selector }) => {
    const targetUrl = url || getActiveTab()?.url || '';
    const remaining = store.removeZappedSelector(targetUrl, selector);
    pushConfigToAllViews();
    safeWC(getActiveView())?.send('page:unhideSelector', selector);
    sendUI('toast', 'Restored zapped element');
    scheduleEmitState(true);
    return { remaining };
  });
  ipcMain.handle('shields:clearZaps', (_e, url) => {
    const targetUrl = url || getActiveTab()?.url || '';
    const count = store.clearZappedSelectors(targetUrl);
    pushConfigToAllViews();
    safeWC(getActiveView())?.send('page:unhideAllZapped');
    sendUI('toast', count > 0 ? `Restored ${count} zapped element(s)` : 'No zapped elements to restore');
    scheduleEmitState(true);
    return { count };
  });
  ipcMain.handle('shields:updateLists', async () => {
    try {
      const count = await adBlock.updateFilterLists();
      scheduleEmitState(true);
      return { ok: true, count };
    } catch (err) {
      return { ok: false, error: err.message };
    }
  });
  ipcMain.handle('page:deepClean', () => { safeWC(getActiveView())?.send('page:deepClean'); });

  ipcMain.handle('settings:update', (_e, patch) => {
    if (patch && patch.shortcuts) {
      const mergedShortcuts = { ...(store.settings.shortcuts || {}), ...patch.shortcuts };
      const { shortcuts, ...rest } = patch;
      store.settings = { ...store.settings, ...rest, shortcuts: mergedShortcuts };
    } else {
      store.settings = { ...store.settings, ...patch };
    }
    store.saveSettings();
    pushConfigToAllViews();
    scheduleEmitState(true);
    return store.settings;
  });
  ipcMain.handle('settings:resetImage', () => {
    Object.assign(store.settings, {
      imgBrightness: 100, imgContrast: 100, imgSaturation: 100,
      imgSepia: 0, imgWarmth: 0, imgDimmer: 0, imgInvert: false, imgSharpen: false
    });
    store.saveSettings();
    pushConfigToAllViews();
    scheduleEmitState(true);
    return store.settings;
  });
  ipcMain.handle('page:toggleAutoScroll', () => { safeWC(getActiveView())?.send('page:toggleAutoScroll'); });
  ipcMain.handle('page:toggleLoupe', () => { safeWC(getActiveView())?.send('page:toggleLoupe'); });
  ipcMain.handle('page:zoom', (_e, delta) => {
    const wc = safeWC(getActiveView());
    if (!wc) return 1;
    const next = Math.max(0.4, Math.min(3.0, Math.round((wc.getZoomFactor() + delta) * 100) / 100));
    wc.setZoomFactor(next);
    sendUI('toast', `Zoom: ${Math.round(next * 100)}%`);
    return next;
  });
  ipcMain.handle('page:zoomReset', () => {
    const wc = safeWC(getActiveView());
    if (wc) wc.setZoomFactor(1.0);
    sendUI('toast', 'Zoom: 100%');
    return 1;
  });
  ipcMain.on('page:zoomStep', (e, delta) => {
    try {
      const wc = e.sender;
      if (!wc || wc.isDestroyed()) return;
      const step = Number(delta);
      if (!Number.isFinite(step) || step === 0) return;
      const next = Math.max(0.4, Math.min(3.0, Math.round((wc.getZoomFactor() + step) * 100) / 100));
      wc.setZoomFactor(next);
      sendUI('toast', `Zoom: ${Math.round(next * 100)}%`);
    } catch {}
  });
  ipcMain.on('page:zoomReset', (e) => {
    try {
      const wc = e.sender;
      if (!wc || wc.isDestroyed()) return;
      wc.setZoomFactor(1.0);
      sendUI('toast', 'Zoom: 100%');
    } catch {}
  });
  ipcMain.handle('page:jumpChapter', (_e, dir) => { safeWC(getActiveView())?.send('page:jumpChapter', dir); });
  ipcMain.handle('window:toggleFullscreen', (_e, force) => setFullscreenState(force));
  ipcMain.handle('window:setOverlayActive', (_e, active) => { overlayActive = !!active; layoutActiveView(); });

  ipcMain.handle('loupe:capturePage', async (event) => {
    const now = Date.now();
    if (now - lastCaptureMs < 140) return '';
    lastCaptureMs = now;
    try {
      if (event.sender.isDestroyed() || event.sender.isLoading()) return '';
      const img = await event.sender.capturePage();
      return img.isEmpty() ? '' : img.toDataURL();
    } catch {
      return '';
    }
  });

  ipcMain.handle('reader:extract', () => {
    const wc = safeWC(getActiveView());
    if (!wc || getActiveTab()?.url === HOME_URL) {
      sendUI('toast', 'Open a manga chapter webpage first (or press Ctrl+O for local CBZ/ZIP)');
      return;
    }
    wc.send('page:extractChapter');
  });
  ipcMain.handle('comic:openArchive', async () => {
    const res = await dialog.showOpenDialog(mainWin, {
      title: 'Open Local Manga / Comic Archive',
      filters: [{ name: 'Comic Archives (CBZ / ZIP)', extensions: ['cbz', 'zip'] }],
      properties: ['openFile']
    });
    if (res.canceled || !res.filePaths.length) return { ok: false };
    try {
      const chapter = await openLocalArchive(res.filePaths[0]);
      openReaderInTab(chapter, false);
      return { ok: true };
    } catch (e) { sendUI('toast', e.message); return { ok: false, error: e.message }; }
  });
  ipcMain.handle('comic:openFolder', async () => {
    const res = await dialog.showOpenDialog(mainWin, {
      title: 'Open Local Manga Image Folder',
      properties: ['openDirectory']
    });
    if (res.canceled || !res.filePaths.length) return { ok: false };
    try {
      const chapter = openLocalFolder(res.filePaths[0]);
      openReaderInTab(chapter, false);
      return { ok: true };
    } catch (e) { sendUI('toast', e.message); return { ok: false, error: e.message }; }
  });

  const runLocalLibraryScan = () => {
    const scanned = scanLocalLibrary(store.localLibrary.roots, store.localCoversDir);
    store.localLibrary.series = scanned.series;
    store.localLibrary.scannedAt = scanned.scannedAt;
    if (syncEngine && typeof syncEngine.reconcileLocalRemoteSeries === 'function') {
      syncEngine.reconcileLocalRemoteSeries();
    }
    store.saveLocalLibrary(true);
    scheduleEmitState(true);
    return scanned;
  };

  const openMappedChapter = async (seriesKey, chapterPath) => {
    const s = (store.localLibrary.series || []).find(x => x.key === seriesKey);
    if (!s || !Array.isArray(s.chapters) || !s.chapters.length) {
      throw new Error('Series not found in Local Library. Try clicking Rescan.');
    }
    const idx = s.chapters.findIndex(c => c.path === chapterPath);
    if (idx < 0) throw new Error('Chapter not found. Try clicking Rescan.');
    const ch = s.chapters[idx];
    const prev = idx > 0 ? s.chapters[idx - 1] : null;
    const next = idx < s.chapters.length - 1 ? s.chapters[idx + 1] : null;
    const prog = store.localLibrary.progress?.[seriesKey];
    const initialPageIndex = (prog && prog.lastChapterPath === ch.path) ? (prog.lastPageIndex || 0) : 0;

    const payload = await openLocalChapter(ch.path, ch.kind, {
      seriesKey: s.key,
      seriesTitle: s.title,
      chapterTitle: `${ch.title}  (${idx + 1} / ${s.chapters.length})`,
      chapterIndex: idx,
      totalChapters: s.chapters.length,
      prevChapter: prev ? { seriesKey: s.key, path: prev.path, title: prev.title, kind: prev.kind } : null,
      nextChapter: next ? { seriesKey: s.key, path: next.path, title: next.title, kind: next.kind } : null,
      initialPageIndex
    });

    // Record as current default chapter for this series immediately
    if (!store.localLibrary.progress) store.localLibrary.progress = {};
    const prevSeriesProg = store.localLibrary.progress[seriesKey] || {};
    store.localLibrary.progress[seriesKey] = {
      ...prevSeriesProg,
      lastChapterPath: ch.path,
      lastChapterTitle: ch.title,
      lastPageIndex: Math.min(initialPageIndex, Math.max(0, payload.imageUrls.length - 1)),
      totalPages: payload.imageUrls.length,
      lastReadAt: Date.now()
    };
    store.saveLocalLibrary(true);

    openReaderInTab(payload, true);

    // Pre-extract next archive chapter quietly in background for instant Next Chapter!
    if (next && next.kind === 'archive') {
      setTimeout(() => preExtractArchive(next.path), 450);
    }
    return { ok: true };
  };

  ipcMain.handle('localLib:addRoot', async () => {
    const res = await dialog.showOpenDialog(mainWin, {
      title: 'Map Manga / Manhwa Library Folder (YACReader / Koodo Style)',
      properties: ['openDirectory']
    });
    if (res.canceled || !res.filePaths.length) return { ok: false };
    const chosen = path.resolve(res.filePaths[0]);
    if (!store.localLibrary.roots.some(r => path.resolve(r).toLowerCase() === chosen.toLowerCase())) {
      store.localLibrary.roots.push(chosen);
    }
    const scanned = runLocalLibraryScan();
    sendUI('toast', `Library mapped! Found ${scanned.seriesCount} series (${scanned.chapterCount} chapters)`);
    return { ok: true, scanned };
  });

  ipcMain.handle('localLib:removeRoot', (_e, rootPath) => {
    const target = path.resolve(String(rootPath || '')).toLowerCase();
    store.localLibrary.roots = store.localLibrary.roots.filter(r => path.resolve(r).toLowerCase() !== target);
    const scanned = runLocalLibraryScan();
    sendUI('toast', 'Library folder unmapped (your files were NOT deleted)');
    return { ok: true, scanned };
  });

  ipcMain.handle('localLib:rescan', () => {
    const scanned = runLocalLibraryScan();
    sendUI('toast', `Rescanned: ${scanned.seriesCount} series (${scanned.chapterCount} chapters)`);
    return { ok: true, scanned };
  });

  ipcMain.handle('localLib:openChapter', async (_e, { seriesKey, chapterPath }) => {
    try {
      return await openMappedChapter(seriesKey, chapterPath);
    } catch (e) {
      sendUI('toast', e.message);
      return { ok: false, error: e.message };
    }
  });

  ipcMain.handle('localLib:openSeriesDefault', async (_e, seriesKey) => {
    try {
      const s = (store.localLibrary.series || []).find(x => x.key === seriesKey);
      if (!s || !s.chapters?.length) throw new Error('Series not found. Try clicking Rescan.');
      const prog = store.localLibrary.progress?.[seriesKey];
      const match = prog?.lastChapterPath && s.chapters.find(c => c.path === prog.lastChapterPath);
      const target = match || s.chapters[0];
      return await openMappedChapter(seriesKey, target.path);
    } catch (e) {
      sendUI('toast', e.message);
      return { ok: false, error: e.message };
    }
  });

  ipcMain.handle('localLib:saveProgress', (_e, { seriesKey, chapterPath, chapterTitle, pageIndex, totalPages }) => {
    if (!seriesKey || !chapterPath) return { ok: false };
    if (!store.localLibrary.progress) store.localLibrary.progress = {};
    store.localLibrary.progress[seriesKey] = {
      ...(store.localLibrary.progress[seriesKey] || {}),
      lastChapterPath: chapterPath,
      lastChapterTitle: chapterTitle || store.localLibrary.progress[seriesKey]?.lastChapterTitle || '',
      lastPageIndex: Math.max(0, Number(pageIndex) || 0),
      totalPages: Math.max(0, Number(totalPages) || 0),
      lastReadAt: Date.now()
    };
    store.saveLocalLibrary(false);
    syncEngine?.schedulePush();
    return { ok: true };
  });

  ipcMain.handle('bookmark:toggle', (_e, { title, url }) => {
    const idx = store.bookmarks.findIndex(b => b.url === url);
    if (idx >= 0) store.bookmarks.splice(idx, 1);
    else store.bookmarks.unshift({ title: title || store.domainOf(url), url, badge: 'SAVED', subtitle: store.domainOf(url), color: '#FF5A1F' });
    store.saveBookmarks();
    scheduleEmitState(true);
    return idx < 0;
  });
  ipcMain.handle('bookmark:add', (_e, bm) => {
    store.bookmarks.unshift({ ...bm, url: getSearchUrl(bm.url), badge: bm.badge || 'SAVED', color: bm.color || '#FF5A1F' });
    store.saveBookmarks();
    scheduleEmitState(true);
  });
  ipcMain.handle('bookmark:remove', (_e, url) => {
    store.bookmarks = store.bookmarks.filter(b => b.url !== url);
    store.saveBookmarks();
    scheduleEmitState(true);
  });
  ipcMain.handle('library:trackCurrent', () => {
    const tab = getActiveTab();
    if (!tab || tab.url === HOME_URL) return;
    tab.isManga = true;
    store.upsertLibrary({ title: tab.title, sourceUrl: tab.url, lastReadUrl: tab.url, lastChapterTitle: tab.title });
    store.saveTabs();
    sendUI('toast', 'Added to Manga Library!');
    scheduleEmitState(true);
  });
  ipcMain.handle('library:update', (_e, { id, patch }) => {
    const item = store.library.find(m => m.id === id);
    if (item) { Object.assign(item, patch); store.saveLibrary(); scheduleEmitState(true); }
  });
  ipcMain.handle('library:remove', (_e, id) => {
    store.library = store.library.filter(m => m.id !== id);
    store.saveLibrary();
    scheduleEmitState(true);
  });
  ipcMain.handle('history:clear', () => { store.history = []; store.saveHistory(); scheduleEmitState(true); });
  ipcMain.handle('history:remove', (_e, url) => {
    store.history = store.history.filter(h => h.url !== url);
    store.saveHistory();
    scheduleEmitState(true);
  });
  ipcMain.handle('data:clearBrowsing', async () => {
    store.history = [];
    store.scrollPositions = {};
    store.saveHistory();
    store.saveScrollPositions();
    try { await session.defaultSession.clearStorageData(); } catch {}
    sendUI('toast', 'Cleared local history, scroll positions & cookies');
    scheduleEmitState(true);
  });
  // Encrypted Phone <-> PC Sync (Private GitHub Gist)
  ipcMain.handle('sync:getState', () => syncEngine ? syncEngine.getPublicState() : null);
  ipcMain.handle('sync:updateConfig', (_e, patch) => {
    if (!syncEngine) return null;
    const st = syncEngine.updateConfig(patch || {});
    scheduleEmitState(true);
    return st;
  });
  ipcMain.handle('sync:createGist', async (_e, { token, passphrase }) => {
    if (!syncEngine) return { ok: false, error: 'Sync not ready' };
    const res = await syncEngine.createSecretGist(token, passphrase);
    scheduleEmitState(true);
    return res;
  });
  ipcMain.handle('sync:pushNow', async () => {
    if (!syncEngine) return { ok: false, error: 'Sync not ready' };
    const res = await syncEngine.pushNow(false);
    scheduleEmitState(true);
    return res;
  });
  ipcMain.handle('sync:pullNow', async () => {
    if (!syncEngine) return { ok: false, error: 'Sync not ready' };
    const res = await syncEngine.pullNow(false, true);
    scheduleEmitState(true);
    return res;
  });
  ipcMain.handle('sync:pushLocalLibrary', async () => {
    if (!syncEngine) return { ok: false, error: 'Sync not ready' };
    const res = await syncEngine.pushLocalLibrary(false);
    if (res && res.ok) sendUI('toast', res.message || 'Local Library pushed to Gist!');
    else if (res && res.error) sendUI('toast', res.error);
    scheduleEmitState(true);
    return res;
  });
  ipcMain.handle('sync:pullLocalLibrary', async () => {
    if (!syncEngine) return { ok: false, error: 'Sync not ready' };
    const res = await syncEngine.pullLocalLibrary(false);
    if (res && res.ok) sendUI('toast', res.message || 'Local Library pulled from Gist!');
    else if (res && res.error) sendUI('toast', res.error);
    scheduleEmitState(true);
    return res;
  });

  ipcMain.handle('app:openExternal', (_e, url) => shell.openExternal(url));

  ipcMain.handle('win:minimize', () => { if (mainWin && !mainWin.isDestroyed()) mainWin.minimize(); });
  ipcMain.handle('win:maximize', () => {
    if (!mainWin || mainWin.isDestroyed()) return;
    if (mainWin.isMaximized()) mainWin.unmaximize(); else mainWin.maximize();
  });
  ipcMain.handle('win:close', () => { if (mainWin && !mainWin.isDestroyed()) mainWin.close(); });

  ipcMain.on('page:ready', (e, url) => {
    try {
      const savedY = store.getScrollPosition(url);
      if (savedY > 120 && !e.sender.isDestroyed()) e.sender.send('page:restoreScroll', savedY);
      const tid = wcIdToTabId.get(e.sender.id);
      if (tid) {
        const v = views.get(tid);
        if (v) pushConfigToView(v, url, true);
      }
    } catch (err) { logCrash('page:ready', err); }
  });
  ipcMain.on('page:scrollSave', (_e, { url, y }) => store.setScrollPosition(url, y));
  ipcMain.on('page:toast', (_e, msg) => sendUI('toast', msg));
  ipcMain.on('shields:zapped', (_e, { url, selector }) => {
    store.addZappedSelector(url, selector);
    pushConfigToAllViews();
    sendUI('toast', 'Element hidden! Undo anytime in Shields (🛡).');
  });
  ipcMain.on('settings:silentPatch', (_e, patch) => {
    store.settings = { ...store.settings, ...patch };
    store.saveSettings();
    scheduleEmitState(false);
  });
  ipcMain.on('shortcut', (_e, name) => {
    if (name === 'fullscreen') setFullscreenState();
    else if (name === 'escape' && isFullscreen) setFullscreenState(false);
    else if (name === 'newTab') createTab(HOME_URL, false, true);
    else if (name === 'closeTab' && activeTabId) closeTab(activeTabId);
    else if (name === 'reader') safeWC(getActiveView())?.send('page:extractChapter');
    else if (name === 'toggleInvert') {
      store.settings.imgInvert = !store.settings.imgInvert;
      store.saveSettings();
      pushConfigToAllViews();
      sendUI('toast', `Night Invert: ${store.settings.imgInvert ? 'ON' : 'OFF'}`);
      scheduleEmitState(true);
    } else {
      sendUI('shortcut:triggered', name);
    }
  });
  ipcMain.on('reader:extracted', (_e, chapter) => {
    if (!chapter || !chapter.imageUrls || chapter.imageUrls.length === 0) {
      sendUI('toast', 'No manga chapter images detected on this page');
      return;
    }
    const tab = getActiveTab();
    if (tab) { tab.isManga = true; store.saveTabs(); }
    openReaderInTab(chapter, false);
  });
}

function createWindow() {
  mainWin = new BrowserWindow({
    width: 1320,
    height: 840,
    minWidth: 880,
    minHeight: 560,
    show: false,
    frame: false,
    title: 'KuroShield',
    backgroundColor: '#0e0e13',
    icon: path.join(__dirname, '..', '..', 'assets', 'icon.png'),
    webPreferences: {
      preload: path.join(__dirname, '..', 'preload', 'ui-preload.js'),
      contextIsolation: true,
      nodeIntegration: false
    }
  });

  mainWin.once('ready-to-show', () => {
    if (mainWin && !mainWin.isDestroyed()) mainWin.show();
  });

  mainWin.webContents.on('render-process-gone', (_e, details) => {
    logCrash('main-ui-render-process-gone', JSON.stringify(details));
    if (details.reason !== 'clean-exit' && mainWin && !mainWin.isDestroyed()) {
      mainWin.reload();
    }
  });

  mainWin.loadFile(path.join(__dirname, '..', 'renderer', 'index.html')).catch((e) => {
    logCrash('loadFile', e);
    dialog.showErrorBox('KuroShield Startup Error', String(e));
  });

  mainWin.on('resize', layoutActiveView);
  mainWin.on('enter-full-screen', () => { isFullscreen = true; layoutActiveView(); sendUI('fullscreen:changed', true); });
  mainWin.on('leave-full-screen', () => { isFullscreen = false; layoutActiveView(); sendUI('fullscreen:changed', false); });
  mainWin.on('closed', () => {
    uiReady = false;
    if (store) store.flushAll();
    views.clear();
    wcIdToTabId.clear();
    mainWin = null;
  });

  mainWin.webContents.once('did-finish-load', () => {
    uiReady = true;
    try {
      if (store.settings.restoreTabsOnStart && store.tabs.length > 0) {
        const saved = [...store.tabs].slice(0, 8);
        store.tabs = [];
        saved.forEach((t, i) => {
          const safeUrl = (t && typeof t.url === 'string' && t.url) ? t.url : HOME_URL;
          createTab(safeUrl, false, i === saved.length - 1);
        });
      } else {
        store.tabs = [];
        createTab(HOME_URL, false, true);
      }
    } catch (e) {
      logCrash('restoreTabs', e);
      store.tabs = [];
      createTab(HOME_URL, false, true);
    }
    if (mainWin && !mainWin.isDestroyed() && !mainWin.isVisible()) mainWin.show();
    if (syncEngine && syncEngine.config.enabled && syncEngine.isConfigured()) {
      syncEngine.startPolling();
    }
  });
}

const gotLock = app.requestSingleInstanceLock();
if (!gotLock) {
  app.quit();
} else {
  try {
    const ud = app.getPath('userData');
    startMarkerPath = path.join(ud, '.starting');
    if (fs.existsSync(startMarkerPath)) {
      app.disableHardwareAcceleration();
      logCrash('safe-mode', 'Previous startup exited unexpectedly; disabling hardware acceleration for this launch.');
    }
    fs.mkdirSync(ud, { recursive: true });
    fs.writeFileSync(startMarkerPath, String(Date.now()), 'utf8');
  } catch {}

  app.on('second-instance', () => {
    if (mainWin && !mainWin.isDestroyed()) {
      if (mainWin.isMinimized()) mainWin.restore();
      mainWin.focus();
    }
  });

  app.on('child-process-gone', (_e, details) => {
    logCrash('child-process-gone', JSON.stringify(details));
  });

  app.on('before-quit', () => {
    clearStartMarker();
    if (syncEngine) syncEngine.stopPolling();
    if (store) store.flushAll();
  });

  app.whenReady().then(() => {
    try {
      crashLogPath = path.join(app.getPath('userData'), 'crash.log');
      store = new LocalStore(app.getPath('userData'));
      adBlock = new AdBlockEngine(path.join(__dirname, '..', '..', 'assets'), store);
      syncEngine = new GistSyncEngine(store, {
        getTabsSnapshot: () => ({ tabs: store.tabs, activeTabId }),
        onApplyRemoteTabs: (remoteTabs, activeUrl) => applyRemoteTabs(remoteTabs, activeUrl),
        onDataChanged: () => scheduleEmitState(true),
        onStatusChanged: (st) => sendUI('sync:status', st)
      });
      configureShieldsOnSession(session.defaultSession, false);
      setupIpc();
      createWindow();
      setTimeout(clearStartMarker, 5000);
    } catch (e) {
      logCrash('whenReady', e);
      dialog.showErrorBox('KuroShield Failed to Start', `${e?.message || e}\n\nCrash log: ${crashLogPath}`);
      app.quit();
    }
  });

  app.on('window-all-closed', () => {
    clearStartMarker();
    if (syncEngine) syncEngine.stopPolling();
    if (store) store.flushAll();
    app.quit();
  });
}
