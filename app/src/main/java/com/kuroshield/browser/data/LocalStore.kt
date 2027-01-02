package com.kuroshield.browser.data

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Fully local device persistence (zero cloud/laptop sync).
 * Uses atomic JSON file writes for tabs, manga library, reading progress,
 * scroll positions, history, bookmarks, per-site shield rules, and offline chapters.
 */
class LocalStore(private val context: Context) {

    private val lock = Any()
    private val dir: File = File(context.filesDir, "kuro_data").apply { mkdirs() }

    private val settingsFile = File(dir, "settings.json")
    private val tabsFile = File(dir, "tabs.json")
    private val closedTabsFile = File(dir, "closed_tabs.json")
    private val libraryFile = File(dir, "library.json")
    private val historyFile = File(dir, "history.json")
    private val bookmarksFile = File(dir, "bookmarks.json")
    private val siteShieldsFile = File(dir, "site_shields.json")
    private val scrollPositionsFile = File(dir, "scroll_positions.json")
    private val customDomainsFile = File(dir, "custom_blocked_domains.json")
    private val customAllowDomainsFile = File(dir, "custom_allowed_domains.json")
    private val offlineFile = File(dir, "offline_chapters.json")
    private val localComicsFile = File(dir, "local_comics.json")
    private val localLibraryRootsFile = File(dir, "local_library_roots.json")
    private val remoteLocalSeriesFile = File(dir, "local_library_remote.json")

    var settings: GlobalSettings = loadSettings()
        private set
    val tabs: MutableList<BrowserTab> = loadTabs()
    val closedTabs: MutableList<BrowserTab> = loadClosedTabs()
    val library: MutableList<MangaItem> = loadLibrary()
    val history: MutableList<HistoryEntry> = loadHistory()
    val bookmarks: MutableList<Bookmark> = loadBookmarks()
    val siteShields: MutableMap<String, SiteShieldSettings> = loadSiteShields()
    val scrollPositions: MutableMap<String, Int> = loadScrollPositions()
    val customBlockedDomains: MutableSet<String> = loadStringSet(customDomainsFile)
    val customAllowedDomains: MutableSet<String> = loadStringSet(customAllowDomainsFile)
    val offlineChapters: MutableList<OfflineChapter> = loadOfflineChapters()
    val localComics: MutableList<LocalComic> = loadLocalComics()
    val localLibraryRoots: MutableList<LocalLibraryRoot> = loadLocalLibraryRoots()
    val remoteLocalSeries: MutableList<RemoteLocalSeries> = loadRemoteLocalSeries()

    var activeTabId: String?
        get() = context.getSharedPreferences("kuro_prefs", Context.MODE_PRIVATE)
            .getString("active_tab_id", null)
        set(value) {
            context.getSharedPreferences("kuro_prefs", Context.MODE_PRIVATE)
                .edit().putString("active_tab_id", value).apply()
        }

    private fun writeAtomic(file: File, content: String) {
        synchronized(lock) {
            try {
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(content, Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(content, Charsets.UTF_8)
                    tmp.delete()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun readTextOrNull(file: File): String? {
        synchronized(lock) {
            return try {
                if (file.exists()) file.readText(Charsets.UTF_8) else null
            } catch (_: Exception) {
                null
            }
        }
    }

    fun domainOf(url: String?): String {
        if (url.isNullOrBlank() || url.startsWith("about:")) return ""
        return try {
            val host = Uri.parse(url).host?.lowercase()?.trim() ?: return ""
            if (host.startsWith("www.")) host.substring(4) else host
        } catch (_: Exception) {
            ""
        }
    }

    // ---- Settings ----
    fun saveSettings() {
        val s = settings
        val o = JSONObject().apply {
            put("searchEngine", s.searchEngine.name)
            put("globalShieldsEnabled", s.globalShieldsEnabled)
            put("defaultShieldLevel", s.defaultShieldLevel.name)
            put("blockThirdPartyCookies", s.blockThirdPartyCookies)
            put("blockPopups", s.blockPopups)
            put("upgradeHttps", s.upgradeHttps)
            put("cosmeticFiltering", s.cosmeticFiltering)
            put("antiAdblockDefuse", s.antiAdblockDefuse)
            put("doNotTrack", s.doNotTrack)
            put("javascriptEnabled", s.javascriptEnabled)
            put("autoDetectManga", s.autoDetectManga)
            put("autoRememberScroll", s.autoRememberScroll)
            put("defaultReaderMode", s.defaultReaderMode.name)
            put("readerBgTheme", s.readerBgTheme.name)
            put("readerFitMode", s.readerFitMode.name)
            put("volumeKeysNavigation", s.volumeKeysNavigation)
            put("keepScreenOn", s.keepScreenOn)
            put("tapZonesEnabled", s.tapZonesEnabled)
            put("autoScrollSpeed", s.autoScrollSpeed)
            put("autoScrollSpeedFloat", s.autoScrollSpeedFloat.toDouble())
            put("dimmerAlpha", s.dimmerAlpha.toDouble())
            put("warmthAlpha", s.warmthAlpha.toDouble())
            put("fullscreenEnabled", s.fullscreenEnabled)
            put("autoHideBarsOnScroll", s.autoHideBarsOnScroll)
            put("tripleFingerAutoScroll", s.tripleFingerAutoScroll)
            put("browserVolumeKeysScroll", s.browserVolumeKeysScroll)
            put("browserTapZoneScroll", s.browserTapZoneScroll)
            put("webtoonSeamlessFit", s.webtoonSeamlessFit)
            put("eagerPreloadImages", s.eagerPreloadImages)
            put("browserInvertColors", s.browserInvertColors)
            put("showChapterProgressBar", s.showChapterProgressBar)
            put("hideButtonsCompletelyInFullscreen", s.hideButtonsCompletelyInFullscreen)
            put("openWebtoonInApp", s.openWebtoonInApp)
            put("manhwaCatalogVersion", s.manhwaCatalogVersion)
            put("scrollSpeedCalibratedV2", s.scrollSpeedCalibratedV2)
            put("totalAdsBlocked", s.totalAdsBlocked)
            put("totalTrackersBlocked", s.totalTrackersBlocked)
            put("totalPopupsBlocked", s.totalPopupsBlocked)
            put("totalHttpsUpgrades", s.totalHttpsUpgrades)
            put("lastFilterUpdate", s.lastFilterUpdate)
            put("customFilterCount", s.customFilterCount)
            put("restoreTabsOnStart", s.restoreTabsOnStart)
        }
        writeAtomic(settingsFile, o.toString())
    }

    private fun loadSettings(): GlobalSettings {
        val raw = readTextOrNull(settingsFile) ?: return GlobalSettings(
            manhwaCatalogVersion = CURRENT_CATALOG_VERSION,
            scrollSpeedCalibratedV2 = true
        )
        return try {
            val o = JSONObject(raw)
            GlobalSettings(
                searchEngine = enumOrDefault(o.optString("searchEngine"), SearchEngine.BRAVE),
                globalShieldsEnabled = o.optBoolean("globalShieldsEnabled", true),
                defaultShieldLevel = enumOrDefault(o.optString("defaultShieldLevel"), ShieldLevel.AGGRESSIVE),
                blockThirdPartyCookies = o.optBoolean("blockThirdPartyCookies", true),
                blockPopups = o.optBoolean("blockPopups", true),
                upgradeHttps = o.optBoolean("upgradeHttps", true),
                cosmeticFiltering = o.optBoolean("cosmeticFiltering", true),
                antiAdblockDefuse = o.optBoolean("antiAdblockDefuse", true),
                doNotTrack = o.optBoolean("doNotTrack", true),
                javascriptEnabled = o.optBoolean("javascriptEnabled", true),
                autoDetectManga = o.optBoolean("autoDetectManga", true),
                autoRememberScroll = o.optBoolean("autoRememberScroll", true),
                defaultReaderMode = enumOrDefault(o.optString("defaultReaderMode"), ReaderMode.WEBTOON),
                readerBgTheme = enumOrDefault(o.optString("readerBgTheme"), ReaderBgTheme.OLED_BLACK),
                readerFitMode = enumOrDefault(o.optString("readerFitMode"), ImageFitMode.FIT_WIDTH),
                volumeKeysNavigation = o.optBoolean("volumeKeysNavigation", true),
                keepScreenOn = o.optBoolean("keepScreenOn", true),
                tapZonesEnabled = o.optBoolean("tapZonesEnabled", true),
                autoScrollSpeed = o.optInt("autoScrollSpeed", 4),
                autoScrollSpeedFloat = o.optDouble("autoScrollSpeedFloat", 1.5).toFloat(),
                dimmerAlpha = o.optDouble("dimmerAlpha", 0.0).toFloat(),
                warmthAlpha = o.optDouble("warmthAlpha", 0.0).toFloat(),
                fullscreenEnabled = o.optBoolean("fullscreenEnabled", true),
                autoHideBarsOnScroll = o.optBoolean("autoHideBarsOnScroll", true),
                tripleFingerAutoScroll = o.optBoolean("tripleFingerAutoScroll", true),
                browserVolumeKeysScroll = o.optBoolean("browserVolumeKeysScroll", true),
                browserTapZoneScroll = o.optBoolean("browserTapZoneScroll", false),
                webtoonSeamlessFit = o.optBoolean("webtoonSeamlessFit", true),
                eagerPreloadImages = o.optBoolean("eagerPreloadImages", true),
                browserInvertColors = o.optBoolean("browserInvertColors", false),
                showChapterProgressBar = o.optBoolean("showChapterProgressBar", false),
                hideButtonsCompletelyInFullscreen = o.optBoolean("hideButtonsCompletelyInFullscreen", true),
                openWebtoonInApp = o.optBoolean("openWebtoonInApp", true),
                manhwaCatalogVersion = o.optInt("manhwaCatalogVersion", 0),
                scrollSpeedCalibratedV2 = o.optBoolean("scrollSpeedCalibratedV2", false),
                totalAdsBlocked = o.optLong("totalAdsBlocked", 0L),
                totalTrackersBlocked = o.optLong("totalTrackersBlocked", 0L),
                totalPopupsBlocked = o.optLong("totalPopupsBlocked", 0L),
                totalHttpsUpgrades = o.optLong("totalHttpsUpgrades", 0L),
                lastFilterUpdate = o.optLong("lastFilterUpdate", 0L),
                customFilterCount = o.optInt("customFilterCount", 0),
                restoreTabsOnStart = o.optBoolean("restoreTabsOnStart", true)
            )
        } catch (_: Exception) {
            GlobalSettings()
        }
    }

    // ---- Tabs ----
    fun saveTabs() {
        val arr = JSONArray()
        tabs.filter { !it.isPrivate }.forEach { arr.put(tabToJson(it)) }
        writeAtomic(tabsFile, arr.toString())
    }

    fun saveClosedTabs() {
        val arr = JSONArray()
        closedTabs.take(20).forEach { arr.put(tabToJson(it)) }
        writeAtomic(closedTabsFile, arr.toString())
    }

    private fun tabToJson(t: BrowserTab) = JSONObject().apply {
        put("id", t.id)
        put("url", t.url)
        put("title", t.title)
        put("isPrivate", t.isPrivate)
        put("isMangaTab", t.isMangaTab)
        put("scrollY", t.scrollY)
        put("lastUpdated", t.lastUpdated)
        put("lastChapterLabel", t.lastChapterLabel)
        put("isDesktopMode", t.isDesktopMode)
    }

    private fun jsonToTab(o: JSONObject) = BrowserTab(
        id = o.optString("id"),
        url = o.optString("url", BrowserTab.HOME_URL),
        title = o.optString("title", "New Tab"),
        isPrivate = o.optBoolean("isPrivate", false),
        isMangaTab = o.optBoolean("isMangaTab", false),
        scrollY = o.optInt("scrollY", 0),
        lastUpdated = o.optLong("lastUpdated", System.currentTimeMillis()),
        lastChapterLabel = o.optString("lastChapterLabel", ""),
        isDesktopMode = o.optBoolean("isDesktopMode", false)
    )

    private fun loadTabs(): MutableList<BrowserTab> {
        val list = mutableListOf<BrowserTab>()
        val raw = readTextOrNull(tabsFile) ?: return list
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) list.add(jsonToTab(arr.getJSONObject(i)))
        } catch (_: Exception) {}
        return list
    }

    private fun loadClosedTabs(): MutableList<BrowserTab> {
        val list = mutableListOf<BrowserTab>()
        val raw = readTextOrNull(closedTabsFile) ?: return list
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) list.add(jsonToTab(arr.getJSONObject(i)))
        } catch (_: Exception) {}
        return list
    }

    // ---- Scroll Positions (remembers exact reading spot per URL locally) ----
    fun setScrollPosition(url: String, y: Int) {
        if (url.isBlank() || url.startsWith("about:")) return
        synchronized(scrollPositions) {
            if (y <= 50) {
                scrollPositions.remove(url)
            } else {
                scrollPositions[url] = y
            }
            if (scrollPositions.size > 400) {
                val keys = scrollPositions.keys.take(100)
                keys.forEach { scrollPositions.remove(it) }
            }
        }
        saveScrollPositions()
    }

    fun getScrollPosition(url: String): Int {
        synchronized(scrollPositions) {
            return scrollPositions[url] ?: 0
        }
    }

    private fun saveScrollPositions() {
        val o = JSONObject()
        synchronized(scrollPositions) {
            scrollPositions.forEach { (k, v) -> o.put(k, v) }
        }
        writeAtomic(scrollPositionsFile, o.toString())
    }

    private fun loadScrollPositions(): MutableMap<String, Int> {
        val map = mutableMapOf<String, Int>()
        val raw = readTextOrNull(scrollPositionsFile) ?: return map
        try {
            val o = JSONObject(raw)
            o.keys().forEach { k -> map[k] = o.optInt(k, 0) }
        } catch (_: Exception) {}
        return map
    }

    // ---- Site Shields ----
    fun getShieldsFor(url: String?): SiteShieldSettings {
        val domain = domainOf(url)
        if (domain.isBlank()) {
            return SiteShieldSettings(
                domain = "",
                shieldsEnabled = settings.globalShieldsEnabled,
                blockLevel = settings.defaultShieldLevel,
                blockThirdPartyCookies = settings.blockThirdPartyCookies,
                blockPopups = settings.blockPopups,
                upgradeHttps = settings.upgradeHttps,
                cosmeticFiltering = settings.cosmeticFiltering,
                antiAdblockDefuse = settings.antiAdblockDefuse
            )
        }
        return siteShields[domain] ?: SiteShieldSettings(
            domain = domain,
            shieldsEnabled = settings.globalShieldsEnabled,
            blockLevel = settings.defaultShieldLevel,
            blockThirdPartyCookies = settings.blockThirdPartyCookies,
            blockPopups = settings.blockPopups,
            upgradeHttps = settings.upgradeHttps,
            cosmeticFiltering = settings.cosmeticFiltering,
            antiAdblockDefuse = settings.antiAdblockDefuse
        )
    }

    fun saveSiteShield(site: SiteShieldSettings) {
        if (site.domain.isBlank()) return
        siteShields[site.domain] = site
        saveSiteShields()
    }

    fun saveSiteShields() {
        val arr = JSONArray()
        siteShields.values.forEach { s ->
            val o = JSONObject().apply {
                put("domain", s.domain)
                put("shieldsEnabled", s.shieldsEnabled)
                put("blockLevel", s.blockLevel.name)
                put("blockScripts", s.blockScripts)
                put("blockThirdPartyCookies", s.blockThirdPartyCookies)
                put("blockPopups", s.blockPopups)
                put("upgradeHttps", s.upgradeHttps)
                put("cosmeticFiltering", s.cosmeticFiltering)
                put("antiAdblockDefuse", s.antiAdblockDefuse)
                val sel = JSONArray()
                s.customHideSelectors.forEach { sel.put(it) }
                put("customHideSelectors", sel)
            }
            arr.put(o)
        }
        writeAtomic(siteShieldsFile, arr.toString())
    }

    private fun loadSiteShields(): MutableMap<String, SiteShieldSettings> {
        val map = mutableMapOf<String, SiteShieldSettings>()
        val raw = readTextOrNull(siteShieldsFile) ?: return map
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val domain = o.optString("domain")
                if (domain.isBlank()) continue
                val selList = mutableListOf<String>()
                val selArr = o.optJSONArray("customHideSelectors")
                if (selArr != null) {
                    for (j in 0 until selArr.length()) selList.add(selArr.getString(j))
                }
                map[domain] = SiteShieldSettings(
                    domain = domain,
                    shieldsEnabled = o.optBoolean("shieldsEnabled", true),
                    blockLevel = enumOrDefault(o.optString("blockLevel"), ShieldLevel.AGGRESSIVE),
                    blockScripts = o.optBoolean("blockScripts", false),
                    blockThirdPartyCookies = o.optBoolean("blockThirdPartyCookies", true),
                    blockPopups = o.optBoolean("blockPopups", true),
                    upgradeHttps = o.optBoolean("upgradeHttps", true),
                    cosmeticFiltering = o.optBoolean("cosmeticFiltering", true),
                    antiAdblockDefuse = o.optBoolean("antiAdblockDefuse", true),
                    customHideSelectors = selList
                )
            }
        } catch (_: Exception) {}
        return map
    }

    // ---- Custom Filter Domains ----
    fun saveCustomDomains() {
        writeAtomic(customDomainsFile, JSONArray(customBlockedDomains.toList()).toString())
        writeAtomic(customAllowDomainsFile, JSONArray(customAllowedDomains.toList()).toString())
    }

    private fun loadStringSet(file: File): MutableSet<String> {
        val set = mutableSetOf<String>()
        val raw = readTextOrNull(file) ?: return set
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) set.add(arr.getString(i).lowercase())
        } catch (_: Exception) {}
        return set
    }

    // ---- Manga Library ----
    fun upsertMangaProgress(
        url: String,
        title: String,
        chapterTitle: String,
        coverUrl: String = "",
        pageIndex: Int = 0,
        totalPages: Int = 0,
        scrollY: Int = 0
    ): MangaItem {
        val domain = domainOf(url)
        val existing = library.firstOrNull {
            it.lastReadUrl == url ||
                it.sourceUrl == url ||
                (domain.isNotBlank() && domainOf(it.sourceUrl) == domain &&
                    it.title.isNotBlank() && title.isNotBlank() &&
                    (title.contains(it.title, ignoreCase = true) || it.title.contains(title, ignoreCase = true)))
        }
        val item = if (existing != null) {
            if (existing.lastReadUrl != url) existing.chaptersRead += 1
            existing.lastReadUrl = url
            if (chapterTitle.isNotBlank()) existing.lastChapterTitle = chapterTitle
            if (coverUrl.isNotBlank() && existing.coverUrl.isBlank()) existing.coverUrl = coverUrl
            existing.lastPageIndex = pageIndex
            if (totalPages > 0) existing.totalPages = totalPages
            existing.scrollY = scrollY
            existing.lastReadTime = System.currentTimeMillis()
            existing
        } else {
            MangaItem(
                title = title.ifBlank { domain.ifBlank { "Untitled Manga" } },
                sourceUrl = url,
                lastReadUrl = url,
                lastChapterTitle = chapterTitle,
                coverUrl = coverUrl,
                lastPageIndex = pageIndex,
                totalPages = totalPages,
                scrollY = scrollY,
                status = ReadingStatus.READING
            ).also { library.add(0, it) }
        }
        saveLibrary()
        return item
    }

    fun saveLibrary() {
        val arr = JSONArray()
        library.forEach { m ->
            arr.put(JSONObject().apply {
                put("id", m.id)
                put("title", m.title)
                put("sourceUrl", m.sourceUrl)
                put("lastReadUrl", m.lastReadUrl)
                put("lastChapterTitle", m.lastChapterTitle)
                put("lastPageIndex", m.lastPageIndex)
                put("totalPages", m.totalPages)
                put("scrollY", m.scrollY)
                put("coverUrl", m.coverUrl)
                put("status", m.status.name)
                put("isFavorite", m.isFavorite)
                put("chaptersRead", m.chaptersRead)
                put("notes", m.notes)
                put("lastReadTime", m.lastReadTime)
                put("addedTime", m.addedTime)
            })
        }
        writeAtomic(libraryFile, arr.toString())
    }

    private fun loadLibrary(): MutableList<MangaItem> {
        val list = mutableListOf<MangaItem>()
        val raw = readTextOrNull(libraryFile) ?: return list
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    MangaItem(
                        id = o.optString("id"),
                        title = o.optString("title"),
                        sourceUrl = o.optString("sourceUrl"),
                        lastReadUrl = o.optString("lastReadUrl"),
                        lastChapterTitle = o.optString("lastChapterTitle"),
                        lastPageIndex = o.optInt("lastPageIndex", 0),
                        totalPages = o.optInt("totalPages", 0),
                        scrollY = o.optInt("scrollY", 0),
                        coverUrl = o.optString("coverUrl"),
                        status = enumOrDefault(o.optString("status"), ReadingStatus.READING),
                        isFavorite = o.optBoolean("isFavorite", false),
                        chaptersRead = o.optInt("chaptersRead", 1),
                        notes = o.optString("notes"),
                        lastReadTime = o.optLong("lastReadTime", System.currentTimeMillis()),
                        addedTime = o.optLong("addedTime", System.currentTimeMillis())
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    // ---- History ----
    fun addHistory(url: String, title: String, isManga: Boolean = false) {
        if (url.isBlank() || url.startsWith("about:") || url.startsWith("javascript:")) return
        history.removeAll { it.url == url && (System.currentTimeMillis() - it.timestamp) < 60_000L }
        history.add(0, HistoryEntry(url = url, title = title.ifBlank { url }, isManga = isManga))
        while (history.size > 500) history.removeAt(history.size - 1)
        saveHistory()
    }

    fun saveHistory() {
        val arr = JSONArray()
        history.take(500).forEach { h ->
            arr.put(JSONObject().apply {
                put("id", h.id)
                put("url", h.url)
                put("title", h.title)
                put("timestamp", h.timestamp)
                put("isManga", h.isManga)
            })
        }
        writeAtomic(historyFile, arr.toString())
    }

    private fun loadHistory(): MutableList<HistoryEntry> {
        val list = mutableListOf<HistoryEntry>()
        val raw = readTextOrNull(historyFile) ?: return list
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    HistoryEntry(
                        id = o.optString("id"),
                        url = o.optString("url"),
                        title = o.optString("title"),
                        timestamp = o.optLong("timestamp"),
                        isManga = o.optBoolean("isManga", false)
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    // ---- Bookmarks / Speed Dial ----
    fun isBookmarked(url: String): Boolean = bookmarks.any { it.url == url }

    fun toggleBookmark(title: String, url: String): Boolean {
        val existing = bookmarks.firstOrNull { it.url == url }
        return if (existing != null) {
            bookmarks.remove(existing)
            saveBookmarks()
            false
        } else {
            bookmarks.add(
                0,
                Bookmark(
                    title = title.ifBlank { domainOf(url) },
                    url = url,
                    isSpeedDial = true,
                    accentColor = ACCENT_COLORS[bookmarks.size % ACCENT_COLORS.size]
                )
            )
            saveBookmarks()
            true
        }
    }

    fun saveBookmarks() {
        val arr = JSONArray()
        bookmarks.forEach { b ->
            arr.put(JSONObject().apply {
                put("id", b.id)
                put("title", b.title)
                put("url", b.url)
                put("isSpeedDial", b.isSpeedDial)
                put("accentColor", b.accentColor)
                put("createdAt", b.createdAt)
            })
        }
        writeAtomic(bookmarksFile, arr.toString())
    }

    private fun loadBookmarks(): MutableList<Bookmark> {
        val raw = readTextOrNull(bookmarksFile)
        if (raw == null) {
            return defaultSpeedDials().also {
                val arr = JSONArray()
                it.forEach { b ->
                    arr.put(JSONObject().apply {
                        put("id", b.id)
                        put("title", b.title)
                        put("url", b.url)
                        put("isSpeedDial", b.isSpeedDial)
                        put("accentColor", b.accentColor)
                        put("createdAt", b.createdAt)
                    })
                }
                writeAtomic(bookmarksFile, arr.toString())
            }
        }
        val list = mutableListOf<Bookmark>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    Bookmark(
                        id = o.optString("id"),
                        title = o.optString("title"),
                        url = o.optString("url"),
                        isSpeedDial = o.optBoolean("isSpeedDial", true),
                        accentColor = o.optInt("accentColor", 0xFFFF5A1F.toInt()),
                        createdAt = o.optLong("createdAt", System.currentTimeMillis())
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    private fun defaultSpeedDials(): MutableList<Bookmark> = mutableListOf(
        Bookmark(title = "WEBTOON", url = "https://www.webtoons.com/en/", accentColor = 0xFF00D564.toInt()),
        Bookmark(title = "Toonsutra", url = "https://www.toonsutra.com/manhwa", accentColor = 0xFFFF6B00.toInt()),
        Bookmark(title = "Tapas", url = "https://tapas.io/", accentColor = 0xFFFACC15.toInt()),
        Bookmark(title = "MangaDex", url = "https://mangadex.org/", accentColor = 0xFFFF6740.toInt()),
        Bookmark(title = "Comix", url = "https://comix.to/", accentColor = 0xFF14B8A6.toInt()),
        Bookmark(title = "ComicK", url = "https://comick.io/", accentColor = 0xFF3B82F6.toInt()),
        Bookmark(title = "MANGA Plus", url = "https://mangaplus.shueisha.co.jp/", accentColor = 0xFFDC0914.toInt()),
        Bookmark(title = "Manta", url = "https://www.manta.net/", accentColor = 0xFF8B5CF6.toInt()),
        Bookmark(title = "EverythingMoe", url = "https://everythingmoe.com/section/manga", accentColor = 0xFFEC4899.toInt()),
        Bookmark(title = "MyAnimeList", url = "https://myanimelist.net/manga.php", accentColor = 0xFF2E51A2.toInt()),
        Bookmark(title = "AniList", url = "https://anilist.co/search/manga", accentColor = 0xFF02A9FF.toInt()),
        Bookmark(title = "Brave Search", url = "https://search.brave.com", accentColor = 0xFFFB542B.toInt())
    )

    init {
        migrateIfNeeded()
    }

    private fun migrateIfNeeded() {
        var settingsChanged = false
        // Recalibrate v1.1 speed (8.0x old ~= 2.5x new) so upgraded users don't rocket down chapters
        if (!settings.scrollSpeedCalibratedV2) {
            settings.autoScrollSpeedFloat = when {
                settings.autoScrollSpeedFloat >= 6f -> 2.4f
                settings.autoScrollSpeedFloat >= 3f -> 1.8f
                else -> 1.5f
            }
            settings.hideButtonsCompletelyInFullscreen = true
            settings.showChapterProgressBar = false
            settings.scrollSpeedCalibratedV2 = true
            settingsChanged = true
        }
        // Add new verified live free manhwa sites without overwriting user's saved bookmarks
        if (settings.manhwaCatalogVersion < CURRENT_CATALOG_VERSION) {
            val defaults = defaultSpeedDials()
            val existingHosts = bookmarks.map { domainOf(it.url) }.toSet()
            var added = false
            defaults.reversed().forEach { candidate ->
                val host = domainOf(candidate.url)
                if (host.isNotBlank() && !existingHosts.contains(host)) {
                    bookmarks.add(0, candidate)
                    added = true
                }
            }
            // Also drop known dead bato.to default if untouched? Keep safe: only add new verified sites
            if (added) saveBookmarks()
            settings.manhwaCatalogVersion = CURRENT_CATALOG_VERSION
            settingsChanged = true
        }
        if (settingsChanged) saveSettings()
    }

    // ---- Offline Chapters ----
    fun saveOfflineChapters() {
        val arr = JSONArray()
        offlineChapters.forEach { c ->
            val paths = JSONArray()
            c.imagePaths.forEach { paths.put(it) }
            arr.put(JSONObject().apply {
                put("id", c.id)
                put("mangaTitle", c.mangaTitle)
                put("chapterTitle", c.chapterTitle)
                put("sourceUrl", c.sourceUrl)
                put("prevChapterUrl", c.prevChapterUrl)
                put("nextChapterUrl", c.nextChapterUrl)
                put("coverUrl", c.coverUrl)
                put("folderPath", c.folderPath)
                put("imagePaths", paths)
                put("totalCount", c.totalCount)
                put("downloadedBytes", c.downloadedBytes)
                put("isComplete", c.isComplete)
                put("savedAt", c.savedAt)
            })
        }
        writeAtomic(offlineFile, arr.toString())
    }

    private fun loadOfflineChapters(): MutableList<OfflineChapter> {
        val list = mutableListOf<OfflineChapter>()
        val raw = readTextOrNull(offlineFile) ?: return list
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val paths = mutableListOf<String>()
                val pArr = o.optJSONArray("imagePaths")
                if (pArr != null) {
                    for (j in 0 until pArr.length()) paths.add(pArr.getString(j))
                }
                list.add(
                    OfflineChapter(
                        id = o.optString("id"),
                        mangaTitle = o.optString("mangaTitle"),
                        chapterTitle = o.optString("chapterTitle"),
                        sourceUrl = o.optString("sourceUrl"),
                        prevChapterUrl = o.optString("prevChapterUrl"),
                        nextChapterUrl = o.optString("nextChapterUrl"),
                        coverUrl = o.optString("coverUrl"),
                        folderPath = o.optString("folderPath"),
                        imagePaths = paths,
                        totalCount = o.optInt("totalCount", paths.size),
                        downloadedBytes = o.optLong("downloadedBytes", 0L),
                        isComplete = o.optBoolean("isComplete", false),
                        savedAt = o.optLong("savedAt", System.currentTimeMillis())
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    fun deleteOfflineChapter(chapter: OfflineChapter) {
        offlineChapters.removeAll { it.id == chapter.id }
        try {
            File(chapter.folderPath).deleteRecursively()
        } catch (_: Exception) {}
        saveOfflineChapters()
    }

    // ---- Local Comics (Kuro Reader shelf) ----
    fun saveLocalComics() {
        val arr = JSONArray()
        localComics.forEach { c ->
            val uris = JSONArray()
            c.imageUris.forEach { uris.put(it) }
            arr.put(JSONObject().apply {
                put("id", c.id)
                put("title", c.title)
                put("uriString", c.uriString)
                put("format", c.format)
                put("pageCount", c.pageCount)
                put("lastPageIndex", c.lastPageIndex)
                put("coverPath", c.coverPath)
                put("sizeBytes", c.sizeBytes)
                put("isFolder", c.isFolder)
                put("imageUris", uris)
                put("seriesTitle", c.seriesTitle)
                put("rootFolderUri", c.rootFolderUri)
                put("lastReadAt", c.lastReadAt)
                put("addedAt", c.addedAt)
            })
        }
        writeAtomic(localComicsFile, arr.toString())
    }

    private fun loadLocalComics(): MutableList<LocalComic> {
        val list = mutableListOf<LocalComic>()
        val raw = readTextOrNull(localComicsFile) ?: return list
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val uris = mutableListOf<String>()
                val uArr = o.optJSONArray("imageUris")
                if (uArr != null) {
                    for (j in 0 until uArr.length()) uris.add(uArr.getString(j))
                }
                list.add(
                    LocalComic(
                        id = o.optString("id"),
                        title = o.optString("title", "Local Comic"),
                        uriString = o.optString("uriString"),
                        format = o.optString("format", "CBZ"),
                        pageCount = o.optInt("pageCount", 0),
                        lastPageIndex = o.optInt("lastPageIndex", 0),
                        coverPath = o.optString("coverPath"),
                        sizeBytes = o.optLong("sizeBytes", 0L),
                        isFolder = o.optBoolean("isFolder", false),
                        imageUris = uris,
                        seriesTitle = o.optString("seriesTitle"),
                        rootFolderUri = o.optString("rootFolderUri"),
                        lastReadAt = o.optLong("lastReadAt", System.currentTimeMillis()),
                        addedAt = o.optLong("addedAt", System.currentTimeMillis())
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    fun saveLocalLibraryRoots() {
        val arr = JSONArray()
        localLibraryRoots.forEach { r ->
            arr.put(JSONObject().apply {
                put("uriString", r.uriString)
                put("name", r.name)
                put("addedAt", r.addedAt)
            })
        }
        writeAtomic(localLibraryRootsFile, arr.toString())
    }

    private fun loadLocalLibraryRoots(): MutableList<LocalLibraryRoot> {
        val list = mutableListOf<LocalLibraryRoot>()
        val raw = readTextOrNull(localLibraryRootsFile) ?: return list
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val u = o.optString("uriString")
                if (u.isNotBlank()) {
                    list.add(
                        LocalLibraryRoot(
                            uriString = u,
                            name = o.optString("name", "Library Folder"),
                            addedAt = o.optLong("addedAt", System.currentTimeMillis())
                        )
                    )
                }
            }
        } catch (_: Exception) {}
        return list
    }

    fun saveRemoteLocalSeries() {
        val arr = JSONArray()
        remoteLocalSeries.forEach { rs ->
            val chArr = JSONArray()
            rs.chapters.take(500).forEach { ch ->
                chArr.put(JSONObject().apply {
                    put("normTitle", ch.normTitle)
                    put("title", ch.title)
                    put("kind", ch.kind)
                    put("pageCount", ch.pageCount)
                })
            }
            arr.put(JSONObject().apply {
                put("normKey", rs.normKey)
                put("title", rs.title)
                put("chapterCount", rs.chapterCount)
                put("chapters", chArr)
                put("lastChapterTitle", rs.lastChapterTitle)
                put("lastPageIndex", rs.lastPageIndex)
                put("totalPages", rs.totalPages)
                put("lastReadAt", rs.lastReadAt)
                put("fromDevice", rs.fromDevice)
            })
        }
        writeAtomic(remoteLocalSeriesFile, arr.toString())
    }

    private fun loadRemoteLocalSeries(): MutableList<RemoteLocalSeries> {
        val list = mutableListOf<RemoteLocalSeries>()
        val raw = readTextOrNull(remoteLocalSeriesFile) ?: return list
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val nk = o.optString("normKey")
                val title = o.optString("title")
                if (nk.isBlank() || title.isBlank()) continue
                val chList = mutableListOf<RemoteLocalChapter>()
                o.optJSONArray("chapters")?.let { chArr ->
                    for (j in 0 until chArr.length()) {
                        val co = chArr.optJSONObject(j) ?: continue
                        val ct = co.optString("title")
                        if (ct.isBlank()) continue
                        chList.add(
                            RemoteLocalChapter(
                                normTitle = co.optString("normTitle"),
                                title = ct,
                                kind = co.optString("kind", "archive"),
                                pageCount = co.optInt("pageCount", 0)
                            )
                        )
                    }
                }
                list.add(
                    RemoteLocalSeries(
                        normKey = nk,
                        title = title,
                        chapterCount = o.optInt("chapterCount", chList.size),
                        chapters = chList,
                        lastChapterTitle = o.optString("lastChapterTitle"),
                        lastPageIndex = o.optInt("lastPageIndex", 0),
                        totalPages = o.optInt("totalPages", 0),
                        lastReadAt = o.optLong("lastReadAt", 0L),
                        fromDevice = o.optString("fromDevice", "Other device")
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    fun clearAllHistory() {
        history.clear()
        saveHistory()
    }

    fun clearAllScrollPositions() {
        synchronized(scrollPositions) { scrollPositions.clear() }
        saveScrollPositions()
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, fallback: T): T {
        if (name.isNullOrBlank()) return fallback
        return try {
            enumValueOf<T>(name)
        } catch (_: Exception) {
            fallback
        }
    }

    companion object {
        const val CURRENT_CATALOG_VERSION = 2
        private val ACCENT_COLORS = intArrayOf(
            0xFFFF5A1F.toInt(), 0xFF00C2FF.toInt(), 0xFF22C55E.toInt(),
            0xFF8B5CF6.toInt(), 0xFFEF4444.toInt(), 0xFFF59E0B.toInt()
        )
    }
}
