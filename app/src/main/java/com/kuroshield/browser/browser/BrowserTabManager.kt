package com.kuroshield.browser.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.kuroshield.browser.adblock.AdBlockEngine
import com.kuroshield.browser.adblock.BlockReason
import com.kuroshield.browser.adblock.WebScripts
import com.kuroshield.browser.data.BrowserTab
import com.kuroshield.browser.data.LocalStore
import com.kuroshield.browser.data.MangaPageDetection
import org.json.JSONObject

interface BrowserCallbacks {
    fun onTabUpdated(tab: BrowserTab)
    fun onProgressChanged(tab: BrowserTab, progress: Int)
    fun onShieldCountChanged(tab: BrowserTab)
    fun onMangaDetected(tab: BrowserTab, detection: MangaPageDetection)
    fun onPopupBlocked(tab: BrowserTab, url: String)
    fun onElementZapped(tab: BrowserTab, selector: String)
    fun onFindResult(activeIndex: Int, total: Int)
    fun onDownloadRequested(url: String, userAgent: String, contentDisposition: String, mimeType: String)
    fun onPageScroll(tab: BrowserTab, scrollY: Int, oldScrollY: Int, progressPercent: Int)
    fun onPrevNextDetected(tab: BrowserTab, prevUrl: String, nextUrl: String)
}

/**
 * Manages browser tabs, live WebView caching (instant switching with zero reload!),
 * thumbnails for the Tab Switcher grid, local scroll position memory,
 * and deep Brave-style AdBlockEngine integration per WebView.
 */
class BrowserTabManager(
    private val context: Context,
    private val store: LocalStore,
    private val adBlock: AdBlockEngine,
    private val callbacks: BrowserCallbacks
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val webViews = LinkedHashMap<String, WebView>(8, 0.75f, true)
    private val thumbnails = HashMap<String, Bitmap>()
    private val failedHttpsHosts = HashSet<String>()
    private val maxLiveWebViews = 6

    var currentTabId: String = ""
        private set

    val tabs: MutableList<BrowserTab> get() = store.tabs

    val currentTab: BrowserTab?
        get() = tabs.firstOrNull { it.id == currentTabId } ?: tabs.firstOrNull()

    fun initInitialTabs(): BrowserTab {
        if (store.settings.restoreTabsOnStart && tabs.isNotEmpty()) {
            val savedId = store.activeTabId
            val active = tabs.firstOrNull { it.id == savedId } ?: tabs.first()
            currentTabId = active.id
            return active
        }
        if (tabs.isEmpty()) {
            val first = BrowserTab(url = BrowserTab.HOME_URL, title = "New Tab")
            tabs.add(first)
            store.saveTabs()
            currentTabId = first.id
            store.activeTabId = first.id
            return first
        }
        currentTabId = tabs.first().id
        return tabs.first()
    }

    fun createTab(
        url: String = BrowserTab.HOME_URL,
        isPrivate: Boolean = false,
        switchTo: Boolean = true
    ): BrowserTab {
        val tab = BrowserTab(
            url = url,
            title = if (url == BrowserTab.HOME_URL) if (isPrivate) "Private Tab" else "New Tab" else url,
            isPrivate = isPrivate
        )
        tabs.add(tab)
        if (!isPrivate) store.saveTabs()
        if (switchTo) {
            selectTab(tab.id)
        }
        return tab
    }

    fun selectTab(tabId: String): BrowserTab? {
        val target = tabs.firstOrNull { it.id == tabId } ?: return null
        // Save thumbnail & scroll of previous tab
        currentTab?.let { prev ->
            webViews[prev.id]?.let { wv ->
                captureThumbnail(prev.id, wv)
                if (store.settings.autoRememberScroll && !prev.isHome && !prev.isPrivate) {
                    prev.scrollY = wv.scrollY
                    store.setScrollPosition(prev.url, wv.scrollY)
                }
            }
        }
        currentTabId = target.id
        store.activeTabId = target.id
        callbacks.onTabUpdated(target)
        return target
    }

    fun closeTab(tabId: String): BrowserTab? {
        val idx = tabs.indexOfFirst { it.id == tabId }
        if (idx == -1) return null
        val removed = tabs.removeAt(idx)
        if (!removed.isPrivate) {
            store.closedTabs.add(0, removed)
            while (store.closedTabs.size > 20) store.closedTabs.removeAt(store.closedTabs.size - 1)
            store.saveClosedTabs()
        }
        destroyWebView(removed.id)
        thumbnails.remove(removed.id)
        store.saveTabs()

        if (tabs.isEmpty()) {
            return createTab(BrowserTab.HOME_URL, isPrivate = false, switchTo = true)
        }
        if (currentTabId == removed.id) {
            val nextIdx = idx.coerceAtMost(tabs.lastIndex)
            val next = tabs[nextIdx]
            currentTabId = next.id
            store.activeTabId = next.id
            callbacks.onTabUpdated(next)
            return next
        }
        return currentTab
    }

    fun closeAllTabs(): BrowserTab {
        val saved = tabs.filter { !it.isPrivate }
        if (saved.isNotEmpty()) {
            store.closedTabs.addAll(0, saved)
            while (store.closedTabs.size > 20) store.closedTabs.removeAt(store.closedTabs.size - 1)
            store.saveClosedTabs()
        }
        webViews.values.forEach { it.destroy() }
        webViews.clear()
        thumbnails.clear()
        tabs.clear()
        return createTab(BrowserTab.HOME_URL, isPrivate = false, switchTo = true)
    }

    fun undoCloseTab(): BrowserTab? {
        if (store.closedTabs.isEmpty()) return null
        val restored = store.closedTabs.removeAt(0)
        store.saveClosedTabs()
        tabs.add(restored)
        store.saveTabs()
        selectTab(restored.id)
        return restored
    }

    /**
     * Mirrors non-private tabs from the synced device while preserving private tabs
     * and keeping already-open matching WebViews alive (no needless reload flicker!).
     */
    fun applyRemoteTabs(
        remoteTabs: List<com.kuroshield.browser.sync.RemoteSyncTab>,
        activeUrl: String
    ): BrowserTab? {
        if (remoteTabs.isEmpty()) return currentTab
        val privateTabs = tabs.filter { it.isPrivate }
        val existingPublic = tabs.filter { !it.isPrivate && !it.isHome }
        val pool = existingPublic.toMutableList()
        val keptIds = mutableSetOf<String>()
        val nextPublic = mutableListOf<BrowserTab>()

        var targetActive: BrowserTab? = null
        remoteTabs.forEach { rt ->
            val matchIdx = pool.indexOfFirst { it.url == rt.url }
            val tab = if (matchIdx >= 0) {
                pool.removeAt(matchIdx).apply {
                    if (rt.title.isNotBlank()) title = rt.title
                    isMangaTab = isMangaTab || rt.isManga
                    if (rt.scrollY > 60) scrollY = rt.scrollY
                }
            } else {
                BrowserTab(
                    url = rt.url,
                    title = rt.title.ifBlank { store.domainOf(rt.url) },
                    isPrivate = false,
                    isMangaTab = rt.isManga,
                    scrollY = rt.scrollY
                )
            }
            keptIds.add(tab.id)
            nextPublic.add(tab)
            if (rt.active || (activeUrl.isNotBlank() && rt.url == activeUrl)) {
                targetActive = tab
            }
        }

        // Destroy WebViews of non-private tabs that were closed on the other device
        existingPublic.forEach { old ->
            if (old.id !in keptIds) {
                destroyWebView(old.id)
                thumbnails.remove(old.id)
            }
        }

        tabs.clear()
        tabs.addAll(nextPublic)
        tabs.addAll(privateTabs)
        store.saveTabs()

        val currentIsPrivate = privateTabs.any { it.id == currentTabId }
        val resolved = if (currentIsPrivate) {
            privateTabs.firstOrNull { it.id == currentTabId }
        } else {
            targetActive ?: nextPublic.firstOrNull()
        }
        if (resolved != null) {
            currentTabId = resolved.id
            store.activeTabId = resolved.id
        }
        return resolved
    }

    fun getThumbnail(tabId: String): Bitmap? = thumbnails[tabId]

    fun getOrCreateWebView(tab: BrowserTab): WebView {
        webViews[tab.id]?.let { existing ->
            applyShieldPreferencesToWebView(existing, tab)
            return existing
        }
        // Evict oldest live WebView if cache exceeds limit (keeping its scroll position saved!)
        if (webViews.size >= maxLiveWebViews) {
            val eldestKey = webViews.entries.firstOrNull { it.key != tab.id }?.key
            if (eldestKey != null) {
                tabs.firstOrNull { it.id == eldestKey }?.let { oldTab ->
                    webViews[eldestKey]?.let { oldWv ->
                        captureThumbnail(eldestKey, oldWv)
                        if (!oldTab.isHome && !oldTab.isPrivate) {
                            oldTab.scrollY = oldWv.scrollY
                            store.setScrollPosition(oldTab.url, oldWv.scrollY)
                        }
                    }
                }
                destroyWebView(eldestKey)
            }
        }
        val wv = buildWebView(tab)
        webViews[tab.id] = wv
        if (!tab.isHome) {
            wv.loadUrl(tab.url)
        }
        return wv
    }

    fun getWebViewIfExists(tabId: String): WebView? = webViews[tabId]

    fun refreshAllWebViewShields() {
        tabs.forEach { t ->
            webViews[t.id]?.let { applyShieldPreferencesToWebView(it, t) }
        }
    }

    fun saveAllScrollPositions() {
        if (!store.settings.autoRememberScroll) return
        tabs.forEach { t ->
            if (!t.isHome && !t.isPrivate) {
                webViews[t.id]?.let { wv ->
                    val y = wv.scrollY
                    if (y > 0) {
                        t.scrollY = y
                        store.setScrollPosition(t.url, y)
                    }
                }
            }
        }
        store.saveTabs()
    }

    fun destroyAll() {
        saveAllScrollPositions()
        webViews.values.forEach {
            it.stopLoading()
            it.destroy()
        }
        webViews.clear()
    }

    private fun destroyWebView(tabId: String) {
        webViews.remove(tabId)?.let {
            it.stopLoading()
            it.destroy()
        }
    }

    fun captureThumbnail(tabId: String, wv: WebView) {
        try {
            if (wv.width <= 0 || wv.height <= 0) return
            val scale = 0.25f
            val tw = (wv.width * scale).toInt().coerceAtLeast(120)
            val th = (wv.height * scale).toInt().coerceAtLeast(160)
            val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.RGB_565)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.parseColor("#0E0E13"))
            canvas.scale(scale, scale)
            wv.draw(canvas)
            thumbnails[tabId]?.recycle()
            thumbnails[tabId] = bmp
        } catch (_: Exception) {}
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWebView(tab: BrowserTab): WebView {
        val wv = WebView(context)
        wv.setBackgroundColor(Color.parseColor("#0E0E13"))
        wv.isVerticalScrollBarEnabled = true
        wv.isHorizontalScrollBarEnabled = false
        wv.settings.apply {
            javaScriptEnabled = store.settings.javascriptEnabled
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = if (tab.isPrivate) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            allowFileAccess = false
            allowContentAccess = true
            safeBrowsingEnabled = true
        }

        // Apply Dark UI preference if supported
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, false)
        }

        applyShieldPreferencesToWebView(wv, tab)

        // Document-start shield script (blocks popunders + anti-adblock before site JS executes!)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                val initScript = WebScripts.documentStartShield(
                    blockPopups = store.settings.blockPopups,
                    defuseAntiAdblock = store.settings.antiAdblockDefuse,
                    doNotTrack = store.settings.doNotTrack
                )
                WebViewCompat.addDocumentStartJavaScript(wv, initScript, setOf("*"))
            } catch (_: Exception) {}
        }

        wv.addJavascriptInterface(KuroBridge(tab), "KuroBridge")

        wv.setFindListener { activeMatchOrdinal, numberOfMatches, _ ->
            mainHandler.post { callbacks.onFindResult(activeMatchOrdinal, numberOfMatches) }
        }

        wv.setDownloadListener(DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            mainHandler.post {
                callbacks.onDownloadRequested(url, userAgent, contentDisposition, mimeType)
            }
        })

        wv.webViewClient = object : WebViewClient() {

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val reqUrl = request?.url?.toString() ?: return null
                // Do not intercept main frame document navigation directly (let shouldOverrideUrlLoading handle redirects)
                if (request.isForMainFrame) return null

                val pageUrl = tab.url
                val result = adBlock.shouldBlockRequest(reqUrl, pageUrl)
                if (result.blocked) {
                    recordBlock(tab, result.reason)
                    return adBlock.createEmptyResponse(reqUrl)
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                val targetUrl = uri.toString()
                val scheme = uri.scheme?.lowercase() ?: ""

                // Block non-http spam schemes / intent hijackers
                if (scheme != "http" && scheme != "https" && scheme != "about") {
                    return true
                }

                // Popup / redirect guard against known manga popunder networks
                if (adBlock.isSuspiciousPopupOrRedirect(targetUrl, tab.url)) {
                    recordBlock(tab, BlockReason.POPUP_REDIRECT)
                    mainHandler.post { callbacks.onPopupBlocked(tab, targetUrl) }
                    return true
                }

                // HTTPS Upgrade (Brave-style)
                val site = store.getShieldsFor(targetUrl)
                if (scheme == "http" && store.settings.globalShieldsEnabled && site.shieldsEnabled && site.upgradeHttps) {
                    val host = uri.host?.lowercase() ?: ""
                    val isLocal = host == "localhost" || host.startsWith("127.") || host.startsWith("192.168.") || host.startsWith("10.")
                    if (!isLocal && !failedHttpsHosts.contains(host)) {
                        val upgraded = targetUrl.replaceFirst("http://", "https://")
                        tab.upgradedOnTab++
                        store.settings.totalHttpsUpgrades++
                        view?.loadUrl(upgraded)
                        return true
                    }
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (url.isNullOrBlank()) return
                if (url != tab.url) {
                    tab.adsBlockedOnTab = 0
                    tab.trackersBlockedOnTab = 0
                    tab.popupsBlockedOnTab = 0
                    tab.upgradedOnTab = 0
                }
                tab.url = url
                tab.lastUpdated = System.currentTimeMillis()
                if (!tab.isPrivate) store.saveTabs()

                // Inject shield JS early for devices lacking DOCUMENT_START_SCRIPT
                val site = store.getShieldsFor(url)
                if (store.settings.globalShieldsEnabled && site.shieldsEnabled) {
                    view?.evaluateJavascript(
                        WebScripts.documentStartShield(
                            blockPopups = site.blockPopups,
                            defuseAntiAdblock = site.antiAdblockDefuse,
                            doNotTrack = store.settings.doNotTrack
                        ),
                        null
                    )
                }
                mainHandler.post {
                    callbacks.onTabUpdated(tab)
                    callbacks.onShieldCountChanged(tab)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (view == null || url.isNullOrBlank() || url.startsWith("about:")) return

                tab.url = url
                val title = view.title?.takeIf { it.isNotBlank() } ?: tab.title
                tab.title = title
                tab.lastUpdated = System.currentTimeMillis()

                // Record local history
                if (!tab.isPrivate) {
                    store.addHistory(url, title, tab.isMangaTab)
                    store.saveTabs()
                }

                // Inject cosmetic CSS (uBlock/EasyList + user element-zapped selectors) + iframe/banner killer
                val site = store.getShieldsFor(url)
                if (store.settings.globalShieldsEnabled && site.shieldsEnabled && site.cosmeticFiltering) {
                    view.evaluateJavascript(
                        WebScripts.cosmeticFilterJs(site.customHideSelectors, site.antiAdblockDefuse, adBlock.cosmeticRules),
                        null
                    )
                }

                // Inject live manga website enhancements (collapse ad gaps, full-width panels, eager preload, invert)
                if (store.settings.webtoonSeamlessFit) {
                    view.evaluateJavascript(
                        WebScripts.webtoonSeamlessFitJs(true, store.settings.eagerPreloadImages),
                        null
                    )
                }
                if (store.settings.browserInvertColors) {
                    view.evaluateJavascript(WebScripts.invertColorsJs(true), null)
                }

                // Restore exact local scroll position if returning to this chapter/page!
                if (store.settings.autoRememberScroll) {
                    val savedY = store.getScrollPosition(url)
                    if (savedY > 120) {
                        mainHandler.postDelayed({
                            view.scrollTo(0, savedY)
                        }, 450)
                    }
                }

                // Auto-detect if this page is a manga chapter & grab prev/next links
                if (store.settings.autoDetectManga) {
                    mainHandler.postDelayed({
                        detectMangaOnPage(view, tab)
                        detectPrevNextLinks(view, tab)
                    }, 900)
                } else {
                    mainHandler.postDelayed({ detectPrevNextLinks(view, tab) }, 900)
                }

                mainHandler.postDelayed({ captureThumbnail(tab.id, view) }, 600)
                mainHandler.post { callbacks.onTabUpdated(tab) }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (view == null || url.isNullOrBlank() || url.startsWith("about:") || isReload) return
                if (url != tab.url) {
                    tab.url = url
                    tab.lastUpdated = System.currentTimeMillis()
                    if (!tab.isPrivate) {
                        store.addHistory(url, view.title?.takeIf { it.isNotBlank() } ?: tab.title, tab.isMangaTab)
                        store.saveTabs()
                    }
                    if (store.settings.webtoonSeamlessFit) {
                        mainHandler.postDelayed({
                            view.evaluateJavascript(
                                WebScripts.webtoonSeamlessFitJs(true, store.settings.eagerPreloadImages),
                                null
                            )
                        }, 600)
                    }
                    mainHandler.postDelayed({ detectPrevNextLinks(view, tab) }, 800)
                    mainHandler.post { callbacks.onTabUpdated(tab) }
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: android.webkit.WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    val u = request.url
                    if (u?.scheme == "https") {
                        u.host?.lowercase()?.let { failedHttpsHosts.add(it) }
                    }
                }
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                mainHandler.post { callbacks.onProgressChanged(tab, newProgress) }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    tab.title = title
                    if (!tab.isPrivate) store.saveTabs()
                    mainHandler.post { callbacks.onTabUpdated(tab) }
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                // Brave-style popup blocker: reject unsolicited window.open / popunder tabs!
                val site = store.getShieldsFor(tab.url)
                if (store.settings.globalShieldsEnabled && site.shieldsEnabled && site.blockPopups) {
                    val hitTest = view?.hitTestResult
                    val targetUrl = hitTest?.extra ?: ""
                    if (!isUserGesture || targetUrl.isBlank() || adBlock.isSuspiciousPopupOrRedirect(targetUrl, tab.url)) {
                        recordBlock(tab, BlockReason.POPUP_REDIRECT)
                        mainHandler.post { callbacks.onPopupBlocked(tab, targetUrl) }
                        return false
                    }
                    // Legit user tap opening new tab
                    val newTab = createTab(targetUrl, isPrivate = tab.isPrivate, switchTo = true)
                    mainHandler.post { callbacks.onTabUpdated(newTab) }
                    return false
                }
                return super.onCreateWindow(view, isDialog, isUserGesture, resultMsg)
            }
        }

        // Scroll tracking listener (saves reading spot locally with debounce)
        var lastSaveAt = 0L
        wv.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            if (!store.settings.autoRememberScroll || tab.isHome || tab.isPrivate) return@setOnScrollChangeListener
            val now = System.currentTimeMillis()
            if (now - lastSaveAt > 1800L && scrollY > 100) {
                lastSaveAt = now
                tab.scrollY = scrollY
                store.setScrollPosition(tab.url, scrollY)
            }
        }

        return wv
    }

    private fun applyShieldPreferencesToWebView(wv: WebView, tab: BrowserTab) {
        val site = store.getShieldsFor(tab.url)
        wv.settings.javaScriptEnabled = store.settings.javascriptEnabled
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(!tab.isPrivate)
        cm.setAcceptThirdPartyCookies(wv, !tab.isPrivate && !(store.settings.globalShieldsEnabled && site.shieldsEnabled && site.blockThirdPartyCookies))
        wv.settings.userAgentString = if (tab.isDesktopMode) DESKTOP_UA else null
    }

    private fun recordBlock(tab: BrowserTab, reason: BlockReason) {
        when (reason) {
            BlockReason.TRACKER_DOMAIN -> {
                tab.trackersBlockedOnTab++
                store.settings.totalTrackersBlocked++
            }
            BlockReason.POPUP_REDIRECT -> {
                tab.popupsBlockedOnTab++
                store.settings.totalPopupsBlocked++
            }
            else -> {
                tab.adsBlockedOnTab++
                store.settings.totalAdsBlocked++
            }
        }
        mainHandler.post { callbacks.onShieldCountChanged(tab) }
    }

    fun detectMangaOnPage(wv: WebView, tab: BrowserTab) {
        wv.evaluateJavascript(WebScripts.DETECT_MANGA_CHAPTER) { raw ->
            try {
                val json = unquoteJsJson(raw) ?: return@evaluateJavascript
                val o = JSONObject(json)
                val det = MangaPageDetection(
                    imageCount = o.optInt("imageCount", 0),
                    hasPrevNext = o.optBoolean("hasPrevNext", false),
                    chapterTitle = o.optString("chapterTitle", ""),
                    isLikelyManga = o.optBoolean("isLikelyManga", false)
                )
                if (det.isLikelyManga) {
                    tab.isMangaTab = true
                    tab.lastChapterLabel = det.chapterTitle
                    if (!tab.isPrivate) store.saveTabs()
                }
                mainHandler.post { callbacks.onMangaDetected(tab, det) }
            } catch (_: Exception) {}
        }
    }

    fun detectPrevNextLinks(wv: WebView, tab: BrowserTab) {
        wv.evaluateJavascript(WebScripts.DETECT_PREV_NEXT_LINKS) { raw ->
            try {
                val json = unquoteJsJson(raw) ?: return@evaluateJavascript
                val o = JSONObject(json)
                val prev = o.optString("prevUrl", "")
                val next = o.optString("nextUrl", "")
                mainHandler.post { callbacks.onPrevNextDetected(tab, prev, next) }
            } catch (_: Exception) {}
        }
    }

    inner class KuroBridge(private val tab: BrowserTab) {
        @JavascriptInterface
        fun onPopupBlocked(url: String) {
            recordBlock(tab, BlockReason.POPUP_REDIRECT)
            mainHandler.post { callbacks.onPopupBlocked(tab, url) }
        }

        @JavascriptInterface
        fun onElementZapped(selector: String) {
            if (selector.isNotBlank()) {
                val site = store.getShieldsFor(tab.url)
                if (!site.customHideSelectors.contains(selector)) {
                    site.customHideSelectors.add(selector)
                    store.saveSiteShield(site)
                }
                mainHandler.post { callbacks.onElementZapped(tab, selector) }
            }
        }
    }

    fun undoLastZap(tab: BrowserTab): String? {
        val site = store.getShieldsFor(tab.url)
        if (site.customHideSelectors.isEmpty()) return null
        val removed = site.customHideSelectors.removeAt(site.customHideSelectors.lastIndex)
        store.saveSiteShield(site)
        val wv = webViews[tab.id]
        if (wv != null) {
            wv.evaluateJavascript(WebScripts.unhideSelectorJs(removed), null)
            if (store.settings.globalShieldsEnabled && site.shieldsEnabled && site.cosmeticFiltering) {
                wv.evaluateJavascript(
                    WebScripts.cosmeticFilterJs(site.customHideSelectors, site.antiAdblockDefuse, adBlock.cosmeticRules),
                    null
                )
            }
        }
        return removed
    }

    fun removeZappedSelector(tab: BrowserTab, selector: String): Boolean {
        val site = store.getShieldsFor(tab.url)
        val removed = site.customHideSelectors.remove(selector)
        if (removed) {
            store.saveSiteShield(site)
            val wv = webViews[tab.id]
            if (wv != null) {
                wv.evaluateJavascript(WebScripts.unhideSelectorJs(selector), null)
                if (store.settings.globalShieldsEnabled && site.shieldsEnabled && site.cosmeticFiltering) {
                    wv.evaluateJavascript(
                        WebScripts.cosmeticFilterJs(site.customHideSelectors, site.antiAdblockDefuse, adBlock.cosmeticRules),
                        null
                    )
                }
            }
        }
        return removed
    }

    fun clearAllZaps(tab: BrowserTab): Int {
        val site = store.getShieldsFor(tab.url)
        val count = site.customHideSelectors.size
        if (count > 0) {
            site.customHideSelectors.clear()
            store.saveSiteShield(site)
            val wv = webViews[tab.id]
            if (wv != null) {
                wv.evaluateJavascript(WebScripts.UNHIDE_ALL_ZAPPED, null)
                if (store.settings.globalShieldsEnabled && site.shieldsEnabled && site.cosmeticFiltering) {
                    wv.evaluateJavascript(
                        WebScripts.cosmeticFilterJs(site.customHideSelectors, site.antiAdblockDefuse, adBlock.cosmeticRules),
                        null
                    )
                }
            }
        }
        return count
    }

    companion object {
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

        fun unquoteJsJson(raw: String?): String? {
            if (raw.isNullOrBlank() || raw == "null") return null
            return try {
                if (raw.startsWith("\"") && raw.endsWith("\"")) {
                    JSONObject("{\"v\":$raw}").getString("v")
                } else {
                    raw
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
