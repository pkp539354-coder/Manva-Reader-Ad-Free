const { app, BrowserWindow, WebContentsView, ipcMain, session, dialog, shell } = require('electron');
const path = require('path');
const crypto = require('crypto');
const { LocalStore, HOME_URL } = require('./store');
const { AdBlockEngine } = require('./adblock');
const { openLocalArchive, openLocalFolder } = require('./comicArchive');

const CHROME_HEIGHT = 86; // title+tab bar (38px) + nav/address bar (48px)
const SEARCH_URLS = {
  brave: 'https://search.brave.com/search?q=',
  duckduckgo: 'https://duckduckgo.com/?q=',
  google: 'https://www.google.com/search?q=',
  bing: 'https://www.bing.com/search?q='
};

let mainWin = null;
let store = null;
let adBlock = null;
let views = new Map(); // tabId -> WebContentsView
let tabStats = new Map(); // tabId -> { ads, trackers, popups, upgraded }
let tabMeta = new Map(); // tabId -> { canBack, canForward, loading, isHome }
let activeTabId = null;
let isFullscreen = false;
let overlayActive = false;
let privateSessionConfigured = false;
let lastCornerRevealAt = 0;

function sendUI(channel, payload) {
  if (mainWin && !mainWin.isDestroyed()) {
    mainWin.webContents.send(channel, payload);
  }
}

function getSearchUrl(input) {
  const raw = (input || '').trim();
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
  return store.tabs.find(t => t.id === id);
}

function getActiveTab() {
  return getTab(activeTabId) || store.tabs[0] || null;
}

function getActiveView() {
  return activeTabId ? views.get(activeTabId) : null;
}

function statsFor(id) {
  if (!tabStats.has(id)) tabStats.set(id, { ads: 0, trackers: 0, popups: 0, upgraded: 0 });
  return tabStats.get(id);
}

function emitState() {
  const tabs = store.tabs.map(t => ({
    ...t,
    stats: statsFor(t.id),
    meta: tabMeta.get(t.id) || { canBack: false, canForward: false, loading: false }
  }));
  sendUI('state:updated', {
    tabs,
    activeTabId,
    isFullscreen,
    settings: store.settings,
    bookmarks: store.bookmarks,
    library: store.library,
    history: store.history.slice(0, 200),
    closedTabsCount: store.closedTabs.length,
    ruleCount: adBlock.ruleCount,
    savedData: adBlock.formatSavedData(
      store.settings.totalAdsBlocked + store.settings.totalTrackersBlocked + store.settings.totalPopupsBlocked
    ),
    dataDir: store.dir
  });
}

function layoutActiveView() {
  if (!mainWin || mainWin.isDestroyed()) return;
  const tab = getActiveTab();
  const bounds = mainWin.getContentBounds();
  const top = isFullscreen ? 0 : CHROME_HEIGHT;

  for (const [id, v] of views.entries()) {
    const shouldShow = !overlayActive && tab && id === tab.id && tab.url !== HOME_URL;
    if (shouldShow) {
      v.setVisible(true);
      v.setBounds({ x: 0, y: top, width: bounds.width, height: Math.max(0, bounds.height - top) });
    } else {
      v.setVisible(false);
    }
  }
}

function pushConfigToView(view, tabUrl) {
  if (!view || view.webContents.isDestroyed()) return;
  const site = store.getShieldsFor(tabUrl);
  view.webContents.send('page:applyConfig', {
    ...store.settings,
    cosmeticFiltering: store.settings.globalShieldsEnabled && site.shieldsEnabled && site.cosmeticFiltering,
    antiAdblockDefuse: store.settings.globalShieldsEnabled && site.shieldsEnabled && site.antiAdblockDefuse,
    blockPopups: store.settings.globalShieldsEnabled && site.shieldsEnabled && site.blockPopups,
    customHideSelectors: site.customHideSelectors || [],
    easyListSelectors: adBlock.cosmeticRules || []
  });
}

function pushConfigToAllViews() {
  for (const t of store.tabs) {
    const v = views.get(t.id);
    if (v) pushConfigToView(v, t.url);
  }
}

function configureShieldsOnSession(sess, isPrivate = false) {
  sess.webRequest.onBeforeRequest((details, callback) => {
    if (details.resourceType === 'mainFrame') {
      return callback({ cancel: false });
    }
    const pageUrl = details.referrer || '';
    const res = adBlock.shouldBlock(details.url, pageUrl);
    if (res.blocked) {
      // Find matching tab by webContentsId
      const wcId = details.webContentsId;
      for (const [tid, v] of views.entries()) {
        if (!v.webContents.isDestroyed() && v.webContents.id === wcId) {
          const st = statsFor(tid);
          if (res.reason === 'tracker') { st.trackers++; store.settings.totalTrackersBlocked++; }
          else if (res.reason === 'popup') { st.popups++; store.settings.totalPopupsBlocked++; }
          else { st.ads++; store.settings.totalAdsBlocked++; }
          emitState();
          break;
        }
      }
      return callback({ cancel: true });
    }
    return callback({ cancel: false });
  });

  if (isPrivate) {
    // Strip cookies on exit for private partition
    sess.setPermissionRequestHandler((_wc, _perm, cb) => cb(false));
  }
}

function createTab(url = HOME_URL, isPrivate = false, switchTo = true) {
  const id = crypto.randomUUID();
  const tab = {
    id,
    url: url || HOME_URL,
    title: url === HOME_URL ? (isPrivate ? 'Private Tab' : 'New Tab') : url,
    isPrivate: !!isPrivate,
    isManga: false
  };
  store.tabs.push(tab);
  tabMeta.set(id, { canBack: false, canForward: false, loading: false });

  if (isPrivate && !privateSessionConfigured) {
    privateSessionConfigured = true;
    configureShieldsOnSession(session.fromPartition('kuro-private'), true);
  }

  const view = new WebContentsView({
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
  views.set(id, view);

  const wc = view.webContents;

  // Brave-style popup blocker
  wc.setWindowOpenHandler(({ url: targetUrl }) => {
    if (adBlock.isPopupBlocked(targetUrl, tab.url)) {
      const st = statsFor(id);
      st.popups++;
      store.settings.totalPopupsBlocked++;
      sendUI('toast', 'Blocked popup/ad redirect');
      emitState();
      return { action: 'deny' };
    }
    if (targetUrl && (targetUrl.startsWith('http://') || targetUrl.startsWith('https://'))) {
      createTab(targetUrl, tab.isPrivate, true);
    }
    return { action: 'deny' };
  });

  // HTTPS Upgrade
  wc.on('will-navigate', (e, targetUrl) => {
    const site = store.getShieldsFor(targetUrl);
    if (targetUrl.startsWith('http://') && store.settings.globalShieldsEnabled && site.shieldsEnabled && site.upgradeHttps) {
      try {
        const h = new URL(targetUrl).hostname;
        if (h !== 'localhost' && !h.startsWith('127.') && !h.startsWith('192.168.')) {
          e.preventDefault();
          const st = statsFor(id);
          st.upgraded++;
          store.settings.totalHttpsUpgrades++;
          wc.loadURL(targetUrl.replace(/^http:\/\//i, 'https://'));
        }
      } catch {}
    }
  });

  wc.on('did-start-loading', () => {
    const m = tabMeta.get(id) || {};
    m.loading = true;
    tabMeta.set(id, m);
    emitState();
  });

  wc.on('did-stop-loading', () => {
    const m = tabMeta.get(id) || {};
    m.loading = false;
    m.canBack = wc.navigationHistory ? wc.navigationHistory.canGoBack() : wc.canGoBack();
    m.canForward = wc.navigationHistory ? wc.navigationHistory.canGoForward() : wc.canGoForward();
    tabMeta.set(id, m);
    pushConfigToView(view, tab.url);
    emitState();
  });

  wc.on('page-title-updated', (_e, title) => {
    if (tab.url !== HOME_URL && title) {
      tab.title = title;
      if (!tab.isPrivate) store.saveTabs();
      emitState();
    }
  });

  const onNav = (_e, navUrl) => {
    if (!navUrl || navUrl.startsWith('about:blank')) return;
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
    }
    pushConfigToView(view, navUrl);
    emitState();
  };
  wc.on('did-navigate', onNav);
  wc.on('did-navigate-in-page', onNav);

  wc.on('found-in-page', (_e, result) => {
    sendUI('find:result', result);
  });

  if (tab.url !== HOME_URL) {
    wc.loadURL(tab.url).catch(() => {});
  }
  if (!isPrivate) store.saveTabs();
  if (switchTo) {
    activeTabId = id;
    layoutActiveView();
  }
  emitState();
  return tab;
}

function selectTab(id) {
  const tab = getTab(id);
  if (!tab) return;
  activeTabId = id;
  const v = views.get(id);
  if (v && tab.url !== HOME_URL && v.webContents.getURL() === '') {
    v.webContents.loadURL(tab.url).catch(() => {});
  }
  layoutActiveView();
  emitState();
}

function closeTab(id) {
  const idx = store.tabs.findIndex(t => t.id === id);
  if (idx === -1) return;
  const [removed] = store.tabs.splice(idx, 1);
  if (!removed.isPrivate) {
    store.closedTabs.unshift({ url: removed.url, title: removed.title });
    store.saveClosedTabs();
  }
  const v = views.get(id);
  if (v) {
    mainWin.contentView.removeChildView(v);
    if (!v.webContents.isDestroyed()) v.webContents.close();
    views.delete(id);
  }
  tabStats.delete(id);
  tabMeta.delete(id);
  store.saveTabs();

  if (store.tabs.length === 0) {
    createTab(HOME_URL, false, true);
    return;
  }
  if (activeTabId === id) {
    activeTabId = store.tabs[Math.min(idx, store.tabs.length - 1)].id;
  }
  layoutActiveView();
  emitState();
}

function setFullscreenState(force) {
  isFullscreen = typeof force === 'boolean' ? force : !isFullscreen;
  mainWin.setFullScreen(isFullscreen);
  layoutActiveView();
  sendUI('fullscreen:changed', isFullscreen);
  if (isFullscreen) {
    sendUI('toast', 'Fullscreen • Move mouse to top or bottom-right corner (or press F / Esc) for controls');
  }
  emitState();
}

function setupIpc() {
  ipcMain.handle('app:getState', () => {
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
      history: store.history.slice(0, 200),
      closedTabsCount: store.closedTabs.length,
      ruleCount: adBlock.ruleCount,
      savedData: adBlock.formatSavedData(
        store.settings.totalAdsBlocked + store.settings.totalTrackersBlocked + store.settings.totalPopupsBlocked
      ),
      dataDir: store.dir
    };
  });

  ipcMain.handle('tab:create', (_e, { url, isPrivate }) => createTab(url || HOME_URL, !!isPrivate, true));
  ipcMain.handle('tab:select', (_e, id) => { selectTab(id); });
  ipcMain.handle('tab:close', (_e, id) => { closeTab(id); });
  ipcMain.handle('tab:undoClose', () => {
    const item = store.closedTabs.shift();
    if (item) {
      store.saveClosedTabs();
      createTab(item.url || HOME_URL, false, true);
    }
  });
  ipcMain.handle('tab:navigate', (_e, input) => {
    const tab = getActiveTab();
    if (!tab) return;
    const url = getSearchUrl(input);
    tab.url = url;
    if (url === HOME_URL) {
      tab.title = tab.isPrivate ? 'Private Tab' : 'New Tab';
    } else {
      const v = views.get(tab.id);
      if (v) v.webContents.loadURL(url).catch(() => {});
    }
    if (!tab.isPrivate) store.saveTabs();
    layoutActiveView();
    emitState();
  });
  ipcMain.handle('tab:back', () => {
    const v = getActiveView();
    if (!v) return;
    const canBack = v.webContents.navigationHistory ? v.webContents.navigationHistory.canGoBack() : v.webContents.canGoBack();
    if (canBack) v.webContents.goBack();
    else {
      const tab = getActiveTab();
      if (tab && tab.url !== HOME_URL) {
        tab.url = HOME_URL;
        tab.title = 'New Tab';
        layoutActiveView();
        emitState();
      }
    }
  });
  ipcMain.handle('tab:forward', () => {
    const v = getActiveView();
    if (!v) return;
    const canFwd = v.webContents.navigationHistory ? v.webContents.navigationHistory.canGoForward() : v.webContents.canGoForward();
    if (canFwd) v.webContents.goForward();
  });
  ipcMain.handle('tab:reload', () => {
    const v = getActiveView();
    if (v) v.webContents.reload();
  });
  ipcMain.handle('tab:stop', () => {
    const v = getActiveView();
    if (v) v.webContents.stop();
  });
  ipcMain.handle('tab:find', (_e, { text, opts }) => {
    const v = getActiveView();
    if (v && text) v.webContents.findInPage(text, opts || {});
  });
  ipcMain.handle('tab:stopFind', () => {
    const v = getActiveView();
    if (v) v.webContents.stopFindInPage('clearSelection');
  });

  // Shields
  ipcMain.handle('shields:get', (_e, url) => store.getShieldsFor(url || getActiveTab()?.url || ''));
  ipcMain.handle('shields:update', (_e, { domain, patch }) => {
    const res = store.updateSiteShield(domain, patch);
    pushConfigToAllViews();
    emitState();
    return res;
  });
  ipcMain.handle('shields:zapper', () => {
    const v = getActiveView();
    if (v) v.webContents.send('page:enableZapper');
  });
  ipcMain.handle('shields:updateLists', async () => {
    try {
      const count = await adBlock.updateFilterLists();
      emitState();
      return { ok: true, count };
    } catch (err) {
      return { ok: false, error: err.message };
    }
  });
  ipcMain.handle('page:deepClean', () => {
    const v = getActiveView();
    if (v) v.webContents.send('page:deepClean');
  });

  // YACReader & Settings
  ipcMain.handle('settings:update', (_e, patch) => {
    store.settings = { ...store.settings, ...patch };
    store.saveSettings();
    pushConfigToAllViews();
    emitState();
    return store.settings;
  });
  ipcMain.handle('settings:resetImage', () => {
    Object.assign(store.settings, {
      imgBrightness: 100, imgContrast: 100, imgSaturation: 100,
      imgSepia: 0, imgWarmth: 0, imgDimmer: 0, imgInvert: false, imgSharpen: false
    });
    store.saveSettings();
    pushConfigToAllViews();
    emitState();
    return store.settings;
  });
  ipcMain.handle('page:toggleAutoScroll', () => {
    const v = getActiveView();
    if (v) v.webContents.send('page:toggleAutoScroll');
  });
  ipcMain.handle('page:toggleLoupe', () => {
    const v = getActiveView();
    if (v) v.webContents.send('page:toggleLoupe');
  });
  ipcMain.handle('page:zoom', (_e, delta) => {
    const v = getActiveView();
    if (!v) return 1;
    const cur = v.webContents.getZoomFactor();
    const next = Math.max(0.4, Math.min(3.0, Math.round((cur + delta) * 100) / 100));
    v.webContents.setZoomFactor(next);
    sendUI('toast', `Zoom: ${Math.round(next * 100)}%`);
    return next;
  });
  ipcMain.handle('page:zoomReset', () => {
    const v = getActiveView();
    if (v) v.webContents.setZoomFactor(1.0);
    sendUI('toast', 'Zoom: 100%');
    return 1;
  });
  ipcMain.handle('page:jumpChapter', (_e, dir) => {
    const v = getActiveView();
    if (v) v.webContents.send('page:jumpChapter', dir);
  });
  ipcMain.handle('window:toggleFullscreen', (_e, force) => setFullscreenState(force));
  ipcMain.handle('window:setOverlayActive', (_e, active) => {
    overlayActive = !!active;
    layoutActiveView();
  });

  // Live capturePage fallback for YACReader Middle-Mouse Loupe over <canvas> / text
  ipcMain.handle('loupe:capturePage', async (event) => {
    try {
      const img = await event.sender.capturePage();
      return img.toDataURL();
    } catch {
      return '';
    }
  });

  // Reader Mode extraction & Local Comic Archive Reader (.cbz / .zip / folder)
  ipcMain.handle('reader:extract', () => {
    const v = getActiveView();
    if (!v || getActiveTab()?.url === HOME_URL) {
      sendUI('toast', 'Open a manga chapter webpage first (or press Ctrl+O for local CBZ/ZIP)');
      return;
    }
    v.webContents.send('page:extractChapter');
  });
  ipcMain.handle('comic:openArchive', async () => {
    const res = await dialog.showOpenDialog(mainWin, {
      title: 'Open Local Manga / Comic Archive',
      filters: [{ name: 'Comic Archives (CBZ / ZIP)', extensions: ['cbz', 'zip'] }],
      properties: ['openFile']
    });
    if (res.canceled || !res.filePaths.length) return { ok: false };
    try {
      const chapter = openLocalArchive(res.filePaths[0]);
      overlayActive = true;
      layoutActiveView();
      sendUI('reader:open', chapter);
      return { ok: true };
    } catch (e) {
      sendUI('toast', e.message);
      return { ok: false, error: e.message };
    }
  });
  ipcMain.handle('comic:openFolder', async () => {
    const res = await dialog.showOpenDialog(mainWin, {
      title: 'Open Local Manga Image Folder',
      properties: ['openDirectory']
    });
    if (res.canceled || !res.filePaths.length) return { ok: false };
    try {
      const chapter = openLocalFolder(res.filePaths[0]);
      overlayActive = true;
      layoutActiveView();
      sendUI('reader:open', chapter);
      return { ok: true };
    } catch (e) {
      sendUI('toast', e.message);
      return { ok: false, error: e.message };
    }
  });

  // Bookmarks / Library / History
  ipcMain.handle('bookmark:toggle', (_e, { title, url }) => {
    const idx = store.bookmarks.findIndex(b => b.url === url);
    if (idx >= 0) store.bookmarks.splice(idx, 1);
    else store.bookmarks.unshift({ title: title || store.domainOf(url), url, badge: 'SAVED', subtitle: store.domainOf(url), color: '#FF5A1F' });
    store.saveBookmarks();
    emitState();
    return idx < 0;
  });
  ipcMain.handle('bookmark:add', (_e, bm) => {
    store.bookmarks.unshift({ ...bm, url: getSearchUrl(bm.url), badge: bm.badge || 'SAVED', color: bm.color || '#FF5A1F' });
    store.saveBookmarks();
    emitState();
  });
  ipcMain.handle('bookmark:remove', (_e, url) => {
    store.bookmarks = store.bookmarks.filter(b => b.url !== url);
    store.saveBookmarks();
    emitState();
  });
  ipcMain.handle('library:trackCurrent', () => {
    const tab = getActiveTab();
    if (!tab || tab.url === HOME_URL) return;
    tab.isManga = true;
    store.upsertLibrary({ title: tab.title, sourceUrl: tab.url, lastReadUrl: tab.url, lastChapterTitle: tab.title });
    store.saveTabs();
    sendUI('toast', 'Added to Manga Library!');
    emitState();
  });
  ipcMain.handle('library:update', (_e, { id, patch }) => {
    const item = store.library.find(m => m.id === id);
    if (item) { Object.assign(item, patch); store.saveLibrary(); emitState(); }
  });
  ipcMain.handle('library:remove', (_e, id) => {
    store.library = store.library.filter(m => m.id !== id);
    store.saveLibrary();
    emitState();
  });
  ipcMain.handle('history:clear', () => { store.history = []; store.saveHistory(); emitState(); });
  ipcMain.handle('history:remove', (_e, url) => {
    store.history = store.history.filter(h => h.url !== url);
    store.saveHistory();
    emitState();
  });
  ipcMain.handle('data:clearBrowsing', async () => {
    store.history = [];
    store.scrollPositions = {};
    store.saveHistory();
    store.saveScrollPositions();
    await session.defaultSession.clearStorageData();
    sendUI('toast', 'Cleared local history, scroll positions & cookies');
    emitState();
  });
  ipcMain.handle('app:openExternal', (_e, url) => shell.openExternal(url));

  // Window buttons
  ipcMain.handle('win:minimize', () => mainWin.minimize());
  ipcMain.handle('win:maximize', () => { if (mainWin.isMaximized()) mainWin.unmaximize(); else mainWin.maximize(); });
  ipcMain.handle('win:close', () => mainWin.close());

  // Messages from page-preload.js
  ipcMain.on('page:ready', (e, url) => {
    const savedY = store.getScrollPosition(url);
    if (savedY > 120) e.sender.send('page:restoreScroll', savedY);
    for (const [tid, v] of views.entries()) {
      if (v.webContents === e.sender) {
        pushConfigToView(v, url);
        break;
      }
    }
  });
  ipcMain.on('page:scrollSave', (_e, { url, y }) => store.setScrollPosition(url, y));
  ipcMain.on('page:toast', (_e, msg) => sendUI('toast', msg));
  ipcMain.on('shields:zapped', (_e, { url, selector }) => {
    store.addZappedSelector(url, selector);
    sendUI('toast', 'Element hidden permanently for this site!');
  });
  ipcMain.on('settings:silentPatch', (_e, patch) => {
    store.settings = { ...store.settings, ...patch };
    store.saveSettings();
    emitState();
  });
  ipcMain.on('corner:hotzone', () => {
    if (isFullscreen && Date.now() - lastCornerRevealAt > 900) {
      lastCornerRevealAt = Date.now();
      setFullscreenState(false);
    }
  });
  ipcMain.on('shortcut', (_e, name) => {
    if (name === 'fullscreen') setFullscreenState();
    else if (name === 'escape' && isFullscreen) setFullscreenState(false);
    else if (name === 'newTab') createTab(HOME_URL, false, true);
    else if (name === 'closeTab' && activeTabId) closeTab(activeTabId);
    else if (name === 'reader') {
      const v = getActiveView();
      if (v) v.webContents.send('page:extractChapter');
    } else if (name === 'toggleInvert') {
      store.settings.imgInvert = !store.settings.imgInvert;
      store.saveSettings();
      pushConfigToAllViews();
      sendUI('toast', `Night Invert: ${store.settings.imgInvert ? 'ON' : 'OFF'}`);
      emitState();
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
    overlayActive = true;
    layoutActiveView();
    sendUI('reader:open', chapter);
  });
}

function createWindow() {
  mainWin = new BrowserWindow({
    width: 1360,
    height: 860,
    minWidth: 920,
    minHeight: 600,
    frame: false,
    title: 'KuroShield — Manva Reader Ad-Free',
    backgroundColor: '#0e0e13',
    icon: path.join(__dirname, '..', '..', 'assets', 'icon.png'),
    webPreferences: {
      preload: path.join(__dirname, '..', 'preload', 'ui-preload.js'),
      contextIsolation: true,
      nodeIntegration: false
    }
  });

  mainWin.loadFile(path.join(__dirname, '..', 'renderer', 'index.html'));
  mainWin.on('resize', layoutActiveView);
  mainWin.on('enter-full-screen', () => { isFullscreen = true; layoutActiveView(); sendUI('fullscreen:changed', true); });
  mainWin.on('leave-full-screen', () => { isFullscreen = false; layoutActiveView(); sendUI('fullscreen:changed', false); });
  mainWin.on('closed', () => { store.saveSettings(); store.saveTabs(); mainWin = null; });

  mainWin.webContents.once('did-finish-load', () => {
    if (store.settings.restoreTabsOnStart && store.tabs.length > 0) {
      const saved = [...store.tabs];
      store.tabs = [];
      saved.forEach((t, i) => createTab(t.url, false, i === saved.length - 1));
    } else {
      store.tabs = [];
      createTab(HOME_URL, false, true);
    }
  });
}

app.whenReady().then(() => {
  store = new LocalStore(app.getPath('userData'));
  adBlock = new AdBlockEngine(path.join(__dirname, '..', '..', 'assets'), store);
  configureShieldsOnSession(session.defaultSession, false);
  setupIpc();
  createWindow();
});

app.on('window-all-closed', () => {
  if (store) { store.saveSettings(); store.saveTabs(); }
  app.quit();
});
