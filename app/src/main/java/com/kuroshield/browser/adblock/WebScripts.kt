package com.kuroshield.browser.adblock

import org.json.JSONArray

/**
 * JavaScript & CSS shields + manga tools injected into WebView pages:
 * 1. Anti-popunder & click-hijack blocker
 * 2. Anti-adblock defuser (scroll lock / overlay walls)
 * 3. Cosmetic ad hiding CSS + user Element Zapper rules
 * 4. Interactive Element Zapper picker
 * 5. Smart Manga Chapter Extractor (lazy-loaded images, srcset, prev/next chapter links, cover)
 * 6. Manga page detector (lights up Reader Mode button in toolbar!)
 */
object WebScripts {

    /**
     * Injected at document start when supported (or onPageStarted).
     * Blocks popunders, fake window.open ads, and neutralizes anti-adblockers.
     */
    fun documentStartShield(
        blockPopups: Boolean,
        defuseAntiAdblock: Boolean,
        doNotTrack: Boolean
    ): String {
        val dntJs = if (doNotTrack) {
            """
            try {
              Object.defineProperty(navigator, 'doNotTrack', { get: () => '1', configurable: true });
              Object.defineProperty(navigator, 'globalPrivacyControl', { get: () => true, configurable: true });
            } catch(e) {}
            """
        } else ""

        val popupJs = if (blockPopups) {
            """
            (function(){
              const _origOpen = window.open;
              window.open = function(url, name, specs) {
                try {
                  if (!url || typeof url !== 'string') return null;
                  const lower = url.toLowerCase();
                  if (/pop|ad|click|banner|exoclick|juicy|adsterra|propeller|hilltop|monetag|magsrv|realsrv|tsyndicate|oclasrv|shorte|ouo\.io|adf\.ly/.test(lower)) {
                    if (window.KuroBridge && window.KuroBridge.onPopupBlocked) window.KuroBridge.onPopupBlocked(url);
                    return null;
                  }
                  const u = new URL(url, location.href);
                  if (u.hostname !== location.hostname && !document.hasFocus()) {
                    if (window.KuroBridge && window.KuroBridge.onPopupBlocked) window.KuroBridge.onPopupBlocked(url);
                    return null;
                  }
                } catch(e) { return null; }
                return _origOpen ? _origOpen.call(window, url, name, specs) : null;
              };
            })();
            """
        } else ""

        val antiAdblockJs = if (defuseAntiAdblock) {
            """
            (function(){
              try {
                const noop = function(){};
                const fakeBlock = {
                  onDetected: function(){ return this; },
                  onNotDetected: function(fn){ try{ if(typeof fn==='function') setTimeout(fn, 10); }catch(e){} return this; },
                  check: function(){ return false; },
                  emitEvent: noop,
                  clearEvent: noop,
                  setOption: function(){ return this; },
                  on: function(){ return this; }
                };
                ['fuckAdBlock','blockAdBlock','sniffAdBlock','FuckAdBlock','BlockAdBlock'].forEach(k => {
                  if (!window[k]) {
                    try { Object.defineProperty(window, k, { get: () => fakeBlock, set: noop, configurable: true }); } catch(e){}
                  }
                });
                window.canRunAds = true;
                window.isAdBlockActive = false;
                window.adblockEnabled = false;
              } catch(e){}
            })();
            """
        } else ""

        return """
            (function(){
              if (window.__kuroShieldInit) return;
              window.__kuroShieldInit = true;
              $dntJs
              $popupJs
              $antiAdblockJs
            })();
        """.trimIndent()
    }

    /**
     * Cosmetic filtering CSS + custom user-zapped selectors + sticky/floating manga ad cleanup.
     */
    fun cosmeticFilterJs(
        customSelectors: List<String>,
        defuseAntiAdblock: Boolean,
        easyListSelectors: List<String> = emptyList()
    ): String {
        val mergedExtra = (customSelectors + easyListSelectors).distinct()
        val selectorsJson = JSONArray(mergedExtra).toString()
        val unlockScrollJs = if (defuseAntiAdblock) {
            """
            try {
              if (document.body && getComputedStyle(document.body).overflow === 'hidden') {
                const modals = document.querySelectorAll('[class*="adblock" i], [id*="adblock" i], [class*="adb-overlay" i], [id*="adb-modal" i]');
                if (modals.length > 0) {
                  modals.forEach(m => m.remove());
                  document.body.style.overflow = 'auto';
                  document.documentElement.style.overflow = 'auto';
                }
              }
            } catch(e){}
            """
        } else ""

        return """
            (function(){
              const baseSelectors = [
                'ins.adsbygoogle',
                '[id^="google_ads_"]',
                '[id^="div-gpt-ad"]',
                '[class*="adsbygoogle"]',
                'iframe[src*="doubleclick"]',
                'iframe[src*="googlesyndication"]',
                'iframe[src*="exoclick"]',
                'iframe[src*="juicyads"]',
                'iframe[src*="adsterra"]',
                'iframe[src*="popads"]',
                'iframe[src*="propeller"]',
                'iframe[src*="magsrv"]',
                'iframe[src*="realsrv"]',
                'iframe[src*="tsyndicate"]',
                'iframe[src*="hilltopads"]',
                'iframe[src*="a-ads.com"]',
                'iframe[src*="bidgear"]',
                'iframe[src*="adskeeper"]',
                'iframe[src*="pubfuture"]',
                'iframe[src*="nutaku"]',
                'iframe[src*="jads.co"]',
                'iframe[src*="dynsrvtbg"]',
                'iframe[src*="trafficjunky"]',
                'iframe[src*="trafficstars"]',
                '.ad-container', '.ad-wrapper', '.ad-banner', '.ads-container',
                '.ad-slot', '.ad-unit', '.ad-box', '.advertisement', '.ad_area',
                '.floating-ad', '.sticky-ad', '.sticky-banner', '.bottom-ad',
                '.top-ad', '.popup-ad', '.pop-overlay', '.mgbox', '.taboola-widget',
                '[id^="taboola-"]', '[id^="outbrain_widget"]', '.OUTBRAIN',
                '.revcontent', '[data-ad-slot]', '[data-adsbygoogle-status]',
                'div[class*="c-ads"]', 'div[class*="ads-wrap"]', 'div[class*="manga-ad"]',
                'div[class*="k-ads"]', 'div[class*="code-block"]', 'div[class*="blox"]',
                'div[class*="ad_pos"]', 'div[class*="banner_slot"]', 'div[id*="asura-ad"]',
                'div[id*="flame-ad"]', 'div[class*="sticky-footer-ad"]',
                'a[href*="highperformanceformat"]', 'a[href*="effectivegatecpm"]',
                'a[href*="profitablegatecpm"]', 'a[href*="exoclick"]',
                'a[href*="nutaku"]', 'a[href*="hentaiheroes"]', 'a[href*="comixharem"]',
                'a[href*="fapceo"]', 'a[href*="hornyvilla"]', 'a[href*="stripchat"]',
                'a[href*="chaturbate"]', 'a[href*="bongacams"]', 'a[href*="livejasmin"]',
                'a[href*="juicyads"]', 'a[href*="jads.co"]', 'a[href*="adsterra"]',
                'a[href*="a-ads.com"]', 'a[href*="magsrv"]', 'a[href*="realsrv"]',
                'a[href*="tsyndicate"]', 'a[href*="hilltopads"]', 'a[href*="clickadu"]',
                'a[href*="monetag"]', 'a[href*="popads"]', 'a[href*="popcash"]',
                'a[href*="trafficjunky"]', 'a[href*="trafficstars"]', 'a[href*="adskeeper"]',
                'a[href*="bidgear"]', 'a[href*="pubfuture"]', 'a[href*="erogames"]',
                'a[href*="porngames"]', 'a[href*="adultgames"]'
              ];
              const extraSelectors = $selectorsJson;
              const all = baseSelectors.concat(extraSelectors || []);
              let style = document.getElementById('__kuro_cosmetic_css');
              if (!style) {
                style = document.createElement('style');
                style.id = '__kuro_cosmetic_css';
                (document.head || document.documentElement).appendChild(style);
              }
              // Chunk CSS rules safely so a single malformed selector can never break the whole stylesheet
              const safeChunks = [];
              for (let i = 0; i < all.length; i += 80) {
                const slice = all.slice(i, i + 80);
                safeChunks.push(slice.join(',\n') + ' { display: none !important; visibility: hidden !important; height: 0 !important; min-height: 0 !important; max-height: 0 !important; margin: 0 !important; padding: 0 !important; pointer-events: none !important; }');
              }
              style.textContent = safeChunks.join('\n');

              const safeEmbedRe = /youtube\.com|youtu\.be|vimeo\.com|cloudflare\.com|recaptcha|hcaptcha|disqus|giscus|twitter\.com|x\.com|reddit\.com|facebook\.com\/plugins/i;
              const badLinkRe = /highperformanceformat|effectivegatecpm|profitablegatecpm|exoclick|exosrv|magsrv|realsrv|tsyndicate|dynsrvtbg|juicyads|jads\.co|adsterra|a-ads\.com|propellerads|hilltopads|clickadu|monetag|galaksion|adskeeper|bidgear|pubfuture|nutaku|hentaiheroes|comixharem|fapceo|hornyvilla|stripchat|chaturbate|bongacams|livejasmin|popads|popcash|trafficjunky|trafficstars|erogames|porngames|adultgames|directlink|smartlink|alwingulla/i;

              function nukeAdsAndIframes() {
                try {
                  // 1. Kill 3rd-party / blank / ad iframes (eliminates ugly Web page green robot boxes!)
                  document.querySelectorAll('iframe').forEach(fr => {
                    const src = (fr.getAttribute('src') || fr.src || '').toLowerCase();
                    if (!src || src === 'about:blank' || src.startsWith('javascript:')) {
                      const cs = getComputedStyle(fr);
                      if (cs.position === 'fixed' || fr.offsetHeight >= 40 || fr.offsetWidth >= 100) {
                        fr.remove();
                      }
                      return;
                    }
                    if (safeEmbedRe.test(src)) return;
                    try {
                      const u = new URL(src, location.href);
                      if (u.hostname !== location.hostname) {
                        // Also collapse its fixed parent floating drawer if present
                        const p = fr.parentElement;
                        if (p && p !== document.body && getComputedStyle(p).position === 'fixed' && p.offsetHeight < 360) {
                          p.remove();
                        } else {
                          fr.remove();
                        }
                      }
                    } catch(e) { fr.remove(); }
                  });

                  // 2. Kill image ad banners linking directly to ad / adult-game / popunder domains
                  document.querySelectorAll('a[href]').forEach(a => {
                    const href = (a.getAttribute('href') || '').toLowerCase();
                    if (badLinkRe.test(href)) {
                      const box = a.closest('div, section, aside');
                      a.style.setProperty('display', 'none', 'important');
                      a.remove();
                      if (box && box !== document.body && !box.querySelector('img, p, h1, h2, h3') && box.offsetHeight < 420) {
                        box.style.setProperty('display', 'none', 'important');
                        box.style.setProperty('height', '0', 'important');
                      }
                    }
                  });

                  // 3. Kill sneaky invisible full-screen click traps & floating bottom ad drawers
                  document.querySelectorAll('a, div, aside, section').forEach(el => {
                    const cs = getComputedStyle(el);
                    const isFixed = cs.position === 'fixed' || cs.position === 'sticky';
                    if (isFixed && parseInt(cs.zIndex || '0', 10) >= 9999 &&
                        parseFloat(cs.opacity || '1') <= 0.05 &&
                        el.offsetWidth > window.innerWidth * 0.7 &&
                        el.offsetHeight > window.innerHeight * 0.5) {
                      el.remove();
                    }
                  });
                } catch(e){}
                $unlockScrollJs
              }

              nukeAdsAndIframes();
              if (!window.__kuroAdObserver && window.MutationObserver && document.body) {
                let t = null;
                window.__kuroAdObserver = new MutationObserver(() => {
                  clearTimeout(t);
                  t = setTimeout(nukeAdsAndIframes, 300);
                });
                window.__kuroAdObserver.observe(document.body, { childList: true, subtree: true });
              }
            })();
        """.trimIndent()
    }

    /**
     * Live website manga enhancer (v1.2.0):
     * - Locks horizontal wobble (overflow-x: hidden)
     * - Removes giant empty white/black gaps left by blocked ads & empty parent wrappers
     * - Stretches reader images edge-to-edge (100% width) with zero margin
     * - Forces lazy-loaded images to eagerly decode (fewer blank white gaps while auto-scrolling!)
     * - MutationObserver keeps cleaning dynamically-inserted Next.js/SPA ad slots
     */
    fun webtoonSeamlessFitJs(enabled: Boolean, eagerPreload: Boolean = true): String = if (enabled) {
        val eagerJs = if (eagerPreload) """
          try {
            document.querySelectorAll('img').forEach(img => {
              if (img.loading === 'lazy') img.loading = 'eager';
              img.decoding = 'async';
              const lazy = img.getAttribute('data-src') || img.getAttribute('data-original') || img.getAttribute('data-lazy-src');
              if (lazy && (!img.getAttribute('src') || img.getAttribute('src').includes('blank') || img.getAttribute('src').startsWith('data:image/svg'))) {
                img.setAttribute('src', lazy);
              }
            });
          } catch(e){}
        """ else ""

        """
        (function(){
          let st = document.getElementById('__kuro_webtoon_fit');
          if (!st) {
            st = document.createElement('style');
            st.id = '__kuro_webtoon_fit';
            (document.head || document.documentElement).appendChild(st);
          }
          st.textContent = `
            html, body {
              overflow-x: hidden !important;
              max-width: 100vw !important;
            }
            .reading-content img, #readerarea img, .reader-area img,
            .chapter-content img, .container-chapter-reader img, #vungdoc img,
            .page-break img, .viewer-list img, #chapter-reader img,
            .chapter-images img, .manga-reader img, .reader-images img,
            [class*="reader" i] img, [id*="reader" i] img {
              display: block !important;
              width: 100% !important;
              max-width: 100vw !important;
              height: auto !important;
              margin: 0 auto !important;
              padding: 0 !important;
              border: 0 !important;
              vertical-align: top !important;
            }
            .reading-content, #readerarea, .reader-area, .chapter-content,
            .container-chapter-reader, .page-break, #chapter-reader,
            [class*="reader-content" i] {
              margin: 0 !important;
              padding: 0 !important;
              line-height: 0 !important;
              font-size: 0 !important;
              gap: 0 !important;
              row-gap: 0 !important;
            }
            .reading-content p, #readerarea p, .chapter-content p,
            .page-break {
              margin: 0 !important;
              padding: 0 !important;
              line-height: 0 !important;
              min-height: 0 !important;
            }
            #readerarea > div:empty, .reading-content > div:empty,
            .chapter-content > div:empty, [class*="ad-space" i],
            [class*="ad_space" i], [class*="ad-wrap" i], [class*="ad-slot" i],
            [class*="banner-ad" i], [class*="spacer" i], [class*="k-ads" i],
            [class*="code-block" i], header.sticky, .fixed-bottom,
            [class*="floating-btn" i], [class*="discord-widget" i],
            .scrollToTop, #scrollToTop {
              display: none !important;
              height: 0 !important;
              min-height: 0 !important;
              max-height: 0 !important;
              margin: 0 !important;
              padding: 0 !important;
            }
          `;

          function collapseAdGaps() {
            try {
              const badRe = /ad[-_]?slot|ad[-_]?box|ad[-_]?wrap|ad[-_]?banner|adsense|adsbygoogle|sponsored|promo[-_]?box|k-ads|code-block/i;
              document.querySelectorAll('div, section, aside, center').forEach(el => {
                if (el.querySelector('img, picture, canvas')) return;
                const txt = (el.textContent || '').trim();
                const cls = ((el.className || '') + ' ' + (el.id || '')).toString();
                if (badRe.test(cls) && txt.length < 40) {
                  el.style.setProperty('display', 'none', 'important');
                  el.style.setProperty('height', '0', 'important');
                  el.style.setProperty('min-height', '0', 'important');
                  el.style.setProperty('margin', '0', 'important');
                  el.style.setProperty('padding', '0', 'important');
                  return;
                }
                // Collapse completely empty tall white/blank placeholder boxes (e.g. blocked ad containers)
                if (txt.length === 0 && el.children.length <= 2) {
                  const r = el.getBoundingClientRect();
                  const onlyHidden = Array.from(el.children).every(c => {
                    const cs = getComputedStyle(c);
                    return cs.display === 'none' || cs.visibility === 'hidden' || c.tagName === 'SCRIPT' || c.tagName === 'IFRAME' || c.tagName === 'INS';
                  });
                  if (onlyHidden && r.height >= 45 && r.height <= 900) {
                    el.style.setProperty('display', 'none', 'important');
                    el.style.setProperty('min-height', '0', 'important');
                    el.style.setProperty('height', '0', 'important');
                    el.style.setProperty('margin', '0', 'important');
                    el.style.setProperty('padding', '0', 'important');
                  }
                }
              });
            } catch(e){}
            $eagerJs
          }

          collapseAdGaps();
          if (!window.__kuroGapObserver && window.MutationObserver && document.body) {
            let timer = null;
            window.__kuroGapObserver = new MutationObserver(() => {
              clearTimeout(timer);
              timer = setTimeout(collapseAdGaps, 350);
            });
            window.__kuroGapObserver.observe(document.body, { childList: true, subtree: true });
          }
        })();
        """.trimIndent()
    } else {
        """
        (function(){
          const st = document.getElementById('__kuro_webtoon_fit');
          if (st) st.remove();
          if (window.__kuroGapObserver) {
            window.__kuroGapObserver.disconnect();
            window.__kuroGapObserver = null;
          }
        })();
        """.trimIndent()
    }

    /**
     * One-tap aggressive blank gap & sticky clutter cleaner for tough Next.js/SPA scan sites.
     */
    const val DEEP_CLEAN_GAPS_JS = """
        (function(){
          let removed = 0;
          try {
            document.querySelectorAll('div, section, aside, p, span').forEach(el => {
              if (el.querySelector('img, picture, canvas, a, button, input')) return;
              const txt = (el.textContent || '').trim();
              if (txt.length === 0) {
                const r = el.getBoundingClientRect();
                if (r.height >= 60 && r.height <= 1200) {
                  el.style.setProperty('display', 'none', 'important');
                  el.style.setProperty('height', '0', 'important');
                  el.style.setProperty('min-height', '0', 'important');
                  el.style.setProperty('margin', '0', 'important');
                  el.style.setProperty('padding', '0', 'important');
                  removed++;
                }
              }
            });
            // Also collapse tall margin/padding inside reader image wrappers
            document.querySelectorAll('img').forEach(img => {
              const r = img.getBoundingClientRect();
              if (r.width >= 200) {
                img.style.setProperty('margin-top', '0', 'important');
                img.style.setProperty('margin-bottom', '0', 'important');
                if (img.loading === 'lazy') img.loading = 'eager';
              }
            });
          } catch(e){}
          return removed;
        })();
    """

    /**
     * Night Reading Invert Filter for bright white webtoon backgrounds.
     */
    fun invertColorsJs(enabled: Boolean): String = if (enabled) {
        """
        (function(){
          let st = document.getElementById('__kuro_invert_css');
          if (!st) {
            st = document.createElement('style');
            st.id = '__kuro_invert_css';
            (document.head || document.documentElement).appendChild(st);
          }
          st.textContent = 'html { filter: invert(0.92) hue-rotate(180deg) !important; background: #111 !important; }';
        })();
        """.trimIndent()
    } else {
        """
        (function(){
          const st = document.getElementById('__kuro_invert_css');
          if (st) st.remove();
        })();
        """.trimIndent()
    }

    /**
     * Finds Previous and Next chapter links on any manga website for floating quick-jump buttons.
     */
    const val DETECT_PREV_NEXT_LINKS = """
        (function(){
          try {
            function absUrl(raw) {
              if (!raw) return '';
              try { return new URL(raw, location.href).href; } catch(e) { return ''; }
            }
            let prevUrl = '';
            let nextUrl = '';
            const links = Array.from(document.querySelectorAll('a[href]'));
            for (const a of links) {
              const href = a.getAttribute('href') || '';
              if (!href || href.startsWith('#') || href.startsWith('javascript:')) continue;
              const txt = (a.textContent || '').trim().toLowerCase();
              const cls = ((a.className || '') + ' ' + (a.id || '') + ' ' + (a.getAttribute('rel') || '') + ' ' + (a.getAttribute('aria-label') || '')).toLowerCase();
              const abs = absUrl(href);
              if (!abs || abs === location.href) continue;

              if (!nextUrl && (/^(next|next\s*chapter|next\s*ch\.?|next\s*ep\.?|next\s*[»>→]|[»>→]\s*next)$/.test(txt) ||
                  /\bnext[-_](page|chap|chapter|btn|episode)\b|\bch-next\b|\bnavi-change-chapter-btn-next\b/.test(cls) ||
                  a.getAttribute('rel') === 'next')) {
                nextUrl = abs;
              }
              if (!prevUrl && (/^(prev|previous|prev\s*chapter|previous\s*chapter|prev\s*ch\.?|prev\s*ep\.?|[«<←]\s*prev)$/.test(txt) ||
                  /\bprev[-_](page|chap|chapter|btn|episode)\b|\bch-prev\b|\bnavi-change-chapter-btn-prev\b/.test(cls) ||
                  a.getAttribute('rel') === 'prev')) {
                prevUrl = abs;
              }
            }
            return JSON.stringify({ prevUrl: prevUrl, nextUrl: nextUrl });
          } catch(e) {
            return JSON.stringify({ prevUrl: '', nextUrl: '' });
          }
        })();
    """

    /**
     * Interactive Element Zapper: tap any annoying element/banner to highlight & save CSS selector per domain.
     */
    const val ENABLE_ELEMENT_ZAPPER = """
        (function(){
          if (window.__kuroZapperActive) return;
          window.__kuroZapperActive = true;
          function cssPath(el) {
            if (!(el instanceof Element)) return '';
            if (el.id && /^[a-zA-Z][\w-]*$/.test(el.id)) return '#' + CSS.escape(el.id);
            const parts = [];
            let cur = el;
            while (cur && cur.nodeType === 1 && cur !== document.body && parts.length < 4) {
              let sel = cur.nodeName.toLowerCase();
              if (cur.id && /^[a-zA-Z][\w-]*$/.test(cur.id)) {
                parts.unshift('#' + CSS.escape(cur.id));
                break;
              }
              if (cur.classList && cur.classList.length > 0) {
                const cls = Array.from(cur.classList).filter(c => /^[a-zA-Z][\w-]*$/.test(c)).slice(0, 2);
                if (cls.length) sel += '.' + cls.map(c => CSS.escape(c)).join('.');
              }
              parts.unshift(sel);
              cur = cur.parentElement;
            }
            return parts.join(' > ');
          }
          window.__kuroZapperHandler = function(e) {
            e.preventDefault();
            e.stopPropagation();
            const target = e.target;
            if (!target || target === document.body || target === document.documentElement) return;
            const sel = cssPath(target);
            if (target.dataset.kuroZapped !== '1') {
              target.dataset.kuroPrevDisplay = target.style.getPropertyValue('display') || '';
              target.dataset.kuroPrevDisplayPri = target.style.getPropertyPriority('display') || '';
              target.dataset.kuroZapped = '1';
            }
            target.style.setProperty('display', 'none', 'important');
            if (window.KuroBridge && window.KuroBridge.onElementZapped) {
              window.KuroBridge.onElementZapped(sel);
            }
          };
          document.addEventListener('click', window.__kuroZapperHandler, true);
        })();
    """

    const val DISABLE_ELEMENT_ZAPPER = """
        (function(){
          if (!window.__kuroZapperActive) return;
          window.__kuroZapperActive = false;
          if (window.__kuroZapperHandler) {
            document.removeEventListener('click', window.__kuroZapperHandler, true);
            window.__kuroZapperHandler = null;
          }
        })();
    """

    fun unhideSelectorJs(selector: String): String {
        val selJson = org.json.JSONObject.quote(selector)
        return """
            (function(){
              try {
                const els = document.querySelectorAll($selJson);
                els.forEach(function(el) {
                  if (el.dataset && el.dataset.kuroZapped === '1') {
                    const prev = el.dataset.kuroPrevDisplay || '';
                    const pri = el.dataset.kuroPrevDisplayPri || '';
                    if (prev) el.style.setProperty('display', prev, pri);
                    else el.style.removeProperty('display');
                    delete el.dataset.kuroZapped;
                    delete el.dataset.kuroPrevDisplay;
                    delete el.dataset.kuroPrevDisplayPri;
                  }
                });
              } catch(e) {}
            })();
        """.trimIndent()
    }

    const val UNHIDE_ALL_ZAPPED = """
        (function(){
          try {
            document.querySelectorAll('[data-kuro-zapped="1"]').forEach(function(el) {
              const prev = el.dataset.kuroPrevDisplay || '';
              const pri = el.dataset.kuroPrevDisplayPri || '';
              if (prev) el.style.setProperty('display', prev, pri);
              else el.style.removeProperty('display');
              delete el.dataset.kuroZapped;
              delete el.dataset.kuroPrevDisplay;
              delete el.dataset.kuroPrevDisplayPri;
            });
          } catch(e) {}
        })();
    """

    /**
     * Lightweight detector to tell the toolbar whether this page looks like a manga chapter.
     */
    const val DETECT_MANGA_CHAPTER = """
        (function(){
          try {
            const imgs = Array.from(document.querySelectorAll('img'));
            let largeCount = 0;
            imgs.forEach(img => {
              const r = img.getBoundingClientRect();
              const w = Math.max(img.naturalWidth || 0, r.width || 0);
              const h = Math.max(img.naturalHeight || 0, r.height || 0);
              const src = (img.currentSrc || img.src || img.dataset.src || img.dataset.original || img.getAttribute('data-lazy-src') || '').toLowerCase();
              if (!src || /logo|icon|avatar|emoji|banner|ads?|sponsor|favicon|discord|patreon|ko-fi/.test(src)) return;
              if (w >= 320 && h >= 260) largeCount++;
              else if (img.dataset.src || img.dataset.original || img.getAttribute('data-lazy-src')) {
                if (/page|chap|img|image|manga|comic|webtoon|scan|cdn|001|002|01|02/.test(src)) largeCount++;
              }
            });
            const urlLower = location.href.toLowerCase();
            const isChapterUrl = /chapter|chap|ch[-_/]|episode|ep[-_/]|\/read\/|\/viewer\/|\/manga\/.*\/\d+/.test(urlLower);
            const hasPrevNext = Array.from(document.querySelectorAll('a, button')).some(el => {
              const t = (el.textContent || '').trim().toLowerCase();
              const c = (el.className || '').toString().toLowerCase();
              return /^(next|prev|previous|next chapter|prev chapter|ch\.?\s*next|next\s*»|«\s*prev)$/.test(t) ||
                     /next[-_]?chap|prev[-_]?chap|btn[-_]?next|btn[-_]?prev/.test(c);
            });
            return JSON.stringify({
              imageCount: largeCount,
              hasPrevNext: hasPrevNext,
              chapterTitle: document.title || '',
              isLikelyManga: largeCount >= 4 || (isChapterUrl && largeCount >= 2)
            });
          } catch(e) {
            return JSON.stringify({ imageCount: 0, hasPrevNext: false, chapterTitle: '', isLikelyManga: false });
          }
        })();
    """

    /**
     * Full Manga Chapter Extractor: pulls ordered image URLs (handling lazy loading,
     * data-src, data-original, data-cfsrc, srcset), cover URL, manga title, chapter title,
     * and Previous / Next chapter navigation URLs.
     */
    const val EXTRACT_MANGA_CHAPTER = """
        (function(){
          try {
            function absUrl(raw) {
              if (!raw) return '';
              raw = raw.trim();
              if (raw.startsWith('data:') && raw.length < 200) return '';
              try { return new URL(raw, location.href).href; } catch(e) { return ''; }
            }
            function bestFromSrcset(ss) {
              if (!ss) return '';
              const parts = ss.split(',').map(p => p.trim().split(/\s+/)[0]).filter(Boolean);
              return parts.length ? parts[parts.length - 1] : '';
            }
            function getImgUrl(img) {
              const attrs = ['data-original', 'data-src', 'data-lazy-src', 'data-full-url',
                             'data-cfsrc', 'data-echo', 'data-url', 'data-image-src', 'data-ks-lazyload'];
              for (const a of attrs) {
                const v = img.getAttribute(a);
                if (v && v.trim() && !v.startsWith('data:image/svg') && !v.includes('blank.') && !v.includes('loading.')) {
                  return absUrl(v);
                }
              }
              const ss = bestFromSrcset(img.getAttribute('srcset') || img.getAttribute('data-srcset'));
              if (ss) return absUrl(ss);
              const cur = img.currentSrc || img.getAttribute('src') || '';
              if (cur && !cur.startsWith('data:image/svg') && !cur.includes('blank.') && !cur.includes('loading.')) {
                return absUrl(cur);
              }
              return '';
            }

            // Prefer well-known manga reader containers if present
            const containerSelectors = [
              '.reading-content', '#readerarea', '.reader-area', '.chapter-content',
              '.container-chapter-reader', '#vungdoc', '.page-break', '.viewer-list',
              '#chapter-reader', '.chapter-images', '#images', '.manga-reader',
              '.reader-images', '[class*="chapter-reader" i]', '[class*="reader-content" i]',
              '[id*="reader" i]', 'article', 'main'
            ];
            let imgs = [];
            for (const sel of containerSelectors) {
              const c = document.querySelector(sel);
              if (c) {
                const found = Array.from(c.querySelectorAll('img'));
                if (found.length >= 3) { imgs = found; break; }
              }
            }
            if (imgs.length < 3) {
              imgs = Array.from(document.querySelectorAll('img'));
            }

            const seen = new Set();
            const urls = [];
            const skipRe = /logo|avatar|icon|emoji|badge|favicon|banner|ads?[-_/]|sponsor|discord|patreon|ko-fi|paypal|gravatar|button|loading|spinner|blank\.gif|pixel\.gif|placeholder|1x1|tracker|counter|facebook|twitter|instagram|tiktok/i;

            for (const img of imgs) {
              const url = getImgUrl(img);
              if (!url || seen.has(url)) continue;
              if (skipRe.test(url)) continue;
              const r = img.getBoundingClientRect();
              const w = Math.max(img.naturalWidth || 0, r.width || 0);
              const h = Math.max(img.naturalHeight || 0, r.height || 0);
              const isTinyLoaded = (img.complete && img.naturalWidth > 0 && (img.naturalWidth < 200 || img.naturalHeight < 150));
              if (isTinyLoaded) continue;
              if (w > 0 && h > 0 && (w < 180 && h < 180)) continue;
              // Keep unloaded lazy images OR large rendered images
              if (w >= 200 || h >= 200 || !img.complete || img.getAttribute('data-src') || img.getAttribute('data-original') || img.getAttribute('data-lazy-src')) {
                seen.add(url);
                urls.push(url);
              }
            }

            // Detect Prev & Next chapter links
            let prevUrl = '';
            let nextUrl = '';
            const links = Array.from(document.querySelectorAll('a[href]'));
            for (const a of links) {
              const href = a.getAttribute('href') || '';
              if (!href || href.startsWith('#') || href.startsWith('javascript:')) continue;
              const txt = (a.textContent || '').trim().toLowerCase();
              const cls = ((a.className || '') + ' ' + (a.id || '') + ' ' + (a.getAttribute('rel') || '') + ' ' + (a.getAttribute('title') || '')).toLowerCase();
              const abs = absUrl(href);
              if (!abs || abs === location.href) continue;

              if (!nextUrl && (/^(next|next\s*chapter|next\s*ch\.?|next\s*ep\.?|next\s*[»>→]|[»>→]\s*next)$/.test(txt) ||
                  /\bnext[-_](page|chap|chapter|btn|episode)\b|\brel=["']?next|\bbtn[-_]next\b|\bch-next\b/.test(cls) ||
                  a.getAttribute('rel') === 'next')) {
                nextUrl = abs;
              }
              if (!prevUrl && (/^(prev|previous|prev\s*chapter|previous\s*chapter|prev\s*ch\.?|prev\s*ep\.?|[«<←]\s*prev)$/.test(txt) ||
                  /\bprev[-_](page|chap|chapter|btn|episode)\b|\brel=["']?prev|\bbtn[-_]prev\b|\bch-prev\b/.test(cls) ||
                  a.getAttribute('rel') === 'prev')) {
                prevUrl = abs;
              }
            }

            // Extract cover image & clean title
            const ogImg = document.querySelector('meta[property="og:image"], meta[name="twitter:image"]');
            const cover = ogImg ? absUrl(ogImg.getAttribute('content') || '') : (urls[0] || '');
            const ogTitle = document.querySelector('meta[property="og:title"]');
            const rawTitle = (document.title || (ogTitle ? ogTitle.getAttribute('content') : '') || '').trim();
            const h1 = document.querySelector('h1');
            const chapTitle = (h1 && h1.textContent.trim().length > 0 && h1.textContent.trim().length < 120)
              ? h1.textContent.trim()
              : rawTitle;
            // Attempt to strip chapter suffix for series name
            const mangaTitle = chapTitle
              .replace(/\s*[-–|:]\s*(chapter|chap|ch\.?|episode|ep\.?)\s*\d.*$/i, '')
              .replace(/\s+(chapter|chap|ch\.?|episode|ep\.?)\s*\d.*$/i, '')
              .trim() || chapTitle;

            return JSON.stringify({
              sourceUrl: location.href,
              chapterTitle: chapTitle,
              mangaTitle: mangaTitle,
              coverUrl: cover,
              imageUrls: urls,
              prevChapterUrl: prevUrl,
              nextChapterUrl: nextUrl
            });
          } catch(e) {
            return JSON.stringify({
              sourceUrl: location.href,
              chapterTitle: document.title || '',
              mangaTitle: document.title || '',
              coverUrl: '',
              imageUrls: [],
              prevChapterUrl: '',
              nextChapterUrl: ''
            });
          }
        })();
    """
}
