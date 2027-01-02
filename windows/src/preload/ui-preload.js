const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('kuroUI', {
  // Tabs
  getState: () => ipcRenderer.invoke('app:getState'),
  createTab: (url, isPrivate = false) => ipcRenderer.invoke('tab:create', { url, isPrivate }),
  selectTab: (id) => ipcRenderer.invoke('tab:select', id),
  closeTab: (id) => ipcRenderer.invoke('tab:close', id),
  undoCloseTab: () => ipcRenderer.invoke('tab:undoClose'),
  navigate: (url) => ipcRenderer.invoke('tab:navigate', url),
  goBack: () => ipcRenderer.invoke('tab:back'),
  goForward: () => ipcRenderer.invoke('tab:forward'),
  reload: () => ipcRenderer.invoke('tab:reload'),
  stop: () => ipcRenderer.invoke('tab:stop'),
  findInPage: (text, opts) => ipcRenderer.invoke('tab:find', { text, opts }),
  stopFind: () => ipcRenderer.invoke('tab:stopFind'),

  // Shields
  getSiteShields: (url) => ipcRenderer.invoke('shields:get', url),
  updateSiteShields: (domain, patch) => ipcRenderer.invoke('shields:update', { domain, patch }),
  toggleZapper: () => ipcRenderer.invoke('shields:zapper'),
  undoZap: (url) => ipcRenderer.invoke('shields:undoZap', url),
  removeZap: (url, selector) => ipcRenderer.invoke('shields:removeZap', { url, selector }),
  clearZaps: (url) => ipcRenderer.invoke('shields:clearZaps', url),
  updateFilterLists: () => ipcRenderer.invoke('shields:updateLists'),
  deepCleanGaps: () => ipcRenderer.invoke('page:deepClean'),

  // YACReader & Reading Features
  updateSettings: (patch) => ipcRenderer.invoke('settings:update', patch),
  resetImageAdjustments: () => ipcRenderer.invoke('settings:resetImage'),
  toggleAutoScroll: () => ipcRenderer.invoke('page:toggleAutoScroll'),
  toggleLoupe: () => ipcRenderer.invoke('page:toggleLoupe'),
  toggleFullscreen: (force) => ipcRenderer.invoke('window:toggleFullscreen', force),
  setOverlayActive: (active) => ipcRenderer.invoke('window:setOverlayActive', active),
  extractChapter: () => ipcRenderer.invoke('reader:extract'),
  openLocalArchive: () => ipcRenderer.invoke('comic:openArchive'),
  openLocalFolder: () => ipcRenderer.invoke('comic:openFolder'),
  localLibAddRoot: () => ipcRenderer.invoke('localLib:addRoot'),
  localLibRemoveRoot: (rootPath) => ipcRenderer.invoke('localLib:removeRoot', rootPath),
  localLibRescan: () => ipcRenderer.invoke('localLib:rescan'),
  localLibOpenChapter: (seriesKey, chapterPath) => ipcRenderer.invoke('localLib:openChapter', { seriesKey, chapterPath }),
  localLibOpenSeriesDefault: (seriesKey) => ipcRenderer.invoke('localLib:openSeriesDefault', seriesKey),
  localLibSaveProgress: (payload) => ipcRenderer.invoke('localLib:saveProgress', payload),
  pageZoom: (delta) => ipcRenderer.invoke('page:zoom', delta),
  pageZoomReset: () => ipcRenderer.invoke('page:zoomReset'),
  jumpChapter: (dir) => ipcRenderer.invoke('page:jumpChapter', dir),

  // Library / Bookmarks / History
  toggleBookmark: (title, url) => ipcRenderer.invoke('bookmark:toggle', { title, url }),
  addBookmark: (bm) => ipcRenderer.invoke('bookmark:add', bm),
  removeBookmark: (url) => ipcRenderer.invoke('bookmark:remove', url),
  trackCurrentManga: () => ipcRenderer.invoke('library:trackCurrent'),
  updateMangaItem: (id, patch) => ipcRenderer.invoke('library:update', { id, patch }),
  removeMangaItem: (id) => ipcRenderer.invoke('library:remove', id),
  clearHistory: () => ipcRenderer.invoke('history:clear'),
  removeHistoryItem: (url) => ipcRenderer.invoke('history:remove', url),
  clearBrowsingData: () => ipcRenderer.invoke('data:clearBrowsing'),
  openExternal: (url) => ipcRenderer.invoke('app:openExternal', url),

  // Encrypted Phone <-> PC Sync (Private GitHub Gist)
  getSyncState: () => ipcRenderer.invoke('sync:getState'),
  updateSyncConfig: (patch) => ipcRenderer.invoke('sync:updateConfig', patch),
  createSyncGist: (token, passphrase) => ipcRenderer.invoke('sync:createGist', { token, passphrase }),
  syncPushNow: () => ipcRenderer.invoke('sync:pushNow'),
  syncPullNow: () => ipcRenderer.invoke('sync:pullNow'),
  syncPushLocalLibrary: () => ipcRenderer.invoke('sync:pushLocalLibrary'),
  syncPullLocalLibrary: () => ipcRenderer.invoke('sync:pullLocalLibrary'),

  // Window controls
  winMinimize: () => ipcRenderer.invoke('win:minimize'),
  winMaximize: () => ipcRenderer.invoke('win:maximize'),
  winClose: () => ipcRenderer.invoke('win:close'),

  // Events from main process
  onEvent: (cb) => {
    const channels = [
      'state:updated',
      'fullscreen:changed',
      'shortcut:triggered',
      'reader:open',
      'toast',
      'find:result',
      'corner:reveal',
      'sync:status'
    ];
    channels.forEach(ch => {
      ipcRenderer.on(ch, (_e, payload) => cb(ch, payload));
    });
  }
});
