const HOME_URL = 'kuro://home';
const READER_URL = 'kuro://reader';
const $ = (id) => document.getElementById(id);

let state = null;
let toastTimer = null;
let readerChapter = null;
let readerPageIdx = 0;
let rdLoupeActive = false;
let rdLastX = 0;
let rdLastY = 0;
const readerTabStates = new Map();
let activeReaderTabId = null;

function showToast(msg) {
  const el = $('toast');
  el.textContent = msg;
  el.classList.remove('hidden');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.classList.add('hidden'), 2200);
}

function fmtNum(n) {
  n = Number(n || 0);
  if (n < 1000) return String(n);
  if (n < 1_000_000) return (n / 1000).toFixed(1) + 'k';
  return (n / 1_000_000).toFixed(1) + 'M';
}

function activeTab() {
  return state?.tabs?.find(t => t.id === state.activeTabId) || null;
}

function saveActiveReaderTabSnapshot() {
  if (!activeReaderTabId) return;
  const entry = readerTabStates.get(activeReaderTabId);
  if (!entry) return;
  entry.chapter = readerChapter;
  entry.pageIdx = readerPageIdx;
  entry.zoom = typeof readerZoom === 'number' ? readerZoom : 1.0;
  entry.hudVisible = typeof readerHudVisible === 'boolean' ? readerHudVisible : false;
  entry.scrollTop = $('readerStage')?.scrollTop || 0;
}

function render() {
  if (!state) return;
  const tab = activeTab();
  const isHome = !tab || tab.url === HOME_URL;
  const liveIds = new Set(state.tabs.map(t => t.id));
  for (const tid of Array.from(readerTabStates.keys())) {
    if (!liveIds.has(tid)) readerTabStates.delete(tid);
  }
  const isReaderTab = !!(tab && tab.url === READER_URL && readerTabStates.has(tab.id));

  // Hide chrome in zero-UI fullscreen!
  $('chrome').style.display = state.isFullscreen ? 'none' : '';
  $('homeView').style.top = state.isFullscreen ? '0px' : '86px';
  $('readerOverlay').classList.toggle('is-fullscreen', !!state.isFullscreen);

  // Tab Strip
  const tabList = $('tabList');
  tabList.innerHTML = '';
  state.tabs.forEach(t => {
    const el = document.createElement('div');
    el.className = 'tab' + (t.id === state.activeTabId ? ' active' : '') + (t.isPrivate ? ' private' : '') + (t.isManga ? ' manga' : '');
    el.innerHTML = `<span class="tab-dot"></span><span class="tab-title"></span><button class="tab-close" title="Close tab">✕</button>`;
    el.querySelector('.tab-title').textContent = t.title || 'New Tab';
    el.addEventListener('click', (e) => {
      if (e.target.classList.contains('tab-close')) return;
      window.kuroUI.selectTab(t.id);
    });
    el.querySelector('.tab-close').addEventListener('click', (e) => {
      e.stopPropagation();
      window.kuroUI.closeTab(t.id);
    });
    tabList.appendChild(el);
  });

  $('btnUndoTab').style.display = state.closedTabsCount > 0 ? '' : 'none';

  // Omnibox & nav buttons
  if (document.activeElement !== $('urlInput')) {
    $('urlInput').value = (isHome || isReaderTab) ? '' : (tab?.url || '');
  }
  $('btnBack').disabled = (isHome || isReaderTab) && !(tab?.meta?.canBack);
  $('btnForward').disabled = !(tab?.meta?.canForward);
  $('btnReload').textContent = tab?.meta?.loading ? '✕' : '↻';
  $('urlBadge').textContent = tab?.isPrivate ? '🕵' : (isReaderTab ? '📖' : (tab?.url?.startsWith('https://') ? '🔒' : (isHome ? '🔎' : '⚠')));

  const isBm = !isHome && !isReaderTab && state.bookmarks.some(b => b.url === tab?.url);
  $('btnBookmark').textContent = isBm ? '★' : '☆';
  $('btnBookmark').classList.toggle('bookmarked', isBm);

  // Shields badge
  const blocked = (tab?.stats?.ads || 0) + (tab?.stats?.trackers || 0) + (tab?.stats?.popups || 0);
  $('btnShields').classList.toggle('off', !state.settings.globalShieldsEnabled);
  if (blocked > 0 && !isHome && !isReaderTab && state.settings.globalShieldsEnabled) {
    $('shieldCount').style.display = 'grid';
    $('shieldCount').textContent = blocked > 99 ? '99+' : String(blocked);
  } else {
    $('shieldCount').style.display = 'none';
  }

  // Sync indicator
  const syncOn = !!(state.syncState?.enabled && state.syncState?.configured);
  $('btnSync').classList.toggle('teal', syncOn);
  $('btnSync').title = syncOn ? `Cloud Sync ON — ${state.syncState.statusMessage || 'Synced'}` : 'Cloud Sync (Phone ↔ PC)';

  // Switch Reader Overlay cleanly with its tab!
  const targetReaderId = isReaderTab ? tab.id : null;
  if (activeReaderTabId && activeReaderTabId !== targetReaderId) {
    saveActiveReaderTabSnapshot();
    if (typeof saveLocalReaderProgress === 'function') saveLocalReaderProgress();
    if (typeof stopReaderAutoScroll === 'function') stopReaderAutoScroll();
    rdLoupeActive = false;
    $('rdLoupeEl').classList.add('hidden');
  }
  if (isReaderTab) {
    if (activeReaderTabId !== tab.id) {
      const saved = readerTabStates.get(tab.id);
      activeReaderTabId = tab.id;
      readerChapter = saved.chapter;
      readerPageIdx = saved.pageIdx || 0;
      readerZoom = saved.zoom || 1.0;
      $('rdMangaTitle').textContent = readerChapter.mangaTitle || 'Manga Reader';
      $('rdChapterTitle').textContent = readerChapter.chapterTitle || '';
      $('rdMode').value = state?.settings?.readerMode || 'webtoon';
      const hasPrev = !!(readerChapter.prevChapter || readerChapter.prevChapterUrl);
      const hasNext = !!(readerChapter.nextChapter || readerChapter.nextChapterUrl);
      $('rdPrevCh').disabled = !hasPrev;
      $('rdNextCh').disabled = !hasNext;
      $('rdChapters').classList.toggle('hidden', !readerChapter.seriesKey);
      $('rdSlider').max = Math.max(0, (readerChapter.imageUrls?.length || 1) - 1);
      $('readerOverlay').classList.remove('hidden');
      setReaderHudVisible(!!saved.hudVisible);
      applyReaderFilterCss();
      renderReaderStage();
      if ($('rdMode').value === 'webtoon') {
        const stTop = saved.scrollTop || 0;
        setTimeout(() => { try { $('readerStage').scrollTop = stTop; } catch {} }, 20);
      }
    } else {
      $('readerOverlay').classList.remove('hidden');
    }
  } else {
    activeReaderTabId = null;
    $('readerOverlay').classList.add('hidden');
  }

  // Home View
  $('homeView').classList.toggle('hidden', !isHome);
  if (isHome) renderHome();
}

function renderHome() {
  const s = state.settings;
  $('statBlocked').textContent = fmtNum((s.totalAdsBlocked || 0) + (s.totalTrackersBlocked || 0));
  $('statPopups').textContent = fmtNum(s.totalPopupsBlocked || 0);
  $('statData').textContent = state.savedData || '0 KB';
  $('statRules').textContent = fmtNum(state.ruleCount || 0);

  // Mapped Local Library (YACReader / Koodo Reader style)
  renderLocalShelf();

  // Continue Reading
  const cont = $('continueSection');
  const cg = $('continueGrid');
  if (state.library?.length) {
    cont.classList.remove('hidden');
    cg.innerHTML = '';
    state.library.slice(0, 8).forEach(m => {
      const c = document.createElement('div');
      c.className = 'cont-card';
      c.innerHTML = `<div class="cont-title"></div><div class="cont-sub"></div>`;
      c.querySelector('.cont-title').textContent = m.title;
      c.querySelector('.cont-sub').textContent = m.totalPages > 0 ? `Page ${m.lastPageIndex + 1}/${m.totalPages}` : (m.lastChapterTitle || 'Resume reading');
      c.onclick = () => window.kuroUI.navigate(m.lastReadUrl || m.sourceUrl);
      cg.appendChild(c);
    });
  } else {
    cont.classList.add('hidden');
  }

  // Hubs / Bookmarks
  const hg = $('hubsGrid');
  hg.innerHTML = '';
  state.bookmarks.forEach(b => {
    const c = document.createElement('div');
    c.className = 'hub-card';
    c.innerHTML = `
      <div class="hub-top">
        <div class="hub-ico" style="background:${b.color || '#FF5A1F'}">${(b.title || 'M')[0].toUpperCase()}</div>
        <span class="hub-badge">${b.badge || 'SITE'}</span>
      </div>
      <div class="hub-title"></div>
      <div class="hub-sub"></div>`;
    c.querySelector('.hub-title').textContent = b.title;
    c.querySelector('.hub-sub').textContent = b.subtitle || b.url;
    c.onclick = () => window.kuroUI.navigate(b.url);
    hg.appendChild(c);
  });
}

async function handleLocalLibGistAction(action) {
  if (!state?.syncState?.configured) {
    showToast('Set your GitHub Token & Gist ID first to sync Local Library!');
    openSyncPanel();
    return;
  }
  if (action === 'push') {
    showToast('Pushing Local Library to GitHub Gist…');
    const res = await window.kuroUI.syncPushLocalLibrary();
    if (res && !res.ok && res.error) showToast(res.error);
  } else {
    showToast('Pulling Local Library from GitHub Gist…');
    const res = await window.kuroUI.syncPullLocalLibrary();
    if (res && !res.ok && res.error) showToast(res.error);
  }
}

function openCloudSeriesModal(rs) {
  openModal(`${rs.title} (Synced via Gist)`, (body) => {
    const notice = document.createElement('div');
    notice.style.cssText = 'font-size:12.5px;line-height:1.45;color:var(--text);background:rgba(20,184,166,0.12);border:1px solid rgba(20,184,166,0.35);border-radius:10px;padding:10px 12px;margin-bottom:10px';
    const resumeInfo = rs.lastChapterTitle
      ? `Last read on ${rs.fromDevice || 'other device'}: <strong>${rs.lastChapterTitle}</strong> (page ${(rs.lastPageIndex || 0) + 1}${rs.totalPages ? '/' + rs.totalPages : ''}).<br>`
      : `Synced from <strong>${rs.fromDevice || 'other device'}</strong>.<br>`;
    notice.innerHTML = `${resumeInfo}<span style="color:var(--muted)">Files aren't on this PC yet. GitHub Gist syncs your library index, chapter list, and exact page progress (encrypted) — it cannot store large CBZ/image archives. Copy the folder/CBZ files into your mapped folder once (USB, Quick Share, Syncthing, or Drive) and click <strong>↻ Rescan</strong> to match automatically!</span>`;
    body.appendChild(notice);

    const chapters = Array.isArray(rs.chapters) ? rs.chapters : [];
    const h = document.createElement('div');
    h.style.cssText = 'font-size:12px;font-weight:700;color:var(--muted);margin-bottom:6px';
    h.textContent = `CHAPTERS ON ${(rs.fromDevice || 'OTHER DEVICE').toUpperCase()} (${rs.chapterCount || chapters.length})`;
    body.appendChild(h);

    const listEl = document.createElement('div');
    listEl.className = 'ch-list';
    if (!chapters.length) {
      const p = document.createElement('p');
      p.style.cssText = 'color:var(--muted);font-size:12px;margin:6px 0';
      p.textContent = 'No chapter list recorded yet.';
      listEl.appendChild(p);
    } else {
      chapters.slice(0, 200).forEach((ch, idx) => {
        const row = document.createElement('div');
        row.className = 'ch-row';
        row.style.cursor = 'default';
        row.innerHTML = `<span style="flex:1;overflow:hidden;text-overflow:ellipsis;white-space:nowrap">${idx + 1}.  ${ch.title || ''}</span><span style="font-size:11px;color:var(--muted)">${ch.kind === 'archive' ? 'CBZ/ZIP' : `${ch.pageCount || 0} pg`}</span>`;
        listEl.appendChild(row);
      });
    }
    body.appendChild(listEl);

    const btns = document.createElement('div');
    btns.className = 'btn-row';
    btns.style.marginTop = '10px';
    btns.innerHTML = `<button id="csRescan" class="primary-btn">↻ Rescan Local Folders</button><button id="csClose" class="secondary-btn">Close</button>`;
    btns.querySelector('#csRescan').onclick = () => { closeModal(); window.kuroUI.localLibRescan(); };
    btns.querySelector('#csClose').onclick = closeModal;
    body.appendChild(btns);
  });
}

function renderLocalShelf() {
  const lib = state?.localLibrary || { roots: [], series: [], progress: {}, remoteSeries: [] };
  const roots = lib.roots || [];
  const series = lib.series || [];
  const remoteSeries = lib.remoteSeries || [];
  const progress = lib.progress || {};
  const empty = $('localShelfEmpty');
  const grid = $('localShelfGrid');
  const stats = $('localLibStats');
  const btnRescan = $('btnRescanLib');
  const btnManage = $('btnManageLibRoots');

  const hasRoots = roots.length > 0;
  btnRescan.style.display = hasRoots ? '' : 'none';
  btnManage.style.display = hasRoots ? '' : 'none';

  if (!series.length && !remoteSeries.length) {
    empty.classList.remove('hidden');
    grid.classList.add('hidden');
    stats.textContent = hasRoots ? '(0 series found — try Rescan or ↓ Pull Gist)' : '';
    return;
  }

  empty.classList.add('hidden');
  grid.classList.remove('hidden');
  const totalCh = series.reduce((sum, s) => sum + (s.chapters?.length || 0), 0);
  const cloudSuffix = remoteSeries.length ? ` • ${remoteSeries.length} cloud` : '';
  stats.textContent = `(${series.length} series • ${totalCh} chapters${cloudSuffix})`;
  grid.innerHTML = '';

  series.forEach((s) => {
    const prog = progress[s.key];
    const chCount = s.chapters?.length || 0;
    const card = document.createElement('div');
    card.className = 'shelf-card';
    card.title = `${s.title} — Click to pick chapter (double-click to resume)`;

    const coverWrap = document.createElement('div');
    coverWrap.className = 'shelf-cover';
    if (s.coverUrl) {
      const img = document.createElement('img');
      img.src = s.coverUrl;
      img.loading = 'lazy';
      img.onerror = () => {
        img.remove();
        const fb = document.createElement('div');
        fb.className = 'shelf-cover-fallback';
        fb.textContent = (s.title || 'M')[0].toUpperCase();
        coverWrap.insertBefore(fb, coverWrap.firstChild);
      };
      coverWrap.appendChild(img);
    } else {
      const fb = document.createElement('div');
      fb.className = 'shelf-cover-fallback';
      fb.textContent = (s.title || 'M')[0].toUpperCase();
      coverWrap.appendChild(fb);
    }

    const badge = document.createElement('span');
    badge.className = 'shelf-badge';
    badge.textContent = `${chCount} ch`;
    coverWrap.appendChild(badge);

    const meta = document.createElement('div');
    meta.className = 'shelf-meta';
    const title = document.createElement('div');
    title.className = 'shelf-title';
    title.textContent = s.title;
    const sub = document.createElement('div');
    sub.className = 'shelf-sub';
    if (prog?.syncedMissingChapterTitle && prog.syncedMissingChapterTitle !== prog.lastChapterTitle) {
      sub.textContent = `☁ ${prog.syncedMissingChapterTitle} (copy file)`;
    } else if (prog?.lastChapterTitle) {
      sub.textContent = prog.totalPages > 0
        ? `Resume: ${prog.lastChapterTitle} (${Math.min((prog.lastPageIndex || 0) + 1, prog.totalPages)}/${prog.totalPages})`
        : `Resume: ${prog.lastChapterTitle}`;
    } else {
      sub.textContent = s.chapters?.[0]?.title ? `Start: ${s.chapters[0].title}` : 'Open series';
    }
    meta.appendChild(title);
    meta.appendChild(sub);

    card.appendChild(coverWrap);
    card.appendChild(meta);

    let clickTimer = null;
    card.onclick = () => {
      if (clickTimer) return;
      clickTimer = setTimeout(() => {
        clickTimer = null;
        openSeriesChapterPicker(s.key);
      }, 190);
    };
    card.ondblclick = (e) => {
      e.preventDefault();
      if (clickTimer) { clearTimeout(clickTimer); clickTimer = null; }
      window.kuroUI.localLibOpenSeriesDefault(s.key);
    };

    grid.appendChild(card);
  });

  remoteSeries.forEach((rs) => {
    const card = document.createElement('div');
    card.className = 'shelf-card cloud-only';
    card.title = `${rs.title} — Synced from ${rs.fromDevice || 'other device'} (copy files locally to read)`;
    const coverWrap = document.createElement('div');
    coverWrap.className = 'shelf-cover';
    const fb = document.createElement('div');
    fb.className = 'shelf-cover-fallback';
    fb.textContent = (rs.title || 'M')[0].toUpperCase();
    coverWrap.appendChild(fb);

    const badge = document.createElement('span');
    badge.className = 'shelf-badge cloud';
    badge.textContent = `☁ ${rs.chapterCount || (rs.chapters?.length || 0)} ch`;
    coverWrap.appendChild(badge);

    const meta = document.createElement('div');
    meta.className = 'shelf-meta';
    const title = document.createElement('div');
    title.className = 'shelf-title';
    title.textContent = rs.title;
    const sub = document.createElement('div');
    sub.className = 'shelf-sub';
    sub.textContent = rs.lastChapterTitle
      ? `Synced: ${rs.lastChapterTitle} (copy file)`
      : `From ${rs.fromDevice || 'other device'} (copy file)`;
    meta.appendChild(title);
    meta.appendChild(sub);

    card.appendChild(coverWrap);
    card.appendChild(meta);
    card.onclick = () => openCloudSeriesModal(rs);
    grid.appendChild(card);
  });
}

function openLocalRootsModal() {
  openModal('Mapped Library Folders', (body) => {
    const lib = state?.localLibrary || { roots: [] };
    const top = document.createElement('div');
    top.className = 'btn-row';
    top.style.marginBottom = '10px';
    top.innerHTML = `<button id="lrAdd" class="primary-btn">+ Add Library Folder</button><button id="lrRescan" class="secondary-btn">↻ Rescan All</button>`;
    body.appendChild(top);

    top.querySelector('#lrAdd').onclick = async () => {
      const res = await window.kuroUI.localLibAddRoot();
      if (res?.ok) setTimeout(openLocalRootsModal, 150);
    };
    top.querySelector('#lrRescan').onclick = async () => {
      await window.kuroUI.localLibRescan();
      setTimeout(openLocalRootsModal, 150);
    };

    if (!lib.roots.length) {
      const p = document.createElement('p');
      p.style.color = 'var(--muted)';
      p.textContent = 'No folders mapped yet. Click "+ Add Library Folder" to map your Manga/Manhwa directory.';
      body.appendChild(p);
      return;
    }

    const note = document.createElement('div');
    note.style.cssText = 'font-size:11.5px;color:var(--muted);margin-bottom:8px';
    note.textContent = 'Removing a folder only unmaps it from KuroShield — your files are never deleted.';
    body.appendChild(note);

    lib.roots.forEach((rootPath) => {
      const row = document.createElement('div');
      row.className = 'list-row';
      row.innerHTML = `<div class="list-row-main"><div class="list-row-title"></div><div class="list-row-sub">Mapped root folder</div></div><button class="icon-btn del" title="Unmap folder">✕</button>`;
      row.querySelector('.list-row-title').textContent = rootPath;
      row.querySelector('.del').onclick = async (e) => {
        e.stopPropagation();
        await window.kuroUI.localLibRemoveRoot(rootPath);
        setTimeout(openLocalRootsModal, 150);
      };
      body.appendChild(row);
    });
  });
}

function openSeriesChapterPicker(seriesKey) {
  const lib = state?.localLibrary || { series: [], progress: {} };
  const s = (lib.series || []).find(x => x.key === seriesKey);
  if (!s) { showToast('Series not found — try clicking Rescan'); return; }
  const prog = lib.progress?.[seriesKey] || null;
  const defaultCh = (prog?.lastChapterPath && s.chapters.find(c => c.path === prog.lastChapterPath)) || s.chapters[0];

  openModal(s.title, (body) => {
    const head = document.createElement('div');
    head.className = 'ch-picker-head';
    if (s.coverUrl) {
      const cov = document.createElement('img');
      cov.className = 'ch-picker-cover';
      cov.src = s.coverUrl;
      head.appendChild(cov);
    }
    const info = document.createElement('div');
    info.style.cssText = 'flex:1;min-width:0';
    const meta = document.createElement('div');
    meta.style.cssText = 'font-size:12px;color:var(--muted);margin-bottom:8px';
    meta.textContent = `${s.chapters.length} chapter(s) • ${s.folderPath}`;
    const resumeBtn = document.createElement('button');
    resumeBtn.className = 'primary-btn';
    resumeBtn.textContent = prog?.lastChapterPath && defaultCh
      ? `▶ Resume: ${defaultCh.title}`
      : `▶ Start Reading: ${defaultCh?.title || 'Chapter 1'}`;
    resumeBtn.onclick = () => {
      closeModal();
      window.kuroUI.localLibOpenChapter(s.key, defaultCh.path);
    };
    info.appendChild(meta);
    info.appendChild(resumeBtn);
    head.appendChild(info);
    body.appendChild(head);

    const search = document.createElement('input');
    search.type = 'text';
    search.placeholder = 'Filter chapters…';
    search.style.cssText = 'width:100%;padding:7px 10px;border-radius:8px;border:1px solid var(--border);background:var(--bg);color:var(--text);font-size:12.5px';
    body.appendChild(search);

    const listEl = document.createElement('div');
    listEl.className = 'ch-list';
    body.appendChild(listEl);

    const renderChapters = (q = '') => {
      const needle = q.trim().toLowerCase();
      listEl.innerHTML = '';
      s.chapters.forEach((ch, idx) => {
        if (needle && !ch.title.toLowerCase().includes(needle)) return;
        const isCurrent = defaultCh && ch.path === defaultCh.path;
        const row = document.createElement('div');
        row.className = 'ch-row' + (isCurrent ? ' current' : '');
        const left = document.createElement('span');
        left.style.cssText = 'overflow:hidden;text-overflow:ellipsis;white-space:nowrap;flex:1';
        left.textContent = `${idx + 1}.  ${ch.title}`;
        const right = document.createElement('span');
        right.style.cssText = 'font-size:11px;color:var(--muted);flex-shrink:0';
        right.textContent = isCurrent && prog?.lastChapterPath
          ? 'Default / Last Read'
          : (ch.kind === 'archive' ? 'CBZ/ZIP' : `${ch.pageCount} pg`);
        row.appendChild(left);
        row.appendChild(right);
        row.onclick = () => {
          closeModal();
          window.kuroUI.localLibOpenChapter(s.key, ch.path);
        };
        listEl.appendChild(row);
      });
    };

    search.oninput = () => renderChapters(search.value);
    renderChapters('');
  });
}

// ---- Modals helper (hides WebContentsView cleanly so modal stays crisp on top!) ----
async function openModal(title, builder) {
  await window.kuroUI.setOverlayActive(true);
  $('modalTitle').textContent = title;
  const body = $('modalBody');
  body.innerHTML = '';
  builder(body);
  $('modalBackdrop').classList.remove('hidden');
}

async function closeModal() {
  if (typeof activeShortcutRecorder === 'function') {
    window.removeEventListener('keydown', activeShortcutRecorder, true);
    activeShortcutRecorder = null;
  }
  isRecordingShortcut = false;
  $('modalBackdrop').classList.add('hidden');
  if ($('readerOverlay').classList.contains('hidden')) {
    await window.kuroUI.setOverlayActive(false);
  }
}

$('modalClose').onclick = closeModal;
$('modalBackdrop').addEventListener('click', (e) => { if (e.target === $('modalBackdrop')) closeModal(); });

// ---- Shields Panel ----
async function openShieldsPanel() {
  const tab = activeTab();
  const url = tab?.url || '';
  const site = await window.kuroUI.getSiteShields(url);
  openModal(`Shields — ${site.domain || 'Global Defaults'}`, (body) => {
    const stats = tab?.stats || { ads: 0, trackers: 0, popups: 0 };
    body.innerHTML = `
      <div class="stats-row" style="grid-template-columns:repeat(3,1fr)">
        <div class="stat-card"><strong class="ember">${stats.ads}</strong><span>Ads Blocked</span></div>
        <div class="stat-card"><strong class="teal-txt">${stats.trackers}</strong><span>Trackers</span></div>
        <div class="stat-card"><strong class="green">${stats.popups}</strong><span>Popups</span></div>
      </div>
      <div class="field-row"><label>Shields Enabled (Ad/Tracker Blocker)</label><input id="shOn" type="checkbox" ${site.shieldsEnabled ? 'checked' : ''} /></div>
      <div class="field-row"><label>Protection Level</label>
        <select id="shLvl">
          <option value="standard" ${site.blockLevel === 'standard' ? 'selected' : ''}>Standard</option>
          <option value="aggressive" ${site.blockLevel === 'aggressive' ? 'selected' : ''}>Aggressive (Brave+)</option>
        </select>
      </div>
      <div class="field-row"><label>Block Popups &amp; Redirects</label><input id="shPop" type="checkbox" ${site.blockPopups ? 'checked' : ''} /></div>
      <div class="field-row"><label>Cosmetic Ad Hiding &amp; Anti-Adblock Defuser</label><input id="shCos" type="checkbox" ${site.cosmeticFiltering ? 'checked' : ''} /></div>
      <div class="field-row"><label>Upgrade HTTP to HTTPS</label><input id="shHttps" type="checkbox" ${site.upgradeHttps ? 'checked' : ''} /></div>
      <div class="btn-row">
        <button id="shZap" class="secondary-btn">⚡ Zap Element (Click Ad)</button>
        <button id="shClean" class="secondary-btn">🧹 Fix Blank Gaps</button>
        <button id="shUpdate" class="primary-btn">↻ Update Filter Lists</button>
      </div>
      <div id="shZappedWrap" style="margin-top:10px;padding:10px;border-radius:10px;background:rgba(255,255,255,0.04);border:1px solid rgba(255,255,255,0.08);${(site.customHideSelectors || []).length ? '' : 'display:none'}">
        <div style="display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:8px">
          <strong id="shZappedTitle" style="font-size:12px">Zapped Elements (${(site.customHideSelectors || []).length})</strong>
          <div style="display:flex;gap:6px">
            <button id="shUndoZap" class="secondary-btn" style="padding:4px 10px;font-size:11.5px">↩ Undo Last</button>
            <button id="shClearZaps" class="secondary-btn" style="padding:4px 10px;font-size:11.5px;color:#ff8f8f">Reset All</button>
          </div>
        </div>
        <div id="shZappedList" style="display:flex;flex-direction:column;gap:5px;max-height:140px;overflow-y:auto"></div>
      </div>
      <div style="font-size:11.5px;color:var(--muted)">Active rules: ${fmtNum(state.ruleCount)} • Local data: ${state.dataDir}</div>
    `;
    const save = (patch) => site.domain
      ? window.kuroUI.updateSiteShields(site.domain, patch)
      : window.kuroUI.updateSettings(patch);
    const renderZapped = (list) => {
      const wrap = body.querySelector('#shZappedWrap');
      const title = body.querySelector('#shZappedTitle');
      const box = body.querySelector('#shZappedList');
      const items = Array.isArray(list) ? list : [];
      wrap.style.display = items.length ? '' : 'none';
      title.textContent = `Zapped Elements (${items.length})`;
      box.innerHTML = '';
      items.slice().reverse().forEach((sel) => {
        const row = document.createElement('div');
        row.style.cssText = 'display:flex;align-items:center;justify-content:space-between;gap:8px;padding:4px 8px;border-radius:6px;background:rgba(0,0,0,0.22);font-size:11.5px';
        const txt = document.createElement('code');
        txt.style.cssText = 'overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:var(--muted);flex:1';
        txt.textContent = sel;
        txt.title = sel;
        const rm = document.createElement('button');
        rm.className = 'secondary-btn';
        rm.style.cssText = 'padding:2px 8px;font-size:11px;flex-shrink:0';
        rm.textContent = 'Undo';
        rm.onclick = async () => {
          const r = await window.kuroUI.removeZap(url, sel);
          renderZapped(r?.remaining || []);
        };
        row.appendChild(txt);
        row.appendChild(rm);
        box.appendChild(row);
      });
    };
    renderZapped(site.customHideSelectors || []);
    body.querySelector('#shOn').onchange = (e) => {
      if (site.domain) save({ shieldsEnabled: e.target.checked });
      else window.kuroUI.updateSettings({ globalShieldsEnabled: e.target.checked });
    };
    body.querySelector('#shLvl').onchange = (e) => save({ blockLevel: e.target.value });
    body.querySelector('#shPop').onchange = (e) => save({ blockPopups: e.target.checked });
    body.querySelector('#shCos').onchange = (e) => save({ cosmeticFiltering: e.target.checked });
    body.querySelector('#shHttps').onchange = (e) => save({ upgradeHttps: e.target.checked });
    body.querySelector('#shZap').onclick = () => { closeModal(); window.kuroUI.toggleZapper(); };
    body.querySelector('#shUndoZap').onclick = async () => {
      const r = await window.kuroUI.undoZap(url);
      renderZapped(r?.remaining || []);
    };
    body.querySelector('#shClearZaps').onclick = async () => {
      await window.kuroUI.clearZaps(url);
      renderZapped([]);
    };
    body.querySelector('#shClean').onclick = () => { closeModal(); window.kuroUI.deepCleanGaps(); };
    body.querySelector('#shUpdate').onclick = async (e) => {
      e.target.disabled = true; e.target.textContent = 'Updating...';
      const res = await window.kuroUI.updateFilterLists();
      e.target.disabled = false; e.target.textContent = '↻ Update Filter Lists';
      showToast(res.ok ? `Updated! ${res.count.toLocaleString()} rules active` : (res.error || 'Update failed'));
    };
  });
}

// ---- YACReader Image Adjustments & Magnifying Glass Panel ----
function openAdjustmentsPanel() {
  const s = state.settings;
  openModal('Magnifying Glass & Image Adjustments (I)', (body) => {
    body.innerHTML = `
      <div style="font-size:12px;font-weight:700;color:var(--ember)">MAGNIFYING GLASS (TOOLBAR 🔍 / CUSTOM SHORTCUT)</div>
      <div style="font-size:11.5px;color:var(--muted);margin-bottom:4px">Middle mouse button works normally (zoom shortcut removed). Open with the 🔍 button or customize the key under Shortcuts (F1).</div>
      <div class="field-row"><label>Loupe Shape</label>
        <select id="lpShape">
          <option value="circle" ${s.loupeShape === 'circle' ? 'selected' : ''}>Circle</option>
          <option value="rect" ${s.loupeShape === 'rect' ? 'selected' : ''}>Rectangle</option>
        </select>
      </div>
      <div class="field-row"><label>Magnification</label><input id="lpZoom" type="range" min="1.5" max="5" step="0.25" value="${s.loupeZoom}" /><span id="lpZoomV" class="val-pill">${Number(s.loupeZoom).toFixed(2)}×</span></div>
      <div class="field-row"><label>Loupe Size</label><input id="lpSize" type="range" min="160" max="520" step="20" value="${s.loupeSize}" /><span id="lpSizeV" class="val-pill">${s.loupeSize}px</span></div>

      <hr style="border:none;border-top:1px solid var(--border)" />
      <div style="font-size:12px;font-weight:700;color:var(--teal)">LIVE IMAGE ADJUSTMENTS</div>
      <div class="btn-row">
        <button id="preNormal" class="secondary-btn">Normal</button>
        <button id="preInk" class="secondary-btn">Crisp Ink</button>
        <button id="preSepia" class="secondary-btn">Paper Sepia</button>
        <button id="preNight" class="secondary-btn">Night Dark</button>
      </div>
      <div class="field-row"><label>Brightness</label><input id="fBri" type="range" min="50" max="180" value="${s.imgBrightness}" /><span id="fBriV" class="val-pill">${s.imgBrightness}%</span></div>
      <div class="field-row"><label>Contrast</label><input id="fCon" type="range" min="50" max="180" value="${s.imgContrast}" /><span id="fConV" class="val-pill">${s.imgContrast}%</span></div>
      <div class="field-row"><label>Saturation</label><input id="fSat" type="range" min="0" max="200" value="${s.imgSaturation}" /><span id="fSatV" class="val-pill">${s.imgSaturation}%</span></div>
      <div class="field-row"><label>Sepia Tone</label><input id="fSep" type="range" min="0" max="100" value="${s.imgSepia}" /><span id="fSepV" class="val-pill">${s.imgSepia}%</span></div>
      <div class="field-row"><label>Blue-Light Warmth</label><input id="fWar" type="range" min="0" max="45" value="${s.imgWarmth}" /><span id="fWarV" class="val-pill">${s.imgWarmth}%</span></div>
      <div class="field-row"><label>Extra Dark Dimmer</label><input id="fDim" type="range" min="0" max="70" value="${s.imgDimmer}" /><span id="fDimV" class="val-pill">${s.imgDimmer}%</span></div>
      <div class="field-row"><label>Auto-Scroll Speed</label><input id="fSpd" type="range" min="0.4" max="8" step="0.2" value="${s.autoScrollSpeed}" /><span id="fSpdV" class="val-pill">${Number(s.autoScrollSpeed).toFixed(1)}×</span></div>
      <div class="field-row"><label>Sharpen Low-Res Scans</label><input id="fShp" type="checkbox" ${s.imgSharpen ? 'checked' : ''} /></div>
      <div class="field-row"><label>Night Invert Colors (D)</label><input id="fInv" type="checkbox" ${s.imgInvert ? 'checked' : ''} /></div>
      <div class="field-row"><label>Seamless Webtoon Fit (Collapse Gaps)</label><input id="fFit" type="checkbox" ${s.webtoonSeamlessFit ? 'checked' : ''} /></div>
      <div class="btn-row"><button id="btnResetAdj" class="danger-btn">Reset Image Adjustments</button></div>
    `;
    const apply = (patch) => {
      window.kuroUI.updateSettings(patch);
      applyReaderFilterCss();
    };
    const bindRange = (id, vid, key, suffix = '%', isFloat = false) => {
      const inp = body.querySelector(id);
      const val = body.querySelector(vid);
      inp.oninput = () => {
        const v = isFloat ? parseFloat(inp.value) : parseInt(inp.value, 10);
        val.textContent = (isFloat ? v.toFixed(1) : v) + suffix;
        apply({ [key]: v });
      };
    };
    body.querySelector('#lpShape').onchange = (e) => apply({ loupeShape: e.target.value });
    bindRange('#lpZoom', '#lpZoomV', 'loupeZoom', '×', true);
    bindRange('#lpSize', '#lpSizeV', 'loupeSize', 'px');
    bindRange('#fBri', '#fBriV', 'imgBrightness');
    bindRange('#fCon', '#fConV', 'imgContrast');
    bindRange('#fSat', '#fSatV', 'imgSaturation');
    bindRange('#fSep', '#fSepV', 'imgSepia');
    bindRange('#fWar', '#fWarV', 'imgWarmth');
    bindRange('#fDim', '#fDimV', 'imgDimmer');
    bindRange('#fSpd', '#fSpdV', 'autoScrollSpeed', '×', true);
    body.querySelector('#fShp').onchange = (e) => apply({ imgSharpen: e.target.checked });
    body.querySelector('#fInv').onchange = (e) => apply({ imgInvert: e.target.checked });
    body.querySelector('#fFit').onchange = (e) => apply({ webtoonSeamlessFit: e.target.checked });

    body.querySelector('#preNormal').onclick = async () => { await window.kuroUI.resetImageAdjustments(); openAdjustmentsPanel(); };
    body.querySelector('#preInk').onclick = () => { apply({ imgBrightness: 104, imgContrast: 128, imgSaturation: 105, imgSharpen: true, imgInvert: false, imgSepia: 0 }); openAdjustmentsPanel(); };
    body.querySelector('#preSepia').onclick = () => { apply({ imgBrightness: 98, imgContrast: 106, imgSepia: 38, imgWarmth: 20, imgInvert: false }); openAdjustmentsPanel(); };
    body.querySelector('#preNight').onclick = () => { apply({ imgBrightness: 92, imgContrast: 112, imgInvert: true, imgDimmer: 18, imgWarmth: 12 }); openAdjustmentsPanel(); };
    body.querySelector('#btnResetAdj').onclick = async () => { await window.kuroUI.resetImageAdjustments(); openAdjustmentsPanel(); };
  });
}

function openLibraryPanel() {
  openModal('Library — Local Shelf & Web Manga', (body) => {
    const btnRow = document.createElement('div');
    btnRow.className = 'btn-row';
    btnRow.style.flexWrap = 'wrap';
    btnRow.innerHTML = `
      <button id="libAddRoot" class="primary-btn">+ Add Local Folder</button>
      <button id="libRescan" class="secondary-btn">↻ Rescan</button>
      <button id="libPushGist" class="secondary-btn">↑ Push Gist</button>
      <button id="libPullGist" class="secondary-btn">↓ Pull Gist</button>
      <button id="libTrackWeb" class="secondary-btn">＋ Track Web Page</button>
    `;
    body.appendChild(btnRow);
    btnRow.querySelector('#libAddRoot').onclick = async () => {
      const r = await window.kuroUI.localLibAddRoot();
      if (r?.ok) setTimeout(openLibraryPanel, 150);
    };
    btnRow.querySelector('#libRescan').onclick = async () => {
      await window.kuroUI.localLibRescan();
      setTimeout(openLibraryPanel, 150);
    };
    btnRow.querySelector('#libPushGist').onclick = async () => {
      await handleLocalLibGistAction('push');
      setTimeout(openLibraryPanel, 200);
    };
    btnRow.querySelector('#libPullGist').onclick = async () => {
      await handleLocalLibGistAction('pull');
      setTimeout(openLibraryPanel, 200);
    };
    btnRow.querySelector('#libTrackWeb').onclick = () => { window.kuroUI.trackCurrentManga(); closeModal(); };

    const localSeries = state?.localLibrary?.series || [];
    const remoteSeries = state?.localLibrary?.remoteSeries || [];
    const hLocal = document.createElement('div');
    hLocal.style.cssText = 'font-size:12px;font-weight:700;color:var(--ember);margin:12px 0 6px';
    hLocal.textContent = `LOCAL MAPPED SERIES (${localSeries.length}${remoteSeries.length ? ` • ${remoteSeries.length} synced cloud` : ''})`;
    body.appendChild(hLocal);

    if (!localSeries.length && !remoteSeries.length) {
      const p = document.createElement('p');
      p.style.cssText = 'color:var(--muted);font-size:12px;margin:0 0 8px';
      p.textContent = 'No local folder mapped yet. Click "+ Add Local Folder" or "↓ Pull Gist" to sync your library!';
      body.appendChild(p);
    } else {
      localSeries.forEach((s) => {
        const prog = state?.localLibrary?.progress?.[s.key];
        const row = document.createElement('div');
        row.className = 'list-row';
        row.innerHTML = `<div class="list-row-main"><div class="list-row-title"></div><div class="list-row-sub"></div></div><button class="secondary-btn" style="padding:4px 9px;font-size:11.5px">Resume</button>`;
        row.querySelector('.list-row-title').textContent = s.title;
        row.querySelector('.list-row-sub').textContent = prog?.lastChapterTitle
          ? `${s.chapters.length} ch • Default: ${prog.lastChapterTitle}`
          : `${s.chapters.length} ch • Start: ${s.chapters[0]?.title || 'Ch 1'}`;
        row.onclick = (e) => {
          if (e.target.tagName === 'BUTTON') {
            closeModal();
            window.kuroUI.localLibOpenSeriesDefault(s.key);
            return;
          }
          openSeriesChapterPicker(s.key);
        };
        body.appendChild(row);
      });
      remoteSeries.forEach((rs) => {
        const row = document.createElement('div');
        row.className = 'list-row';
        row.style.borderStyle = 'dashed';
        row.innerHTML = `<div class="list-row-main"><div class="list-row-title"></div><div class="list-row-sub"></div></div><span style="font-size:11px;font-weight:700;color:#14B8A6;flex-shrink:0">☁ Synced</span>`;
        row.querySelector('.list-row-title').textContent = rs.title;
        row.querySelector('.list-row-sub').textContent = `${rs.chapterCount || (rs.chapters?.length || 0)} ch on ${rs.fromDevice || 'other device'}${rs.lastChapterTitle ? ` • Resume: ${rs.lastChapterTitle}` : ''} (copy file)`;
        row.onclick = () => openCloudSeriesModal(rs);
        body.appendChild(row);
      });
    }

    const hWeb = document.createElement('div');
    hWeb.style.cssText = 'font-size:12px;font-weight:700;color:var(--teal);margin:14px 0 6px';
    hWeb.textContent = `WEB MANGA LIBRARY (${state.library.length})`;
    body.appendChild(hWeb);

    if (!state.library.length) {
      const p = document.createElement('p');
      p.style.cssText = 'color:var(--muted);font-size:12px';
      p.textContent = 'No web manga tracked yet. Open any manga site and click Track!';
      body.appendChild(p);
      return;
    }
    state.library.forEach(m => {
      const row = document.createElement('div');
      row.className = 'list-row';
      row.innerHTML = `<div class="list-row-main"><div class="list-row-title"></div><div class="list-row-sub"></div></div><button class="icon-btn del">🗑</button>`;
      row.querySelector('.list-row-title').textContent = m.title;
      row.querySelector('.list-row-sub').textContent = `${m.status || 'Reading'} • ${m.lastChapterTitle || m.lastReadUrl}`;
      row.onclick = (e) => {
        if (e.target.classList.contains('del')) return;
        closeModal();
        window.kuroUI.navigate(m.lastReadUrl || m.sourceUrl);
      };
      row.querySelector('.del').onclick = (e) => { e.stopPropagation(); window.kuroUI.removeMangaItem(m.id); setTimeout(openLibraryPanel, 120); };
      body.appendChild(row);
    });
  });
}

function openHistoryPanel() {
  openModal('Browsing History', (body) => {
    const clr = document.createElement('button');
    clr.className = 'danger-btn';
    clr.textContent = 'Clear All History';
    clr.onclick = () => { window.kuroUI.clearHistory(); closeModal(); };
    body.appendChild(clr);
    if (!state.history.length) {
      const p = document.createElement('p'); p.style.color = 'var(--muted)'; p.textContent = 'No history yet.'; body.appendChild(p); return;
    }
    state.history.slice(0, 80).forEach(h => {
      const row = document.createElement('div');
      row.className = 'list-row';
      row.innerHTML = `<div class="list-row-main"><div class="list-row-title"></div><div class="list-row-sub"></div></div><button class="icon-btn del">✕</button>`;
      row.querySelector('.list-row-title').textContent = h.title;
      row.querySelector('.list-row-sub').textContent = h.url;
      row.onclick = (e) => { if (!e.target.classList.contains('del')) { closeModal(); window.kuroUI.navigate(h.url); } };
      row.querySelector('.del').onclick = (e) => { e.stopPropagation(); window.kuroUI.removeHistoryItem(h.url); setTimeout(openHistoryPanel, 120); };
      body.appendChild(row);
    });
  });
}

function openBookmarksPanel() {
  openModal('Bookmarks & Manhwa Sites', (body) => {
    state.bookmarks.forEach(b => {
      const row = document.createElement('div');
      row.className = 'list-row';
      row.innerHTML = `<div class="list-row-main"><div class="list-row-title"></div><div class="list-row-sub"></div></div><button class="icon-btn del">✕</button>`;
      row.querySelector('.list-row-title').textContent = b.title;
      row.querySelector('.list-row-sub').textContent = b.url;
      row.onclick = (e) => { if (!e.target.classList.contains('del')) { closeModal(); window.kuroUI.navigate(b.url); } };
      row.querySelector('.del').onclick = (e) => { e.stopPropagation(); window.kuroUI.removeBookmark(b.url); setTimeout(openBookmarksPanel, 120); };
      body.appendChild(row);
    });
  });
}

function openMenuPanel() {
  openModal('KuroShield Menu & Tools', (body) => {
    body.innerHTML = `
      <div class="btn-row">
        <button id="mCbz" class="primary-btn">Open Local CBZ / ZIP</button>
        <button id="mFld" class="secondary-btn">Open Image Folder</button>
        <button id="mReader" class="secondary-btn">📖 Web Reader Mode</button>
        <button id="mSync" class="secondary-btn">⇄ Phone ↔ PC Sync</button>
      </div>
      <div class="btn-row">
        <button id="mPrevCh" class="secondary-btn">‹ Prev Chapter (P)</button>
        <button id="mNextCh" class="secondary-btn">Next Chapter (N) ›</button>
        <button id="mZoomOut" class="secondary-btn">Zoom −</button>
        <button id="mZoom0" class="secondary-btn">100%</button>
        <button id="mZoomIn" class="secondary-btn">Zoom +</button>
      </div>
      <div class="btn-row">
        <button id="mHist" class="secondary-btn">History</button>
        <button id="mBm" class="secondary-btn">Bookmarks</button>
        <button id="mLib" class="secondary-btn">Library</button>
        <button id="mKeys" class="secondary-btn">Shortcuts (?)</button>
        <button id="mClear" class="danger-btn">Clear Browsing Data</button>
      </div>
      <div class="field-row"><label>Search Engine</label>
        <select id="mSearch">
          <option value="brave" ${state.settings.searchEngine === 'brave' ? 'selected' : ''}>Brave Search</option>
          <option value="duckduckgo" ${state.settings.searchEngine === 'duckduckgo' ? 'selected' : ''}>DuckDuckGo</option>
          <option value="google" ${state.settings.searchEngine === 'google' ? 'selected' : ''}>Google</option>
          <option value="bing" ${state.settings.searchEngine === 'bing' ? 'selected' : ''}>Bing</option>
        </select>
      </div>
      <div class="field-row"><label>Restore Open Tabs on Restart</label><input id="mRest" type="checkbox" ${state.settings.restoreTabsOnStart ? 'checked' : ''} /></div>
    `;
    body.querySelector('#mCbz').onclick = () => { closeModal(); window.kuroUI.openLocalArchive(); };
    body.querySelector('#mFld').onclick = () => { closeModal(); window.kuroUI.openLocalFolder(); };
    body.querySelector('#mReader').onclick = () => { closeModal(); window.kuroUI.extractChapter(); };
    body.querySelector('#mSync').onclick = openSyncPanel;
    body.querySelector('#mPrevCh').onclick = () => { closeModal(); window.kuroUI.jumpChapter('prev'); };
    body.querySelector('#mNextCh').onclick = () => { closeModal(); window.kuroUI.jumpChapter('next'); };
    body.querySelector('#mZoomOut').onclick = () => window.kuroUI.pageZoom(-0.15);
    body.querySelector('#mZoom0').onclick = () => window.kuroUI.pageZoomReset();
    body.querySelector('#mZoomIn').onclick = () => window.kuroUI.pageZoom(0.15);
    body.querySelector('#mHist').onclick = openHistoryPanel;
    body.querySelector('#mBm').onclick = openBookmarksPanel;
    body.querySelector('#mLib').onclick = openLibraryPanel;
    body.querySelector('#mKeys').onclick = openShortcutsPanel;
    body.querySelector('#mClear').onclick = () => { window.kuroUI.clearBrowsingData(); closeModal(); };
    body.querySelector('#mSearch').onchange = (e) => window.kuroUI.updateSettings({ searchEngine: e.target.value });
    body.querySelector('#mRest').onchange = (e) => window.kuroUI.updateSettings({ restoreTabsOnStart: e.target.checked });
  });
}

async function openSyncPanel() {
  const s = (await window.kuroUI.getSyncState()) || {
    enabled: false, token: '', gistId: '', passphrase: '',
    liveMirrorTabs: true, syncLibrary: true, syncBookmarks: true, syncScroll: true,
    statusMessage: 'Not configured'
  };
  openModal('Cloud Sync — Phone ↔ Windows PC', (body) => {
    body.innerHTML = `
      <div id="syncStatusBox" style="padding:10px 12px;border-radius:10px;background:var(--elevated);border:1px solid var(--border);font-size:12.5px;color:${s.enabled && s.configured ? 'var(--green)' : 'var(--muted)'}">
        <strong>Status:</strong> <span id="syncStatusTxt"></span><br/>
        <span style="color:var(--muted);font-size:11.5px">Works on 4G/5G mobile data, hotspot &amp; Wi-Fi — no home Wi-Fi or servers needed.</span>
      </div>
      <div style="display:flex;flex-direction:column;gap:8px">
        <label style="font-size:12px;color:var(--muted)">GitHub Token (only needs <code>gist</code> permission)</label>
        <input id="syTok" type="password" placeholder="ghp_... or github_pat_..." style="background:var(--elevated);border:1px solid var(--border);color:var(--text);padding:8px 10px;border-radius:8px;user-select:text" />
        <label style="font-size:12px;color:var(--muted)">Secret Gist ID (leave blank and click Create Gist)</label>
        <input id="syId" type="text" placeholder="e.g. a1b2c3d4e5f6..." style="background:var(--elevated);border:1px solid var(--border);color:var(--text);padding:8px 10px;border-radius:8px;user-select:text" />
        <label style="font-size:12px;color:var(--muted)">Encryption Passphrase (optional, AES-256-GCM — must match Android)</label>
        <input id="syPass" type="password" placeholder="Optional secret passphrase" style="background:var(--elevated);border:1px solid var(--border);color:var(--text);padding:8px 10px;border-radius:8px;user-select:text" />
      </div>
      <div class="field-row"><label>Enable Auto-Sync</label><input id="syOn" type="checkbox" ${s.enabled ? 'checked' : ''} /></div>
      <div class="field-row"><label>Sync Interval</label>
        <select id="syInt">
          <option value="1" ${Number(s.syncIntervalMinutes || 10) === 1 ? 'selected' : ''}>Every 1 min</option>
          <option value="5" ${Number(s.syncIntervalMinutes || 10) === 5 ? 'selected' : ''}>Every 5 mins</option>
          <option value="10" ${Number(s.syncIntervalMinutes || 10) === 10 ? 'selected' : ''}>Every 10 mins (Default)</option>
          <option value="15" ${Number(s.syncIntervalMinutes || 10) === 15 ? 'selected' : ''}>Every 15 mins</option>
          <option value="30" ${Number(s.syncIntervalMinutes || 10) === 30 ? 'selected' : ''}>Every 30 mins</option>
          <option value="60" ${Number(s.syncIntervalMinutes || 10) === 60 ? 'selected' : ''}>Every 60 mins</option>
        </select>
      </div>
      <div class="field-row"><label>Live Mirror Open Tabs &amp; Active Page</label><input id="syMirror" type="checkbox" ${s.liveMirrorTabs ? 'checked' : ''} /></div>
      <div class="field-row"><label>Sync Manga Library &amp; Progress</label><input id="syLib" type="checkbox" ${s.syncLibrary ? 'checked' : ''} /></div>
      <div class="field-row"><label>Sync Bookmarks &amp; Scroll Positions</label><input id="syBm" type="checkbox" ${s.syncBookmarks ? 'checked' : ''} /></div>
      <div class="btn-row">
        <button id="sySave" class="primary-btn">Save &amp; Connect</button>
        <button id="syCreate" class="secondary-btn">Create Secret Gist</button>
        <button id="syCopy" class="secondary-btn">Copy Gist ID</button>
        <button id="syPush" class="secondary-btn">↑ Push Now</button>
        <button id="syPull" class="secondary-btn">↓ Pull Now</button>
      </div>
      <details style="background:var(--elevated);border:1px solid var(--border);border-radius:10px;padding:10px 12px;font-size:12px;color:var(--muted)">
        <summary style="cursor:pointer;font-weight:700;color:var(--text)">How It Works (3-Step Setup)</summary>
        <ol style="margin:8px 0 0 18px;display:flex;flex-direction:column;gap:4px">
          <li>Create a GitHub token at <strong>github.com/settings/tokens</strong> with ONLY the <strong>gist</strong> permission.</li>
          <li>Paste the token here (or on Android) and click <strong>Create Secret Gist</strong>. Add an optional passphrase for AES-256 encryption.</li>
          <li>Paste the <strong>same Token, Gist ID &amp; Passphrase</strong> into the other device and click <strong>Save &amp; Connect</strong>.</li>
        </ol>
        <p style="margin-top:8px">Private tabs, logins/cookies, and local CBZ/CBR/PDF files are <strong>never</strong> synced.</p>
      </details>
    `;
    body.querySelector('#syncStatusTxt').textContent = s.statusMessage || 'Not configured';
    body.querySelector('#syTok').value = s.token || '';
    body.querySelector('#syId').value = s.gistId || '';
    body.querySelector('#syPass').value = s.passphrase || '';

    const collectPatch = () => ({
      enabled: body.querySelector('#syOn').checked,
      syncIntervalMinutes: Number(body.querySelector('#syInt').value || 10),
      token: body.querySelector('#syTok').value.trim(),
      gistId: body.querySelector('#syId').value.trim(),
      passphrase: body.querySelector('#syPass').value,
      liveMirrorTabs: body.querySelector('#syMirror').checked,
      syncLibrary: body.querySelector('#syLib').checked,
      syncBookmarks: body.querySelector('#syBm').checked,
      syncScroll: body.querySelector('#syBm').checked
    });

    body.querySelector('#sySave').onclick = async () => {
      const patch = collectPatch();
      if (patch.token && !patch.gistId) {
        const btn = body.querySelector('#sySave');
        btn.disabled = true; btn.textContent = 'Creating Gist...';
        const res = await window.kuroUI.createSyncGist(patch.token, patch.passphrase);
        btn.disabled = false; btn.textContent = 'Save & Connect';
        if (res.ok) {
          body.querySelector('#syId').value = res.gistId;
          body.querySelector('#syOn').checked = true;
          await window.kuroUI.updateSyncConfig({ ...patch, gistId: res.gistId, enabled: true });
          body.querySelector('#syncStatusTxt').textContent = `Created & synced! Gist ID: ${res.gistId}`;
          showToast('Secret Gist created! Copy Gist ID to Android.');
        } else {
          body.querySelector('#syncStatusTxt').textContent = `Error: ${res.error}`;
          showToast(res.error || 'Failed to create Gist');
        }
        return;
      }
      const res = await window.kuroUI.updateSyncConfig(patch);
      body.querySelector('#syncStatusTxt').textContent = res?.statusMessage || 'Saved';
      showToast(res?.enabled && res?.configured ? 'Sync enabled!' : 'Sync settings saved');
    };
    body.querySelector('#syCreate').onclick = async (e) => {
      const tok = body.querySelector('#syTok').value.trim();
      const pass = body.querySelector('#syPass').value;
      if (!tok) return showToast('Paste your GitHub token first');
      e.target.disabled = true; e.target.textContent = 'Creating...';
      const res = await window.kuroUI.createSyncGist(tok, pass);
      e.target.disabled = false; e.target.textContent = 'Create Secret Gist';
      if (res.ok) {
        body.querySelector('#syId').value = res.gistId;
        body.querySelector('#syOn').checked = true;
        body.querySelector('#syncStatusTxt').textContent = `Created & synced! Gist ID: ${res.gistId}`;
        showToast('Secret Gist created! Copy ID to Android.');
      } else {
        body.querySelector('#syncStatusTxt').textContent = `Error: ${res.error}`;
        showToast(res.error || 'Failed to create Gist');
      }
    };
    body.querySelector('#syCopy').onclick = async () => {
      const id = body.querySelector('#syId').value.trim();
      if (!id) return showToast('No Gist ID yet');
      await navigator.clipboard.writeText(id);
      showToast('Copied Gist ID!');
    };
    body.querySelector('#syPush').onclick = async () => {
      await window.kuroUI.updateSyncConfig(collectPatch());
      const res = await window.kuroUI.syncPushNow();
      body.querySelector('#syncStatusTxt').textContent = res.ok ? res.message : `Error: ${res.error}`;
      showToast(res.ok ? res.message : res.error);
    };
    body.querySelector('#syPull').onclick = async () => {
      await window.kuroUI.updateSyncConfig(collectPatch());
      const res = await window.kuroUI.syncPullNow();
      body.querySelector('#syncStatusTxt').textContent = res.ok ? res.message : `Error: ${res.error}`;
      showToast(res.ok ? res.message : res.error);
    };
  });
}

const DEFAULT_SHORTCUTS_UI = {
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

const SHORTCUT_DEFS = [
  ['fullscreen', 'Toggle Fullscreen (Locked)'],
  ['fullscreenAlt', 'Fullscreen Alternate Key'],
  ['zoomIn', 'Zoom In'],
  ['zoomOut', 'Zoom Out'],
  ['zoomReset', 'Reset Zoom (100%)'],
  ['reader', 'Open Reader Mode'],
  ['autoScroll', 'Toggle Auto-Scroll'],
  ['nextChapter', 'Next Chapter'],
  ['prevChapter', 'Previous Chapter'],
  ['scrollDown', 'Scroll Down'],
  ['scrollUp', 'Scroll Up'],
  ['adjustments', 'Image Adjustments'],
  ['toggleInvert', 'Night Invert'],
  ['loupeToggle', 'Magnifying Glass (Loupe)'],
  ['loupeShape', 'Loupe Shape (Circle / Rect)'],
  ['loupeSmaller', 'Loupe Smaller'],
  ['loupeLarger', 'Loupe Larger'],
  ['newTab', 'New Tab'],
  ['closeTab', 'Close Tab'],
  ['focusUrl', 'Focus Address Bar'],
  ['find', 'Find in Page'],
  ['openLocal', 'Open Local CBZ / ZIP'],
  ['help', 'Open Shortcuts Editor']
];

let isRecordingShortcut = false;
let activeShortcutRecorder = null;

function eventToCombo(e) {
  const keyRaw = e.key || '';
  if (['Control', 'Shift', 'Alt', 'Meta'].includes(keyRaw)) return '';
  const parts = [];
  if (e.ctrlKey) parts.push('Ctrl');
  if (e.altKey) parts.push('Alt');
  if (e.shiftKey) parts.push('Shift');
  if (e.metaKey) parts.push('Meta');
  let k = keyRaw;
  if (k === ' ') k = 'Space';
  else if (k === '+') k = '=';
  else if (k === '_') k = '-';
  else if (k.length === 1) k = k.toUpperCase();
  if (k.length === 1 && !/[A-Z0-9]/.test(k) && parts.length === 1 && parts[0] === 'Shift') {
    parts.length = 0;
  }
  parts.push(k);
  return parts.join('+');
}

function matchesCombo(e, combo) {
  if (!combo || typeof combo !== 'string') return false;
  const ev = eventToCombo(e);
  if (!ev) return false;
  const norm = (s) => s.trim().toLowerCase().replace(/\s+/g, '').replace('ctrl++', 'ctrl+=').replace('ctrl+_', 'ctrl+-');
  return norm(ev) === norm(combo);
}

function currentShortcuts() {
  return { ...DEFAULT_SHORTCUTS_UI, ...(state?.settings?.shortcuts || {}) };
}

function openShortcutsPanel() {
  openModal('Keyboard Shortcuts — Click Edit to Customize', (body) => {
    const info = document.createElement('div');
    info.style.cssText = 'font-size:12px;color:var(--muted);margin-bottom:8px;line-height:1.4';
    info.innerHTML = 'Mouse: <strong>Ctrl + Mouse Wheel</strong> zooms page/reader • <strong>Middle Mouse</strong> works normally (zoom shortcut removed) • <strong>Esc</strong> or <strong>F11</strong> exits locked fullscreen.';
    body.appendChild(info);

    const listEl = document.createElement('div');
    listEl.className = 'shortcut-list';
    body.appendChild(listEl);

    const footer = document.createElement('div');
    footer.className = 'btn-row';
    footer.style.marginTop = '10px';
    footer.innerHTML = '<button id="scResetAll" class="secondary-btn">↺ Reset All Defaults</button>';
    body.appendChild(footer);

    const stopRecording = () => {
      if (activeShortcutRecorder) {
        window.removeEventListener('keydown', activeShortcutRecorder, true);
        activeShortcutRecorder = null;
      }
      isRecordingShortcut = false;
    };

    const renderList = () => {
      stopRecording();
      const map = currentShortcuts();
      listEl.innerHTML = '';
      SHORTCUT_DEFS.forEach(([id, label]) => {
        const val = map[id] || '';
        const row = document.createElement('div');
        row.className = 'shortcut-edit-row';

        const lbl = document.createElement('span');
        lbl.className = 'sc-label';
        lbl.textContent = label;

        const actions = document.createElement('div');
        actions.className = 'sc-actions';

        const kbd = document.createElement('kbd');
        kbd.className = 'sc-key' + (val ? '' : ' empty');
        kbd.textContent = val || 'Disabled';

        const btnEdit = document.createElement('button');
        btnEdit.className = 'secondary-btn';
        btnEdit.style.cssText = 'padding:3px 9px;font-size:11.5px';
        btnEdit.textContent = 'Edit';
        btnEdit.onclick = () => {
          if (isRecordingShortcut) { renderList(); return; }
          isRecordingShortcut = true;
          kbd.className = 'sc-key recording';
          kbd.textContent = 'Press keys…';
          btnEdit.textContent = 'Cancel';

          activeShortcutRecorder = async (ev) => {
            ev.preventDefault();
            ev.stopPropagation();
            if (ev.key === 'Escape') { renderList(); return; }
            const combo = eventToCombo(ev);
            if (!combo) return;
            const nextMap = { ...currentShortcuts() };
            let clearedName = '';
            const norm = (s) => (s || '').trim().toLowerCase();
            for (const [otherId, otherLabel] of SHORTCUT_DEFS) {
              if (otherId !== id && norm(nextMap[otherId]) === norm(combo)) {
                nextMap[otherId] = '';
                clearedName = otherLabel;
              }
            }
            nextMap[id] = combo;
            if (state?.settings) state.settings.shortcuts = nextMap;
            await window.kuroUI.updateSettings({ shortcuts: nextMap });
            showToast(clearedName ? `Bound ${combo} to ${label} (cleared ${clearedName})` : `Saved ${label}: ${combo}`);
            renderList();
          };
          window.addEventListener('keydown', activeShortcutRecorder, true);
        };

        const btnClear = document.createElement('button');
        btnClear.className = 'secondary-btn';
        btnClear.style.cssText = 'padding:3px 8px;font-size:11.5px;color:#ff8f8f';
        btnClear.textContent = '✕';
        btnClear.title = 'Disable this shortcut';
        btnClear.disabled = !val;
        btnClear.onclick = async () => {
          const nextMap = { ...currentShortcuts(), [id]: '' };
          if (state?.settings) state.settings.shortcuts = nextMap;
          await window.kuroUI.updateSettings({ shortcuts: nextMap });
          showToast(`Disabled shortcut: ${label}`);
          renderList();
        };

        actions.appendChild(kbd);
        actions.appendChild(btnEdit);
        actions.appendChild(btnClear);
        row.appendChild(lbl);
        row.appendChild(actions);
        listEl.appendChild(row);
      });
    };

    footer.querySelector('#scResetAll').onclick = async () => {
      const defaults = { ...DEFAULT_SHORTCUTS_UI };
      if (state?.settings) state.settings.shortcuts = defaults;
      await window.kuroUI.updateSettings({ shortcuts: defaults });
      showToast('All shortcuts reset to defaults');
      renderList();
    };

    renderList();
  });
}

// ---- Native YACReader-Style Reader Overlay (True Fullscreen + Lossless + Virtualized) ----
let readerZoom = 1.0;
let readerHudVisible = false;
let rdAutoScrollActive = false;
let rdAutoRaf = null;
let rdAutoLastTs = 0;
let rdAutoAccum = 0;
let rdScrollSaveTimer = null;
let rdScrollRafPending = false;
let rdWasFullscreenBeforeOpen = false;

function setReaderHudVisible(visible) {
  readerHudVisible = !!visible;
  $('readerOverlay').classList.toggle('hud-hidden', !readerHudVisible);
}

function stopReaderAutoScroll() {
  rdAutoScrollActive = false;
  if (rdAutoRaf) { cancelAnimationFrame(rdAutoRaf); rdAutoRaf = null; }
  rdAutoLastTs = 0;
  rdAutoAccum = 0;
  $('rdAutoScroll')?.classList.remove('active');
}

function startReaderAutoScroll() {
  if ($('readerOverlay').classList.contains('hidden')) return;
  if ($('rdMode').value !== 'webtoon') {
    showToast('Auto-scroll works in Webtoon (Vertical) mode');
    return;
  }
  stopReaderAutoScroll();
  rdAutoScrollActive = true;
  $('rdAutoScroll')?.classList.add('active');
  const stage = $('readerStage');
  const tick = (ts) => {
    if (!rdAutoScrollActive || $('readerOverlay').classList.contains('hidden')) {
      stopReaderAutoScroll();
      return;
    }
    if (!rdAutoLastTs) rdAutoLastTs = ts;
    const dt = Math.min(64, ts - rdAutoLastTs) / 1000;
    rdAutoLastTs = ts;
    const spd = Math.max(0.4, Number(state?.settings?.autoScrollSpeed) || 1.5);
    rdAutoAccum += spd * 115 * dt;
    const whole = Math.trunc(rdAutoAccum);
    if (whole > 0) {
      rdAutoAccum -= whole;
      stage.scrollTop += whole;
      if (stage.scrollTop + stage.clientHeight >= stage.scrollHeight - 2) {
        stopReaderAutoScroll();
        return;
      }
    }
    rdAutoRaf = requestAnimationFrame(tick);
  };
  rdAutoRaf = requestAnimationFrame(tick);
}

function toggleReaderAutoScroll() {
  if (rdAutoScrollActive) {
    stopReaderAutoScroll();
    showToast('Auto-scroll paused');
  } else {
    startReaderAutoScroll();
    showToast(`Auto-scroll ON (${Number(state?.settings?.autoScrollSpeed || 1.5).toFixed(1)}×)`);
  }
}

function preloadNearbyPages(urls, centerIdx) {
  for (let off = 1; off <= 3; off++) {
    const u = urls[centerIdx + off];
    if (u) {
      const im = new Image();
      im.decoding = 'async';
      im.src = u;
    }
  }
}

function applyReaderFitAndBg() {
  const stage = $('readerStage');
  const fit = state?.settings?.readerFit || 'fitWidth';
  const bg = state?.settings?.readerBg || '#000000';
  const gap = Math.max(0, Number(state?.settings?.readerGap) || 0);
  stage.classList.remove('fit-fitWidth', 'fit-original', 'fit-wide', 'fit-fitHeight');
  stage.classList.add(`fit-${fit}`);
  stage.style.background = bg;
  $('readerOverlay').style.background = bg;
  stage.style.gap = stage.classList.contains('webtoon') ? `${gap}px` : '';
  if ($('rdFit')) $('rdFit').value = fit;
  if ($('rdBg')) $('rdBg').value = bg;
  if ($('rdGap')) $('rdGap').classList.toggle('active', gap > 0);
}

function applyReaderZoom() {
  const stage = $('readerStage');
  const imgs = stage.querySelectorAll('img');
  if (readerZoom === 1.0) {
    imgs.forEach(img => {
      img.style.width = '';
      img.style.maxWidth = '';
      img.style.transform = '';
      img.style.transformOrigin = '';
    });
    return;
  }
  if (stage.classList.contains('webtoon')) {
    const fit = state?.settings?.readerFit || 'fitWidth';
    const base = fit === 'wide' ? 1150 : 960;
    const w = Math.round(base * readerZoom);
    imgs.forEach(img => {
      img.style.width = `${w}px`;
      img.style.maxWidth = 'none';
      img.style.transform = '';
    });
  } else {
    imgs.forEach(img => {
      img.style.transform = `scale(${readerZoom})`;
      img.style.transformOrigin = 'center center';
    });
  }
}

function applyReaderFilterCss() {
  const s = state?.settings;
  if (!s) return;
  const parts = [];
  if (s.imgBrightness !== 100) parts.push(`brightness(${s.imgBrightness}%)`);
  if (s.imgContrast !== 100) parts.push(`contrast(${s.imgContrast}%)`);
  if (s.imgSaturation !== 100) parts.push(`saturate(${s.imgSaturation}%)`);
  if (s.imgSepia > 0) parts.push(`sepia(${s.imgSepia}%)`);
  if (s.imgInvert) parts.push('invert(0.92) hue-rotate(180deg)');
  // Leave filter empty when at defaults so Chromium avoids offscreen layer blur/RAM cost
  $('readerStage').style.filter = parts.length ? parts.join(' ') : '';
}

function saveLocalReaderProgress() {
  if (!readerChapter?.isLocal || !readerChapter?.seriesKey || !readerChapter?.chapterPath) return;
  const total = readerChapter.imageUrls?.length || 0;
  window.kuroUI.localLibSaveProgress({
    seriesKey: readerChapter.seriesKey,
    chapterPath: readerChapter.chapterPath,
    pageIndex: readerPageIdx,
    totalPages: total
  });
}

function openReader(chapter) {
  const tabId = chapter.tabId || state?.activeTabId || null;
  const isSameTab = !!(tabId && activeReaderTabId === tabId);
  const wasHidden = $('readerOverlay').classList.contains('hidden');
  if (wasHidden) rdWasFullscreenBeforeOpen = !!state?.isFullscreen;
  if (activeReaderTabId && activeReaderTabId !== tabId) {
    saveActiveReaderTabSnapshot();
  }
  stopReaderAutoScroll();
  readerChapter = chapter;
  const maxIdx = Math.max(0, (chapter.imageUrls?.length || 1) - 1);
  readerPageIdx = Math.max(0, Math.min(maxIdx, Number(chapter.initialPageIndex) || 0));
  readerZoom = 1.0;
  activeReaderTabId = tabId;
  if (tabId) {
    readerTabStates.set(tabId, {
      chapter,
      pageIdx: readerPageIdx,
      scrollTop: 0,
      zoom: 1.0,
      hudVisible: false
    });
  }
  $('rdMangaTitle').textContent = chapter.mangaTitle || 'Manga Reader';
  $('rdChapterTitle').textContent = chapter.chapterTitle || '';
  $('rdMode').value = state?.settings?.readerMode || 'webtoon';
  const hasPrev = !!(chapter.prevChapter || chapter.prevChapterUrl);
  const hasNext = !!(chapter.nextChapter || chapter.nextChapterUrl);
  $('rdPrevCh').disabled = !hasPrev;
  $('rdNextCh').disabled = !hasNext;
  $('rdChapters').classList.toggle('hidden', !chapter.seriesKey);
  $('rdSlider').max = maxIdx;
  $('readerOverlay').classList.remove('hidden');

  // Always hide controls initially so only Esc / double right-click reveals Next Chapter.
  // Enter fullscreen on fresh reader tab open; keep window/fullscreen state when reusing an open tab.
  setReaderHudVisible(false);
  if (!isSameTab) {
    window.kuroUI.toggleFullscreen(true);
  }
  $('readerOverlay').classList.toggle('is-fullscreen', !isSameTab || !!state?.isFullscreen);

  applyReaderFilterCss();
  renderReaderStage();
  const stage = $('readerStage');
  if ($('rdMode').value === 'webtoon') {
    if (readerPageIdx > 0) {
      const target = stage.querySelectorAll('img')[readerPageIdx];
      if (target) setTimeout(() => { try { target.scrollIntoView({ behavior: 'auto', block: 'start' }); } catch {} }, 60);
    } else {
      stage.scrollTop = 0;
    }
  }
  if (!isSameTab) {
    showToast('Opened in Reader tab • F11 shows tabs • Esc or double right-click for Next Chapter');
  }
}

function renderReaderStage() {
  if (!readerChapter) return;
  const stage = $('readerStage');
  const mode = $('rdMode').value;
  const urls = readerChapter.imageUrls;
  stage.innerHTML = '';
  stage.className = '';
  if (mode === 'webtoon') {
    stage.classList.add('webtoon');
    urls.forEach((u, idx) => {
      const img = document.createElement('img');
      img.decoding = 'async';
      img.loading = idx < 6 ? 'eager' : 'lazy';
      if (idx < 3) img.fetchPriority = 'high';
      img.dataset.idx = String(idx);
      img.src = u;
      stage.appendChild(img);
    });
    const hasPrev = !!(readerChapter.prevChapter || readerChapter.prevChapterUrl);
    const hasNext = !!(readerChapter.nextChapter || readerChapter.nextChapterUrl);
    if (hasPrev || hasNext || readerChapter.seriesKey) {
      const foot = document.createElement('div');
      foot.className = 'chapter-end-nav';
      if (hasPrev) {
        const bPrev = document.createElement('button');
        bPrev.className = 'secondary-btn';
        bPrev.textContent = readerChapter.prevChapter ? `‹ Prev: ${readerChapter.prevChapter.title}` : '‹ Previous Chapter';
        bPrev.onclick = () => $('rdPrevCh').click();
        foot.appendChild(bPrev);
      }
      if (readerChapter.seriesKey) {
        const bList = document.createElement('button');
        bList.className = 'secondary-btn';
        bList.textContent = '☰ Chapters';
        bList.onclick = () => $('rdChapters').click();
        foot.appendChild(bList);
      }
      if (hasNext) {
        const bNext = document.createElement('button');
        bNext.className = 'primary-btn';
        bNext.textContent = readerChapter.nextChapter ? `Next: ${readerChapter.nextChapter.title} ›` : 'Next Chapter ›';
        bNext.onclick = () => $('rdNextCh').click();
        foot.appendChild(bNext);
      }
      stage.appendChild(foot);
    }
  } else if (mode === 'spread') {
    stage.classList.add('spread');
    const a = document.createElement('img'); a.decoding = 'async'; a.src = urls[readerPageIdx] || '';
    const b = document.createElement('img'); b.decoding = 'async'; b.src = urls[readerPageIdx + 1] || '';
    // Standard manga double-page spread order: RTL puts higher page on the left
    if (state?.settings?.readerMode === 'rtl' && urls[readerPageIdx + 1]) {
      stage.appendChild(b);
      stage.appendChild(a);
    } else {
      stage.appendChild(a);
      if (urls[readerPageIdx + 1]) stage.appendChild(b);
    }
    preloadNearbyPages(urls, readerPageIdx + 1);
  } else {
    stage.classList.add('single');
    const img = document.createElement('img');
    img.decoding = 'async';
    img.fetchPriority = 'high';
    img.src = urls[readerPageIdx] || '';
    stage.appendChild(img);
    preloadNearbyPages(urls, readerPageIdx);
  }
  applyReaderFitAndBg();
  applyReaderZoom();
  $('rdSlider').value = readerPageIdx;
  $('rdPageInfo').textContent = `${readerPageIdx + 1} / ${urls.length}`;
}

function rdStep(delta) {
  if (!readerChapter) return;
  const mode = $('rdMode').value;
  const step = mode === 'spread' ? 2 : 1;
  readerPageIdx = Math.max(0, Math.min(readerChapter.imageUrls.length - 1, readerPageIdx + delta * step));
  saveLocalReaderProgress();
  if (mode === 'webtoon') {
    const target = $('readerStage').querySelectorAll('img')[readerPageIdx];
    if (target) target.scrollIntoView({ behavior: 'smooth', block: 'start' });
    $('rdSlider').value = readerPageIdx;
    $('rdPageInfo').textContent = `${readerPageIdx + 1} / ${readerChapter.imageUrls.length}`;
  } else {
    renderReaderStage();
  }
}

// Smooth rAF-throttled page tracker for Webtoon vertical scrolling
$('readerStage').addEventListener('scroll', () => {
  if (!readerChapter || $('rdMode').value !== 'webtoon' || rdScrollRafPending) return;
  rdScrollRafPending = true;
  requestAnimationFrame(() => {
    rdScrollRafPending = false;
    const stage = $('readerStage');
    const imgs = stage.querySelectorAll('img');
    if (!imgs.length) return;
    const mid = stage.scrollTop + stage.clientHeight * 0.35;
    let found = readerPageIdx;
    for (let i = 0; i < imgs.length; i++) {
      const top = imgs[i].offsetTop;
      const bottom = top + (imgs[i].offsetHeight || 1400);
      if (bottom >= mid) { found = i; break; }
    }
    if (found !== readerPageIdx) {
      readerPageIdx = found;
      $('rdSlider').value = readerPageIdx;
      $('rdPageInfo').textContent = `${readerPageIdx + 1} / ${readerChapter.imageUrls.length}`;
      clearTimeout(rdScrollSaveTimer);
      rdScrollSaveTimer = setTimeout(saveLocalReaderProgress, 650);
    }
  });
}, { passive: true });

function exitReader(goHome = false, keepTabForNav = false) {
  const closingTabId = activeReaderTabId;
  stopReaderAutoScroll();
  saveLocalReaderProgress();
  if (closingTabId) readerTabStates.delete(closingTabId);
  activeReaderTabId = null;
  $('readerOverlay').classList.add('hidden');
  setReaderHudVisible(false);
  rdLoupeActive = false;
  $('rdLoupeEl').classList.add('hidden');
  if (!rdWasFullscreenBeforeOpen && state?.isFullscreen) {
    window.kuroUI.toggleFullscreen(false);
  }
  window.kuroUI.setOverlayActive(false);
  if (goHome) {
    window.kuroUI.navigate(HOME_URL);
  } else if (!keepTabForNav && closingTabId) {
    window.kuroUI.closeTab(closingTabId);
  }
}

$('rdClose').onclick = () => exitReader(false);
$('rdHome').onclick = () => exitReader(true);
$('rdChapters').onclick = () => {
  if (readerChapter?.seriesKey) openSeriesChapterPicker(readerChapter.seriesKey);
};
$('rdMode').onchange = (e) => {
  stopReaderAutoScroll();
  window.kuroUI.updateSettings({ readerMode: e.target.value });
  renderReaderStage();
};
$('rdFit').onchange = (e) => {
  const fit = e.target.value;
  if (state?.settings) state.settings.readerFit = fit;
  readerZoom = 1.0;
  window.kuroUI.updateSettings({ readerFit: fit });
  applyReaderFitAndBg();
  applyReaderZoom();
  showToast(`Fit: ${e.target.options[e.target.selectedIndex].text}`);
};
$('rdBg').onchange = (e) => {
  const bg = e.target.value;
  if (state?.settings) state.settings.readerBg = bg;
  window.kuroUI.updateSettings({ readerBg: bg });
  applyReaderFitAndBg();
};
$('rdGap').onclick = () => {
  const next = (Number(state?.settings?.readerGap) || 0) > 0 ? 0 : 12;
  if (state?.settings) state.settings.readerGap = next;
  window.kuroUI.updateSettings({ readerGap: next });
  applyReaderFitAndBg();
  showToast(next > 0 ? 'Panel gap: 12px' : 'Seamless Webtoon: 0px gap');
};
$('rdAutoScroll').onclick = toggleReaderAutoScroll;
$('rdPrevPage').onclick = () => rdStep($('rdMode').value === 'rtl' ? 1 : -1);
$('rdNextPage').onclick = () => rdStep($('rdMode').value === 'rtl' ? -1 : 1);
$('rdSlider').oninput = (e) => {
  readerPageIdx = parseInt(e.target.value, 10);
  saveLocalReaderProgress();
  if ($('rdMode').value === 'webtoon') {
    const target = $('readerStage').querySelectorAll('img')[readerPageIdx];
    if (target) target.scrollIntoView({ behavior: 'auto', block: 'start' });
    $('rdPageInfo').textContent = `${readerPageIdx + 1} / ${readerChapter?.imageUrls?.length || 1}`;
  } else {
    renderReaderStage();
  }
};
$('rdPrevCh').onclick = () => {
  if (readerChapter?.prevChapter) {
    saveLocalReaderProgress();
    window.kuroUI.localLibOpenChapter(readerChapter.prevChapter.seriesKey, readerChapter.prevChapter.path);
  } else if (readerChapter?.prevChapterUrl) {
    const url = readerChapter.prevChapterUrl;
    exitReader(false, true);
    window.kuroUI.navigate(url);
  }
};
$('rdNextCh').onclick = () => {
  if (readerChapter?.nextChapter) {
    saveLocalReaderProgress();
    window.kuroUI.localLibOpenChapter(readerChapter.nextChapter.seriesKey, readerChapter.nextChapter.path);
  } else if (readerChapter?.nextChapterUrl) {
    const url = readerChapter.nextChapterUrl;
    exitReader(false, true);
    window.kuroUI.navigate(url);
  }
};
$('rdAdjust').onclick = openAdjustmentsPanel;
$('rdTrack').onclick = () => { window.kuroUI.trackCurrentManga(); };
$('rdLoupe').onclick = () => {
  rdLoupeActive = !rdLoupeActive;
  $('rdLoupeEl').classList.toggle('hidden', !rdLoupeActive);
};

// Middle-mouse YACReader loupe inside Reader Overlay too!
function updateReaderLoupe(x, y) {
  if (!rdLoupeActive) return;
  const el = $('rdLoupeEl');
  const imgOut = $('rdLoupeImg');
  const sz = state?.settings?.loupeSize || 280;
  const zoom = state?.settings?.loupeZoom || 2.5;
  el.style.width = sz + 'px';
  el.style.height = (state?.settings?.loupeShape === 'rect' ? Math.round(sz * 0.68) : sz) + 'px';
  el.style.borderRadius = state?.settings?.loupeShape === 'circle' ? '50%' : '14px';
  el.style.left = (x - sz / 2) + 'px';
  el.style.top = (y - parseFloat(el.style.height) / 2) + 'px';
  $('rdLoupeBadge').textContent = `${Number(zoom).toFixed(1)}×`;

  el.classList.add('hidden');
  const target = document.elementFromPoint(x, y);
  el.classList.remove('hidden');
  if (target && target.tagName === 'IMG') {
    const r = target.getBoundingClientRect();
    imgOut.src = target.src;
    imgOut.style.width = (r.width * zoom) + 'px';
    imgOut.style.height = (r.height * zoom) + 'px';
    imgOut.style.left = (sz / 2 - (x - r.left) * zoom) + 'px';
    imgOut.style.top = (parseFloat(el.style.height) / 2 - (y - r.top) * zoom) + 'px';
  }
}

let lastReaderRightClickAt = 0;
$('readerStage').addEventListener('contextmenu', (e) => {
  e.preventDefault();
});
$('readerStage').addEventListener('mousedown', (e) => {
  if (e.button !== 2) return;
  const now = Date.now();
  if (now - lastReaderRightClickAt <= 450) {
    lastReaderRightClickAt = 0;
    e.preventDefault();
    if (!$('modalBackdrop').classList.contains('hidden')) { closeModal(); return; }
    setReaderHudVisible(!readerHudVisible);
  } else {
    lastReaderRightClickAt = now;
  }
});
$('readerStage').addEventListener('mousemove', (e) => { rdLastX = e.clientX; rdLastY = e.clientY; if (rdLoupeActive) updateReaderLoupe(e.clientX, e.clientY); });
$('readerStage').addEventListener('wheel', (e) => {
  if (rdLoupeActive) {
    e.preventDefault();
    const next = Math.max(1.4, Math.min(5.0, (state.settings.loupeZoom || 2.5) + (e.deltaY < 0 ? 0.25 : -0.25)));
    state.settings.loupeZoom = next;
    window.kuroUI.updateSettings({ loupeZoom: next });
    updateReaderLoupe(rdLastX, rdLastY);
    return;
  }
  if (e.ctrlKey && e.deltaY !== 0) {
    e.preventDefault();
    const step = Math.abs(e.deltaY) >= 20 ? (e.deltaY < 0 ? 0.1 : -0.1) : Math.max(-0.12, Math.min(0.12, -e.deltaY * 0.01));
    readerZoom = Math.max(0.4, Math.min(3.0, Math.round((readerZoom + step) * 100) / 100));
    applyReaderZoom();
    showToast(`Reader Zoom: ${Math.round(readerZoom * 100)}%`);
  }
}, { passive: false });

// ---- Wire Toolbar Buttons ----
$('btnNewTab').onclick = () => window.kuroUI.createTab(HOME_URL, false);
$('btnNewPrivate').onclick = () => window.kuroUI.createTab(HOME_URL, true);
$('btnUndoTab').onclick = () => window.kuroUI.undoCloseTab();
$('btnBack').onclick = () => window.kuroUI.goBack();
$('btnForward').onclick = () => window.kuroUI.goForward();
$('btnReload').onclick = () => { const t = activeTab(); if (t?.meta?.loading) window.kuroUI.stop(); else window.kuroUI.reload(); };
$('btnHome').onclick = () => {
  if (!$('readerOverlay').classList.contains('hidden')) $('rdHome').click();
  else window.kuroUI.navigate(HOME_URL);
};
$('btnBookmark').onclick = () => { const t = activeTab(); if (t && t.url !== HOME_URL) window.kuroUI.toggleBookmark(t.title, t.url); };
$('btnLoupe').onclick = () => window.kuroUI.toggleLoupe();
$('btnAdjust').onclick = openAdjustmentsPanel;
$('btnAutoScroll').onclick = () => window.kuroUI.toggleAutoScroll();
$('btnReader').onclick = () => window.kuroUI.extractChapter();
$('btnFullscreen').onclick = () => window.kuroUI.toggleFullscreen();
$('btnShields').onclick = openShieldsPanel;
$('btnSync').onclick = openSyncPanel;
$('btnLibrary').onclick = openLibraryPanel;
$('btnMenu').onclick = openMenuPanel;

$('btnMin').onclick = () => window.kuroUI.winMinimize();
$('btnMax').onclick = () => window.kuroUI.winMaximize();
$('btnClose').onclick = () => window.kuroUI.winClose();

$('homeAddLib').onclick = () => window.kuroUI.localLibAddRoot();
$('emptyAddLib').onclick = () => window.kuroUI.localLibAddRoot();
$('btnAddLibInline').onclick = () => window.kuroUI.localLibAddRoot();
$('btnRescanLib').onclick = () => window.kuroUI.localLibRescan();
$('btnPushLibGist').onclick = () => handleLocalLibGistAction('push');
$('btnPullLibGist').onclick = () => handleLocalLibGistAction('pull');
$('btnManageLibRoots').onclick = openLocalRootsModal;
$('homeOpenCbz').onclick = () => window.kuroUI.openLocalArchive();
$('homeOpenFolder').onclick = () => window.kuroUI.openLocalFolder();
$('btnSeeLibrary').onclick = openLibraryPanel;
$('homeBtnSync').onclick = openSyncPanel;
$('homeBtnHistory').onclick = openHistoryPanel;
$('homeBtnBookmarks').onclick = openBookmarksPanel;
$('homeBtnShields').onclick = openShieldsPanel;
$('homeBtnShortcuts').onclick = openShortcutsPanel;

$('urlForm').onsubmit = (e) => {
  e.preventDefault();
  const val = $('urlInput').value.trim();
  if (val) window.kuroUI.navigate(val);
  $('urlInput').blur();
};

// Find bar
$('findInput').oninput = (e) => window.kuroUI.findInPage(e.target.value);
$('findNext').onclick = () => window.kuroUI.findInPage($('findInput').value, { findNext: true, forward: true });
$('findPrev').onclick = () => window.kuroUI.findInPage($('findInput').value, { findNext: true, forward: false });
$('findClose').onclick = () => { $('findBar').classList.add('hidden'); window.kuroUI.stopFind(); };

// Global keyboard shortcuts when browser chrome/home has focus
window.addEventListener('keydown', (e) => {
  if (isRecordingShortcut) return;
  const tag = (e.target && e.target.tagName) || '';
  const typing = tag === 'INPUT' || tag === 'TEXTAREA' || (e.target && e.target.isContentEditable);
  const sc = currentShortcuts();
  const hasMod = e.ctrlKey || e.altKey || e.metaKey;

  if (e.key === 'F11' || matchesCombo(e, sc.fullscreenAlt)) { e.preventDefault(); window.kuroUI.toggleFullscreen(); return; }
  if (matchesCombo(e, sc.help)) { e.preventDefault(); openShortcutsPanel(); return; }
  if (matchesCombo(e, sc.openLocal)) { e.preventDefault(); window.kuroUI.openLocalArchive(); return; }
  if (matchesCombo(e, sc.newTab)) { e.preventDefault(); window.kuroUI.createTab(HOME_URL, false); return; }
  if (matchesCombo(e, sc.focusUrl)) { e.preventDefault(); $('urlInput').focus(); $('urlInput').select(); return; }
  if (matchesCombo(e, sc.find)) { e.preventDefault(); $('findBar').classList.remove('hidden'); $('findInput').focus(); return; }
  if (matchesCombo(e, sc.reader)) { e.preventDefault(); window.kuroUI.extractChapter(); return; }

  if (!$('readerOverlay').classList.contains('hidden')) {
    if (matchesCombo(e, sc.zoomIn)) { e.preventDefault(); readerZoom = Math.min(3.0, Math.round((readerZoom + 0.1) * 100) / 100); applyReaderZoom(); showToast(`Reader Zoom: ${Math.round(readerZoom * 100)}%`); return; }
    if (matchesCombo(e, sc.zoomOut)) { e.preventDefault(); readerZoom = Math.max(0.4, Math.round((readerZoom - 0.1) * 100) / 100); applyReaderZoom(); showToast(`Reader Zoom: ${Math.round(readerZoom * 100)}%`); return; }
    if (matchesCombo(e, sc.zoomReset)) { e.preventDefault(); readerZoom = 1.0; applyReaderZoom(); showToast('Reader Zoom: 100%'); return; }
    if (e.key === 'Escape') {
      if (!$('modalBackdrop').classList.contains('hidden')) { closeModal(); return; }
      if (rdLoupeActive) { rdLoupeActive = false; $('rdLoupeEl').classList.add('hidden'); return; }
      setReaderHudVisible(!readerHudVisible);
      return;
    }
    if (typing && !hasMod) return;
    if (matchesCombo(e, sc.nextChapter)) { e.preventDefault(); $('rdNextCh').click(); return; }
    if (matchesCombo(e, sc.prevChapter)) { e.preventDefault(); $('rdPrevCh').click(); return; }
    if (matchesCombo(e, sc.autoScroll)) { e.preventDefault(); toggleReaderAutoScroll(); return; }
    if (matchesCombo(e, sc.adjustments)) { e.preventDefault(); openAdjustmentsPanel(); return; }
    if (matchesCombo(e, sc.loupeToggle)) { e.preventDefault(); $('rdLoupe').click(); return; }
    const stage = $('readerStage');
    const isWebtoon = $('rdMode').value === 'webtoon';
    if (isWebtoon && (matchesCombo(e, sc.scrollDown) || e.key === 'ArrowDown' || (e.key === ' ' && !e.shiftKey))) {
      e.preventDefault();
      stage.scrollBy({ top: Math.round(stage.clientHeight * 0.78), behavior: 'smooth' });
      return;
    }
    if (isWebtoon && (matchesCombo(e, sc.scrollUp) || e.key === 'ArrowUp' || (e.key === ' ' && e.shiftKey))) {
      e.preventDefault();
      stage.scrollBy({ top: -Math.round(stage.clientHeight * 0.78), behavior: 'smooth' });
      return;
    }
    if (e.key === 'ArrowRight' || e.key === 'd') rdStep($('rdMode').value === 'rtl' ? -1 : 1);
    if (e.key === 'ArrowLeft' || e.key === 'a') rdStep($('rdMode').value === 'rtl' ? 1 : -1);
    return;
  }

  if (e.key === 'Escape') {
    if (!$('modalBackdrop').classList.contains('hidden')) { closeModal(); return; }
    window.kuroUI.toggleFullscreen(false);
    return;
  }
  if (matchesCombo(e, sc.zoomIn)) { e.preventDefault(); window.kuroUI.pageZoom(0.1); return; }
  if (matchesCombo(e, sc.zoomOut)) { e.preventDefault(); window.kuroUI.pageZoom(-0.1); return; }
  if (matchesCombo(e, sc.zoomReset)) { e.preventDefault(); window.kuroUI.pageZoomReset(); return; }
  if (typing && !hasMod) return;
  if (matchesCombo(e, sc.fullscreen)) { e.preventDefault(); window.kuroUI.toggleFullscreen(); return; }
  if (matchesCombo(e, sc.adjustments)) { e.preventDefault(); openAdjustmentsPanel(); return; }
  if (matchesCombo(e, sc.autoScroll)) { e.preventDefault(); window.kuroUI.toggleAutoScroll(); return; }
  if (matchesCombo(e, sc.loupeToggle)) { e.preventDefault(); window.kuroUI.toggleLoupe(); return; }
  if (!hasMod && e.key === '?') { openShortcutsPanel(); }
});

// Events from main process
window.kuroUI.onEvent((channel, payload) => {
  if (channel === 'state:updated') { state = payload; render(); }
  else if (channel === 'sync:status') {
    if (state) state.syncState = payload;
    const syncOn = !!(payload?.enabled && payload?.configured);
    $('btnSync').classList.toggle('teal', syncOn);
    const txt = document.getElementById('syncStatusTxt');
    if (txt && payload?.statusMessage) txt.textContent = payload.statusMessage;
  }
  else if (channel === 'toast') showToast(payload);
  else if (channel === 'reader:open') openReader(payload);
  else if (channel === 'find:result') $('findCount').textContent = `${payload.activeMatchOrdinal}/${payload.matches}`;
  else if (channel === 'shortcut:triggered') {
    if (payload === 'adjustments') openAdjustmentsPanel();
    else if (payload === 'help') openShortcutsPanel();
    else if (payload === 'focusUrl') { $('urlInput').focus(); $('urlInput').select(); }
    else if (payload === 'find') { $('findBar').classList.remove('hidden'); $('findInput').focus(); }
    else if (payload === 'openLocal') window.kuroUI.openLocalArchive();
  }
});

window.kuroUI.getState().then(s => { state = s; render(); });
