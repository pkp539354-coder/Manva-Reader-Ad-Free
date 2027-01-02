package com.kuroshield.browser.data

import java.util.UUID

enum class SearchEngine(val label: String, val searchUrl: String) {
    BRAVE("Brave Search", "https://search.brave.com/search?q="),
    DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q="),
    GOOGLE("Google", "https://www.google.com/search?q="),
    BING("Bing", "https://www.bing.com/search?q=")
}

enum class ShieldLevel(val label: String) {
    STANDARD("Standard"),
    AGGRESSIVE("Aggressive")
}

enum class ReadingStatus(val label: String) {
    READING("Reading"),
    PLAN_TO_READ("Plan to Read"),
    COMPLETED("Completed"),
    ON_HOLD("On Hold")
}

enum class ReaderMode(val label: String) {
    WEBTOON("Webtoon (Vertical)"),
    MANGA_RTL("Manga (Right to Left)"),
    COMIC_LTR("Comic (Left to Right)")
}

enum class ReaderBgTheme(val label: String, val colorHex: Int) {
    OLED_BLACK("OLED Black", 0xFF000000.toInt()),
    DARK("Charcoal", 0xFF141418.toInt()),
    SEPIA("Paper Sepia", 0xFFEDE0C8.toInt()),
    WHITE("Pure White", 0xFFFFFFFF.toInt())
}

enum class ImageFitMode(val label: String) {
    FIT_WIDTH("Fit Width"),
    FIT_HEIGHT("Fit Height"),
    CONTAIN("Fit Page")
}

enum class TabGroup(val label: String) {
    ALL("All"),
    MANGA("Manga"),
    PRIVATE("Private")
}

data class BrowserTab(
    val id: String = UUID.randomUUID().toString(),
    var url: String = HOME_URL,
    var title: String = "New Tab",
    var isPrivate: Boolean = false,
    var isMangaTab: Boolean = false,
    var scrollY: Int = 0,
    var lastUpdated: Long = System.currentTimeMillis(),
    var lastChapterLabel: String = "",
    var adsBlockedOnTab: Int = 0,
    var trackersBlockedOnTab: Int = 0,
    var popupsBlockedOnTab: Int = 0,
    var upgradedOnTab: Int = 0,
    var isDesktopMode: Boolean = false
) {
    companion object {
        const val HOME_URL = "about:kuro-home"
    }

    val isHome: Boolean get() = url == HOME_URL || url.isBlank()
    val totalBlocked: Int get() = adsBlockedOnTab + trackersBlockedOnTab + popupsBlockedOnTab
}

data class SiteShieldSettings(
    val domain: String,
    var shieldsEnabled: Boolean = true,
    var blockLevel: ShieldLevel = ShieldLevel.AGGRESSIVE,
    var blockScripts: Boolean = false,
    var blockThirdPartyCookies: Boolean = true,
    var blockPopups: Boolean = true,
    var upgradeHttps: Boolean = true,
    var cosmeticFiltering: Boolean = true,
    var antiAdblockDefuse: Boolean = true,
    val customHideSelectors: MutableList<String> = mutableListOf()
)

data class MangaItem(
    val id: String = UUID.randomUUID().toString(),
    var title: String,
    var sourceUrl: String,
    var lastReadUrl: String,
    var lastChapterTitle: String = "",
    var lastPageIndex: Int = 0,
    var totalPages: Int = 0,
    var scrollY: Int = 0,
    var coverUrl: String = "",
    var status: ReadingStatus = ReadingStatus.READING,
    var isFavorite: Boolean = false,
    var chaptersRead: Int = 1,
    var notes: String = "",
    var lastReadTime: Long = System.currentTimeMillis(),
    var addedTime: Long = System.currentTimeMillis()
)

data class HistoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val url: String,
    val title: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isManga: Boolean = false
)

data class Bookmark(
    val id: String = UUID.randomUUID().toString(),
    var title: String,
    var url: String,
    var isSpeedDial: Boolean = true,
    var accentColor: Int = 0xFFFF5A1F.toInt(),
    val createdAt: Long = System.currentTimeMillis()
)

data class OfflineChapter(
    val id: String = UUID.randomUUID().toString(),
    val mangaTitle: String,
    val chapterTitle: String,
    val sourceUrl: String,
    val prevChapterUrl: String = "",
    val nextChapterUrl: String = "",
    val coverUrl: String = "",
    val folderPath: String,
    val imagePaths: MutableList<String> = mutableListOf(),
    val totalCount: Int = 0,
    var downloadedBytes: Long = 0L,
    var isComplete: Boolean = false,
    val savedAt: Long = System.currentTimeMillis()
)

data class LocalLibraryRoot(
    val uriString: String,
    val name: String,
    val addedAt: Long = System.currentTimeMillis()
)

data class LocalComic(
    val id: String = UUID.randomUUID().toString(),
    var title: String,
    val uriString: String,
    val format: String, // CBZ, ZIP, CBR, CBT, TAR, EPUB, PDF, FOLDER, IMAGES
    var pageCount: Int = 0,
    var lastPageIndex: Int = 0,
    var coverPath: String = "",
    var sizeBytes: Long = 0L,
    val isFolder: Boolean = false,
    val imageUris: MutableList<String> = mutableListOf(),
    var seriesTitle: String = "",
    var rootFolderUri: String = "",
    var lastReadAt: Long = System.currentTimeMillis(),
    val addedAt: Long = System.currentTimeMillis()
)

data class RemoteLocalChapter(
    val normTitle: String,
    val title: String,
    val kind: String = "archive",
    val pageCount: Int = 0
)

data class RemoteLocalSeries(
    val normKey: String,
    val title: String,
    val chapterCount: Int = 0,
    val chapters: List<RemoteLocalChapter> = emptyList(),
    val lastChapterTitle: String = "",
    val lastPageIndex: Int = 0,
    val totalPages: Int = 0,
    val lastReadAt: Long = 0L,
    val fromDevice: String = "Other device"
)

data class GlobalSettings(
    var searchEngine: SearchEngine = SearchEngine.BRAVE,
    var globalShieldsEnabled: Boolean = true,
    var defaultShieldLevel: ShieldLevel = ShieldLevel.AGGRESSIVE,
    var blockThirdPartyCookies: Boolean = true,
    var blockPopups: Boolean = true,
    var upgradeHttps: Boolean = true,
    var cosmeticFiltering: Boolean = true,
    var antiAdblockDefuse: Boolean = true,
    var doNotTrack: Boolean = true,
    var javascriptEnabled: Boolean = true,
    var autoDetectManga: Boolean = true,
    var autoRememberScroll: Boolean = true,
    var defaultReaderMode: ReaderMode = ReaderMode.WEBTOON,
    var readerBgTheme: ReaderBgTheme = ReaderBgTheme.OLED_BLACK,
    var readerFitMode: ImageFitMode = ImageFitMode.FIT_WIDTH,
    var volumeKeysNavigation: Boolean = true,
    var keepScreenOn: Boolean = true,
    var tapZonesEnabled: Boolean = true,
    var autoScrollSpeed: Int = 4, // legacy integer speed for reader (1..15)
    var autoScrollSpeedFloat: Float = 1.5f, // calibrated: 1.0x = ~120 px/s (range 0.4f..10.0f)
    var dimmerAlpha: Float = 0f, // 0..0.75f
    var warmthAlpha: Float = 0f, // 0..0.45f
    var fullscreenEnabled: Boolean = true,
    var autoHideBarsOnScroll: Boolean = true,
    var tripleFingerAutoScroll: Boolean = true,
    var browserVolumeKeysScroll: Boolean = true,
    var browserTapZoneScroll: Boolean = false,
    var webtoonSeamlessFit: Boolean = true,
    var eagerPreloadImages: Boolean = true,
    var browserInvertColors: Boolean = false,
    var showChapterProgressBar: Boolean = false, // hidden in pure fullscreen by default!
    var hideButtonsCompletelyInFullscreen: Boolean = true,
    var openWebtoonInApp: Boolean = true, // Launch WEBTOON library items in official WEBTOON app
    var manhwaCatalogVersion: Int = 0,
    var scrollSpeedCalibratedV2: Boolean = false,
    var totalAdsBlocked: Long = 0L,
    var totalTrackersBlocked: Long = 0L,
    var totalPopupsBlocked: Long = 0L,
    var totalHttpsUpgrades: Long = 0L,
    var lastFilterUpdate: Long = 0L,
    var customFilterCount: Int = 0,
    var restoreTabsOnStart: Boolean = true
) {
    val totalBlockedAllTime: Long get() = totalAdsBlocked + totalTrackersBlocked + totalPopupsBlocked
}

data class ExtractedChapter(
    val sourceUrl: String,
    val chapterTitle: String,
    val mangaTitle: String,
    val coverUrl: String,
    val imageUrls: List<String>,
    val prevChapterUrl: String = "",
    val nextChapterUrl: String = "",
    val referer: String = sourceUrl,
    val cookie: String = "",
    val userAgent: String = "",
    val isOffline: Boolean = false,
    val offlineChapterId: String? = null,
    val localComicId: String? = null,
    val prevLocalComicId: String? = null,
    val nextLocalComicId: String? = null,
    val startPageIndex: Int = 0
)

data class MangaPageDetection(
    val imageCount: Int = 0,
    val hasPrevNext: Boolean = false,
    val chapterTitle: String = "",
    val isLikelyManga: Boolean = false
)
