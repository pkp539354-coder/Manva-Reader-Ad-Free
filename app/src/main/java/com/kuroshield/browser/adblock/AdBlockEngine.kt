package com.kuroshield.browser.adblock

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import com.kuroshield.browser.data.LocalStore
import com.kuroshield.browser.data.ShieldLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

enum class BlockReason {
    ALLOWED,
    AD_DOMAIN,
    TRACKER_DOMAIN,
    AD_PATTERN,
    THIRD_PARTY_SCRIPT,
    POPUP_REDIRECT
}

data class BlockResult(
    val blocked: Boolean,
    val reason: BlockReason = BlockReason.ALLOWED
)

/**
 * Brave-inspired multi-layered Shields engine:
 * - O(1) parent-domain suffix matching against bundled + live-updated hostlists
 * - Substring/URL pattern matching with @@ allowlist exceptions
 * - Tracker vs Ad classification
 * - Per-site custom allow/block rules & Element Zapper CSS rules
 * - Aggressive script / popup / redirect protection
 * - Empty valid MIME responses so pages render cleanly with zero broken placeholders
 */
class AdBlockEngine(
    private val context: Context,
    private val store: LocalStore
) {
    private val blockedHosts = ConcurrentHashMap.newKeySet<String>()
    private val allowPatterns = mutableListOf<String>()
    private val blockPatterns = mutableListOf<String>()
    private val updatedHostsFile = File(context.filesDir, "kuro_data/updated_hosts.txt")

    private val trackerKeywords = listOf(
        "analytics", "tracker", "tracking", "telemetry", "pixel", "hotjar", "clarity",
        "mixpanel", "amplitude", "segment", "quantserve", "scorecardresearch", "bluekai",
        "demdex", "omtrdc", "statcounter", "histats", "matomo", "fullstory", "mouseflow",
        "crazyegg", "luckyorange", "doubleverify", "moatads", "branch.io", "adjust.com",
        "appsflyer", "kochava", "singular.net", "fbevents", "gtag", "yandex"
    )

    private val popupKeywords = listOf(
        "popads", "popcash", "propeller", "adsterra", "exoclick", "juicyads",
        "clickadu", "hilltopads", "monetag", "galaksion", "oclasrv", "onclasrv",
        "popunder", "clickunder", "directlink", "smartlink", "trafficjunky",
        "trafficstars", "plugrush", "ad-maven", "admaven", "highperformanceformat",
        "profitabledisplaynetwork", "profitablegatecpm", "topcreativeformat",
        "effectivegatecpm", "highcpmgate", "highrevenuegate", "realsrv", "magsrv",
        "pemsrv", "tsyndicate", "alwingulla", "dolohen", "deloton", "nap5k"
    )

    @Volatile
    var isReady = false
        private set

    val ruleCount: Int get() = blockedHosts.size + blockPatterns.size

    fun loadSync() {
        loadAssets()
        loadUpdatedHosts()
        isReady = true
    }

    private fun loadAssets() {
        try {
            context.assets.open("adblock_hosts.txt").use { stream ->
                BufferedReader(InputStreamReader(stream)).forEachLine { line ->
                    val h = line.trim().lowercase()
                    if (h.isNotEmpty() && !h.startsWith("#")) {
                        blockedHosts.add(h)
                    }
                }
            }
        } catch (_: Exception) {}

        val allows = mutableListOf<String>()
        val blocks = mutableListOf<String>()
        try {
            context.assets.open("adblock_patterns.txt").use { stream ->
                BufferedReader(InputStreamReader(stream)).forEachLine { line ->
                    val p = line.trim().lowercase()
                    when {
                        p.isEmpty() || p.startsWith("#") -> {}
                        p.startsWith("@@") -> allows.add(p.removePrefix("@@"))
                        else -> blocks.add(p)
                    }
                }
            }
        } catch (_: Exception) {}
        synchronized(this) {
            allowPatterns.clear()
            allowPatterns.addAll(allows)
            blockPatterns.clear()
            blockPatterns.addAll(blocks)
        }
    }

    private fun loadUpdatedHosts() {
        if (!updatedHostsFile.exists()) return
        try {
            updatedHostsFile.forEachLine { line ->
                val h = line.trim().lowercase()
                if (h.isNotEmpty() && !h.startsWith("#")) blockedHosts.add(h)
            }
        } catch (_: Exception) {}
    }

    fun shouldBlockRequest(requestUrl: String, pageUrl: String): BlockResult {
        if (requestUrl.isBlank() ||
            requestUrl.startsWith("data:") ||
            requestUrl.startsWith("blob:") ||
            requestUrl.startsWith("about:") ||
            requestUrl.startsWith("file:")
        ) return BlockResult(false)

        val site = store.getShieldsFor(pageUrl)
        if (!store.settings.globalShieldsEnabled || !site.shieldsEnabled) {
            return BlockResult(false)
        }

        val reqUri = try { Uri.parse(requestUrl) } catch (_: Exception) { return BlockResult(false) }
        val rawHost = reqUri.host?.lowercase() ?: return BlockResult(false)
        val reqHost = if (rawHost.startsWith("www.")) rawHost.substring(4) else rawHost
        val pageHost = store.domainOf(pageUrl)
        val lowerUrl = requestUrl.lowercase()

        // Custom user allowlist always wins
        if (matchesDomainSet(reqHost, store.customAllowedDomains)) {
            return BlockResult(false)
        }

        // Pattern allowlist protects known manga CDNs
        synchronized(this) {
            for (allow in allowPatterns) {
                if (lowerUrl.contains(allow)) return BlockResult(false)
            }
        }

        // Custom user blocklist
        if (matchesDomainSet(reqHost, store.customBlockedDomains)) {
            return BlockResult(true, BlockReason.AD_DOMAIN)
        }

        // Never block the main site's own first-party page document itself unless explicitly custom blocked
        val isSameSite = pageHost.isNotEmpty() && (reqHost == pageHost || reqHost.endsWith(".$pageHost"))

        // Host list suffix matching (fast O(labels))
        if (matchesDomainSet(reqHost, blockedHosts)) {
            // In Standard mode, allow first-party resources to minimize breakage; in Aggressive, block even 1st-party ad subdomains
            if (!isSameSite || site.blockLevel == ShieldLevel.AGGRESSIVE || reqHost != pageHost) {
                val reason = if (isTracker(lowerUrl, reqHost)) BlockReason.TRACKER_DOMAIN else BlockReason.AD_DOMAIN
                return BlockResult(true, reason)
            }
        }

        // Block 3rd-party scripts option
        if (site.blockScripts && !isSameSite && (lowerUrl.endsWith(".js") || lowerUrl.contains(".js?"))) {
            return BlockResult(true, BlockReason.THIRD_PARTY_SCRIPT)
        }

        // URL pattern matching
        if (!isSameSite || site.blockLevel == ShieldLevel.AGGRESSIVE) {
            synchronized(this) {
                for (pat in blockPatterns) {
                    if (lowerUrl.contains(pat)) {
                        val reason = when {
                            isPopup(lowerUrl) -> BlockReason.POPUP_REDIRECT
                            isTracker(lowerUrl, reqHost) -> BlockReason.TRACKER_DOMAIN
                            else -> BlockReason.AD_PATTERN
                        }
                        return BlockResult(true, reason)
                    }
                }
            }
        }

        return BlockResult(false)
    }

    fun isSuspiciousPopupOrRedirect(targetUrl: String, currentPageUrl: String): Boolean {
        val site = store.getShieldsFor(currentPageUrl)
        if (!store.settings.globalShieldsEnabled || !site.shieldsEnabled || !site.blockPopups) {
            return false
        }
        val lower = targetUrl.lowercase()
        val host = store.domainOf(targetUrl)
        if (matchesDomainSet(host, store.customAllowedDomains)) return false
        if (matchesDomainSet(host, blockedHosts)) return true
        if (matchesDomainSet(host, store.customBlockedDomains)) return true
        return popupKeywords.any { lower.contains(it) }
    }

    fun createEmptyResponse(url: String): WebResourceResponse {
        val lower = url.lowercase()
        val (mime, body) = when {
            lower.endsWith(".js") || lower.contains(".js?") ->
                "application/javascript" to "/* blocked by KuroShield */"
            lower.endsWith(".css") || lower.contains(".css?") ->
                "text/css" to "/* blocked */"
            lower.endsWith(".svg") || lower.endsWith(".png") || lower.endsWith(".jpg") ||
                lower.endsWith(".jpeg") || lower.endsWith(".gif") || lower.endsWith(".webp") ->
                "image/gif" to ""
            else -> "text/plain" to ""
        }
        return WebResourceResponse(
            mime,
            "utf-8",
            204,
            "No Content",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
        )
    }

    private fun matchesDomainSet(host: String, set: Set<String>): Boolean {
        if (host.isEmpty() || set.isEmpty()) return false
        var candidate = host
        while (true) {
            if (set.contains(candidate)) return true
            val dot = candidate.indexOf('.')
            if (dot == -1 || dot == candidate.lastIndexOf('.')) break
            candidate = candidate.substring(dot + 1)
        }
        return false
    }

    private fun isTracker(url: String, host: String): Boolean =
        trackerKeywords.any { host.contains(it) || url.contains(it) }

    private fun isPopup(url: String): Boolean =
        popupKeywords.any { url.contains(it) }

    /**
     * Live-updates filter lists from well-known open adblock sources (Peter Lowe + StevenBlack hosts).
     * Runs strictly on IO dispatcher and merges into local storage.
     */
    suspend fun updateFilterLists(): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val sources = listOf(
                "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=plain&showintro=0&mimetype=plaintext",
                "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"
            )
            val collected = HashSet<String>(60_000)
            for (src in sources) {
                try {
                    val conn = (URL(src).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 15_000
                        setRequestProperty("User-Agent", "KuroShield-Android/1.0")
                    }
                    if (conn.responseCode in 200..299) {
                        conn.inputStream.bufferedReader().useLines { lines ->
                            lines.forEach { raw ->
                                val line = raw.trim().lowercase()
                                if (line.isEmpty() || line.startsWith("#")) return@forEach
                                val host = when {
                                    line.startsWith("0.0.0.0 ") -> line.removePrefix("0.0.0.0 ").substringBefore(" ").substringBefore("#").trim()
                                    line.startsWith("127.0.0.1 ") -> line.removePrefix("127.0.0.1 ").substringBefore(" ").substringBefore("#").trim()
                                    !line.contains(" ") -> line
                                    else -> ""
                                }
                                if (host.isNotEmpty() && host.contains(".") && host != "localhost" && !host.startsWith("0.0.0.0")) {
                                    collected.add(host)
                                }
                            }
                        }
                    }
                    conn.disconnect()
                } catch (_: Exception) {}
            }
            if (collected.isEmpty()) {
                return@withContext Result.failure(Exception("Could not reach filter list servers. Check connection."))
            }
            // Cap to keep memory & startup super snappy on mobile devices
            val capped = collected.take(45_000)
            updatedHostsFile.parentFile?.mkdirs()
            updatedHostsFile.writeText(capped.joinToString("\n"), Charsets.UTF_8)
            blockedHosts.addAll(capped)
            store.settings.lastFilterUpdate = System.currentTimeMillis()
            store.settings.customFilterCount = capped.size
            store.saveSettings()
            Result.success(blockedHosts.size)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun formatSavedData(totalBlocked: Long): String {
        val kb = totalBlocked * 42L // ~42 KB average per blocked ad/script/tracker payload
        return when {
            kb < 1024 -> "$kb KB"
            kb < 1024 * 1024 -> String.format("%.1f MB", kb / 1024.0)
            else -> String.format("%.2f GB", kb / (1024.0 * 1024.0))
        }
    }

    fun formatTimeSaved(totalBlocked: Long): String {
        val secs = (totalBlocked * 0.05).toLong()
        return when {
            secs < 60 -> "${secs}s"
            secs < 3600 -> "${secs / 60}m"
            else -> "${secs / 3600}h ${(secs % 3600) / 60}m"
        }
    }
}
