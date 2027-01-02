package com.kuroshield.browser.sync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.kuroshield.browser.data.Bookmark
import com.kuroshield.browser.data.BrowserTab
import com.kuroshield.browser.data.LocalComic
import com.kuroshield.browser.data.LocalStore
import com.kuroshield.browser.data.MangaItem
import com.kuroshield.browser.data.ReadingStatus
import com.kuroshield.browser.data.RemoteLocalChapter
import com.kuroshield.browser.data.RemoteLocalSeries
import com.kuroshield.browser.reader.LocalComicEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class SyncConfig(
    var enabled: Boolean = false,
    var token: String = "",
    var gistId: String = "",
    var passphrase: String = "",
    var liveMirrorTabs: Boolean = true,
    var syncLibrary: Boolean = true,
    var syncBookmarks: Boolean = true,
    var syncScroll: Boolean = true,
    var syncIntervalMinutes: Int = 10,
    var deviceId: String = "android-" + UUID.randomUUID().toString().take(8),
    var lastSyncAt: Long = 0L,
    var lastPushAt: Long = 0L,
    var lastAppliedRemoteAt: Long = 0L
)

data class RemoteSyncTab(
    val url: String,
    val title: String,
    val isManga: Boolean,
    val scrollY: Int,
    val active: Boolean
)

/**
 * Encrypted Private GitHub Gist Sync (Android <-> Windows PC).
 * Works over mobile data (4G/5G), hotspot, and Wi-Fi with zero home Wi-Fi or servers required.
 * Uses AES-256-GCM + PBKDF2-HMAC-SHA256 (100,000 iterations) when a passphrase is set —
 * byte-for-byte compatible with windows/src/main/syncEngine.js.
 */
class GistSyncEngine(
    private val context: Context,
    private val store: LocalStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val configFile = File(context.filesDir, "kuro_data/sync_config.json").apply {
        parentFile?.mkdirs()
    }

    var config: SyncConfig = loadConfig()
        private set

    @Volatile
    var statusMessage: String = if (config.enabled) "Ready (every ${config.syncIntervalMinutes} min)" else "Not configured"
        private set

    @Volatile
    var isSyncing: Boolean = false
        private set

    @Volatile
    private var hasPendingPush: Boolean = false

    @Volatile
    private var suppressPushUntilMs: Long = 0L

    private var pollActive = false
    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!pollActive) return
            val intervalMs = config.syncIntervalMinutes.coerceIn(1, 120) * 60_000L
            if (config.enabled && isConfigured() && !isSyncing) {
                scope.launch { runScheduledSync() }
            }
            mainHandler.postDelayed(this, intervalMs)
        }
    }

    var getTabsSnapshot: (() -> Pair<List<BrowserTab>, String>)? = null
    var onApplyRemoteTabs: ((tabs: List<RemoteSyncTab>, activeUrl: String) -> Unit)? = null
    var onDataChanged: (() -> Unit)? = null
    var onStatusChanged: ((String) -> Unit)? = null

    fun isConfigured(): Boolean = config.token.isNotBlank() && config.gistId.isNotBlank()
    private fun isApplyingRemote(): Boolean = System.currentTimeMillis() < suppressPushUntilMs

    fun updateConfig(newConfig: SyncConfig) {
        config = newConfig.copy(syncIntervalMinutes = newConfig.syncIntervalMinutes.coerceIn(1, 120))
        saveConfig()
        if (config.enabled && isConfigured()) {
            emitStatus("Connected • Syncs every ${config.syncIntervalMinutes} min")
            if (pollActive) startPolling()
        } else {
            emitStatus(if (!isConfigured()) "Not configured" else "Paused")
        }
    }

    fun startPolling() {
        pollActive = true
        mainHandler.removeCallbacks(pollRunnable)
        if (config.enabled && isConfigured()) {
            val intervalMs = config.syncIntervalMinutes.coerceIn(1, 120) * 60_000L
            val sinceLast = System.currentTimeMillis() - config.lastSyncAt
            val initialDelay = if (config.lastSyncAt == 0L || sinceLast >= intervalMs) 5_000L else (intervalMs - sinceLast).coerceAtLeast(5_000L)
            mainHandler.postDelayed(pollRunnable, initialDelay)
        }
    }

    fun stopPolling() {
        pollActive = false
        mainHandler.removeCallbacks(pollRunnable)
    }

    fun schedulePush(@Suppress("UNUSED_PARAMETER") delayMs: Long = 1500L) {
        if (!config.enabled || !isConfigured() || isApplyingRemote()) return
        hasPendingPush = true
    }

    private suspend fun runScheduledSync() {
        if (hasPendingPush) {
            val res = pushNow(silent = true)
            if (res.isSuccess) hasPendingPush = false
        } else {
            pullNow(silent = true)
        }
    }

    private fun emitStatus(msg: String) {
        statusMessage = msg
        mainHandler.post { onStatusChanged?.invoke(msg) }
    }

    suspend fun createSecretGist(token: String, passphrase: String): Result<String> = withContext(Dispatchers.IO) {
        val cleanToken = token.trim()
        if (cleanToken.isBlank()) return@withContext Result.failure(IllegalArgumentException("Enter a GitHub token first"))
        try {
            val prevToken = config.token
            val prevPass = config.passphrase
            config.token = cleanToken
            config.passphrase = passphrase
            val payload = buildPayload()
            val envelope = wrapEnvelope(payload, passphrase)

            val body = JSONObject().apply {
                put("description", "KuroShield Encrypted Sync (Private)")
                put("public", false)
                put(
                    "files",
                    JSONObject().put(
                        GIST_FILENAME,
                        JSONObject().put("content", envelope)
                    )
                )
            }
            val (code, text) = httpRequest("POST", "https://api.github.com/gists", cleanToken, body.toString())
            if (code !in 200..299) {
                config.token = prevToken
                config.passphrase = prevPass
                return@withContext Result.failure(IllegalStateException(friendlyHttpError(code, text)))
            }
            val id = JSONObject(text).optString("id")
            if (id.isBlank()) return@withContext Result.failure(IllegalStateException("GitHub did not return a Gist ID"))
            config.gistId = id
            config.enabled = true
            config.lastPushAt = System.currentTimeMillis()
            config.lastSyncAt = config.lastPushAt
            saveConfig()
            emitStatus("Created & synced!")
            Result.success(id)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun buildLocalLibraryPayload(): JSONObject {
        val grouped = linkedMapOf<String, MutableList<LocalComic>>()
        for (c in store.localComics.toList()) {
            val sTitle = c.seriesTitle.ifBlank { c.title }.trim()
            val effectiveSeries = if (isGenericFolderName(sTitle)) {
                seriesBaseName(c.title).ifBlank { sTitle }
            } else {
                sTitle
            }
            val nk = normLibKey(effectiveSeries)
            if (nk.isBlank()) continue
            grouped.getOrPut(nk) { mutableListOf() }.add(c)
        }
        val seriesArr = JSONArray()
        for ((nk, group) in grouped.entries.take(300)) {
            val sorted = group.sortedWith { a, b -> LocalComicEngine.NaturalOrder.compare(a.title, b.title) }
            val rep = sorted.first()
            val rawSeries = rep.seriesTitle.ifBlank { rep.title }
            val sTitle = if (isGenericFolderName(rawSeries)) {
                seriesBaseName(rep.title).replaceFirstChar { it.titlecase(Locale.US) }.ifBlank { rawSeries }
            } else {
                rawSeries
            }
            val latest = sorted.maxByOrNull { it.lastReadAt }
            val chArr = JSONArray()
            sorted.take(500).forEach { ch ->
                chArr.put(JSONObject().apply {
                    put("normTitle", normLibKey(ch.title))
                    put("title", ch.title)
                    put("kind", if (ch.isFolder || ch.format.equals("FOLDER", true)) "folder" else "archive")
                    put("pageCount", ch.pageCount)
                })
            }
            seriesArr.put(JSONObject().apply {
                put("normKey", nk)
                put("seriesBase", seriesBaseName(sTitle))
                put("title", sTitle)
                put("chapterCount", sorted.size)
                put("chapters", chArr)
                put("lastChapterNorm", latest?.title?.let { normLibKey(it) }.orEmpty())
                put("lastChapterTitle", latest?.title.orEmpty())
                put("lastPageIndex", latest?.lastPageIndex ?: 0)
                put("totalPages", latest?.pageCount ?: 0)
                put("lastReadAt", latest?.lastReadAt ?: 0L)
            })
        }
        return JSONObject().apply {
            put("v", 1)
            put("deviceId", config.deviceId)
            put("deviceName", "Android")
            put("updatedAt", System.currentTimeMillis())
            put("series", seriesArr)
        }
    }

    private fun comicMatchesSeriesCandidate(c: LocalComic, candidates: Set<String>): Boolean {
        if (candidates.isEmpty()) return false
        val localCandidates = buildLocalSeriesCandidates(c)
        for (rc in candidates) {
            if (rc.isBlank()) continue
            for (lc in localCandidates) {
                if (lc.isBlank()) continue
                if (lc == rc) return true
                if (tokenSimilarity(lc, rc) >= 0.72) return true
            }
        }
        return false
    }

    private fun buildLocalSeriesCandidates(c: LocalComic): Set<String> {
        val out = linkedSetOf<String>()
        val st = normLibKey(c.seriesTitle)
        if (st.isNotBlank() && !isGenericFolderName(st)) {
            out.add(st)
            val sb = seriesBaseName(c.seriesTitle)
            if (sb.isNotBlank() && !isGenericFolderName(sb)) out.add(sb)
        }
        val tb = seriesBaseName(c.title)
        if (tb.length >= 3 && !isGenericFolderName(tb)) out.add(tb)
        val tn = normLibKey(c.title)
        if (tn.length >= 3 && !isGenericFolderName(tn)) out.add(tn)
        return out
    }

    fun reconcileRemoteLocalSeries() {
        val removed = store.remoteLocalSeries.removeAll { rs ->
            val candidates = linkedSetOf<String>()
            val rnk = rs.normKey.ifBlank { normLibKey(rs.title) }
            if (rnk.isNotBlank() && !isGenericFolderName(rnk)) candidates.add(rnk)
            val rb = seriesBaseName(rs.title)
            if (rb.isNotBlank() && !isGenericFolderName(rb)) candidates.add(rb)
            val cb = seriesBaseName(rs.lastChapterTitle)
            if (cb.length >= 3 && !isGenericFolderName(cb)) candidates.add(cb)
            store.localComics.any { comicMatchesSeriesCandidate(it, candidates) }
        }
        if (removed) store.saveRemoteLocalSeries()
    }

    private fun stripSeriesPrefix(title: String, seriesCandidates: Set<String>): String {
        var t = normLibKey(title)
        for (sc in seriesCandidates.sortedByDescending { it.length }) {
            if (sc.length >= 3 && t.startsWith("$sc ")) {
                t = t.removePrefix("$sc ").trim()
                break
            }
        }
        return t
    }

    private fun findMatchingLocalChapter(
        chapters: List<LocalComic>,
        lastNorm: String,
        lastTitle: String,
        seriesCandidates: Set<String> = emptySet()
    ): LocalComic? {
        if (chapters.isEmpty()) return null
        val needle = lastNorm.ifBlank { normLibKey(lastTitle) }
        // A) Exact normalized chapter title
        if (needle.isNotBlank()) {
            chapters.firstOrNull { normLibKey(it.title) == needle }?.let { return it }
        }
        // B) Remainder after stripping series name prefix (e.g. "Solo Leveling - Ch 012" vs "Ch 12")
        val remoteRem = stripSeriesPrefix(lastTitle.ifBlank { lastNorm }, seriesCandidates)
        if (remoteRem.isNotBlank()) {
            chapters.firstOrNull { stripSeriesPrefix(it.title, seriesCandidates) == remoteRem }?.let { return it }
        }
        // C) Smart chapter number match inside candidate chapters
        val num = extractChapterNum(remoteRem.ifBlank { lastTitle.ifBlank { lastNorm } })
        if (num.isNotBlank()) {
            val matches = chapters.filter {
                val localRem = stripSeriesPrefix(it.title, seriesCandidates)
                extractChapterNum(localRem.ifBlank { it.title }) == num
            }
            if (matches.size == 1) return matches.first()
            if (matches.size > 1) {
                // Disambiguate using highest title token similarity
                return matches.maxByOrNull { tokenSimilarity(normLibKey(it.title), needle) }
            }
        }
        return null
    }

    private fun findMatchingGlobalChapter(
        allComics: List<LocalComic>,
        seriesCandidates: Set<String>,
        lastNorm: String,
        lastTitle: String
    ): LocalComic? {
        if (allComics.isEmpty()) return null
        val needle = lastNorm.ifBlank { normLibKey(lastTitle) }
        // 1) Exact normalized full filename/title anywhere on the phone (only when distinctive enough)
        if (needle.length >= 6 && !isGenericChapterLabel(needle)) {
            val exactAll = allComics.filter { normLibKey(it.title) == needle }
            if (exactAll.size == 1) return exactAll.first()
        }
        // 2) Filter all comics whose name/parent folder matches ANY series candidate, then match chapter
        val matchingSeriesComics = allComics.filter { comicMatchesSeriesCandidate(it, seriesCandidates) }
        if (matchingSeriesComics.isNotEmpty()) {
            findMatchingLocalChapter(matchingSeriesComics, lastNorm, lastTitle, seriesCandidates)?.let { return it }
        }
        // 3) Strong chapter-title similarity across all comics with matching chapter number
        val targetNum = extractChapterNum(lastTitle)
        if (targetNum.isNotBlank() && needle.length >= 6) {
            val numScored = allComics
                .filter { extractChapterNum(it.title) == targetNum }
                .map { it to tokenSimilarity(seriesBaseName(it.title), seriesBaseName(lastTitle)) }
                .filter { it.second >= 0.72 }
                .sortedByDescending { it.second }
            if (numScored.isNotEmpty()) return numScored.first().first
        }
        return null
    }

    private fun applyRemoteLocalLibrary(remote: JSONObject): Triple<Int, Int, LocalComic?> {
        val arr = remote.optJSONArray("series") ?: return Triple(0, 0, null)
        val allLocal = store.localComics.toList()

        val cloudMap = linkedMapOf<String, RemoteLocalSeries>()
        for (existing in store.remoteLocalSeries) {
            if (existing.normKey.isNotBlank()) {
                cloudMap[existing.normKey] = existing
            }
        }

        var updatedLocal = 0
        var localChanged = false
        var bestSyncedComic: LocalComic? = null
        val fromDev = remote.optString("deviceName", "Other device")

        for (i in 0 until arr.length()) {
            val rs = arr.optJSONObject(i) ?: continue
            val rawTitle = rs.optString("title")
            if (rawTitle.isBlank()) continue
            val lastChTitle = rs.optString("lastChapterTitle")
            val lastChNorm = rs.optString("lastChapterNorm")
            val remoteBase = rs.optString("seriesBase")
            val remoteReadAt = rs.optLong("lastReadAt", 0L)
            val remotePage = rs.optInt("lastPageIndex", 0).coerceAtLeast(0)
            val remoteTotal = rs.optInt("totalPages", 0).coerceAtLeast(0)

            // Build all name-based candidates (works even with completely different nested folder structures!)
            val candidates = linkedSetOf<String>()
            val rnk = rs.optString("normKey").ifBlank { normLibKey(rawTitle) }
            if (rnk.isNotBlank() && !isGenericFolderName(rnk)) candidates.add(rnk)
            if (remoteBase.isNotBlank() && !isGenericFolderName(remoteBase)) candidates.add(normLibKey(remoteBase))
            val tb = seriesBaseName(rawTitle)
            if (tb.length >= 2 && !isGenericFolderName(tb)) candidates.add(tb)
            val cb = seriesBaseName(lastChTitle)
            if (cb.length >= 3 && !isGenericFolderName(cb)) candidates.add(cb)
            // Also derive common series prefix from remote chapter list if folder name was generic (e.g. "Season 1")
            if (candidates.isEmpty()) {
                rs.optJSONArray("chapters")?.let { chArr ->
                    for (j in 0 until minOf(chArr.length(), 5)) {
                        val ct = chArr.optJSONObject(j)?.optString("title").orEmpty()
                        val b = seriesBaseName(ct)
                        if (b.length >= 3 && !isGenericFolderName(b)) candidates.add(b)
                    }
                }
            }

            val displayTitle = if (isGenericFolderName(rawTitle) && cb.length >= 3) {
                cb.replaceFirstChar { it.titlecase(Locale.US) }
            } else {
                rawTitle
            }
            val canonicalKey = if (isGenericFolderName(rnk) && cb.length >= 3) cb else rnk.ifBlank { normLibKey(displayTitle) }

            val localMatches = allLocal.filter { comicMatchesSeriesCandidate(it, candidates) }
            if (localMatches.isNotEmpty() || lastChTitle.isNotBlank()) {
                val matched = findMatchingLocalChapter(localMatches, lastChNorm, lastChTitle, candidates)
                    ?: if (lastChTitle.isNotBlank()) findMatchingGlobalChapter(allLocal, candidates, lastChNorm, lastChTitle) else null

                if (matched != null) {
                    cloudMap.remove(canonicalKey)
                    cloudMap.remove(rnk)
                    val curLatest = localMatches.maxOfOrNull { it.lastReadAt } ?: matched.lastReadAt
                    if (remoteReadAt > curLatest || (matched.lastReadAt == 0L && remoteReadAt > 0L)) {
                        matched.lastPageIndex = remotePage
                        if (remoteTotal > 0 && matched.pageCount <= 0) matched.pageCount = remoteTotal
                        matched.lastReadAt = remoteReadAt
                        updatedLocal++
                        localChanged = true
                    }
                    if (bestSyncedComic == null || matched.lastReadAt > bestSyncedComic.lastReadAt) {
                        bestSyncedComic = matched
                    }
                    continue
                } else if (localMatches.isNotEmpty()) {
                    // Series folder exists locally on phone, just this specific chapter file isn't copied yet
                    cloudMap.remove(canonicalKey)
                    cloudMap.remove(rnk)
                    continue
                }
            }

            // No local match at all -> store in remoteLocalSeries so user sees Cloud Only card & instructions
            val chList = mutableListOf<RemoteLocalChapter>()
            rs.optJSONArray("chapters")?.let { chArr ->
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
            val prev = cloudMap[canonicalKey]
            if (prev == null || remoteReadAt >= prev.lastReadAt) {
                cloudMap[canonicalKey] = RemoteLocalSeries(
                    normKey = canonicalKey,
                    title = displayTitle,
                    chapterCount = rs.optInt("chapterCount", chList.size),
                    chapters = chList,
                    lastChapterTitle = lastChTitle,
                    lastPageIndex = remotePage,
                    totalPages = remoteTotal,
                    lastReadAt = remoteReadAt,
                    fromDevice = fromDev
                )
            }
        }

        if (localChanged) store.saveLocalComics()
        store.remoteLocalSeries.clear()
        store.remoteLocalSeries.addAll(
            cloudMap.values.sortedWith { a, b -> LocalComicEngine.NaturalOrder.compare(a.title, b.title) }
        )
        store.saveRemoteLocalSeries()
        return Triple(updatedLocal, store.remoteLocalSeries.size, bestSyncedComic)
    }

    suspend fun pushLocalLibrary(silent: Boolean = false): Result<String> = withContext(Dispatchers.IO) {
        if (!isConfigured()) return@withContext Result.failure(IllegalStateException("Set GitHub Token and Gist ID in Sync first"))
        if (isSyncing) return@withContext Result.success("Already syncing")
        isSyncing = true
        if (!silent) emitStatus("Pushing Local Library to Gist...")
        try {
            val payload = buildLocalLibraryPayload()
            val envelope = wrapEnvelope(payload, config.passphrase)
            val body = JSONObject().put(
                "files",
                JSONObject().put(LOCAL_LIB_GIST_FILENAME, JSONObject().put("content", envelope))
            )
            val (code, text) = httpRequest(
                "PATCH",
                "https://api.github.com/gists/${config.gistId.trim()}",
                config.token.trim(),
                body.toString()
            )
            if (code !in 200..299) {
                val err = friendlyHttpError(code, text)
                emitStatus("Error: $err")
                return@withContext Result.failure(IllegalStateException(err))
            }
            val sArr = payload.optJSONArray("series")
            val sCount = sArr?.length() ?: 0
            var chCount = 0
            if (sArr != null) {
                for (i in 0 until sArr.length()) chCount += sArr.optJSONObject(i)?.optInt("chapterCount", 0) ?: 0
            }
            val msg = "Pushed Local Library ($sCount series • $chCount chapters)"
            emitStatus(msg)
            Result.success(msg)
        } catch (e: Exception) {
            val msg = e.message ?: "Network error"
            emitStatus("Sync error: $msg")
            Result.failure(e)
        } finally {
            isSyncing = false
        }
    }

    suspend fun pullLocalLibrary(silent: Boolean = false): Result<String> = withContext(Dispatchers.IO) {
        if (!isConfigured()) return@withContext Result.failure(IllegalStateException("Set GitHub Token and Gist ID in Sync first"))
        if (isSyncing) return@withContext Result.success("Already syncing")
        isSyncing = true
        if (!silent) emitStatus("Pulling Local Library from Gist...")
        try {
            val (code, text) = httpRequest(
                "GET",
                "https://api.github.com/gists/${config.gistId.trim()}",
                config.token.trim(),
                null
            )
            if (code !in 200..299) {
                val err = friendlyHttpError(code, text)
                emitStatus("Error: $err")
                return@withContext Result.failure(IllegalStateException(err))
            }
            val gistJson = JSONObject(text)
            val fileObj = gistJson.optJSONObject("files")?.optJSONObject(LOCAL_LIB_GIST_FILENAME)
                ?: return@withContext Result.failure(IllegalStateException("No Local Library pushed to this Gist yet. Push from your PC first!"))
            var rawContent = fileObj.optString("content", "")
            if (fileObj.optBoolean("truncated", false) || rawContent.isBlank()) {
                val rawUrl = fileObj.optString("raw_url", "")
                if (rawUrl.isNotBlank()) {
                    val (rc, rt) = httpRequest("GET", rawUrl, config.token.trim(), null)
                    if (rc in 200..299) rawContent = rt
                }
            }
            if (rawContent.isBlank()) return@withContext Result.success("Remote Local Library is empty")
            val remote = unwrapEnvelope(rawContent, config.passphrase)
            val (updatedLocal, cloudOnly, bestComic) = applyRemoteLocalLibrary(remote)
            mainHandler.post { onDataChanged?.invoke() }
            val devName = remote.optString("deviceName", "PC")
            val msg = if (bestComic != null) {
                val pg = bestComic.lastPageIndex + 1
                "Synced from $devName! Tap Continue on Home for ${bestComic.seriesTitle.ifBlank { bestComic.title }} — ${bestComic.title} (p.$pg)"
            } else {
                "Synced Local Library from $devName ($updatedLocal resumed • $cloudOnly missing local files)"
            }
            emitStatus(msg)
            Result.success(msg)
        } catch (e: Exception) {
            val msg = e.message ?: "Network error"
            emitStatus("Sync error: $msg")
            Result.failure(e)
        } finally {
            isSyncing = false
        }
    }

    suspend fun pushNow(silent: Boolean = false): Result<String> = withContext(Dispatchers.IO) {
        if (!isConfigured()) return@withContext Result.failure(IllegalStateException("Set GitHub Token and Gist ID first"))
        if (isSyncing) return@withContext Result.success("Already syncing")
        isSyncing = true
        if (!silent) emitStatus("Pushing to private Gist...")
        try {
            val payload = buildPayload()
            val envelope = wrapEnvelope(payload, config.passphrase)
            val filesObj = JSONObject().put(GIST_FILENAME, JSONObject().put("content", envelope))
            if (config.syncLibrary && store.localComics.isNotEmpty()) {
                val libEnv = wrapEnvelope(buildLocalLibraryPayload(), config.passphrase)
                filesObj.put(LOCAL_LIB_GIST_FILENAME, JSONObject().put("content", libEnv))
            }
            val body = JSONObject().put("files", filesObj)
            val (code, text) = httpRequest(
                "PATCH",
                "https://api.github.com/gists/${config.gistId.trim()}",
                config.token.trim(),
                body.toString()
            )
            if (code !in 200..299) {
                val err = friendlyHttpError(code, text)
                emitStatus("Error: $err")
                return@withContext Result.failure(IllegalStateException(err))
            }
            val now = System.currentTimeMillis()
            config.lastPushAt = now
            config.lastSyncAt = now
            saveConfig()
            val count = payload.optJSONArray("tabs")?.length() ?: 0
            emitStatus("Synced ($count tabs pushed)")
            Result.success("Pushed $count tabs")
        } catch (e: Exception) {
            val msg = e.message ?: "Network error"
            emitStatus("Sync error: $msg")
            Result.failure(e)
        } finally {
            isSyncing = false
        }
    }

    suspend fun pullNow(silent: Boolean = false, force: Boolean = false): Result<String> = withContext(Dispatchers.IO) {
        if (!isConfigured()) return@withContext Result.failure(IllegalStateException("Set GitHub Token and Gist ID first"))
        if (isSyncing) return@withContext Result.success("Already syncing")
        isSyncing = true
        if (!silent) emitStatus("Pulling from private Gist...")
        try {
            val (code, text) = httpRequest(
                "GET",
                "https://api.github.com/gists/${config.gistId.trim()}",
                config.token.trim(),
                null
            )
            if (code !in 200..299) {
                val err = friendlyHttpError(code, text)
                emitStatus("Error: $err")
                return@withContext Result.failure(IllegalStateException(err))
            }
            val gistJson = JSONObject(text)
            val fileObj = gistJson.optJSONObject("files")?.optJSONObject(GIST_FILENAME)
                ?: return@withContext Result.failure(IllegalStateException("Missing $GIST_FILENAME in Gist"))

            var rawContent = fileObj.optString("content", "")
            if (fileObj.optBoolean("truncated", false) || rawContent.isBlank()) {
                val rawUrl = fileObj.optString("raw_url", "")
                if (rawUrl.isNotBlank()) {
                    val (rc, rt) = httpRequest("GET", rawUrl, config.token.trim(), null)
                    if (rc in 200..299) rawContent = rt
                }
            }
            if (rawContent.isBlank()) {
                return@withContext Result.success("Remote Gist is empty")
            }

            val remote = unwrapEnvelope(rawContent, config.passphrase)
            var libMerged = false
            if (config.syncLibrary) {
                val libObj = gistJson.optJSONObject("files")?.optJSONObject(LOCAL_LIB_GIST_FILENAME)
                if (libObj != null) {
                    try {
                        var libRaw = libObj.optString("content", "")
                        if (libObj.optBoolean("truncated", false) || libRaw.isBlank()) {
                            val lrUrl = libObj.optString("raw_url", "")
                            if (lrUrl.isNotBlank()) {
                                val (lc, lt) = httpRequest("GET", lrUrl, config.token.trim(), null)
                                if (lc in 200..299) libRaw = lt
                            }
                        }
                        if (libRaw.isNotBlank()) {
                            val remoteLib = unwrapEnvelope(libRaw, config.passphrase)
                            if (force || remoteLib.optString("deviceId", "") != config.deviceId) {
                                applyRemoteLocalLibrary(remoteLib)
                                libMerged = true
                            }
                        }
                    } catch (_: Exception) {}
                }
            }
            val remoteDev = remote.optString("deviceId", "")
            val remoteTs = remote.optLong("updatedAt", 0L)

            if (!force && remoteDev == config.deviceId) {
                config.lastSyncAt = System.currentTimeMillis()
                saveConfig()
                if (libMerged) mainHandler.post { onDataChanged?.invoke() }
                return@withContext Result.success(if (libMerged) "Synced Local Library" else "Up to date")
            }
            if (!force && remoteTs <= config.lastAppliedRemoteAt) {
                if (libMerged) mainHandler.post { onDataChanged?.invoke() }
                return@withContext Result.success(if (libMerged) "Synced Local Library" else "Up to date")
            }

            suppressPushUntilMs = System.currentTimeMillis() + 3000L
            applyRemotePayload(remote)
            config.lastAppliedRemoteAt = remoteTs
            config.lastSyncAt = System.currentTimeMillis()
            saveConfig()
            val nTabs = remote.optJSONArray("tabs")?.length() ?: 0
            emitStatus("Synced from ${remote.optString("deviceName", "PC")} ($nTabs tabs)")
            Result.success("Synced $nTabs tabs from ${remote.optString("deviceName", "other device")}")
        } catch (e: Exception) {
            val msg = e.message ?: "Network error"
            emitStatus("Sync error: $msg")
            Result.failure(e)
        } finally {
            isSyncing = false
        }
    }

    private fun buildPayload(): JSONObject {
        val snap = getTabsSnapshot?.invoke() ?: (store.tabs.toList() to (store.activeTabId ?: ""))
        val tabs = snap.first
        val activeId = snap.second
        val publicTabs = tabs.filter {
            !it.isPrivate && (it.url.startsWith("http://") || it.url.startsWith("https://"))
        }
        val activeUrl = publicTabs.firstOrNull { it.id == activeId }?.url ?: ""

        val tabsArr = JSONArray()
        publicTabs.take(25).forEach { t ->
            tabsArr.put(JSONObject().apply {
                put("url", t.url)
                put("title", t.title)
                put("isManga", t.isMangaTab)
                put("scrollY", t.scrollY)
                put("active", t.id == activeId)
            })
        }

        val scrolls = JSONObject()
        if (config.syncScroll) {
            synchronized(store.scrollPositions) {
                store.scrollPositions.entries
                    .filter { it.key.startsWith("http://") || it.key.startsWith("https://") }
                    .toList()
                    .takeLast(120)
                    .forEach { (k, v) -> scrolls.put(k, v) }
            }
        }

        val bmArr = JSONArray()
        if (config.syncBookmarks) {
            store.bookmarks
                .filter { it.url.startsWith("http://") || it.url.startsWith("https://") }
                .take(100)
                .forEach { b ->
                    bmArr.put(JSONObject().apply {
                        put("title", b.title)
                        put("url", b.url)
                    })
                }
        }

        val libArr = JSONArray()
        if (config.syncLibrary) {
            store.library
                .filter { it.sourceUrl.startsWith("http://") || it.sourceUrl.startsWith("https://") }
                .take(200)
                .forEach { m ->
                    libArr.put(JSONObject().apply {
                        put("title", m.title)
                        put("sourceUrl", m.sourceUrl)
                        put("lastReadUrl", m.lastReadUrl)
                        put("lastChapterTitle", m.lastChapterTitle)
                        put("lastPageIndex", m.lastPageIndex)
                        put("totalPages", m.totalPages)
                        put("coverUrl", m.coverUrl)
                        put("status", m.status.name)
                        put("isFavorite", m.isFavorite)
                        put("chaptersRead", m.chaptersRead)
                        put("lastReadTime", m.lastReadTime)
                    })
                }
        }

        return JSONObject().apply {
            put("v", 1)
            put("deviceId", config.deviceId)
            put("deviceName", "Android")
            put("updatedAt", System.currentTimeMillis())
            put("tabs", tabsArr)
            put("activeTabUrl", activeUrl)
            put("scrollPositions", scrolls)
            put("bookmarks", bmArr)
            put("library", libArr)
        }
    }

    private fun applyRemotePayload(remote: JSONObject) {
        var dataChanged = false

        // 1) Merge scroll positions
        if (config.syncScroll) {
            remote.optJSONObject("scrollPositions")?.let { obj ->
                obj.keys().forEach { url ->
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        val y = obj.optInt(url, 0)
                        if (y > 60) store.setScrollPosition(url, y)
                    }
                }
            }
        }

        // 2) Merge bookmarks (union by URL)
        if (config.syncBookmarks) {
            remote.optJSONArray("bookmarks")?.let { arr ->
                val existingUrls = store.bookmarks.map { it.url }.toMutableSet()
                var added = false
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val u = o.optString("url")
                    if (u.startsWith("http") && existingUrls.add(u)) {
                        store.bookmarks.add(
                            Bookmark(
                                title = o.optString("title").ifBlank { store.domainOf(u) },
                                url = u
                            )
                        )
                        added = true
                    }
                }
                if (added) {
                    store.saveBookmarks()
                    dataChanged = true
                }
            }
        }

        // 3) Merge manga library (keep newer progress per series URL)
        if (config.syncLibrary) {
            remote.optJSONArray("library")?.let { arr ->
                var changed = false
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val src = o.optString("sourceUrl")
                    val last = o.optString("lastReadUrl").ifBlank { src }
                    if (!src.startsWith("http")) continue
                    val remoteTime = o.optLong("lastReadTime", 0L)
                    val existing = store.library.firstOrNull {
                        it.sourceUrl == src || it.lastReadUrl == last || it.lastReadUrl == src
                    }
                    if (existing != null) {
                        if (remoteTime > existing.lastReadTime) {
                            existing.lastReadUrl = last
                            existing.lastChapterTitle = o.optString("lastChapterTitle", existing.lastChapterTitle)
                            existing.lastPageIndex = o.optInt("lastPageIndex", existing.lastPageIndex)
                            existing.totalPages = o.optInt("totalPages", existing.totalPages)
                            existing.chaptersRead = maxOf(existing.chaptersRead, o.optInt("chaptersRead", 1))
                            existing.isFavorite = existing.isFavorite || o.optBoolean("isFavorite", false)
                            existing.lastReadTime = remoteTime
                            changed = true
                        }
                    } else {
                        val stName = o.optString("status", "READING").uppercase()
                        val status = ReadingStatus.values().firstOrNull {
                            it.name == stName || it.label.equals(stName, ignoreCase = true)
                        } ?: ReadingStatus.READING
                        store.library.add(
                            MangaItem(
                                title = o.optString("title").ifBlank { store.domainOf(src) },
                                sourceUrl = src,
                                lastReadUrl = last,
                                lastChapterTitle = o.optString("lastChapterTitle"),
                                lastPageIndex = o.optInt("lastPageIndex", 0),
                                totalPages = o.optInt("totalPages", 0),
                                coverUrl = o.optString("coverUrl"),
                                status = status,
                                isFavorite = o.optBoolean("isFavorite", false),
                                chaptersRead = o.optInt("chaptersRead", 1),
                                lastReadTime = if (remoteTime > 0L) remoteTime else System.currentTimeMillis()
                            )
                        )
                        changed = true
                    }
                }
                if (changed) {
                    store.saveLibrary()
                    dataChanged = true
                }
            }
        }

        // 4) Mirror open tabs & active URL on main thread
        if (config.liveMirrorTabs) {
            val remoteTabs = mutableListOf<RemoteSyncTab>()
            remote.optJSONArray("tabs")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val u = o.optString("url")
                    if (u.startsWith("http://") || u.startsWith("https://")) {
                        remoteTabs.add(
                            RemoteSyncTab(
                                url = u,
                                title = o.optString("title").ifBlank { store.domainOf(u) },
                                isManga = o.optBoolean("isManga", false),
                                scrollY = o.optInt("scrollY", 0),
                                active = o.optBoolean("active", false)
                            )
                        )
                    }
                }
            }
            val activeUrl = remote.optString("activeTabUrl", "")
            mainHandler.post {
                onApplyRemoteTabs?.invoke(remoteTabs, activeUrl)
            }
        }

        if (dataChanged) {
            mainHandler.post { onDataChanged?.invoke() }
        }
    }

    private fun httpRequest(method: String, urlStr: String, token: String, body: String?): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 12_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "KuroShield-Android/1.8.2")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        return try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            conn.disconnect()
        }
    }

    private fun friendlyHttpError(code: Int, body: String): String = when (code) {
        401 -> "Invalid or expired GitHub token (401)"
        403 -> if (body.contains("rate limit", true)) "GitHub API rate limit hit (403)" else "Token needs 'gist' permission (403)"
        404 -> "Gist ID not found or token lacks access (404)"
        else -> "GitHub HTTP $code"
    }

    private fun loadConfig(): SyncConfig {
        return try {
            if (!configFile.exists()) return SyncConfig()
            val o = JSONObject(configFile.readText(Charsets.UTF_8))
            SyncConfig(
                enabled = o.optBoolean("enabled", false),
                token = o.optString("token", ""),
                gistId = o.optString("gistId", ""),
                passphrase = o.optString("passphrase", ""),
                liveMirrorTabs = o.optBoolean("liveMirrorTabs", true),
                syncLibrary = o.optBoolean("syncLibrary", true),
                syncBookmarks = o.optBoolean("syncBookmarks", true),
                syncScroll = o.optBoolean("syncScroll", true),
                syncIntervalMinutes = o.optInt("syncIntervalMinutes", 10).coerceIn(1, 120),
                deviceId = o.optString("deviceId", "android-" + UUID.randomUUID().toString().take(8)),
                lastSyncAt = o.optLong("lastSyncAt", 0L),
                lastPushAt = o.optLong("lastPushAt", 0L),
                lastAppliedRemoteAt = o.optLong("lastAppliedRemoteAt", 0L)
            )
        } catch (_: Exception) {
            SyncConfig()
        }
    }

    private fun saveConfig() {
        try {
            val o = JSONObject().apply {
                put("enabled", config.enabled)
                put("token", config.token)
                put("gistId", config.gistId)
                put("passphrase", config.passphrase)
                put("liveMirrorTabs", config.liveMirrorTabs)
                put("syncLibrary", config.syncLibrary)
                put("syncBookmarks", config.syncBookmarks)
                put("syncScroll", config.syncScroll)
                put("syncIntervalMinutes", config.syncIntervalMinutes)
                put("deviceId", config.deviceId)
                put("lastSyncAt", config.lastSyncAt)
                put("lastPushAt", config.lastPushAt)
                put("lastAppliedRemoteAt", config.lastAppliedRemoteAt)
            }
            val tmp = File(configFile.parentFile, "sync_config.json.tmp")
            tmp.writeText(o.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(configFile)) {
                configFile.writeText(o.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {}
    }

    companion object {
        const val GIST_FILENAME = "kuroshield_sync.json"
        const val LOCAL_LIB_GIST_FILENAME = "kuroshield_local_library.json"
        private const val PBKDF2_ITER = 100_000
        private val EXT_REGEX = Regex("\\.(cbz|zip|cbr|cbt|tar|epub|pdf)$", RegexOption.IGNORE_CASE)
        private val BRACKET_TAG_REGEX = Regex("[\\[({][^\\])}]*[\\])}]")
        private val SEP_REGEX = Regex("[_\\-.\\\\/:]+")
        private val WS_REGEX = Regex("\\s+")
        private val EXPLICIT_CH_REGEX = Regex("\\b(?:chapter|chap|ch|episode|ep|c)\\s*0*(\\d+(?:\\.\\d+)?)\\b|#\\s*0*(\\d+(?:\\.\\d+)?)\\b", RegexOption.IGNORE_CASE)
        private val ANY_NUM_REGEX = Regex("\\b0*(\\d+(?:\\.\\d+)?)\\b")
        private val TRAILING_MARKER_REGEX = Regex("\\s*(?:(?:chapter|chap|ch|episode|ep|volume|vol|season|s|part|pt|#)\\s*\\d+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?).*$", RegexOption.IGNORE_CASE)
        private val GENERIC_FOLDERS = setOf(
            "manga", "manhwa", "manhua", "comics", "comic", "webtoon", "webtoons",
            "local", "library", "downloads", "download", "chapters", "chapter",
            "raw", "raws", "cbz", "cbr", "zip", "pdf", "epub", "books", "reading",
            "action", "romance", "fantasy", "isekai", "drama", "completed", "ongoing"
        )
        private val GENERIC_FOLDER_PATTERN = Regex("^(?:season|s|vol|volume|part|pt|book|arc)\\s*0*\\d+$", RegexOption.IGNORE_CASE)
        private val GENERIC_CH_LABEL_PATTERN = Regex("^(?:chapter|chap|ch|episode|ep|c|vol|volume)?\\s*0*\\d+(?:\\.\\d+)?$", RegexOption.IGNORE_CASE)
        private val STOP_WORDS = setOf("the", "of", "a", "an", "and", "to", "in", "ch", "chap", "chapter", "ep", "episode", "vol", "volume", "season", "s", "part")

        fun normLibKey(str: String): String =
            str.lowercase(Locale.US)
                .replace(EXT_REGEX, "")
                .replace(BRACKET_TAG_REGEX, " ")
                .replace(SEP_REGEX, " ")
                .replace(WS_REGEX, " ")
                .trim()

        fun isGenericFolderName(str: String): Boolean {
            val n = normLibKey(str)
            if (n.isBlank()) return true
            return n in GENERIC_FOLDERS || GENERIC_FOLDER_PATTERN.matches(n)
        }

        fun isGenericChapterLabel(str: String): Boolean {
            val n = normLibKey(str)
            return n.isBlank() || GENERIC_CH_LABEL_PATTERN.matches(n)
        }

        fun seriesBaseName(str: String): String {
            val n = normLibKey(str)
            if (n.isBlank()) return ""
            val stripped = n.replace(TRAILING_MARKER_REGEX, "").trim()
            return if (stripped.length >= 2) stripped else n
        }

        fun extractChapterNum(str: String): String {
            val n = normLibKey(str)
            if (n.isBlank()) return ""
            EXPLICIT_CH_REGEX.findAll(n).lastOrNull()?.let { m ->
                val raw = m.groupValues[1].ifBlank { m.groupValues[2] }
                if (raw.isNotBlank()) return normalizeNum(raw)
            }
            ANY_NUM_REGEX.findAll(n).lastOrNull()?.let { m ->
                val raw = m.groupValues[1]
                if (raw.isNotBlank()) return normalizeNum(raw)
            }
            return ""
        }

        private fun normalizeNum(raw: String): String {
            val stripped = raw.trimStart('0').ifBlank { "0" }
            return if (stripped.contains('.')) stripped.trimEnd('0').trimEnd('.').ifBlank { "0" } else stripped
        }

        fun tokenSimilarity(a: String, b: String): Double {
            val ta = normLibKey(a).split(' ').filter { it.length >= 2 && it !in STOP_WORDS }.toSet()
            val tb = normLibKey(b).split(' ').filter { it.length >= 2 && it !in STOP_WORDS }.toSet()
            if (ta.isEmpty() || tb.isEmpty()) return 0.0
            val inter = ta.intersect(tb).size.toDouble()
            val minSize = minOf(ta.size, tb.size).toDouble()
            val union = ta.union(tb).size.toDouble()
            val jaccard = inter / union
            val contain = inter / minSize
            return maxOf(jaccard, if (minSize >= 2 && contain == 1.0) 0.9 else 0.0)
        }

        fun wrapEnvelope(payload: JSONObject, passphrase: String): String {
            if (passphrase.isBlank()) {
                return JSONObject().apply {
                    put("v", 1)
                    put("enc", false)
                    put("data", payload)
                }.toString()
            }
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val key = deriveKey(passphrase, salt, PBKDF2_ITER)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            val ct = cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8))
            return JSONObject().apply {
                put("v", 1)
                put("enc", true)
                put("alg", "AES-256-GCM")
                put("iter", PBKDF2_ITER)
                put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
                put("ct", Base64.encodeToString(ct, Base64.NO_WRAP))
            }.toString()
        }

        fun unwrapEnvelope(raw: String, passphrase: String): JSONObject {
            val env = JSONObject(raw)
            if (!env.optBoolean("enc", false)) {
                return env.optJSONObject("data") ?: env
            }
            if (passphrase.isBlank()) {
                throw IllegalStateException("Sync data is encrypted — enter your matching passphrase")
            }
            val iter = env.optInt("iter", PBKDF2_ITER)
            val salt = Base64.decode(env.getString("salt"), Base64.DEFAULT)
            val iv = Base64.decode(env.getString("iv"), Base64.DEFAULT)
            val ct = Base64.decode(env.getString("ct"), Base64.DEFAULT)
            val key = deriveKey(passphrase, salt, iter)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            val plain = try {
                cipher.doFinal(ct)
            } catch (_: Exception) {
                throw IllegalStateException("Wrong encryption passphrase")
            }
            return JSONObject(String(plain, Charsets.UTF_8))
        }

        private fun deriveKey(passphrase: String, salt: ByteArray, iter: Int): SecretKeySpec {
            val spec = PBEKeySpec(passphrase.toCharArray(), salt, iter, 256)
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(bytes, "AES")
        }
    }
}
