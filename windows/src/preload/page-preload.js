const { ipcRenderer } = require('electron');

// Avoid double-init inside iframes
if (window === window.top) {
  let settings = {
    loupeEnabled: false,
    loupeMode: 'toggle',
    loupeShape: 'circle',
    loupeSize: 280,
    loupeZoom: 2.5,
    shortcuts: {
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
    },
    imgBrightness: 100,
    imgContrast: 100,
    imgSaturation: 100,
    imgSepia: 0,
    imgWarmth: 0,
    imgDimmer: 0,
    imgInvert: false,
    imgSharpen: false,
    webtoonSeamlessFit: true,
    eagerPreloadImages: true,
    autoScrollSpeed: 1.5,
    cosmeticFiltering: true,
    antiAdblockDefuse: true,
    blockPopups: true,
    customHideSelectors: []
  };

  let cachedEasyList = [];
  let loupeActive = false;
  let loupeEl = null;
  let loupeInner = null;
  let loupeBadge = null;
  let loupeImg = null;
  let lastPointerX = 0;
  let lastPointerY = 0;
  let middleDownAt = 0;
  let lastCaptureTime = 0;
  let captureBusy = false;
  let cachedPageDataUrl = '';

  let autoScrolling = false;
  let autoRaf = null;
  let autoAccum = 0;
  let autoLastTs = 0;

  let zapperActive = false;
  let zapHoverEl = null;
  let zapOverlay = null;
  let gapObserver = null;
  let scrollSaveTimer = null;

  // ---- Anti-popunder & anti-adblock shields (run as early as possible) ----
  function installEarlyShields() {
    try {
      Object.defineProperty(navigator, 'doNotTrack', { get: () => '1', configurable: true });
      Object.defineProperty(navigator, 'globalPrivacyControl', { get: () => true, configurable: true });
    } catch {}
    try {
      const noop = () => {};
      const fake = {
        onDetected() { return this; },
        onNotDetected(fn) { if (typeof fn === 'function') setTimeout(fn, 10); return this; },
        check: () => false, emitEvent: noop, clearEvent: noop, setOption() { return this; }, on() { return this; }
      };
      ['fuckAdBlock', 'blockAdBlock', 'sniffAdBlock', 'FuckAdBlock', 'BlockAdBlock'].forEach(k => {
        if (!window[k]) try { Object.defineProperty(window, k, { get: () => fake, set: noop, configurable: true }); } catch {}
      });
      window.canRunAds = true;
      window.isAdBlockActive = false;
    } catch {}
  }
  installEarlyShields();

  // ---- Live CSS: Cosmetic Filtering + Seamless Webtoon Fit + YACReader Image Adjustments ----
  function ensureSharpenSvg() {
    try {
      const parent = document.body || document.documentElement;
      if (!parent || document.getElementById('__kuro_svg_filters')) return;
      const ns = 'http://www.w3.org/2000/svg';
      const svg = document.createElementNS(ns, 'svg');
      svg.id = '__kuro_svg_filters';
      svg.setAttribute('width', '0');
      svg.setAttribute('height', '0');
      svg.style.cssText = 'position:fixed;pointer-events:none;width:0;height:0;overflow:hidden;';
      svg.innerHTML = `<defs><filter id="__kuro_sharpen"><feConvolveMatrix order="3" preserveAlpha="true" kernelMatrix="0 -0.5 0 -0.5 3 -0.5 0 -0.5 0"/></filter></defs>`;
      parent.appendChild(svg);
    } catch {}
  }

  function currentFilterString() {
    const parts = [];
    if (settings.imgBrightness !== 100) parts.push(`brightness(${settings.imgBrightness}%)`);
    if (settings.imgContrast !== 100) parts.push(`contrast(${settings.imgContrast}%)`);
    if (settings.imgSaturation !== 100) parts.push(`saturate(${settings.imgSaturation}%)`);
    if (settings.imgSepia > 0) parts.push(`sepia(${settings.imgSepia}%)`);
    if (settings.imgInvert) parts.push('invert(0.92) hue-rotate(180deg)');
    if (settings.imgSharpen) parts.push('url(#__kuro_sharpen)');
    return parts.join(' ');
  }

  function applyImageAdjustments() {
    if (!document.documentElement) return;
    try {
      ensureSharpenSvg();
      const headParent = document.head || document.documentElement;
      const bodyParent = document.body || document.documentElement;
      let st = document.getElementById('__kuro_yac_adjust');
      if (!st) {
        st = document.createElement('style');
        st.id = '__kuro_yac_adjust';
        headParent.appendChild(st);
      }
      const f = currentFilterString();
      st.textContent = f ? `html { filter: ${f} !important; }` : '';

      // Warmth & Dimmer non-interactive overlay
      let dim = document.getElementById('__kuro_dimmer');
      let warm = document.getElementById('__kuro_warmth');
      if (settings.imgDimmer > 0) {
        if (!dim) {
          dim = document.createElement('div');
          dim.id = '__kuro_dimmer';
          dim.style.cssText = 'position:fixed;inset:0;background:#000;pointer-events:none;z-index:2147483640;';
          bodyParent.appendChild(dim);
        }
        dim.style.opacity = String(Math.min(0.7, settings.imgDimmer / 100));
      } else if (dim) dim.remove();

      if (settings.imgWarmth > 0) {
        if (!warm) {
          warm = document.createElement('div');
          warm.id = '__kuro_warmth';
          warm.style.cssText = 'position:fixed;inset:0;background:#ff9433;mix-blend-mode:multiply;pointer-events:none;z-index:2147483641;';
          bodyParent.appendChild(warm);
        }
        warm.style.opacity = String(Math.min(0.45, settings.imgWarmth / 100));
      } else if (warm) warm.remove();

      if (loupeEl) updateLoupeVisuals();
    } catch {}
  }

  function ensureHiddenScrollbarsCss() {
    if (!document.documentElement) return;
    try {
      let sb = document.getElementById('__kuro_hide_scrollbars');
      if (!sb) {
        sb = document.createElement('style');
        sb.id = '__kuro_hide_scrollbars';
        sb.textContent = `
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
        (document.head || document.documentElement).appendChild(sb);
      }
    } catch {}
  }

  function applyCosmeticAndWebtoonCss() {
    if (!document.documentElement) return;
    ensureHiddenScrollbarsCss();
    // 1) Cosmetic ad hiding (uBlock/EasyList + manga ad rules + custom zapped selectors)
    let cs = document.getElementById('__kuro_cosmetic');
    if (settings.cosmeticFiltering) {
      const base = [
        'ins.adsbygoogle', '[id^="google_ads_"]', '[id^="div-gpt-ad"]', '[class*="adsbygoogle"]',
        'iframe[src*="doubleclick"]', 'iframe[src*="googlesyndication"]', 'iframe[src*="exoclick"]',
        'iframe[src*="juicyads"]', 'iframe[src*="adsterra"]', 'iframe[src*="popads"]',
        'iframe[src*="propeller"]', 'iframe[src*="magsrv"]', 'iframe[src*="realsrv"]',
        'iframe[src*="tsyndicate"]', 'iframe[src*="hilltopads"]', 'iframe[src*="a-ads.com"]',
        'iframe[src*="bidgear"]', 'iframe[src*="adskeeper"]', 'iframe[src*="pubfuture"]',
        'iframe[src*="nutaku"]', 'iframe[src*="jads.co"]', 'iframe[src*="dynsrvtbg"]',
        '.ad-container', '.ad-wrapper', '.ad-banner', '.ads-container', '.ad-slot', '.ad-unit',
        '.advertisement', '.floating-ad', '.sticky-ad', '.sticky-banner', '.bottom-ad',
        '.top-ad', '.popup-ad', '.pop-overlay', '.mgbox', '.taboola-widget', '[id^="taboola-"]',
        '[id^="outbrain_widget"]', '.OUTBRAIN', '.revcontent', '[data-ad-slot]',
        'div[class*="c-ads"]', 'div[class*="ads-wrap"]', 'div[class*="manga-ad"]',
        'div[class*="k-ads"]', 'div[class*="code-block"]', 'div[id*="asura-ad"]', 'div[id*="flame-ad"]',
        'a[href*="nutaku"]', 'a[href*="hentaiheroes"]', 'a[href*="stripchat"]', 'a[href*="chaturbate"]',
        'a[href*="exoclick"]', 'a[href*="juicyads"]', 'a[href*="adsterra"]', 'a[href*="a-ads.com"]',
        'a[href*="highperformanceformat"]', 'a[href*="effectivegatecpm"]', 'a[href*="realsrv"]',
        'a[href*="magsrv"]', 'a[href*="tsyndicate"]', 'a[href*="hilltopads"]', 'a[href*="clickadu"]'
      ];
      const all = base.concat(settings.customHideSelectors || []).concat(cachedEasyList || []);
      try {
        if (!cs) {
          cs = document.createElement('style');
          cs.id = '__kuro_cosmetic';
          (document.head || document.documentElement).appendChild(cs);
        }
        const chunks = [];
        for (let i = 0; i < all.length; i += 80) {
          chunks.push(all.slice(i, i + 80).join(',') + ' { display:none!important; height:0!important; min-height:0!important; margin:0!important; padding:0!important; }');
        }
        cs.textContent = chunks.join('\n');
      } catch {}

      // Actively remove 3rd-party / blank ad iframes and adult-game/ad-network banner links
      const safeEmbedRe = /youtube\.com|youtu\.be|vimeo\.com|cloudflare\.com|recaptcha|hcaptcha|disqus|giscus|twitter\.com|x\.com|reddit\.com/i;
      const badLinkRe = /highperformanceformat|effectivegatecpm|profitablegatecpm|exoclick|exosrv|magsrv|realsrv|tsyndicate|dynsrvtbg|juicyads|jads\.co|adsterra|a-ads\.com|propellerads|hilltopads|clickadu|monetag|galaksion|adskeeper|bidgear|pubfuture|nutaku|hentaiheroes|comixharem|fapceo|hornyvilla|stripchat|chaturbate|bongacams|livejasmin|popads|popcash|trafficjunky|trafficstars|erogames|porngames|adultgames/i;
      try {
        document.querySelectorAll('iframe').forEach(fr => {
          const src = (fr.getAttribute('src') || fr.src || '').toLowerCase();
          if (safeEmbedRe.test(src)) return;
          if (!src || src === 'about:blank') { fr.remove(); return; }
          try {
            if (new URL(src, location.href).hostname !== location.hostname) fr.remove();
          } catch { fr.remove(); }
        });
        document.querySelectorAll('a[href]').forEach(a => {
          if (badLinkRe.test((a.getAttribute('href') || '').toLowerCase())) a.remove();
        });
      } catch {}
    } else if (cs) cs.remove();

    // 2) Seamless webtoon panel fit & gap collapse
    let wt = document.getElementById('__kuro_webtoon_fit');
    if (settings.webtoonSeamlessFit) {
      try {
        if (!wt) {
          wt = document.createElement('style');
          wt.id = '__kuro_webtoon_fit';
          (document.head || document.documentElement).appendChild(wt);
        }
        wt.textContent = `
        html, body { overflow-x: hidden !important; }
        .reading-content img, #readerarea img, .reader-area img, .chapter-content img,
        .container-chapter-reader img, #vungdoc img, .page-break img, .viewer-list img,
        #chapter-reader img, .chapter-images img, .manga-reader img, .reader-images img {
          display:block!important; margin:0 auto!important; padding:0!important; border:0!important;
          max-width:100%!important; height:auto!important;
        }
        .reading-content, #readerarea, .reader-area, .chapter-content, .page-break {
          gap:0!important; row-gap:0!important; line-height:0!important;
        }
        #readerarea > div:empty, .reading-content > div:empty, .chapter-content > div:empty,
        [class*="ad-space" i], [class*="ad_space" i], [class*="spacer" i],
        [class*="discord-widget" i], .scrollToTop { display:none!important; height:0!important; min-height:0!important; margin:0!important; padding:0!important; }
      `;
        startGapObserver();
      } catch {}
    } else {
      if (wt) wt.remove();
      if (gapObserver) { gapObserver.disconnect(); gapObserver = null; }
    }
  }

  function collapseAdGaps(aggressive = false) {
    let removed = 0;
    try {
      const badRe = /ad[-_]?slot|ad[-_]?box|ad[-_]?wrap|ad[-_]?banner|adsense|adsbygoogle|sponsored|k-ads|code-block/i;
      document.querySelectorAll('div, section, aside, center').forEach(el => {
        if (el.id && el.id.startsWith('__kuro_')) return;
        if (el.querySelector('img, picture, canvas, video, input')) return;
        const txt = (el.textContent || '').trim();
        const cls = ((el.className || '') + ' ' + (el.id || '')).toString();
        if (badRe.test(cls) && txt.length < 40) {
          el.style.cssText += ';display:none!important;height:0!important;min-height:0!important;margin:0!important;padding:0!important;';
          removed++;
          return;
        }
        if (txt.length === 0 && (aggressive || el.children.length <= 2)) {
          const r = el.getBoundingClientRect();
          const minH = aggressive ? 55 : 45;
          if (r.height >= minH && r.height <= 1200) {
            const allHidden = Array.from(el.children).every(c => {
              const cs = getComputedStyle(c);
              return cs.display === 'none' || cs.visibility === 'hidden' || c.tagName === 'SCRIPT' || c.tagName === 'IFRAME' || c.tagName === 'INS';
            });
            if (allHidden) {
              el.style.cssText += ';display:none!important;height:0!important;min-height:0!important;margin:0!important;padding:0!important;';
              removed++;
            }
          }
        }
      });
      if (settings.eagerPreloadImages) {
        document.querySelectorAll('img').forEach(img => {
          if (img.loading === 'lazy') img.loading = 'eager';
          const lazy = img.getAttribute('data-src') || img.getAttribute('data-original') || img.getAttribute('data-lazy-src');
          if (lazy && (!img.getAttribute('src') || img.getAttribute('src').includes('blank') || img.getAttribute('src').startsWith('data:image/svg'))) {
            img.setAttribute('src', lazy);
          }
        });
      }
    } catch {}
    return removed;
  }

  function startGapObserver() {
    collapseAdGaps(false);
    if (gapObserver || !window.MutationObserver || !document.body) return;
    let t = null;
    gapObserver = new MutationObserver(() => {
      clearTimeout(t);
      t = setTimeout(() => collapseAdGaps(false), 350);
    });
    gapObserver.observe(document.body, { childList: true, subtree: true });
  }

  // ---- SIGNATURE YACReader Middle-Mouse-Button Magnifying Glass (Loupe!) ----
  function ensureLoupeEl() {
    if (loupeEl) return;
    loupeEl = document.createElement('div');
    loupeEl.id = '__kuro_loupe';
    loupeEl.style.cssText = [
      'position:fixed',
      'pointer-events:none',
      'z-index:2147483647',
      'overflow:hidden',
      'border:2.5px solid #FF5A1F',
      'box-shadow:0 12px 36px rgba(0,0,0,0.72), inset 0 0 0 1px rgba(255,255,255,0.22)',
      'background:#0e0e13',
      'display:none'
    ].join(';');

    loupeInner = document.createElement('div');
    loupeInner.style.cssText = 'position:absolute;inset:0;background-repeat:no-repeat;pointer-events:none;';
    loupeEl.appendChild(loupeInner);

    loupeImg = document.createElement('img');
    loupeImg.style.cssText = 'position:absolute;pointer-events:none;max-width:none;max-height:none;display:none;';
    loupeEl.appendChild(loupeImg);

    loupeBadge = document.createElement('div');
    loupeBadge.style.cssText = 'position:absolute;bottom:8px;left:50%;transform:translateX(-50%);background:rgba(14,14,19,0.86);color:#fff;font:bold 11px system-ui,sans-serif;padding:2px 8px;border-radius:10px;border:1px solid rgba(255,255,255,0.18);pointer-events:none;';
    loupeEl.appendChild(loupeBadge);

    (document.body || document.documentElement).appendChild(loupeEl);
    updateLoupeVisuals();
  }

  function updateLoupeVisuals() {
    if (!loupeEl) return;
    const sz = Math.max(140, Math.min(540, settings.loupeSize || 280));
    loupeEl.style.width = sz + 'px';
    loupeEl.style.height = (settings.loupeShape === 'rect' ? Math.round(sz * 0.68) : sz) + 'px';
    loupeEl.style.borderRadius = settings.loupeShape === 'circle' ? '50%' : '14px';
    loupeBadge.textContent = `${Number(settings.loupeZoom).toFixed(1)}×`;
    // Apply active YACReader filters inside the loupe too!
    const f = currentFilterString();
    loupeInner.style.filter = f || 'none';
    loupeImg.style.filter = f || 'none';
  }

  function findImageUnderCursor(x, y) {
    if (!loupeEl) return null;
    const prev = loupeEl.style.display;
    loupeEl.style.display = 'none';
    const els = document.elementsFromPoint(x, y);
    loupeEl.style.display = prev;
    for (const el of els) {
      if (el.tagName === 'IMG' && el.naturalWidth > 80 && el.naturalHeight > 80) {
        const r = el.getBoundingClientRect();
        if (x >= r.left && x <= r.right && y >= r.top && y <= r.bottom) {
          return { el, rect: r, src: el.currentSrc || el.src };
        }
      }
    }
    return null;
  }

  async function refreshCaptureFallback() {
    if (captureBusy) return;
    const now = performance.now();
    if (now - lastCaptureTime < 90) return;
    captureBusy = true;
    lastCaptureTime = now;
    try {
      const prev = loupeEl ? loupeEl.style.display : 'none';
      if (loupeEl) loupeEl.style.display = 'none';
      const dataUrl = await ipcRenderer.invoke('loupe:capturePage');
      if (loupeEl && loupeActive) loupeEl.style.display = prev || 'block';
      if (dataUrl) cachedPageDataUrl = dataUrl;
    } catch {}
    captureBusy = false;
  }

  function positionLoupe(x, y) {
    if (!loupeActive) return;
    ensureLoupeEl();
    const w = parseFloat(loupeEl.style.width) || 280;
    const h = parseFloat(loupeEl.style.height) || 280;
    const zoom = Math.max(1.2, Math.min(6.0, settings.loupeZoom || 2.5));

    loupeEl.style.left = `${Math.round(x - w / 2)}px`;
    loupeEl.style.top = `${Math.round(y - h / 2)}px`;
    loupeEl.style.display = 'block';
    loupeBadge.textContent = `${zoom.toFixed(1)}×`;

    // Fast path: crisp native-resolution <img> magnification at 120 FPS!
    const hit = findImageUnderCursor(x, y);
    if (hit && hit.src) {
      loupeInner.style.display = 'none';
      loupeImg.style.display = 'block';
      if (loupeImg.src !== hit.src) loupeImg.src = hit.src;
      const rw = hit.rect.width * zoom;
      const rh = hit.rect.height * zoom;
      const relX = (x - hit.rect.left) * zoom;
      const relY = (y - hit.rect.top) * zoom;
      loupeImg.style.width = `${rw}px`;
      loupeImg.style.height = `${rh}px`;
      loupeImg.style.left = `${w / 2 - relX}px`;
      loupeImg.style.top = `${h / 2 - relY}px`;
      return;
    }

    // Fallback path: live compositor capturePage() — works over <canvas>, text, WEBTOON, MANGA Plus!
    loupeImg.style.display = 'none';
    loupeInner.style.display = 'block';
    if (cachedPageDataUrl) {
      const vw = window.innerWidth;
      const vh = window.innerHeight;
      loupeInner.style.backgroundImage = `url("${cachedPageDataUrl}")`;
      loupeInner.style.backgroundSize = `${vw * zoom}px ${vh * zoom}px`;
      loupeInner.style.backgroundPosition = `${w / 2 - x * zoom}px ${h / 2 - y * zoom}px`;
    }
    refreshCaptureFallback();
  }

  function showLoupe(x = lastPointerX, y = lastPointerY) {
    loupeActive = true;
    ensureLoupeEl();
    document.documentElement.style.cursor = 'none';
    positionLoupe(x, y);
  }

  function hideLoupe() {
    loupeActive = false;
    if (loupeEl) loupeEl.style.display = 'none';
    document.documentElement.style.cursor = '';
    cachedPageDataUrl = '';
  }

  // ---- Auto-Scroll (Silky rAF loop!) ----
  function autoScrollTick(ts) {
    if (!autoScrolling) return;
    if (!autoLastTs) autoLastTs = ts;
    const dt = Math.min(0.08, Math.max(0.008, (ts - autoLastTs) / 1000));
    autoLastTs = ts;
    const pxPerSec = (settings.autoScrollSpeed || 1.5) * 120;
    autoAccum += pxPerSec * dt;
    const whole = Math.trunc(autoAccum);
    if (whole >= 1) {
      autoAccum -= whole;
      window.scrollBy(0, whole);
      if (loupeActive) positionLoupe(lastPointerX, lastPointerY);
      if ((window.innerHeight + window.scrollY) >= (document.documentElement.scrollHeight - 2)) {
        stopAutoScroll();
        ipcRenderer.send('page:toast', 'Reached end of chapter');
        return;
      }
    }
    autoRaf = requestAnimationFrame(autoScrollTick);
  }

  function startAutoScroll() {
    autoScrolling = true;
    autoAccum = 0;
    autoLastTs = 0;
    autoRaf = requestAnimationFrame(autoScrollTick);
    ipcRenderer.send('page:toast', `Auto-Scroll ON • ${Number(settings.autoScrollSpeed).toFixed(1)}× (S to stop)`);
  }

  function stopAutoScroll() {
    autoScrolling = false;
    if (autoRaf) cancelAnimationFrame(autoRaf);
    autoRaf = null;
    ipcRenderer.send('page:toast', 'Auto-Scroll OFF');
  }

  // ---- Element Zapper ----
  function cssPath(el) {
    if (!(el instanceof Element)) return '';
    if (el.id && /^[a-zA-Z][\w-]*$/.test(el.id)) return '#' + CSS.escape(el.id);
    const parts = [];
    let cur = el;
    while (cur && cur.nodeType === 1 && cur !== document.body && parts.length < 4) {
      let s = cur.nodeName.toLowerCase();
      if (cur.id && /^[a-zA-Z][\w-]*$/.test(cur.id)) { parts.unshift('#' + CSS.escape(cur.id)); break; }
      const cls = Array.from(cur.classList || []).filter(c => /^[a-zA-Z][\w-]*$/.test(c)).slice(0, 2);
      if (cls.length) s += '.' + cls.map(c => CSS.escape(c)).join('.');
      parts.unshift(s);
      cur = cur.parentElement;
    }
    return parts.join(' > ');
  }

  function enableZapper() {
    const parent = document.body || document.documentElement;
    if (!parent) return;
    zapperActive = true;
    try {
      if (!zapOverlay) {
        zapOverlay = document.createElement('div');
        zapOverlay.id = '__kuro_zap_box';
        zapOverlay.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483646;border:2px solid #FF5A1F;background:rgba(255,90,31,0.22);display:none;';
        parent.appendChild(zapOverlay);
      }
    } catch {}
    ipcRenderer.send('page:toast', 'Element Zapper: Click any ad to hide (Esc to cancel)');
  }

  function disableZapper() {
    zapperActive = false;
    if (zapOverlay) zapOverlay.style.display = 'none';
    zapHoverEl = null;
  }

  // ---- Manga Chapter Extractor & Prev/Next Links ----
  function absUrl(raw) {
    if (!raw) return '';
    try { return new URL(raw.trim(), location.href).href; } catch { return ''; }
  }

  function findPrevNext() {
    let prevUrl = '', nextUrl = '';
    for (const a of document.querySelectorAll('a[href]')) {
      const href = a.getAttribute('href') || '';
      if (!href || href.startsWith('#') || href.startsWith('javascript:')) continue;
      const txt = (a.textContent || '').trim().toLowerCase();
      const cls = ((a.className || '') + ' ' + (a.id || '') + ' ' + (a.getAttribute('rel') || '') + ' ' + (a.getAttribute('aria-label') || '')).toLowerCase();
      const abs = absUrl(href);
      if (!abs || abs === location.href) continue;
      if (!nextUrl && (/^(next|next\s*chapter|next\s*ch\.?|next\s*ep\.?|next\s*[»>→]|[»>→]\s*next)$/.test(txt) || /\bnext[-_](page|chap|chapter|btn|episode)\b|\bch-next\b/.test(cls) || a.getAttribute('rel') === 'next')) nextUrl = abs;
      if (!prevUrl && (/^(prev|previous|prev\s*chapter|prev\s*ch\.?|prev\s*ep\.?|[«<←]\s*prev)$/.test(txt) || /\bprev[-_](page|chap|chapter|btn|episode)\b|\bch-prev\b/.test(cls) || a.getAttribute('rel') === 'prev')) prevUrl = abs;
    }
    return { prevUrl, nextUrl };
  }

  function extractChapter() {
    const selectors = [
      '.reading-content', '#readerarea', '.reader-area', '.chapter-content',
      '.container-chapter-reader', '#vungdoc', '.page-break', '.viewer-list',
      '#chapter-reader', '.chapter-images', '#images', '.manga-reader',
      '[class*="chapter-reader" i]', '[class*="reader-content" i]', 'article', 'main'
    ];
    let imgs = [];
    for (const sel of selectors) {
      const c = document.querySelector(sel);
      if (c) {
        const f = Array.from(c.querySelectorAll('img'));
        if (f.length >= 3) { imgs = f; break; }
      }
    }
    if (imgs.length < 3) imgs = Array.from(document.querySelectorAll('img'));
    const skip = /logo|avatar|icon|emoji|badge|favicon|banner|ads?[-_/]|sponsor|discord|patreon|ko-fi|loading|spinner|blank\.gif|pixel\.gif|placeholder/i;
    const seen = new Set();
    const urls = [];
    for (const img of imgs) {
      const raw = img.getAttribute('data-original') || img.getAttribute('data-src') || img.getAttribute('data-lazy-src') || img.currentSrc || img.getAttribute('src') || '';
      const u = absUrl(raw);
      if (!u || seen.has(u) || skip.test(u)) continue;
      const r = img.getBoundingClientRect();
      const w = Math.max(img.naturalWidth || 0, r.width || 0);
      const h = Math.max(img.naturalHeight || 0, r.height || 0);
      if (img.complete && img.naturalWidth > 0 && (img.naturalWidth < 200 || img.naturalHeight < 150)) continue;
      if (w >= 200 || h >= 200 || !img.complete || img.getAttribute('data-src') || img.getAttribute('data-original')) {
        seen.add(u);
        urls.push(u);
      }
    }
    const { prevUrl, nextUrl } = findPrevNext();
    const og = document.querySelector('meta[property="og:image"], meta[name="twitter:image"]');
    const coverUrl = og ? absUrl(og.getAttribute('content') || '') : (urls[0] || '');
    const h1 = document.querySelector('h1');
    const chapterTitle = (h1 && h1.textContent.trim().length > 0 && h1.textContent.trim().length < 120) ? h1.textContent.trim() : document.title;
    const mangaTitle = chapterTitle.replace(/\s*[-–|:]\s*(chapter|chap|ch\.?|episode|ep\.?)\s*\d.*$/i, '').trim() || chapterTitle;
    return { sourceUrl: location.href, mangaTitle, chapterTitle, coverUrl, imageUrls: urls, prevChapterUrl: prevUrl, nextChapterUrl: nextUrl };
  }

  // ---- Input Listeners: Customizable Keyboard Shortcuts (Middle Mouse kept normal, Fullscreen locked) ----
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
    // Avoid double Shift+ for punctuation that inherently requires Shift (like '?' or '}')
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

  window.addEventListener('mousedown', (e) => {
    lastPointerX = e.clientX;
    lastPointerY = e.clientY;
    if (zapperActive && e.button === 0 && zapHoverEl) {
      e.preventDefault();
      e.stopPropagation();
      const sel = cssPath(zapHoverEl);
      if (zapHoverEl.dataset.kuroZapped !== '1') {
        zapHoverEl.dataset.kuroPrevDisplay = zapHoverEl.style.getPropertyValue('display') || '';
        zapHoverEl.dataset.kuroPrevDisplayPri = zapHoverEl.style.getPropertyPriority('display') || '';
        zapHoverEl.dataset.kuroZapped = '1';
      }
      zapHoverEl.style.setProperty('display', 'none', 'important');
      disableZapper();
      ipcRenderer.send('shields:zapped', { url: location.href, selector: sel });
      return;
    }
  }, true);

  window.addEventListener('mousemove', (e) => {
    lastPointerX = e.clientX;
    lastPointerY = e.clientY;
    if (loupeActive) positionLoupe(e.clientX, e.clientY);

    if (zapperActive) {
      const target = document.elementFromPoint(e.clientX, e.clientY);
      if (target && target !== zapOverlay && target !== document.body && target !== document.documentElement) {
        zapHoverEl = target;
        const r = target.getBoundingClientRect();
        zapOverlay.style.left = r.left + 'px';
        zapOverlay.style.top = r.top + 'px';
        zapOverlay.style.width = r.width + 'px';
        zapOverlay.style.height = r.height + 'px';
        zapOverlay.style.display = 'block';
      }
    }
  }, { passive: true });

  window.addEventListener('wheel', (e) => {
    // Scroll wheel while Loupe is active zooms magnification live
    if (loupeActive) {
      e.preventDefault();
      e.stopPropagation();
      const delta = e.deltaY < 0 ? 0.25 : -0.25;
      const next = Math.round((settings.loupeZoom + delta) * 100) / 100;
      settings.loupeZoom = Math.max(1.4, Math.min(5.0, next));
      updateLoupeVisuals();
      positionLoupe(lastPointerX, lastPointerY);
      ipcRenderer.send('settings:silentPatch', { loupeZoom: settings.loupeZoom });
      return;
    }
    if (e.ctrlKey) {
      e.preventDefault();
      e.stopPropagation();
      if (e.deltaY === 0) return;
      // Notched mouse wheels typically emit |deltaY| >= 20; trackpad pinch emits small values
      const rawStep = Math.abs(e.deltaY) >= 20
        ? (e.deltaY < 0 ? 0.1 : -0.1)
        : Math.max(-0.12, Math.min(0.12, -e.deltaY * 0.01));
      ipcRenderer.send('page:zoomStep', rawStep);
      return;
    }
  }, { passive: false, capture: true });

  window.addEventListener('keydown', (e) => {
    const tag = (e.target && e.target.tagName) || '';
    const typing = tag === 'INPUT' || tag === 'TEXTAREA' || (e.target && e.target.isContentEditable);
    const sc = settings.shortcuts || {};
    const hasMod = e.ctrlKey || e.altKey || e.metaKey;

    if (e.key === 'Escape') {
      if (zapperActive) { disableZapper(); return; }
      if (loupeActive) { hideLoupe(); return; }
      ipcRenderer.send('shortcut', 'escape');
      return;
    }
    // Always allow F11 to toggle/exit locked fullscreen
    if (e.key === 'F11' || matchesCombo(e, sc.fullscreenAlt)) { e.preventDefault(); ipcRenderer.send('shortcut', 'fullscreen'); return; }
    if (matchesCombo(e, sc.help)) { e.preventDefault(); ipcRenderer.send('shortcut', 'help'); return; }
    if (matchesCombo(e, sc.zoomIn)) { e.preventDefault(); ipcRenderer.send('page:zoomStep', 0.1); return; }
    if (matchesCombo(e, sc.zoomOut)) { e.preventDefault(); ipcRenderer.send('page:zoomStep', -0.1); return; }
    if (matchesCombo(e, sc.zoomReset)) { e.preventDefault(); ipcRenderer.send('page:zoomReset'); return; }
    if (matchesCombo(e, sc.find)) { e.preventDefault(); ipcRenderer.send('shortcut', 'find'); return; }
    if (matchesCombo(e, sc.newTab)) { e.preventDefault(); ipcRenderer.send('shortcut', 'newTab'); return; }
    if (matchesCombo(e, sc.closeTab)) { e.preventDefault(); ipcRenderer.send('shortcut', 'closeTab'); return; }
    if (matchesCombo(e, sc.focusUrl)) { e.preventDefault(); ipcRenderer.send('shortcut', 'focusUrl'); return; }
    if (matchesCombo(e, sc.reader)) { e.preventDefault(); ipcRenderer.send('shortcut', 'reader'); return; }
    if (matchesCombo(e, sc.openLocal)) { e.preventDefault(); ipcRenderer.send('shortcut', 'openLocal'); return; }

    if (typing && !hasMod) return;

    if (matchesCombo(e, sc.loupeShape)) {
      e.preventDefault();
      settings.loupeShape = settings.loupeShape === 'circle' ? 'rect' : 'circle';
      updateLoupeVisuals();
      ipcRenderer.send('settings:silentPatch', { loupeShape: settings.loupeShape });
      ipcRenderer.send('page:toast', `Loupe shape: ${settings.loupeShape === 'circle' ? 'Circle' : 'Rectangle'}`);
    } else if (matchesCombo(e, sc.loupeToggle)) {
      e.preventDefault();
      if (loupeActive) hideLoupe(); else showLoupe(lastPointerX || window.innerWidth / 2, lastPointerY || window.innerHeight / 2);
    } else if (matchesCombo(e, sc.loupeSmaller)) {
      e.preventDefault();
      settings.loupeSize = Math.max(160, settings.loupeSize - 30);
      updateLoupeVisuals();
      ipcRenderer.send('settings:silentPatch', { loupeSize: settings.loupeSize });
      ipcRenderer.send('page:toast', `Loupe size: ${settings.loupeSize}px`);
    } else if (matchesCombo(e, sc.loupeLarger)) {
      e.preventDefault();
      settings.loupeSize = Math.min(520, settings.loupeSize + 30);
      updateLoupeVisuals();
      ipcRenderer.send('settings:silentPatch', { loupeSize: settings.loupeSize });
      ipcRenderer.send('page:toast', `Loupe size: ${settings.loupeSize}px`);
    } else if (matchesCombo(e, sc.autoScroll)) {
      e.preventDefault();
      if (autoScrolling) stopAutoScroll(); else startAutoScroll();
    } else if (matchesCombo(e, sc.adjustments)) {
      e.preventDefault();
      ipcRenderer.send('shortcut', 'adjustments');
    } else if (matchesCombo(e, sc.fullscreen)) {
      e.preventDefault();
      ipcRenderer.send('shortcut', 'fullscreen');
    } else if (matchesCombo(e, sc.nextChapter)) {
      e.preventDefault();
      const { nextUrl } = findPrevNext();
      if (nextUrl) location.href = nextUrl; else ipcRenderer.send('page:toast', 'No Next Chapter link found');
    } else if (matchesCombo(e, sc.prevChapter)) {
      e.preventDefault();
      const { prevUrl } = findPrevNext();
      if (prevUrl) location.href = prevUrl; else ipcRenderer.send('page:toast', 'No Previous Chapter link found');
    } else if (matchesCombo(e, sc.scrollDown)) {
      e.preventDefault();
      window.scrollBy({ top: Math.round(window.innerHeight * 0.72), behavior: 'smooth' });
    } else if (matchesCombo(e, sc.scrollUp)) {
      e.preventDefault();
      window.scrollBy({ top: -Math.round(window.innerHeight * 0.72), behavior: 'smooth' });
    } else if (matchesCombo(e, sc.toggleInvert)) {
      e.preventDefault();
      ipcRenderer.send('shortcut', 'toggleInvert');
    } else if (!hasMod && e.key === '?') {
      ipcRenderer.send('shortcut', 'help');
    }
  }, true);

  window.addEventListener('scroll', () => {
    clearTimeout(scrollSaveTimer);
    scrollSaveTimer = setTimeout(() => {
      if (window.scrollY > 80) ipcRenderer.send('page:scrollSave', { url: location.href, y: window.scrollY });
    }, 1200);
  }, { passive: true });

  // ---- IPC commands from Main Process ----
  ipcRenderer.on('page:initCosmetic', (_e, list) => {
    if (Array.isArray(list) && list.length) {
      cachedEasyList = list;
      applyCosmeticAndWebtoonCss();
    }
  });
  ipcRenderer.on('page:applyConfig', (_e, cfg) => {
    settings = { ...settings, ...cfg };
    applyCosmeticAndWebtoonCss();
    applyImageAdjustments();
  });
  ipcRenderer.on('page:restoreScroll', (_e, y) => {
    if (y > 120) setTimeout(() => { try { window.scrollTo(0, y); } catch {} }, 350);
  });
  ipcRenderer.on('page:toggleLoupe', () => {
    if (loupeActive) hideLoupe(); else showLoupe(lastPointerX || window.innerWidth / 2, lastPointerY || window.innerHeight / 2);
  });
  ipcRenderer.on('page:toggleAutoScroll', () => {
    if (autoScrolling) stopAutoScroll(); else startAutoScroll();
  });
  ipcRenderer.on('page:enableZapper', () => enableZapper());
  function restoreZappedEl(el) {
    try {
      if (el.dataset && el.dataset.kuroZapped === '1') {
        const prev = el.dataset.kuroPrevDisplay || '';
        const pri = el.dataset.kuroPrevDisplayPri || '';
        if (prev) el.style.setProperty('display', prev, pri);
        else el.style.removeProperty('display');
        delete el.dataset.kuroZapped;
        delete el.dataset.kuroPrevDisplay;
        delete el.dataset.kuroPrevDisplayPri;
      }
    } catch {}
  }
  ipcRenderer.on('page:unhideSelector', (_e, selector) => {
    try {
      if (selector) {
        document.querySelectorAll(selector).forEach(restoreZappedEl);
      }
    } catch {}
    applyCosmeticAndWebtoonCss();
  });
  ipcRenderer.on('page:unhideAllZapped', () => {
    try {
      document.querySelectorAll('[data-kuro-zapped="1"]').forEach(restoreZappedEl);
    } catch {}
    applyCosmeticAndWebtoonCss();
  });
  ipcRenderer.on('page:deepClean', () => {
    const n = collapseAdGaps(true);
    ipcRenderer.send('page:toast', n > 0 ? `Collapsed ${n} blank ad gaps!` : 'Page already clean!');
  });
  ipcRenderer.on('page:jumpChapter', (_e, dir) => {
    const { prevUrl, nextUrl } = findPrevNext();
    const target = dir === 'next' ? nextUrl : prevUrl;
    if (target) location.href = target;
    else ipcRenderer.send('page:toast', `No ${dir === 'next' ? 'Next' : 'Previous'} Chapter link found`);
  });
  ipcRenderer.on('page:extractChapter', () => {
    try { ipcRenderer.send('reader:extracted', extractChapter()); } catch {}
  });

  // Boot CSS & gap cleaner when DOM is ready
  window.addEventListener('DOMContentLoaded', () => {
    try {
      applyCosmeticAndWebtoonCss();
      applyImageAdjustments();
      ipcRenderer.send('page:ready', location.href);
    } catch {}
  });
}
